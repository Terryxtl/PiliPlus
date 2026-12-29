package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.io.IOException

/**
 * 动态 (dynamic) detail, its 转发 / 点赞 lists, 话题 pages, the signed-in 动态 feed and space feeds.
 * Ported from upstream lib/http/dynamics.dart (dynamicDetail, topicTop, topicFeed, dynTopicRcmd, followDynamic,
 * thumbDynamic, setTop, rmTop), lib/http/member.dart (memberDynamic) and the web models in
 * lib/models/dynamics/result.dart. The writes (点赞, 置顶) are only called after the user confirms.
 */
internal data class DynamicUser(val name: String, val mid: String, val face: String) {
    /** "user:<mid>" when the mid is a positive number, otherwise null. */
    val route get() = mid.toLongOrNull()?.takeIf { it > 0 }?.let { "user:$it" }
}

/** A tappable span of [DynamicPost.text]: characters [start] until [end] open [route]. */
internal data class DynamicLink(val start: Int, val end: Int, val route: String)

internal data class DynamicPicture(val url: String, val width: Int = 0, val height: Int = 0, val live: String? = null)

/**
 * The thing a dynamic points at: a video, 专栏, live room, 番剧 and so on. [route] is a native route,
 * a bilibili.com https address (opened in the browser) or empty when nothing can be opened.
 */
internal data class DynamicTarget(
    val kind: String, val title: String, val cover: String = "", val info: String = "", val route: String = "",
)

internal data class DynamicTopic(
    val id: Long, val name: String, val description: String = "", val views: Long = 0, val discussions: Long = 0,
)

internal data class DynamicPost(
    val id: String,
    val type: String,
    val author: DynamicUser,
    /** Publish time and action, for example "3小时前 · 投稿了视频". */
    val time: String,
    val title: String,
    /** Rich text flattened to plain text; emotes stay as their [name]. */
    val text: String,
    val links: List<DynamicLink>,
    val pictures: List<DynamicPicture>,
    val target: DynamicTarget?,
    /** A secondary card from module_dynamic.additional (related video, vote, reservation). */
    val extra: DynamicTarget?,
    /** The forwarded dynamic, for DYNAMIC_TYPE_FORWARD. */
    val original: DynamicPost?,
    val forwards: Long,
    val comments: Long,
    val likes: Long,
    /** Comment area: basic.comment_id_str and basic.comment_type, 0 when absent. */
    val commentId: Long,
    val commentType: Int,
    val topic: DynamicTopic?,
    /** Why the content cannot be shown, for example a deleted original, or "". */
    val notice: String = "",
    /** module_stat.like.status: the signed-in reader has liked it (always false for guest reads). */
    val liked: Boolean = false,
    /** Pinned on the author's space (module_tag "置顶" or module_author.is_top). */
    val pinned: Boolean = false,
    val onlyMe: Boolean = false,
    val voteId: Long? = null,
    val editParts: List<DynPart> = emptyList(),
    val reserveId: Long? = null,
    val replyMode: Int = 0,
    val unknownAttachment: Boolean = false,
    val attachments: List<DynamicAttachment> = emptyList(),
) {
    val editable get() = !unknownAttachment && notice.isBlank() && pictures.size <= DYN_PIC_LIMIT &&
        (type == "DYNAMIC_TYPE_WORD" || type == "DYNAMIC_TYPE_DRAW" ||
            (type == "DYNAMIC_TYPE_FORWARD" && original?.id?.let(::validDynamicId) == true))
    val url get() = "https://t.bilibili.com/$id"
    val shareTitle get() = listOf(title, text).firstOrNull(String::isNotBlank)?.lineSequence()?.firstOrNull(String::isNotBlank)?.trim()?.take(40)
        ?: "${author.name}的动态"
}

/** A row of the 转发 or 点赞 list. [route] opens the repost, or the user, or nothing. */
internal data class DynamicPerson(val user: DynamicUser, val text: String, val time: String, val route: String)
internal data class DynamicPeople(val people: List<DynamicPerson>, val next: String?, val total: Long)

internal data class DynamicTopicSort(val value: Int, val name: String)
internal data class DynamicTopicFeed(
    val posts: List<DynamicPost>, val next: String?, val sorts: List<DynamicTopicSort>, val sort: Int,
)

private const val DYNAMIC_FEATURES = "itemOpusStyle,listOnlyfans,onlyfansQaCard"
private val dynamicIdPattern = Regex("""[1-9]\d{0,19}""")

internal fun validDynamicId(id: String) = dynamicIdPattern.matches(id)

private val dynamicAddress = Regex(
    """https://(?:t\.bilibili\.com/|(?:www|m)\.bilibili\.com/opus/|m\.bilibili\.com/dynamic/)([1-9]\d{0,19})/?(?:[?#].*)?""")
private val topicAddress = Regex(
    """https://(?:www|m)\.bilibili\.com/(?:topic-detail|v/topic/detail)/?\?(?:[^#]*&)?topic_id=([1-9]\d{0,17})(?:[&#].*)?""")
private val avAddress = Regex("""https://(?:www|m)\.bilibili\.com/video/av([1-9]\d{0,15})/?(?:[?#].*)?""", RegexOption.IGNORE_CASE)

/** Maps t.bilibili.com, opus and m.bilibili.com/dynamic addresses to "dynamic:<id>". */
internal fun dynamicRoute(input: String): String? =
    dynamicAddress.matchEntire(input.trim())?.groupValues?.get(1)?.let { "dynamic:$it" }

/** Maps topic-detail addresses to "topic:<id>". */
internal fun topicRoute(input: String): String? =
    topicAddress.matchEntire(input.trim())?.groupValues?.get(1)?.toLongOrNull()?.let { "topic:$it" }

// Ported from upstream lib/utils/id_utils.dart (av2bv).
private const val BV_TABLE = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
private const val BV_MAX_AID = 1L shl 51

internal fun dynamicAvToBv(aid: Long): String? {
    if (aid <= 0 || aid >= BV_MAX_AID) return null
    val chars = "BV1000000000".toCharArray()
    var index = chars.lastIndex
    var rest = (BV_MAX_AID or aid) xor 23442827791579L
    while (rest > 0 && index >= 0) {
        chars[index--] = BV_TABLE[(rest % 58).toInt()]
        rest /= 58
    }
    chars[3] = chars[9].also { chars[9] = chars[3] }
    chars[4] = chars[7].also { chars[7] = chars[4] }
    return String(chars)
}

/**
 * A native route for a jump address found in a dynamic, the address itself when it is an https
 * bilibili.com page, or "" for anything else.
 */
internal fun dynamicLink(raw: String): String {
    val url = raw.trim().https()
    if (url.isEmpty() || ' ' in url) return ""
    dynamicRoute(url)?.let { return it }
    topicRoute(url)?.let { return it }
    articleRoute(url)?.let { return it }
    contentRoute(url)?.let { return it }
    avAddress.matchEntire(url)?.groupValues?.get(1)?.toLongOrNull()?.let(::dynamicAvToBv)?.let { return it }
    val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase() ?: return ""
    return if (host.endsWith(".bilibili.com")) url else ""
}

// Read string ids as text first: org.json on Android parses numeric strings through a double.
private fun JSONObject.idOf(key: String) = (str(key).toLongOrNull() ?: optLong(key)).takeIf { it > 0 }

private fun JSONObject.asDynamicUser() = DynamicUser(str("name").ifBlank { str("uname") }, str("mid"),
    articleImage(str("face")).orEmpty())

// ---- rich text (lib/pages/dynamics/widgets/rich_node_panel.dart) ----

internal data class DynamicRichText(val text: String, val links: List<DynamicLink>)

internal fun dynamicRichText(nodes: List<JSONObject>, fallback: String, postId: String = ""): DynamicRichText {
    if (nodes.isEmpty()) return DynamicRichText(fallback.trimEnd(), emptyList())
    val out = StringBuilder()
    val links = mutableListOf<DynamicLink>()
    for (node in nodes) {
        val type = node.str("type")
        val original = node.str("orig_text")
        val text = node.str("text")
        val shown = when (type) {
            "RICH_TEXT_NODE_TYPE_TEXT" -> original.ifEmpty { text }
            "RICH_TEXT_NODE_TYPE_VOTE" -> "投票：" + text.ifEmpty { original }
            else -> text.ifEmpty { original }
        }
        if (shown.isEmpty()) continue
        val rid = node.str("rid")
        val jump = node.str("jump_url")
        val route = when (type) {
            "RICH_TEXT_NODE_TYPE_TEXT", "RICH_TEXT_NODE_TYPE_EMOJI" -> null
            "RICH_TEXT_NODE_TYPE_AT" -> rid.toLongOrNull()?.takeIf { it > 0 }?.let { "user:$it" }
            "RICH_TEXT_NODE_TYPE_BV" -> videoId(rid) ?: dynamicLink(jump)
            "RICH_TEXT_NODE_TYPE_CV" -> rid.toLongOrNull()?.takeIf { it > 0 }?.let { "article:$it" } ?: dynamicLink(jump)
            "RICH_TEXT_NODE_TYPE_OGV_SEASON" -> rid.toLongOrNull()?.takeIf { it > 0 }?.let { "ss:$it" } ?: dynamicLink(jump)
            "RICH_TEXT_NODE_TYPE_OGV_EP" -> rid.toLongOrNull()?.takeIf { it > 0 }?.let { "ep:$it" } ?: dynamicLink(jump)
            "RICH_TEXT_NODE_TYPE_TOPIC" -> topicRoute(jump.https()) ?: shown.removeSurrounding("#")
                .trim().takeIf { it.isNotEmpty() && it.length <= 100 }?.let(::searchRoute)
            "RICH_TEXT_NODE_TYPE_LOTTERY" -> postId.takeIf(::validDynamicId)
                ?.let { "https://www.bilibili.com/h5/lottery/result?business_id=$it" }
            "RICH_TEXT_NODE_TYPE_GOODS" -> cardRoute(jump)
            "RICH_TEXT_NODE_TYPE_VIEW_PICTURE" -> rid.takeIf { validDynamicId(it) && node.list("pics").isEmpty() }
                ?.let { "dynamicPictures:$it" }
            "RICH_TEXT_NODE_TYPE_WEB" -> dynamicLink(jump.ifEmpty { original })
            "RICH_TEXT_NODE_TYPE_VOTE" -> null
            else -> dynamicLink(jump)
        }.orEmpty()
        val start = out.length
        out.append(shown)
        if (route.isNotEmpty()) links += DynamicLink(start, out.length, route)
    }
    val text = out.toString().trimEnd()
    return DynamicRichText(text, links.mapNotNull { link ->
        if (link.start >= text.length) null else link.copy(end = minOf(link.end, text.length))
    })
}

// ---- items (lib/models/dynamics/result.dart) ----

private fun picturesOf(list: List<JSONObject>, key: String) = list.mapNotNull { pic ->
    articleImage(pic.str(key).ifEmpty { pic.str("url").ifEmpty { pic.str("src") } })
        ?.let { DynamicPicture(it, pic.optInt("width"), pic.optInt("height"), pictureSource(pic.str("live_url"), true)) }
}

internal const val DYNAMIC_PICTURES = "/x/polymer/web-dynamic/v1/detail/pic"

internal suspend fun PiliApp.dynamicPictures(active: Active?, id: String): List<DynamicPicture> {
    require(validDynamicId(id))
    val query = mapOf("id" to id, "web_location" to "333.1368")
    val response = if (active == null) api.guest { api(DYNAMIC_PICTURES, *query.toList().toTypedArray()) }
        else socialRead(active) { signedRoot(DYNAMIC_PICTURES, it, query) }
    return picturesOf(response.list("data"), "src").distinctBy { it.url }
        .ifEmpty { throw AccountFailure("没有可查看的图片") }
}

private fun cover(raw: String) = articleImage(raw).orEmpty()

private fun liveTarget(info: JSONObject): DynamicTarget? {
    val room = info.idOf("room_id") ?: return null
    return DynamicTarget("直播", info.str("title").decodeEntities().ifBlank { "直播间 $room" }, cover(info.str("cover")),
        listOf(info.str("area_name"), info.obj("watched_show").str("text_large")).filter(String::isNotBlank).joinToString(" · "),
        "live:$room")
}

private fun liveContent(raw: String): JSONObject = runCatching { JSONObject(raw) }.getOrNull()?.obj("live_play_info") ?: JSONObject()

private fun majorTarget(type: String, major: JSONObject, basic: JSONObject): DynamicTarget? {
    major.optJSONObject("archive")?.let { archive ->
        val pgc = if (archive.optInt("type") == 2) dynamicLink(archive.str("jump_url"))
            .takeIf { it.startsWith("ss:") || it.startsWith("ep:") } else null
        val route = pgc ?: videoId(archive.str("bvid")) ?: archive.idOf("aid")?.let(::dynamicAvToBv)
            ?: dynamicLink(archive.str("jump_url"))
        val play = archive.obj("stat").str("play")
        return DynamicTarget(archive.obj("badge").str("text").takeUnless { it.isBlank() || it == "投稿视频" } ?: "视频",
            archive.str("title").decodeEntities().ifBlank { "视频" }, cover(archive.str("cover")),
            listOf(archive.str("duration_text"), if (play.isBlank()) "" else "${play}播放")
                .filter(String::isNotBlank).joinToString(" · "), route)
    }
    major.optJSONObject("ugc_season")?.let { season ->
        val route = season.idOf("aid")?.let(::dynamicAvToBv) ?: dynamicLink(season.str("jump_url"))
        return DynamicTarget("合集", season.str("title").decodeEntities().ifBlank { "合集" }, cover(season.str("cover")),
            season.str("duration_text"), route)
    }
    major.optJSONObject("pgc")?.let { pgc ->
        val route = pgc.idOf("epid")?.let { "ep:$it" } ?: pgc.idOf("season_id")?.let { "ss:$it" }
            ?: dynamicLink(pgc.str("jump_url"))
        return DynamicTarget(pgc.obj("badge").str("text").ifBlank { "番剧" }, pgc.str("title").decodeEntities().ifBlank { "剧集" },
            cover(pgc.str("cover")), pgc.obj("stat").str("play").let { if (it.isBlank()) "" else "${it}播放" }, route)
    }
    major.optJSONObject("article")?.let { article ->
        val id = article.idOf("id")
        return DynamicTarget("专栏", article.str("title").decodeEntities().ifBlank { "专栏" },
            cover(article.optJSONArray("covers")?.optString(0).orEmpty()), article.str("label"),
            id?.let { "article:$it" } ?: dynamicLink(article.str("jump_url")))
    }
    major.optJSONObject("live")?.let { live ->
        val room = live.idOf("id")
        return DynamicTarget(live.obj("badge").str("text").ifBlank { "直播" }, live.str("title").decodeEntities().ifBlank { "直播" },
            cover(live.str("cover")), listOf(live.str("desc_first"), live.str("desc_second")).filter(String::isNotBlank)
                .joinToString(" · "), room?.let { "live:$it" } ?: dynamicLink(live.str("jump_url")))
    }
    major.optJSONObject("live_rcmd")?.let { rcmd -> liveTarget(liveContent(rcmd.str("content")))?.let { return it } }
    major.optJSONObject("subscription_new")?.let { sub ->
        liveTarget(liveContent(sub.obj("live_rcmd").str("content")))?.let { return it }
    }
    major.optJSONObject("courses")?.let { course ->
        return DynamicTarget("课程", course.str("title").decodeEntities().ifBlank { "课程" }, cover(course.str("cover")),
            course.str("sub_title"), dynamicLink(course.str("jump_url")))
    }
    major.optJSONObject("medialist")?.let { list ->
        return DynamicTarget("收藏夹", list.str("title").decodeEntities().ifBlank { "收藏夹" }, cover(list.str("cover")),
            list.str("sub_title"), dynamicLink(list.str("jump_url")))
    }
    major.optJSONObject("music")?.let { music ->
        return DynamicTarget("音频", music.str("title").decodeEntities().ifBlank { "音频" }, cover(music.str("cover")),
            music.str("label"), dynamicLink(music.str("jump_url")))
    }
    (major.optJSONObject("common") ?: major.optJSONObject("upower_common"))?.let { common ->
        val title = common.str("title").decodeEntities()
        if (title.isNotBlank()) return DynamicTarget(common.obj("badge").str("text").ifBlank { "链接" }, title,
            cover(common.str("cover")), common.str("desc"), dynamicLink(common.str("jump_url")))
    }
    if (type == "DYNAMIC_TYPE_ARTICLE") {
        // With itemOpusStyle an article arrives as an opus; basic.rid_str is its cvid.
        val opus = major.obj("opus")
        val route = basic.idOf("rid_str")?.let { "article:$it" } ?: dynamicLink(opus.str("jump_url"))
        return DynamicTarget("专栏", opus.str("title").decodeEntities().ifBlank { "阅读专栏" },
            cover(opus.list("pics").firstOrNull()?.str("url").orEmpty()), "", route)
    }
    return null
}

private fun additionalTarget(additional: JSONObject): DynamicTarget? {
    additional.optJSONObject("ugc")?.let { ugc ->
        val title = ugc.str("title").decodeEntities()
        if (title.isNotBlank()) return DynamicTarget("视频", title, cover(ugc.str("cover")), ugc.str("desc_second"),
            dynamicLink(ugc.str("jump_url")))
    }
    additional.optJSONObject("reserve")?.let { reserve ->
        val title = reserve.str("title").decodeEntities()
        if (title.isNotBlank()) return DynamicTarget("预约", title, "",
            listOf(reserve.obj("desc1").str("text"), reserve.obj("desc2").str("text")).filter(String::isNotBlank)
                .joinToString(" · "), dynamicLink(reserve.str("jump_url")))
    }
    additional.optJSONObject("vote")?.let { vote ->
        val title = vote.str("title").ifBlank { vote.str("desc") }.decodeEntities()
        val joined = vote.optLong("join_num")
        if (title.isNotBlank()) return DynamicTarget("投票", title, "", if (joined > 0) "${countText(joined)}人参与" else "")
    }
    return null
}

/** Parses one web dynamic item (data.item of the detail API, or a feed item). */
internal fun parseDynamic(item: JSONObject, nested: Boolean = false): DynamicPost {
    val type = item.str("type")
    val modules = item.obj("modules")
    val author = modules.obj("module_author")
    val dynamic = modules.obj("module_dynamic")
    val major = dynamic.obj("major")
    val opus = major.obj("opus")
    val basic = item.obj("basic")
    val stat = modules.obj("module_stat")
    val desc = dynamic.obj("desc")
    val summary = opus.obj("summary")
    val nodes = desc.list("rich_text_nodes")
    var rich = dynamicRichText(nodes, desc.str("text"), item.str("id_str"))
    if (rich.text.isBlank()) rich = dynamicRichText(summary.list("rich_text_nodes"), summary.str("text"), item.str("id_str"))
    val pictures = (picturesOf(opus.list("pics"), "url") + picturesOf(major.obj("draw").list("items"), "src") +
        (nodes + summary.list("rich_text_nodes")).filter { it.str("type") == "RICH_TEXT_NODE_TYPE_VIEW_PICTURE" }
            .flatMap { picturesOf(it.list("pics"), "src") }).distinctBy { it.url }
    val target = majorTarget(type, major, basic)
    val notice = listOf(major.obj("none").str("tips"), major.obj("blocked").str("hint_message"),
        major.obj("blocked").str("title"), item.obj("fallback").let { if (it.length() > 0) "该内容暂不支持显示" else "" })
        .firstOrNull(String::isNotBlank).orEmpty()
    val topic = dynamic.optJSONObject("topic")?.let { t ->
        val id = t.idOf("id") ?: return@let null
        DynamicTopic(id, t.str("name").ifBlank { "话题 $id" })
    }
    val time = listOf(author.str("pub_time"), author.str("pub_action")).filter(String::isNotBlank).joinToString(" · ")
    val additional = dynamic.obj("additional")
    val editableNodes = nodes.ifEmpty { summary.list("rich_text_nodes") }
    val parts = editableNodes.map { node ->
        val raw = node.str("orig_text").ifEmpty { node.str("text") }
        when (node.str("type")) {
            "RICH_TEXT_NODE_TYPE_AT" -> DynPart(raw, DYN_PART_AT, node.str("rid"))
            "RICH_TEXT_NODE_TYPE_VOTE" -> DynPart(raw, DYN_PART_VOTE, node.str("rid"))
            "RICH_TEXT_NODE_TYPE_EMOJI" -> DynPart(raw, DYN_PART_EMOJI)
            else -> DynPart(raw, DYN_PART_TEXT)
        }
    }
    return DynamicPost(
        id = item.str("id_str").ifEmpty { item.str("id") }.takeIf(::validDynamicId).orEmpty(),
        type = type,
        author = author.asDynamicUser(),
        time = time,
        // An article's title belongs on its card.
        title = if (type == "DYNAMIC_TYPE_ARTICLE") "" else opus.str("title").decodeEntities().trim(),
        text = rich.text,
        links = rich.links,
        pictures = pictures,
        target = target,
        extra = additionalTarget(additional).takeIf { notice.isBlank() },
        attachments = if (notice.isBlank()) dynamicAttachments(additional) else emptyList(),
        original = if (nested) null else item.optJSONObject("orig")?.let { parseDynamic(it, true) },
        forwards = stat.obj("forward").optLong("count"),
        comments = stat.obj("comment").optLong("count"),
        likes = stat.obj("like").optLong("count"),
        commentId = basic.idOf("comment_id_str") ?: 0L,
        commentType = basic.optInt("comment_type"),
        topic = topic,
        notice = notice,
        liked = stat.obj("like").optBoolean("status"),
        onlyMe = author.obj("icon_badge").str("text").contains("仅自己") || basic.optInt("private_pub") == 1,
        voteId = additional.obj("vote").idOf("vote_id") ?: parts.firstOrNull { it.type == DYN_PART_VOTE }
            ?.biz?.toLongOrNull()?.takeIf { it > 0 },
        editParts = parts,
        reserveId = additional.obj("reserve").idOf("rid"),
        unknownAttachment = additional.length() > 0 && (
            additional.str("type") !in setOf("", "ADDITIONAL_TYPE_VOTE", "ADDITIONAL_TYPE_RESERVE") ||
                additional.keys().asSequence().any { it !in setOf("type", "vote", "reserve") && !additional.isNull(it) } ||
                (additional.obj("vote").idOf("vote_id") == null && additional.obj("reserve").idOf("rid") == null)),
        replyMode = when {
            basic.optInt("close_comment") == 1 || stat.obj("comment").optBoolean("forbidden") -> 1
            basic.optInt("up_choose_comment") == 1 -> 2
            else -> 0
        },
        pinned = author.optBoolean("is_top") || modules.obj("module_tag").str("text") == "置顶",
    )
}

internal fun Bili.dynamic(id: String): DynamicPost {
    require(validDynamicId(id))
    val item = api("/x/polymer/web-dynamic/v1/detail", "timezone_offset" to -480, "id" to id,
        "features" to DYNAMIC_FEATURES, "gaia_source" to "Athena", "web_location" to "333.1330",
        "x-bili-device-req-json" to """{"platform":"web","device":"pc","spmid":"333.1330"}""")
        .obj("data").optJSONObject("item") ?: throw IOException("服务未返回动态内容")
    val post = parseDynamic(item)
    return if (post.id.isEmpty()) post.copy(id = id) else post
}

// ---- 转发 and 点赞 lists (web detail/forward and detail/reaction) ----

internal fun parseReposts(data: JSONObject, offset: String): DynamicPeople {
    val people = data.list("items").mapNotNull { item ->
        // Usually {user, desc, pub_time, id_str}; also accept a full dynamic item.
        val modules = item.optJSONObject("modules")
        val user = (item.optJSONObject("user") ?: modules?.obj("module_author") ?: return@mapNotNull null).asDynamicUser()
        val desc = item.optJSONObject("desc") ?: modules?.obj("module_dynamic")?.obj("desc") ?: JSONObject()
        val text = dynamicRichText(desc.list("rich_text_nodes"), desc.str("text")).text
        val id = item.str("id_str").takeIf(::validDynamicId)
        val time = item.str("pub_time").ifEmpty { modules?.obj("module_author")?.str("pub_time").orEmpty() }
        if (user.name.isBlank() && text.isBlank()) return@mapNotNull null
        DynamicPerson(user, text, time, id?.let { "dynamic:$it" } ?: user.route.orEmpty())
    }
    return DynamicPeople(people, data.str("offset").takeIf { data.optBoolean("has_more") && it.isNotEmpty() && it != offset },
        data.optLong("total"))
}

internal fun parseLikes(data: JSONObject, offset: String): DynamicPeople {
    val people = data.list("items").mapNotNull { item ->
        val user = (item.optJSONObject("user") ?: item).asDynamicUser()
        if (user.name.isBlank()) return@mapNotNull null
        DynamicPerson(user, item.str("desc"), item.str("action"), user.route.orEmpty())
    }
    return DynamicPeople(people, data.str("offset").takeIf { data.optBoolean("has_more") && it.isNotEmpty() && it != offset },
        data.optLong("total"))
}

internal fun Bili.repostList(id: String, offset: String = ""): DynamicPeople {
    require(validDynamicId(id))
    return parseReposts(api("/x/polymer/web-dynamic/v1/detail/forward", "id" to id, "offset" to offset).obj("data"), offset)
}

/** 点赞 list. The web endpoint pages by an offset cursor; [offset] is "" for the first page. */
internal fun Bili.likeList(id: String, offset: String = ""): DynamicPeople {
    require(validDynamicId(id))
    return parseLikes(api("/x/polymer/web-dynamic/v1/detail/reaction", "id" to id, "offset" to offset).obj("data"), offset)
}

// ---- 话题 (lib/pages/dynamics_topic, lib/pages/dynamics_topic_rcmd) ----

private fun JSONObject.topicItem(fallback: Long = 0): DynamicTopic? {
    val id = idOf("id") ?: fallback.takeIf { it > 0 } ?: return null
    return DynamicTopic(id, str("name").decodeEntities().trim().ifBlank { "话题 $id" },
        str("description").decodeEntities().trim(), optLong("view"), optLong("discuss"))
}

internal fun Bili.topicHeader(id: Long): DynamicTopic {
    require(id > 0)
    val data = api("https://app.bilibili.com/x/topic/web/details/top", "topic_id" to id, "source" to "Web").obj("data")
    return data.obj("top_details").obj("topic_item").topicItem(id) ?: throw IOException("服务未返回话题")
}

internal fun parseTopicFeed(list: JSONObject, sort: Int, offset: String): DynamicTopicFeed {
    val posts = list.list("items").mapNotNull { it.optJSONObject("dynamic_card_item")?.let(::parseDynamic) }
        .filter { it.id.isNotEmpty() }.distinctBy { it.id }
    val conf = list.obj("topic_sort_by_conf")
    val sorts = conf.list("all_sort_by").mapNotNull { option ->
        val name = option.str("sort_name")
        if (name.isBlank() || !option.has("sort_by")) null else DynamicTopicSort(option.optInt("sort_by"), name)
    }.distinctBy { it.value }
    return DynamicTopicFeed(posts, list.str("offset").takeIf { list.optBoolean("has_more") && it.isNotEmpty() && it != offset },
        sorts, conf.optInt("show_sort_by", sort))
}

/** A page of a topic's dynamics. [sort] 0 lets the service choose; [offset] is "" for the first page. */
internal fun Bili.topic(id: Long, sort: Int, offset: String = ""): DynamicTopicFeed {
    require(id > 0)
    val list = api("/x/polymer/web-dynamic/v1/feed/topic", "topic_id" to id, "sort_by" to sort, "offset" to offset,
        "page_size" to 20, "source" to "Web", "features" to DYNAMIC_FEATURES).obj("data").obj("topic_card_list")
    return parseTopicFeed(list, sort, offset)
}

internal fun Bili.topicRecommend(): List<DynamicTopic> =
    api("/x/topic/web/dynamic/rcmd", "source" to "Web", "page_size" to 25, "web_location" to "333.1365")
        .obj("data").list("topic_items").mapNotNull { it.topicItem() }.distinctBy { it.id }

// ---- feeds: the signed-in 动态 timeline and a user's space (lib/pages/dynamics_tab, lib/pages/member_dynamics) ----

/** One page of a dynamic feed; [next] is the offset for the following page, or null at the end. */
internal data class DynamicFeedPage(val posts: List<DynamicPost>, val next: String?)

/** Timeline categories, as upstream DynamicsTabType (全部, 投稿, 番剧, 专栏). */
internal val DYNAMIC_FEED_TYPES = listOf("all", "video", "pgc", "article")

internal fun parseDynamicFeed(data: JSONObject, offset: String, blocked: (JSONObject) -> Boolean = { false }): DynamicFeedPage {
    val posts = data.list("items").filterNot(blocked).map { parseDynamic(it) }.filter { it.id.isNotEmpty() }.distinctBy { it.id }
    val next = data.str("offset")
    return DynamicFeedPage(posts, next.takeIf {
        data.optBoolean("has_more") && it.isNotEmpty() && it != offset && it != "-1"
    })
}

/** A page of the 动态 timeline; [type] is one of [DYNAMIC_FEED_TYPES], [offset] "" for the first page. */
internal fun AccountApi.dynamicTimeline(
    session: Session, type: String, offset: String, blocked: (JSONObject) -> Boolean = { false },
): DynamicFeedPage {
    require(type in DYNAMIC_FEED_TYPES)
    val data = signed("/x/polymer/web-dynamic/v1/feed/all", session, mapOf("type" to type,
        "timezone_offset" to -480, "offset" to offset, "features" to DYNAMIC_FEATURES))
    return parseDynamicFeed(data, offset, blocked)
}

private fun spaceFeedQuery(mid: Long, offset: String): Map<String, Any> = linkedMapOf(
    "offset" to offset, "host_mid" to mid, "timezone_offset" to "-480", "features" to DYNAMIC_FEATURES,
    "platform" to "web", "web_location" to "333.1387",
    "x-bili-device-req-json" to """{"platform":"web","device":"pc","spmid":"333.1387"}""")

/** A page of a user's 空间动态, pinned item first as the service returns it. */
internal fun Bili.spaceDynamics(mid: Long, offset: String): DynamicFeedPage {
    require(mid > 0)
    val query = spaceFeedQuery(mid, offset)
    return parseDynamicFeed(api("/x/polymer/web-dynamic/v1/feed/space", *query.toList().toTypedArray()).obj("data"), offset)
}

/** The same page read with the account, so 点赞 states are known. */
internal fun AccountApi.spaceDynamics(session: Session, mid: Long, offset: String): DynamicFeedPage {
    require(mid > 0)
    return parseDynamicFeed(signed("/x/polymer/web-dynamic/v1/feed/space", session, spaceFeedQuery(mid, offset)), offset)
}

/** The detail read with the account, so the reader's 点赞 state is known. */
internal fun AccountApi.dynamicDetail(session: Session, id: String): DynamicPost {
    require(validDynamicId(id))
    val item = signed("/x/polymer/web-dynamic/v1/detail", session, mapOf("timezone_offset" to -480, "id" to id,
        "features" to DYNAMIC_FEATURES, "gaia_source" to "Athena", "web_location" to "333.1330",
        "x-bili-device-req-json" to """{"platform":"web","device":"pc","spmid":"333.1330"}"""))
        .optJSONObject("item") ?: throw IOException("服务未返回动态内容")
    val post = parseDynamic(item)
    return if (post.id.isEmpty()) post.copy(id = id) else post
}

// ---- writes (only after the user confirms) ----

/** 点赞 ([like] true) or 取消点赞, as upstream thumbDynamic: a JSON POST with csrf in the query. */
internal fun AccountApi.likeDynamic(session: Session, id: String, like: Boolean) {
    require(validDynamicId(id))
    signedJson("/x/dynamic/feed/dyn/thumb", session, JSONObject().put("dyn_id_str", id)
        .put("up", if (like) 1 else 2).put("spmid", "333.1365.0.0"))
}

/** 置顶 ([top] true) or 取消置顶 one of the user's own dynamics on their space, as upstream setTop / rmTop. */
internal fun AccountApi.pinDynamic(session: Session, id: String, top: Boolean) {
    require(validDynamicId(id))
    signedJson(if (top) "/x/dynamic/feed/space/set_top" else "/x/dynamic/feed/space/rm_top", session,
        JSONObject().put("dyn_str", id))
}

/** A post after a confirmed 点赞 change: the new state and the count moved by one. */
internal fun DynamicPost.withLike(like: Boolean): DynamicPost =
    if (like == liked) this else copy(liked = like, likes = (likes + if (like) 1 else -1).coerceAtLeast(0))
