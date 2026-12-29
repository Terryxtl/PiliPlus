package com.example.piliplus.nativeapp

import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

internal fun PiliApp.liveDefaultQn(): Int {
    val network = getSystemService(ConnectivityManager::class.java)
    val mobile = runCatching {
        network?.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }.getOrNull() == true
    return (if (mobile) LivePrefs.mobile else LivePrefs.normal).read(prefs)
}

internal val liveDecoders by lazy {
    val available = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder }
            .flatMap { it.supportedTypes.toList() }.toSet()
    }.getOrDefault(emptySet())
    buildSet {
        add("avc")
        if ("video/hevc" in available) add("hevc")
        if ("video/av01" in available) add("av1")
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun PiliApp.livePlayer(): ExoPlayer {
    val mb = LivePrefs.mb.read(prefs)
    val ms = LivePrefs.seconds.read(prefs) * 1000
    val values = prefs.all
    if (ms == 0 && LivePrefs.mb.key !in values && "bufferSize" !in values) return createPlayer()
    val control = DefaultLoadControl.Builder().apply {
        if (ms > 0) setBufferDurationsMs(minOf(ms, 5000), ms, minOf(ms, 1000), minOf(ms, 2000))
        setTargetBufferBytes(liveTargetBytes(mb, values["bufferSize"] as? Number))
    }.build()
    return ExoPlayer.Builder(this).setLoadControl(control).build()
}

internal data class LiveLine(
    val url: String, val format: String, val codec: String, val quality: Int, val options: Map<Int, String>
) {
    val variant get() = "$format/$codec"
    val label get() = (if (format == "flv") "FLV" else "HLS · ${format.uppercase()}") + " · ${codec.uppercase()}"
}

internal data class LivePlay(
    val status: Int, val lines: List<LiveLine> = emptyList(), val portrait: Boolean = false, val liveTime: Long = 0
) {
    val quality get() = lines.firstOrNull()?.quality ?: 0
    val options get() = lines.firstOrNull()?.options.orEmpty()
    fun choose(variant: String, cdn: Int, qn: Int): Int {
        val preferred = lines.filter { it.variant == variant }
        val source = preferred.firstOrNull { it.quality == qn } ?: preferred.firstOrNull()
            ?: lines.firstOrNull { it.quality == qn } ?: lines.firstOrNull() ?: return 0
        val matches = lines.indices.filter { lines[it].variant == source.variant && lines[it].quality == source.quality }
        return matches.getOrNull(cdn - 1) ?: matches.first()
    }
    fun alternatives(index: Int) = lines.indices.filter { lines[it].quality == lines[index].quality }
        .sortedBy { lines[it].variant != lines[index].variant }
}

/** A network transition changes only the automatic selection. No playback request on network loss. */
@androidx.compose.runtime.Composable
internal fun ObserveLiveNetwork(app: PiliApp, onDefault: (Int) -> Unit) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val latest = androidx.compose.runtime.rememberUpdatedState(onDefault)
    androidx.compose.runtime.DisposableEffect(app, lifecycle) {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var closed = false
        var previous = app.liveDefaultQn()
        val monitor = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) {
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
                handler.post {
                    if (closed || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@post
                    if (manager?.activeNetwork != network) return@post
                    val next = app.liveDefaultQn()
                    if (previous != next) {
                        previous = next
                        latest.value(next)
                    }
                }
            }
        }
        val registered = runCatching { manager?.registerDefaultNetworkCallback(monitor) }.isSuccess
        onDispose {
            closed = true
            if (registered) runCatching { manager?.unregisterNetworkCallback(monitor) }
        }
    }
}

internal fun liveTargetBytes(liveMb: Int, normalMb: Number?): Int {
    val effective = if (liveMb > 0) liveMb.toDouble() else
        (normalMb?.toDouble()?.takeIf { it.isFinite() && it > 0 } ?: 4.0) * 2
    return (effective.coerceIn(1.0, 128.0) * 1048576).toInt()
}
