package com.example.piliplus.nativeapp

import android.net.Uri
import org.json.JSONObject

// Tags under a video's description (upstream lib/http/user.dart videoTags, Api.videoTags).
// A plain GET on the web interface: no WBI signing, so nothing to add to Bili.api()'s signed paths.
private const val VIDEO_TAGS_PATH = "/x/web-interface/view/detail/tag"

/** One tag. [type] is upstream's tag_type: "bgm", "topic" or anything else (plain tag). */
internal data class VideoTag(val id: Long, val name: String, val type: String, val musicId: String)

/** Parses the root of the tag response; items without a usable name are dropped. */
internal fun parseVideoTags(root: JSONObject): List<VideoTag> = root.list("data").mapNotNull {
    val name = it.str("tag_name").trim()
    if (name.isEmpty()) return@mapNotNull null
    VideoTag(it.optLong("tag_id").coerceAtLeast(0), name, it.str("tag_type"), it.str("music_id").trim())
}

/** Tags of one video part. [cid] is optional upstream; pass 0 to leave it out. */
internal fun Bili.videoTags(bvid: String, cid: Long): List<VideoTag> {
    val args: Array<Pair<String, Any>> =
        if (cid > 0) arrayOf("bvid" to bvid, "cid" to cid) else arrayOf("bvid" to bvid)
    return parseVideoTags(api(VIDEO_TAGS_PATH, *args))
}

/** Text shown for a tag, as upstream: BGM tags swap "发现" for "♫ BGM：", topics get a leading "#". */
internal fun videoTagLabel(tag: VideoTag): String = when (tag.type) {
    "bgm" -> tag.name.replaceFirst("发现", "♫ BGM：")
    "topic" -> "#${tag.name}"
    else -> tag.name
}

/**
 * Route opened by a tap: BGM → music page, topic → topic page, anything else → a search for the
 * tag name. A BGM or topic tag without a usable id falls back to the search.
 */
internal fun videoTagRoute(tag: VideoTag): String {
    when (tag.type) {
        "bgm" -> musicId("music:${tag.musicId}")?.let { return "music:$it" }
        "topic" -> if (tag.id > 0) return "topic:${tag.id}"
    }
    return searchRoute(tag.name)
}

/** Route that opens Search with [keyword] already searched: "search:<encoded keyword>". */
internal fun searchRoute(keyword: String): String = "search:" + Uri.encode(keyword.trim())

/** Keyword of a "search:<encoded keyword>" route; null for "search" itself and anything else. */
internal fun searchKeyword(route: String): String? =
    route.takeIf { it.startsWith("search:") }?.substringAfter(':')?.let(Uri::decode)?.trim()?.takeIf { it.isNotEmpty() }
