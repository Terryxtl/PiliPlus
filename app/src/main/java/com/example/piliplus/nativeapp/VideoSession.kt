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
// Background playback requires explicit opt-in for the currently open media.
internal class VideoSession(private val app: PiliApp, private val player: ExoPlayer) : DefaultLifecycleObserver {
    private var session: MediaSession? = null
    private val service = Intent(app, AudioPlaybackService::class.java)
    var background by mutableStateOf(false)
        private set

    override fun onStart(owner: LifecycleOwner) {
        if (session == null && !app.prefs.getBoolean("private", false)) session = foregroundSession(app, player)
    }

    fun toggleBackground() {
        if (background) {
            detach()
            return
        }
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
