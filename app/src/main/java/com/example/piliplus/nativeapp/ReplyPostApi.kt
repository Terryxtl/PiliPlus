package com.example.piliplus.nativeapp

import org.json.JSONObject
import org.json.JSONArray

// Upstream: lib/http/video.dart (VideoHttp.replyAdd) and lib/http/reply.dart (ReplyHttp.getEmoteList),
// URLs Api.replyAdd and Api.myEmote in lib/http/api.dart.

internal const val REPLY_ADD = "/x/v2/reply/add"
internal const val EMOTE_PANEL = "/x/emote/user/panel/web"

/** Upstream's limit for one comment ("最大1000字符"). */
internal const val REPLY_LIMIT = 1000

/**
 * Who a reply answers. [root] is the top-level comment of the thread and [parent] the comment answered.
 * When the answered comment is itself inside a thread, upstream prefixes " 回复 @name : " to the text.
 */
data class ReplyTarget(val root: Long, val parent: Long, val name: String, val nested: Boolean) {
    val hint: String get() = if (name.isBlank()) "输入回复内容" else "回复 @$name"
}

/** The target for answering [this] comment; null for a comment without a usable id. */
fun Reply.asTarget(): ReplyTarget? {
    if (id <= 0) return null
    return if (root > 0) ReplyTarget(root, id, author, nested = true) else ReplyTarget(id, id, author, nested = false)
}

/** What a successful send returned: the comment as the list shows it, and the local record entry. */
internal data class SentReply(val reply: Reply?, val saved: SavedReply?)

/** The message as upstream sends it: a reply inside a thread names who it answers. */
internal fun replyMessage(text: String, target: ReplyTarget?): String =
    if (target != null && target.nested && target.name.isNotBlank()) " 回复 @${target.name} : $text" else text

internal data class ReplyExtras(val mentions: Map<String, Long> = emptyMap(), val pictures: List<DynPicture> = emptyList(),
                               val sync: Boolean = false)

/** Only send intact handles selected in the picker. Typing @name never invents a uid. */
internal fun replyMentions(text: String, users: List<DynMentionUser>): Map<String, Long> = buildMap {
    val names = users.associateBy { it.name }
    Regex("@([^\\s@]+)").findAll(text).forEach { match ->
        val name = match.groupValues[1]
        val uid = names[name]?.uid?.toLongOrNull()
        if (uid != null && uid > 0) put(name, uid)
    }
}

/** The form for /x/v2/reply/add; csrf is added by the signed gateway. */
internal fun replyForm(oid: Long, type: Int, message: String, target: ReplyTarget?,
                       extras: ReplyExtras = ReplyExtras()): Map<String, Any> = buildMap {
    put("type", type)
    put("oid", oid)
    if (target != null && target.root > 0) put("root", target.root)
    if (target != null && target.parent > 0) put("parent", target.parent)
    put("message", message)
    if (extras.sync) put("sync_to_dynamic", 1)
    if (extras.mentions.isNotEmpty()) put("at_name_to_mid", JSONObject(extras.mentions).toString())
    if (extras.pictures.isNotEmpty()) {
        require(target == null && extras.pictures.size <= DYN_PIC_LIMIT)
        put("pictures", JSONArray(extras.pictures.map {
            JSONObject().put("img_src", it.src).put("img_width", it.width).put("img_height", it.height).put("img_size", it.size)
        }).toString())
    }
}

/** Reads the `data` of a successful /x/v2/reply/add. */
internal fun sentReply(data: JSONObject): SentReply {
    val raw = data.optJSONObject("reply") ?: return SentReply(null, null)
    val reply = raw.reply().takeIf { it.id > 0 }
    return SentReply(reply, savedReplyFrom(raw))
}

/**
 * Posts a comment ([target] null) or a reply. Sent only from the composer's 发送 after confirmation;
 * never retried. Known refusal codes get a readable explanation.
 */
internal fun AccountApi.addReply(session: Session, oid: Long, type: Int, text: String, target: ReplyTarget?,
                                 extras: ReplyExtras = ReplyExtras()): SentReply {
    if (oid <= 0) throw AccountFailure("无效的评论区")
    val body = text.trim()
    if (body.isEmpty() && extras.pictures.isEmpty()) throw AccountFailure("请输入评论内容")
    if (body.length > REPLY_LIMIT) throw AccountFailure("评论不能超过 $REPLY_LIMIT 字")
    val data = try {
        signed(REPLY_ADD, session, form = replyForm(oid, type, replyMessage(body, target), target, extras))
    } catch (e: AccountFailure) {
        throw AccountFailure(replyFailureText(e.message.orEmpty()))
    }
    return sentReply(data)
}

private val failureCode = Regex("""请求未完成（(-?\d+)）""")

/** Adds an explanation to the gateway's "请求未完成（code）" for codes the comment service is known to use. */
internal fun replyFailureText(message: String): String {
    val code = failureCode.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: return message
    val hint = when (code) {
        12002 -> "评论区已关闭"
        12015 -> "需要验证码，请在官方客户端发送"
        12016 -> "评论包含敏感内容"
        12025 -> "评论字数过多"
        12035 -> "你已被对方加入评论黑名单"
        12051 -> "重复评论，请勿刷屏"
        -509 -> "操作过于频繁，请稍后再试"
        else -> return message
    }
    return "$message：$hint"
}

// ---- 表情 ----

/** One emote: [text] is what goes into the comment, such as "[doge]" or a kaomoji for text packages. */
data class Emote(val text: String, val url: String, val alias: String, val small: Boolean)

/** One 表情 group. [textOnly] is upstream's type 4 (颜文字), drawn as text instead of pictures. */
data class EmotePackage(val id: Long, val name: String, val icon: String, val textOnly: Boolean, val emotes: List<Emote>)

/** Parses the `data` of /x/emote/user/panel/web; drops emotes without text and empty groups. */
internal fun parseEmotePackages(data: JSONObject): List<EmotePackage> = data.list("packages").mapNotNull { pack ->
    val textOnly = pack.optInt("type") == 4
    val emotes = pack.list("emote").mapNotNull { item ->
        val text = item.str("text")
        val url = item.str("url").https()
        if (text.isBlank() || (!textOnly && url.isEmpty())) return@mapNotNull null
        val meta = item.obj("meta")
        Emote(text, url, meta.str("alias").ifBlank { text.removeSurrounding("[", "]") }, meta.optInt("size") == 1)
    }.distinctBy { it.text }
    if (emotes.isEmpty()) null
    else EmotePackage(pack.optLong("id"), pack.str("text"), pack.str("url").https(), textOnly, emotes)
}

/** Guest emote list: the default packages. */
internal fun Bili.emotePackages(): List<EmotePackage> =
    parseEmotePackages(api(EMOTE_PANEL, "business" to "reply", "web_location" to "333.1245").obj("data"))

/** Signed-in emote list: also the packages the account owns. */
internal fun AccountApi.emotePackages(session: Session): List<EmotePackage> =
    parseEmotePackages(signed(EMOTE_PANEL, session, mapOf("business" to "reply", "web_location" to "333.1245")))
