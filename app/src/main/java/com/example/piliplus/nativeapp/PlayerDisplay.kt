package com.example.piliplus.nativeapp

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.BatteryManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import kotlinx.coroutines.delay

@Composable
internal fun playerPortrait(player: Player): Boolean? {
    fun VideoSize.portrait() = if (width <= 0 || height <= 0) null else width * pixelWidthHeightRatio < height
    var portrait by remember(player) { mutableStateOf(player.videoSize.portrait()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoSize.portrait()?.let { portrait = it }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    return portrait
}

internal fun fullscreenRequest(mode: Int, portrait: Boolean?, width: Int, height: Int): Int? {
    val vertical = when (mode) {
        1 -> return null
        2 -> true
        3 -> false
        4 -> maxOf(width, height) < 1.2f * minOf(width, height) || (portrait ?: return null)
        5 -> return ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        else -> portrait ?: return null
    }
    return if (vertical) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
}

@Composable
internal fun FullscreenOrientation(mode: Int, portrait: Boolean?) {
    val activity = LocalActivity.current ?: return
    val config = LocalConfiguration.current
    val request = fullscreenRequest(mode, portrait, config.screenWidthDp, config.screenHeightDp) ?: return
    DisposableEffect(activity, request) {
        val original = activity.requestedOrientation
        val changed = !activity.isInMultiWindowMode && original != request &&
            runCatching { activity.requestedOrientation = request }.isSuccess
        onDispose {
            if (changed && activity.requestedOrientation == request)
                runCatching { activity.requestedOrientation = original }
        }
    }
}

@Composable
internal fun BoxScope.BatteryIndicator() {
    val context = LocalContext.current
    val level by produceState(-1, context) {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return@produceState
        while (true) {
            value = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            delay(30_000)
        }
    }
    if (level in 0..100) Text("电量 $level%", Modifier.align(Alignment.TopEnd).padding(10.dp)
        .background(Color.Black.copy(alpha = .6f)).padding(horizontal = 6.dp, vertical = 2.dp), color = Color.White)
}

@Composable
internal fun BoxScope.BottomProgress(player: Player, mode: Int, full: Boolean) {
    if (mode == 1 || mode == 2 && !full || mode == 3 && full) return
    val ratio = produceState(-1f, player) {
        while (true) {
            val length = player.duration
            value = if (length > 0) (player.currentPosition.toFloat() / length).coerceIn(0f, 1f) else -1f
            delay(250)
        }
    }
    if (ratio.value >= 0f) LinearProgressIndicator(progress = { ratio.value.coerceAtLeast(0f) },
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).testTag("bottomPlaybackProgress"))
}
