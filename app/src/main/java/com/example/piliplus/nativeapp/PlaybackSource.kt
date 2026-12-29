package com.example.piliplus.nativeapp

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.common.MediaMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.*

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun Stream.source(context: Context, entry: Entry?): MediaSource {
    val http = DefaultHttpDataSource.Factory().setUserAgent(AGENT).setDefaultRequestProperties(mapOf("Referer" to REFERER))
    // Keep the CDN transport free of account cookies and redirects for PGC, courses, Listener and account DASH.
    val protectedTransport = entry?.id?.startsWith("ep:") == true || entry?.id?.isCourseRoute() == true ||
        (urls.firstOrNull()?.startsWith("https://") == true &&
            (entry?.id?.startsWith("audio:listener:") == true || audioTracks.any { it.id in listOf(30250, 30251, 30255) }))
    val factory = if (protectedTransport && context is PiliApp) {
        val client = context.mediaClient.newBuilder().followRedirects(false).retryOnConnectionFailure(false)
            .apply { interceptors().add(0, okhttp3.Interceptor { chain ->
                if (!allowedMedia(chain.request().url.toString())) throw java.io.IOException("服务未提供允许的媒体地址")
                chain.proceed(chain.request())
            }) }.build()
        ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(client).setUserAgent(AGENT)
            .setDefaultRequestProperties(mapOf("Referer" to REFERER)))
            .setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(0))
    } else ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context, http))
    val metadata = MediaMetadata.Builder().setArtist(entry?.by).setTitle(entry?.title ?: "本地视频").build()
    fun item(url: String) = MediaItem.Builder().setUri(url).setMediaMetadata(metadata).build()
    fun single(url: String) = factory.createMediaSource(item(url))
    return when {
        audio != null -> MergingMediaSource(single(urls.first()), single(audio))
        urls.size == 1 -> single(urls.first())
        else -> ConcatenatingMediaSource2.Builder().setMediaItem(item(urls.first())).apply {
            urls.forEachIndexed { index, url -> add(single(url), lengths[index]) }
        }.build()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun ExoPlayer.replaceTracks(source: MediaSource, offset: Long = currentPosition) {
    setMediaSource(source, offset.coerceAtLeast(0))
    prepare()
}

// Keep queue and stream URLs under the app's control. The foreground session
// exposes transport actions, not arbitrary replacements or playback of new URIs.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun foregroundSession(context: Context, player: ExoPlayer): MediaSession =
    MediaSession.Builder(context, player)
        .setId(java.util.UUID.randomUUID().toString())
        .setCallback(object : MediaSession.Callback {
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                if (!controller.isTrusted && controller.uid != android.os.Process.myUid())
                    return MediaSession.ConnectionResult.reject()
                val commands = Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_BACK,
                    Player.COMMAND_SEEK_FORWARD, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE
                ).build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailablePlayerCommands(commands).build()
            }
        }).build()
