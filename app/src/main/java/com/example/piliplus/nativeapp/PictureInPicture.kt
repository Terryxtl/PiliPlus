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
