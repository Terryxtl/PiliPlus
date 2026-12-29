package com.example.piliplus.nativeapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// J1 · 音频 (upstream lib/pages/audio): cover and details, progress, play/pause, previous/next,
// play mode (播完暂停/顺序播放/单个循环/列表循环), speed, the uploader's songs as the queue (tap to play,
// remove, load more, 排序), 定时关闭, 收藏 and the comment area (type 14). Wide windows put the player
// beside the queue.
// Background playback needs AudioPlaybackService in the manifest; until it is declared, the page
// pauses when the app leaves the foreground, like the video player.

/** The queue: the start song plus the uploader's songs, loaded page by page. */
@Stable
internal class AudioQueue(start: AudioSong, initial: ListenPage? = null) {
    val uid = start.uid
    val items = mutableStateListOf(start)
    /** Songs in the order they were loaded; [items] is this list in [order]. */
    private val source = mutableListOf(start)
    var order by mutableStateOf(AudioOrder.NORMAL)
        private set
    private var seed = 0L
    var index by mutableIntStateOf(0)
        private set
    var loaded by mutableIntStateOf(0)
        private set
    /** Pages the page wants loaded; raising it starts the next request. */
    var wanted by mutableIntStateOf(if (start.uid > 0) 1 else 0)
    var more by mutableStateOf(start.uid > 0)
        private set
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)

    val current: AudioSong get() = items[index.coerceIn(items.indices)]

    var previous by mutableStateOf<String?>(null)
        private set
    private var after: String? = null
    private val seen = mutableSetOf<String>()
    var pending by mutableStateOf<ListenerRequest?>(null)
        private set
    private val removed = mutableSetOf<String>()
    init {
        if (initial != null) {
            wanted = 0
            applyPage(initial, ListenerRequest(null, false, order))
        }
    }

    fun loadBefore() {
        if (pending == null && previous != null) pending = ListenerRequest(previous, true, order)
    }

    fun applyPage(page: ListenPage, request: ListenerRequest) {
        val playing = current
        val anchor = request.cursor == null
        if (anchor) {
            require(page.tracks.any { it.route == playing.route })
            seen.clear()
            order = request.order
        } else seen += requireNotNull(request.cursor)
        val tracks = page.tracks.filterNot { it.route in removed }
        val combined = when {
            anchor -> tracks
            request.before -> tracks + items
            else -> items + tracks
        }.distinctBy { it.route }
        val selected = combined.indexOfFirst { it.route == playing.route }
        check(selected >= 0)
        items.clear()
        items.addAll(combined)
        index = selected
        if (anchor || request.before) previous = page.previous?.takeUnless { it in seen }
        if (anchor || !request.before) after = page.next?.takeUnless { it in seen }
        more = after != null
        pending = null
        error = null
    }

    /**
     * Adds a page. When the first page holds the playing song, the list takes the page's order with
     * the song at its own place; otherwise the song stays first and new songs follow.
     */
    fun merge(page: AudioQueuePage) {
        val playing = current
        if (loaded == 0 && page.items.any { it.id == playing.id }) {
            val ordered = page.items.distinctBy { it.id }.map { if (it.id == playing.id) playing else it }
            source.clear()
            source.addAll(ordered)
        } else {
            source.addAll(page.items.distinctBy { it.id }.filter { song -> source.none { it.id == song.id } })
        }
        arrange(playing)
        loaded++
        more = page.more && page.items.isNotEmpty()
    }

    private fun arrange(playing: AudioSong) {
        val arranged = arrangeAudio(source, order, seed)
        items.clear()
        items.addAll(arranged)
        index = arranged.indexOfFirst { it.id == playing.id }.coerceAtLeast(0)
    }

    /** Shows the queue in [target] order; the playing song keeps playing. 随机 shuffles again each time. */
    fun reorder(target: AudioOrder) {
        if (target == order && target != AudioOrder.RANDOM) return
        val playing = current
        if (playing.listener != null) {
            if (pending == null) pending = ListenerRequest(null, false, target)
            return
        }
        order = target
        if (target == AudioOrder.RANDOM) seed = System.nanoTime()
        arrange(playing)
    }

    fun requestMore() {
        if (!more || loading || error != null) return
        if (current.listener == null) wanted = loaded + 1
        else if (pending == null) pending = ListenerRequest(after, false, order)
    }

    fun select(target: Int) {
        if (target !in items.indices || target == index) return
        index = target
        // Upstream loads the next page when playback reaches the last loaded song.
        if (target == items.lastIndex && more) requestMore()
    }

    /** Removes a song that is not playing. */
    fun remove(target: Int) {
        if (target == index || target !in items.indices) return
        val song = items.removeAt(target)
        if (song.listener != null) removed += song.route
        else source.removeAll { it.id == song.id }
        if (target < index) index -= 1
    }
}

/** Holds the page's session for [AudioPlaybackService] while the audio page is open. */
internal object AudioHub {
    @Volatile var session: MediaSession? = null
}

/**
 * Keeps the audio page playing with a media notification while the app is in the background.
 * It never creates players or loads URLs: it only exposes the session the open audio page
 * registered in [AudioHub], which is built with the same restricted commands as the video player.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioPlaybackService : MediaSessionService() {
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = AudioHub.session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AudioHub.session?.let { if (!isSessionAdded(it)) addSession(it) }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AudioHub.session?.player?.pause()
        stopSelf()
    }
}

/** Whether the integrator has declared [AudioPlaybackService] in the manifest. */
internal fun audioServiceDeclared(context: Context): Boolean = try {
    @Suppress("DEPRECATION")
    context.packageManager.getServiceInfo(ComponentName(context, AudioPlaybackService::class.java), 0)
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}

private fun audioDate(seconds: Long): String =
    if (seconds <= 0) "" else SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(seconds * 1000))

@Composable
fun AudioPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val id = audioId(route)
    val listener = ListenTo.parse(route)
    val privateMode = app.prefs.getBoolean("private", false)
    val identity by app.accounts.state.collectAsState()
    val active = (identity as? Identity.Signed)?.account
    // An explicit video grant also works with a guest main. It never grants access to personal audio lists.
    val owner = if (listener?.video == true) identity.forUse(Purpose.VIDEO) else active
    val purpose = if (listener?.video == true) Purpose.VIDEO else null
    var playing by remember(route, active, owner) { mutableStateOf<AudioSong?>(null) }
    Column(Modifier.fillMaxSize()) {
        Heading("音频", back) {
            playing?.let { song ->
                if (!privateMode && listener == null && active?.session?.canUseApp() == true)
                    TextButton({ open(ListenTo(3, song.id, song.id, song.id).route) }) { Text("在线列表") }
                if (listener?.video == true) TextButton({ song.bvid?.let { open("share:video:$it") } }) {
                    Text("分享给联系人")
                } else AudioShare(song, open)
            }
        }
        if (listener != null) {
            if (privateMode) Text("无痕模式下无法使用账号在线列表", Modifier.padding(16.dp))
            else if (owner == null || !owner.session.canUseApp()) {
                Text(if (listener.video) "请先为视频取流选择已授权的客户端账号" else "在线列表需要客户端登录",
                    Modifier.padding(16.dp))
                TextButton({ open(if (listener.video) "accounts" else "login") }) { Text("账号管理") }
            } else Load(listener to owner, {
                app.accounts.inboxRequest(owner, purpose) { listenerPage(it, listener, AudioOrder.NORMAL, null) }
            }) { page ->
                val start = page.tracks.first { it.listener == listener }
                val offset = route.option("start")?.takeIf { route.option("owner") == (active?.profile?.mid ?: 0L) }
                key(active) { AudioScreen(start, open, page, owner, offset) { playing = it } }
            }
        } else if (id == null) Text("无效的音频链接", Modifier.padding(16.dp))
        else Load(id, { app.api.guest { audioSong(id) } }) { song ->
            key(active) { AudioScreen(song, open) { playing = it } }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun AudioScreen(start: AudioSong, open: Open, initial: ListenPage? = null,
                        owner: Active? = null, offset: Long? = null, onCurrent: (AudioSong) -> Unit) {
    val app = LocalApp.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val layout = rememberWindowLayout()
    val queue = remember(start.route) { AudioQueue(start, initial) }
    val main = signedIn()
    val purpose = if (start.listener?.video == true) Purpose.VIDEO else null
    var mode by remember { mutableStateOf(AudioMode.of(app.prefs.getInt("audioPlayMode", AudioMode.ORDER.ordinal))) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    val player = remember {
        app.createPlayer().apply {
            if (initial != null) trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
        }
    }
    val current = queue.current
    LaunchedEffect(current) { onCurrent(current) }

    val request = queue.pending
    LaunchedEffect(request, queue.attempt) {
        if (request == null || owner == null) return@LaunchedEffect
        val anchor = requireNotNull(queue.current.listener)
        queue.loading = true
        queue.error = null
        try {
            val page = withContext(Dispatchers.IO) {
                app.accounts.inboxRequest(owner, purpose) { listenerPage(it, anchor, request.order, request.cursor) }
            }
            queue.applyPage(page, request)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { queue.error = e.readable() }
        finally { queue.loading = false }
    }

    // Queue pages, one request per raise of `wanted` (or retry).
    LaunchedEffect(queue, queue.wanted, queue.attempt) {
        if (initial != null || !queue.more || queue.loaded >= queue.wanted || queue.uid <= 0) return@LaunchedEffect
        queue.loading = true
        queue.error = null
        try {
            val page = app.api.guest { audioQueue(queue.uid, queue.loaded + 1) }
            queue.merge(page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            queue.error = e.readable()
        } finally {
            queue.loading = false
        }
    }

    // The stream for the current song. The first song follows the 自动播放 setting; later ones play.
    var streamError by remember { mutableStateOf<String?>(null) }
    var streamAttempt by remember { mutableIntStateOf(0) }
    var first by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    // Keep the actual loaded item separate from the selected row during an asynchronous switch.
    var loaded by remember { mutableStateOf<Entry?>(null) }
    var started by remember { mutableStateOf(false) }
    val identity by app.accounts.state.collectAsState()
    fun checkpoint() {
        val entry = loaded ?: return
        if (!started || app.prefs.getBoolean("private", false)) return
        val now = app.accounts.state.value
        if (main == null && now !is Identity.Guest || main != null && (now as? Identity.Signed)?.account !== main) return
        if (purpose != null && now.forUse(purpose) !== owner) return
        val at = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition.coerceAtLeast(0L)
        val mid = main?.profile?.mid ?: 0L
        app.writes.launch { app.library.put(Shelf.HISTORY, entry, at, mid) }
    }
    LaunchedEffect(current.route, streamAttempt, identity) {
        checkpoint()
        loaded = null
        started = false
        streamError = null
        player.stop()
        player.clearMediaItems()
        position = 0L
        duration = 0L
        try {
            if (identity === Identity.Checking) return@LaunchedEffect
            val target = current.listener
            val stream = if (target == null) {
                val url = app.api.guest { audioStream(current.id) }
                Stream(listOf(url), null, 0, emptyList())
            } else {
                if (target.video) {
                    val detail = app.api.guest { detail(requireNotNull(current.bvid)) }
                    if (detail.aid != target.oid || detail.video.id != current.bvid || detail.interactive ||
                        detail.parts.none { it.cid == target.part }) throw AccountFailure("该分段不支持听视频")
                }
                val preferred = app.prefs.getInt("preferredAudioQuality", 0)
                withContext(Dispatchers.IO) {
                    app.accounts.inboxRequest(requireNotNull(owner), purpose) { listenerStream(it, target, preferred) }
                }
            }
            val entry = Entry(current.route, current.title, current.cover, current.author)
            val resume = if (first && offset != null && offset > 0L) offset else
                app.resumePosition(Shelf.HISTORY, entry.id, main?.profile?.mid ?: 0L)
            val startAt = resume.takeIf { it > 0 && (current.duration <= 0 || it / 1000 < current.duration) } ?: 0L
            player.setMediaSource(app.sourceFor(stream, entry), startAt)
            loaded = entry
            player.setPlaybackSpeed(speed)
            player.prepare()
            player.playWhenReady = if (first) app.prefs.getBoolean("auto", true) &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) else true
            first = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            streamError = e.readable()
        }
    }

    // 定时关闭: page-scoped like upstream's service, which resets when the audio page closes.
    val activity = LocalActivity.current
    var sleepMinutes by remember { mutableIntStateOf(0) }
    var sleepEnd by remember { mutableLongStateOf(0L) }
    var sleepWait by remember { mutableStateOf(false) }
    var sleepAction by remember { mutableStateOf(SleepAction.PAUSE) }
    var sleepWaiting by remember { mutableStateOf(false) }
    var sleepDialog by remember { mutableStateOf(false) }
    fun endSleep() {
        sleepWaiting = false
        sleepMinutes = 0
        sleepEnd = 0L
        when (sleepAction) {
            SleepAction.PAUSE -> {
                player.pause()
                app.note("定时时间已到，已暂停")
            }
            SleepAction.EXIT -> activity?.finishAndRemoveTask()
        }
    }
    fun startSleep(minutes: Int) {
        sleepWaiting = false
        sleepMinutes = minutes.coerceAtLeast(0)
        if (sleepMinutes == 0) {
            sleepEnd = 0L
            app.note("取消定时关闭")
        } else {
            sleepEnd = SystemClock.elapsedRealtime() + sleepMinutes * 60_000L
            app.note("设置 ${sleepLabel(sleepMinutes)} 后定时关闭")
        }
    }
    LaunchedEffect(sleepEnd) {
        val end = sleepEnd
        if (end <= 0L) return@LaunchedEffect
        delay((end - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        sleepEnd = 0L
        val now = player.isPlaying
        when {
            // 额外等待音频播放完毕: the end of the track finishes it.
            now && sleepWait -> sleepWaiting = true
            now || sleepAction == SleepAction.EXIT -> endSleep()
            else -> sleepMinutes = 0
        }
    }

    val currentMode by rememberUpdatedState(mode)
    DisposableEffect(player, lifecycle) {
        val session = if (app.prefs.getBoolean("private", false)) null else foregroundSession(app, player)
        var background = false
        if (session != null && audioServiceDeclared(app)) {
            AudioHub.session = session
            background = try {
                app.startService(Intent(app, AudioPlaybackService::class.java))
                true
            } catch (_: Exception) {
                // Starting a service is refused while the app is in the background.
                false
            }
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) started = true else if (player.playbackState != Player.STATE_ENDED) checkpoint()
                playing = isPlaying
                position = player.currentPosition.coerceAtLeast(0)
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                position = newPosition.positionMs.coerceAtLeast(0)
                if (reason == Player.DISCONTINUITY_REASON_SEEK && loaded != null && position > 0) {
                    started = true
                    checkpoint()
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
                if (playbackState != Player.STATE_ENDED) return
                checkpoint()
                if (sleepWaiting) {
                    endSleep()
                    return
                }
                val next = audioNext(queue.index, queue.items.size, currentMode, manual = false) ?: return
                if (next == queue.index) {
                    player.seekTo(0)
                    player.play()
                } else queue.select(next)
            }
            override fun onPlayerError(error: PlaybackException) {
                streamError = "播放失败，请检查网络后重试"
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                checkpoint()
                if (!background) player.pause()
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            checkpoint()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            if (AudioHub.session === session) AudioHub.session = null
            if (background) runCatching { app.stopService(Intent(app, AudioPlaybackService::class.java)) }
            session?.release()
            player.release()
        }
    }

    // Position only needs polling while playing; state changes come from the listener above.
    LaunchedEffect(playing, loaded) {
        while (playing && isActive) {
            delay(15_000)
            checkpoint()
        }
    }
    LaunchedEffect(player, playing) {
        while (playing && isActive) {
            position = player.currentPosition.coerceAtLeast(0)
            delay(250)
        }
        position = player.currentPosition.coerceAtLeast(0)
    }
    val total = duration.takeIf { it > 0 } ?: current.duration * 1000

    val controls = @Composable {
        if (streamError != null) Failure(streamError!!) { streamAttempt++ }
        AudioControls(player, position, total, playing, mode, {
            mode = it
            app.prefs.edit().putInt("audioPlayMode", it.ordinal).apply()
        }, speed, {
            speed = it
            player.setPlaybackSpeed(it)
        }, previous = if (queue.index > 0) ({ queue.select(queue.index - 1) }) else null,
            next = audioNext(queue.index, queue.items.size, mode, manual = true)?.let { target -> { queue.select(target) } })
        AudioTools(queue, current, sleepMinutes, { sleepDialog = true }, open) {
            AudioPlayerInfo(player, position, total, current)
        }
    }
    if (sleepDialog) SleepTimerDialog(sleepMinutes, sleepWait, sleepAction, { startSleep(it) }, { sleepWait = it },
        { sleepAction = it }) { sleepDialog = false }

    val tabs = if (layout.twoPane) listOf("播放列表", "评论") else listOf("播放列表", "简介", "评论")
    var tab by rememberSaveable { mutableStateOf("播放列表") }
    val shown = tab.takeIf { it in tabs } ?: tabs.first()
    TwoPane(layout, primaryWeight = .55f, primary = { pane ->
        if (layout.twoPane) Column(pane.padding(horizontal = 16.dp)) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally) {
                AudioCover(current.cover, 200)
                Text(current.title, Modifier.fillMaxWidth().padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                AudioDetails(current, open)
            }
            controls()
        } else Column(pane.padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AudioCover(current.cover, 64)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(current.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    if (current.author.isNotEmpty()) Text(current.author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            controls()
        }
    }, secondary = { pane ->
        Column(pane) {
            TabRow(tabs.indexOf(shown)) {
                tabs.forEach { name -> Tab(shown == name, { tab = name }, text = { Text(name) }) }
            }
            when (shown) {
                "播放列表" -> AudioQueueList(queue, Modifier.fillMaxSize())
                "简介" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    Text(current.title, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                    AudioDetails(current, open)
                }
                else -> key(current.id) { ReplyList(current.id, if (current.listener?.video == true) 1 else 14, open, Modifier.fillMaxSize()) }
            }
        }
    })
}

@Composable
private fun AudioCover(url: String, edge: Int) {
    val shape = RoundedCornerShape(if (edge > 100) 12.dp else 8.dp)
    if (url.isEmpty()) Box(Modifier.size(edge.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant))
    else AsyncImage(url, "音频封面", Modifier.size(edge.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
        contentScale = ContentScale.Crop)
}

/** Uploader, counts, date, au id, 看MV and the description. */
@Composable
private fun AudioDetails(song: AudioSong, open: Open) {
    Column(Modifier.fillMaxWidth()) {
        if (song.author.isNotEmpty()) {
            if (song.uid > 0) TextButton({ open("user:${song.uid}") }) { Text(song.author + "  ›") }
            else Text(song.author, Modifier.padding(vertical = 8.dp))
        }
        val meta = listOfNotNull(
            song.plays.takeIf { it >= 0 }?.let { "${audioCount(it)} 播放" },
            song.comments.takeIf { it >= 0 }?.let { "${audioCount(it)} 评论" },
            audioDate(song.published).ifEmpty { null },
            if (song.listener?.video == true) "av${song.id}" else "au${song.id}",
        ).joinToString("  ")
        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        song.bvid?.let { bvid -> TextButton({ open(bvid) }) { Text(if (song.listener?.video == true) "查看视频" else "看MV") } }
        if (song.intro.isNotEmpty()) Text(song.intro, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AudioControls(
    player: Player, position: Long, total: Long, playing: Boolean,
    mode: AudioMode, setMode: (AudioMode) -> Unit, speed: Float, setSpeed: (Float) -> Unit,
    previous: (() -> Unit)?, next: (() -> Unit)?,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val span = total.coerceAtLeast(1)
    val fraction = drag ?: (position.toFloat() / span).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth()) {
        Slider(value = fraction, onValueChange = { drag = it }, enabled = total > 0, valueRange = 0f..1f,
            onValueChangeFinished = {
                drag?.let { player.seekTo((it * span).toLong()) }
                drag = null
            })
        Row(Modifier.fillMaxWidth()) {
            val shownMs = drag?.let { (it * span).toLong() } ?: position
            Text(audioClock(shownMs / 1000), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.weight(1f))
            Text(audioClock(total / 1000), style = MaterialTheme.typography.labelMedium)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            TextButton({ previous?.invoke() }, enabled = previous != null) { Text("上一首") }
            FilledTonalButton({
                if (player.isPlaying) player.pause() else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    player.play()
                }
            }) { Text(if (playing) "暂停" else "播放") }
            TextButton({ next?.invoke() }, enabled = next != null) { Text("下一首") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            var modes by remember { mutableStateOf(false) }
            Box {
                TextButton({ modes = true }) { Text(mode.label) }
                DropdownMenu(modes, { modes = false }) {
                    AudioMode.entries.forEach {
                        DropdownMenuItem({ Text(it.label) }, {
                            modes = false
                            setMode(it)
                        })
                    }
                }
            }
            var speeds by remember { mutableStateOf(false) }
            Box {
                TextButton({ speeds = true }) { Text("倍速 $speed×") }
                DropdownMenu(speeds, { speeds = false }) {
                    for (rate in listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f)) {
                        DropdownMenuItem({ Text("$rate×") }, {
                            speeds = false
                            setSpeed(rate)
                        })
                    }
                }
            }
        }
    }
}

/** 排序, 定时关闭 and 收藏 under the transport controls. */
@Composable
private fun AudioTools(queue: AudioQueue, song: AudioSong, sleepMinutes: Int, sleep: () -> Unit, open: Open, info: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        info()
        var orders by remember { mutableStateOf(false) }
        Box {
            TextButton({ orders = true }) { Text("排序 · ${queue.order.label}") }
            DropdownMenu(orders, { orders = false }) {
                AudioOrder.entries.forEach {
                    DropdownMenuItem({ Text(it.label) }, {
                        orders = false
                        queue.reorder(it)
                    }, trailingIcon = { if (it == queue.order) Text("✓") })
                }
            }
        }
        TextButton(sleep) { Text(if (sleepMinutes > 0) "定时 ${sleepLabel(sleepMinutes)}" else "定时关闭") }
    }
    if (song.listener?.video == true) {
        TextButton({ song.bvid?.let(open) }) { Text("返回视频详情") }
    } else AudioReactions(song, open)
}

/** Upstream's 定时关闭 sheet: preset and custom times, 额外等待音频播放完毕, and what happens at the end. */
@Composable
private fun SleepTimerDialog(minutes: Int, wait: Boolean, action: SleepAction, choose: (Int) -> Unit,
                             setWait: (Boolean) -> Unit, setAction: (SleepAction) -> Unit, dismiss: () -> Unit) {
    var custom by remember { mutableStateOf(false) }
    if (custom) {
        CustomSleepDialog({ choose(it); dismiss() }) { custom = false }
        return
    }
    AlertDialog(dismiss, title = { Text("定时关闭") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            sleepChoices(minutes).forEach { choice ->
                ListItem({ Text(sleepLabel(choice)) }, Modifier.clickable { choose(choice); dismiss() },
                    trailingContent = { if (choice == minutes) Text("✓", color = MaterialTheme.colorScheme.primary) })
            }
            // The text fields live in their own dialog: inside this scrolling list they kept Compose from
            // ever going idle under Robolectric.
            TextButton({ custom = true }) { Text("自定义时间…") }
            Row(Modifier.fillMaxWidth().clickable { setWait(!wait) }, verticalAlignment = Alignment.CenterVertically) {
                Text("额外等待音频播放完毕", Modifier.weight(1f))
                Switch(wait, setWait)
            }
            Text("倒计时结束：", Modifier.padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SleepAction.entries.forEach { FilterChip(action == it, { setAction(it) }, { Text(it.label) }) }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("关闭") } })
}

/** 自定义 sleep time in hours and minutes; [choose] gets the total minutes. */
@Composable
private fun CustomSleepDialog(choose: (Int) -> Unit, dismiss: () -> Unit) {
    var hours by remember { mutableStateOf("") }
    var mins by remember { mutableStateOf("") }
    val total = (hours.toIntOrNull() ?: 0) * 60 + (mins.toIntOrNull() ?: 0)
    AlertDialog(dismiss, title = { Text("自定义定时") }, text = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(hours, { hours = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f),
                label = { Text("小时") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(mins, { mins = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f).padding(start = 8.dp),
                label = { Text("分钟") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
    }, confirmButton = { TextButton({ choose(total) }, enabled = total > 0) { Text("确定") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}

/** 收藏 the 音频 to online folders. Signed out it says 请先登录; the folder choice is sent on 保存. */
@Composable
internal fun AudioFavButton(song: AudioSong, open: Open, initial: Boolean) {
    val active = signedIn()
    var dialog by remember(song.id) { mutableStateOf(false) }
    var saved by remember(active, song.id, initial) { mutableStateOf(initial) }
    val label = if (saved) "已收藏" else "收藏"
    if (active != null && quickFavorite.read(LocalAppearance.current))
        QuickFavoriteChip(active, song.id, FavType.AUDIO, label, saved, { dialog = true }) { saved = it }
    else TextButton({ dialog = true }) { Text(label) }
    if (!dialog) return
    if (active == null) LoginNeeded("收藏", { dialog = false }, open)
    else key(active, song.id) { AudioFavDialog(active, song, { dialog = false }) { saved = it } }
}

@Composable
private fun AudioFavDialog(active: Active, song: AudioSong, dismiss: () -> Unit, changed: (Boolean) -> Unit) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var original by remember { mutableStateOf<Set<Long>?>(null) }
    var checked by remember { mutableStateOf(emptySet<Long>()) }
    AlertDialog({ if (!busy) dismiss() }, title = { Text("选择收藏夹") }, text = {
        Column {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Load(song.id, { app.accounts.scoped(active) { audioFolders(it, song.id) } }) { folders ->
                LaunchedEffect(folders) {
                    val ids = folders.filter { it.selected }.map { it.id }.toSet()
                    original = ids
                    checked = ids
                    changed(ids.isNotEmpty())
                }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (folders.isEmpty()) item { Text("暂无可用收藏夹") }
                    items(folders.size) { i ->
                        val folder = folders[i]
                        val on = folder.id in checked
                        ListItem({ Text(folder.title) }, Modifier.clickable(!busy && original != null) {
                            checked = if (on) checked - folder.id else checked + folder.id
                        }, leadingContent = { Checkbox(on, null) })
                    }
                }
            }
        }
    }, dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            TextButton({
                busy = true
                val before = original.orEmpty()
                val after = checked
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { app.accounts.scoped(active) { changeAudioFolders(it, song.id, after - before, before - after) } }
                    }
                    busy = false
                    result.onSuccess {
                        changed(after.isNotEmpty())
                        app.note("操作成功")
                        dismiss()
                    }.onFailure { error = it.readable() + "，请重新打开确认状态" }
                }
            }, enabled = original != null && checked != original && !busy && error == null) { Text("保存") }
        })
}

@Composable
private fun AudioQueueList(queue: AudioQueue, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState(
        initialFirstVisibleItemIndex = if (queue.current.listener != null) queue.index else 0)
    LazyColumn(modifier, state = scroll) {
        if (queue.previous != null) item {
            TextButton(queue::loadBefore, Modifier.fillMaxWidth(), enabled = queue.pending == null) { Text("加载上一页") }
        }
        itemsIndexed(queue.items, key = { _, song -> song.route }) { i, song ->
            val now = i == queue.index
            ListItem(
                headlineContent = {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (now) colors.primary else Color.Unspecified,
                        fontWeight = if (now) FontWeight.Bold else null)
                },
                modifier = Modifier.clickable { queue.select(i) },
                supportingContent = {
                    Text(listOf(if (now) "正在播放" else "", song.author,
                        if (song.duration > 0) audioClock(song.duration) else "")
                        .filter { it.isNotEmpty() }.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                trailingContent = {
                    if (!now) IconButton({ queue.remove(i) }) { Icon(Icons.Default.Close, "移出播放列表") }
                },
            )
        }
        item {
            val error = queue.error
            when {
                error != null -> Failure(error) {
                    queue.error = null
                    queue.attempt++
                }
                queue.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                queue.more -> TextButton({ queue.requestMore() }, Modifier.fillMaxWidth()) { Text("加载更多") }
            }
        }
    }
}
