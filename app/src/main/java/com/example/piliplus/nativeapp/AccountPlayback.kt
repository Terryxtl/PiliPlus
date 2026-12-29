package com.example.piliplus.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

// Called by Load on IO. Page cancellation and account invalidation both own this read.
internal suspend fun <T> PiliApp.playerRead(owner: Active, purpose: Purpose, read: AccountApi.(Session) -> T): T =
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

internal suspend fun PiliApp.videoStream(owner: Active?, id: String, cid: Long, quality: Int,
                                         expected: Identity = accounts.state.value): Stream {
    val dash = prefs.getBoolean("separateTracks", false)
    return authorizedVideo(owner, id, cid, quality, dash, expected)
}

// Do not infer an entitlement from the badge or a preferred audio ID.
internal fun JSONObject.authorizedDash(quality: Int, allowed: (String) -> Boolean = ::allowedMedia,
                                       dolbySupported: () -> Boolean = ::hasDolbyDecoder): Stream {
    val base = playable(quality, allowed = allowed)
    if (base.videoTracks.isEmpty()) return base
    val dash = obj("dash")
    val canDecode by lazy(dolbySupported)
    fun extra(key: String): List<Representation> {
        val group = dash.obj(key)
        if (!group.playbackAllowed() || group.has("display") && !group.optBoolean("display") &&
            group.optInt("display") != 1) return emptyList()
        val tracks = group.list("audio") + listOfNotNull(group.optJSONObject("audio"))
        return tracks.mapNotNull { track ->
            val id = track.str("id").toIntOrNull() ?: return@mapNotNull null
            val codec = track.str("codecs").lowercase()
            if (!track.playbackAllowed()) return@mapNotNull null
            if (key == "flac") {
                if (id != 30251 || codec != "flac") return@mapNotNull null
            } else if (id !in listOf(30250, 30255) || codec !in listOf("ec-3", "ec+3") || !canDecode)
                return@mapNotNull null
            val url = track.str("baseUrl").ifBlank { track.str("base_url") }.https()
            if (!allowed(url)) return@mapNotNull null
            Representation(id, url, track.optInt("bandwidth"))
        }.sortedByDescending { it.bandwidth }.distinctBy { it.id }
    }
    val extras = extra("flac") + extra("dolby")
    return base.copy(audioTracks = base.audioTracks + extras, audio = base.audio ?: extras.firstOrNull()?.url)
}

private fun hasDolbyDecoder() = runCatching {
    android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        !info.isEncoder && info.supportedTypes.any { it.equals("audio/eac3", true) }
    }
}.getOrDefault(false)

// A history grant should never be used to request playback. Unlike playview offsets,
// last_time is in seconds and is only meaningful for the last watched episode.
internal fun JSONObject.seasonOffset(sid: Long, ep: Episode): Long? {
    val progress = obj("progress")
    if (progress.str("last_ep_id").positiveId() != ep.id) return null
    for (node in listOf(this, progress)) {
        if (node.has("season_id") && node.str("season_id").positiveId() != sid ||
            node.has("ep_id") && node.str("ep_id").positiveId() != ep.id ||
            node.has("cid") && node.str("cid").positiveId() != ep.cid) return null
    }
    return progress.str("last_time").toLongOrNull()?.takeIf { it in -1..MAX_POSITION / 1000 }
        ?.coerceAtLeast(0)?.times(1000)
}

private suspend fun PiliApp.historyOffset(history: Active, sid: Long, ep: Episode): Long? = try {
    playerRead(history, Purpose.HISTORY) {
        signedRoot("/pgc/view/web/season/user/status", it, mapOf("season_id" to sid))
            .obj("result").seasonOffset(sid, ep)
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal suspend fun PiliApp.seasonStart(route: String, season: Season, owner: Active?,
                                         expected: Identity = accounts.state.value): Long? {
    val ids = season.chapters.flatMap { it.episodes }.associateBy { "ep:${it.id}" }
    if (route.startsWith("ep:")) return ids[route.substringBefore('?')]?.id
    if (!prefs.getBoolean("resume", true) || prefs.getBoolean("private", false)) return null
    val history = accounts.playbackOwner(owner, Purpose.HISTORY, expected)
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

internal suspend fun PiliApp.episodeStart(owner: Active?, season: Season, ep: Episode, explicit: Long?,
                                          expected: Identity = accounts.state.value): Pair<EpisodeMedia, Long> {
    val sid = season.entry.id.substringAfter(':').toLong()
    val quality = prefs.getInt("quality", 32)
    val dash = prefs.getBoolean("separateTracks", false)
    val incognito = prefs.getBoolean("private", false)
    val resume = !incognito && prefs.getBoolean("resume", true)
    require(ep.available && ep.id > 0 && ep.cid > 0 && sid > 0)
    val video = if (incognito) null else accounts.playbackOwner(owner, Purpose.VIDEO, expected)
    val history = if (incognito) null else accounts.playbackOwner(owner, Purpose.HISTORY, expected)
    val sameUid = video != null && video.profile.mid == history?.profile?.mid
    if (resume && explicit == null && history?.reportHistory?.value == true) reports.async { Unit }.await()
    val media = when {
        video == null -> api.guest { episodeMedia(ep, quality, dash, sid) }
        // Selecting a different media account must never import its resume offset.
        !sameUid -> authorizedEpisode(owner, ep, quality, dash, sid, expected).copy(remotePosition = null)
        else -> playerRead(video, Purpose.VIDEO) { session ->
            val root = signedRoot("/pgc/player/web/v2/playurl", session, mapOf("ep_id" to ep.id, "cid" to ep.cid,
                "season_id" to sid, "qn" to quality, "fnval" to if (dash) 4048 else 1, "fnver" to 0))
            root.requirePlayable()
            val data = root.getJSONObject("result")
            data.parseEpisode(ep, quality, sid, session::mediaUrl)
        }
    }
    val start = explicit?.takeIf { it in 0..MAX_POSITION } ?: if (!resume) 0L else
        media.remotePosition ?: history?.takeUnless { sameUid }?.let { historyOffset(it, sid, ep) }
            ?: resumePosition(Shelf.HISTORY, "ep:${ep.id}", owner?.profile?.mid ?: 0L)
    return media to start
}

internal fun AccountApi.episodeHeartbeat(session: Session, media: EpisodeMedia, seconds: Long) {
    val ep = media.episode
    require(media.seasonId > 0 && ep.available && ep.id > 0 && ep.cid > 0 && seconds >= -1)
    signed("/x/click-interface/web/heartbeat", session, form = buildMap {
        if (ep.aid != null) put("aid", ep.aid) else ep.bvid?.let { put("bvid", it) }
        put("cid", ep.cid)
        put("epid", ep.id)
        put("sid", media.seasonId)
        put("type", if (ep.aid != null) 10 else 4)
        media.subType?.let { put("sub_type", it) }
        put("played_time", seconds)
    })
}
