package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player

@Composable
internal fun CachePlayer(uri: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val queue = app.offline
    val snapshot by queue.snapshot.collectAsState()
    val continuation = remember(uri) { mutableStateOf(false) }
    var audioOnly by rememberSaveable(uri) { mutableStateOf(false) }
    val first = uri.substringAfter(':').substringBefore('?')
    var current by rememberSaveable(uri) { mutableStateOf(first) }
    var reverse by rememberSaveable { mutableStateOf(false) }
    var full by rememberSaveable { mutableStateOf(false) }
    var showList by rememberSaveable { mutableStateOf(false) }
    val pip = (LocalActivity.current as? MainActivity)?.inPip == true
    val wide = rememberWindowLayout().twoPane && !full && !pip
    val playAll = uri.option("all") == 1L
    val mode = rememberVideoOrder(local = true, playAll = playAll)
    val ready = snapshot.items.filter { it.state == OfflineState.READY }
    val selected = ready.firstOrNull { it.key == current }
    val group = if (playAll) ready else ready.filter { it.group == selected?.group }.sortedBy { it.page }
    val items = if (reverse) group.asReversed() else group
    val index = items.indexOfFirst { it.key == current }
    fun step(direction: Int): (() -> Unit)? = items.adjacent(index, direction, mode.value)?.let { target ->
        { current = target.key }
    }
    BackHandler(full) { full = false }
    Column {
        if (!full && !pip) Heading("离线播放", back) {
            TextButton({ showList = true }) { Text("播放列表") }
            if (selected != null) TextButton({ app.shareOfflineLink(selected) }) { Text("分享链接") }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = if (wide) 960.dp else Dp.Unspecified).fillMaxWidth()) {
                val key = current
                Load(key, { queue.media(key) }) { media ->
                    val offset = if (app.prefs.getBoolean("resume", true) && !app.prefs.getBoolean("private", false))
                        media.position else 0L
                    val seek = uri.option("seek")?.takeIf { current == first && it in 0..MAX_POSITION }
                    Playback(media.stream, null, seek ?: offset, null, full, { full = !full },
                        previous = step(-1), next = step(1), cacheKey = current, wide = wide,
                        continuation = continuation, cachedItem = selected,
                        audioOnly = selected?.options?.format == OfflineFormat.AUDIO ||
                            (audioOnly && selected?.options?.format == OfflineFormat.DASH),
                        toggleAudioOnly = if (selected?.options?.format == OfflineFormat.DASH) ({ audioOnly = !audioOnly }) else null,
                        order = mode, cached = media.subtitles, cachedDm = media.danmaku, switchSource = if (selected == null) null else { ms ->
                            app.onlineFromCache(selected, ms, open)
                        })
                }
            }
        }
        if (!full && !pip && selected != null) {
            Text(selected.title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
            Text(selected.part, Modifier.padding(horizontal = 16.dp))
            Text(selected.mediaLabel(), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (showList) AlertDialog({ showList = false }, title = { Text("离线播放列表 (${items.size})") },
        text = {
            Column {
                TextButton({ reverse = !reverse }) { Text(if (reverse) "正序" else "倒序") }
                LazyColumn(Modifier.heightIn(max = 320.dp), state = rememberLazyListState(index.coerceAtLeast(0))) {
                    items(items, key = { it.key }) { item ->
                        ListItem({ Text((if (current == item.key) "▶ " else "") + item.part) },
                            Modifier.clickable { current = item.key; showList = false },
                            supportingContent = { Text(item.title) })
                    }
                }
            }
        }, confirmButton = { TextButton({ showList = false }) { Text("关闭") } })
}

@Composable
internal fun OfflineCaptionMenu(tracks: List<CachedCaption>, state: CaptionState, muted: Boolean = false) {
    if (tracks.isEmpty()) return
    val app = LocalApp.current
    fun choose(track: CachedCaption?) {
        if (track == null || track.label == state.secondary?.label) state.clearSecond()
        state.selected = track?.let { Caption(it.label, "") }
        state.timeline = track?.let { CueTimeline(it.cues) }
    }
    LaunchedEffect(state) {
        val pref = AppSettings.subtitles.read(app.prefs)
        if (pref != 0 && !state.autoChecked && state.selected == null) {
            state.autoChecked = true
            choose(tracks.firstOrNull { !it.label.endsWith(" · AI") }
                ?: tracks.firstOrNull()?.takeIf { pref == 1 || pref == 3 && muted })
        }
    }
    TrackMenu(state.selected?.label ?: "离线字幕", listOf("关闭字幕") + tracks.map { it.label }) {
        choose(tracks.getOrNull(it - 1))
    }
    if (state.selected == null) return
    val others = tracks.filterNot { it.label == state.selected?.label }
    if (others.isNotEmpty()) TrackMenu(state.secondary?.label ?: "选择副字幕",
        listOf("关闭副字幕") + others.map { it.label }) {
        val track = others.getOrNull(it - 1)
        state.secondary = track?.let { Caption(it.label, "") }
        state.secondTimeline = track?.let { CueTimeline(it.cues) }
    }
    var adjust by remember { mutableStateOf(false) }
    TextButton({ adjust = true }) { Text("调整字幕") }
    if (adjust) AlertDialog({ adjust = false }, title = { Text("离线字幕") }, text = {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ state.offset -= 250 }, enabled = state.offset > -5000) { Text("提前") }
                Text("${state.offset} ms")
                TextButton({ state.offset += 250 }, enabled = state.offset < 5000) { Text("延后") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ state.font -= 2 }, enabled = state.font > 12) { Text("缩小") }
                Text("${state.font} sp")
                TextButton({ state.font += 2 }, enabled = state.font < 32) { Text("放大") }
            }
        }
    }, confirmButton = { TextButton({ adjust = false }) { Text("完成") } },
        dismissButton = { TextButton({ state.offset = 0; state.font = 16 }) { Text("重置") } })
}

@Composable
internal fun OfflineTimeline(item: OfflineItem, player: Player) {
    val markers = item.metadata.marks
    if (markers.isNotEmpty() && AppSettings.chapters.read(LocalAppearance.current)) {
        TrackMenu("离线章节", markers.map { "${clock(it.ms / 1000)} · ${it.label}" }) {
            player.seekTo(markers[it].ms)
        }
    }
    if (item.segments.isNotEmpty()) {
        val starts = remember(item.segments) { item.segments.runningFold(0L) { ms, part -> ms + part.duration }.dropLast(1) }
        TrackMenu("视频分段", starts.mapIndexed { i, ms -> "第 ${i + 1} 段 · ${clock(ms / 1000)}" }) {
            player.seekTo(starts[it])
        }
    }
}

@Composable
internal fun SwitchPlaybackSource(player: Player, local: Boolean, switch: (Long) -> Unit) {
    TextButton({ switch(player.currentPosition.coerceIn(0, MAX_POSITION)) }) {
        Text(if (local) "切换在线" else "切换离线")
    }
}

@Composable
internal fun offlineSwitch(id: String, cid: Long, open: Open): ((Long) -> Unit)? {
    val app = LocalApp.current
    val snapshot by app.offline.snapshot.collectAsState()
    val item = snapshot.items.firstOrNull { it.episode == null && it.bvid == id && it.cid == cid && it.state == OfflineState.READY }
        ?: return null
    return { ms -> open("cache:${item.key}?seek=$ms") }
}

@Composable
internal fun OfflineBullets(comments: List<Bullet>, player: Player) {
    val app = LocalApp.current
    val block by app.danmakuBlock.state.collectAsState()
    val cloud = signedIn()?.cloudRules?.collectAsState()?.value
    val values = rememberSettings(app.prefs)
    val options = block.options.copy(merge = block.options.merge || AppSettings.mergeDm.read(values))
    val filtered by produceState(emptyList<Bullet>(), comments, block.filter, cloud?.filter, options) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            options.applyTo(comments, block.filter, cloud?.filter)
        }
    }
    var clock by remember(player) { mutableLongStateOf(player.currentPosition) }
    LaunchedEffect(player) {
        while (true) {
            clock = player.currentPosition
            kotlinx.coroutines.delay(if (player.isPlaying) 32 else 200)
        }
    }
    var selected by remember(player) { mutableStateOf<Bullet?>(null) }
    BulletLayer(filtered, { clock }, if (AppSettings.tapDm.read(values)) ({ selected = it }) else null)
    selected?.let { bullet ->
        AlertDialog({ selected = null }, title = { Text("离线弹幕") }, text = { Text(bullet.message) },
            confirmButton = { TextButton({ selected = null }) { Text("关闭") } })
    }
}

internal fun PiliApp.onlineFromCache(item: OfflineItem, ms: Long, open: Open) {
    if (item.episode?.kind != OfflineKind.COURSE) return open(item.online(ms))
    val online = contentRoute(item.link)
    if (online == null) external(item.link) else open("$online?seek=$ms")
}
