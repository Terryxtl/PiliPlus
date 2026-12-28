package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.net.URLDecoder
import java.util.UUID

// Module J2. Upstream lib/pages/contact (通讯录) and lib/pages/share (分享给联系人).
// Upstream sends shares through the app IM gRPC gateway (ImGrpc.sendMsg), which needs an app access key.
// This rewrite only holds a web session, so sending uses the web endpoint that upstream keeps commented
// out in lib/http/msg.dart (web_im/v1/web_im/send_msg on api.vc.bilibili.com), through the shared gateway.

private const val CONTACT_VC = "https://api.vc.bilibili.com"
private val CONTACT_WEB = mapOf<String, Any>("build" to 0, "mobi_app" to "web")

/** Upstream limits the note sent with a share to 100 characters (LengthLimitingTextInputFormatter(100)). */
internal const val SHARE_MESSAGE_LIMIT = 100

/** Web IM message types: 1 text, 7 share card (upstream EN_MSG_TYPE_SHARE_V2). */
internal const val PM_TEXT = 1
internal const val PM_SHARE = 7

internal data class ContactUser(val mid: Long, val name: String, val face: String)
internal class ContactList(val users: List<ContactUser>, val more: Boolean)

/** What can be shared from a route "share:<kind>:<id>". */
internal enum class ShareKind(val key: String, val label: String) {
    VIDEO("video", "视频"), DYNAMIC("dynamic", "动态"), ARTICLE("article", "专栏");
}

internal data class ShareTarget(val kind: ShareKind, val id: String)

/**
 * Parses "share:video:<BV id>", "share:dynamic:<dynamic id>" and "share:article:<cv number>".
 * Returns null for anything else, so the page can say the route is invalid instead of sending.
 */
internal fun parseShareRoute(route: String): ShareTarget? {
    val parts = route.split(':')
    if (parts.size != 3 || parts[0] != "share") return null
    val kind = ShareKind.entries.firstOrNull { it.key == parts[1] } ?: return null
    val id = parts[2]
    val valid = when (kind) {
        ShareKind.VIDEO -> videoId(id) == id
        ShareKind.DYNAMIC -> validDynamicId(id)
        ShareKind.ARTICLE -> (id.toLongOrNull() ?: 0L) > 0 && id.toLongOrNull().toString() == id
    }
    return if (valid) ShareTarget(kind, id) else null
}

/** The share card, as upstream builds it in PageUtils.pmShare callers. [source] is the IM share source type. */
internal data class ShareContent(
    val source: Int, val id: String, val title: String, val headline: String,
    val thumb: String, val author: String, val authorId: String,
) {
    fun json(): String = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("headline", headline)
        put("source", source)
        if (thumb.isNotEmpty()) put("thumb", thumb)
        put("author", author)
        put("author_id", authorId)
    }.toString()

    /** What the confirmation dialog and the page show. */
    val display get() = headline.ifBlank { title }
}

internal fun videoShareContent(detail: Detail) = ShareContent(5, detail.aid.toString(), detail.video.title,
    detail.video.title, detail.video.image, detail.video.by, detail.video.mid)

/**
 * Upstream author_panel: a 图文 dynamic (comment type 11) goes out as its picture post (source 2, its rid, first
 * picture); any other dynamic as source 11 with the author's face. The title is the dynamic's text.
 */
internal fun dynamicShareContent(post: DynamicPost): ShareContent {
    val title = post.text.trim().ifBlank { post.shareTitle }
    return if (post.commentType == 11 && post.commentId > 0) ShareContent(2, post.commentId.toString(), title, "",
        post.pictures.firstOrNull()?.url.orEmpty(), post.author.name, post.author.mid)
    else ShareContent(11, post.id, title, "", post.author.face, post.author.name, post.author.mid)
}

internal fun articleShareContent(article: Article) = ShareContent(6, article.id.toString(), "- 哔哩哔哩专栏",
    article.title, article.banner, article.author, article.mid.toString())

/** Guest read of what is being shared. */
internal fun Bili.shareContent(target: ShareTarget): ShareContent = when (target.kind) {
    ShareKind.VIDEO -> videoShareContent(detail(target.id))
    ShareKind.DYNAMIC -> dynamicShareContent(dynamic(target.id))
    ShareKind.ARTICLE -> articleShareContent(article(target.id.toLong()))
}

/** WBI-signs [params] like Mail.kt does; without a usable key the parameters go unsigned. */
private fun contactWbi(params: Map<String, Any>, key: String, seconds: Long = System.currentTimeMillis() / 1000): Map<String, Any> {
    if (key.length < 59) return params
    return signedQuery(params, key, seconds).split('&').associate {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }
}

/** Users of a relation list (followings, fans, followings/search). Bad ids and the account itself are dropped. */
internal fun parseContactUsers(data: JSONObject, me: Long): List<ContactUser> = data.list("list").mapNotNull {
    val mid = it.str("mid").toLongOrNull() ?: it.optLong("mid")
    if (mid <= 0 || mid == me) return@mapNotNull null
    ContactUser(mid, it.str("uname").ifBlank { "UID $mid" }, it.str("face").https())
}.distinctBy { it.mid }

/** Recent one-to-one conversations, newest first; groups are dropped because a share goes to one user. */
internal fun contactsFromThreads(threads: WhisperThreads, names: Map<Long, WhisperUser>): List<ContactUser> =
    threads.rows.filter { !it.group && it.talker > 0 }.map { thread ->
        val user = names[thread.talker]
        ContactUser(thread.talker, user?.name?.takeIf { it.isNotBlank() } ?: thread.name,
            user?.face?.takeIf { it.isNotEmpty() } ?: thread.face)
    }.distinctBy { it.mid }

internal fun AccountApi.recentContacts(session: Session, key: String): List<ContactUser> {
    val params = CONTACT_WEB + mapOf("session_type" to 1, "group_fold" to 1, "unfollow_fold" to 0,
        "sort_rule" to 2, "size" to 20, "web_location" to "333.1296")
    val data = signed("/session_svr/v1/session_svr/get_sessions", session, contactWbi(params, key), host = CONTACT_VC)
    val threads = parseWhisperThreads(data, session.mid)
    val names = try {
        whisperUsers(session, threads.rows.filter { !it.group }.map { it.talker })
    } catch (e: Expired) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }
    return contactsFromThreads(threads, names)
}

private fun AccountApi.relationPage(path: String, session: Session, page: Int, extra: Map<String, Any> = emptyMap()): ContactList {
    require(page >= 1)
    val data = signed(path, session, mapOf("vmid" to session.mid, "pn" to page, "ps" to 20) + extra)
    val users = parseContactUsers(data, session.mid)
    val total = data.optInt("total", -1)
    val more = data.list("list").size >= 20 && (total < 0 || page * 20 < total)
    return ContactList(users, more)
}

internal fun AccountApi.contactFollowings(session: Session, page: Int): ContactList =
    relationPage("/x/relation/followings", session, page, mapOf("order" to "desc", "order_type" to ""))

internal fun AccountApi.contactFans(session: Session, page: Int): ContactList =
    relationPage("/x/relation/fans", session, page)

internal fun AccountApi.searchContacts(session: Session, name: String, page: Int): ContactList {
    require(name.isNotBlank())
    return relationPage("/x/relation/followings/search", session, page, mapOf("name" to name.trim()))
}

/** A random device id per sending session, as the web client sends (upstream getDevId: UUID v4). */
internal fun newPmDeviceId(): String = UUID.randomUUID().toString().uppercase()

/** The form fields of one web IM message. [content] is the message's JSON content string. */
internal fun pmForm(session: Session, receiver: Long, msgType: Int, content: String, devId: String, seconds: Long) =
    mapOf<String, Any>(
        "msg[sender_uid]" to session.mid, "msg[receiver_id]" to receiver, "msg[receiver_type]" to 1,
        "msg[msg_type]" to msgType, "msg[msg_status]" to 0, "msg[content]" to content, "msg[dev_id]" to devId,
        "msg[new_face_version]" to 0, "msg[timestamp]" to seconds,
        "from_firework" to 0, "build" to 0, "mobi_app" to "web", "csrf_token" to session.csrf,
    )

/**
 * Sends one private message. A write: callers only reach this after the user confirmed or pressed 发送.
 * Types: [PM_TEXT], [PM_SHARE], and from the chat page [PM_IMAGE] and [PM_RECALL] (WhisperExtrasApi.kt).
 */
internal fun AccountApi.sendPrivateMessage(session: Session, key: String, receiver: Long, msgType: Int,
                                           content: String, devId: String, group: Boolean = false) {
    require(receiver > 0 && (group || receiver != session.mid))
    require(msgType == PM_TEXT || msgType == PM_SHARE || msgType == PM_IMAGE || msgType == PM_RECALL)
    require(content.isNotEmpty())
    val seconds = System.currentTimeMillis() / 1000
    val query = contactWbi(mapOf("w_sender_uid" to session.mid, "w_receiver_id" to receiver, "w_dev_id" to devId),
        key, seconds)
    signed("/web_im/v1/web_im/send_msg", session, query, pmForm(session, receiver, msgType, content, devId, seconds) +
        ("msg[receiver_type]" to if (group) 2 else 1),
        host = CONTACT_VC)
}

/**
 * Upstream RequestUtils.pmShare: the share card first, then the note as a text message when there is one.
 * The note is not sent when the card failed.
 */
internal fun AccountApi.shareToContact(session: Session, key: String, receiver: Long, content: ShareContent,
                                       message: String, devId: String) {
    sendPrivateMessage(session, key, receiver, PM_SHARE, content.json(), devId)
    val note = message.take(SHARE_MESSAGE_LIMIT)
    if (note.isNotBlank()) {
        sendPrivateMessage(session, key, receiver, PM_TEXT, JSONObject().put("content", note).toString(), devId)
    }
}

/** The text of a share result, as upstream's toasts word it. */
internal fun shareOutcome(sent: Int, failed: Int): String = when {
    failed == 0 -> "分享成功"
    sent == 0 -> "分享失败"
    else -> "部分分享失败"
}
