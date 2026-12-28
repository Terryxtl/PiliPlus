package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class OfflineSegment(val size: Long, val duration: Long) {
    init { require(size in 1..MAX_TRACK_BYTES && duration in 1..MAX_POSITION) }
    fun json() = JSONObject().put("size", size).put("duration", duration)
}

internal fun mediaName(index: Int) = if (index == 0) "media.mp4" else "media-$index.mp4"

internal fun JSONObject.offlineSegments(qn: Int, course: Boolean = false): List<OfflineSource> {
    val raw = list("durl")
    if (raw.size !in 1..256 || optJSONArray("durl")?.length() != raw.size ||
        !isNull("dash") || !clearForOffline(course) || optInt("quality") != qn ||
        list("support_formats").any { it.optInt("quality") == qn && !it.clearForOffline(course) })
        throw OfflineError("服务未提供所选画质的可缓存 MP4")
    val segments = raw.mapIndexed { index, segment ->
        val url = segment.str("url").toHttpUrlOrNull()
        val size = segment.optLong("size")
        val length = segment.optLong("length")
        if (!segment.clearForOffline(course) || url == null || !url.isHttps || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || !url.host.endsWith(".bilivideo.com") ||
            size !in 1..MAX_TRACK_BYTES || raw.size > 1 && (length !in 1..MAX_POSITION ||
                segment.optInt("order", -1) != index + 1))
            throw OfflineError("服务未提供可验证的分段地址、顺序和大小")
        OfflineSource(url, size, duration = length)
    }
    if (segments.size > 1 && (segments.sumOf { it.duration } > MAX_POSITION ||
        segments.distinctBy { it.url }.size != segments.size))
        throw OfflineError("视频分段信息异常")
    return segments
}

internal fun Bili.offlineDanmaku(cid: Long, duration: Long): ByteArray {
    if (duration !in 1..(DM_SEGMENT_MS * 240)) throw OfflineError("服务未提供有效时长，无法缓存弹幕")
    val saved = JSONArray()
    var bytes = 0
    for (index in 1..segmentAt(duration - 1)) {
        for (dm in parseDmSegment(danmakuSegment(cid, index), keepTimeline = true)) {
            if (dm.ms > duration || segmentAt(dm.ms) != index) continue
            val entry = JSONObject().put("ms", dm.ms).put("mode", dm.mode).put("color", dm.color)
                .put("text", dm.message).put("weight", dm.weight).put("font", dm.fontSize).put("user", dm.user)
            if (dm.vip) entry.put("vip", true)
            bytes += entry.toString().toByteArray().size + 1
            if (bytes >= MAX_DM_BYTES || saved.length() >= 40_000) throw OfflineError("弹幕过多，请关闭弹幕缓存")
            saved.put(entry)
        }
    }
    return if (saved.length() == 0) ByteArray(0) else saved.toString().toByteArray()
}

private const val MAX_DM_BYTES = 6_000_000

internal fun File.cachedDanmaku(): List<Bullet> {
    if (length() !in 1..MAX_DM_BYTES.toLong()) throw OfflineError("服务不可用，弹幕缓存异常")
    return JSONArray(readText()).objects().mapNotNull {
        Bullet(it.getLong("ms"), it.getInt("mode"), it.getInt("color"), it.getString("text"),
            it.str("user"), weight = it.optInt("weight"), fontSize = it.optInt("font", 25),
            vip = it.optBoolean("vip", false)).decodeMotion()
    }
}
