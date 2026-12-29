package com.example.piliplus.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import java.util.concurrent.atomic.AtomicReference

// One instance per player. Only the report queue touches checkedConsent.
internal class PlaybackReports(private val app: PiliApp, private val owner: Active,
                               private val bvid: String, private val cid: Long,
                               private val episode: EpisodeMedia? = null) {
    private var checkedConsent: Any? = null
    private var queuedConsent: Any? = null
    private var lastSeconds = 0L

    fun save(seconds: Long) {
        val consent = owner.reportConsent() ?: return
        if (seconds == 0L || (consent === queuedConsent && seconds == lastSeconds)) return
        fun allowed() = owner.reportConsent() === consent && !app.prefs.getBoolean("private", false)
        if (!allowed()) return
        lastSeconds = seconds
        queuedConsent = consent
        app.reports.launch {
            if (!allowed()) return@launch
            try {
                app.accounts.scopedFor(owner, Purpose.HISTORY) { session ->
                    if (checkedConsent !== consent) {
                        if (historyPaused(session)) {
                            if (owner.stopReporting(consent)) app.note("账号已暂停观看记录，未上传播放进度")
                            return@scopedFor
                        }
                        checkedConsent = consent
                    }
                    if (allowed()) {
                        if (episode == null) heartbeat(session, bvid, cid, seconds)
                        else episodeHeartbeat(session, episode, seconds)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (owner.stopReporting(consent)) app.note("同步失败，已暂停上传播放进度")
            }
        }
    }
}

// Load runs on IO. Drain prior writes before a rapid reopen, without delaying explicit seeks.
// A cancelled page owns its read call only. Final heartbeats survive leaving the page.
internal suspend fun PiliApp.loadVideoStart(detail: Detail, route: String, account: Active?,
                                            expected: Identity = accounts.state.value): VideoStart {
    val recorder = accounts.playbackOwner(account, Purpose.HISTORY, expected)
    if (recorder == null || '@' in route || route.option("seek") != null ||
        !prefs.getBoolean("resume", true) || prefs.getBoolean("private", false))
        return videoStart(detail, route, account, recorder = recorder)
    if (recorder.reportHistory.value) reports.async { Unit }.await()
    return suspendCancellableCoroutine { continuation ->
        val pending = AtomicReference<Call>()
        continuation.invokeOnCancellation { pending.get()?.cancel() }
        continuation.resumeWith(runCatching {
            videoStart(detail, route, account, recorder) { call ->
                pending.set(call)
                if (!continuation.isActive) call.cancel()
            }
        })
    }
}

internal data class VideoStart(val part: Int, val position: Long?)

// An explicit part or CID constrains the account history lookup. Never carry an offset
// from another part, a different account, or the guest library into signed playback.
internal fun PiliApp.videoStart(detail: Detail, route: String, account: Active?,
                                recorder: Active? = accounts.playbackOwner(account, Purpose.HISTORY),
                                started: (Call) -> Unit = {}): VideoStart {
    val path = route.substringBefore('?')
    if ('@' in path && (account == null || account.profile.mid != route.option("historyMid"))) {
        return VideoStart(0, 0)
    }
    val page = path.substringAfter('#', "").substringBefore('@').toIntOrNull()
    val cid = route.option("cid")
    val requested = cid?.let { value -> detail.parts.indexOfFirst { it.cid == value }.takeIf { it >= 0 } }
        ?: page?.takeIf { it in detail.parts.indices }
    val index = requested ?: 0
    if (requested == null && (page != null || cid != null)) return VideoStart(0, 0)
    if (cid != null && detail.parts[index].cid != cid) return VideoStart(index, 0)
    route.option("seek")?.let { return VideoStart(index, it) }
    if (!prefs.getBoolean("resume", true) || prefs.getBoolean("private", false)) return VideoStart(index, 0)
    path.substringAfter('@', "").toLongOrNull()?.let { return VideoStart(index, it.coerceIn(0, MAX_POSITION)) }
    // A valid remote zero means restart. Only missing history can fall back to this UID's local part.
    val fallback = VideoStart(index, null)
    val history = recorder ?: return fallback
    val key = history.profile.webKey
    if (key.length < 59) return fallback
    return try {
        val params = mapOf("bvid" to detail.video.id, "cid" to detail.parts[index].cid)
        val query = signedQuery(params, key, System.currentTimeMillis() / 1000)
        val info = accounts.scopedFor(history, Purpose.HISTORY) { observing(started).signed("/x/player/wbi/v2?$query", it) }
        val last = info.str("last_play_cid").positiveId() ?: return fallback
        val match = detail.parts.indexOfFirst { it.cid == last }
        if (match < 0 || (requested != null && requested != match)) return fallback
        if (match != index && !prefs.getBoolean("continuePlayingPart", true)) return fallback
        val ms = info.str("last_play_time").toLongOrNull()?.takeIf { it in 0..MAX_POSITION } ?: return fallback
        VideoStart(match, ms)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }
}
