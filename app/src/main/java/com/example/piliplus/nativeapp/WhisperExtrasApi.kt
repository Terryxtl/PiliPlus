package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.net.URLDecoder
import java.text.DateFormat
import java.util.Date

// Private-message extras (H4): upstream lib/pages whisper_settings, whisper_link_setting and
// whisper_secondary. Upstream reads most of these through the app gRPC gateway, which needs an app
// access key; this rewrite only holds a web session, so every call here is a web endpoint on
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

internal data class WhisperThread(
    val talker: Long, val group: Boolean, val name: String, val face: String,
    val preview: String, val time: String, val unread: Int, val pinned: Boolean,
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

private fun whisperStamp(seconds: Long): String = if (seconds in 1..253402300799L)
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

private fun whisperPreview(last: JSONObject?): String {
    if (last == null) return "暂无消息"
    if (last.optInt("msg_status") == 1) return "［撤回消息］"
    return when (last.optInt("msg_type")) {
        1 -> runCatching { JSONObject(last.str("content")).str("content") }.getOrDefault("")
            .ifBlank { "［消息］" }
        2 -> "［图片］"
        5 -> "［撤回消息］"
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
        WhisperThread(talker, group, name, face, whisperPreview(last),
            whisperStamp(last?.optLong("timestamp") ?: 0L), it.optInt("unread_count").coerceAtLeast(0),
            it.optLong("top_ts") > 0)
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
