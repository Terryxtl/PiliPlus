package com.example.piliplus.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Relations (H1): fans, followings of other users, 共同关注, "我关注的人也关注了TA", blacklist and
// follow groups. Endpoints and parameters follow upstream lib/http/fan.dart, black.dart, follow.dart,
// member.dart (tags) and user.dart (followedUp, sameFollowing). None of these paths need WBI signing.

/** One user row in a relation list. [info] is a secondary line such as the blacklist time. */
data class RelationUser(val mid: Long, val name: String, val face: String = "", val sign: String = "", val info: String = "") {
    val route get() = "user:$mid"
}

/** One page of a relation list; [total] is -1 when the service did not say. */
data class RelationPage(val users: List<RelationUser>, val total: Int, val more: Boolean)

/** A follow group (关注分组). Ids 0 (默认分组), -10 (特别关注) and -2 are built in. */
data class FollowTag(val id: Long, val name: String, val count: Int = 0, val tip: String = "") {
    val custom get() = isCustomFollowTag(id)
}

/** The signed-in user's relation to [mid]: attribute 0 none, 1 悄悄关注, 2 关注, 6 互相关注, 128 拉黑. */
data class RelationState(val attribute: Int, val special: Boolean, val tags: Set<Long>) {
    val following get() = attribute in listOf(1, 2, 6)
}

internal const val RELATION_PAGE_SIZE = 20
internal const val BLACKLIST_PAGE_SIZE = 50
internal const val FOLLOW_TAG_NAME_LIMIT = 16
private const val WEB_DEVICE = """{"platform":"web","device":"pc","spmid":"333.1387"}"""
private const val SPACE_DEVICE = """{"platform":"web","device":"pc","spmid":"333.789"}"""

// Upstream BiliUtils.isCustomFollowTag.
fun isCustomFollowTag(id: Long) = id != 0L && id != -10L && id != -2L

private fun validUser(mid: Long) = require(mid > 0) { "无效的用户" }

internal fun JSONObject.relationUser(info: String = ""): RelationUser? {
    val mid = optLong("mid")
    if (mid <= 0) return null
    val name = str("uname").ifBlank { str("name") }.ifBlank { "UID $mid" }
    return RelationUser(mid, name, str("face").https(), str("sign").trim().take(120), info)
}

private fun more(page: Int, size: Int, count: Int, total: Int) =
    count > 0 && (if (total >= 0) page * size < total else count >= size)

/** `data` of /x/relation/followings, /fans, /followings/followed_upper and /same/followings. */
internal fun parseRelationPage(data: JSONObject, page: Int, size: Int = RELATION_PAGE_SIZE): RelationPage {
    val raw = data.list("list")
    val total = if (data.has("total")) data.optInt("total", -1) else -1
    return RelationPage(raw.mapNotNull { it.relationUser() }.distinctBy { it.mid }, total, more(page, size, raw.size, total))
}

/** `data` of /x/relation/tag, which is a bare array of users. */
internal fun parseTagMembers(data: JSONArray?, page: Int, size: Int = RELATION_PAGE_SIZE): RelationPage {
    val raw = data.objects()
    return RelationPage(raw.mapNotNull { it.relationUser() }.distinctBy { it.mid }, -1, more(page, size, raw.size, -1))
}

private fun blackTime(seconds: Long): String = if (seconds <= 0) "" else
    "添加时间：" + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(seconds * 1000))

/** `data` of /x/relation/blacks. */
internal fun parseBlacklist(data: JSONObject, page: Int, size: Int = BLACKLIST_PAGE_SIZE): RelationPage {
    val raw = data.list("list")
    val total = if (data.has("total")) data.optInt("total", -1) else -1
    val users = raw.mapNotNull { it.relationUser(blackTime(it.optLong("mtime"))) }.distinctBy { it.mid }
    return RelationPage(users, total, more(page, size, raw.size, total))
}

/** `data` of /x/relation/tags. Entries without a tagid are dropped (0 is a real id, the default group). */
internal fun parseFollowTags(data: JSONArray?): List<FollowTag> = data.objects().mapNotNull {
    if (!it.has("tagid") || it.isNull("tagid")) return@mapNotNull null
    val id = it.optLong("tagid", Long.MIN_VALUE).takeIf { id -> id != Long.MIN_VALUE } ?: return@mapNotNull null
    FollowTag(id, it.str("name").ifBlank { if (id == 0L) "默认分组" else "未命名分组" }, it.optInt("count"), it.str("tip"))
}.distinctBy { it.id }

/** `data` of /x/relation. */
internal fun parseRelationState(data: JSONObject): RelationState {
    val tags = data.optJSONArray("tag")
    val ids = (0 until (tags?.length() ?: 0)).mapNotNull { i -> tags?.optLong(i, Long.MIN_VALUE)?.takeIf { it != Long.MIN_VALUE } }
    return RelationState(data.optInt("attribute"), data.optInt("special") == 1, ids.toSet())
}

private fun validTagName(name: String): String {
    val value = name.trim()
    require(value.isNotEmpty() && value.length <= FOLLOW_TAG_NAME_LIMIT) { "分组名称需为 1–$FOLLOW_TAG_NAME_LIMIT 个字" }
    return value
}

// ---- Guest (public) reads ----

internal fun Bili.relationFollowings(mid: Long, page: Int): RelationPage {
    validUser(mid)
    val data = api("/x/relation/followings", "vmid" to mid, "pn" to page, "ps" to RELATION_PAGE_SIZE,
        "order" to "desc", "order_type" to "").obj("data")
    return parseRelationPage(data, page)
}

internal fun Bili.relationFans(mid: Long, page: Int): RelationPage {
    validUser(mid)
    val data = api("/x/relation/fans", "vmid" to mid, "pn" to page, "ps" to RELATION_PAGE_SIZE,
        "order" to "desc", "order_type" to "attention").obj("data")
    return parseRelationPage(data, page)
}

// ---- Signed-in reads ----

internal fun AccountApi.relationFollowings(session: Session, mid: Long, page: Int, frequent: Boolean = false): RelationPage {
    validUser(mid)
    val data = signed("/x/relation/followings", session, mapOf("vmid" to mid, "pn" to page,
        "ps" to RELATION_PAGE_SIZE, "order" to "desc", "order_type" to if (frequent) "attention" else ""))
    return parseRelationPage(data, page)
}

internal fun AccountApi.relationFans(session: Session, mid: Long, page: Int): RelationPage {
    validUser(mid)
    val data = signed("/x/relation/fans", session, mapOf("vmid" to mid, "pn" to page,
        "ps" to RELATION_PAGE_SIZE, "order" to "desc", "order_type" to "attention"))
    return parseRelationPage(data, page)
}

/** 共同关注: users both the signed-in user and [mid] follow. */
internal fun AccountApi.followSame(session: Session, mid: Long, page: Int): RelationPage {
    validUser(mid)
    val data = signed("/x/relation/same/followings", session, mapOf("csrf" to session.csrf, "pn" to page,
        "vmid" to mid, "web_location" to "333.789", "x-bili-device-req-json" to SPACE_DEVICE))
    return parseRelationPage(data, page)
}

/** 我关注的人中也关注了 [mid] 的人. */
internal fun AccountApi.followedUpper(session: Session, mid: Long, page: Int): RelationPage {
    validUser(mid)
    val data = signed("/x/relation/followings/followed_upper", session, mapOf("csrf" to session.csrf, "pn" to page,
        "vmid" to mid, "web_location" to "333.789", "x-bili-device-req-json" to SPACE_DEVICE))
    return parseRelationPage(data, page)
}

internal fun AccountApi.relationBlacklist(session: Session, page: Int): RelationPage {
    val data = signed("/x/relation/blacks", session, mapOf("pn" to page, "ps" to BLACKLIST_PAGE_SIZE,
        "re_version" to 0, "jsonp" to "jsonp", "csrf" to session.csrf))
    return parseBlacklist(data, page)
}

internal fun AccountApi.followTags(session: Session): List<FollowTag> =
    parseFollowTags(signedRoot("/x/relation/tags", session).optJSONArray("data"))

internal fun AccountApi.tagMembers(session: Session, tag: Long, page: Int, frequent: Boolean = false): RelationPage {
    val root = signedRoot("/x/relation/tag", session, mapOf("mid" to session.mid, "tagid" to tag, "pn" to page,
        "ps" to RELATION_PAGE_SIZE, "order_type" to if (frequent) "attention" else ""))
    return parseTagMembers(root.optJSONArray("data"), page)
}

internal fun AccountApi.relationState(session: Session, mid: Long): RelationState {
    validUser(mid)
    require(mid != session.mid)
    val data = signed("/x/relation", session, mapOf("fid" to mid))
    if (data.str("mid").toLongOrNull() != mid || data.optInt("attribute", -1) !in listOf(0, 1, 2, 6, 128))
        throw AccountFailure("未确认目标用户的关注关系")
    val relation = parseRelationState(data)
    // Some responses represent special attention separately from the custom tags.
    return if (relation.special) relation.copy(tags = relation.tags + (-10L)) else relation
}

// ---- Signed-in writes (call only after ConfirmWrite) ----

private fun AccountApi.relationModify(session: Session, mid: Long, act: Int) {
    validUser(mid)
    require(mid != session.mid) { "不能对自己操作" }
    signed("/x/relation/modify", session, form = mapOf("fid" to mid, "act" to act, "re_src" to 11))
}

/** Removes [mid] from the signed-in user's fans (act 7). */
internal fun AccountApi.removeFan(session: Session, mid: Long) = relationModify(session, mid, 7)

/** Takes [mid] off the blacklist (act 6). */
internal fun AccountApi.unblock(session: Session, mid: Long) = relationModify(session, mid, 6)

/** Creates a follow group and returns its id (0 when the service did not return one). */
internal fun AccountApi.createFollowTag(session: Session, name: String): Long {
    val value = validTagName(name)
    return signed("/x/relation/tag/create", session, mapOf("x-bili-device-req-json" to WEB_DEVICE),
        form = mapOf("tag" to value)).optLong("tagid")
}

internal fun AccountApi.renameFollowTag(session: Session, tag: Long, name: String) {
    require(isCustomFollowTag(tag)) { "默认分组不能改名" }
    val value = validTagName(name)
    signedRoot("/x/relation/tag/update", session, mapOf("x-bili-device-req-json" to WEB_DEVICE),
        form = mapOf("tagid" to tag, "name" to value))
}

internal fun AccountApi.deleteFollowTag(session: Session, tag: Long) {
    require(isCustomFollowTag(tag)) { "默认分组不能删除" }
    signedRoot("/x/relation/tag/del", session, mapOf("x-bili-device-req-json" to WEB_DEVICE),
        form = mapOf("tagid" to tag))
}

/** Saves the order of the custom groups; built-in groups keep their place. */
internal fun AccountApi.sortFollowTags(session: Session, tags: List<Long>) {
    require(tags.isNotEmpty() && tags.all(::isCustomFollowTag) && tags.distinct().size == tags.size) { "分组排序无效" }
    signedRoot("/x/relation/tags/update_sort", session, mapOf("x-bili-device-req-json" to WEB_DEVICE),
        form = mapOf("tagids" to tags.joinToString(",")))
}

/** Puts [mid] into exactly [tags]; an empty set moves the user to the default group (tagids=0). */
internal fun AccountApi.setUserTags(session: Session, mid: Long, tags: Set<Long>) {
    validUser(mid)
    require(mid != session.mid && tags.none { it == 0L || it == -2L }) { "分组无效" }
    signedRoot("/x/relation/tags/addUsers", session, mapOf("x-bili-device-req-json" to WEB_DEVICE),
        form = mapOf("fids" to mid, "tagids" to if (tags.isEmpty()) "0" else tags.sorted().joinToString(",")))
}

// ---- follow_search (batch 6) ----

/** WBI-signs [params] with the profile's key, as upstream MemberHttp.getfollowSearch; unsigned without a key. */
private fun relationWbi(params: Map<String, Any>, key: String): Map<String, Any> {
    if (key.length < 59) return params
    return signedQuery(params, key, System.currentTimeMillis() / 1000).split('&').associate {
        val pair = it.split('=', limit = 2)
        java.net.URLDecoder.decode(pair[0], "UTF-8") to java.net.URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }
}

/** 站内关注搜索: users [mid] follows whose name matches [name]. */
internal fun AccountApi.followSearch(session: Session, mid: Long, name: String, page: Int, webKey: String = ""): RelationPage {
    validUser(mid)
    val value = name.trim()
    require(value.isNotEmpty()) { "请输入关键词" }
    val params = mapOf<String, Any>("vmid" to mid, "pn" to page, "ps" to RELATION_PAGE_SIZE, "order" to "desc",
        "order_type" to "attention", "gaia_source" to "main_web", "name" to value, "web_location" to "333.999")
    return parseRelationPage(signed("/x/relation/followings/search", session, relationWbi(params, webKey)), page)
}
