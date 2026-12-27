package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.net.URLDecoder
import java.util.Locale

// Batch 6 · 在线稍后再看与观看记录. Signed-in calls for upstream lib/pages/later, later_search and
// history, following lib/http/user.dart. Writes are only sent after ConfirmWrite.

private const val TOVIEW_LIST = "/x/v2/history/toview/web"
private const val TOVIEW_DELS = "/x/v2/history/toview/v2/dels"
private const val TOVIEW_CLEAR = "/x/v2/history/toview/clear"
private const val HISTORY_CURSOR = "/x/web-interface/history/cursor"
private const val HISTORY_SEARCH = "/x/web-interface/history/search"
private const val HISTORY_DELETE = "/x/v2/history/delete"
private const val HISTORY_CLEAR = "/x/v2/history/clear"
private const val HISTORY_SHADOW = "/x/v2/history/shadow"
private const val HISTORY_SHADOW_SET = "/x/v2/history/shadow/set"

internal const val LATER_PAGE = 20

/** Upstream LaterViewType: 全部 (viewed 0) and 未看完 (viewed 2). */
internal enum class LaterView(val viewed: Int, val label: String) { ALL(0, "全部"), UNFINISHED(2, "未看完") }

/** One 稍后再看 item. [entry].id is empty when there is nothing native to open. */
internal data class LaterItem(val aid: Long, val entry: Entry, val progress: Long, val duration: Long)

internal data class LaterPage(val items: List<LaterItem>, val count: Int, val more: Boolean)

/** A history tab from the cursor response, such as 视频 (archive) or 直播 (live). */
internal data class HistoryTab(val type: String, val name: String)

/**
 * One online history record. [kid] is "business_kid", the form /x/v2/history/delete takes.
 * [route] is null when the record has nothing to open; [notice] explains why (a live room offline).
 */
internal data class HistoryRecord(
    val kid: String, val business: String, val entry: Entry, val route: String?,
    val notice: String? = null, val finished: Boolean = false,
)

internal data class HistoryCursor(val max: Long = 0, val viewAt: Long = 0, val business: String = "")

internal data class HistoryPage(
    val records: List<HistoryRecord>, val tabs: List<HistoryTab>, val next: HistoryCursor?,
)

private val historyKid = Regex("""[a-z][a-z-]{0,23}_\d+""")

private fun shelfClock(seconds: Long): String {
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

/** WBI-signs [params] with the profile's key; without a usable key they go unsigned. */
private fun shelfWbi(params: Map<String, Any>, key: String): Map<String, Any> {
    if (key.length < 59) return params
    return signedQuery(params, key, System.currentTimeMillis() / 1000).split('&').associate {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }
}

// ---- parsing ----

/** `data` of /x/v2/history/toview/web. Items without an aid are dropped. */
internal fun parseLater(data: JSONObject, page: Int): LaterPage {
    val raw = data.list("list")
    val items = raw.mapNotNull { item ->
        val aid = item.str("aid").positiveId() ?: return@mapNotNull null
        val duration = item.optLong("duration")
        val progress = item.optLong("progress")
        val bangumi = item.obj("bangumi")
        val epId = bangumi.optLong("ep_id")
        val redirect = item.str("redirect_url").https()
        val route = when {
            item.optBoolean("is_pugv") -> contentRoute(redirect) ?: redirect.takeIf { it.isNotEmpty() }
            item.optBoolean("is_pgc") -> if (epId > 0) "ep:$epId" else contentRoute(redirect)
            else -> (externalVideoId(item.str("bvid")) ?: dynamicAvToBv(aid))?.let { bv ->
                item.str("cid").positiveId()?.let { "$bv?cid=$it" } ?: bv
            }
        }
        val label = when {
            item.optJSONObject("charging_pay")?.has("level") == true -> "充电专属"
            item.obj("rights").optInt("is_cooperation") == 1 -> "合作"
            else -> item.str("pgc_label")
        }
        val watched = when {
            progress == -1L -> "已看完"
            progress > 0 && duration > 0 -> "${shelfClock(progress)}/${shelfClock(duration)}"
            else -> null
        }
        val info = listOfNotNull(label.takeIf(String::isNotBlank), watched ?: duration.takeIf { it > 0 }?.let(::shelfClock))
            .joinToString(" · ")
        LaterItem(aid, Entry(route ?: "", item.str("title").ifBlank { "视频 $aid" }, item.str("pic").https(),
            item.obj("owner").str("name"), item.obj("owner").optLong("mid").takeIf { it > 0 }?.toString().orEmpty(), info),
            progress, duration)
    }.distinctBy { it.aid }
    val count = data.optInt("count", -1)
    val more = raw.isNotEmpty() && (if (count >= 0) page * LATER_PAGE < count else raw.size >= LATER_PAGE)
    return LaterPage(items, count, more)
}

/** One record of /history/cursor or /history/search. Records without a usable id are dropped. */
internal fun parseHistoryRecord(item: JSONObject): HistoryRecord? {
    val h = item.obj("history")
    val business = h.str("business").ifBlank { return null }
    val oid = h.str("oid").positiveId() ?: 0L
    val kidNumber = item.optLong("kid").takeIf { it > 0 } ?: oid
    val kid = "${business}_$kidNumber"
    if (!historyKid.matches(kid) || kidNumber <= 0) return null
    val progress = item.optLong("progress")
    val duration = item.optLong("duration")
    val cover = item.str("cover").https().ifEmpty {
        item.optJSONArray("covers")?.optString(0)?.https().orEmpty()
    }
    val watched = when {
        progress == -1L -> "已看完"
        progress > 0 && duration > 0 -> "${shelfClock(progress)}/${shelfClock(duration)}"
        progress > 0 -> "已看 ${progress / 60}分${progress % 60}秒"
        else -> null
    }
    var notice: String? = null
    val route: String? = when (business) {
        "archive" -> {
            val bv = externalVideoId(h.str("bvid")) ?: dynamicAvToBv(oid)
            val part = (h.str("page").toIntOrNull()?.coerceAtLeast(1) ?: 1) - 1
            val millis = progress.coerceIn(0, 604800) * 1000
            val cid = h.str("cid").positiveId()
            bv?.let { "$it#$part@$millis" + (cid?.let { value -> "?cid=$value" } ?: "") }
        }
        "pgc" -> h.optLong("epid").takeIf { it > 0 }?.let { "ep:$it" } ?: contentRoute(item.str("uri").https())
        "article" -> oid.takeIf { it > 0 }?.let { "article:$it" }
        "article-list" -> h.optLong("cid").takeIf { it > 0 }?.let { "article:$it" }
            ?: oid.takeIf { it > 0 }?.let { "readlist:$it" }
        "live" -> if (item.optInt("live_status") == 1 && oid > 0) "live:$oid" else { notice = "直播未开播"; null }
        "cheese" -> item.str("uri").https().takeIf { it.isNotEmpty() }
        else -> contentRoute(item.str("uri").https())
    }
    val kind = item.str("badge").ifBlank { item.str("tag_name") }
    val detail = when (business) {
        "pgc" -> item.str("show_title").ifBlank { item.str("new_desc") }
        "live" -> if (item.optInt("live_status") == 1) "直播中" else "未开播"
        else -> ""
    }
    val info = listOf(kind, detail, watched.orEmpty()).filter(String::isNotBlank).joinToString(" · ")
    val title = item.str("title").ifBlank { item.str("long_title") }.ifBlank { "记录 $kidNumber" }
    val author = item.str("author_name")
    return HistoryRecord(kid, business, Entry(route ?: "", title, cover, author,
        item.optLong("author_mid").takeIf { it > 0 }?.toString().orEmpty(), info), route, notice, progress == -1L)
}

/** `data` of /x/web-interface/history/cursor. [current] stops paging when the cursor repeats. */
internal fun parseHistoryPage(data: JSONObject, current: HistoryCursor): HistoryPage {
    val raw = data.list("list")
    val records = raw.mapNotNull(::parseHistoryRecord).distinctBy { it.kid }
    val tabs = data.list("tab").mapNotNull {
        val type = it.str("type")
        val name = it.str("name")
        if (type.isBlank() || name.isBlank()) null else HistoryTab(type, name)
    }.distinctBy { it.type }
    val last = raw.lastOrNull()
    val next = last?.let {
        val c = data.obj("cursor")
        HistoryCursor(c.optLong("max", it.obj("history").optLong("oid")), c.optLong("view_at", it.optLong("view_at")),
            c.str("business"))
    }?.takeIf { it != current && it.viewAt > 0 && it.max > 0 }
    return HistoryPage(records, tabs, next)
}

// ---- signed-in reads ----

/** 稍后再看: [view] tab, [asc] 最早添加 first, [keyword] for later_search. */
internal fun AccountApi.laterPage(session: Session, page: Int, view: LaterView = LaterView.ALL, asc: Boolean = false,
                                  keyword: String = "", webKey: String = ""): LaterPage {
    require(page > 0)
    val params = mapOf<String, Any>("pn" to page, "ps" to LATER_PAGE, "viewed" to view.viewed, "key" to keyword,
        "asc" to asc, "need_split" to true, "web_location" to "333.881")
    return parseLater(signed(TOVIEW_LIST, session, shelfWbi(params, webKey)), page)
}

/** Online history of one tab type ("all", "archive", "live", ...). */
internal fun AccountApi.historyPage(session: Session, type: String, cursor: HistoryCursor): HistoryPage {
    require(type.matches(Regex("[a-z-]{1,24}")))
    val query = mutableMapOf<String, Any>("type" to type, "ps" to 20, "max" to cursor.max, "view_at" to cursor.viewAt)
    if (cursor.business.isNotBlank()) query["business"] = cursor.business
    return parseHistoryPage(signed(HISTORY_CURSOR, session, query), cursor)
}

/** history_search: every business type, paged by number. The flag says whether another page may follow. */
internal fun AccountApi.historySearch(session: Session, keyword: String, page: Int): Pair<List<HistoryRecord>, Boolean> {
    require(keyword.isNotBlank() && page > 0)
    val data = signed(HISTORY_SEARCH, session, mapOf("pn" to page, "keyword" to keyword, "business" to "all"))
    val raw = data.list("list")
    return raw.mapNotNull(::parseHistoryRecord).distinctBy { it.kid } to (raw.isNotEmpty() && data.optBoolean("has_more", true))
}

/** Whether recording is paused (upstream historyStatus). */
internal fun AccountApi.historyPaused(session: Session): Boolean =
    signedRoot(HISTORY_SHADOW, session, mapOf("jsonp" to "jsonp")).optBoolean("data", false)

// ---- signed-in writes (only after ConfirmWrite) ----

internal fun AccountApi.removeLater(session: Session, aids: List<Long>) {
    require(aids.isNotEmpty() && aids.all { it > 0 }) { "没有可移除的视频" }
    signed(TOVIEW_DELS, session, form = mapOf("resources" to aids.distinct().joinToString(",")))
}

/** 清空: [cleanType] null all, 1 invalid, 2 watched. */
internal fun AccountApi.clearLater(session: Session, cleanType: Int?) {
    require(cleanType == null || cleanType in 1..2)
    signed(TOVIEW_CLEAR, session, form = if (cleanType == null) emptyMap() else mapOf("clean_type" to cleanType))
}

internal fun AccountApi.deleteHistories(session: Session, kids: List<String>) {
    require(kids.isNotEmpty() && kids.all { historyKid.matches(it) }) { "没有可删除的记录" }
    signed(HISTORY_DELETE, session, form = mapOf("kid" to kids.distinct().joinToString(","), "jsonp" to "jsonp"))
}

internal fun AccountApi.clearHistory(session: Session) {
    signed(HISTORY_CLEAR, session, form = mapOf("jsonp" to "jsonp"))
}

/** 暂停 ([paused] true) or 恢复 history recording. */
internal fun AccountApi.pauseHistory(session: Session, paused: Boolean) {
    signed(HISTORY_SHADOW_SET, session, form = mapOf("switch" to paused, "jsonp" to "jsonp"))
}
