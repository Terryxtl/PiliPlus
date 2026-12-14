package com.example.piliplus.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

// Only GET routes from the upstream web client. No acknowledgement or send endpoint.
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

internal class Notice(
    val id: Long, val title: String, val body: String,
    val time: String = "", val unread: Int = 0
)
internal data class MailCursor(val id: Long, val time: Long = 0)
internal class MailPage(val rows: List<Notice>, val next: MailCursor? = null)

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
                    Notice(id, user.str("nickname").ifBlank { "UID $id" }, "赞了你", stamp(it.optLong("like_time")))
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
        val title = when (box) {
            Inbox.REPLIES -> "$name 回复了你"
            Inbox.MENTIONS -> "$name 提到了你"
            else -> name + (if (it.optInt("counts") > 1) " 等 ${it.optInt("counts")} 人" else "") + " 赞了你"
        }
        val text = listOf("source_content", "target_reply_content", "root_reply_content", "title", "business")
            .map(item::str).filter(String::isNotBlank).distinct().joinToString("\n")
        Notice(it.positive("id"), title, text.ifBlank { "暂无正文" }, stamp(it.optLong("${box.field}_time")))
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
    return MailPage(rows, if (rows.size < 20) null else MailCursor(array.getJSONObject(rows.lastIndex).positive("cursor")))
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
