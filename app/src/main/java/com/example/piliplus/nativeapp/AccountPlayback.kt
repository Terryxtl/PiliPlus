package com.example.piliplus.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

// Called by Load on IO. Page cancellation and account invalidation both own this read.
private suspend fun <T> PiliApp.playerRead(owner: Active, purpose: Purpose, read: AccountApi.(Session) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val current = AtomicReference<Call>()
        continuation.invokeOnCancellation { current.get()?.cancel() }
        continuation.resumeWith(runCatching {
            accounts.scopedFor(owner, purpose) { session ->
                observing { call ->
                    current.set(call)
                    if (!continuation.isActive) call.cancel()
                }.read(session)
            }
        })
    }

internal suspend fun PiliApp.videoStream(owner: Active?, id: String, cid: Long, quality: Int): Stream {
    val dash = prefs.getBoolean("separateTracks", false)
    return authorizedVideo(owner, id, cid, quality, dash)
}

// The presence of a membership or badge alone never grants access. Only consider the
// FLAC representation actually returned by the authenticated endpoint for this media.
internal fun JSONObject.authorizedDash(quality: Int, allowed: (String) -> Boolean = ::allowedMedia): Stream {
    if (!canWatch() || !obj("dash").canWatch()) throw IOException("没有可用的授权播放源")
    val base = playable(quality, allowed = allowed)
    val flac = obj("dash").obj("flac")
    val track = flac.obj("audio")
    if (base.videoTracks.isEmpty() || !flac.canWatch() || !track.canWatch() ||
        (flac.has("display") && !flac.optBoolean("display") && flac.optInt("display") != 1) ||
        track.optInt("id") != 30251 || !track.str("codecs").equals("flac", ignoreCase = true)) return base
    val url = track.str("baseUrl").ifBlank { track.str("base_url") }.https()
    if (!allowed(url)) return base
    val lossless = Representation(30251, url, track.optInt("bandwidth"))
    return base.copy(audioTracks = base.audioTracks + lossless, audio = base.audio ?: url)
}

internal suspend fun PiliApp.seasonStart(route: String, season: Season, owner: Active?): Long? {
    val ids = season.chapters.flatMap { it.episodes }.associateBy { "ep:${it.id}" }
    if (route.startsWith("ep:")) return ids[route.substringBefore('?')]?.id
    if (!prefs.getBoolean("resume", true) || prefs.getBoolean("private", false)) return null
    val history = owner?.forUse(Purpose.HISTORY)
    if (history != null) {
        if (history.reportHistory.value) reports.async { Unit }.await()
        val sid = season.entry.id.substringAfter(':').toLong()
        try {
            val status = playerRead(history, Purpose.HISTORY) {
                signedRoot("/pgc/view/web/season/user/status", it, mapOf("season_id" to sid)).obj("result")
            }
            val recent = status.obj("progress").str("last_ep_id").positiveId()
            if ((!status.has("season_id") || status.optLong("season_id") == sid) && recent != null)
                ids["ep:$recent"]?.let { return it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Missing account history can only fall back to this UID's local history.
        }
    }
    return writes.async {
        library.list(Shelf.HISTORY, owner?.profile?.mid ?: 0L).firstNotNullOfOrNull { ids[it.id]?.id }
    }.await()
}

internal suspend fun PiliApp.episodeStart(owner: Active?, season: Season, ep: Episode, explicit: Long?): Pair<EpisodeMedia, Long> {
    val sid = season.entry.id.substringAfter(':').toLong()
    val quality = prefs.getInt("quality", 32)
    val dash = prefs.getBoolean("separateTracks", false)
    val incognito = prefs.getBoolean("private", false)
    val resume = !incognito && prefs.getBoolean("resume", true)
    require(ep.available && ep.id > 0 && ep.cid > 0 && sid > 0)
    val video = if (incognito) null else owner?.forUse(Purpose.VIDEO)
    val history = if (incognito) null else owner?.forUse(Purpose.HISTORY)
    val sameUid = video != null && video.profile.mid == history?.profile?.mid
    if (resume && explicit == null && history?.reportHistory?.value == true) reports.async { Unit }.await()
    val media = when {
        video == null -> api.guest { episodeMedia(ep, quality, dash, sid) }
        // Selecting a different media account must never import its resume offset.
        !sameUid -> authorizedEpisode(owner, ep, quality, dash, sid).copy(remotePosition = null)
        else -> playerRead(video, Purpose.VIDEO) { session ->
            val data = signedRoot("/pgc/player/web/v2/playurl", session, mapOf("ep_id" to ep.id, "cid" to ep.cid,
                "season_id" to sid, "qn" to quality, "fnval" to if (dash) 4048 else 1, "fnver" to 0)).getJSONObject("result")
            data.parseEpisode(ep, quality, sid, session::mediaUrl)
        }
    }
    val start = explicit?.takeIf { it in 0..MAX_POSITION } ?: if (!resume) 0L else media.remotePosition
        ?: resumePosition(Shelf.HISTORY, "ep:${ep.id}", owner?.profile?.mid ?: 0L)
    return media to start
}

internal fun AccountApi.episodeHeartbeat(session: Session, media: EpisodeMedia, seconds: Long) {
    val ep = media.episode
    require(media.seasonId > 0 && ep.available && ep.id > 0 && ep.cid > 0 && seconds >= -1)
    signed("/x/click-interface/web/heartbeat", session, form = buildMap {
        ep.bvid?.let { put("bvid", it) }
        put("cid", ep.cid)
        put("epid", ep.id)
        put("sid", media.seasonId)
        put("type", 4)
        media.subType?.let { put("sub_type", it) }
        put("played_time", seconds)
    })
}
