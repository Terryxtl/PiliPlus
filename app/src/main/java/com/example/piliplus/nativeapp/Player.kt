package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import androidx.media3.ui.PlayerView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException

fun qualityLabel(q: Int) = mapOf(16 to "360P", 32 to "480P", 64 to "720P", 80 to "1080P")[q] ?: "画质 $q"

@Composable
fun Video(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val routeId = route.substringBefore('?').substringBefore('#')
    val identity by app.accounts.state.collectAsState()
    val account = (identity as? Identity.Signed)?.account
    // Picking another 合集 episode replaces the video in place, as upstream's intro does.
    var current by rememberSaveable(route) { mutableStateOf(routeId) }
    val id = current
    val fromRoute = id == routeId
    var chosenPart by rememberSaveable(id) { mutableIntStateOf(-1) }
    var initialPart by remember(id, account) { mutableIntStateOf(0) }
    val sharePart = chosenPart.takeIf { it >= 0 } ?: initialPart
    var full by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(if (route.option("root") != null) 1 else 0) }
    // 听视频 (upstream onlyPlayAudio): kept across parts and episodes while the page is open.
    var audioOnly by rememberSaveable { mutableStateOf(false) }
    val switchTo: (String) -> Unit = { bvid ->
        if (bvid != current && videoId(bvid) == bvid) {
            current = bvid
            chosenPart = -1
        }
    }
    // 合集, like count and copyright come from a second, non-blocking read of the view detail.
    var meta by remember { mutableStateOf<VideoMeta?>(null) }
    var season by remember { mutableStateOf<UgcSeason?>(null) }
    LaunchedEffect(id) {
        withContext(Dispatchers.Main.immediate) {
            meta = null
            val fresh = try {
                app.api.guest { videoMeta(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            meta = fresh
            // A failed read keeps the 合集 being browsed when it holds this video.
            season = if (fresh != null) fresh.season else season?.takeIf { it.contains(id) }
        }
    }
    val quality = app.prefs.getInt("quality", 32)
    val pip = (LocalActivity.current as? MainActivity)?.inPip == true
    // Side by side only while the page chrome shows; fullscreen and PiP keep the single player.
    val wide = rememberWindowLayout().twoPane && !full && !pip
    BackHandler(full) { full = false }
    Column {
        if (!full && !pip) Heading(id, back) {
            IconButton({
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "${REFERER}video/$id/?p=${sharePart + 1}")
                }
                app.startActivity(Intent.createChooser(send, "分享视频").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Icon(Icons.Default.Share, "分享视频") }
            if (signedIn() != null) TextButton({ open("share:video:$id") }) { Text("分享给联系人") }
        }
        // A cold link can arrive before the account vault has been checked. Do not read
        // guest history or create a player for the wrong owner while verification runs.
        if (identity === Identity.Checking) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        Load(id to account, {
            val detail = app.api.guest { detail(id) }
            detail to app.videoStart(detail, if (fromRoute) route else id, account)
        }) { (detail, start) ->
            SideEffect { initialPart = start.part }
            // Chapters, AI summary and segment skipping shared by the player and the 简介 tab.
            val extras = remember { VideoExtrasState() }
            // Movable so switching between the stacked and side-by-side layouts (rotation, fold,
            // fullscreen) moves the player and tab content with their state instead of rebuilding them.
            // Keyed on the video: picking another 合集 episode changes [id] in place.
            val player = remember(id) {
                movableContentOf { video: Detail, index: Int, sideBySide: Boolean ->
                    val item = video.video
                    val cid = video.parts[index].cid
                    val history = if (video.parts.size == 1) item else
                        item.copy(id = "$id#$index", title = "${item.title} · P${index + 1}")
                    key(cid) {
                        Load(cid, {
                            val position = when {
                                index == start.part && chosenPart < 0 && start.position != null -> start.position
                                !app.prefs.getBoolean("resume", true) || app.prefs.getBoolean("private", false) -> 0L
                                account != null -> 0L
                                else -> app.resumePosition(Shelf.HISTORY, history.id)
                            }
                            app.api.guest { stream(id, cid, quality, app.prefs.getBoolean("separateTracks", false)) } to position
                        }) { (stream, position) ->
                            // Parts first, then the 合集 (upstream nextPlay / prevPlay: part -> season).
                            val before = season?.neighbor(id, -1)
                            val after = season?.neighbor(id, 1)
                            Playback(stream, cid, position, history, full, { full = !full },
                                previous = when {
                                    index > 0 -> ({ chosenPart = index - 1 })
                                    before != null -> ({ switchTo(before.bvid) })
                                    else -> null
                                },
                                next = when {
                                    index < video.parts.lastIndex -> ({ chosenPart = index + 1 })
                                    after != null -> ({ switchTo(after.bvid) })
                                    else -> null
                                },
                                wide = sideBySide, extras = extras,
                                owner = account, audioOnly = audioOnly, toggleAudioOnly = { audioOnly = !audioOnly })
                        }
                    }
                }
            }
            val tabs = remember(id) {
                movableContentOf { video: Detail, index: Int, navigate: Open ->
                    val item = video.video
                    TabRow(tab) {
                        listOf("简介", "评论", "相关推荐").forEachIndexed { i, value ->
                            Tab(tab == i, { tab = i }, text = { Text(value) })
                        }
                    }
                    when (tab) {
                        0 -> Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleMedium)
                            Text(item.info, style = MaterialTheme.typography.bodySmall)
                            if (item.mid.isNotBlank()) TextButton({ navigate("user:" + item.mid) }) { Text(item.by + "  ›") }
                            val active = signedIn()
                            if (active != null) key(active) { RemoteActions(active, video) }
                            val known = meta?.takeIf { it.aid == video.aid }
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                VideoLikeButton(video.aid, known?.likes?.takeIf { it >= 0 }, navigate)
                                CacheButton(video, index, navigate)
                                Toggle(Shelf.FAVORITE, item, if (active == null) "收藏" else "本机收藏")
                                Toggle(Shelf.LATER, item, if (active == null) "稍后再看" else "本机稍后再看")
                                CoinButton(video.aid, navigate, known?.copyright)
                            }
                            if (video.parts.size > 1) {
                                var parts by remember { mutableStateOf(false) }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("选集 · ${video.parts.size} P", Modifier.weight(1f))
                                    TextButton({ parts = true }) { Text("全部分P") }
                                }
                                Choices(video.parts.mapIndexed { i, p -> "P${i + 1} ${p.name}" }, index) { chosenPart = it }
                                if (parts) VideoEpisodePanel("选集", partPanelTabs(video.parts), video.parts[index].cid.toString(), 0,
                                    { parts = false }) { picked ->
                                    video.parts.indexOfFirst { it.cid.toString() == picked.key }.takeIf { it >= 0 }?.let { chosenPart = it }
                                }
                            }
                            season?.let { s -> SeasonBar(s, id) { bvid -> switchTo(bvid) } }
                            VideoExtrasPanel(id, video.parts[index].cid, item.mid, extras)
                            VideoNotesPanel(video.aid, { ms -> if (!extras.seek(ms)) app.note("播放器尚未就绪") }, navigate)
                            Text(video.description, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
                            VideoTagRow(id, video.parts[index].cid, navigate)
                        }
                        1 -> ReplyList(video.aid, 1, navigate, Modifier.fillMaxSize(),
                            route.option("root").takeIf { fromRoute }, route.option("reply").takeIf { fromRoute })
                        else -> Feed(id, navigate, false) { app.api.related(id) }
                    }
                }
            }
            val index = chosenPart.takeIf { it in detail.parts.indices } ?: start.part
            if (wide) Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(.62f).fillMaxHeight()) { player(detail, index, true) }
                VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Column(Modifier.weight(.38f).fillMaxHeight()) { tabs(detail, index, open) }
            } else {
                player(detail, index, false)
                if (!full && !pip) tabs(detail, index, open)
            }
        }
    }
}

@Composable
fun LocalPlayer(uri: String, back: () -> Unit) {
    val app = LocalApp.current
    var full by rememberSaveable { mutableStateOf(false) }
    val pip = (LocalActivity.current as? MainActivity)?.inPip == true
    val wide = rememberWindowLayout().twoPane && !full && !pip
    BackHandler(full) { full = false }
    Column {
        if (!full && !pip) Heading("本地视频", back)
        val cacheKey = uri.takeIf { it.startsWith("cache:") }?.substringAfter(':')
        // Wide windows center the player and cap its width. The wrappers stay in every layout
        // so rotating does not rebuild the player.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = if (wide) 960.dp else Dp.Unspecified).fillMaxWidth()) {
                Load(uri, {
                    if (cacheKey == null) uri to app.resumePosition(Shelf.LOCAL, uri)
                    else app.offline.playback(cacheKey)
                }) { (source, saved) ->
                    val position = if (app.prefs.getBoolean("resume", true) && !app.prefs.getBoolean("private", false)) saved else 0L
                    Playback(Stream(listOf(source), null, 0, emptyList()), null, position, null, full,
                        { full = !full }, cacheKey = cacheKey, wide = wide)
                }
            }
        }
    }
}

// Load runs on IO. Queue reads behind any pending saves when the same video reopens.
internal suspend fun PiliApp.resumePosition(shelf: Shelf, id: String): Long {
    if (!prefs.getBoolean("resume", true) || prefs.getBoolean("private", false)) return 0
    return writes.async { library.progress(shelf, id) ?: 0L }.await()
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun Playback(stream: Stream, cid: Long?, position: Long, item: Entry?, full: Boolean,
                     fullscreen: () -> Unit, previous: (() -> Unit)? = null, next: (() -> Unit)? = null,
                     cacheKey: String? = null, wide: Boolean = false, extras: VideoExtrasState? = null,
                     owner: Active? = null, audioOnly: Boolean = false, toggleAudioOnly: (() -> Unit)? = null) {
    val app = LocalApp.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current
    val window = activity?.window
    val pip = (activity as? MainActivity)?.inPip == true
    DisposableEffect(window) {
        val original = window?.attributes?.screenBrightness ?: -1f
        onDispose { if (window != null) window.attributes = window.attributes.apply { screenBrightness = original } }
    }
    DisposableEffect(window, full) {
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val behavior = controller?.systemBarsBehavior
        if (full && controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (full && controller != null && behavior != null) {
                controller.show(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = behavior
            }
        }
    }
    var danmaku by remember { mutableStateOf(app.prefs.getBoolean("dm", true)) }
    var error by remember { mutableStateOf(false) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var quality by rememberSaveable { mutableIntStateOf(stream.quality) }
    var audio by rememberSaveable { mutableIntStateOf(0) }
    val selected = stream.select(quality.takeIf { it in stream.options } ?: stream.quality,
        audio.takeIf { it in stream.audioTracks.indices } ?: 0)
    var resize by rememberSaveable { mutableIntStateOf(0) }
    var repeat by rememberSaveable { mutableStateOf(false) }
    var autoNext by rememberSaveable { mutableStateOf(app.prefs.getBoolean("autoNext", false)) }
    val advance by rememberUpdatedState(if (autoNext && !repeat) next else null)
    val player = remember(stream) {
        app.createPlayer().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setPlaybackSpeed(speed)
            playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                app.prefs.getBoolean("auto", true)
        }
    }
    val captions = remember(player) { CaptionState() }
    val sentDanmaku = remember(player) { SentBullets() }
    var initialized by remember(player) { mutableStateOf(false) }
    LaunchedEffect(selected) {
        error = false
        player.replaceTracks(app.sourceFor(selected, item), if (initialized) player.currentPosition else position)
        initialized = true
    }
    LaunchedEffect(repeat) {
        player.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }
    // 听视频: the video track is switched off, so only the sound plays.
    LaunchedEffect(player, audioOnly) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly).build()
    }
    DisposableEffect(player, lifecycle) {
        var lastReport = Long.MIN_VALUE
        var started = false
        fun save() {
            if (!started || app.prefs.getBoolean("private", false)) return
            val ended = player.playbackState == Player.STATE_ENDED
            val offset = if (ended) 0L else player.currentPosition.coerceAtLeast(0)
            if (item == null) {
                if (cacheKey != null) app.offline.position(cacheKey, offset)
                else app.writes.launch { app.library.updateLocalPosition(stream.urls.first(), offset) }
                return
            }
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
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && started) {
                    save()
                    advance?.invoke()
                }
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && (owner == null || item == null)) save()
            }
            override fun onPlayerError(exception: PlaybackException) { error = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) started = true
                save()
            }
        }
        var session: MediaSession? = null
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START && !app.prefs.getBoolean("private", false)) {
                session = foregroundSession(context, player)
            } else if (event == Lifecycle.Event.ON_STOP) {
                player.pause()
                session?.release()
                session = null
            }
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        val periodic = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            while (true) {
                delay(if (owner == null || item == null) 5000 else 30000)
                if (player.isPlaying) save()
            }
        }
        onDispose {
            periodic.cancel()
            save()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            session?.release()
            player.release()
        }
    }
    val view = remember(player) {
        PlayerView(context).apply {
            setControllerAnimationEnabled(false)
            this.player = player
        }
    }
    Column(if (full || pip) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        val limit = LocalConfiguration.current.screenHeightDp.dp * .42f
        val area = when {
            full || pip -> Modifier.weight(1f).fillMaxWidth()
            // Side by side: as wide as the pane at 16:9, shrinking to the height left above the controls.
            wide -> Modifier.align(Alignment.CenterHorizontally).weight(1f, fill = false).aspectRatio(16f / 9f)
            else -> Modifier.fillMaxWidth().heightIn(max = limit).aspectRatio(16f / 9f, matchHeightConstraintsFirst = false)
        }
        Box(area.background(Color.Black).testTag("videoSurface")) {
            AndroidView({ view }, Modifier.matchParentSize(), update = {
                val showControls = !pip
                if (it.useController != showControls) {
                    it.useController = showControls
                    if (showControls) it.showController()
                }
                it.resizeMode = when (if (pip) 0 else resize) {
                    1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
                it.setShowSubtitleButton(cid == null)
            })
            // Leave the transport buttons and scrubber to Media3 while they are visible.
            var controls by remember(view) { mutableStateOf(view.isControllerFullyVisible) }
            DisposableEffect(view) {
                view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener {
                    controls = it == android.view.View.VISIBLE
                })
                val screen = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) { view.keepScreenOn = isPlaying }
                }
                view.keepScreenOn = player.isPlaying
                player.addListener(screen)
                onDispose {
                    player.removeListener(screen)
                    view.player = null
                }
            }
            if (!pip && !controls && !error) {
                GestureControls(player, Modifier.matchParentSize()) { view.showController() }
            }
            if (!pip && danmaku && cid != null && !error) Overlay(cid, player, sentDanmaku)
            if (!error) Captions(player, captions, controls && !pip)
            if (extras != null && cid != null && item != null)
                PlaybackExtras(player, view, extras, item.id.substringBefore('#'), cid, showPrompt = !pip && !error)
            if (audioOnly && !error && !pip) Text("听视频中", Modifier.align(Alignment.Center), color = Color.White)
            if (error && pip) Text("播放失败，请展开重试", Modifier.align(Alignment.Center), color = Color.White)
            if (error && !pip) Button({ error = false; player.prepare(); player.play() }, Modifier.align(Alignment.Center)) {
                Text("播放失败，重试")
            }
        }
        if (!pip) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(fullscreen) { Text(if (full) "退出全屏" else "全屏") }
            if (!error) PictureInPictureButton(player, view)
            if (cid != null) FilterChip(danmaku, { danmaku = !danmaku }, { Text("弹幕") })
            toggleAudioOnly?.let { FilterChip(audioOnly, it, { Text("听视频") }) }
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
            if (cid != null && item != null) {
                TrackMenu(qualityLabel(selected.quality), stream.options.map(::qualityLabel)) { quality = stream.options[it] }
                if (stream.audioTracks.isNotEmpty()) {
                    TrackMenu("音轨 · " + stream.audioTracks.getOrElse(audio) { stream.audioTracks.first() }.label,
                        stream.audioTracks.map { it.label }) { audio = it }
                }
                CaptionMenu(item.id.substringBefore('#'), cid, captions)
                DanmakuSendButton(cid, item.id.substringBefore('#'), player, sentDanmaku)
                SponsorSubmitButton(item.id.substringBefore('#'), cid, player)
                CastTarget.ugc(item.id.substringBefore('#'), cid, item.title)?.let { DlnaButton(it, player) }
            }
            val sizes = listOf("适应", "裁剪", "拉伸")
            TrackMenu(sizes[resize], sizes) { resize = it }
            FilterChip(repeat, {
                repeat = !repeat
                if (repeat && autoNext) {
                    autoNext = false
                    app.prefs.edit().putBoolean("autoNext", false).apply()
                }
            }, { Text("单集循环") })
            previous?.let { TextButton(it) { Text("上一集") } }
            next?.let {
                TextButton(it) { Text("下一集") }
                FilterChip(autoNext, {
                    autoNext = !autoNext
                    if (autoNext) repeat = false
                    app.prefs.edit().putBoolean("autoNext", autoNext).apply()
                }, { Text("自动连播") })
            }
        }
    }
}

internal data class VideoStart(val part: Int, val position: Long?)

// An explicit part or CID constrains the account history lookup. Never carry an offset
// from another part, a different account, or the guest library into signed playback.
internal fun PiliApp.videoStart(detail: Detail, route: String, account: Active?): VideoStart {
    val path = route.substringBefore('?')
    if ('@' in path && (account == null || account.profile.mid != route.option("historyMid"))) {
        return VideoStart(0, 0)
    }
    val page = path.substringAfter('#', "").substringBefore('@').toIntOrNull()
    val cid = route.option("cid")
    val requested = cid?.let { value -> detail.parts.indexOfFirst { it.cid == value }.takeIf { it >= 0 } }
        ?: page?.takeIf { it in detail.parts.indices }
    val index = requested ?: 0
    if (requested == null && (page != null || cid != null)) return VideoStart(0, 0)
    if (cid != null && detail.parts[index].cid != cid) return VideoStart(index, 0)
    route.option("seek")?.let { return VideoStart(index, it) }
    if (!prefs.getBoolean("resume", true) || prefs.getBoolean("private", false)) return VideoStart(index, 0)
    path.substringAfter('@', "").toLongOrNull()?.let { return VideoStart(index, it.coerceIn(0, MAX_POSITION)) }
    if (account == null) return VideoStart(index, null)
    val fallback = VideoStart(index, 0)
    val key = account.profile.webKey
    if (key.length < 59) return fallback
    return try {
        val params = mapOf("bvid" to detail.video.id, "cid" to detail.parts[index].cid)
        val query = signedQuery(params, key, System.currentTimeMillis() / 1000)
        val info = accounts.scoped(account) { signed("/x/player/wbi/v2?$query", it) }
        val last = info.str("last_play_cid").positiveId() ?: return fallback
        val match = detail.parts.indexOfFirst { it.cid == last }
        if (match < 0 || (requested != null && requested != match)) return fallback
        val ms = info.str("last_play_time").toLongOrNull()?.takeIf { it in 0..MAX_POSITION } ?: return fallback
        VideoStart(match, ms)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }
}
