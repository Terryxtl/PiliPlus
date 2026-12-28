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
import androidx.compose.ui.unit.Dp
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
    val api = LocalApp.current.api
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
        Feed("live", open) { page -> api.guest { feed("直播", page, 0) } }
        return
    }
    var refresh by remember { mutableIntStateOf(0) }
    val groups = state.groups
    if (groups == null) {
        Load(refresh, { api.guest { areas() } }) { result ->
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
    val feed = remember(id) { state.feed?.takeIf { it.id == id } ?: FeedState(id) }
    SideEffect { state.feed = feed }
    Feed(id, open, retained = feed) { page -> api.guest { areaRooms(area.id, sub, page) } }
}

private fun statusText(status: Int) = when (status) {
    0 -> "未开播或已下播"
    2 -> "当前为轮播，暂不支持"
    else -> "直播状态未知"
}

@Composable
internal fun LiveRoom(id: Long, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val wide = rememberWindowLayout().twoPane
    var revision by remember { mutableIntStateOf(0) }
    var quality by rememberSaveable { mutableIntStateOf(0) }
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
    LaunchedEffect(chat) { if (chat == null) { focus = false; controls.full = false } }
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
            TextButton({ revision++ }) { Text("刷新房间") }
        }
        // Both layouts share one tree (only modifiers and trailing branches differ), so
        // rotating between them keeps the loaded room, the player and the chosen line.
        BoxWithConstraints(Modifier.weight(1f)) {
            // Wide: cap the 16:9 player so it and its status row fit the pane height.
            val playerWidth = if (((wide && !solo) || full) && constraints.hasBoundedHeight)
                ((maxHeight - 64.dp) * (16f / 9f)).coerceAtLeast(160.dp) else Dp.Unspecified
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(if (wide) .65f else 1f).verticalScroll(scroll)
                    .padding(horizontal = if (full) 0.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Load(revision, { app.api.guest { room(id) } }) { room ->
                        val updated = room.copy(title = feed.title.ifBlank { room.title }, watched = feed.watched.ifBlank { room.watched })
                        if (!wide && !solo) RoomInfo(updated)
                        if (room.status != null && room.status != 1) Text(statusText(room.status))
                        else Load(quality, { app.api.guest { livePlay(room.id, quality) } }) player@{ play ->
                            if (play.status != 1) Text(statusText(play.status))
                            else {
                                var blocked by remember { mutableStateOf(false) }
                                var stopped by remember { mutableStateOf(false) }
                                if (feed.ended) SideEffect { stopped = true }
                                val ended = if (blocked) null else if (stopped || feed.ended) "未开播或已下播" else watchStatus(room, play.quality)
                                if (ended != null) {
                                    Failure(ended) { revision++ }
                                    return@player
                                }
                                var line by remember { mutableIntStateOf(0) }
                                var attempts by remember { mutableIntStateOf(0) }
                                var recover by remember { mutableStateOf(false) }
                                var generation by remember { mutableIntStateOf(0) }
                                val lifecycle = LocalLifecycleOwner.current.lifecycle
                                if (recover) {
                                    LaunchedEffect(generation, lifecycle) {
                                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                                            delay(1000L shl attempts)
                                            if (recover && !blocked) {
                                                attempts++
                                                line = (line + 1) % play.lines.size
                                                generation++
                                                recover = false
                                            }
                                        }
                                    }
                                }
                                val source = play.lines[line]
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                    Column(Modifier.widthIn(max = playerWidth).fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        key(source, generation) {
                                            GuestPlayer(source.url, source.format, playing, { playing = it }, { revision++ },
                                                controls = controls, onNetworkFailure = {
                                                    recover = attempts < minOf(3, maxOf(1, play.lines.size - 1))
                                                }) {
                                                recover = false
                                                blocked = true
                                            }
                                        }
                                    }
                                    if (messages && !blocked && !focus) Box(
                                        Modifier.widthIn(max = playerWidth).fillMaxWidth().aspectRatio(16f / 9f)
                                    ) {
                                        LiveOverlay(feed)
                                        if (full && feed.showSuper) feed.recentSuper?.let { item ->
                                            Surface(Modifier.align(Alignment.BottomStart).padding(8.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = MaterialTheme.shapes.medium) {
                                                Text("${item.author} ¥${item.price} · ${item.message}", Modifier.padding(8.dp), maxLines = 2)
                                            }
                                        }
                                    }
                                }
                                if (blocked) return@player
                                DisposableEffect(room.id) {
                                    chat = room.id
                                    onDispose { chat = null }
                                }
                                if (recover) Text("网络中断，正在重连线路（第 ${attempts + 1} 次）")
                                if (solo) return@player
                                feed.online?.let { Text("在线 $it", style = MaterialTheme.typography.bodySmall) }
                                if (quality > 0 && quality != play.quality)
                                    Text("所选画质不可用，当前为${play.options[play.quality]}")
                                Choices(play.options.values.toList(), play.options.keys.indexOf(play.quality)) {
                                    quality = play.options.keys.elementAt(it)
                                }
                                Choices(play.lines.mapIndexed { i, item -> "线路 ${i + 1} · ${item.format.uppercase()}" }, line) {
                                    if (it != line || attempts > 0 || recover) generation++
                                    recover = false
                                    attempts = 0
                                    line = it
                                }
                                RoomInteractions(room, feed, open)
                                if (!wide) {
                                    DanmakuSwitch(messages) { messages = it }
                                    if (messages) LiveMessages(feed, room.id, open)
                                }
                            }
                        }
                        if (solo) return@Load
                        if (wide) RoomInfo(updated)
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
    Text(room.title, style = MaterialTheme.typography.titleLarge)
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
    val api = LocalApp.current.api
    var stopped by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(lifecycle, room.id, qn) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (isActive && stopped == null) {
                delay(if (failures == 0) 45_000 else 5000L * failures)
                try {
                    val status = api.guest {
                        if (room.status != null) room(room.id).status else livePlay(room.id, qn).status
                    }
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
