package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.*
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

fun qualityLabel(q: Int) = mapOf(16 to "360P", 32 to "480P", 64 to "720P", 80 to "1080P")[q] ?: "画质 $q"

@Composable
fun Video(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val id = route.substringBefore('#')
    val requestedPart = route.substringAfter('#', "0").substringBefore('@').toIntOrNull() ?: 0
    val onlineProgress = route.substringAfter('@', "").toLongOrNull()
    var part by rememberSaveable { mutableIntStateOf(requestedPart) }
    var full by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var quality by rememberSaveable { mutableIntStateOf(app.prefs.getInt("quality", 32)) }
    BackHandler(full) { full = false }
    Column {
        if (!full) Heading(id, back) {
            IconButton({
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "${REFERER}video/$id/?p=${part + 1}")
                }
                app.startActivity(Intent.createChooser(send, "分享视频").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Icon(Icons.Default.Share, "分享视频") }
        }
        Load(id, { app.api.detail(id) }) { detail ->
            val item = detail.video
            val index = part.coerceIn(detail.parts.indices)
            val cid = detail.parts[index].cid
            val history = if (detail.parts.size == 1) item else
                item.copy(id = "$id#$index", title = "${item.title} · P${index + 1}")
            key(cid, quality) {
                Load(cid, {
                    val position = when {
                        !app.prefs.getBoolean("resume", true) || app.prefs.getBoolean("private", false) -> 0L
                        onlineProgress != null && index == requestedPart -> onlineProgress
                        app.accounts.state.value is Identity.Signed -> 0L
                        else -> app.library.progress(Shelf.HISTORY, history.id) ?: 0L
                    }
                    app.api.stream(id, cid, quality) to position
                }) { (stream, position) ->
                    Playback(stream, cid, position, history, full, { full = !full }, { quality = it })
                }
            }
            if (!full) {
                TabRow(tab) {
                    listOf("简介", "评论", "相关推荐").forEachIndexed { i, value ->
                        Tab(tab == i, { tab = i }, text = { Text(value) })
                    }
                }
                when (tab) {
                    0 -> Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Text(item.info, style = MaterialTheme.typography.bodySmall)
                        if (item.mid.isNotBlank()) TextButton({ open("user:" + item.mid) }) { Text(item.by + "  ›") }
                        val active = signedIn()
                        if (active != null) key(active) { RemoteActions(active, detail) }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Toggle(Shelf.FAVORITE, item, if (active == null) "收藏" else "本机收藏")
                            Toggle(Shelf.LATER, item, if (active == null) "稍后再看" else "本机稍后再看")
                        }
                        if (detail.parts.size > 1) {
                            Text("选集 · ${detail.parts.size} P")
                            Choices(detail.parts.mapIndexed { i, p -> "P${i + 1} ${p.name}" }, index) { part = it }
                        }
                        Text(detail.description, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    1 -> Comments(detail.aid)
                    else -> Feed(id, open, false) { app.api.related(id) }
                }
            }
        }
    }
}

@Composable
fun LocalPlayer(uri: String, back: () -> Unit) {
    var full by rememberSaveable { mutableStateOf(false) }
    BackHandler(full) { full = false }
    Column {
        if (!full) Heading("本地视频", back)
        Playback(Stream(listOf(uri), null, 0, emptyList()), null, 0, null, full, { full = !full }, {})
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun Playback(stream: Stream, cid: Long?, position: Long, item: Entry?, full: Boolean,
                     fullscreen: () -> Unit, quality: (Int) -> Unit) {
    val app = LocalApp.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var danmaku by remember { mutableStateOf(app.prefs.getBoolean("dm", true)) }
    var error by remember { mutableStateOf(false) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    val player = remember(stream) {
        val http = DefaultHttpDataSource.Factory().setUserAgent(AGENT).setDefaultRequestProperties(mapOf("Referer" to REFERER))
        val factory = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context, http))
        fun source(url: String) = factory.createMediaSource(MediaItem.fromUri(url))
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            if (stream.audio != null) setMediaSource(MergingMediaSource(source(stream.urls.first()), source(stream.audio)))
            else setMediaSources(stream.urls.map(::source))
            seekTo(position)
            setPlaybackSpeed(speed)
            playWhenReady = app.prefs.getBoolean("auto", true)
        }
    }
    val owner = remember(player) { (app.accounts.state.value as? Identity.Signed)?.account }
    DisposableEffect(player, lifecycle) {
        var lastReport = Long.MIN_VALUE
        var started = false
        fun save() {
            if (item == null || !started || app.prefs.getBoolean("private", false)) return
            val ended = player.playbackState == Player.STATE_ENDED
            val offset = if (ended) 0L else player.currentPosition.coerceAtLeast(0)
            if (owner == null) {
                if (app.accounts.state.value is Identity.Guest)
                    app.writes.launch { app.library.put(Shelf.HISTORY, item, offset) }
                return
            }
            val seconds = if (ended) -1 else offset / 1000
            if (cid == null || lastReport == seconds || !owner.reportHistory.value) return
            lastReport = seconds
            app.reports.launch {
                if (!owner.reportHistory.value || app.prefs.getBoolean("private", false)) return@launch
                runCatching {
                    app.accounts.scoped(owner) { heartbeat(it, item.id.substringBefore('#'), cid, seconds) }
                }.onFailure {
                    if (owner.reportHistory.compareAndSet(true, false)) app.note("同步失败，已暂停上传播放进度")
                }
            }
        }
        val listener = object : Player.Listener {
            override fun onPlayerError(exception: PlaybackException) { error = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) started = true
                save()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        player.prepare()
        val periodic = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            while (true) {
                delay(30000)
                if (player.isPlaying) save()
            }
        }
        onDispose {
            periodic.cancel()
            save()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    Column(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        val limit = LocalConfiguration.current.screenHeightDp.dp * .42f
        val area = if (full) Modifier.weight(1f).fillMaxWidth()
            else Modifier.fillMaxWidth().heightIn(max = limit).aspectRatio(16f / 9f, matchHeightConstraintsFirst = false)
        Box(area.background(Color.Black)) {
            val view = remember(player) { PlayerView(context).apply { this.player = player; keepScreenOn = true } }
            AndroidView({ view }, Modifier.matchParentSize())
            // Leave the transport buttons and scrubber to Media3 while they are visible.
            var controls by remember { mutableStateOf(true) }
            DisposableEffect(view) {
                view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener {
                    controls = it == android.view.View.VISIBLE
                })
                onDispose { view.player = null }
            }
            if (!controls && !error) {
                Box(Modifier.matchParentSize().pointerInput(player, speed) {
                    detectTapGestures(
                        onTap = { view.showController() },
                        onDoubleTap = { offset ->
                            when {
                                offset.x < size.width / 3f -> player.seekTo((player.currentPosition - 10000).coerceAtLeast(0))
                                offset.x > size.width * 2f / 3f -> player.seekTo(player.currentPosition + 10000)
                                player.isPlaying -> player.pause()
                                else -> player.play()
                            }
                        },
                        onPress = {
                            coroutineScope {
                                val hold = launch {
                                    delay(450)
                                    if (player.isPlaying) player.setPlaybackSpeed(2f)
                                }
                                try { tryAwaitRelease() } finally {
                                    hold.cancel()
                                    if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
                                }
                            }
                        }
                    )
                })
            }
            if (danmaku && cid != null && !error) Overlay(cid, player)
            if (error) Button({ error = false; player.prepare(); player.play() }, Modifier.align(Alignment.Center)) {
                Text("播放失败，重试")
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(fullscreen) { Text(if (full) "退出全屏" else "全屏") }
            if (cid != null) FilterChip(danmaku, { danmaku = !danmaku }, { Text("弹幕") })
            var speeds by remember { mutableStateOf(false) }
            Box {
                TextButton({ speeds = true }) { Text("$speed ×") }
                DropdownMenu(speeds, { speeds = false }) {
                    for (rate in listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f, 3f)) {
                        DropdownMenuItem({ Text("$rate ×") }, {
                            speed = rate
                            player.setPlaybackSpeed(rate)
                            speeds = false
                        })
                    }
                }
            }
            if (cid != null) {
                var qualities by remember { mutableStateOf(false) }
                Box {
                    TextButton({ qualities = true }, enabled = stream.options.isNotEmpty()) { Text(qualityLabel(stream.quality)) }
                    DropdownMenu(qualities, { qualities = false }) {
                        for (q in stream.options) DropdownMenuItem({ Text(qualityLabel(q)) }, { qualities = false; quality(q) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Comments(aid: Long) {
    val api = LocalApp.current.api
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    Column {
        Choices(listOf("最热", "最新"), sort) { sort = it; page = 1 }
        Load(sort to page, { api.comments(aid, if (sort == 0) 2 else 0, page) }) { comments ->
            LazyColumn {
                if (comments.isEmpty()) item { Text("暂无评论", Modifier.padding(16.dp)) }
                items(comments) { comment ->
                    Column(Modifier.padding(14.dp)) {
                        Text("${comment.author}  ·  ${comment.likes} 赞", color = MaterialTheme.colorScheme.primary)
                        Text(comment.message)
                        for (reply in comment.replies) Text("${reply.author}：${reply.message}",
                            Modifier.padding(start = 14.dp, top = 5.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                item {
                    Row {
                        TextButton({ page-- }, enabled = page > 1) { Text("上一页") }
                        TextButton({ page++ }, enabled = comments.isNotEmpty()) { Text("下一页") }
                    }
                }
            }
        }
    }
}
