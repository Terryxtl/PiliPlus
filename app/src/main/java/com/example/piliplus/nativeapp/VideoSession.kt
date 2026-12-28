package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession

// Reuse the app's existing mediaPlayback service. The activity owns the player.
// The per-player override survives stop/start, without changing the next player’s default.
internal class VideoSession(private val app: PiliApp, private val player: ExoPlayer) : DefaultLifecycleObserver {
    private var session: MediaSession? = null
    private val service = Intent(app, AudioPlaybackService::class.java)
    private var requested = app.prefs.getBoolean("backgroundPlayback", false)
    var background by mutableStateOf(false)
        private set

    override fun onStart(owner: LifecycleOwner) {
        if (session == null && !app.prefs.getBoolean("private", false)) session = foregroundSession(app, player)
        if (requested && !background && audioServiceDeclared(app)) attach()
    }

    fun toggleBackground() {
        requested = !background
        if (requested) attach() else detach()
    }

    private fun attach() {
        val current = session ?: return
        if (app.prefs.getBoolean("private", false) || AudioHub.session != null) return
        AudioHub.session = current
        background = runCatching { app.startService(service) != null }.getOrDefault(false)
        if (!background) {
            if (AudioHub.session === current) AudioHub.session = null
            app.note("无法开启后台播放")
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        if (background && AudioHub.session === session && !app.prefs.getBoolean("private", false)) return
        player.pause()
        release()
    }

    private fun detach() {
        if (background && AudioHub.session === session) {
            AudioHub.session = null
            runCatching { app.stopService(service) }
        }
        background = false
    }

    fun release() {
        detach()
        session?.release()
        session = null
    }
}

internal fun androidx.media3.common.PlaybackException.playerMessage(): String? {
    val causes = generateSequence<Throwable>(this) { it.cause }.take(12).toList()
    if (causes.any { it is kotlinx.coroutines.CancellationException || it is InterruptedException }) return null
    val http = causes.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()?.responseCode
    return when {
        http in listOf(401, 403, 451) -> "媒体访问受限，请检查账号权限"
        http != null -> "媒体服务返回 HTTP $http"
        errorCode in 4000..4999 -> "设备解码失败，请尝试其他编码或较低画质"
        errorCode in 5000..5999 -> "音频输出失败，请尝试其他音轨"
        errorCode in 6000..6999 -> "受保护的媒体需要官方授权"
        errorCode in 3000..3999 -> "媒体格式不受支持或文件损坏"
        else -> "媒体读取失败，请检查网络或文件"
    }
}
