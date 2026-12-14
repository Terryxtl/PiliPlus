package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Ported from upstream lib/http/pgc.dart (pgcIndexCondition, pgcIndexResult, pgcReview)
// and the models under lib/models_new/pgc/pgc_index_* and pgc_review.

/**
 * One index catalogue. Upstream opens 番剧 with season_type=1 and the 影视 tabs with
 * index_type 102 (全部), 2 (电影), 5 (电视剧), 3 (纪录片) and 7 (综艺). 国创 uses season_type=4,
 * which upstream does not open from its index page.
 */
internal data class PgcIndexKind(val type: Int, val label: String) {
    val bySeason get() = type == 1 || type == 4
}

internal val PGC_INDEX_KINDS = listOf(
    PgcIndexKind(1, "番剧"), PgcIndexKind(4, "国创"), PgcIndexKind(102, "影视"), PgcIndexKind(2, "电影"),
    PgcIndexKind(5, "电视剧"), PgcIndexKind(3, "纪录片"), PgcIndexKind(7, "综艺"),
)

internal fun pgcIndexKind(type: Int) = PGC_INDEX_KINDS.firstOrNull { it.type == type } ?: PGC_INDEX_KINDS.first()

internal data class PgcValue(val keyword: String, val name: String)
internal data class PgcFilter(val field: String, val name: String, val values: List<PgcValue>)
internal data class PgcOrder(val field: String, val name: String)
internal data class PgcConditions(val filters: List<PgcFilter>, val orders: List<PgcOrder>) {
    /** The chosen keyword for every filter: [picked] where it names a known value, else the first value. */
    fun selection(picked: Map<String, String>): Map<String, String> = filters.associate { filter ->
        val chosen = picked[filter.field]?.takeIf { value -> filter.values.any { it.keyword == value } }
        filter.field to (chosen ?: filter.values.first().keyword)
    }
    fun order(picked: String) = orders.firstOrNull { it.field == picked }?.field ?: orders.firstOrNull()?.field.orEmpty()
}

internal data class PgcIndexChunk(val entries: List<Entry>, val more: Boolean)

// Request parameters the index sets itself; a condition may not override them.
private val RESERVED = setOf("season_type", "index_type", "type", "page", "pagesize", "order")

private fun scope(type: Int): Pair<String, Any> =
    if (pgcIndexKind(type).bySeason) "season_type" to type else "index_type" to type

internal fun parsePgcConditions(data: JSONObject): PgcConditions {
    val filters = data.list("filter").mapNotNull { item ->
        val field = item.str("field")
        val values = item.list("values").mapNotNull { value ->
            value.str("name").takeIf { it.isNotBlank() }?.let { PgcValue(value.str("keyword"), it) }
        }.distinctBy { it.keyword }
        if (field.isBlank() || field in RESERVED || values.isEmpty()) null
        else PgcFilter(field, item.str("name"), values)
    }.distinctBy { it.field }
    val orders = data.list("order").mapNotNull { item ->
        val field = item.str("field")
        val name = item.str("name")
        if (field.isBlank() || name.isBlank()) null else PgcOrder(field, name)
    }.distinctBy { it.field }
    return PgcConditions(filters, orders)
}

internal fun JSONObject.pgcIndexEntry(): Entry? {
    val entry = seasonEntry() ?: return null
    val by = listOf(str("index_show"), str("order")).filter(String::isNotBlank).joinToString(" · ")
    return entry.copy(by = by, info = str("badge").ifBlank { obj("badge_info").str("text") })
}

internal fun parsePgcIndex(data: JSONObject): PgcIndexChunk {
    val entries = data.list("list").mapNotNull { it.pgcIndexEntry() }.distinctBy { it.id }
    return PgcIndexChunk(entries, data.optInt("has_next") == 1 && entries.isNotEmpty())
}

/** The filter rows and sort orders offered for one catalogue (upstream pgcIndexCondition, type 0). */
internal fun Bili.pgcIndexFilters(type: Int): PgcConditions =
    parsePgcConditions(api("/pgc/season/index/condition", scope(type), "type" to 0).obj("data"))

/** One page of index results (upstream pgcIndexResult: type 0, 21 per page). */
internal fun Bili.pgcIndex(type: Int, filters: Map<String, String>, order: String, page: Int): PgcIndexChunk {
    val args = filters.filterKeys { it.isNotBlank() && it !in RESERVED }.map { it.key to it.value as Any } +
        listOfNotNull(order.takeIf { it.isNotBlank() }?.let { "order" to it as Any }) +
        listOf(scope(type), "type" to 0, "page" to page.coerceAtLeast(1), "pagesize" to 21)
    return parsePgcIndex(api("/pgc/season/index/result", *args.toTypedArray()).obj("data"))
}

// Picked filters are kept as "field\tkeyword" lines so the page can save them across recreation.
internal fun encodePicks(picks: Map<String, String>) = picks.entries
    .filter { '\t' !in it.key && '\n' !in it.key && '\n' !in it.value }
    .joinToString("\n") { it.key + "\t" + it.value }

internal fun decodePicks(text: String): Map<String, String> = text.split('\n').mapNotNull { line ->
    val tab = line.indexOf('\t')
    if (tab <= 0) null else line.substring(0, tab) to line.substring(tab + 1)
}.toMap()

internal enum class PgcReviewKind(val label: String, val path: String) {
    SHORT("短评", "/pgc/review/short/list"),
    LONG("长评", "/pgc/review/long/list"),
}

internal enum class PgcReviewSort(val label: String, val value: Int) {
    DEFAULT("默认", 0),
    LATEST("最新", 1),
}

internal data class PgcReview(
    val id: Long, val mid: String, val author: String, val avatar: String,
    /** 0–5 stars; the service scores out of 10. */
    val stars: Int,
    val title: String, val content: String, val likes: Long, val time: String, val progress: String,
    val articleId: Long, val url: String,
) {
    /** Where a long review opens: the native article page when it names a cv id, else its https page. */
    val target: String? get() = when {
        articleId > 0 -> "article:$articleId"
        url.isNotEmpty() -> url
        else -> null
    }
}

/** [total] is -1 when the service gave no count. [next] is the cursor for the following page. */
internal data class PgcReviewChunk(val reviews: List<PgcReview>, val next: String, val total: Int) {
    /**
     * Whether nothing follows after this page. [loaded] counts every review shown so far.
     * Upstream ignores the count for long reviews sorted by latest, where it does not match the list.
     */
    fun ends(cursor: String, loaded: Int, kind: PgcReviewKind, sort: PgcReviewSort): Boolean =
        reviews.isEmpty() || next.isBlank() || next == "0" || next == cursor ||
            (total >= 0 && loaded >= total && !(kind == PgcReviewKind.LONG && sort == PgcReviewSort.LATEST))
}

private fun reviewTime(seconds: Long): String = if (seconds <= 0) ""
    else SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(seconds * 1000))

private fun JSONObject.pgcReview(): PgcReview? {
    val content = str("content").trim()
    val title = str("title").trim()
    if (content.isEmpty() && title.isEmpty()) return null
    val author = obj("author")
    val mid = author.optLong("mid", optLong("mid")).takeIf { it > 0 }?.toString().orEmpty()
    val stat = obj("stat")
    return PgcReview(
        optLong("review_id"), mid, author.str("uname").ifBlank { "用户" }, author.str("avatar").https(),
        (optInt("score") / 2).coerceIn(0, 5), title, content,
        stat.optLong("likes").coerceAtLeast(0),
        str("push_time_str").ifBlank { reviewTime(optLong("ctime")) },
        str("progress"), optLong("article_id").coerceAtLeast(0),
        str("url").https().takeIf { it.startsWith("https://") }.orEmpty(),
    )
}

internal fun parsePgcReviews(data: JSONObject): PgcReviewChunk {
    val total = when {
        data.has("count") && !data.isNull("count") -> data.optInt("count", -1)
        data.has("total") && !data.isNull("total") -> data.optInt("total", -1)
        else -> -1
    }
    return PgcReviewChunk(data.list("list").mapNotNull { it.pgcReview() }, data.str("next"), total)
}

/** Short or long reviews of one media, 20 per page; [cursor] is empty for the first page. */
internal fun Bili.pgcReviews(mediaId: Long, kind: PgcReviewKind, sort: PgcReviewSort, cursor: String): PgcReviewChunk {
    require(mediaId > 0)
    val args = listOf<Pair<String, Any>>("media_id" to mediaId, "ps" to 20, "sort" to sort.value) +
        listOfNotNull(cursor.takeIf { it.isNotBlank() }?.let { "cursor" to it as Any }) +
        listOf("web_location" to "666.19")
    return parsePgcReviews(api(kind.path, *args.toTypedArray()).obj("data"))
}

/**
 * The media id that reviews are filed under, read from the same season response as [season].
 * [route] is "ss:<seasonId>" or "ep:<episodeId>".
 */
internal fun Bili.seasonMediaId(route: String): Long {
    val id = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 } ?: throw IOException("服务未返回剧评信息")
    val key = if (route.startsWith("ep:")) "ep_id" else "season_id"
    val result = api("/pgc/view/web/season", key to id).obj("result")
    return result.optLong("media_id").takeIf { it > 0 } ?: throw IOException("服务未返回剧评信息")
}
