package com.example.piliplus.nativeapp

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.util.Rational
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import kotlin.math.roundToInt

internal fun VideoSize.pipRatio(): Rational {
    if (width <= 0 || height <= 0 || !pixelWidthHeightRatio.isFinite()) return Rational(16, 9)
    val ratio = width * pixelWidthHeightRatio / height
    return Rational((ratio.coerceIn(.42f, 2.38f) * 1000).roundToInt(), 1000)
}

@Composable
internal fun PictureInPictureButton(player: Player, surface: View) {
    val activity = LocalActivity.current ?: return
    val app = LocalApp.current
    if (Build.VERSION.SDK_INT < 26 || app.prefs.getBoolean("private", false) ||
        !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
    TextButton({
        val params = PictureInPictureParams.Builder().setAspectRatio(player.videoSize.pipRatio())
        val rect = Rect()
        if (surface.getGlobalVisibleRect(rect)) params.setSourceRectHint(rect)
        val entered = try {
            activity.enterPictureInPictureMode(params.build())
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!entered) app.note("无法打开画中画，请检查系统权限")
    }) { Text("画中画") }
}

// One registration per active surface, including when PiP hides the control row.
// Android 12+ needs the eligibility updated before the Home gesture begins.
@Composable
internal fun AutomaticPip(player: Player, surface: View, video: Boolean) {
    val activity = LocalActivity.current as? MainActivity ?: return
    val app = LocalApp.current
    if (Build.VERSION.SDK_INT < 26 || !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) ||
        !app.prefs.getBoolean("autoPiP", false)) return
    androidx.compose.runtime.DisposableEffect(activity, player, surface, video) {
        fun eligible() = video && player.isPlaying && !app.prefs.getBoolean("private", false) &&
            !activity.isFinishing && !activity.isDestroyed
        fun params() = PictureInPictureParams.Builder().setAspectRatio(player.videoSize.pipRatio()).apply {
            val rect = Rect()
            if (surface.getGlobalVisibleRect(rect)) setSourceRectHint(rect)
        }
        fun publish(enabled: Boolean) {
            if (Build.VERSION.SDK_INT >= 31 && !activity.isDestroyed) runCatching {
                activity.setPictureInPictureParams(params().setAutoEnterEnabled(enabled).build())
            }
        }
        val leave = Runnable {
            if (eligible() && !activity.isInPictureInPictureMode)
                runCatching { activity.enterPictureInPictureMode(params().build()) }
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = publish(eligible())
            override fun onVideoSizeChanged(videoSize: VideoSize) = publish(eligible())
        }
        if (Build.VERSION.SDK_INT < 31) activity.addOnUserLeaveHintListener(leave)
        else {
            player.addListener(listener)
            publish(eligible())
        }
        onDispose {
            if (Build.VERSION.SDK_INT < 31) activity.removeOnUserLeaveHintListener(leave)
            else {
                player.removeListener(listener)
                publish(false)
            }
        }
    }
}
