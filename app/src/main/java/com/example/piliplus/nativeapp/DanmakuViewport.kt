package com.example.piliplus.nativeapp

import androidx.compose.runtime.*
import androidx.media3.common.Player
import androidx.media3.common.VideoSize

internal val LocalDmFull = compositionLocalOf { false }
internal val LocalDmViewport = compositionLocalOf { 0f to 0 }

internal fun VideoSize.displayAspect(): Float =
    if (width > 0 && height > 0) (width * pixelWidthHeightRatio / height).takeIf { it in .1f..10f } ?: 0f else 0f

@Composable
internal fun DmViewport(player: Player, full: Boolean, resize: Int, content: @Composable () -> Unit) {
    var aspect by remember(player) { mutableFloatStateOf(player.videoSize.displayAspect()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) { aspect = videoSize.displayAspect() }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    CompositionLocalProvider(LocalDmFull provides full, LocalDmViewport provides (aspect to resize), content = content)
}

internal fun dmFrame(width: Int, height: Int, aspect: Float, resize: Int): DmPoint {
    if (aspect <= 0 || resize == 2) return DmPoint(width.toFloat(), height.toFloat())
    val scale = if (resize == 1) maxOf(width / aspect, height.toFloat()) else minOf(width / aspect, height.toFloat())
    return DmPoint(aspect * scale, scale)
}
