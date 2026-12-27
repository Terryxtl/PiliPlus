package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun PiliApp.guestSource(url: String, format: String) = run {
    val client = mediaClient.newBuilder().followRedirects(false).retryOnConnectionFailure(false)
        .apply { interceptors().add(0, okhttp3.Interceptor { chain ->
            // Check each HLS playlist, key and segment as well as the initial URL.
            if (!allowedMedia(chain.request().url.toString())) throw IOException("服务未提供允许的媒体地址")
            chain.proceed(chain.request())
        }) }.build()
    val factory = OkHttpDataSource.Factory(client).setUserAgent(AGENT)
        .setDefaultRequestProperties(mapOf("Referer" to if (format == "mp4") REFERER else "https://live.bilibili.com/"))
    val item = MediaItem.fromUri(url)
    val policy = object : DefaultLoadErrorHandlingPolicy(0) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
        override fun getFallbackSelectionFor(fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
            loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): LoadErrorHandlingPolicy.FallbackSelection? = null
    }
    if (format == "ts" || format == "fmp4")
        HlsMediaSource.Factory(factory).setLoadErrorHandlingPolicy(policy).createMediaSource(item)
    else ProgressiveMediaSource.Factory(factory).setLoadErrorHandlingPolicy(policy).createMediaSource(item)
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun GuestPlayer(url: String, format: String, playing: Boolean, setPlaying: (Boolean) -> Unit,
                         retry: () -> Unit, startMs: Long = 0, onBlocked: () -> Unit = {}) {
    val app = LocalApp.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val live = format != "mp4"
    var state by remember { mutableIntStateOf(Player.STATE_BUFFERING) }
    var failure by remember { mutableStateOf<String?>(null) }
    val player = remember { app.createPlayer() }
    val view = remember { PlayerView(context).apply { useController = !live; this.player = player } }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) { state = playbackState }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                setPlaying(playWhenReady)
            }
            override fun onPlayerError(error: PlaybackException) {
                val code = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                if (code == 403 || code == 401 || code == 451) onBlocked()
                failure = if (code != null) "媒体服务返回 HTTP $code" else "播放失败，请检查网络或刷新"
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                setPlaying(false)
                player.pause()
                if (live) player.stop()
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player.setHandleAudioBecomingNoisy(true)
        player.setMediaSource(app.guestSource(url, format))
        if (!live && startMs > 0) player.seekTo(startMs)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            player.prepare()
            player.playWhenReady = playing
        } else {
            state = Player.STATE_IDLE
            setPlaying(false)
        }
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            view.player = null
            player.release()
        }
    }
    AndroidView({ view }, Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black))
    when {
        failure != null -> Failure(failure!!, retry)
        state == Player.STATE_ENDED && live -> Failure("直播流已结束，请刷新房间", retry)
        state == Player.STATE_ENDED -> TextButton({ player.seekToDefaultPosition(); player.play() }) { Text("重新播放") }
        else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(when {
                state == Player.STATE_BUFFERING -> "缓冲中"
                !playing -> "已暂停"
                live -> "直播中"
                else -> "播放中"
            }, Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
            TextButton({
                if (playing) player.pause() else {
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    if (live && player.isCurrentMediaItemLive) player.seekToDefaultPosition()
                    player.play()
                }
            }) { Text(if (playing) "暂停" else "播放") }
        }
    }
}
