package com.example.piliplus.nativeapp

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

internal class ReplyFrames {
    var position by mutableStateOf<(() -> Long?)?>(null)
    var capture by mutableStateOf<(suspend () -> ByteArray)?>(null)
}

internal val LocalReplyFrames = staticCompositionLocalOf<ReplyFrames?> { null }

internal fun encodeReplyFrame(bitmap: Bitmap): ByteArray {
    val bytes = ByteArrayOutputStream()
    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) throw AccountFailure("截图编码失败")
    return bytes.toByteArray()
}

internal fun replyFrameMime(bytes: ByteArray): String =
    if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 80.toByte() &&
        bytes[2] == 78.toByte() && bytes[3] == 71.toByte()) "image/png" else "image/jpeg"

// Only copy the video surface in this video's composition. Never capture the whole window.
@Composable
internal fun BindReplyFrame(view: PlayerView, audioOnly: Boolean) {
    val frames = LocalReplyFrames.current ?: return
    val activity = LocalActivity.current ?: return
    if (audioOnly) return
    DisposableEffect(frames, activity, view) {
        val capture: suspend () -> ByteArray = {
            val player = view.player
            val surface = view.videoSurfaceView as? SurfaceView
            val item = player?.currentMediaItem
            fun unavailable() = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 ||
                player == null || item == null || view.player !== player || player.currentMediaItem != item ||
                player.playbackState != Player.STATE_READY ||
                player.currentMediaItem?.localConfiguration?.drmConfiguration != null ||
                player.currentTracks.groups.any { group ->
                    group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any {
                        group.isTrackSelected(it) && group.getTrackFormat(it).drmInitData != null
                    }
                } || surface == null || !surface.isShown || !surface.holder.surface.isValid ||
                surface.width <= 0 || surface.height <= 0
            if (surface == null || unavailable()) throw AccountFailure("当前视频画面不可截图")
            val scale = (1920.0 / maxOf(surface.width, surface.height)).coerceAtMost(1.0)
            val bitmap = Bitmap.createBitmap((scale * surface.width).roundToInt().coerceAtLeast(1),
                (scale * surface.height).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            suspendCancellableCoroutine<Unit> { continuation ->
                PixelCopy.request(surface, bitmap, { status ->
                    if (status == PixelCopy.SUCCESS && continuation.isActive) continuation.resume(Unit)
                    else {
                        bitmap.recycle()
                        if (continuation.isActive)
                            continuation.resumeWithException(AccountFailure("截图失败，请检查视频是否正在播放"))
                    }
                }, Handler(Looper.getMainLooper()))
            }
            try {
                if (unavailable()) throw AccountFailure("视频状态已变化，请重新截图")
                withContext(Dispatchers.Default) { encodeReplyFrame(bitmap) }
            } finally {
                bitmap.recycle()
            }
        }
        frames.capture = capture
        frames.position = { view.player?.currentPosition?.takeIf { it >= 0 } }
        onDispose {
            if (frames.capture === capture) {
                frames.capture = null
                frames.position = null
            }
        }
    }
}
