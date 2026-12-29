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
import androidx.compose.runtime.saveable.Saver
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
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

fun qualityLabel(q: Int) = when (q) {
    6 -> "240P"
    16 -> "360P"
    32 -> "480P"
    64 -> "720P"
    74 -> "720P60"
    80 -> "1080P"
    100 -> "智能修复"
    112 -> "1080P+"
    116 -> "1080P60"
    120 -> "4K"
    125 -> "HDR"
    126 -> "杜比视界"
    127 -> "8K"
    129 -> "HDR Vivid"
    else -> "画质 $q"
}

@Composable
fun Video(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val routeId = route.substringBefore('?').substringBefore('#')
    val identity = app.accounts.state.collectAsState().value
    val account = (identity as? Identity.Signed)?.account
    // Picking another 合集 episode replaces the video in place, as upstream's intro does.
    var current by rememberSaveable(route) { mutableStateOf(routeId) }
    val id = current
    val fromRoute = id == routeId
    // SaveableStateProvider restores a covered page without checking the old inputs.
    // Validate the owner on restoration as well as resetting on a live account switch.
    val ownerMid = account?.profile?.mid ?: 0L
    val playlist = remember(ownerMid) { VideoPlaylist(app, ownerMid) }
    val playAll = route.option("playlist") == 1L && route.option("playlistOwner") == ownerMid
    val order = rememberVideoOrder(local = false, playAll = playAll)
    var chosenPart by rememberSaveable(id, account, saver = Saver<MutableIntState, LongArray>(
        save = { longArrayOf(ownerMid, it.intValue.toLong()) },
        restore = { if (it[0] == ownerMid) mutableIntStateOf(it[1].toInt()) else null }
    )) { mutableIntStateOf(-1) }
    var initialPart by remember(id, account) { mutableIntStateOf(0) }
    val sharePart = chosenPart.takeIf { it >= 0 } ?: initialPart
    var full by rememberSaveable { mutableStateOf(false) }
    val showRelated = AppSettings.related.read(app.prefs)
    var tab by rememberSaveable {
        mutableIntStateOf(if (route.option("root") != null ||
            (AppSettings.defaultComments.read(app.prefs) && AppSettings.comments.read(app.prefs))) 1 else 0)
    }
    // 听视频 (upstream onlyPlayAudio): kept across parts and episodes while the page is open.
    var audioOnly by rememberSaveable { mutableStateOf(false) }
    val seen = remember(route, account) { linkedSetOf(routeId) }
    val continuation = remember(route, account) { mutableStateOf(false) }
    val switchTo: (String) -> Unit = { bvid ->
        if (bvid != current && videoId(bvid) == bvid) {
            if (seen.size >= 128) seen.remove(seen.first())
            seen.add(bvid)
            continuation.value = false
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
    val pip by rememberUpdatedState((LocalActivity.current as? MainActivity)?.inPip == true)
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
        Load(id to identity, {
            val detail = app.api.guest { detail(id) }
            detail to app.loadVideoStart(detail, if (fromRoute) route else id, account, identity)
        }) { (detail, start) ->
            SideEffect { initialPart = start.part }
            val index = chosenPart.takeIf { it in detail.parts.indices } ?: start.part
            LaunchedEffect(playAll, playlist, id, index) {
                if (playAll) playlist.mark(id, detail.parts[index].cid)
            }
            var story by remember(index, account) { mutableStateOf<SteinPath?>(null) }
            if (detail.interactive && story == null) {
                LaunchedEffect(index, account) {
                    story = withContext(Dispatchers.IO) {
                        app.storyPath(detail, index, if (fromRoute && chosenPart < 0) route else id, account)
                    }
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Load
            }
            val visit = story?.current
            BackHandler(!full && visit?.node?.edgeId != null) { story?.previous() }
            if (visit != null) LaunchedEffect(visit, visit.attempt) { visit.load(app.api, id) }
            val activeCid = visit?.node?.cid ?: detail.parts[index].cid
            // Chapters, AI summary and segment skipping shared by the player and the 简介 tab.
            val extras = remember { VideoExtrasState() }
            // Movable so switching between the stacked and side-by-side layouts (rotation, fold,
            // fullscreen) moves the player and tab content with their state instead of rebuilding them.
            // Keyed on the video: picking another 合集 episode changes [id] in place.
            val player = remember(id, identity, playAll) {
                movableContentOf { video: Detail, index: Int, sideBySide: Boolean, path: SteinPath? ->
                    val item = video.video
                    val step = path?.current
                    val cid = step?.node?.cid ?: video.parts[index].cid
                    if (step?.node?.edgeId != null && !pip) {
                        TextButton(path::previous) { Text("上一节点") }
                    }
                    val history = if (video.parts.size == 1) item else
                        item.copy(id = "$id#$index", title = "${item.title} · P${index + 1}")
                    key(cid, step) {
                        Load(cid, {
                            val position = when {
                                step != null && !step.initial -> step.offset
                                index == start.part && chosenPart < 0 && start.position != null -> start.position
                                !app.prefs.getBoolean("resume", true) || app.prefs.getBoolean("private", false) -> 0L
                                account != null -> app.resumePosition(Shelf.HISTORY, history.id, account.profile.mid)
                                else -> app.resumePosition(Shelf.HISTORY, history.id)
                            }
                            app.videoStream(account, id, cid, quality, identity) to position
                        }) { (stream, position) ->
                            val fromList = playAll && playlist.videos.any { it.id == id }
                            val outer = if (fromList)
                                playlist.videos.map { it.id } else season?.episodes.orEmpty().map { it.bvid }
                            fun neighbor(direction: Int) = videoStep(video, index, outer, direction, order.value,
                                { chosenPart = it }, switchTo) { target ->
                                fromList || season?.episodes?.none { it.bvid == target && it.charging } != false
                            }
                            Playback(stream, cid, position, history, full, { full = !full },
                                previous = neighbor(-1), next = neighbor(1), order = order, playAll = fromList,
                                related = if (!showRelated) null else rememberRelated(id, seen, order.value == VideoOrder.RELATED) {
                                    switchTo(it)
                                    continuation.value = true
                                }, switchSource = offlineSwitch(id, cid, open),
                                continuation = continuation,
                                wide = sideBySide, extras = extras, story = path, visit = step,
                                owner = account, playbackIdentity = identity, audioOnly = audioOnly, toggleAudioOnly = { audioOnly = !audioOnly },
                                listenerQueue = if (video.interactive || app.prefs.getBoolean("private", false) ||
                                    identity.forUse(Purpose.VIDEO)?.session?.canUseApp() != true) null
                                    else { at -> open(ListenTo(5, video.aid, video.aid, cid).route + "?start=$at&owner=$ownerMid") })
                        }
                    }
                }
            }
            val tabs = remember(id, account, showRelated) {
                movableContentOf { video: Detail, index: Int, navigate: Open, cid: Long ->
                    val item = video.video
                    TabRow(if (showRelated || tab != 2) tab else 0) {
                        listOf("简介", "评论", "相关推荐").take(if (showRelated) 3 else 2).forEachIndexed { i, value ->
                            Tab(tab == i, { tab = i }, text = { Text(value) })
                        }
                    }
                    when (if (showRelated || tab != 2) tab else 0) {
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
                                if (cid == video.parts[index].cid) {
                                    CacheButton(video, index, navigate)
                                    season?.takeIf { it.contains(item.id) }?.let { CollectionCacheButton(it, item.id, navigate) }
                                }
                                Toggle(Shelf.FAVORITE, item, if (active == null) "收藏" else "本机收藏")
                                Toggle(Shelf.LATER, item, if (active == null) "稍后再看" else "本机稍后再看")
                                CoinButton(video.aid, navigate, known?.copyright)
                                PlaylistButtons(playlist, item, navigate)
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
                            VideoExtrasPanel(id, cid, item.mid, extras)
                            VideoNotesPanel(video.aid, { ms -> if (!extras.seek(ms)) app.note("播放器尚未就绪") }, navigate)
                            VideoIntroduction(video.description)
                            VideoTagRow(id, cid, navigate)
                        }
                        1 -> ReplyList(video.aid, 1, navigate, Modifier.fillMaxSize(),
                            route.option("root").takeIf { fromRoute }, route.option("reply").takeIf { fromRoute }, ownerMid = item.mid.toLongOrNull() ?: 0L,
                            introduction = video.description)
                        else -> {
                            val reader = purposeReader()
                            Feed(id to reader, navigate, false) { reader.read { relatedFor(id, app.relatedRules(account)) } }
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalReplyFrames provides remember(id, account) { ReplyFrames() }) {
                if (wide) Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(.62f).fillMaxHeight()) { player(detail, index, true, story) }
                    VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Column(Modifier.weight(.38f).fillMaxHeight()) { tabs(detail, index, open, activeCid) }
                } else {
                    player(detail, index, false, story)
                    if (!full && !pip) tabs(detail, index, open, activeCid)
                }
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
        // Wide windows center the player and cap its width. The wrappers stay in every layout
        // so rotating does not rebuild the player.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = if (wide) 960.dp else Dp.Unspecified).fillMaxWidth()) {
                Load(uri, {
                    uri to app.resumePosition(Shelf.LOCAL, uri)
                }) { (source, saved) ->
                    val position = if (app.prefs.getBoolean("resume", true) && !app.prefs.getBoolean("private", false)) saved else 0L
                    Playback(Stream(listOf(source), null, 0, emptyList()), null, position, null, full,
                        { full = !full }, wide = wide)
                }
            }
        }
    }
}

// Load runs on IO. Queue reads behind any pending saves when the same video reopens.
internal suspend fun PiliApp.resumePosition(shelf: Shelf, id: String, owner: Long = 0): Long {
    if (!prefs.getBoolean("resume", true) || prefs.getBoolean("private", false)) return 0
    return writes.async { library.progress(shelf, id, owner) ?: 0L }.await()
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Playback(stream: Stream, cid: Long?, position: Long, item: Entry?, full: Boolean,
                     fullscreen: () -> Unit, previous: (() -> Unit)? = null, next: (() -> Unit)? = null,
                     cacheKey: String? = null, wide: Boolean = false, extras: VideoExtrasState? = null,
                     owner: Active? = null, audioOnly: Boolean = false, toggleAudioOnly: (() -> Unit)? = null,
                     story: SteinPath? = null, visit: SteinVisit? = null,
                     episode: EpisodeMedia? = null, refreshEpisode: (() -> Unit)? = null,
                     cycleStart: (() -> Unit)? = null, playAll: Boolean = false,
                     order: MutableState<VideoOrder>? = null, related: (() -> Unit)? = null,
                     cached: List<CachedCaption> = emptyList(), cachedDm: List<Bullet> = emptyList(),
                     switchSource: ((Long) -> Unit)? = null,
                     continuation: MutableState<Boolean>? = null,
                     playbackIdentity: Identity? = null,
                     cachedItem: OfflineItem? = null,
                     listenerQueue: ((Long) -> Unit)? = null) {
    val app = LocalApp.current
    val context = LocalContext.current
    val progressQueue = if (cacheKey != null) app.offline else null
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
    var failure by remember { mutableStateOf<String?>(null) }
    val error = failure != null
    var locked by remember(full) { mutableStateOf(false) }
    BackHandler(locked) { locked = false }
    val immersive by rememberUpdatedState(full || pip || audioOnly)
    val exitFull by rememberUpdatedState(full && !pip)
    val toggleFull by rememberUpdatedState(fullscreen)
    var speed by rememberSaveable { mutableFloatStateOf(AppSettings.speed.read(app.prefs)) }
    var quality by rememberSaveable { mutableIntStateOf(stream.quality) }
    var preferredAudio by rememberSaveable { mutableIntStateOf(app.prefs.getInt("preferredAudioQuality", 0)) }
    val audio = stream.audioTracks.indexOfFirst { it.id == preferredAudio }.coerceAtLeast(0)
    var codec by rememberSaveable { mutableStateOf(app.prefs.getString("preferredVideoCodec", "AVC")) }
    val selected = stream.select(quality.takeIf { it in stream.options } ?: stream.quality,
        audio.takeIf { it in stream.audioTracks.indices } ?: 0,
        VideoCodec.entries.firstOrNull { it.name == codec })
    var clipMode by remember { mutableStateOf(SkipAction.entries.firstOrNull {
        it.name == app.prefs.getString("episodeSkip", null)
    } ?: SkipAction.PROMPT) }
    var resize by rememberSaveable { mutableIntStateOf(0) }
    val preferences = rememberSettings(app.prefs)
    fun rememberChoice() = !app.prefs.getBoolean("private", false) && !AppSettings.temporaryPlayer.read(preferences)
    val mode = order ?: rememberVideoOrder(local = cid == null, playAll = false)
    fun chooseMode(chosen: VideoOrder) {
        mode.value = chosen
        if (rememberChoice()) app.saveVideoOrder(chosen, local = cid == null)
    }
    val cycle = mode.value == VideoOrder.CYCLE
    val forward = next ?: cycleStart.takeIf { cycle }
    val repeat = mode.value == VideoOrder.SINGLE || (cycle && forward == null && episode == null)
    var endedAtChoice by remember { mutableStateOf(false) }
    val advance by rememberUpdatedState(when {
        !mode.value.advances || repeat -> null
        forward != null -> ({
            forward()
            // Auto-play controls new detail pages. An already playing queue keeps playing.
            if (story == null) continuation?.value = true
        })
        mode.value == VideoOrder.RELATED -> related
        else -> null
    })
    val player = remember(stream) {
        app.createPlayer().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setPlaybackSpeed(speed)
            playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                (episode != null || continuation?.value == true || app.prefs.getBoolean("auto", true))
        }
    }
    LaunchedEffect(player) { continuation?.value = false }
    val session = remember(player) { VideoSession(app, player) }
    val captions = remember(player) { CaptionState() }
    val sentDanmaku = remember(player) { SentBullets() }
    var initialized by remember(player) { mutableStateOf(false) }
    LaunchedEffect(selected) {
        failure = null
        player.replaceTracks(app.sourceFor(selected, item), if (initialized) player.currentPosition else position)
        initialized = true
    }
    LaunchedEffect(repeat) {
        player.repeatMode = if (repeat && story == null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }
    // 听视频: the video track is switched off, so only the sound plays.
    LaunchedEffect(player, audioOnly) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly).build()
    }
    DisposableEffect(player, lifecycle) {
        val bound = playbackIdentity ?: app.accounts.state.value
        val progress = if (item != null && cid != null && (episode == null || episode.seasonId > 0) &&
            (!item.id.isCourseRoute() || episode?.episode?.aid != null))
            app.accounts.playbackOwner(owner, Purpose.HISTORY, bound)?.let { PlaybackReports(app, it, item.id.substringBefore('#'), cid, episode) } else null
        var started = false
        fun save() {
            if (!started || app.prefs.getBoolean("private", false)) return
            val ended = player.playbackState == Player.STATE_ENDED
            val offset = if (ended) 0L else player.currentPosition.coerceAtLeast(0)
            if (item == null) {
                if (cacheKey != null) {
                    if (app.prefs.getBoolean("resume", true)) progressQueue?.position(cacheKey, offset)
                }
                else app.writes.launch { app.library.updateLocalPosition(stream.urls.first(), offset) }
                return
            }
            if (visit != null) story?.checkpoint(visit, offset)
            if (owner == null) {
                // Branch offsets cannot be restored from the guest shelf's root part route.
                if (bound is Identity.Guest && app.accounts.state.value === bound) {
                    if (visit?.node?.edgeId == null) app.writes.launch { app.library.put(Shelf.HISTORY, item, offset) }
                    progress?.save(if (ended) -1 else offset / 1000)
                }
                return
            }
            if (visit?.node?.edgeId == null && (app.accounts.state.value as? Identity.Signed)?.account === owner)
                app.writes.launch { app.library.put(Shelf.HISTORY, item, offset, owner.profile.mid) }
            progress?.save(if (ended) -1 else offset / 1000)
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState != Player.STATE_ENDED) endedAtChoice = false
                else if (started || story != null) {
                    save()
                    locked = false
                    if (story != null) endedAtChoice = true
                    else if (advance != null) advance?.invoke()
                    else if (exitFull && app.prefs.getBoolean("enableAutoExit", true)) toggleFull()
                }
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && (owner == null || item == null)) save()
            }
            override fun onPlayerError(exception: PlaybackException) {
                locked = false
                failure = exception.playerMessage()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && !started) {
                    started = true
                    if (!immersive && app.prefs.getBoolean("enableAutoEnter", false)) toggleFull()
                }
                save()
            }
        }
        lifecycle.addObserver(session)
        player.addListener(listener)
        val periodic = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            while (true) {
                delay(5000)
                if (player.isPlaying) save()
            }
        }
        onDispose {
            periodic.cancel()
            save()
            lifecycle.removeObserver(session)
            player.removeListener(listener)
            session.release()
            player.release()
        }
    }
    val view = remember(player) {
        PlayerView(context).apply {
            setControllerAnimationEnabled(false)
            this.player = player
        }
    }
    val portrait = playerPortrait(player)
    if (full && !pip && !audioOnly) FullscreenOrientation(AppSettings.orientation.read(preferences), portrait)
    val expanded = portrait == true && AppSettings.expandPortrait.read(preferences)
    val timeout = if (AppSettings.longControls.read(preferences)) 30_000 else 5_000
    AutomaticPip(player, view, !audioOnly && !error)
    BindReplyFrame(view, audioOnly)
    Column(if (full || pip) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        val limit = LocalConfiguration.current.screenHeightDp.dp * .42f
        val area = when {
            full || pip -> Modifier.weight(1f).fillMaxWidth()
            expanded && wide -> Modifier.align(Alignment.CenterHorizontally).weight(1f, fill = false).aspectRatio(9f / 16f)
            expanded -> Modifier.fillMaxWidth().aspectRatio(1f)
            // Side by side: as wide as the pane at 16:9, shrinking to the height left above the controls.
            wide -> Modifier.align(Alignment.CenterHorizontally).weight(1f, fill = false).aspectRatio(16f / 9f)
            else -> Modifier.fillMaxWidth().heightIn(max = limit).aspectRatio(16f / 9f, matchHeightConstraintsFirst = false)
        }
        val keys = !pip && !error && !endedAtChoice && !locked && AppSettings.playbackKeys.read(preferences)
        Box(area.background(Color.Black).testTag("videoSurface")
            .playbackKeys(player, keys, fullscreen,
                if (cid != null || cachedDm.isNotEmpty()) ({ danmaku = !danmaku }) else null,
                previous, forward, AppSettings.doubleSeconds.read(preferences) * 1000L)) {
            AndroidView({ view }, Modifier.matchParentSize(), update = {
                val showControls = !pip && !locked
                if (it.controllerShowTimeoutMs != timeout) it.controllerShowTimeoutMs = timeout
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
            if (!pip && !locked && !controls && !error) {
                GestureControls(player, Modifier.matchParentSize(), full, fullscreen) { view.showController() }
            }
            if (!pip && !error && !controls) BottomProgress(player, AppSettings.bottomProgress.read(preferences), full)
            if (full && controls && !pip && !locked && AppSettings.batteryLevel.read(preferences)) BatteryIndicator()
            if ((!pip || !AppSettings.pipHideDm.read(preferences)) && danmaku && !error) {
                DmViewport(player, full, if (pip) 0 else resize) {
                    if (cid != null) Overlay(cid, player, sentDanmaku)
                    else if (cachedDm.isNotEmpty()) OfflineBullets(cachedDm, player)
                }
            }
            if (!error) Captions(player, captions, controls && !pip, full, !pip && !locked)
            if (extras != null && cid != null && item != null)
                PlaybackExtras(player, view, extras, item.id.substringBefore('#'), cid, showPrompt = !pip && !locked && !error)
            if (episode != null) EpisodeSkip(player, episode.clips, clipMode, !pip && !locked && !error)
            if (audioOnly && !error && !pip) Text("听视频中", Modifier.align(Alignment.Center), color = Color.White)
            if (error && pip) Text("播放失败，请展开重试", Modifier.align(Alignment.Center), color = Color.White)
            if (error && !pip) Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .8f)),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(failure.orEmpty(), color = Color.White)
                Button({
                    if (refreshEpisode != null) refreshEpisode()
                    else { failure = null; player.prepare(); player.play() }
                }) { Text("播放失败，重试") }
            }
            if (full && !pip && !error && !endedAtChoice && app.prefs.getBoolean("showFsLockBtn", true)) {
                FilledTonalButton({ locked = !locked }, Modifier.align(Alignment.CenterStart)) {
                    Text(if (locked) "解锁" else "锁定")
                }
            }
            if (!error && !endedAtChoice && !locked && !pip && !audioOnly && story != null && visit != null)
                SteinPrompt(story, visit, player)
            if (!error && endedAtChoice && story != null && visit != null)
                SteinEnd(story, visit, player, pip, repeat, advance)
        }
        if (!pip && !locked) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(fullscreen) { Text(if (full) "退出全屏" else "全屏") }
            if (!error) PictureInPictureButton(player, view)
            if (full && !audioOnly && !error && episode == null && cid != null &&
                AppSettings.screenshot.read(preferences) && !AppSettings.incognito.read(preferences)) {
                LocalReplyFrames.current?.let { FrameExport(it) }
            }
            if (cid != null || cachedDm.isNotEmpty()) FilterChip(danmaku, { danmaku = !danmaku }, { Text("弹幕") })
            toggleAudioOnly?.let { FilterChip(audioOnly, it, { Text("听视频") }) }
            listenerQueue?.let { launch ->
                TextButton({ launch(player.currentPosition.coerceAtLeast(0L)) }) { Text("听视频列表") }
            }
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
                val codecs = stream.videoTracks.filter { it.id == selected.quality }.mapNotNull { it.codec }
                selected.videoCodec?.let { current ->
                    TrackMenu("编码 · ${current.name}", codecs.map { it.name }) {
                        codec = codecs[it].name
                        if (rememberChoice())
                            app.prefs.edit().putString("preferredVideoCodec", codec).apply()
                    }
                }
                if (stream.audioTracks.isNotEmpty()) {
                    TrackMenu("音轨 · " + stream.audioTracks.getOrElse(audio) { stream.audioTracks.first() }.label,
                        stream.audioTracks.map { it.label }) {
                        preferredAudio = stream.audioTracks[it].id
                        if (rememberChoice())
                            app.prefs.edit().putInt("preferredAudioQuality", preferredAudio).apply()
                    }
                }
                if (episode == null) {
                    val bvid = item.id.substringBefore('#')
                    CaptionMenu(bvid, cid, captions, player.volume == 0f)
                    DanmakuSendButton(cid, bvid, player, sentDanmaku)
                    SponsorSubmitButton(bvid, cid, player)
                    CastTarget.ugc(bvid, cid, item.title)?.let { DlnaButton(it, player) }
                } else {
                    episode.episode.bvid?.let { CaptionMenu(it, cid, captions, player.volume == 0f) }
                    if (episode.clips.isNotEmpty()) {
                        TrackMenu("片头片尾 · ${clipMode.label}", SkipAction.entries.map { it.label }) {
                            clipMode = SkipAction.entries[it]
                            if (rememberChoice())
                                app.prefs.edit().putString("episodeSkip", clipMode.name).apply()
                        }
                    }
                    if (!item.id.isCourseRoute()) CastTarget.pgc(episode.episode.id, cid, item.title)?.let { DlnaButton(it, player) }
                }
            }
            if (!app.prefs.getBoolean("private", false) && audioServiceDeclared(app)) {
                FilterChip(session.background, session::toggleBackground, { Text("后台播放") })
            }
            val sizes = listOf("适应", "裁剪", "拉伸")
            TrackMenu(sizes[resize], sizes) { resize = it }
            FilterChip(repeat, {
                chooseMode(if (repeat) VideoOrder.PAUSE else VideoOrder.SINGLE)
            }, { Text("单集循环") })
            previous?.let { TextButton(it) { Text("上一集") } }
            forward?.let { TextButton(it) { Text("下一集") } }
            if (!playAll && cid != null && (next != null || cycleStart != null || previous != null)) {
                FilterChip(cycle, { chooseMode(if (cycle) VideoOrder.PAUSE else VideoOrder.CYCLE) },
                    { Text("列表循环") })
            }
            VideoOrderMenu(mode.value, local = cid == null, allowRelated = related != null, choose = ::chooseMode)
            OfflineCaptionMenu(cached, captions, player.volume == 0f)
            if (cachedItem != null) OfflineTimeline(cachedItem, player)
            switchSource?.let { SwitchPlaybackSource(player, cacheKey != null, it) }
        }
    }
}
