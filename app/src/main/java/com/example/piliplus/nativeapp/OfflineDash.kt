package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class OfflineFormat(val label: String) {
    MP4("MP4"), DASH("DASH"), AUDIO("仅音频")
}

internal val audioQualities = mapOf(0 to "自动", 30216 to "64K", 30232 to "132K", 30280 to "192K")

internal data class OfflineOptions(
    val format: OfflineFormat = OfflineFormat.MP4,
    val audioId: Int = 0,
    val subtitles: Boolean = false
) {
    init { require(audioId in audioQualities) }
}

internal data class OfflineFiles(val video: Long, val audio: Long, val captions: Long) {
    val total get() = video + audio + captions
}

internal data class CachedCaption(val label: String, val cues: List<Cue>)
internal data class OfflinePlayback(val stream: Stream, val position: Long, val subtitles: List<CachedCaption> = emptyList())

internal fun Bili.offlineTracks(task: OfflineItem): List<OfflineSource> {
    if (task.options.format == OfflineFormat.MP4) return listOf(offlineSource(task))
    val detail = detail(task.bvid)
    if (!detail.offlineAllowed || detail.parts.none { it.cid == task.cid })
        throw OfflineError("服务未授权该分集离线缓存")
    return api("/x/player/wbi/playurl", "bvid" to task.bvid, "cid" to task.cid,
        "qn" to task.quality, "fnval" to 16, "fnver" to 0).getJSONObject("data").offlineDash(task)
}

internal fun JSONObject.offlineDash(task: OfflineItem): List<OfflineSource> {
    val dash = obj("dash")
    val qn = task.quality
    if (!clearForOffline() || !dash.clearForOffline() || !isNull("durl") ||
        optInt("quality") != qn || list("support_formats").any { it.optInt("quality") == qn && !it.clearForOffline() })
        throw OfflineError("服务未授权所选画质的分轨缓存")
    fun JSONObject.source(audio: Boolean): OfflineSource {
        val url = str("baseUrl").ifEmpty { str("base_url") }.toHttpUrlOrNull()
        val size = optLong("size", 0)
        if (!clearForOffline() || url == null || !url.isHttps || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || !url.host.endsWith(".bilivideo.com") ||
            size !in 0..MAX_TRACK_BYTES)
            throw OfflineError("媒体受保护或地址异常")
        return OfflineSource(url, size, audio)
    }
    val video = dash.list("video").firstOrNull { it.optInt("id") == qn && it.str("codecs").startsWith("avc") }
        ?: throw OfflineError("未提供所选画质的 AVC 视频")
    val audio = dash.list("audio").filter {
        val id = it.optInt("id")
        id > 0 && id in audioQualities && (task.options.audioId == 0 || task.options.audioId == id) &&
            it.str("codecs").startsWith("mp4a")
    }.maxByOrNull { it.optInt("bandwidth") }
        ?: throw OfflineError("未提供所选音质的 AAC 音频")
    val tracks = listOf(video.source(false), audio.source(true))
    return if (task.options.format == OfflineFormat.AUDIO) tracks.takeLast(1) else tracks
}

internal const val MAX_TRACK_BYTES = 1L shl 40
private const val MAX_CAPTION_BYTES = 4_000_000

// Store normalized cue data only. Signed URLs and response metadata never go to disk.
internal fun Bili.offlineCaptions(task: OfflineItem): ByteArray {
    val data = api("/x/player/wbi/v2", "bvid" to task.bvid, "cid" to task.cid).obj("data")
    val subtitle = data.obj("subtitle")
    if (!data.clearForOffline() || !subtitle.clearForOffline()) throw OfflineError("服务未授权字幕缓存")
    val tracks = subtitle.list("subtitles").filter { it.clearForOffline() }.mapNotNull { it.caption() }
        .distinctBy { it.label }.take(8)
    val saved = JSONArray()
    var length = 0
    for (track in tracks) {
        val cues = cues(track)
        if (cues.isEmpty()) continue
        val body = JSONArray(cues.map {
            JSONObject().put("from", it.start / 1000.0).put("to", it.end / 1000.0).put("content", it.text)
        })
        val entry = JSONObject().put("label", track.label).put("body", body)
        length += entry.toString().toByteArray().size + 1
        if (length >= MAX_CAPTION_BYTES) throw OfflineError("字幕文件过大，请关闭字幕缓存")
        saved.put(entry)
    }
    return if (saved.length() == 0) ByteArray(0) else saved.toString().toByteArray()
}

internal fun File.cachedCaptions(): List<CachedCaption> {
    if (length() !in 1..MAX_CAPTION_BYTES.toLong()) throw OfflineError("服务不可用，字幕缓存异常")
    return JSONArray(readText()).objects().map { CachedCaption(it.getString("label"), parseCues(it.toString().toByteArray())) }
}
