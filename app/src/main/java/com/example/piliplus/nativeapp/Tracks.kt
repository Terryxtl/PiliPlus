package com.example.piliplus.nativeapp

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import kotlin.math.roundToLong

data class Representation(val id: Int, val url: String, val bandwidth: Int) {
    val label get() = when (id) {
        30216 -> "64K"
        30232 -> "132K"
        30280 -> "192K"
        else -> if (bandwidth > 0) (bandwidth / 1000).toString() + " kbps" else "默认"
    }
}

data class Stream(
    val urls: List<String>, val audio: String?, val quality: Int,
    val options: List<Int>, val videoTracks: List<Representation> = emptyList(),
    val audioTracks: List<Representation> = emptyList(), val lengths: List<Long> = emptyList()
) {
    fun select(q: Int, audioIndex: Int): Stream {
        if (videoTracks.isEmpty()) return this
        val video = videoTracks.first { it.id == q }
        return copy(urls = listOf(video.url), audio = audioTracks.getOrNull(audioIndex)?.url, quality = q)
    }
}

private fun JSONObject.flag(key: String) = optBoolean(key) || optInt(key) > 0
private fun JSONObject.restricted() = listOf("is_drm", "is_preview", "is_ugc_pay_preview", "pay",
    "ugc_pay", "is_upower_exclusive", "need_vip", "need_login", "is_pay", "only_vip").any(::flag)

fun JSONObject.requirePublic() {
    if (restricted()) throw IOException("服务要求授权或受保护播放，无法公开播放")
}

fun JSONObject.playable(quality: Int): Stream {
    requirePublic()
    val dash = obj("dash")
    dash.requirePublic()
    val unavailable = list("support_formats").filter { it.restricted() }.map { it.optInt("quality") }
    fun JSONObject.track(): Representation? {
        val url = str("baseUrl").ifEmpty { str("base_url") }.https()
        if (restricted() || url.toHttpUrlOrNull() == null) return null
        return Representation(optInt("id"), url, optInt("bandwidth"))
    }
    val videos = dash.list("video").filter { it.str("codecs").startsWith("avc") }
        .mapNotNull { it.track() }.filter { it.id > 0 && it.id !in unavailable }.distinctBy { it.id }.sortedBy { it.id }
    if (videos.isNotEmpty()) {
        val audio = dash.list("audio").filter { it.str("codecs").let { c -> c.isBlank() || c.startsWith("mp4a") } }
            .mapNotNull { it.track() }.filter { it.id in listOf(0, 30216, 30232, 30280) }.sortedByDescending { it.bandwidth }
        val chosen = videos.lastOrNull { it.id <= quality } ?: videos.first()
        return Stream(listOf(chosen.url), audio.firstOrNull()?.url, chosen.id, videos.map { it.id }, videos, audio)
    }
    val segments = list("durl")
    val urls = segments.map { it.requirePublic(); it.str("url").https() }
    val times = segments.map { it.optLong("length") }
    if (urls.isEmpty() || urls.any { it.toHttpUrlOrNull() == null } || optInt("quality") in unavailable ||
        (urls.size > 1 && times.any { it <= 0 })) throw IOException("服务未提供可播放的公开视频流")
    return Stream(urls, null, optInt("quality"), emptyList(), lengths = times)
}

data class Caption(val label: String, val url: String)
data class Cue(val start: Long, val end: Long, val text: String)

fun validCaptionUrl(value: String): Boolean {
    val url = value.toHttpUrlOrNull() ?: return false
    return url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        (url.host.endsWith(".hdslb.com") || url.host.endsWith(".bilibili.com"))
}

fun JSONObject.caption(): Caption? {
    val url = str("subtitle_url").https()
    if (restricted() || !validCaptionUrl(url)) return null
    val name = str("lan_doc").ifBlank { str("lan") }.ifBlank { "字幕" }
    return Caption(if (optInt("type") == 1) "$name · AI" else name, url)
}

fun parseCues(bytes: ByteArray): List<Cue> {
    if (bytes.size > 4_000_000) throw IOException("字幕文件过大")
    return JSONObject(String(bytes)).list("body").mapNotNull {
        val start = it.optDouble("from")
        val end = it.optDouble("to")
        val text = it.str("content").trim()
        if (start >= 0 && end > start && end.isFinite() && text.isNotBlank())
            Cue((start * 1000).roundToLong(), (end * 1000).roundToLong(), text) else null
    }.sortedBy { it.start }
}

// A seek in either direction must also recover overlapping captions.
class CueTimeline(private val cues: List<Cue>) {
    private val lastEnd = LongArray(cues.size)
    init {
        for (i in cues.indices) lastEnd[i] = maxOf(cues[i].end, if (i == 0) 0 else lastEnd[i - 1])
    }
    fun textAt(position: Long): String {
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cues[mid].start <= position) low = mid + 1 else high = mid
        }
        var index = low - 1
        val active = mutableListOf<String>()
        while (index >= 0 && lastEnd[index] > position && active.size < 3) {
            val cue = cues[index--]
            if (cue.end > position) active.add(cue.text)
        }
        return active.asReversed().joinToString("\n")
    }
}
