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
    val snapshot by app.offline.snapshot.collectAsState()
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
                Load(current, { app.offline.media(current) }) { media ->
                    val offset = if (app.prefs.getBoolean("resume", true) && !app.prefs.getBoolean("private", false))
                        media.position else 0L
                    val seek = uri.option("seek")?.takeIf { current == first && it in 0..MAX_POSITION }
                    Playback(media.stream, null, seek ?: offset, null, full, { full = !full },
                        previous = step(-1), next = step(1), cacheKey = current, wide = wide,
                        order = mode, cached = media.subtitles, cachedDm = media.danmaku, switchSource = if (selected == null) null else { ms ->
                            open(selected.online(ms))
                        })
                }
            }
        }
        if (!full && !pip && selected != null) {
            Text(selected.title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
            Text(selected.part, Modifier.padding(horizontal = 16.dp))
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
internal fun OfflineCaptionMenu(tracks: List<CachedCaption>, state: CaptionState) {
    if (tracks.isEmpty()) return
    val names = listOf("关闭字幕") + tracks.map { it.label }
    TrackMenu(state.selected?.label ?: "离线字幕", names) { index ->
        val track = tracks.getOrNull(index - 1)
        state.selected = track?.let { Caption(it.label, "") }
        state.timeline = track?.let { CueTimeline(it.cues) }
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
