package com.example.piliplus.nativeapp

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun TrackMenu(label: String, options: List<String>, choose: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }, enabled = options.isNotEmpty()) { Text(label) }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEachIndexed { i, name ->
                DropdownMenuItem({ Text(name) }, { expanded = false; choose(i) })
            }
        }
    }
}

class CaptionState {
    internal var autoChecked = false
    var selected by mutableStateOf<Caption?>(null)
    var timeline by mutableStateOf<CueTimeline?>(null)
    var secondary by mutableStateOf<Caption?>(null)
    var secondTimeline by mutableStateOf<CueTimeline?>(null)
    fun clearSecond() {
        secondary = null
        secondTimeline = null
    }
    var offset by mutableIntStateOf(0)
    var font by mutableIntStateOf(16)
}

@Composable
fun CaptionMenu(id: String, cid: Long, state: CaptionState, muted: Boolean = false) {
    val app = LocalApp.current
    var expanded by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf<List<Caption>?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var second by remember { mutableStateOf(false) }
    fun load(task: suspend () -> Unit) {
        loading = true
        scope.launch {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                expanded = false
                app.note(e.readable())
            } finally { loading = false }
        }
    }
    LaunchedEffect(state, id, cid) {
        val preference = AppSettings.subtitles.read(app.prefs)
        if (preference == 0 || state.autoChecked || state.selected != null) return@LaunchedEffect
        state.autoChecked = true
        loading = true
        try {
            val tracks = app.api.guest { captions(id, cid) }
            available = tracks
            val chosen = tracks.firstOrNull { !it.label.endsWith(" · AI") }
                ?: tracks.firstOrNull()?.takeIf { preference == 1 || (preference == 3 && muted) }
                ?: return@LaunchedEffect
            val cues = app.api.guest { cues(chosen) }
            if (cues.isNotEmpty() && state.selected == null) {
                state.selected = chosen
                state.timeline = CueTimeline(cues)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional subtitles must not interrupt playback. The menu can retry.
        } finally {
            loading = false
        }
    }
    Box {
        TextButton({
            expanded = true
            second = false
            if (available == null) load { available = withContext(Dispatchers.IO) { app.api.captions(id, cid) } }
        }, enabled = !loading) { Text(if (loading) "字幕加载中" else state.selected?.label ?: "字幕") }
        DropdownMenu(expanded, { expanded = false }) {
            if (loading) LinearProgressIndicator()
            if (available?.isEmpty() == true) DropdownMenuItem({ Text("暂无公开字幕") }, {}, enabled = false)
            if (state.selected != null) {
                DropdownMenuItem({ Text("关闭字幕") }, {
                    state.selected = null
                    state.timeline = null
                    state.clearSecond()
                    expanded = false
                })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ state.offset -= 250 }, enabled = state.offset > -5000) { Text("提前") }
                    Text(state.offset.toString() + " ms")
                    TextButton({ state.offset += 250 }, enabled = state.offset < 5000) { Text("延后") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ state.font -= 2 }, enabled = state.font > 12) { Text("缩小") }
                    Text(state.font.toString() + " sp")
                    TextButton({ state.font += 2 }, enabled = state.font < 32) { Text("放大") }
                }
            }
            if (state.selected != null && available.orEmpty().size > 1) {
                if (state.secondary != null) DropdownMenuItem({ Text("关闭副字幕") }, {
                    state.clearSecond()
                    expanded = false
                })
                DropdownMenuItem({ Text(if (second) "选择主字幕" else "选择副字幕") }, { second = !second })
            }
            available.orEmpty().filterNot { second && it.url == state.selected?.url }.forEach { track ->
                DropdownMenuItem({ Text(track.label) }, {
                    val secondary = second
                    expanded = false
                    load {
                        val cues = withContext(Dispatchers.IO) { app.api.cues(track) }
                        if (cues.isEmpty()) app.note("字幕内容为空")
                        else if (secondary) {
                            state.secondary = track
                            state.secondTimeline = CueTimeline(cues)
                        } else {
                            if (track.url == state.secondary?.url) state.clearSecond()
                            state.selected = track
                            state.timeline = CueTimeline(cues)
                        }
                    }
                })
            }
        }
    }
}

@Composable
fun BoxScope.Captions(player: Player, state: CaptionState, controls: Boolean, full: Boolean = false) {
    val timeline = state.timeline ?: return
    val values = rememberSettings(LocalApp.current.prefs)
    val scale = (if (full) AppSettings.fullSubFont else AppSettings.subFont).read(values)
    val sides = AppSettings.subSides.read(values)
    val bottom = AppSettings.subBottom.read(values).coerceAtLeast(if (controls) 64 else 0)
    val other = state.secondTimeline
    var text by remember(timeline, other) { mutableStateOf("") }
    LaunchedEffect(player, timeline, other, state.offset) {
        while (isActive) {
            val time = player.currentPosition - state.offset
            val first = timeline.textAt(time)
            val second = other?.textAt(time).orEmpty()
            text = when {
                first.isEmpty() -> second
                second.isEmpty() -> first
                else -> "$first\n$second"
            }
            delay(80)
        }
    }
    if (text.isNotBlank()) Text(text, Modifier.align(Alignment.BottomCenter)
        .padding(start = sides.dp, end = sides.dp, bottom = bottom.dp)
        .background(Color.Black.copy(alpha = AppSettings.subOpacity.read(values)))
        .padding(horizontal = 6.dp, vertical = 2.dp), color = Color.White, fontSize = (state.font * scale).sp,
        lineHeight = ((state.font + 4) * scale).sp, textAlign = TextAlign.Center, maxLines = if (other == null) 3 else 6)
}

@Composable
fun GestureControls(player: Player, modifier: Modifier, showController: () -> Unit) {
    val values = rememberSettings(LocalApp.current.prefs)
    val doubleSeek = AppSettings.doubleSeek.read(values)
    val step = AppSettings.doubleSeconds.read(values) * 1000L
    val longPress = AppSettings.boost.read(values)
    val slide = AppSettings.volumeSwipe.read(values)
    val seekLimit = AppSettings.seekSeconds.read(values) * 1000L
    val activity = LocalActivity.current
    val window = activity?.window
    var hint by remember { mutableStateOf("") }
    var boost by remember(player) { mutableStateOf<Float?>(null) }
    var jump by remember(player) { mutableStateOf("") }
    LaunchedEffect(jump) {
        if (jump.isNotEmpty()) {
            delay(750)
            jump = ""
        }
    }
    Box(modifier.testTag("playerGestures").pointerInput(player, doubleSeek, step, longPress) {
        var original = 1f
        detectTapGestures(
            onTap = { showController() },
            onDoubleTap = { offset ->
                when {
                    doubleSeek && (offset.x < size.width / 3f || offset.x > size.width * 2f / 3f) -> {
                        if (player.duration > 0 && player.isCurrentMediaItemSeekable) {
                            val delta = if (offset.x < size.width / 2f) -step else step
                            val target = (player.currentPosition + delta).coerceIn(0, player.duration)
                            player.seekTo(target)
                            jump = (if (delta > 0) "快进至 " else "快退至 ") + timeLabel(target)
                        } else jump = "当前无法跳转"
                    }
                    player.playbackState == Player.STATE_ENDED -> {
                        player.seekToDefaultPosition()
                        player.play()
                    }
                    player.playWhenReady -> player.pause()
                    else -> player.play()
                }
            },
            onLongPress = {
                if (player.isPlaying) {
                    original = player.playbackParameters.speed
                    val rate = longPress
                    if (rate > original) {
                        boost = rate
                        player.setPlaybackSpeed(rate)
                    }
                }
            },
            onPress = {
                try { tryAwaitRelease() } finally {
                    if (boost != null) {
                        if (player.playbackParameters.speed == boost) player.setPlaybackSpeed(original)
                        boost = null
                    }
                }
            }
        )
    }.pointerInput(player, slide, seekLimit) {
        var x = 0f
        var y = 0f
        var start = 0L
        var level = 0f
        var left = false
        var horizontal: Boolean? = null
        var target: Long? = null
        detectDragGestures(
            onDragStart = {
                x = 0f
                y = 0f
                horizontal = null
                target = null
                start = player.currentPosition
                left = it.x < size.width / 2
                level = if (!left || window == null) player.volume else
                    window.attributes.screenBrightness.takeIf { b -> b >= 0 } ?:
                    (Settings.System.getInt(window.context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
            },
            onDragCancel = { hint = "" },
            onDragEnd = {
                target?.let { player.seekTo(it) }
                hint = ""
            }
        ) { change, delta ->
            change.consume()
            x += delta.x
            y += delta.y
            if (horizontal == null) horizontal = abs(x) > abs(y)
            if (horizontal == true) {
                if (player.duration > 0 && player.isCurrentMediaItemSeekable) {
                    val to = (start + (x / size.width * minOf(seekLimit, player.duration)).toLong()).coerceIn(0, player.duration)
                    target = to
                    hint = "进度 " + timeLabel(to)
                }
            } else if (slide) {
                val fraction = (level - y / size.height).coerceIn(0f, 1f)
                if (left && window != null) {
                    window.attributes = window.attributes.apply { screenBrightness = fraction.coerceAtLeast(.02f) }
                } else player.volume = fraction
                hint = (if (left) "亮度 " else "播放音量 ") + (fraction * 100).roundToInt() + "%"
            }
        }
    }, contentAlignment = Alignment.Center) {
        val message = boost?.let { "$it × 加速中" } ?: hint.ifEmpty { jump }
        if (message.isNotBlank()) Text(message, Modifier.background(Color.Black.copy(alpha = .75f)).padding(12.dp), color = Color.White)
    }
}

private fun timeLabel(ms: Long) = "${ms / 60000}:" + (ms / 1000 % 60).toString().padStart(2, '0')
