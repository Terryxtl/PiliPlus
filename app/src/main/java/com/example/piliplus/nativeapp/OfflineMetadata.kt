package com.example.piliplus.nativeapp

import org.json.JSONArray
import org.json.JSONObject

internal data class OfflineMark(val ms: Long, val label: String)

internal data class OfflineMetadata(
    val duration: Long = 0, val audio: Int = 0, val width: Int = 0, val height: Int = 0,
    val marks: List<OfflineMark> = emptyList()
) {
    fun json() = JSONObject().put("duration", duration).put("audio", audio)
        .put("width", width).put("height", height).put("marks", JSONArray(marks.map {
            JSONObject().put("ms", it.ms).put("title", it.label)
        }))

    constructor(data: JSONObject) : this(data.optLong("duration"), data.optInt("audio"),
        data.optInt("width"), data.optInt("height"), data.list("marks").take(128).mapNotNull {
            val ms = it.optLong("ms", -1)
            if (ms !in 0..MAX_POSITION) null else OfflineMark(ms, it.str("title").take(120))
        })
}

internal fun OfflineItem.mediaLabel(): String {
    val info = metadata
    return buildList {
        if (options.format != OfflineFormat.AUDIO) add(qualityLabel(quality))
        add(options.format.label)
        if (options.format == OfflineFormat.DASH) add(options.codec.name)
        if (info.width > 0 && info.height > 0) add("${info.width}×${info.height}")
        if (options.format != OfflineFormat.MP4)
            audioQualities[info.audio.takeIf { it > 0 } ?: options.audioId]?.let { add(it) }
        if (segments.isNotEmpty()) add("${segments.size} 段")
        if (info.duration > 0) add(clock(info.duration / 1000))
    }.joinToString(" · ")
}
