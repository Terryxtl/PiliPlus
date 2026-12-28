package com.example.piliplus.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.text.DateFormat
import java.util.Date

// Read routes from the upstream web client; the feed writes (delete, like notice) are at the end.
internal enum class MailPath(val route: String) {
    UNREAD("/x/msgfeed/unread"),
    PRIVATE_UNREAD("/session_svr/v1/session_svr/single_unread"),
    THREADS("/session_svr/v1/session_svr/get_sessions"),
    CHAT("/svr_sync/v1/svr_sync/fetch_session_msgs"),
    REPLIES("/x/msgfeed/reply"),
    MENTIONS("/x/msgfeed/at"),
    LIKES("/x/msgfeed/like"),
    LIKERS("/x/msgfeed/like_detail"),
    SYSTEM("/x/sys-msg/query_notify_list")
}

internal enum class Inbox(val title: String, val path: MailPath, val field: String) {
    REPLIES("回复我的", MailPath.REPLIES, "reply"),
    MENTIONS("@我的", MailPath.MENTIONS, "at"),
    LIKES("收到的赞", MailPath.LIKES, "like"),
    SYSTEM("系统通知", MailPath.SYSTEM, "sys_msg"),
    PRIVATE("私信", MailPath.THREADS, "")
}

/**
 * One row of a message list. [user] and [face] are the sender (0 and "" when unknown), [link] the
 * native_uri or uri of the source content, [muted] a like card's notice_state (null for other rows)
 * and [reply] where a 回复我的 comment sits.
 */
internal class Notice(
    val id: Long, val title: String, val body: String,
    val time: String = "", val unread: Int = 0,
    val user: Long = 0, val face: String = "", val link: String = "",
    val muted: Boolean? = null, val reply: FeedReply? = null,
) {
    fun withMuted(value: Boolean) = Notice(id, title, body, time, unread, user, face, link, value, reply)
}

/**
 * The comment of a reply notice: comment area [oid] and [type] (upstream subject_id and business_id),
 * the thread [root] (0 for a top-level comment), the reply [source] and its author [name].
 */
internal data class FeedReply(val oid: Long, val type: Int, val root: Long, val source: Long, val name: String,
                              val canReply: Boolean) {
    /** The comment whose 楼中楼 holds [source]. */
    val thread get() = if (root > 0) root else source
    val target get() = ReplyTarget(thread, source, name, nested = root > 0)
}
internal data class MailCursor(val id: Long, val time: Long = 0)
internal class MailPage(val rows: List<Notice>, val next: MailCursor? = null, val newest: Long? = null)

private fun stamp(seconds: Long): String = if (seconds in 1..253402300799L)
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(seconds * 1000))
else ""

private fun JSONObject.positive(field: String) = str(field).toLong().also { require(it > 0) }
private fun JSONObject.rows(field: String): List<JSONObject> {
    require(has(field))
    if (isNull(field)) return emptyList()
    val array = getJSONArray(field)
    return List(array.length()) { array.getJSONObject(it) }
}

internal fun Accounts.unread(active: Active, privateMail: Boolean): Map<Inbox, Int> = scoped(active) {
    val params = mapOf("web_location" to "333.1365")
    if (privateMail) {
        val data = mail(MailPath.PRIVATE_UNREAD, it, params + ("unread_type" to 0)).getJSONObject("data")
        val count = data.optLong("follow_unread") + data.optLong("unfollow_unread")
        mapOf(Inbox.PRIVATE to count.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
    } else {
        val data = mail(MailPath.UNREAD, it, params).getJSONObject("data")
        Inbox.entries.filter { box -> box != Inbox.PRIVATE }.associateWith { box -> data.optInt(box.field).coerceAtLeast(0) }
    }
}

internal fun Accounts.messages(active: Active, box: Inbox, detail: Long?, cursor: MailCursor?): MailPage =
    scoped(active) { session ->
        val args = mutableMapOf<String, Any>("web_location" to "333.40164")
        when {
            box == Inbox.PRIVATE -> {
                val path = if (detail == null) MailPath.THREADS else MailPath.CHAT
                args["session_type"] = 1
                args["size"] = 20
                args["web_location"] = "333.1296"
                if (detail == null) {
                    args += mapOf("group_fold" to 1, "unfollow_fold" to 0, "sort_rule" to 2)
                    cursor?.let { args["end_ts"] = it.id }
                } else {
                    require(detail > 0 && detail != session.mid)
                    args += mapOf("talker_id" to detail, "sender_device_id" to 1)
                    cursor?.let { args["end_seqno"] = it.id }
                }
                val data = mail(path, session, args, active.profile.webKey).getJSONObject("data")
                if (detail == null) threads(data, session.mid) else chat(data, session.mid, detail)
            }
            box == Inbox.SYSTEM -> {
                args["page_size"] = 20
                cursor?.let { args["cursor"] = it.id }
                val root = mail(box.path, session, args)
                if (root.has("data") && root.isNull("data")) MailPage(emptyList())
                else system(root.getJSONArray("data"))
            }
            box == Inbox.LIKES && detail != null -> {
                args += mapOf("platform" to "web", "card_id" to detail,
                    "pn" to (cursor?.time ?: 1L), "last_mid" to (cursor?.id ?: 0L))
                val data = mail(MailPath.LIKERS, session, args).getJSONObject("data")
                val rows = data.rows("items").map {
                    val user = it.getJSONObject("user")
                    val id = user.positive("mid")
                    Notice(id, user.str("nickname").ifBlank { "UID $id" }, "赞了你", stamp(it.optLong("like_time")),
                        user = id, face = user.str("avatar").https())
                }
                val next = if (rows.isEmpty() || data.obj("page").optBoolean("is_end", true)) null
                    else MailCursor(rows.last().id, (cursor?.time ?: 1) + 1)
                MailPage(rows, next)
            }
            else -> {
                args["platform"] = "web"
                cursor?.let { args["id"] = it.id; args["${box.field}_time"] = it.time }
                feed(mail(box.path, session, args).getJSONObject("data"), box)
            }
        }
    }

private fun feed(data: JSONObject, box: Inbox): MailPage {
    val likes = box == Inbox.LIKES
    val total = if (likes) data.getJSONObject("total") else data
    val latest = if (likes) data.optJSONObject("latest")?.rows("items").orEmpty() else emptyList()
    val cursor = total.obj("cursor")
    val next = if (cursor.optBoolean("is_end", true)) null
        else MailCursor(cursor.positive("id"), cursor.positive("time"))
    val rows = (latest + total.rows("items")).map {
        val item = it.getJSONObject("item")
        val user = if (likes) it.list("users").firstOrNull() else it.optJSONObject("user")
        val name = user?.str("nickname").orEmpty().ifBlank { "用户" }
        val mid = user?.optLong("mid")?.takeIf { id -> id > 0 } ?: 0L
        val title = when (box) {
            Inbox.REPLIES -> "$name 回复了你"
            Inbox.MENTIONS -> "$name 提到了你"
            else -> name + (if (it.optInt("counts") > 1) " 等 ${it.optInt("counts")} 人" else "") + " 赞了你"
        }
        val text = listOf("source_content", "target_reply_content", "root_reply_content", "title", "business")
            .map(item::str).filter(String::isNotBlank).distinct().joinToString("\n")
        val link = item.str("native_uri").takeIf { uri -> feedRoute(uri) != null } ?: item.str("uri")
        val reply = if (box != Inbox.REPLIES) null else {
            val oid = item.optLong("subject_id")
            val source = item.optLong("source_id")
            if (oid > 0 && source > 0) FeedReply(oid, item.optInt("business_id"), item.optLong("root_id").coerceAtLeast(0),
                source, user?.str("nickname").orEmpty(), !item.optBoolean("hide_reply_button")) else null
        }
        Notice(it.positive("id"), title, text.ifBlank { "暂无正文" }, stamp(it.optLong("${box.field}_time")),
            user = mid, face = user?.str("avatar").orEmpty().https(), link = link,
            muted = if (likes) it.optInt("notice_state") == 1 else null, reply = reply)
    }
    return MailPage(rows.distinctBy { it.id }, next)
}

private fun system(array: JSONArray): MailPage {
    val rows = List(array.length()) { i ->
        val item = array.getJSONObject(i)
        val content = item.str("content")
        val text = runCatching { JSONObject(content).getString("web") }.getOrDefault(content)
        Notice(item.positive("id"), item.str("title").ifBlank { "通知" }, text, item.str("time_at"))
    }
    val cursor = array.optJSONObject(0)?.str("cursor")?.toLongOrNull()?.takeIf { it > 0 }
    return MailPage(rows, if (rows.size < 20) null else MailCursor(array.getJSONObject(rows.lastIndex).positive("cursor")), cursor)
}

private fun JSONObject.messageText(me: Long, peer: Long): String {
    val from = positive("sender_uid")
    val to = positive("receiver_id")
    require(optInt("receiver_type", 1) == 1 && (from == me && to == peer || from == peer && to == me))
    if (optInt("msg_status") == 1) return "［撤回消息］"
    return when (getInt("msg_type")) {
        1 -> JSONObject(getString("content")).getString("content")
        2 -> "［图片］"
        5 -> "［撤回消息］"
        else -> "［暂不支持的消息类型］"
    }
}

private fun threads(data: JSONObject, me: Long): MailPage {
    val sessions = data.rows("session_list")
    val rows = sessions.filter { it.getInt("session_type") == 1 }.map {
        val peer = it.positive("talker_id")
        require(peer != me)
        val last = it.optJSONObject("last_msg")
        Notice(peer, "UID $peer", last?.messageText(me, peer) ?: "暂无消息",
            stamp(last?.optLong("timestamp") ?: 0), it.optInt("unread_count").coerceAtLeast(0))
    }
    val next = if (data.optInt("has_more") == 1 && sessions.isNotEmpty())
        MailCursor(sessions.last().positive("session_ts")) else null
    return MailPage(rows, next)
}

private fun chat(data: JSONObject, me: Long, peer: Long): MailPage {
    val rows = data.rows("messages").map {
        Notice(it.positive("msg_seqno"), if (it.optLong("sender_uid") == me) "我" else "UID $peer",
            it.messageText(me, peer), stamp(it.optLong("timestamp")))
    }.sortedByDescending { it.id }
    val next = if (data.optInt("has_more") == 1 && rows.isNotEmpty() && rows.last().id > 1)
        MailCursor(rows.last().id) else null
    return MailPage(rows, next)
}

// ---- Source links ----

private fun linkQuery(uri: URI, name: String): String? = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull {
    val pair = it.split('=', limit = 2)
    if (pair[0] == name && pair.size == 2) runCatching { URLDecoder.decode(pair[1], "UTF-8") }.getOrNull() else null
}

/** The content a comment area belongs to, for the area types that name it by [oid] alone. */
private fun commentAreaRoute(type: Int, oid: Long): String? = when {
    oid <= 0 -> null
    type == 1 -> dynamicAvToBv(oid)
    type == 12 -> "article:$oid"
    type == 17 && validDynamicId(oid.toString()) -> "dynamic:$oid"
    else -> null
}

/**
 * Where a notice's source link goes (upstream PiliScheme.routePushFromUrl): a native route, an https page,
 * or null when the link is empty or unusable. bilibili://comment links open the content the comment is on.
 */
internal fun feedRoute(link: String, depth: Int = 0): String? {
    var text = link.trim()
    if (text.isEmpty() || text.startsWith("?") || depth > 2) return null
    if (text.startsWith("//")) text = "https:$text"
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() == "bilibili" && uri.host?.lowercase() == "comment") {
        linkQuery(uri, "enterUri")?.let { enter -> feedRoute(enter, depth + 1)?.let { return it } }
        val parts = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        if (parts.size < 3 || (parts[0] != "detail" && parts[0] != "msg_fold")) return null
        return commentAreaRoute(parts[1].toIntOrNull() ?: 0, parts[2].toLongOrNull() ?: 0)
    }
    if (uri.scheme == null) return null
    return when (val target = webTarget(text)) {
        is WebTarget.Native -> target.route
        is WebTarget.Page -> target.url
        WebTarget.Blocked -> null
    }
}

// ---- Feed writes (upstream MsgHttp.delMsgfeed and msgSetNotice). Only call after the user confirmed. ----

/** Upstream delMsgfeed tp: 0 收到的赞, 1 回复我的, 2 @我的. */
internal fun Inbox.feedTp(): Int? = when (this) {
    Inbox.LIKES -> 0
    Inbox.REPLIES -> 1
    Inbox.MENTIONS -> 2
    else -> null
}

internal fun AccountApi.deleteFeedNotice(session: Session, box: Inbox, id: Long) {
    val tp = requireNotNull(box.feedTp())
    require(id > 0)
    signed("/x/msgfeed/del", session, form = mapOf("tp" to tp, "id" to id, "build" to 0, "mobi_app" to "web",
        "csrf_token" to session.csrf))
}

/** [muted] true is upstream's 不再通知 (notice_state 1). */
internal fun AccountApi.setLikeNotice(session: Session, id: Long, muted: Boolean) {
    require(id > 0)
    signed("/x/msgfeed/notice", session, form = mapOf("mobi_app" to "web", "platform" to "web", "tp" to 0,
        "id" to id, "notice_state" to if (muted) 1 else 0, "build" to 0, "csrf_token" to session.csrf))
}

private const val NOTICES_HOST = "https://message.bilibili.com"

internal fun AccountApi.ackSystem(session: Session, cursor: Long) {
    require(cursor > 0)
    signed("/x/sys-msg/update_cursor", session, mapOf("cursor" to cursor, "csrf" to session.csrf), host = NOTICES_HOST)
}

internal fun AccountApi.deleteSystem(session: Session, id: Long) {
    require(id > 0)
    val data = JSONObject().put("csrf", session.csrf).put("ids", JSONArray().put(id))
        .put("station_ids", JSONArray()).put("type", 4).put("mobi_app", "android")
    signedJson("/x/sys-msg/del_notify_list", session, data, mapOf("mobi_app" to "android"), NOTICES_HOST)
}
