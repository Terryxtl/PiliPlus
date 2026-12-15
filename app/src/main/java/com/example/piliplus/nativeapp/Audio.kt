package com.example.piliplus.nativeapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// J1 · 音频 (upstream lib/pages/audio): cover and details, progress, play/pause, previous/next,
// play mode (播完暂停/顺序播放/单个循环/列表循环), speed, the uploader's songs as the queue (tap to play,
// remove, load more) and the comment area (type 14). Wide windows put the player beside the queue.
// Background playback needs AudioPlaybackService in the manifest; until it is declared, the page
// pauses when the app leaves the foreground, like the video player.

/** The queue: the start song plus the uploader's songs, loaded page by page. */
@Stable
internal class AudioQueue(start: AudioSong) {
    val uid = start.uid
    val items = mutableStateListOf(start)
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

    /**
     * Adds a page. When the first page holds the playing song, the list takes the page's order with
     * the song at its own place; otherwise the song stays first and new songs follow.
     */
    fun merge(page: AudioQueuePage) {
        val playing = current
        if (loaded == 0 && page.items.any { it.id == playing.id }) {
            val ordered = page.items.distinctBy { it.id }.map { if (it.id == playing.id) playing else it }
            items.clear()
            items.addAll(ordered)
            index = ordered.indexOfFirst { it.id == playing.id }
        } else {
            items.addAll(page.items.filter { song -> items.none { it.id == song.id } })
        }
        loaded++
        more = page.more && page.items.isNotEmpty()
    }

    fun requestMore() {
        if (more && !loading && error == null) wanted = loaded + 1
    }

    fun select(target: Int) {
        if (target !in items.indices || target == index) return
        index = target
        // Upstream loads the next page when playback reaches the last loaded song.
        if (target == items.lastIndex && more) wanted = loaded + 1
    }

    /** Removes a song that is not playing. */
    fun remove(target: Int) {
        if (target == index || target !in items.indices) return
        items.removeAt(target)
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
    var playing by remember { mutableStateOf<AudioSong?>(null) }
    Column(Modifier.fillMaxSize()) {
        Heading("音频", back) {
            val song = playing
            if (song != null) IconButton({
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "${song.title} UP主: ${song.author} - ${song.shareUrl}")
                }
                app.startActivity(Intent.createChooser(send, "分享音频").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Icon(Icons.Default.Share, "分享音频") }
        }
        if (id == null) Text("无效的音频链接", Modifier.padding(16.dp))
        else Load(id, { app.api.guest { audioSong(id) } }) { song ->
            AudioScreen(song, open) { playing = it }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun AudioScreen(start: AudioSong, open: Open, onCurrent: (AudioSong) -> Unit) {
    val app = LocalApp.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val layout = rememberWindowLayout()
    val queue = remember(start.id) { AudioQueue(start) }
    var mode by remember { mutableStateOf(AudioMode.of(app.prefs.getInt("audioPlayMode", AudioMode.ORDER.ordinal))) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    val player = remember {
        app.createPlayer().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
        }
    }
    val current = queue.current
    LaunchedEffect(current) { onCurrent(current) }

    // Queue pages, one request per raise of `wanted` (or retry).
    LaunchedEffect(queue, queue.wanted, queue.attempt) {
        if (!queue.more || queue.loaded >= queue.wanted || queue.uid <= 0) return@LaunchedEffect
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
    LaunchedEffect(current.id, streamAttempt) {
        streamError = null
        player.stop()
        player.clearMediaItems()
        position = 0L
        duration = 0L
        try {
            val url = app.api.guest { audioStream(current.id) }
            val entry = Entry(current.route, current.title, current.cover, current.author)
            player.setMediaSource(app.sourceFor(Stream(listOf(url), null, 0, emptyList()), entry))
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
                playing = isPlaying
                position = player.currentPosition.coerceAtLeast(0)
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                position = newPosition.positionMs.coerceAtLeast(0)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
                if (playbackState != Player.STATE_ENDED) return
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
            if (event == Lifecycle.Event.ON_STOP && !background) player.pause()
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            if (AudioHub.session === session) AudioHub.session = null
            if (background) runCatching { app.stopService(Intent(app, AudioPlaybackService::class.java)) }
            session?.release()
            player.release()
        }
    }

    // Position only needs polling while playing; state changes come from the listener above.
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
    }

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
                else -> key(current.id) { ReplyList(current.id, 14, open, Modifier.fillMaxSize()) }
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
            "au${song.id}",
        ).joinToString("  ")
        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        song.bvid?.let { bvid -> TextButton({ open(bvid) }) { Text("看MV") } }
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

@Composable
private fun AudioQueueList(queue: AudioQueue, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(modifier) {
        itemsIndexed(queue.items, key = { _, song -> song.id }) { i, song ->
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
