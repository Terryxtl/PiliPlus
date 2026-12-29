package com.example.piliplus.nativeapp

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

internal class LiveAreaState {
    var groups by mutableStateOf<List<Area>?>(null)
    var feed: FeedState? = null
}

@Composable
internal fun LiveHome(open: Open, state: LiveAreaState) {
    val reader = purposeReader()
    var section by rememberSaveable { mutableIntStateOf(0) }
    var parent by rememberSaveable { mutableLongStateOf(0) }
    var child by rememberSaveable { mutableLongStateOf(0) }
    // Signed-in accounts also get their followed rooms (upstream live_follow).
    val active = signedIn()
    val sections = listOf("推荐直播", "直播分区") + if (active != null) listOf("关注") else emptyList()
    val current = if (section in sections.indices) section else 0
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Choices(sections, current) { section = it } }
        IconButton({ open("liveSearch") }) { Icon(Icons.Default.Search, "搜索直播") }
    }
    if (current == 2 && active != null) {
        LiveFollowList(active, open)
        return
    }
    if (current == 0) {
        Feed("live" to reader, open) { page -> reader.read { feed("直播", page, 0) } }
        return
    }
    var refresh by remember { mutableIntStateOf(0) }
    val groups = state.groups
    if (groups == null) {
        Load(refresh to reader, { reader.read { areas() } }) { result ->
            if (result.isEmpty()) Failure("暂无直播分区") { refresh++ }
            else SideEffect { state.groups = result }
        }
        return
    }
    val area = groups.firstOrNull { it.id == parent } ?: groups.first()
    Choices(groups.map { it.name }, groups.indexOf(area)) {
        parent = groups[it].id
        child = 0
    }
    val selected = area.children.indexOfFirst { it.id == child } + 1
    val sub = area.children.getOrNull(selected - 1)?.id ?: 0
    if (area.children.isNotEmpty()) key(area.id) {
        Choices(listOf("全部") + area.children.map { it.name }, selected) {
            child = area.children.getOrNull(it - 1)?.id ?: 0
        }
    }
    // Retain just the active area. Changing either ID detaches the previous request and grid.
    val id = area.id to sub
    val feed = remember(id, state) { state.feed?.takeIf { it.id == id } ?: FeedState(id) }
    SideEffect { state.feed = feed }
    Feed(id, open, retained = feed) { page -> reader.read { areaRooms(area.id, sub, page) } }
}

private fun statusText(status: Int) = when (status) {
    0 -> "未开播或已下播"
    2 -> "当前为轮播，暂不支持"
    else -> "直播状态未知"
}

@Composable
internal fun LiveRoom(id: Long, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val viewer = purposeReader(Purpose.HISTORY)
    val wide = rememberWindowLayout().twoPane
    var revision by remember { mutableIntStateOf(0) }
    var quality by rememberSaveable(id) { mutableIntStateOf(app.liveDefaultQn()) }
    var manualQuality by rememberSaveable(id) { mutableStateOf(false) }
    var preferred by rememberSaveable(id) { mutableStateOf(LivePrefs.stream.read(app.prefs)) }
    val cdn = remember(id) { LivePrefs.cdn.read(app.prefs) }
    var playing by rememberSaveable { mutableStateOf(app.prefs.getBoolean("auto", true)) }
    var messages by rememberSaveable { mutableStateOf(app.prefs.getBoolean("dm", true)) }
    // Room whose recent danmaku the side pane shows; set only while a line is playing.
    var chat by remember { mutableStateOf<Long?>(null) }
    val feed = rememberLiveFeed(chat, messages)
    var focus by remember { mutableStateOf(false) }
    val controls = remember(id) { LiveControls() }
    val full = controls.full
    val solo = full || focus
    val scroll = rememberScrollState()
    val window = LocalActivity.current?.window
    LaunchedEffect(full) {
        if (!full) controls.locked = false
        controls.visible = true
    }
    LaunchedEffect(solo) { if (solo) scroll.scrollTo(0) }
    DisposableEffect(window, full) {
        val bars = if (full && window != null) WindowCompat.getInsetsController(window, window.decorView) else null
        val behavior = bars?.systemBarsBehavior
        if (bars != null) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (bars != null && behavior != null) {
                bars.show(WindowInsetsCompat.Type.systemBars())
                bars.systemBarsBehavior = behavior
            }
        }
    }
    androidx.activity.compose.BackHandler(solo) { if (full) controls.full = false else focus = false }
    chat?.let { room -> LiveSelection(feed, room, open) { controls.full = false; focus = false } }
    Column {
        if (!full) Heading("直播间", { if (focus) focus = false else back() }) {
            if (chat != null) TextButton({ focus = !focus }) { Text(if (focus) "退出纯享" else "纯享") }
            TextButton({ focus = false; revision++ }) { Text("刷新房间") }
        }
        // Both layouts share one tree (only modifiers and trailing branches differ), so
        // rotating between them keeps the loaded room, the player and the chosen line.
        BoxWithConstraints(Modifier.weight(1f)) {
            val viewportHeight = maxHeight
            val available = (viewportHeight - 64.dp).coerceAtLeast(96.dp)
            val portraitWindow = maxHeight > maxWidth
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(if (wide) .65f else 1f).verticalScroll(scroll)
                    .padding(horizontal = if (full) 0.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Load(revision to viewer, { viewer.read { room(id) } }) { room ->
                        val updated = room.copy(title = feed.title.ifBlank { room.title }, watched = feed.watched.ifBlank { room.watched })
                        if (!wide && !solo) RoomInfo(updated)
                        if (room.status != null && room.status != 1) Text(statusText(room.status))
                        else Load(quality, { viewer.play(room.id, quality) }) player@{ play ->
                            if (play.status != 1) Text(statusText(play.status))
                            else {
                                var line by remember { mutableIntStateOf(play.choose(preferred, cdn, quality)) }
                                val source = play.lines[line]
                                var firstLine by remember { mutableIntStateOf(line) }
                                val alternatives = remember(play, firstLine) { play.alternatives(firstLine) }
                                var blocked by remember { mutableStateOf(false) }
                                var stopped by remember { mutableStateOf(false) }
                                if (feed.ended) SideEffect { stopped = true }
                                val ended = if (blocked) null else if (stopped || feed.ended) "未开播或已下播" else watchStatus(room, source.quality)
                                if (ended != null) {
                                    LaunchedEffect(Unit) { controls.full = false; focus = false }
                                    Failure(ended) { revision++ }
                                    return@player
                                }
                                if (!blocked && !manualQuality) ObserveLiveNetwork(app) { qn ->
                                    if (!blocked && !feed.ended && !manualQuality) quality = qn
                                }
                                var attempts by remember { mutableIntStateOf(0) }
                                var recover by remember { mutableStateOf(false) }
                                var decodeFallback by remember { mutableIntStateOf(-1) }
                                val rejectedCodecs = remember(play) { mutableSetOf<String>() }
                                var generation by remember { mutableIntStateOf(0) }
                                val lifecycle = LocalLifecycleOwner.current.lifecycle
                                if (recover) {
                                    LaunchedEffect(generation, lifecycle) {
                                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                                            delay(1000L shl attempts)
                                            if (recover && !blocked) {
                                                attempts++
                                                line = if (decodeFallback >= 0) decodeFallback else {
                                                    val position = alternatives.indexOf(line)
                                                    (1..alternatives.size).map { alternatives[(position + it) % alternatives.size] }
                                                        .firstOrNull { play.lines[it].codec !in rejectedCodecs } ?: line
                                                }
                                                decodeFallback = -1
                                                generation++
                                                recover = false
                                            }
                                        }
                                    }
                                }
                                val vertical = if (controls.aspect == 0f) play.portrait else controls.aspect < 1f
                                val stacked = vertical && portraitWindow && !wide && !solo
                                val surface = when {
                                    full -> Modifier.fillMaxWidth().height(if (!controls.visible) viewportHeight else available)
                                    stacked -> Modifier.fillMaxWidth().height((available - 96.dp).coerceAtLeast(96.dp))
                                    vertical -> Modifier.fillMaxWidth().height(available * .85f)
                                    else -> Modifier.fillMaxWidth().heightIn(max = available).aspectRatio(16f / 9f)
                                }
                                var menu by remember { mutableStateOf(false) }
                                val pickLine: (Int) -> Unit = {
                                    if (it != line || attempts > 0 || recover) generation++
                                    recover = false
                                    attempts = 0
                                    rejectedCodecs.clear()
                                    decodeFallback = -1
                                    firstLine = it
                                    line = it
                                    preferred = play.lines[it].variant
                                    app.prefs.edit().putString(LivePrefs.stream.key, preferred).apply()
                                }
                                val pickQuality: (Int) -> Unit = {
                                    preferred = source.variant
                                    manualQuality = true
                                    quality = it
                                }
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        key(source, generation) {
                                            GuestPlayer(source.url, source.format, playing, { playing = it }, { revision++ },
                                                controls = controls, surface = surface, onStable = { attempts = 0 },
                                                more = { TextButton({ menu = true }) { Text("画质与线路") } },
                                                onDecodeFailure = {
                                                    rejectedCodecs.add(source.codec)
                                                    decodeFallback = alternatives.firstOrNull {
                                                        play.lines[it].codec !in rejectedCodecs
                                                    } ?: -1
                                                    recover = decodeFallback >= 0 && attempts < 3
                                                },
                                                onNetworkFailure = {
                                                    recover = attempts < minOf(3, maxOf(1, alternatives.size - 1))
                                                }) {
                                                recover = false
                                                blocked = true
                                            }
                                        }
                                    }
                                    if (messages && !blocked && !focus && !(full && controls.locked)) Box(surface) {
                                        if (stacked && feed.showOverlay) {
                                            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(.9f)
                                                .heightIn(max = available * .32f).verticalScroll(rememberScrollState())) {
                                                feed.messages.takeLast(6).asReversed().forEach { msg ->
                                                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .75f),
                                                        shape = MaterialTheme.shapes.small) {
                                                        RichLiveMessage(msg, AppSettings.liveMedal.read(app.prefs)) { feed.selected = msg }
                                                    }
                                                }
                                            }
                                        } else CompositionLocalProvider(LocalDmFull provides full) { LiveOverlay(feed) }
                                        if (full && feed.showSuper) feed.recentSuper?.let { item ->
                                            LiveSuperOverlay(item, Modifier.align(Alignment.BottomStart), open)
                                        }
                                    }
                                }
                                if (blocked) {
                                    LaunchedEffect(Unit) { controls.full = false; focus = false }
                                    return@player
                                }
                                DisposableEffect(room.id) {
                                    chat = room.id
                                    onDispose { chat = null }
                                }
                                if (recover) Text(if (decodeFallback >= 0) "当前编码不受支持，正在切换编码"
                                    else "网络中断，正在重连线路（第 ${attempts + 1} 次）")
                                if (menu && full) AlertDialog({ menu = false }, title = { Text("直播播放设置") }, text = {
                                    Column(Modifier.verticalScroll(rememberScrollState())) {
                                        LiveSourcePicker(play, line, quality, pickQuality, pickLine)
                                        DanmakuSwitch(messages) { messages = it }
                                        LiveElapsed(play.liveTime)
                                    }
                                }, confirmButton = { TextButton({ menu = false }) { Text("完成") } })
                                if (solo) return@player
                                feed.online?.let { Text("在线 $it", style = MaterialTheme.typography.bodySmall) }
                                LiveElapsed(play.liveTime)
                                LiveSourcePicker(play, line, quality, pickQuality, pickLine)
                                RoomInteractions(room, feed, open)
                                if (!wide) {
                                    DanmakuSwitch(messages) { messages = it }
                                    if (messages) LiveMessages(feed, room.id, open)
                                }
                            }
                        }
                        if (solo) return@Load
                        if (wide) RoomInfo(updated)
                        LiveLinks(room.id)
                        if (room.anchor.isNotBlank()) TextButton({ open("user:${room.uid}") }, enabled = room.uid > 0) {
                            Text("主播 · ${room.anchor}")
                        }
                        var ranking by remember { mutableStateOf(false) }
                        if (room.uid > 0) TextButton({ ranking = true }) { Text("贡献榜") }
                        if (ranking) LiveContributionSheet(room.id, room.uid, open) { ranking = false }
                        if (room.description.isNotBlank()) Text(room.description)
                        Spacer(Modifier.height(16.dp))
                    }
                }
                if (wide && !solo) {
                    VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Column(Modifier.weight(.35f).fillMaxHeight()) {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val current = chat
                            if (current == null) Text("开播后显示近期弹幕", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else {
                                DanmakuSwitch(messages) { messages = it }
                                if (messages) LiveMessages(feed, current, open)
                            }
                        }
                        chat?.let { LiveSendBar(it, open, feed = feed) }
                    }
                }
            }
        }
        if (!wide && !solo) chat?.let { LiveSendBar(it, open, feed = feed) }
    }
}

@Composable
private fun RoomInfo(room: Room) {
    Text(room.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    Text(listOf("房间 #${room.id}", room.area, room.watched).filter(String::isNotBlank)
        .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun DanmakuSwitch(on: Boolean, set: (Boolean) -> Unit) {
    FilterChip(on, { set(!on) }, { Text(if (on) "关闭弹幕" else "开启弹幕") })
}

// H5 responses can omit live_status. In that case recheck play info, without
// replacing a working line or treating fresh signed URLs as a user selection.
@Composable
private fun watchStatus(room: Room, qn: Int): String? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val viewer = purposeReader(Purpose.HISTORY)
    var stopped by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(lifecycle, room.id, qn) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (isActive && stopped == null) {
                delay(if (failures == 0) 45_000 else 5000L * failures)
                try {
                    val status = if (room.status != null) viewer.read { room(room.id).status }
                        else viewer.play(room.id, qn).status
                    failures = 0
                    if (status != 1) stopped = statusText(status ?: -1)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!e.liveTransportLoss() || ++failures >= 3) stopped = e.readable()
                }
            }
        }
    }
    return stopped
}
