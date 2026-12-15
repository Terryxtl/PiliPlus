package com.example.piliplus.nativeapp

import org.json.JSONObject

// Port of upstream SearchHttp.searchAll (lib/http/search.dart) and SearchAllData (lib/models/search/result.dart).
// The path is under /wbi/, so Bili.api() signs it already.

/** Search types in the order of the search page's category chips (Discovery.kt `types`, without 综合). */
internal val SEARCH_TYPE_ORDER = listOf("video", "media_bangumi", "media_ft", "live_room", "bili_user", "article")

/** Groups shown above the videos on the first page, in display order, with their headings. */
internal val SEARCH_ALL_GROUPS = listOf(
    "media_bangumi" to "相关番剧",
    "media_ft" to "相关影视",
    "bili_user" to "相关用户",
    "live_room" to "相关直播",
)

internal data class SearchGroup(val type: String, val title: String, val entries: List<Entry>)

internal data class SearchAllPage(
    val videos: List<Entry>,
    val groups: List<SearchGroup>,
    /** Result counts by search type, from `top_tlist` or `pageinfo`; missing types are absent. */
    val counts: Map<String, Int>,
    val pages: Int,
)

internal fun Bili.searchAll(keyword: String, page: Int): SearchAllPage {
    require(keyword.isNotBlank())
    return parseSearchAll(api("/x/web-interface/wbi/search/all/v2", "keyword" to keyword, "page" to page,
        "page_size" to 20, "platform" to "pc").obj("data"))
}

internal fun parseSearchAll(data: JSONObject): SearchAllPage {
    val byType = mutableMapOf<String, MutableList<Entry>>()
    for (item in data.list("result")) {
        val type = item.str("result_type")
        val parse: (JSONObject) -> Entry? = when (type) {
            "video" -> JSONObject::allResultVideo
            "media_bangumi", "media_ft" -> JSONObject::seasonEntry
            "bili_user" -> JSONObject::allResultUser
            "live_room" -> JSONObject::liveEntry
            else -> continue
        }
        byType.getOrPut(type) { mutableListOf() } += item.list("data").mapNotNull(parse)
    }
    val groups = SEARCH_ALL_GROUPS.mapNotNull { (type, title) ->
        byType[type]?.distinctBy { it.id }?.takeIf { it.isNotEmpty() }?.let { SearchGroup(type, title, it) }
    }
    val counts = mutableMapOf<String, Int>()
    val pageInfo = data.obj("pageinfo")
    val top = data.obj("top_tlist")
    for (type in SEARCH_TYPE_ORDER) {
        val count = when {
            top.has(type) -> top.optInt(type, -1)
            pageInfo.has(type) -> pageInfo.obj(type).optInt("numResults", -1)
            else -> -1
        }
        if (count >= 0) counts[type] = count
    }
    return SearchAllPage(byType["video"].orEmpty().distinctBy { it.id }, groups, counts,
        data.optInt("numPages", 0).coerceAtLeast(0))
}

private fun JSONObject.allResultVideo(): Entry? {
    val id = videoId(str("bvid")) ?: return null
    val play = optLong("play", -1)
    val info = listOfNotNull(if (play >= 0) "${countText(play)}播放" else null,
        str("duration").takeIf { it.isNotBlank() }).joinToString(" · ")
    return Entry(id, str("title").clean().ifBlank { id }, str("pic").https(),
        str("author").ifBlank { obj("owner").str("name") }.clean(),
        str("mid").ifBlank { obj("owner").str("mid") }.takeIf { it.toLongOrNull()?.let { mid -> mid > 0 } == true }.orEmpty(),
        info)
}

private fun JSONObject.allResultUser(): Entry? {
    val mid = optLong("mid").takeIf { it > 0 } ?: return null
    val fans = optLong("fans", -1)
    val videos = optLong("videos", -1)
    val info = listOfNotNull(if (fans >= 0) "${countText(fans)}粉丝" else null,
        if (videos >= 0) "${videos}个视频" else null).joinToString(" · ")
    return Entry("user:$mid", str("uname").clean().ifBlank { "UID $mid" }, str("upic").https(),
        str("usign").clean().ifBlank { "UID $mid" }, mid.toString(), info)
}
