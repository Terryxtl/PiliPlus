package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class OfflineFormat(val label: String) {
    MP4("MP4"), DASH("DASH"), AUDIO("仅音频")
}

internal val audioQualities = mapOf(0 to "自动", 30216 to "64K", 30232 to "132K", 30280 to "192K",
    30250 to "杜比全景声", 30255 to "杜比全景声 30255", 30251 to "Hi-Res 无损")
internal val offlineLevels = listOf(6, 16, 32, 64, 74, 80, 100, 112, 116, 120, 125, 126, 127, 129)

internal data class OfflineOptions(
    val format: OfflineFormat = OfflineFormat.MP4,
    val audioId: Int = 0,
    val subtitles: Boolean = false,
    val codec: VideoCodec = VideoCodec.AVC,
    val danmaku: Boolean = false,
    val chapters: Boolean = false
) {
    init { require(audioId in audioQualities) }
}

internal data class OfflineFiles(val video: Long, val audio: Long, val captions: Long,
    val dm: Long, val segments: List<OfflineSegment>, val metadata: OfflineMetadata) {
    val total get() = video + audio + captions + dm
}

internal data class CachedCaption(val label: String, val cues: List<Cue>)
internal data class OfflinePlayback(val stream: Stream, val position: Long, val subtitles: List<CachedCaption> = emptyList(),
    val danmaku: List<Bullet> = emptyList())

internal data class OfflinePlan(val sources: List<OfflineSource>, val duration: Long, val marks: List<OfflineMark>)

internal fun Bili.offlinePlan(task: OfflineItem): OfflinePlan {
    val video = if (task.episode != null) episodeDownload(task) else {
        val detail = detail(task.bvid)
        if (!detail.offlineAllowed || detail.parts.none { it.cid == task.cid })
            throw OfflineError("服务未授权该分集离线缓存")
        val mp4 = task.options.format == OfflineFormat.MP4
        val response = api("/x/player/wbi/playurl", "bvid" to task.bvid, "cid" to task.cid,
            "qn" to task.quality, "fnval" to if (mp4) 16 else 4048, "fnver" to 0,
            *if (mp4) arrayOf("platform" to "html5") else emptyArray())
        val data = response.getJSONObject("data")
        if (!response.clearForOffline() || data.has("cid") && data.optLong("cid") != task.cid ||
            data.has("bvid") && data.str("bvid") != task.bvid)
            throw OfflineError("服务未授权指定的分集")
        data
    }
    val sources = if (task.options.format == OfflineFormat.MP4) video.offlineSegments(task.quality, task.episode?.kind == OfflineKind.COURSE)
        else video.offlineDash(task)
    val duration = video.optLong("timelength").takeIf { it > 0 }
        ?: if (sources.size > 1 && !sources.last().audio) sources.sumOf { it.duration }
        else video.obj("dash").optLong("duration").takeIf { it in 1..(MAX_POSITION / 1000) }?.times(1000)
            ?: sources.first().duration
    val marks = if (task.options.chapters && task.episode != null)
        parseEpisodeClips(video).filter { it.start >= 0 && it.end <= MAX_POSITION }.take(128).map {
            OfflineMark(it.end, if (it.category == SegmentCategory.INTRO) "跳过片头" else "跳过片尾")
        } else emptyList()
    return OfflinePlan(sources, duration.takeIf { it in 1..MAX_POSITION } ?: 0, marks)
}

internal fun JSONObject.offlineDash(task: OfflineItem): List<OfflineSource> {
    val course = task.episode?.kind == OfflineKind.COURSE
    val dash = obj("dash")
    val qn = task.quality
    if (!clearForOffline(course) || !dash.clearForOffline(course) || !isNull("durl") ||
        optInt("quality") != qn || list("support_formats").any { it.optInt("quality") == qn && !it.clearForOffline(course) })
        throw OfflineError("服务未授权所选画质的分轨缓存")
    fun JSONObject.source(audio: Boolean, mime: String): OfflineSource {
        val url = str("baseUrl").ifEmpty { str("base_url") }.toHttpUrlOrNull()
        val size = optLong("size", 0)
        if (!clearForOffline(course) || url == null || !url.isHttps || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || !url.host.endsWith(".bilivideo.com") ||
            size !in 0..MAX_TRACK_BYTES)
            throw OfflineError("媒体受保护或地址异常")
        return OfflineSource(url, size, audio, mime = mime,
            audioId = if (audio) optInt("id") else 0,
            width = optInt("width").takeIf { it in 1..32768 } ?: 0,
            height = optInt("height").takeIf { it in 1..32768 } ?: 0)
    }
    val codec = task.options.codec
    val audioOnly = task.options.format == OfflineFormat.AUDIO
    val video = dash.list("video").firstOrNull {
        val available = VideoCodec.from(it.str("codecs"))
        it.optInt("id") == qn && available != null && (audioOnly || available == codec)
    } ?: throw OfflineError("未提供所选画质的 $codec 视频")
    val audioId = task.options.audioId
    val extra = when (audioId) {
        30250, 30255 -> dash.obj("dolby")
        30251 -> dash.obj("flac")
        else -> null
    }
    if (extra != null && !extra.clearForOffline(course)) throw OfflineError("服务未授权该音轨")
    val candidates = if (extra == null) dash.list("audio") else
        extra.list("audio") + listOfNotNull(extra.optJSONObject("audio"))
    val mime = when (audioId) {
        30250, 30255 -> "audio/eac3"
        30251 -> "audio/flac"
        else -> "audio/mp4a-latm"
    }
    val audio = candidates.filter {
        val id = it.optInt("id")
        val type = it.str("codecs").substringBefore('.').lowercase()
        when (audioId) {
            30250, 30255 -> id == audioId && type in listOf("ec-3", "ec+3")
            30251 -> id == audioId && type == "flac"
            else -> id in setOf(30216, 30232, 30280) && (audioId == 0 || audioId == id) && type == "mp4a"
        }
    }.maxByOrNull { it.optInt("bandwidth") } ?: throw OfflineError("未提供所选音轨")
    val checkedVideo = video.source(false, codec.mime)
    val checkedAudio = audio.source(true, mime)
    return if (audioOnly) listOf(checkedAudio) else listOf(checkedVideo, checkedAudio)
}

internal const val MAX_TRACK_BYTES = 1L shl 40
private const val MAX_CAPTION_BYTES = 4_000_000

// Store normalized cue data only. Signed URLs and response metadata never go to disk.
internal fun Bili.offlineInfo(task: OfflineItem): JSONObject {
    if (task.bvid.isBlank()) throw OfflineError("服务未提供字幕所需的 BV 号")
    val response = api("/x/player/wbi/v2", "bvid" to task.bvid, "cid" to task.cid)
    val data = response.getJSONObject("data")
    val course = task.episode?.kind == OfflineKind.COURSE
    if (!response.clearForOffline(course) || !data.clearForOffline(course) ||
        data.has("cid") && data.optLong("cid") != task.cid ||
        data.has("bvid") && data.str("bvid") != task.bvid) throw OfflineError("服务未授权此分集的播放信息")
    return data
}

internal fun Bili.offlineCaptions(task: OfflineItem, data: JSONObject): ByteArray {
    val subtitle = data.obj("subtitle")
    val course = task.episode?.kind == OfflineKind.COURSE
    if (!subtitle.clearForOffline(course)) throw OfflineError("服务未授权字幕缓存")
    val tracks = subtitle.list("subtitles").filter { it.clearForOffline(course) }.mapNotNull { it.caption() }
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
