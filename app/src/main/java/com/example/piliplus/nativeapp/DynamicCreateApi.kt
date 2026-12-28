package com.example.piliplus.nativeapp

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

// 发布动态, 转发, @ 用户搜索, 话题搜索, 投票 and 直播预约.
// Ported from upstream lib/http/dynamics.dart (createDynamic, dynMention, createVote, updateVote,
// createReserve, updateReserve), lib/http/search.dart (topicPubSearch) and the rich text builder in
// lib/pages/common/publish/common_rich_text_pub_page.dart (getRichContent, onPublish) and
// lib/http/msg.dart (uploadBfs). Pictures are uploaded only inside the confirmed 发布 / 发起投票.

/** Part types of dyn_req.content.contents. */
internal const val DYN_PART_TEXT = 1
internal const val DYN_PART_AT = 2
internal const val DYN_PART_VOTE = 4
internal const val DYN_PART_EMOJI = 9

/** One entry of dyn_req.content.contents. */
internal data class DynPart(val raw: String, val type: Int, val biz: String = "")

/**
 * A piece of the editor text that is sent as a special part: [shown] is what the text field holds,
 * [raw] and [biz] are what is sent. A token whose text the user deleted or changed is sent as plain text.
 */
internal data class DynToken(val shown: String, val type: Int, val biz: String = "", val raw: String = shown)

internal fun dynMentionToken(name: String, uid: String) = DynToken("@$name", DYN_PART_AT, uid)
internal fun dynEmoteToken(text: String) = DynToken(text, DYN_PART_EMOJI)
internal fun dynVoteToken(title: String, id: Long) = DynToken(title, DYN_PART_VOTE, id.toString())

/** Splits [text] into plain text and [tokens] (longest match first). Empty text gives no parts. */
internal fun dynContents(text: String, tokens: Collection<DynToken>): List<DynPart> {
    val usable = tokens.filter { it.shown.isNotEmpty() }.distinctBy { it.shown }.sortedByDescending { it.shown.length }
    val out = mutableListOf<DynPart>()
    val plain = StringBuilder()
    fun flush() {
        if (plain.isNotEmpty()) out += DynPart(plain.toString(), DYN_PART_TEXT)
        plain.setLength(0)
    }
    var index = 0
    while (index < text.length) {
        val token = usable.firstOrNull { text.startsWith(it.shown, index) }
        if (token == null) {
            plain.append(text[index])
            index++
        } else {
            flush()
            out += DynPart(token.raw, token.type, token.biz)
            index += token.shown.length
        }
    }
    flush()
    return out
}

/** Everything one 发布 or 转发 sends. [reply]: 0 允许评论, 1 关闭评论, 2 精选评论, null for a repost. */
internal data class DynPublish(
    val contents: List<DynPart>,
    val title: String = "",
    val topic: DynamicTopic? = null,
    val privatePub: Boolean = false,
    val reply: Int? = null,
    /** Epoch seconds for 定时发布, or null. */
    val publishAt: Long? = null,
    /** 直播预约 sid attached as a card, or null. */
    val reserveId: Long? = null,
    /** The dynamic being reposted, or null for a new dynamic. */
    val repostId: String? = null,
    /** Uploaded pictures (scene 2); never with a repost. */
    val pics: List<DynPicture> = emptyList(),
)

/** A picture already uploaded to upload_bfs, as dyn_req.pics wants it. */
internal data class DynPicture(val src: String, val width: Int, val height: Int, val size: Double)

/** Upstream allows nine pictures per dynamic. */
internal const val DYN_PIC_LIMIT = 9
/** A picked file larger than this is refused before upload. */
internal const val DYN_PIC_MAX_BYTES = 20L * 1024 * 1024

internal const val DYN_TITLE_LIMIT = 20

internal fun dynPublishBody(publish: DynPublish, mid: Long, nowSeconds: Long, nonce: Int): JSONObject {
    val contents = JSONArray()
    publish.contents.ifEmpty { listOf(DynPart("", DYN_PART_TEXT)) }.forEach {
        contents.put(JSONObject().put("raw_text", it.raw).put("type", it.type).put("biz_id", it.biz))
    }
    val content = JSONObject().put("contents", contents)
    if (publish.title.isNotEmpty()) content.put("title", publish.title)
    val request = JSONObject().put("content", content)
    if (publish.privatePub || publish.reply != null || publish.publishAt != null) {
        val option = JSONObject()
        if (publish.privatePub) option.put("private_pub", 1)
        publish.publishAt?.let { option.put("timer_pub_time", it) }
        when (publish.reply) {
            1 -> option.put("close_comment", 1)
            2 -> option.put("up_choose_comment", 1)
        }
        request.put("option", option)
    }
    request.put("scene", when {
        publish.repostId != null -> 4
        publish.pics.isNotEmpty() -> 2
        else -> 1
    })
    if (publish.repostId == null && publish.pics.isNotEmpty()) {
        request.put("pics", JSONArray(publish.pics.map {
            JSONObject().put("img_width", it.width).put("img_height", it.height).put("img_size", it.size).put("img_src", it.src)
        }))
    }
    request.put("attach_card", publish.reserveId?.let { sid ->
        JSONObject().put("common_card", JSONObject().put("type", 14).put("biz_id", sid)
            .put("reserve_source", 0).put("reserve_lottery", 0))
    } ?: JSONObject.NULL)
    request.put("upload_id", "${mid}_${nowSeconds}_$nonce")
    request.put("meta", JSONObject().put("app_meta", JSONObject().put("from", "create.dynamic.web").put("mobi_app", "web")))
    publish.topic?.let {
        request.put("topic", JSONObject().put("id", it.id).put("name", it.name)
            .put("from_source", "dyn.web.list").put("from_topic_id", 0))
    }
    val body = JSONObject().put("dyn_req", request)
    publish.repostId?.let { body.put("web_repost_src", JSONObject().put("dyn_id_str", it)) }
    return body
}

/** Publishes or reposts. Returns the new dynamic's id, or "" when the service did not say. */
internal fun AccountApi.publishDynamic(session: Session, publish: DynPublish,
                                       nowSeconds: Long = System.currentTimeMillis() / 1000): String {
    require(publish.repostId == null || validDynamicId(publish.repostId))
    require(publish.repostId != null || publish.contents.any { it.raw.isNotBlank() } || publish.pics.isNotEmpty())
    require(publish.pics.size <= DYN_PIC_LIMIT && (publish.repostId == null || publish.pics.isEmpty()))
    require(publish.title.length <= DYN_TITLE_LIMIT)
    require(!(publish.privatePub && publish.publishAt != null))
    require(publish.reply == null || publish.reply in 0..2)
    val body = dynPublishBody(publish, session.mid, nowSeconds, Random.nextInt(1000, 10000))
    val data = signedJson("/x/dynamic/feed/create/dyn", session, body, mapOf(
        "platform" to "web",
        "x-bili-device-req-json" to """{"platform": "web", "device": "pc"}""",
        "x-bili-web-req-json" to """{"spm_id": "333.999"}"""))
    return data.str("dyn_id_str").ifEmpty { data.str("dyn_id") }.takeIf(::validDynamicId).orEmpty()
}

// ---- 图片上传 (MsgHttp.uploadBfs) ----

internal fun parseUploadedPicture(data: JSONObject): DynPicture {
    val src = data.str("image_url").https()
    if (src.isEmpty()) throw IOException("服务未返回图片地址")
    return DynPicture(src, data.optInt("image_width"), data.optInt("image_height"), data.optDouble("img_size", 0.0)
        .takeUnless { it.isNaN() } ?: 0.0)
}

/**
 * Uploads one picture: the multipart POST upstream sends to /x/dynamic/feed/draw/upload_bfs (file_up,
 * category=daily, biz, csrf). [biz] is "new_dyn" for a dynamic and "vote" for a vote option. The shared
 * signed-in gateway cannot send multipart, so this posts through [client] with the session's cookie; call it
 * inside `accounts.scoped` so the account is checked before and after. Never retried.
 */
internal fun uploadDynamicPicture(client: OkHttpClient, session: Session, bytes: ByteArray, mime: String,
                                  biz: String = "new_dyn"): DynPicture {
    require(biz == "new_dyn" || biz == "vote")
    require(bytes.isNotEmpty() && bytes.size <= DYN_PIC_MAX_BYTES) { "图片过大或为空" }
    val type = mime.takeIf { it.startsWith("image/") } ?: "image/jpeg"
    val extension = when (type) {
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> "jpg"
    }
    val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("file_up", "image.$extension", bytes.toRequestBody(type.toMediaTypeOrNull()))
        .addFormDataPart("category", "daily")
        .addFormDataPart("biz", biz)
        .addFormDataPart("csrf", session.csrf)
        .build()
    val request = Request.Builder().url("https://api.bilibili.com/x/dynamic/feed/draw/upload_bfs")
        .header("Cookie", session.cookie()).header("Referer", REFERER).header("User-Agent", AGENT)
        .header("Cache-Control", "no-store").post(body).build()
    client.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES).build().newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw AccountFailure("服务返回 HTTP ${response.code}")
        val root = JSONObject(response.body?.string() ?: throw AccountFailure("服务响应为空"))
        when (val code = root.optInt("code", -1)) {
            0 -> Unit
            -101, -111 -> throw Expired()
            else -> throw AccountFailure("图片上传失败（$code）" +
                root.str("message").trim().takeIf { it.isNotEmpty() && it.length <= 40 }?.let { " · $it" }.orEmpty())
        }
        return parseUploadedPicture(root.obj("data"))
    }
}

// ---- @ 用户 (lib/pages/dynamics_mention) ----

internal data class DynMentionUser(val uid: String, val name: String, val face: String = "", val fans: Long = 0)
internal data class DynMentionGroup(val name: String, val users: List<DynMentionUser>)

internal fun parseMentionGroups(data: JSONObject): List<DynMentionGroup> = data.list("groups").mapNotNull { group ->
    val users = group.list("items").mapNotNull { item ->
        val uid = item.str("uid").ifEmpty { item.str("mid") }.takeIf { (it.toLongOrNull() ?: 0L) > 0 }
            ?: return@mapNotNull null
        val name = item.str("name").trim().takeIf { it.isNotEmpty() && ' ' !in it } ?: return@mapNotNull null
        DynMentionUser(uid, name, articleImage(item.str("face")).orEmpty(), item.optLong("fans"))
    }.distinctBy { it.uid }
    if (users.isEmpty()) null else DynMentionGroup(group.str("group_name").trim().ifEmpty { "用户" }, users)
}

internal fun AccountApi.mentionSearch(session: Session, keyword: String): List<DynMentionGroup> {
    val query = linkedMapOf<String, Any>()
    if (keyword.isNotBlank()) query["keyword"] = keyword.trim()
    query["web_location"] = "333.1365"
    return parseMentionGroups(signed("/x/polymer/web-dynamic/v1/mention/search", session, query))
}

// ---- 话题搜索 (lib/pages/dynamics_select_topic) ----

internal data class DynTopicResults(val topics: List<DynamicTopic>, val more: Boolean)

internal fun parseTopicSearch(data: JSONObject): DynTopicResults {
    val topics = data.list("topic_items").mapNotNull { item ->
        val id = item.str("id").toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val name = item.str("name").decodeEntities().trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        DynamicTopic(id, name, item.str("description").decodeEntities().trim(), item.optLong("view"), item.optLong("discuss"))
    }.distinctBy { it.id }
    val info = data.optJSONObject("page_info")
    val more = if (info != null && info.has("has_more")) info.optBoolean("has_more") else topics.size >= 20
    return DynTopicResults(topics, more && topics.isNotEmpty())
}

/** [page] counts from 1. */
internal fun AccountApi.topicSearch(session: Session, keywords: String, page: Int): DynTopicResults {
    require(page >= 1)
    val query = linkedMapOf<String, Any>("keywords" to keywords.trim(), "content" to "")
    if (page == 1) {
        query["page_size"] = 20
        query["page_num"] = 1
    } else query["offset"] = 20 * (page - 1)
    query["web_location"] = "333.1365"
    return parseTopicSearch(signed("/x/topic/pub/search", session, query, host = "https://app.bilibili.com"))
}

// ---- 投票 (lib/pages/dynamics_create_vote): 文字投票 and 图片投票 ----

internal const val DYN_VOTE_TITLE_LIMIT = 32
internal const val DYN_VOTE_DESC_LIMIT = 100
internal const val DYN_VOTE_OPTION_LIMIT = 20
internal const val DYN_VOTE_MAX_OPTIONS = 20

/**
 * [endAt] is epoch milliseconds; [id] is set once the vote exists on the service. A 图片投票 has one uploaded
 * https [images] entry per option (type 1); a 文字投票 has none (type 0).
 */
internal data class DynVoteDraft(
    val title: String, val desc: String, val options: List<String>, val choices: Int, val endAt: Long, val id: Long? = null,
    val images: List<String> = emptyList(), val onlyFansLevel: Int = 0,
) {
    val imageVote get() = images.isNotEmpty()
    val valid get() = title.isNotBlank() && title.length <= DYN_VOTE_TITLE_LIMIT && desc.length <= DYN_VOTE_DESC_LIMIT &&
        options.size in 2..DYN_VOTE_MAX_OPTIONS && options.all { it.isNotBlank() && it.length <= DYN_VOTE_OPTION_LIMIT } &&
        choices in 1..options.size && (images.isEmpty() || (images.size == options.size && images.all { it.startsWith("https://") }))
}

internal fun dynVoteBody(draft: DynVoteDraft, mid: Long, nowMillis: Long): JSONObject {
    val info = JSONObject().put("title", draft.title.trim()).put("desc", draft.desc.trim())
        .put("type", if (draft.imageVote) 1 else 0)
        .put("choice_cnt", draft.choices).put("duration", (draft.endAt - nowMillis) / 1000)
        .put("options", JSONArray(draft.options.mapIndexed { index, option ->
            JSONObject().put("opt_desc", option.trim()).put("img_url", draft.images.getOrNull(index).orEmpty())
        }))
        .put("only_fans_level", draft.onlyFansLevel).put("vote_publisher", mid)
    draft.id?.let { info.put("vote_id", it) }
    return JSONObject().put("vote_info", info)
}

/** Creates the vote, or updates it when [DynVoteDraft.id] is set. Returns the vote id. */
internal fun AccountApi.saveVote(session: Session, draft: DynVoteDraft, nowMillis: Long = System.currentTimeMillis()): Long {
    require(draft.valid)
    require(draft.endAt > nowMillis)
    require(draft.id == null || draft.id > 0)
    val data = signedJson(if (draft.id == null) "/x/vote/create" else "/x/vote/update", session,
        dynVoteBody(draft, session.mid, nowMillis))
    return data.socialId("vote_id").takeIf { it > 0 } ?: draft.id ?: throw IOException("服务未返回投票编号")
}

// ---- 直播预约 (lib/pages/dynamics_create_reserve) ----

internal const val DYN_RESERVE_TITLE_LIMIT = 14

/** [startAt] is epoch seconds; [guard] is 大航海直播 (sub_type 1) instead of 公开直播. */
internal data class DynReserveDraft(val title: String, val startAt: Long, val guard: Boolean = false, val id: Long? = null)

/** Creates the reservation, or updates it when [DynReserveDraft.id] is set. Returns its sid. */
internal fun AccountApi.saveReserve(session: Session, draft: DynReserveDraft): Long {
    val title = draft.title.trim()
    require(title.isNotEmpty() && title.length <= DYN_RESERVE_TITLE_LIMIT && draft.startAt > 0)
    require(draft.id == null || draft.id > 0)
    val form = linkedMapOf<String, Any>("type" to 2, "sub_type" to if (draft.guard) 1 else 0, "from" to 1,
        "title" to title, "live_plan_start_time" to draft.startAt)
    draft.id?.let { form["id"] = it }
    val data = signed(if (draft.id == null) "/x/new-reserve/up/reserve/create" else "/x/new-reserve/up/reserve/update",
        session, form = form)
    return data.socialId("sid").takeIf { it > 0 } ?: draft.id ?: throw IOException("服务未返回预约编号")
}

// ---- 转发 (lib/pages/dynamics_repost) ----

/** The dynamic being reposted and, when it is itself a repost, the "//@作者:原文" chain sent after the new text. */
internal data class DynRepostSource(val post: DynamicPost, val chain: List<DynPart>) {
    val previewText get() = post.text.ifBlank { post.target?.title ?: post.title }.ifBlank { post.notice }
    val previewImage get() = post.pictures.firstOrNull()?.url ?: post.target?.cover.orEmpty()
}

internal fun dynRepostChain(item: JSONObject): List<DynPart> {
    if (item.optJSONObject("orig") == null) return emptyList()
    val modules = item.obj("modules")
    val author = modules.obj("module_author")
    val name = author.str("name")
    val desc = modules.obj("module_dynamic").optJSONObject("desc")
    if (name.isBlank() || desc == null) return emptyList()
    return listOf(DynPart("//", DYN_PART_TEXT), DynPart("@$name", DYN_PART_AT, author.str("mid")), DynPart(":", DYN_PART_TEXT)) +
        desc.list("rich_text_nodes").map { node ->
            val raw = node.str("orig_text").ifEmpty { node.str("text") }
            when (node.str("type")) {
                "RICH_TEXT_NODE_TYPE_EMOJI" -> DynPart(raw, DYN_PART_EMOJI)
                "RICH_TEXT_NODE_TYPE_AT" -> DynPart(raw, DYN_PART_AT, node.str("rid"))
                else -> DynPart(raw, DYN_PART_TEXT)
            }
        }
}

private const val DYN_CREATE_FEATURES = "itemOpusStyle,listOnlyfans,onlyfansQaCard"

internal fun Bili.repostSource(id: String): DynRepostSource {
    require(validDynamicId(id))
    val item = api("/x/polymer/web-dynamic/v1/detail", "timezone_offset" to -480, "id" to id,
        "features" to DYN_CREATE_FEATURES, "gaia_source" to "Athena", "web_location" to "333.1330",
        "x-bili-device-req-json" to """{"platform":"web","device":"pc","spmid":"333.1330"}""")
        .obj("data").optJSONObject("item") ?: throw IOException("服务未返回动态内容")
    val post = parseDynamic(item).let { if (it.id.isEmpty()) it.copy(id = id) else it }
    return DynRepostSource(post, dynRepostChain(item))
}

// ---- routes ----

internal sealed interface DynCreateRoute {
    /** "dynamicCreate", or "dynamicCreate:topic:<id>[:<name>]" to start with a topic. */
    data class Create(val topicId: Long? = null, val topicName: String? = null) : DynCreateRoute
    data class Edit(val id: String) : DynCreateRoute
    /** "dynamicRepost:<dynamicId>". */
    data class Repost(val id: String) : DynCreateRoute
}

internal fun dynCreateRoute(route: String): DynCreateRoute? = when {
    route == "dynamicCreate" -> DynCreateRoute.Create()
    route.startsWith("dynamicCreate:edit:") -> route.removePrefix("dynamicCreate:edit:")
        .takeIf(::validDynamicId)?.let { DynCreateRoute.Edit(it) }
    route.startsWith("dynamicCreate:topic:") -> {
        val rest = route.removePrefix("dynamicCreate:topic:")
        rest.substringBefore(':').toLongOrNull()?.takeIf { it > 0 }?.let { id ->
            DynCreateRoute.Create(id, rest.substringAfter(':', "").trim().ifEmpty { null })
        }
    }
    route.startsWith("dynamicRepost:") -> route.substringAfter(':').takeIf(::validDynamicId)?.let { DynCreateRoute.Repost(it) }
    else -> null
}

// ---- time helpers (device time zone; java.time needs API 26) ----

internal fun dynDayStart(millis: Long): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

internal fun dynAddDays(millis: Long, days: Int): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    add(Calendar.DAY_OF_MONTH, days)
}.timeInMillis

internal fun dynAt(day: Long, hour: Int, minute: Int): Long = Calendar.getInstance().apply {
    timeInMillis = dynDayStart(day)
    set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
}.timeInMillis

internal fun dynHour(millis: Long) = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.HOUR_OF_DAY)
internal fun dynMinute(millis: Long) = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.MINUTE)

internal fun dynTimeText(millis: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(millis))
internal fun dynDayText(millis: Long): String = SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date(millis))

/** 定时发布: at least 6 minutes ahead and within 7 days. Null when [at] is fine. */
internal fun dynTimerProblem(at: Long, now: Long): String? = when {
    at < now + 6 * 60_000L -> "时间设置错误，至少选择6分钟之后"
    at >= dynAddDays(dynDayStart(now), 8) -> "最多选择7天之内"
    else -> null
}

/** 投票截止 and 预约时间: at least 5 minutes ahead and within 90 days. */
internal fun dynDeadlineProblem(at: Long, now: Long): String? = when {
    at < now + 5 * 60_000L -> "至少选择5分钟之后"
    at >= dynAddDays(dynDayStart(now), 91) -> "最多选择90天之内"
    else -> null
}

// Resolve an attached card only on explicit edit. Keeping it on the post requires no separate write.
internal fun AccountApi.attachedVote(session: Session, id: Long): DynVoteDraft {
    val data = signed(POLL_INFO, session, mapOf("vote_id" to id))
    val info = data.obj("vote_info")
    val poll = parsePoll(data, id)
    if (info.socialId("vote_publisher") != session.mid) throw AccountFailure("无法确认投票归属，不能修改")
    val images = poll.options.map { it.image }.takeIf { info.optInt("type") == 1 || it.any(String::isNotEmpty) }.orEmpty()
    val draft = DynVoteDraft(poll.title, poll.description, poll.options.map { it.text }, poll.limit,
        poll.deadline * 1000, id, images, info.optInt("only_fans_level"))
    if (!draft.valid || info.optInt("type") !in 0..1) throw AccountFailure("暂不支持编辑此投票")
    return draft
}

internal fun AccountApi.attachedReserve(session: Session, id: Long): DynReserveDraft {
    val info = signed("/x/new-reserve/up/reserve/info", session, mapOf("from" to 1, "id" to id, "web_location" to "333.1365"))
    val owner = info.socialId("up_mid").takeIf { it > 0 } ?: info.socialId("mid")
    val title = info.str("title")
    val start = info.optLong("live_plan_start_time")
    if (info.socialId("id") != id || (owner > 0 && owner != session.mid) || info.optInt("type", 2) != 2 ||
        info.optInt("sub_type") !in 0..1 || start <= 0 || title.isBlank() || title.length > DYN_RESERVE_TITLE_LIMIT)
        throw AccountFailure("无法编辑此直播预约")
    return DynReserveDraft(title, start, info.optInt("sub_type") == 1, id)
}
