package com.example.piliplus.nativeapp

import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLDecoder
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

// Private-message extras (H4): upstream lib/pages whisper_settings, whisper_link_setting and
// whisper_secondary. The calls here use the web endpoints on
// api.vc.bilibili.com (or api.bilibili.com for relations) through the shared signed gateway.

private const val WHISPER_VC = "https://api.vc.bilibili.com"
private val WEB_CLIENT = mapOf<String, Any>("build" to 0, "mobi_app" to "web")

/** Folded conversation groups of the web session list (get_sessions `session_type`). */
internal enum class WhisperFoldedKind(val key: String, val title: String, val sessionType: Int) {
    UNFOLLOWED("unfollowed", "未关注人消息", 2),
    GROUP("group", "应援团消息", 3);

    val route get() = "whisperFolded:$key"

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
    }
}

/** [muted] is null when the 免打扰 setting was not read. */
internal data class WhisperThread(
    val talker: Long, val group: Boolean, val name: String, val face: String,
    val preview: String, val time: String, val unread: Int, val pinned: Boolean,
    val muted: Boolean? = null, val mine: Boolean = false,
)
internal class WhisperThreads(val rows: List<WhisperThread>, val next: Long?)

internal data class WhisperUser(val mid: Long, val name: String, val face: String, val sign: String)
internal data class WhisperSessionSs(val followStatus: Int, val pushOn: Boolean, val showPush: Boolean) {
    val blocked get() = followStatus == 128
}

/** Per-conversation settings; a null part could not be read and is shown without a switch. */
internal data class WhisperLinkState(
    val user: WhisperUser?, val ss: WhisperSessionSs?, val muted: Boolean?, val pinned: Boolean?, val failed: Int,
)

internal sealed class WhisperLinkChange(val on: Boolean) {
    class Push(on: Boolean) : WhisperLinkChange(on)
    class Pin(on: Boolean) : WhisperLinkChange(on)
    class Mute(on: Boolean) : WhisperLinkChange(on)
    class Block(on: Boolean) : WhisperLinkChange(on)
}

internal fun WhisperLinkState.after(change: WhisperLinkChange): WhisperLinkState = when (change) {
    is WhisperLinkChange.Push -> copy(ss = ss?.copy(pushOn = change.on))
    is WhisperLinkChange.Pin -> copy(pinned = change.on)
    is WhisperLinkChange.Mute -> copy(muted = change.on)
    is WhisperLinkChange.Block -> copy(ss = ss?.copy(followStatus = if (change.on) 128 else 0))
}

/** Web message settings; null when the server did not return the field. */
internal data class WhisperPrefs(val showUnfollowed: Boolean?)

internal fun whisperStamp(seconds: Long): String = if (seconds in 1..253402300799L)
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(seconds * 1000))
else ""

/** WBI-signs [params] like Mail.kt does; without a usable key the parameters go unsigned. */
private fun whisperWbi(params: Map<String, Any>, key: String): Map<String, Any> {
    if (key.length < 59) return params
    return signedQuery(params, key, System.currentTimeMillis() / 1000).split('&').associate {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }
}

/** Runs one optional read; an expired login still ends the whole page. */
private inline fun <T> whisperPart(failed: IntArray, read: () -> T): T? = try {
    read()
} catch (e: Expired) {
    throw e
} catch (_: Exception) {
    failed[0]++
    null
}

private fun whisperPreview(last: JSONObject?, group: Boolean): String {
    if (last == null) return "暂无消息"
    if (last.optInt("msg_status") == 1) return "［撤回消息］"
    if (group) groupEvent(last.optInt("msg_type"))?.let { return it }
    return when (last.optInt("msg_type")) {
        1 -> runCatching { JSONObject(last.str("content")).str("content") }.getOrDefault("")
            .ifBlank { "［消息］" }
        2, 6 -> "［图片］"
        5 -> "［撤回消息］"
        7, 10, 11, 12, 13, 14, 16 -> last.whisperContent()?.whisperCard(last.optInt("msg_type"))?.text ?: "［分享］"
        else -> "［暂不支持的消息类型］"
    }
}

/** Parses a get_sessions page. Items without a usable id, and the account's own id, are dropped. */
internal fun parseWhisperThreads(data: JSONObject, me: Long, names: Map<Long, WhisperUser> = emptyMap()): WhisperThreads {
    val sessions = data.list("session_list")
    val rows = sessions.mapNotNull {
        val talker = it.optLong("talker_id")
        val group = it.optInt("session_type") == 2
        if (talker <= 0 || (!group && (it.optInt("session_type") != 1 || talker == me))) return@mapNotNull null
        val user = names[talker]
        val name = if (group) it.str("group_name").ifBlank { "应援团 $talker" }
            else user?.name?.takeIf { n -> n.isNotBlank() } ?: "UID $talker"
        val face = (if (group) it.str("group_cover") else user?.face.orEmpty()).https()
        val last = it.optJSONObject("last_msg")
        WhisperThread(talker, group, name, face, whisperPreview(last, group),
            whisperStamp(last?.optLong("timestamp") ?: 0L), it.optInt("unread_count").coerceAtLeast(0),
            it.optLong("top_ts") > 0,
            muted = if (group) when (it.str("is_dnd")) {
                "1", "true" -> true
                "0", "false" -> false
                else -> null
            } else null, mine = last?.optLong("sender_uid") == me)
    }.distinctBy { it.group to it.talker }
    val cursor = sessions.lastOrNull()?.optLong("session_ts") ?: 0L
    val next = if (data.optInt("has_more") == 1 && rows.isNotEmpty() && cursor > 0) cursor else null
    return WhisperThreads(rows, next)
}

internal fun parseWhisperUsers(root: JSONObject): Map<Long, WhisperUser> =
    root.optJSONArray("data").objects().mapNotNull {
        val mid = it.optLong("mid")
        if (mid <= 0) null else WhisperUser(mid, it.str("name"), it.str("face").https(), it.str("sign"))
    }.associateBy { it.mid }

internal fun parseWhisperSessionSs(data: JSONObject) = WhisperSessionSs(
    data.optInt("follow_status"), data.optInt("push_setting") == 0, data.optInt("show_push_setting") == 1)

/** get_msg_dnd: the setting for [talker], or null when the server did not list it. */
internal fun parseWhisperMuted(data: JSONObject, talker: Long): Boolean? =
    data.list("uid_settings").firstOrNull { it.optLong("id") == talker }?.let { it.optInt("setting") == 1 }

/** get_msg_dnd for several users: talker → muted. */
internal fun parseWhisperMutedAll(data: JSONObject): Map<Long, Boolean> =
    data.list("uid_settings").filter { it.optLong("id") > 0 }.associate { it.optLong("id") to (it.optInt("setting") == 1) }

internal fun parseWhisperPrefs(data: JSONObject) = WhisperPrefs(
    if (data.has("show_unfollowed_msg")) data.optInt("show_unfollowed_msg") == 1 else null)

internal fun AccountApi.whisperUsers(session: Session, uids: List<Long>): Map<Long, WhisperUser> {
    val ids = uids.filter { it > 0 }.distinct()
    if (ids.isEmpty()) return emptyMap()
    return parseWhisperUsers(signedRoot("/x/im/user_infos", session,
        WEB_CLIENT + ("uids" to ids.joinToString(",")), host = WHISPER_VC))
}

/** One page of a folded group; names come from user_infos when it answers. */
internal fun AccountApi.whisperFolded(session: Session, key: String, kind: WhisperFoldedKind, endTs: Long?): WhisperThreads {
    val params: Map<String, Any> = WEB_CLIENT + mapOf<String, Any>("session_type" to kind.sessionType, "group_fold" to 1,
        "unfollow_fold" to 0, "sort_rule" to 2, "size" to 20, "web_location" to "333.1296") +
        (if (endTs != null) mapOf<String, Any>("end_ts" to endTs) else emptyMap<String, Any>())
    val data = signed("/session_svr/v1/session_svr/get_sessions", session, whisperWbi(params, key), host = WHISPER_VC)
    val first = parseWhisperThreads(data, session.mid)
    val users = first.rows.filter { !it.group }.map { it.talker }
    if (users.isEmpty()) return first
    val names = whisperPart(IntArray(1)) { whisperUsers(session, users) } ?: return first
    return parseWhisperThreads(data, session.mid, names)
}

/** Reads every part of the chat settings; parts that fail are counted, not fatal. */
internal fun AccountApi.whisperLinkState(session: Session, key: String, talker: Long): WhisperLinkState {
    require(talker > 0 && talker != session.mid)
    val failed = IntArray(1)
    val user = whisperPart(failed) { whisperUsers(session, listOf(talker))[talker] }
    val ss = whisperPart(failed) {
        parseWhisperSessionSs(signed("/link_setting/v1/link_setting/get_session_ss", session,
            WEB_CLIENT + ("talker_uid" to talker), host = WHISPER_VC))
    }
    val muted = whisperPart(failed) {
        parseWhisperMuted(signed("/link_setting/v1/link_setting/get_msg_dnd", session,
            WEB_CLIENT + mapOf("own_uid" to session.mid, "uids_str" to talker), host = WHISPER_VC), talker)
    }
    val pinned = whisperPart(failed) {
        val data = signed("/session_svr/v1/session_svr/session_detail", session,
            whisperWbi(WEB_CLIENT + mapOf("talker_id" to talker, "session_type" to 1), key), host = WHISPER_VC)
        if (data.has("top_ts")) data.optLong("top_ts") > 0 else null
    }
    return WhisperLinkState(user, ss, muted, pinned, failed[0])
}

/** Sends one confirmed chat-setting change. Only call after the user confirmed it. */
internal fun AccountApi.whisperApply(session: Session, key: String, talker: Long, change: WhisperLinkChange) {
    require(talker > 0 && talker != session.mid)
    val token = mapOf("csrf_token" to session.csrf)
    when (change) {
        is WhisperLinkChange.Push -> signed("/link_setting/v1/link_setting/set_push_ss", session,
            form = WEB_CLIENT + token + mapOf("setting" to if (change.on) 0 else 1, "talker_uid" to talker),
            host = WHISPER_VC)
        is WhisperLinkChange.Mute -> signed("/link_setting/v1/link_setting/set_msg_dnd", session,
            form = WEB_CLIENT + token + mapOf("uid" to session.mid, "setting" to if (change.on) 1 else 0,
                "dnd_uid" to talker), host = WHISPER_VC)
        is WhisperLinkChange.Pin -> {
            // The gateway appends csrf itself; it is part of the signed fields, so drop the copy.
            val fields = whisperWbi(WEB_CLIENT + token + mapOf("talker_id" to talker, "session_type" to 1,
                "op_type" to if (change.on) 0 else 1, "csrf" to session.csrf), key) - "csrf"
            signed("/session_svr/v1/session_svr/set_top", session, form = fields, host = WHISPER_VC)
        }
        is WhisperLinkChange.Block -> signed("/x/relation/modify", session,
            form = mapOf("fid" to talker, "act" to if (change.on) 5 else 6, "re_src" to 11))
    }
}

internal fun AccountApi.whisperPrefs(session: Session): WhisperPrefs = parseWhisperPrefs(
    signed("/link_setting/v1/link_setting/get", session,
        WEB_CLIENT + mapOf("msg_notify" to 1, "show_unfollowed_msg" to 1), host = WHISPER_VC))

/** Sends the confirmed 未关注人消息 setting. Only call after the user confirmed it. */
internal fun AccountApi.setWhisperShowUnfollowed(session: Session, show: Boolean) {
    signed("/link_setting/v1/link_setting/set", session, form = WEB_CLIENT +
        mapOf("show_unfollowed_msg" to if (show) 1 else 0, "csrf_token" to session.csrf), host = WHISPER_VC)
}

// ---- whisper (私信会话列表): names, 免打扰, 置顶 and 删除 ----

/**
 * One page of the account's one-to-one conversations, with names and avatars from user_infos and the
 * 免打扰 settings when those answer. Group and folded entries are left out, as the message centre did.
 */
internal fun AccountApi.whisperHome(session: Session, key: String, endTs: Long?): WhisperThreads {
    val params: Map<String, Any> = WEB_CLIENT + mapOf<String, Any>("session_type" to 1, "group_fold" to 1,
        "unfollow_fold" to 0, "sort_rule" to 2, "size" to 20, "web_location" to "333.1296") +
        (if (endTs != null) mapOf<String, Any>("end_ts" to endTs) else emptyMap<String, Any>())
    val data = signed("/session_svr/v1/session_svr/get_sessions", session, whisperWbi(params, key), host = WHISPER_VC)
    val first = parseWhisperThreads(data, session.mid)
    val users = first.rows.filter { !it.group }.map { it.talker }
    if (users.isEmpty()) return WhisperThreads(emptyList(), first.next)
    val failed = IntArray(1)
    val names = whisperPart(failed) { whisperUsers(session, users) }.orEmpty()
    val muted = whisperPart(failed) {
        parseWhisperMutedAll(signed("/link_setting/v1/link_setting/get_msg_dnd", session,
            WEB_CLIENT + mapOf("own_uid" to session.mid, "uids_str" to users.joinToString(",")), host = WHISPER_VC))
    }
    val rows = parseWhisperThreads(data, session.mid, names).rows.filter { !it.group }
        .map { if (muted == null) it else it.copy(muted = muted[it.talker] ?: false) }
    return WhisperThreads(rows, first.next)
}

/** Upstream MsgHttp.removeMsg: deletes the conversation from the list. Only call after the user confirmed. */
internal fun AccountApi.removeWhisper(session: Session, key: String, talker: Long) {
    require(talker > 0 && talker != session.mid)
    // The gateway appends csrf itself; it is part of the signed fields, so drop the copy.
    val fields = whisperWbi(WEB_CLIENT + mapOf("talker_id" to talker, "session_type" to 1,
        "csrf_token" to session.csrf, "csrf" to session.csrf), key) - "csrf"
    signed("/session_svr/v1/session_svr/remove_session", session, form = fields, host = WHISPER_VC)
}

/** Moves a pinned conversation to the top, as upstream onSetTop does, and updates the flags in place. */
internal fun List<WhisperThread>.afterPin(talker: Long, pinned: Boolean): List<WhisperThread> {
    val index = indexOfFirst { !it.group && it.talker == talker }
    if (index < 0) return this
    val changed = this[index].copy(pinned = pinned)
    val rest = filterIndexed { i, _ -> i != index }
    return if (pinned) listOf(changed) + rest else take(index) + changed + drop(index + 1)
}

// ---- whisper_detail (私信详情): messages, read ack, send, image, recall ----

internal data class WhisperImage(val url: String, val width: Int, val height: Int)

/** [key] is the msg_key a recall names ("" when absent). */
internal data class WhisperMessage(
    val seq: Long, val key: String, val mine: Boolean, val type: Int, val text: String,
    val image: WhisperImage?, val recalled: Boolean, val time: String,
    val sender: Long = 0, val card: WhisperCard? = null, val emotes: Map<String, String> = emptyMap(),
) {
    /** Upstream offers 撤回 on the account's own messages. */
    val notice get() = type == 18 || groupEvent(type) != null
    val canRecall get() = mine && !recalled && key.isNotEmpty() && !notice
}

/** [next] is the end_seqno of the older page, [ack] the seqno the read ack names (null: send none). */
internal class WhisperChatPage(val rows: List<WhisperMessage>, val next: Long?, val ack: Long?)

internal const val PM_IMAGE = 2
internal const val PM_RECALL = 5
private const val PM_TIP = 18

private val msgKeyPattern = Regex("[1-9][0-9]{0,19}")

private fun JSONObject.whisperContent(): JSONObject? = runCatching { JSONObject(str("content")) }.getOrNull()

/** Parses fetch_session_msgs. Messages of other conversations, without a seqno, or recall markers are dropped. */
internal fun parseWhisperChat(data: JSONObject, me: Long, peer: Long, group: Boolean = false): WhisperChatPage {
    val emotes = data.whisperEmotes()
    val raw = data.list("messages")
    val rows = raw.mapNotNull {
        val seq = it.optLong("msg_seqno")
        val from = it.optLong("sender_uid")
        val to = it.optLong("receiver_id")
        val event = if (group) groupEvent(it.optInt("msg_type")) else null
        if (seq <= 0 || (from <= 0 && event == null)) return@mapNotNull null
        val receiverType = it.optInt("receiver_type", 1)
        if (group) {
            if (receiverType != 2 || to != peer) return@mapNotNull null
        } else if (receiverType != 1 || !(from == me && to == peer || from == peer && to == me)) return@mapNotNull null
        val type = it.optInt("msg_type")
        if (type == PM_RECALL) return@mapNotNull null
        val content = it.whisperContent()
        val card = content?.whisperCard(type)
        var image: WhisperImage? = null
        val text = event ?: when (type) {
            PM_TEXT -> content?.str("content").orEmpty().ifEmpty { "［消息］" }
            PM_IMAGE, 6 -> {
                val url = content?.str("url").orEmpty().whisperCdn().orEmpty()
                if (url.isNotEmpty()) image = WhisperImage(url, content!!.optInt("width"), content.optInt("height"))
                "［图片］"
            }
            PM_SHARE -> card?.text ?: "［分享］"
            PM_TIP -> (content?.optJSONArray("content") ?: runCatching {
                org.json.JSONArray(content?.str("content"))
            }.getOrNull()).objects().joinToString("") { part -> part.str("text") }
                .ifBlank { "［提示］" }
            else -> card?.text ?: "［暂不支持的消息类型］"
        }
        val key = it.str("msg_key").takeIf { k -> msgKeyPattern.matches(k) }.orEmpty()
        WhisperMessage(seq, key, from == me, type, text, image, it.optInt("msg_status") == 1,
            whisperStamp(it.optLong("timestamp")), from, card, emotes)
    }.distinctBy { it.seq }.sortedByDescending { it.seq }
    val oldest = raw.map { it.optLong("msg_seqno") }.filter { it > 0 }.minOrNull()
    val next = if (data.optInt("has_more") == 1 && oldest != null && oldest > 1) oldest else null
    // Upstream sends no ack when the page is only the "最多发送1条消息" tip.
    val ack = rows.maxOfOrNull { it.seq }?.takeIf { !(rows.size == 1 && rows[0].type == PM_TIP) }
    return WhisperChatPage(rows, next, ack)
}

internal fun AccountApi.whisperChat(session: Session, key: String, talker: Long, endSeqno: Long?, group: Boolean = false): WhisperChatPage {
    require(talker > 0 && (group || talker != session.mid))
    val params: Map<String, Any> = WEB_CLIENT + mapOf<String, Any>("talker_id" to talker, "session_type" to if (group) 2 else 1,
        "size" to 20, "sender_device_id" to 1, "web_location" to "333.1296") +
        (if (endSeqno != null) mapOf<String, Any>("end_seqno" to endSeqno) else emptyMap<String, Any>())
    val data = signed("/svr_sync/v1/svr_sync/fetch_session_msgs", session, whisperWbi(params, key), host = WHISPER_VC)
    return parseWhisperChat(data, session.mid, talker, group)
}

/** Upstream MsgHttp.ackSessionMsg (消息标记已读), sent after the newest page of a conversation is shown. */
internal fun AccountApi.ackWhisper(session: Session, key: String, talker: Long, seq: Long, group: Boolean = false) {
    require(talker > 0 && (group || talker != session.mid) && seq > 0)
    signed("/session_svr/v1/session_svr/update_ack", session, whisperWbi(WEB_CLIENT + mapOf("talker_id" to talker,
        "session_type" to if (group) 2 else 1, "ack_seqno" to seq, "csrf_token" to session.csrf, "csrf" to session.csrf), key),
        host = WHISPER_VC)
}

/** Sends a text message. Only call from the page's 发送 button. */
internal fun AccountApi.sendWhisperText(session: Session, key: String, talker: Long, text: String, devId: String, group: Boolean = false) {
    require(text.isNotBlank())
    sendPrivateMessage(session, key, talker, PM_TEXT, JSONObject().put("content", text).toString(), devId, group)
}

/** What upload_bfs returned for a picture; [imageType] is the MIME subtype, as upstream sends it. */
internal data class WhisperUpload(val url: String, val width: Int, val height: Int, val size: Double, val imageType: String) {
    fun content(): String = JSONObject().put("url", url).put("height", height).put("width", width)
        .put("imageType", imageType).put("original", 1).put("size", size).toString()
}

/** Sends an uploaded picture. Only call after the user confirmed it. */
internal fun AccountApi.sendWhisperImage(session: Session, key: String, talker: Long, image: WhisperUpload, devId: String, group: Boolean = false) {
    sendPrivateMessage(session, key, talker, PM_IMAGE, image.content(), devId, group)
}

/** Upstream recall: a message of type 5 whose content is the recalled msg_key. Only call after confirmation. */
internal fun AccountApi.recallWhisper(session: Session, key: String, talker: Long, message: WhisperMessage, devId: String, group: Boolean = false) {
    require(message.canRecall)
    sendPrivateMessage(session, key, talker, PM_RECALL, message.key, devId, group)
}

// Upload and the space report answer outside the gateway's routes (multipart; a "status" root without
// "code"), so they use a client of their own with the same settings. Call them inside Accounts.scoped.
private val whisperRawClient by lazy {
    OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(30, TimeUnit.SECONDS).build()
}

private fun whisperRaw(client: OkHttpClient, session: Session, url: String, body: okhttp3.RequestBody): JSONObject {
    val request = Request.Builder().url(url).header("Referer", REFERER).header("User-Agent", AGENT)
        .header("Cache-Control", "no-store").header("Cookie", session.cookie()).post(body).build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw AccountFailure("服务返回 HTTP ${response.code}")
        val root = JSONObject(response.body?.string() ?: throw AccountFailure("服务响应为空"))
        if (root.has("code")) when (val code = root.optInt("code", -1)) {
            0 -> Unit
            -101, -111 -> throw Expired()
            -352, -412, -403 -> throw AccountFailure("服务要求额外验证，请在官方客户端处理后重试")
            else -> throw AccountFailure(root.str("message").takeIf { it.isNotBlank() && it.length <= 60 }
                ?: "请求未完成（$code）")
        }
        if (root.has("status") && !root.optBoolean("status")) throw AccountFailure("请求未完成")
        if (!root.has("code") && !root.has("status")) throw AccountFailure("服务响应格式异常")
        return root
    }
}

/** Largest picture the chat accepts; upload_bfs refuses bigger files anyway. */
internal const val WHISPER_IMAGE_LIMIT = 20 * 1024 * 1024

/** Upstream MsgHttp.uploadBfs with biz "im". A write: only after the user confirmed the picture. */
internal fun uploadWhisperImage(session: Session, bytes: ByteArray, mime: String,
                                client: OkHttpClient = whisperRawClient): WhisperUpload {
    require(bytes.isNotEmpty() && bytes.size <= WHISPER_IMAGE_LIMIT)
    val type = mime.takeIf { it.startsWith("image/") } ?: "image/jpeg"
    val name = "image." + type.substringAfter('/').substringBefore(';').ifBlank { "jpg" }
    val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("file_up", name, bytes.toRequestBody(type.toMediaTypeOrNull()))
        .addFormDataPart("biz", "im")
        .addFormDataPart("csrf", session.csrf).build()
    val data = whisperRaw(client, session, "https://api.bilibili.com/x/dynamic/feed/draw/upload_bfs", body).obj("data")
    val url = data.str("image_url").https()
    if (url.isEmpty()) throw AccountFailure("图片上传未返回地址")
    return WhisperUpload(url, data.optInt("image_width"), data.optInt("image_height"), data.optDouble("img_size", 0.0)
        .takeUnless { it.isNaN() } ?: 0.0, type.substringAfter('/').substringBefore(';'))
}

// ---- whisper_link_setting: 举报 (upstream showMemberReportDialog → MemberHttp.reportMember) ----

/** Upstream's 举报内容 (reason 1..3, at least one) and 举报理由 (reason_v2 1..6, optional). */
internal val WHISPER_REPORT_REASONS = listOf("头像违规", "昵称违规", "签名违规")
internal val WHISPER_REPORT_REASONS_V2 = listOf("色情低俗", "不实信息", "违禁", "人身攻击", "赌博诈骗", "违规引流外链")

/** Reports a user. [reasons] holds 1-based indexes into the first list, [reasonV2] one into the second. */
internal fun reportWhisperUser(session: Session, mid: Long, reasons: Set<Int>, reasonV2: Int?,
                               client: OkHttpClient = whisperRawClient) {
    require(mid > 0 && mid != session.mid && reasons.isNotEmpty() && reasons.all { it in 1..3 })
    require(reasonV2 == null || reasonV2 in 1..6)
    val body = FormBody.Builder().add("mid", mid.toString()).add("reason", reasons.sorted().joinToString(","))
        .apply { if (reasonV2 != null) add("reason_v2", reasonV2.toString()) }
        .add("csrf", session.csrf).build()
    whisperRaw(client, session, "https://space.bilibili.com/ajax/report/add", body)
}
