package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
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
    Column {
        Heading("直播间", back) {
            TextButton({ revision++ }) { Text("刷新房间") }
        }
        // Both layouts share one tree (only modifiers and trailing branches differ), so
        // rotating between them keeps the loaded room, the player and the chosen line.
        BoxWithConstraints(Modifier.weight(1f)) {
            // Wide: cap the 16:9 player so it and its status row fit the pane height.
            val playerWidth = if (wide && constraints.hasBoundedHeight)
                ((maxHeight - 64.dp) * (16f / 9f)).coerceAtLeast(160.dp) else Dp.Unspecified
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(if (wide) .65f else 1f).verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Load(revision, { app.api.guest { room(id) } }) { room ->
                        if (!wide) RoomInfo(room)
                        if (room.status != null && room.status != 1) Text(statusText(room.status))
                        else Load(quality, { app.api.guest { livePlay(room.id, quality) } }) player@{ play ->
                            if (play.status != 1) Text(statusText(play.status))
                            else {
                                var blocked by remember { mutableStateOf(false) }
                                val ended = if (blocked) null else watchStatus(room, play.quality)
                                if (ended != null) {
                                    Failure(ended) { revision++ }
                                    return@player
                                }
                                var line by remember { mutableIntStateOf(0) }
                                val source = play.lines[line]
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                    Column(Modifier.widthIn(max = playerWidth).fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        key(source) {
                                            GuestPlayer(source.url, source.format, playing, { playing = it }, { revision++ }) {
                                                blocked = true
                                            }
                                        }
                                    }
                                }
                                if (blocked) return@player
                                DisposableEffect(room.id) {
                                    chat = room.id
                                    onDispose { chat = null }
                                }
                                if (quality > 0 && quality != play.quality)
                                    Text("所选画质不可用，当前为${play.options[play.quality]}")
                                Choices(play.options.values.toList(), play.options.keys.indexOf(play.quality)) {
                                    quality = play.options.keys.elementAt(it)
                                }
                                Choices(play.lines.mapIndexed { i, item -> "线路 ${i + 1} · ${item.format.uppercase()}" }, line) {
                                    line = it
                                }
                                if (!wide) {
                                    DanmakuSwitch(messages) { messages = it }
                                    if (messages) RecentMessages(room.id)
                                }
                            }
                        }
                        if (wide) RoomInfo(room)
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
                if (wide) {
                    VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Column(Modifier.weight(.35f).fillMaxHeight()) {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val current = chat
                            if (current == null) Text("开播后显示近期弹幕", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else {
                                DanmakuSwitch(messages) { messages = it }
                                if (messages) RecentMessages(current)
                            }
                        }
                        chat?.let { LiveSendBar(it, open) }
                    }
                }
            }
        }
        if (!wide) chat?.let { LiveSendBar(it, open) }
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
            while (isActive && stopped == null) {
                delay(45_000)
                try {
                    val status = api.guest {
                        if (room.status != null) room(room.id).status else livePlay(room.id, qn).status
                    }
                    if (status != 1) stopped = statusText(status ?: -1)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    stopped = e.readable()
                }
            }
        }
    }
    return stopped
}

@Composable
private fun RecentMessages(id: Long) {
    val api = LocalApp.current.api
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var refresh by remember { mutableIntStateOf(0) }
    var batch by remember { mutableStateOf<List<LiveMessage>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val rules = rememberLiveDmRules(id)
    LaunchedEffect(id, refresh, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (failure != null) return@repeatOnLifecycle
            while (isActive) {
                try {
                    batch = api.guest { recentMessages(id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e.readable()
                    break
                }
                delay(15_000)
            }
        }
    }
    Text("近期弹幕 · 每 15 秒刷新", style = MaterialTheme.typography.titleSmall)
    when {
        failure != null -> Failure(failure!!) { failure = null; batch = null; refresh++ }
        batch == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        batch!!.isEmpty() -> Text("暂无弹幕")
        else -> batch!!.asReversed().filter { liveDanmakuAllowed(it.text, 0, rules, it.author) }.forEach {
            Text(listOf(it.author, it.text).filter(String::isNotBlank).joinToString("  "), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
