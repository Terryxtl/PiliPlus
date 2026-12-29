package com.example.piliplus.nativeapp

import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusable
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Only process keys when the player has focus. Leave navigation and all text input
// outside the player to their owners, and never take focus from an editor.
@Composable
internal fun Modifier.playbackKeys(
    player: Player, enabled: Boolean, fullscreen: () -> Unit, toggleDm: (() -> Unit)?,
    previous: (() -> Unit)?, next: (() -> Unit)?, step: Long,
): Modifier {
    if (!enabled) return this
    var volume by remember(player) { mutableFloatStateOf(1f) }
    return onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (key.action != KeyEvent.ACTION_DOWN || key.isCtrlPressed || key.isAltPressed || key.isMetaPressed)
            return@onPreviewKeyEvent false
        when (key.keyCode) {
            KeyEvent.KEYCODE_SPACE -> if (key.repeatCount == 0) {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekToDefaultPosition()
                    player.play()
                } else if (player.playWhenReady) player.pause() else player.play()
            }
            KeyEvent.KEYCODE_F -> if (key.repeatCount == 0) fullscreen()
            KeyEvent.KEYCODE_D -> if (key.repeatCount == 0) (toggleDm ?: return@onPreviewKeyEvent false)()
            KeyEvent.KEYCODE_M -> if (key.repeatCount == 0) {
                if (player.volume > 0) {
                    volume = player.volume
                    player.volume = 0f
                } else player.volume = volume
            }
            KeyEvent.KEYCODE_LEFT_BRACKET -> if (key.repeatCount == 0) (previous ?: return@onPreviewKeyEvent false)()
            KeyEvent.KEYCODE_RIGHT_BRACKET -> if (key.repeatCount == 0) (next ?: return@onPreviewKeyEvent false)()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (player.duration <= 0 || !player.isCurrentMediaItemSeekable) return@onPreviewKeyEvent false
                val delta = if (key.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -step else step
                player.seekTo((player.currentPosition + delta).coerceIn(0, player.duration))
            }
            else -> return@onPreviewKeyEvent false
        }
        true
    }.focusable()
}

internal val frameDocument = ActivityResultContracts.CreateDocument("image/png")
internal fun frameExportName(timestamp: Long) = "PiliPlus-$timestamp.png"

// Keep only a transient copy. The same secure-window, protected-track and surface
// validation as the reply capture runs before the document picker opens.
@Composable
internal fun FrameExport(frames: ReplyFrames) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var image by remember(frames) { mutableStateOf<ByteArray?>(null) }
    var busy by remember(frames) { mutableStateOf(false) }
    val destination = rememberLauncherForActivityResult(frameDocument) { uri ->
        val bytes = image
        image = null
        busy = false
        if (uri != null && bytes != null && !app.prefs.getBoolean("private", false)) scope.launch {
            try {
                withContext(Dispatchers.IO) { checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) } }
                app.note("截图已保存")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                app.note("截图保存失败")
            }
        }
    }
    TextButton({
        val capture = frames.capture ?: return@TextButton
        busy = true
        scope.launch {
            try {
                image = capture()
                destination.launch(frameExportName(System.currentTimeMillis()))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                busy = false
                image = null
                app.note("无法截取当前视频画面")
            }
        }
    }, enabled = !busy && frames.capture != null) { Text("截图") }
}
