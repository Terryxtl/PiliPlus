package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.util.Locale

// Module I4: 投币 (video/pay_coins), 视频笔记 (video/note) and 番剧短评发表 (pgc_review/post).
// Upstream posts coins to the app endpoint /x/v2/view/coin/add with an app signature; the signed-in
// gateway here holds web cookies, so the web endpoint /x/web-interface/coin/add (same form fields,
// csrf added by the gateway) is used instead.

// ---- 投币 ----

/** What the coin dialog needs before anything is sent. [balance] is null when the service gave none. */
internal data class CoinInfo(val given: Int, val liked: Boolean, val balance: Double?, val copyright: Int)

/**
 * The choices upstream offers: 2 coins only for original works (copyright 1) that have no coin yet,
 * and each count only when the balance covers it (an unknown balance does not block).
 * [reason] is set when nothing can be paid.
 */
internal data class CoinOptions(val one: Boolean, val two: Boolean, val showTwo: Boolean, val reason: String?)

internal fun coinOptions(info: CoinInfo): CoinOptions {
    val limit = if (info.copyright == 1) 2 else 1
    if (info.given >= limit) return CoinOptions(one = false, two = false, showTwo = limit == 2, reason = "达到投币上限啦~")
    val one = info.balance == null || info.balance >= 1
    val two = limit == 2 && info.given == 0 && (info.balance == null || info.balance >= 2)
    return CoinOptions(one, two, limit == 2, if (!one) "硬币不足" else null)
}

/** Balance as upstream shows it: one decimal place, never below zero, no trailing ".0". */
internal fun coinText(value: Double): String {
    val rounded = Math.round(value.coerceAtLeast(0.0) * 10) / 10.0
    return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else String.format(Locale.ROOT, "%.1f", rounded)
}

/** `data` of /x/web-interface/archive/relation. */
internal fun parseCoinRelation(data: JSONObject): Pair<Int, Boolean> =
    data.optInt("coin").coerceIn(0, 2) to (data.optBoolean("like") || data.optInt("like") == 1)

/** `data.money` of /x/web-interface/nav; null when missing or not a number. */
internal fun parseCoinBalance(nav: JSONObject): Double? =
    if (!nav.has("money") || nav.isNull("money")) null else nav.optDouble("money").takeUnless { it.isNaN() }

/** Coins already given and like state for [aid], plus the account's coin balance. Reads only. */
internal fun AccountApi.coinInfo(session: Session, aid: Long, copyright: Int): CoinInfo {
    require(aid > 0)
    val (given, liked) = parseCoinRelation(signed("/x/web-interface/archive/relation", session, mapOf("aid" to aid)))
    // Upstream keeps going without a balance; so does the dialog.
    val balance = try {
        parseCoinBalance(signed("/x/web-interface/nav", session))
    } catch (e: Expired) {
        throw e
    } catch (_: Exception) {
        null
    }
    return CoinInfo(given, liked, balance, copyright)
}

/** Sends [multiply] coins to [aid], liking it too when [like]. Returns whether the video is liked now. */
internal fun AccountApi.payCoins(session: Session, aid: Long, multiply: Int, like: Boolean): Boolean {
    require(aid > 0 && multiply in 1..2)
    val data = signed("/x/web-interface/coin/add", session, form = mapOf(
        "aid" to aid, "multiply" to multiply, "select_like" to if (like) 1 else 0))
    return like || data.optBoolean("like")
}

/** `copyright` of a public video: 1 original, 2 repost. Upstream treats a missing value as 1. */
internal fun Bili.videoCopyright(aid: Long): Int {
    require(aid > 0)
    return api("/x/web-interface/view", "aid" to aid).obj("data").optInt("copyright", 1).takeIf { it in 1..2 } ?: 1
}

private val SERVICE_CODE = Regex("""（(-?\d+)）""")

/** Readable text for a failed coin request; the gateway keeps only the code, so known ones are named. */
internal fun Throwable.coinReadable(): String {
    val code = (this as? AccountFailure)?.message?.let { SERVICE_CODE.find(it)?.groupValues?.get(1)?.toIntOrNull() }
    return when (code) {
        -104 -> "硬币不足"
        34002 -> "不能给自己投币"
        34003 -> "投币数量不正确"
        34004 -> "投币间隔太短，请稍后再试"
        34005 -> "超过投币上限"
        10003 -> "稿件不存在"
        else -> readable()
    }
}

// ---- 点赞与一键三连 ----
// Upstream likes through the app endpoint /x/v2/view/like; the signed-in gateway holds web cookies, so the
// web endpoint it keeps commented out, /x/web-interface/archive/like (like 1 to like, 2 to cancel), is used.
// 一键三连 is upstream's own web call, /x/web-interface/archive/like/triple.

/** The account's state on a video: liked, coins given, favourited, and whether its 合集 is subscribed. */
internal data class VideoRelation(val liked: Boolean, val coins: Int, val favorite: Boolean, val seasonFav: Boolean)

private fun JSONObject.flag(key: String) = optBoolean(key) || optInt(key) == 1

/** `data` of /x/web-interface/archive/relation. */
internal fun parseVideoRelation(data: JSONObject): VideoRelation {
    val (coins, liked) = parseCoinRelation(data)
    return VideoRelation(liked, coins, data.flag("favorite"), data.flag("season_fav"))
}

/** Reads the account's like, coin, favourite and 合集 state for [aid]. Reads only. */
internal fun AccountApi.videoRelation(session: Session, aid: Long): VideoRelation {
    require(aid > 0)
    return parseVideoRelation(signed("/x/web-interface/archive/relation", session, mapOf("aid" to aid)))
}

/** Likes [aid] when [like], otherwise cancels the like. */
internal fun AccountApi.likeVideo(session: Session, aid: Long, like: Boolean) {
    require(aid > 0)
    signedRoot("/x/web-interface/archive/like", session, form = mapOf("aid" to aid, "like" to if (like) 1 else 2))
}

/** What 一键三连 did: each part is true when it is in place afterwards. */
internal data class TripleResult(val like: Boolean, val coin: Boolean, val fav: Boolean, val multiply: Int)

internal fun parseTriple(data: JSONObject) = TripleResult(data.flag("like"), data.flag("coin"), data.flag("fav"),
    data.optInt("multiply").coerceIn(0, 2))

/** 一键三连: like, two coins and the default folder, in one request, with upstream's fields. */
internal fun AccountApi.tripleVideo(session: Session, aid: Long): TripleResult {
    require(aid > 0)
    return parseTriple(signed("/x/web-interface/archive/like/triple", session, form = mapOf(
        "aid" to aid, "eab_x" to 2, "ramval" to 0, "source" to "web_normal", "ga" to 1,
        "spmid" to "333.788.0.0", "statistics" to """{"appId":100,"platform":5}""")))
}

/** Readable text for a failed like; the gateway keeps only the code, so the common ones are named. */
internal fun Throwable.likeReadable(): String {
    val code = (this as? AccountFailure)?.message?.let { SERVICE_CODE.find(it)?.groupValues?.get(1)?.toIntOrNull() }
    return when (code) {
        65004 -> "还没有点赞"
        65006 -> "已经点过赞了"
        10003 -> "稿件不存在"
        else -> readable()
    }
}

// ---- 视频笔记 ----

internal data class VideoNote(
    val cvid: Long, val title: String, val summary: String, val time: String,
    val mid: String, val author: String, val face: String, val likes: Long,
)

/** [total] is -1 when the service gave no count. */
internal data class VideoNotePage(val notes: List<VideoNote>, val total: Int) {
    fun more(loaded: Int, page: Int): Boolean =
        notes.isNotEmpty() && if (total >= 0) loaded < total else notes.size >= NOTE_PAGE_SIZE && page < 100
}

internal const val NOTE_PAGE_SIZE = 10

/** `data` of /x/note/publish/list/archive. Notes without a cv id cannot be read and are dropped. */
internal fun parseVideoNotes(data: JSONObject): VideoNotePage {
    val notes = data.list("list").mapNotNull {
        val cvid = it.optLong("cvid").takeIf { id -> id > 0 } ?: return@mapNotNull null
        val author = it.obj("author")
        val mid = author.optLong("mid").takeIf { id -> id > 0 }?.toString().orEmpty()
        VideoNote(cvid, it.str("title").trim(), it.str("summary").trim(), it.str("pubtime"), mid,
            author.str("name").ifBlank { "用户" }, author.str("face").https(), it.optLong("likes").coerceAtLeast(0))
    }
    val page = data.obj("page")
    val total = if (page.has("total") && !page.isNull("total")) page.optInt("total", -1) else -1
    return VideoNotePage(notes, total)
}

private fun noteArgs(aid: Long, page: Int): Array<Pair<String, Any>> {
    require(aid > 0 && page >= 1)
    return arrayOf("oid" to aid, "oid_type" to 0, "pn" to page, "ps" to NOTE_PAGE_SIZE)
}

/** Public notes of a video, signed out. */
internal fun Bili.videoNotes(aid: Long, page: Int): VideoNotePage =
    parseVideoNotes(api("/x/note/publish/list/archive", *noteArgs(aid, page)).obj("data"))

/** Public notes of a video with the account's cookies, as upstream sends them. */
internal fun AccountApi.videoNotes(session: Session, aid: Long, page: Int): VideoNotePage =
    parseVideoNotes(signed("/x/note/publish/list/archive", session, mapOf(*noteArgs(aid, page))))

/** Upstream's note editor page, opened in the browser. */
internal fun noteEditorUrl(aid: Long): String =
    "https://www.bilibili.com/h5/note-app?oid=$aid&pagefrom=ugcvideo&is_stein_gate=0"

/** One time point in a note's text, as upstream marks them in comments: [m]m:ss or h:mm:ss, full-width colon too. */
internal data class NoteMark(val range: IntRange, val label: String, val seconds: Long)

private val TIME_MARK = Regex("""(?<![\d:：])(?:(\d+)[:：])?(\d{1,3})[:：](\d{2})(?![\d:：])""")

internal fun noteMarks(text: String): List<NoteMark> = TIME_MARK.findAll(text).mapNotNull { match ->
    val (h, m, s) = match.destructured
    val hours = h.toLongOrNull() ?: 0
    val minutes = m.toLong()
    val seconds = s.toLong()
    if (seconds >= 60 || (h.isNotEmpty() && minutes >= 60)) return@mapNotNull null
    NoteMark(match.range, match.value.replace('：', ':'), hours * 3600 + minutes * 60 + seconds)
}.toList()

// ---- 番剧短评 ----

internal const val PGC_SHORT_REVIEW_LIMIT = 100

/** Upstream's labels for 1–5 stars; 0 asks for a score. */
internal fun pgcScoreLabel(stars: Int): String = when (stars) {
    1 -> "很差"
    2 -> "较差"
    3 -> "还行"
    4 -> "很好"
    5 -> "佳作"
    else -> "轻触评分"
}

/** Posts a short review. The service scores out of 10, two points a star. */
internal fun AccountApi.postPgcReview(session: Session, mediaId: Long, stars: Int, content: String, shareFeed: Boolean) {
    require(mediaId > 0 && stars in 1..5 && content.length <= PGC_SHORT_REVIEW_LIMIT)
    val form = mutableMapOf<String, Any>("media_id" to mediaId, "score" to stars * 2, "content" to content)
    if (shareFeed) form["share_feed"] = 1
    signedRoot("/pgc/review/short/post", session, form = form)
}

/** Changes the score and text of the account's own short review. */
internal fun AccountApi.modifyPgcReview(session: Session, mediaId: Long, reviewId: Long, stars: Int, content: String) {
    require(mediaId > 0 && reviewId > 0 && stars in 1..5 && content.length <= PGC_SHORT_REVIEW_LIMIT)
    signedRoot("/pgc/review/short/modify", session, form = mapOf(
        "media_id" to mediaId, "score" to stars * 2, "content" to content, "review_id" to reviewId))
}

/** Upstream's 写长评 page, opened in the browser. */
internal fun pgcLongReviewUrl(mediaId: Long, dark: Boolean): String =
    "https://member.bilibili.com/article-text/mobile?theme=${if (dark) 1 else 0}&media_id=$mediaId"
