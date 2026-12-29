package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/*
 * Read-only comment browsing, ported from upstream lib/http/reply.dart (the guest JSON path).
 * Comment area types: 1 video (oid = aid), 11 picture dynamic, 12 article (oid = cvid),
 * 17 text dynamic (oid = dynamic id).
 */

// Android JSONObject.optLong converts string values via Double and loses low bits of large IDs.
internal fun JSONObject.socialId(key: String): Long =
    str("${key}_str").toLongOrNull()?.takeIf { it > 0 } ?: str(key).toLongOrNull()?.takeIf { it > 0 } ?: 0L

/** [mode] is the value for /x/v2/reply/main, [legacy] the `sort` for the paged /x/v2/reply. */
enum class ReplySort(val label: String, internal val mode: Int, internal val legacy: Int) {
    HOT("最热", 3, 1), NEW("最新", 2, 0)
}

/** Main-list position: the guest path pages by an opaque offset; the fallback path by page number. */
sealed interface ReplyCursor {
    data class Offset(val value: String) : ReplyCursor
    data class Page(val number: Int) : ReplyCursor
    companion object { val START: ReplyCursor = Offset("") }
}

data class Reply(
    val id: Long, val root: Long, val parent: Long, val dialog: Long,
    val author: String, val mid: String, val avatar: String,
    val message: String, val likes: Int, val time: String, val location: String,
    /** Number of replies under this comment (楼中楼). */
    val count: Int,
    val preview: List<Reply>, val pictures: List<String>,
    val pinned: Boolean = false,
    val mentions: Set<String>? = null, val hasEmotes: Boolean = false, val goods: Boolean = false,
)

/** [next] is null at the end of the list. [total] is -1 when the service did not say. */
data class ReplyPage(val replies: List<Reply>, val pinned: List<Reply>, val total: Int, val next: ReplyCursor?,
                     val owner: Long = 0)
data class ReplyThread(val root: Reply?, val replies: List<Reply>, val total: Int, val next: Int?)

internal fun Bili.replies(oid: Long, type: Int, sort: ReplySort, cursor: ReplyCursor = ReplyCursor.START): ReplyPage {
    require(oid > 0) { "无效的评论区" }
    return when (cursor) {
        is ReplyCursor.Page -> pagedReplies(oid, type, sort, cursor.number)
        is ReplyCursor.Offset -> try {
            mainReplies(oid, type, sort, cursor.value)
        } catch (e: IOException) {
            // The cursor endpoint is risk-controlled more often. When the first page is refused,
            // fall back to the page-numbered list and keep paging that way.
            if (cursor.value.isNotEmpty() || !e.refused()) throw e
            try { pagedReplies(oid, type, sort, 1) } catch (_: IOException) { throw e }
        }
    }
}

private fun IOException.refused() = message.orEmpty().let { it.startsWith("接口") || it.startsWith("服务") }

private fun Bili.mainReplies(oid: Long, type: Int, sort: ReplySort, offset: String): ReplyPage {
    val pagination = "{\"offset\":\"" + offset.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}"
    val data = api("/x/v2/reply/main", "oid" to oid, "type" to type,
        "pagination_str" to pagination, "mode" to sort.mode).obj("data")
    val cursor = data.obj("cursor")
    val replies = data.list("replies").map { it.reply() }
    val pinned = if (offset.isEmpty()) data.pinnedReplies() else emptyList()
    val next = cursor.obj("pagination_reply").str("next_offset")
    val end = cursor.optBoolean("is_end", false) || next.isEmpty() || next == offset || replies.isEmpty()
    return ReplyPage(replies.withoutPinned(pinned), pinned, cursor.optInt("all_count", -1),
        if (end) null else ReplyCursor.Offset(next))
}

private fun Bili.pagedReplies(oid: Long, type: Int, sort: ReplySort, page: Int): ReplyPage {
    val data = api("/x/v2/reply", "oid" to oid, "type" to type, "sort" to sort.legacy, "pn" to page, "ps" to 20)
        .obj("data")
    val info = data.obj("page")
    val replies = data.list("replies").map { it.reply() }
    val pinned = if (page == 1) data.pinnedReplies() else emptyList()
    val count = info.optInt("count", -1)
    val size = info.optInt("size", 20).takeIf { it > 0 } ?: 20
    val end = replies.isEmpty() || (count >= 0 && page * size >= count)
    val total = info.optInt("acount", -1).takeIf { it >= 0 } ?: count
    return ReplyPage(replies.withoutPinned(pinned), pinned, total, if (end) null else ReplyCursor.Page(page + 1))
}

/** 楼中楼: the replies under [root], sorted by the server, 20 a page. */
internal fun Bili.replyThread(oid: Long, type: Int, root: Long, page: Int = 1, sort: ReplySort = ReplySort.HOT): ReplyThread {
    require(oid > 0 && root > 0) { "无效的评论" }
    val data = api("/x/v2/reply/reply", "oid" to oid, "root" to root, "pn" to page, "ps" to 20,
        "type" to type, "sort" to sort.legacy).obj("data")
    val info = data.obj("page")
    val replies = data.list("replies").map { it.reply(nested = true) }
    val head = data.optJSONObject("root")?.reply(nested = true)?.takeIf { it.id != 0L }
    val count = info.optInt("count", -1)
    val size = info.optInt("size", 20).takeIf { it > 0 } ?: 20
    val number = info.optInt("num", page).takeIf { it > 0 } ?: page
    val end = replies.isEmpty() || (count >= 0 && number * size >= count)
    return ReplyThread(head, replies, if (count >= 0) count else head?.count ?: -1, if (end) null else page + 1)
}

private fun JSONObject.pinnedReplies(): List<Reply> {
    // /x/v2/reply/main: top_replies and top.upper; /x/v2/reply: upper.top.
    val candidates = list("top_replies") + listOfNotNull(
        optJSONObject("top")?.optJSONObject("upper"), optJSONObject("upper")?.optJSONObject("top"))
    return candidates.map { it.reply(pinned = true) }.filter { it.id != 0L }.distinctBy { it.id }
}

private fun List<Reply>.withoutPinned(pinned: List<Reply>): List<Reply> {
    if (pinned.isEmpty()) return this
    val ids = pinned.map { it.id }.toSet()
    return filterNot { it.id != 0L && it.id in ids }
}

internal fun JSONObject.reply(pinned: Boolean = false, nested: Boolean = false): Reply {
    val member = obj("member")
    val content = obj("content")
    val control = obj("reply_control")
    fun id(key: String) = socialId(key)
    val mid = member.str("mid").ifBlank { str("mid") }.takeIf { (it.toLongOrNull() ?: 0L) > 0 }.orEmpty()
    val time = replyTime(optLong("ctime")).ifEmpty { control.str("time_desc").removeSuffix("发布") }
    return Reply(
        id = id("rpid"), root = id("root"), parent = id("parent"), dialog = id("dialog"),
        author = member.str("uname"), mid = mid, avatar = member.str("avatar").https(),
        message = replyText(content.str("message")), likes = optInt("like"), time = time,
        location = control.str("location"),
        count = optInt("rcount").takeIf { it > 0 } ?: optInt("count"),
        preview = if (nested) emptyList() else list("replies").map { it.reply(nested = true) },
        pictures = content.list("pictures").map { it.str("img_src").https() }.filter { it.isNotEmpty() },
        pinned = pinned,
        mentions = content.optJSONObject("at_name_to_mid")?.let { names ->
            names.keys().asSequence().filter { names.socialId(it) > 0 }.toSet()
        },
        hasEmotes = content.obj("emote").length() > 0,
        goods = content.hasGoodsLink(),
    )
}

private fun JSONObject.hasGoodsLink(): Boolean {
    if ("https://gaoneng.bilibili.com/tetris" in str("message")) return true
    val links = obj("jump_url")
    return links.keys().asSequence().any { key ->
        val extra = links.obj(key).obj("extra")
        extra.optInt("goods_cm_control") == 1 || extra.has("goods_item_id") || extra.has("goods_prefetched_cache")
    }
}

private val tags = Regex("""</?[a-zA-Z][^<>]*>""")
private val breaks = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val entities = Regex("""&(#\d{1,7}|#[xX][0-9a-fA-F]{1,6}|amp|lt|gt|quot|apos|nbsp);""")

/**
 * Comment text as readable plain text: drops HTML tags, decodes entities and keeps line breaks.
 * Emote codes such as [doge] stay as written, since emote images are not drawn.
 */
internal fun replyText(raw: String): String {
    val text = raw.replace(breaks, "\n").replace(tags, "")
    return entities.replace(text) { match ->
        when (val name = match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> {
                val code = if (name[1] == 'x' || name[1] == 'X') name.substring(2).toIntOrNull(16)
                else name.substring(1).toIntOrNull()
                if (code != null && Character.isValidCodePoint(code) && code != 0) String(Character.toChars(code))
                else match.value
            }
        }
    }.trim()
}

/** 刚刚 / N分钟前 / N小时前, then MM-dd this year and yyyy-MM-dd before. Empty for an unknown time. */
internal fun replyTime(seconds: Long, now: Long = System.currentTimeMillis() / 1000): String {
    if (seconds <= 0) return ""
    val diff = now - seconds
    return when {
        diff < 60 -> "刚刚"
        diff < 3600 -> "${diff / 60}分钟前"
        diff < 86400 -> "${diff / 3600}小时前"
        else -> {
            val year = { at: Long -> Calendar.getInstance().apply { timeInMillis = at * 1000 }.get(Calendar.YEAR) }
            val pattern = if (year(seconds) == year(now)) "MM-dd" else "yyyy-MM-dd"
            SimpleDateFormat(pattern, Locale.CHINA).format(Date(seconds * 1000))
        }
    }
}
