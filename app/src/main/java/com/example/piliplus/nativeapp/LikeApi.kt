package com.example.piliplus.nativeapp

import org.json.JSONObject

// Batch 6 · 评论点赞 / 点踩 (upstream lib/http/reply.dart likeReply, hateReply and
// lib/pages/video/reply/widgets/zan_grpc.dart). Signed in, the comment lists are read with the
// account's cookies so each comment's `action` (1 liked, 2 disliked, 0 none) shows the account's own
// state, as upstream reads them; the paging follows ReplyApi.kt's guest path.

/** A loaded value plus the account's vote on each comment in it, by rpid: 1 liked, 2 disliked, 0 none. */
internal class Voted<T>(val value: T, val actions: Map<Long, Int>)

private fun JSONObject.voteId(): Long = socialId("rpid")

private fun JSONObject.collectVotes(into: MutableMap<Long, Int>) {
    val id = voteId()
    if (id != 0L) into[id] = optInt("action").takeIf { it in 0..2 } ?: 0
    list("replies").forEach { it.collectVotes(into) }
}

/** Votes of every comment in a list or thread `data`, pinned ones and previews included. */
internal fun replyVotes(data: JSONObject): Map<Long, Int> {
    val votes = HashMap<Long, Int>()
    val items = data.list("replies") + data.list("top_replies") + listOfNotNull(
        data.optJSONObject("top")?.optJSONObject("upper"), data.optJSONObject("upper")?.optJSONObject("top"),
        data.optJSONObject("root"))
    items.forEach { it.collectVotes(votes) }
    return votes
}

private fun JSONObject.pinnedOnes(): List<Reply> {
    val candidates = list("top_replies") + listOfNotNull(
        optJSONObject("top")?.optJSONObject("upper"), optJSONObject("upper")?.optJSONObject("top"))
    return candidates.map { it.reply(pinned = true) }.filter { it.id != 0L }.distinctBy { it.id }
}

private fun List<Reply>.exceptPinned(pinned: List<Reply>): List<Reply> {
    if (pinned.isEmpty()) return this
    val ids = pinned.map { it.id }.toSet()
    return filterNot { it.id != 0L && it.id in ids }
}

private fun AccountApi.signedMain(session: Session, oid: Long, type: Int, sort: ReplySort, offset: String): Voted<ReplyPage> {
    val pagination = "{\"offset\":\"" + offset.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}"
    val data = signed("/x/v2/reply/main", session, mapOf("oid" to oid, "type" to type,
        "pagination_str" to pagination, "mode" to sort.mode))
    val cursor = data.obj("cursor")
    val replies = data.list("replies").map { it.reply() }
    val pinned = if (offset.isEmpty()) data.pinnedOnes() else emptyList()
    val next = cursor.obj("pagination_reply").str("next_offset")
    val end = cursor.optBoolean("is_end", false) || next.isEmpty() || next == offset || replies.isEmpty()
    return Voted(ReplyPage(replies.exceptPinned(pinned), pinned, cursor.optInt("all_count", -1),
        if (end) null else ReplyCursor.Offset(next), data.obj("upper").socialId("mid")), replyVotes(data))
}

private fun AccountApi.signedPaged(session: Session, oid: Long, type: Int, sort: ReplySort, page: Int): Voted<ReplyPage> {
    val data = signed("/x/v2/reply", session, mapOf("oid" to oid, "type" to type, "sort" to sort.legacy,
        "pn" to page, "ps" to 20))
    val info = data.obj("page")
    val replies = data.list("replies").map { it.reply() }
    val pinned = if (page == 1) data.pinnedOnes() else emptyList()
    val count = info.optInt("count", -1)
    val size = info.optInt("size", 20).takeIf { it > 0 } ?: 20
    val end = replies.isEmpty() || (count >= 0 && page * size >= count)
    val total = info.optInt("acount", -1).takeIf { it >= 0 } ?: count
    return Voted(ReplyPage(replies.exceptPinned(pinned), pinned, total, if (end) null else ReplyCursor.Page(page + 1), data.obj("upper").socialId("mid")),
        replyVotes(data))
}

/** The main comment list with the account's votes. A refused first page falls back to the paged list. */
internal fun AccountApi.signedReplies(session: Session, oid: Long, type: Int, sort: ReplySort,
                                      cursor: ReplyCursor = ReplyCursor.START): Voted<ReplyPage> {
    require(oid > 0) { "无效的评论区" }
    return when (cursor) {
        is ReplyCursor.Page -> signedPaged(session, oid, type, sort, cursor.number)
        is ReplyCursor.Offset -> try {
            signedMain(session, oid, type, sort, cursor.value)
        } catch (e: AccountFailure) {
            if (cursor.value.isNotEmpty()) throw e
            try { signedPaged(session, oid, type, sort, 1) } catch (_: AccountFailure) { throw e }
        }
    }
}

/** 楼中楼 with the account's votes. */
internal fun AccountApi.signedReplyThread(session: Session, oid: Long, type: Int, root: Long, page: Int = 1, sort: ReplySort = ReplySort.HOT): Voted<ReplyThread> {
    require(oid > 0 && root > 0) { "无效的评论" }
    val data = signed("/x/v2/reply/reply", session, mapOf("oid" to oid, "root" to root, "pn" to page, "ps" to 20,
        "type" to type, "sort" to sort.legacy))
    val info = data.obj("page")
    val replies = data.list("replies").map { it.reply(nested = true) }
    val head = data.optJSONObject("root")?.reply(nested = true)?.takeIf { it.id != 0L }
    val count = info.optInt("count", -1)
    val size = info.optInt("size", 20).takeIf { it > 0 } ?: 20
    val number = info.optInt("num", page).takeIf { it > 0 } ?: page
    val end = replies.isEmpty() || (count >= 0 && number * size >= count)
    return Voted(ReplyThread(head, replies, if (count >= 0) count else head?.count ?: -1, if (end) null else page + 1),
        replyVotes(data))
}

/** 点赞 a comment ([like] true) or cancel the like. */
internal fun AccountApi.likeReply(session: Session, oid: Long, type: Int, rpid: Long, like: Boolean) {
    require(oid > 0 && rpid > 0)
    signedRoot("/x/v2/reply/action", session, form = mapOf("type" to type, "oid" to oid, "rpid" to rpid,
        "action" to if (like) 1 else 0))
}

/** 点踩 a comment ([dislike] true) or cancel it. */
internal fun AccountApi.hateReply(session: Session, oid: Long, type: Int, rpid: Long, dislike: Boolean) {
    require(oid > 0 && rpid > 0)
    signedRoot("/x/v2/reply/hate", session, form = mapOf("type" to type, "oid" to oid, "rpid" to rpid,
        "action" to if (dislike) 1 else 0))
}
