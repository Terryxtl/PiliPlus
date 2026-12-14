package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Module H2 · 收藏扩展. Signed-in calls for upstream lib/pages/fav/article, fav/cheese, fav/note,
// fav/topic, fav_folder_sort and fav_sort. Endpoints follow lib/http/fav.dart and lib/http/api.dart.

/** One page of a signed-in list; [more] says whether another page may follow. */
internal data class FavPage<T>(val items: List<T>, val more: Boolean)

/** A favorited 专栏 or 图文. [entry].id is the route that opens it. */
internal data class FavArticle(val opusId: String, val entry: Entry)

/** A favorited 课程. [entry].id is the course's web address, opened in the browser. */
internal data class FavCourse(val seasonId: Long, val entry: Entry)

internal data class FavTopic(val id: Long, val name: String)

/**
 * A note from 我的笔记. Published notes carry a [cvid] and read as a 专栏; unpublished ones only
 * have a [noteId] and are read or edited on the web page [webUrl].
 */
internal data class FavNote(
    val noteId: Long, val cvid: Long, val title: String, val summary: String,
    val message: String, val cover: String, val webUrl: String,
) {
    val key get() = if (cvid > 0) "cv$cvid" else "note$noteId"
    /** The native reading route for a published note, or null. */
    val route get() = if (cvid > 0) "article:$cvid" else null
}

/** An item of an online folder, kept with its type so a move can name it as "id:type". */
internal data class FavSortItem(val id: Long, val type: Int, val title: String, val cover: String, val by: String) {
    val token get() = "$id:$type"
}

private const val FAV_ARTICLE = "/x/polymer/web-dynamic/v1/opus/feed/fav"
private const val COMMUNITY_ACTION = "/x/community/cosmo/interface/simple_action"
private const val FAV_COURSE = "/pugv/app/web/favorite/page"
private const val DEL_FAV_COURSE = "/pugv/app/web/favorite/del"
private const val FAV_TOPIC = "/x/topic/web/fav/list"
private const val DEL_FAV_TOPIC = "/x/topic/fav/sub/cancel"
private const val NOTE_LIST = "/x/note/list"
private const val PUBLISHED_NOTE_LIST = "/x/note/publish/list/user"
private const val SORT_FOLDERS = "/x/v3/fav/folder/sort"
private const val SORT_FAVORITES = "/x/v3/fav/resource/sort"
private const val FAV_RESOURCES = "/x/v3/fav/resource/list"

internal const val FAV_TOPIC_PAGE = 24
internal const val FAV_NOTE_PAGE = 10

// ---- parsing ----

internal fun parseFavArticles(data: JSONObject): FavPage<FavArticle> {
    val items = data.list("items").mapNotNull { item ->
        val opusId = item.str("opus_id")
        if (!validDynamicId(opusId)) return@mapNotNull null
        val route = contentRoute(item.str("jump_url").https()) ?: "dynamic:$opusId"
        val stat = item.obj("stat")
        val like = stat.str("like").takeIf { it.isNotBlank() && it != "0" }?.let { "${it}赞" }
        val info = listOfNotNull(like, item.str("pub_time").takeIf(String::isNotBlank)).joinToString(" · ")
        FavArticle(opusId, Entry(route, item.str("content").clean().ifBlank { "图文 $opusId" },
            item.obj("cover").str("url").https(), item.obj("author").str("name"), info = info))
    }
    return FavPage(items, data.optBoolean("has_more", false) && items.isNotEmpty())
}

private fun favDate(seconds: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(seconds * 1000))

internal fun parseFavCourses(data: JSONObject): FavPage<FavCourse> {
    val items = data.list("items").mapNotNull { item ->
        val id = item.optLong("season_id")
        if (id <= 0) return@mapNotNull null
        val saved = item.optString("ctime").toLongOrNull()?.takeIf { it > 0 }?.let { "收藏于${favDate(it)}" }
        val info = listOfNotNull(item.str("status").takeIf(String::isNotBlank), saved).joinToString(" · ")
        val marks = item.optJSONArray("marks")
        val badge = (0 until (marks?.length() ?: 0)).mapNotNull { i ->
            marks?.optString(i)?.takeIf { it.isNotBlank() && it != "null" }
        }.joinToString("|")
        FavCourse(id, Entry("https://www.bilibili.com/cheese/play/ss$id", item.str("title").ifBlank { "课程 $id" },
            item.str("cover").https(), badge, info = info))
    }
    val next = data.obj("page").optBoolean("next", false)
    return FavPage(items, next && items.isNotEmpty())
}

internal fun parseFavTopics(data: JSONObject, page: Int): FavPage<FavTopic> {
    val list = data.obj("topic_list")
    val items = list.list("topic_items").mapNotNull { item ->
        val id = item.optLong("id")
        val name = item.str("name").trim()
        if (id <= 0 || name.isEmpty()) null else FavTopic(id, name)
    }
    val total = list.obj("page_info").optInt("total", -1)
    val more = items.isNotEmpty() && (if (total >= 0) page * FAV_TOPIC_PAGE < total else items.size >= FAV_TOPIC_PAGE)
    return FavPage(items, more)
}

internal fun parseFavNotes(data: JSONObject, page: Int): FavPage<FavNote> {
    val items = data.list("list").mapNotNull { item ->
        val noteId = item.optLong("note_id")
        val cvid = item.optLong("cvid")
        if (noteId <= 0 && cvid <= 0) return@mapNotNull null
        FavNote(noteId, cvid, item.str("title").ifBlank { "无标题笔记" }, item.str("summary"),
            item.str("message"), item.obj("arc").str("pic").https(), item.str("web_url").https())
    }
    val total = data.obj("page").optInt("total", -1)
    val more = items.isNotEmpty() && (if (total >= 0) page * FAV_NOTE_PAGE < total else items.size >= FAV_NOTE_PAGE)
    return FavPage(items, more)
}

internal fun parseFavSortItems(data: JSONObject): FavPage<FavSortItem> {
    val raw = data.list("medias")
    val items = raw.mapNotNull { item ->
        val id = item.optLong("id")
        if (id <= 0) return@mapNotNull null
        FavSortItem(id, item.optInt("type", 2), item.str("title").ifBlank { "已失效内容" },
            item.str("cover").https(), item.obj("upper").str("name"))
    }
    return FavPage(items, data.optBoolean("has_more", false) && raw.isNotEmpty())
}

// ---- moves ----

/**
 * Moves [from] to final index [to] and returns the new order with upstream's move token
 * "prevId:prevType:movedId:movedType", where prev is the item now right before the moved one
 * ("0:0" at the top). Same as upstream fav_sort onReorder. Null when the move is not possible.
 */
internal fun moveFavItem(list: List<FavSortItem>, from: Int, to: Int): Pair<List<FavSortItem>, String>? {
    if (from !in list.indices || to !in list.indices || from == to) return null
    val next = list.toMutableList()
    val moved = next.removeAt(from)
    next.add(to, moved)
    val prev = next.getOrNull(to - 1)
    return next to "${prev?.token ?: "0:0"}:${moved.token}"
}

/** Upstream fav_folder_sort: the default folder stays first, and nothing moves above it. */
internal fun moveFolder(list: List<Folder>, from: Int, to: Int): List<Folder>? {
    if (from !in list.indices || to !in list.indices || from == to || from == 0 || to == 0) return null
    val next = list.toMutableList()
    next.add(to, next.removeAt(from))
    return next
}

// ---- app signing (lib/utils/app_sign.dart) ----

private const val APP_KEY = "dfca71928277209b"
private const val APP_SEC = "b5475a8825547a4fc26c7d518eaaa02e"

private fun appEncode(value: String) = URLEncoder.encode(value, "UTF-8")

/**
 * Adds appkey, ts and sign to [form]. The sign also covers the csrf that the shared gateway
 * appends to every signed-in POST, so the server sees exactly the fields that were signed.
 */
internal fun appSignedForm(form: Map<String, Any>, csrf: String, seconds: Long): Map<String, Any> {
    val withKey = form + mapOf("appkey" to APP_KEY, "ts" to seconds.toString())
    val text = (withKey + ("csrf" to csrf)).toSortedMap().entries.joinToString("&") { (name, value) ->
        val v = value.toString()
        if (v.isEmpty()) appEncode(name) else appEncode(name) + "=" + appEncode(v)
    }
    val digest = MessageDigest.getInstance("MD5").digest((text + APP_SEC).toByteArray(Charsets.UTF_8))
    return withKey + ("sign" to digest.joinToString("") { "%02x".format(it) })
}

// ---- signed-in calls ----

internal fun AccountApi.favArticles(session: Session, page: Int): FavPage<FavArticle> =
    parseFavArticles(signed(FAV_ARTICLE, session, mapOf("page_size" to 20, "page" to page)))

/**
 * Removes a 专栏/图文 from the favorites, as upstream FavHttp.communityAction(action: 4).
 * This endpoint takes a JSON body, so it needs the shared JSON gateway `signedJson` in AccountApi.kt.
 */
internal fun AccountApi.unfavOpus(session: Session, opusId: String) {
    require(validDynamicId(opusId))
    val body = JSONObject()
        .put("entity", JSONObject().put("object_id_str", opusId).put("type", JSONObject().put("biz", 2)))
        .put("action", 4)
    signedJson(COMMUNITY_ACTION, session, body)
}

internal fun AccountApi.favCourses(session: Session, page: Int): FavPage<FavCourse> =
    parseFavCourses(signed(FAV_COURSE, session, mapOf("mid" to session.mid, "ps" to 20, "pn" to page,
        "web_location" to "333.1387")))

internal fun AccountApi.unfavCourse(session: Session, seasonId: Long) {
    require(seasonId > 0)
    signed(DEL_FAV_COURSE, session, form = mapOf("season_id" to seasonId))
}

internal fun AccountApi.favTopics(session: Session, page: Int): FavPage<FavTopic> =
    parseFavTopics(signed(FAV_TOPIC, session, mapOf("page_size" to FAV_TOPIC_PAGE, "page_num" to page,
        "web_location" to "333.1387")), page)

internal fun AccountApi.unfavTopic(session: Session, topicId: Long) {
    require(topicId > 0)
    signed(DEL_FAV_TOPIC, session, form = mapOf("topic_id" to topicId))
}

/** 未发布笔记 when [published] is false, 公开笔记 otherwise. */
internal fun AccountApi.favNotes(session: Session, page: Int, published: Boolean): FavPage<FavNote> =
    parseFavNotes(signed(if (published) PUBLISHED_NOTE_LIST else NOTE_LIST, session,
        mapOf("pn" to page, "ps" to FAV_NOTE_PAGE, "csrf" to session.csrf)), page)

/** Saves the folder order. [ids] lists every folder, the default one first. */
internal fun AccountApi.sortFolders(session: Session, ids: List<Long>) {
    require(ids.isNotEmpty() && ids.all { it > 0 } && ids.toSet().size == ids.size)
    signed(SORT_FOLDERS, session, form = appSignedForm(mapOf("sort" to ids.joinToString(",")),
        session.csrf, System.currentTimeMillis() / 1000))
}

/** Items of folder [folder] in the default (收藏时间) order, all types kept, for sorting. */
internal fun AccountApi.favSortItems(session: Session, folder: Long, page: Int): FavPage<FavSortItem> {
    require(folder > 0)
    return parseFavSortItems(signed(FAV_RESOURCES, session, mapOf("media_id" to folder, "pn" to page,
        "ps" to 20, "keyword" to "", "order" to "mtime", "type" to 0, "tid" to 0, "platform" to "web")))
}

/** Sends the moves made on the sort page, in the order they were made. */
internal fun AccountApi.sortFavorites(session: Session, folder: Long, moves: List<String>) {
    require(folder > 0 && moves.isNotEmpty() && moves.all { it.matches(Regex("""\d+:\d+:\d+:\d+""")) })
    signed(SORT_FAVORITES, session, form = appSignedForm(mapOf("media_id" to folder, "sort" to moves.joinToString(",")),
        session.csrf, System.currentTimeMillis() / 1000))
}
