package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.media3.ui.AspectRatioFrameLayout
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

internal class LiveControls {
    var aspect by mutableFloatStateOf(0f)
    var volume by mutableFloatStateOf(1f)
    var audioOnly by mutableStateOf(false)
    var visible by mutableStateOf(true)
    var locked by mutableStateOf(false)
    var muted by mutableStateOf(false)
    var crop by mutableStateOf(false)
    var full by mutableStateOf(false)
}

internal fun retryLiveMedia(http: Int?, error: PlaybackException): Boolean {
    if (http != null) return http in listOf(500, 502, 503, 504, 408)
    if (generateSequence<Throwable>(error) { it.cause }.any { it is javax.net.ssl.SSLException }) return false
    return error.errorCode in listOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW)
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun GuestPlayer(url: String, format: String, playing: Boolean, setPlaying: (Boolean) -> Unit,
                         retry: () -> Unit, startMs: Long = 0, controls: LiveControls? = null,
                         surface: Modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                         onStable: () -> Unit = {}, more: @Composable () -> Unit = {},
                         onDecodeFailure: () -> Unit = {}, onNetworkFailure: () -> Unit = {}, onBlocked: () -> Unit = {}) {
    val app = LocalApp.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val live = format != "mp4"
    var state by remember { mutableIntStateOf(Player.STATE_BUFFERING) }
    var failure by remember { mutableStateOf<String?>(null) }
    val player = remember { if (live) app.livePlayer() else app.createPlayer() }
    val view = remember { PlayerView(context).apply { useController = !live; this.player = player } }
    val networkFailure by rememberUpdatedState(onNetworkFailure)
    val decodeFailure by rememberUpdatedState(onDecodeFailure)
    val stable by rememberUpdatedState(onStable)
    LaunchedEffect(state, playing, failure) {
        if (state == Player.STATE_READY && playing && failure == null) {
            kotlinx.coroutines.delay(30_000)
            if (player.isPlaying) stable()
        }
    }
    // Read snapshot state during composition. Reads confined to SideEffect do not
    // invalidate this scope when only the button label recomposes.
    if (controls != null) {
        val volume = if (controls.muted) 0f else controls.volume
        val audio = controls.audioOnly
        LaunchedEffect(player, audio) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audio).build()
        }
        val resize = if (controls.crop) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        SideEffect {
            if (player.volume != volume) player.volume = volume
            if (view.resizeMode != resize) view.resizeMode = resize
        }
    }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val aspect = videoSize.displayAspect()
                if (aspect > 0f) controls?.aspect = aspect
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { view.keepScreenOn = isPlaying }
            override fun onPlaybackStateChanged(playbackState: Int) { state = playbackState }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                setPlaying(playWhenReady)
            }
            override fun onPlayerError(error: PlaybackException) {
                val code = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                if (code == 403 || code == 401 || code == 451 || code == 412 || code == 429) onBlocked()
                else if (live && retryLiveMedia(code, error)) networkFailure()
                else if (live && code == null && error.errorCode in setOf(
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                    )) decodeFailure()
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
    fun toggle() {
        if (player.playWhenReady) player.pause() else {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (live && player.isCurrentMediaItemLive) player.seekToDefaultPosition()
            player.play()
        }
    }
    val lockable = controls?.full == true && app.prefs.getBoolean("showFsLockBtn", true)
    val locked = lockable && controls?.locked == true
    Box(surface.background(Color.Black)) {
        AndroidView({ view }, Modifier.matchParentSize())
        if (controls != null && failure == null && state != Player.STATE_ENDED && !locked)
            LiveGestures(controls)
    }
    when {
        failure == null && controls?.visible == false && state != Player.STATE_ENDED -> Unit
        failure == null && locked -> TextButton({ controls?.locked = false }) { Text("解锁") }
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
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.End) {
                TextButton(::toggle) { Text(if (playing) "暂停" else "播放") }
                if (controls != null) {
                    TextButton({ controls.muted = !controls.muted }) { Text(if (controls.muted) "取消静音" else "静音") }
                    TextButton({ controls.crop = !controls.crop }) { Text(if (controls.crop) "适应" else "铺满") }
                    TextButton({ controls.locked = false; controls.full = !controls.full }) { Text(if (controls.full) "退出全屏" else "全屏") }
                    if (lockable) TextButton({ controls.locked = true }) { Text("锁定") }
                    if (controls.full) more()
                    TextButton({ controls.audioOnly = !controls.audioOnly }) { Text(if (controls.audioOnly) "恢复画面" else "只听声音") }
                    if (player.isCurrentMediaItemLive) TextButton({ player.seekToDefaultPosition() }) { Text("回到直播") }
                }
            }
        }
    }
}
