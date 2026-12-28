package com.example.piliplus.nativeapp

import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// Live search, contribution rank and followed live rooms.
// Upstream: lib/http/live.dart (liveSearch, liveContributionRank, liveFollow).

private const val LIVE_HOST = "https://api.live.bilibili.com"
private const val CONTRIBUTION_RANK = "$LIVE_HOST/xlive/general-interface/v1/rank/queryContributionRank"
private const val LIVE_FOLLOW = "$LIVE_HOST/xlive/web-ucenter/user/following"

/**
 * Paths outside "/wbi/" that upstream signs with WBI. `Bili.api()` signs only the paths it
 * knows, so the integrator adds `|| path in LIVE_EXTRAS_SIGNED_PATHS` there (like
 * ARTICLE_SIGNED_PATHS). Until then the contribution rank is requested unsigned.
 */
internal val LIVE_EXTRAS_SIGNED_PATHS = setOf(CONTRIBUTION_RANK, LIVE_DANMU_INFO)

// ---- 直播搜索 ----

/** Upstream LiveSearchType: room → 正在直播, user → 主播. */
internal enum class LiveSearchType(val label: String, val searchType: String) {
    ROOM("正在直播", "live_room"),
    USER("主播", "live_user")
}

internal data class LiveAnchor(
    val mid: Long, val name: String, val face: String, val roomId: Long,
    val live: Boolean, val area: String, val fans: Long
) {
    /** User page when the result carries a UID, otherwise the room (as upstream opens it). */
    val route get() = if (mid > 0) "user:$mid" else "live:$roomId"
}

internal data class LiveSearchHits(
    val rooms: List<Entry> = emptyList(), val anchors: List<LiveAnchor> = emptyList(),
    val total: Int = 0, val pages: Int = 0
)

internal const val LIVE_SEARCH_PAGE_SIZE = 30

/**
 * Upstream calls the app endpoint /xlive/app-interface/v2/search_live with an app key
 * signature this client does not carry, so this uses the web search (WBI signed, like the
 * main search page) with the same two categories. [parseLiveSearch] also accepts the app
 * endpoint's shape (data.room.list / data.user.list).
 */
internal fun Bili.liveSearch(keyword: String, type: LiveSearchType, page: Int): LiveSearchHits {
    require(keyword.isNotBlank() && page >= 1)
    val data = api("/x/web-interface/wbi/search/type", "keyword" to keyword.trim(),
        "search_type" to type.searchType, "page" to page, "page_size" to LIVE_SEARCH_PAGE_SIZE,
        "platform" to "pc").searchData()
    return parseLiveSearch(data, type)
}

internal fun parseLiveSearch(data: JSONObject, type: LiveSearchType): LiveSearchHits {
    val items: List<JSONObject>
    var total: Int
    var pages: Int
    val app = data.optJSONObject(if (type == LiveSearchType.ROOM) "room" else "user")
    if (app != null) {
        items = app.list("list")
        total = app.optInt(if (type == LiveSearchType.ROOM) "total_room" else "total_user")
        pages = app.optInt("total_page")
    } else {
        items = when (val result = data.opt("result")) {
            is JSONArray -> result.objects()
            is JSONObject -> result.list(type.searchType)
            else -> emptyList()
        }
        total = data.optInt("numResults")
        pages = data.optInt("numPages")
        // The combined "live" search reports per-category counts under pageinfo.
        data.optJSONObject("pageinfo")?.optJSONObject(type.searchType)?.let {
            total = it.optInt("numResults", total)
            pages = it.optInt("pages", pages)
        }
    }
    return when (type) {
        LiveSearchType.ROOM -> LiveSearchHits(rooms = items.mapNotNull { it.searchRoom() }
            .distinctBy { it.id }, total = total, pages = pages)
        LiveSearchType.USER -> LiveSearchHits(anchors = items.mapNotNull { it.searchAnchor() }
            .distinctBy { it.route }, total = total, pages = pages)
    }
}

private fun JSONObject.searchRoom(): Entry? {
    val entry = liveEntry() ?: return null
    // Web results carry the anchor as uname and the cover as user_cover; app results use name.
    val by = entry.by.ifBlank { str("name").clean() }
    val info = entry.info.ifBlank { obj("watched_show").str("text_small") }
        .ifBlank { str("cate_name") }.ifBlank { str("area_v2_name") }
    return entry.copy(by = by, info = info)
}

private fun JSONObject.searchAnchor(): LiveAnchor? {
    val mid = optLong("uid", optLong("mid"))
    val room = optLong("roomid", optLong("room_id"))
    if (mid <= 0 && room <= 0) return null
    val name = str("uname").ifBlank { str("name") }.clean()
    return LiveAnchor(mid.coerceAtLeast(0), name.ifBlank { if (mid > 0) "UID $mid" else "直播间 $room" },
        str("uface").ifBlank { str("face") }.https(), room.coerceAtLeast(0),
        optInt("live_status") == 1 || optBoolean("is_live"),
        str("areaName").ifBlank { str("cate_name") }.ifBlank { str("area_v2_name") }.clean(),
        optLong("fansNum", optLong("attentions")))
}

// ---- 贡献榜 ----

/** Upstream LiveContributionRankType: title, type and switch. */
internal enum class LiveRankType(val label: String, val type: String, val switch: String) {
    ONLINE("在线榜", "online_rank", "contribution_rank"),
    DAILY("日榜", "daily_rank", "today_rank"),
    WEEKLY("周榜", "weekly_rank", "current_week_rank"),
    MONTHLY("月榜", "monthly_rank", "current_month_rank")
}

internal data class LiveContributor(
    val uid: Long, val name: String, val face: String, val rank: Int, val score: Long, val medal: String
)

internal const val LIVE_RANK_PAGE_SIZE = 100

internal fun Bili.liveContribution(roomId: Long, ruid: Long, type: LiveRankType, page: Int): List<LiveContributor> {
    require(roomId > 0 && ruid > 0 && page >= 1)
    val data = api(CONTRIBUTION_RANK, "ruid" to ruid, "room_id" to roomId, "page" to page,
        "page_size" to LIVE_RANK_PAGE_SIZE, "type" to type.type, "switch" to type.switch,
        "platform" to "web", "web_location" to "444.8").obj("data")
    return parseContribution(data)
}

internal fun parseContribution(data: JSONObject): List<LiveContributor> = data.list("item").mapNotNull {
    val uid = it.optLong("uid")
    val name = it.str("name").ifBlank { it.obj("uinfo").obj("base").str("name") }
    if (uid <= 0 && name.isBlank()) return@mapNotNull null
    val medal = it.optJSONObject("medal_info") ?: it.obj("uinfo").obj("medal")
    val medalName = medal.str("medal_name").ifBlank { medal.str("name") }
    val level = medal.optInt("level", 0)
    LiveContributor(uid, name.ifBlank { "UID $uid" },
        it.str("face").ifBlank { it.obj("uinfo").obj("base").str("face") }.https(),
        it.optInt("rank"), it.optLong("score"),
        if (medalName.isBlank() || level <= 0) "" else "$medalName$level")
}

// ---- 关注的直播（需登录）----

internal data class LiveFollowed(val rooms: List<Entry>, val liveCount: Int, val total: Int, val pages: Int)

internal const val LIVE_FOLLOW_PAGE_SIZE = 9

internal fun parseLiveFollow(data: JSONObject): LiveFollowed {
    val rooms = data.list("list").mapNotNull {
        val room = it.optLong("roomid", it.optLong("room_id"))
        if (room <= 0) return@mapNotNull null
        val live = it.optInt("live_status") == 1
        val info = if (live) listOf(it.str("area_name_v2").ifBlank { it.str("area_name") },
            it.str("text_small").takeIf(String::isNotBlank)?.let { watched -> "${watched}围观" }.orEmpty())
            .filter(String::isNotBlank).joinToString(" · ").ifBlank { "直播中" }
        else "未开播"
        Entry("live:$room", it.str("title").clean().ifBlank { "直播间 $room" },
            it.str("room_cover").ifBlank { it.str("cover") }.https(), it.str("uname").clean(),
            it.optLong("uid").takeIf { uid -> uid > 0 }?.toString().orEmpty(), info)
    }.distinctBy { it.id }
    return LiveFollowed(rooms, data.optInt("live_count"), data.optInt("count"), data.optInt("totalPage"))
}

// AccountApi only routes to api.bilibili.com, passport and the message hosts, and its request
// helper is private, so the signed-in call lives here with the same client restrictions: no
// cookie jar, no redirects, no implicit retries, fixed https host. Call it only inside
// `accounts.scoped(active) { session -> liveFollowing(session, page) }` so the account is
// checked before and after the request and an expired login is forgotten.
// TODO(integrator): if AccountApi.exchange gains a route for "/xlive/" to api.live.bilibili.com,
// move this into AccountApi to also get its per-request guard.
private val liveAccountClient by lazy {
    OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(16, TimeUnit.SECONDS).build()
}

internal fun liveFollowing(session: Session, page: Int, client: OkHttpClient = liveAccountClient): LiveFollowed {
    require(page >= 1)
    val url = LIVE_FOLLOW.toHttpUrl().newBuilder()
        .addQueryParameter("page", page.toString())
        .addQueryParameter("page_size", LIVE_FOLLOW_PAGE_SIZE.toString())
        .addQueryParameter("ignoreRecord", "1")
        .addQueryParameter("hit_ab", "true").build()
    val request = Request.Builder().url(url).header("Referer", REFERER).header("User-Agent", AGENT)
        .header("Cache-Control", "no-store").header("Cookie", session.cookie()).build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw AccountFailure("服务返回 HTTP ${response.code}")
        val root = JSONObject(response.body?.string() ?: throw AccountFailure("服务响应为空"))
        when (val code = root.optInt("code", -1)) {
            0 -> Unit
            -101, -111 -> throw Expired()
            -352, -412, -403 -> throw AccountFailure("服务要求额外验证，请在官方客户端处理后重试")
            else -> throw AccountFailure("请求未完成（$code）")
        }
        return parseLiveFollow(root.obj("data"))
    }
}
