package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.io.IOException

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
    /** aid of the first video result, 0 when absent; a digits-only keyword equal to it opens that video. */
    val firstAid: Long = 0,
)

// ---- 视频筛选 (upstream ArchiveFilterType, VideoDurationType, VideoZoneType, VideoPubTimeType) ----

internal val SEARCH_ORDERS = listOf("totalrank" to "默认排序", "click" to "播放多", "pubdate" to "新发布",
    "dm" to "弹幕多", "stow" to "收藏多", "scores" to "评论多")
internal val SEARCH_DURATIONS = listOf("全部时长", "0-10分钟", "10-30分钟", "30-60分钟", "60分钟+")
internal val SEARCH_ZONES = listOf("全部" to 0, "动画" to 1, "番剧" to 13, "国创" to 167, "音乐" to 3,
    "舞蹈" to 129, "游戏" to 4, "知识" to 36, "科技" to 188, "运动" to 234, "汽车" to 223, "生活" to 160,
    "美食" to 221, "动物" to 217, "鬼畜" to 119, "时尚" to 115, "资讯" to 202, "娱乐" to 5, "影视" to 181,
    "记录" to 177, "电影" to 23, "电视" to 11)
internal val SEARCH_PUB_TIMES = listOf("不限", "最近一天", "最近一周", "最近半年")

/**
 * Video filters for the 视频 tab and the 综合 tab. Zero means "not set" for every field. [pubBegin]
 * and [pubEnd] are Unix seconds (pubtime_begin_s / pubtime_end_s).
 */
internal data class SearchVideoFilter(
    val order: String = "", val duration: Int = 0, val tids: Int = 0,
    val pubBegin: Long = 0, val pubEnd: Long = 0,
) {
    /** Only video search accepts a duration. */
    fun args(withDuration: Boolean): List<Pair<String, Any>> = buildList {
        if (order.isNotEmpty()) add("order" to order)
        if (withDuration && duration > 0) add("duration" to duration)
        if (tids > 0) add("tids" to tids)
        if (pubBegin > 0) add("pubtime_begin_s" to pubBegin)
        if (pubEnd > 0) add("pubtime_end_s" to pubEnd)
    }
}

/**
 * Start and end (Unix seconds, local time) for a preset publish range, as upstream: today, the last
 * 7 days or the last 180 days, each from 00:00:00 to today 23:59:59. Index 0 (不限) gives (0, 0).
 */
internal fun pubTimeRange(index: Int, now: java.util.Calendar = java.util.Calendar.getInstance()): Pair<Long, Long> {
    val back = when (index) { 1 -> 0; 2 -> 6; 3 -> 179; else -> return 0L to 0L }
    return dayStart(now, -back) to dayEnd(now)
}

/** Local 00:00:00 of [day] shifted by [offsetDays], in Unix seconds. */
internal fun dayStart(day: java.util.Calendar, offsetDays: Int = 0): Long {
    val c = day.clone() as java.util.Calendar
    c.add(java.util.Calendar.DAY_OF_MONTH, offsetDays)
    c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0)
    c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
    return c.timeInMillis / 1000
}

/** Local 23:59:59 of [day], in Unix seconds. */
internal fun dayEnd(day: java.util.Calendar): Long = dayStart(day, 1) - 1

// The search service can return code=0 with a verification voucher instead of results.
// Never log, display or replay it. Let the user retry the same page later.
internal fun JSONObject.searchData(): JSONObject {
    val data = getJSONObject("data")
    if (!data.isNull("v_voucher")) throw IOException("服务限制了本次访问，请稍后重试")
    return data
}

internal fun JSONObject.searchPages(type: String): Int {
    val info = obj("pageinfo").obj(type)
    return listOf(info.optInt("pages"), info.optInt("numPages"), optInt("numPages"))
        .firstOrNull { it > 0 } ?: 0
}

internal data class SearchBatch<T>(val items: List<T>, val pages: Int, val firstAid: Long = 0,
                                   val header: SearchAllPage? = null)

internal fun Bili.searchAll(keyword: String, page: Int, filter: SearchVideoFilter = SearchVideoFilter()): SearchAllPage {
    require(keyword.isNotBlank())
    return parseSearchAll(api("/x/web-interface/wbi/search/all/v2", "keyword" to keyword, "page" to page,
        *filter.args(withDuration = false).toTypedArray(), "page_size" to 20, "platform" to "pc").searchData())
}

internal data class SearchVideoPage(val videos: List<Entry>, val firstAid: Long, val total: Int, val pages: Int) {
    fun batch() = SearchBatch(videos, pages, firstAid)
}

/** 视频 tab with the upstream filters (SearchHttp.searchByType, search_type=video). */
internal fun Bili.searchVideos(keyword: String, page: Int, filter: SearchVideoFilter): SearchVideoPage {
    require(keyword.isNotBlank() && page >= 1)
    return parseSearchVideos(api("/x/web-interface/wbi/search/type", "search_type" to "video", "keyword" to keyword,
        "page" to page, *filter.args(withDuration = true).toTypedArray(), "page_size" to 20, "platform" to "pc",
        "web_location" to 1430654).searchData())
}

internal fun parseSearchVideos(data: JSONObject): SearchVideoPage {
    val items = data.list("result")
    return SearchVideoPage(items.mapNotNull { it.allResultVideo() }.distinctBy { it.id },
        items.firstOrNull()?.resultAid() ?: 0L, data.optInt("numResults"), data.searchPages("video"))
}

private fun JSONObject.resultAid(): Long =
    if (str("type") == "live_room" || videoId(str("bvid")) == null) 0
    else optLong("aid", optLong("id")).coerceAtLeast(0)

private const val AV_TABLE = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
private val avKeyword = Regex("""av(\d{1,16})""", RegexOption.IGNORE_CASE)
private val bvKeyword = Regex("""bv1[0-9a-zA-Z]{9}""", RegexOption.IGNORE_CASE)

/** av to BV, as upstream IdUtils.av2bv. */
internal fun searchAvToBv(aid: Long): String? {
    if (aid <= 0 || aid >= (1L shl 51)) return null
    val chars = "BV1000000000".toCharArray()
    var index = chars.lastIndex
    var rest = ((1L shl 51) or aid) xor 23442827791579L
    while (rest > 0 && index >= 0) {
        chars[index--] = AV_TABLE[(rest % 58).toInt()]
        rest /= 58
    }
    chars[3] = chars[9].also { chars[9] = chars[3] }
    chars[4] = chars[7].also { chars[7] = chars[4] }
    return String(chars)
}

/**
 * Upstream SearchVideoController.jump2Video: a keyword that is exactly an av or BV number opens that
 * video (the results stay below it). Returns the video route or null.
 */
internal fun searchJumpRoute(keyword: String): String? {
    val text = keyword.trim()
    avKeyword.matchEntire(text)?.let { return searchAvToBv(it.groupValues[1].toLong()) }
    if (bvKeyword.matchEntire(text) != null) return videoId("BV" + text.substring(2))
    return null
}

/** Upstream onPushDetail: a digits-only keyword equal to the first result's aid opens it. */
internal fun searchAidRoute(keyword: String, firstAid: Long): String? {
    val aid = keyword.trim().takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull() ?: return null
    return if (aid == firstAid) searchAvToBv(aid) else null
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
    val firstAid = data.list("result").firstOrNull { it.str("result_type") == "video" }
        ?.list("data")?.firstOrNull()?.resultAid() ?: 0L
    return SearchAllPage(byType["video"].orEmpty().distinctBy { it.id }, groups, counts,
        data.searchPages("video"), firstAid)
}

internal fun JSONObject.allResultVideo(): Entry? {
    if (str("type") == "live_room") return liveEntry()
    val id = videoId(str("bvid")) ?: return null
    val play = optLong("play", -1)
    val info = listOfNotNull(if (play >= 0) "${countText(play)}播放" else null,
        str("duration").takeIf { it.isNotBlank() }).joinToString(" · ")
    return Entry(id, str("title").clean().ifBlank { id }, str("pic").https(),
        str("author").ifBlank { obj("owner").str("name") }.clean(),
        str("mid").ifBlank { obj("owner").str("mid") }.takeIf { it.toLongOrNull()?.let { mid -> mid > 0 } == true }.orEmpty(),
        info)
}

internal fun JSONObject.allResultUser(): Entry? {
    val mid = str("mid").toLongOrNull()?.takeIf { it > 0 } ?: return null
    val fans = optLong("fans", -1)
    val videos = optLong("videos", -1)
    val info = listOfNotNull(if (fans >= 0) "${countText(fans)}粉丝" else null,
        if (videos >= 0) "${videos}个视频" else null).joinToString(" · ")
    return Entry("user:$mid", str("uname").clean().ifBlank { "UID $mid" }, str("upic").https(),
        str("usign").clean().ifBlank { "UID $mid" }, mid.toString(), info)
}
