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

/** The move token for the item now at [index] of [list]: "prevId:prevType:movedId:movedType". */
internal fun favMoveToken(list: List<FavSortItem>, index: Int): String? {
    val moved = list.getOrNull(index) ?: return null
    return "${list.getOrNull(index - 1)?.token ?: "0:0"}:${moved.token}"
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

// ---- batch 6: folder management, detail, copy/move, panel, online 追番追剧 ----
// Upstream lib/pages/fav/video, fav_create, fav_detail, fav_panel, fav_search and fav/pgc,
// with the calls from lib/http/fav.dart. All writes are sent only after ConfirmWrite.

private const val FOLDER_PAGE_LIST = "/x/v3/fav/folder/created/list"
private const val FOLDER_ALL = "/x/v3/fav/folder/created/list-all"
private const val FOLDER_INFO = "/x/v3/fav/folder/info"
private const val FOLDER_ADD = "/x/v3/fav/folder/add"
private const val FOLDER_EDIT = "/x/v3/fav/folder/edit"
private const val FOLDER_DEL = "/x/v3/fav/folder/del"
private const val FOLDER_FAV = "/x/v3/fav/folder/fav"
private const val FOLDER_UNFAV = "/x/v3/fav/folder/unfav"
private const val RESOURCE_DEAL = "/x/v3/fav/resource/batch-deal"
private const val RESOURCE_COPY = "/x/v3/fav/resource/copy"
private const val RESOURCE_MOVE = "/x/v3/fav/resource/move"
private const val RESOURCE_CLEAN = "/x/v3/fav/resource/clean"
private const val TOVIEW_COPY = "/x/v2/history/toview/copy"
private const val TOVIEW_MOVE = "/x/v2/history/toview/move"
private const val FAV_PGC = "/x/space/bangumi/follow/list"

internal const val FAV_FOLDER_TITLE_LIMIT = 20
internal const val FAV_FOLDER_INTRO_LIMIT = 200
internal const val FAV_FOLDER_PAGE = 20

/**
 * A favorite folder. [attr] is -1 when the service did not send it. Upstream FavUtils: bit 0 set
 * means private, bit 1 clear means the default folder. [favState] is 1 when the item asked about
 * (fav_panel) or the folder itself (someone else's folder) is favorited.
 */
internal data class FavFolder(
    val id: Long, val title: String, val count: Int, val attr: Int = -1, val cover: String = "",
    val intro: String = "", val favState: Int = 0, val mid: Long = 0, val upper: String = "",
) {
    val known get() = attr >= 0
    val isPublic get() = !known || attr and 1 == 0
    val isDefault get() = known && attr and 2 == 0
    val privacy get() = if (!known) "" else if (isPublic) "公开" else "私密"
}

/** Kinds of content a folder can hold, as upstream resource types: 2 video, 12 audio, 24 番剧/影视. */
internal object FavType {
    const val VIDEO = 2
    const val AUDIO = 12
    const val OGV = 24
    fun valid(type: Int) = type == VIDEO || type == AUDIO || type == OGV
}

/**
 * One item of a folder. [token] is the "id:type" form that batch-deal, copy and move take.
 * Invalid items (attr not 0 or 16) stay in the list, as upstream shows them, and open the uploader.
 */
internal data class FavMedia(
    val id: Long, val type: Int, val title: String, val cover: String, val upper: String, val upperMid: Long,
    val attr: Int, val duration: Int, val play: Long, val danmaku: Long, val favTime: Long,
    val bvid: String, val intro: String = "", val badge: String = "", val seasonId: Long = 0,
) {
    val token get() = "$id:$type"
    val invalid get() = attr != 0 && attr != 16

    /** The route a tap opens, or null when there is nothing to open. */
    val route: String? get() = when {
        invalid -> if (upperMid > 0) "user:$upperMid" else null
        type == FavType.AUDIO -> "audio:$id"
        type == FavType.OGV -> "ep:$id"
        else -> externalVideoId(bvid) ?: dynamicAvToBv(id)
    }

    fun entry(): Entry {
        val stats = if (type == FavType.OGV) "" else listOfNotNull(
            play.takeIf { it > 0 }?.let { "${favCount(it)}播放" },
            danmaku.takeIf { it > 0 }?.let { "${favCount(it)}弹幕" }).joinToString(" ")
        val saved = favTime.takeIf { it > 0 }?.let { "收藏于${favDate(it)}" }
        val kind = when {
            invalid -> "已失效"
            type == FavType.AUDIO -> "音频"
            else -> badge.takeIf(String::isNotBlank)
        }
        val info = listOfNotNull(kind, favDuration(duration), saved, stats.takeIf(String::isNotBlank)).joinToString(" · ")
        return Entry(route ?: "", title, cover, upper, if (upperMid > 0) upperMid.toString() else "", info)
    }
}

internal data class FavDetailPage(val info: FavFolder?, val items: List<FavMedia>, val more: Boolean)

/** An online 追番/追剧 entry (upstream fav/pgc). */
internal data class FavPgc(val seasonId: Long, val entry: Entry)

internal fun favCount(value: Long): String = when {
    value >= 100_000_000 -> String.format(Locale.CHINA, "%.1f亿", value / 100_000_000.0)
    value >= 10_000 -> String.format(Locale.CHINA, "%.1f万", value / 10_000.0)
    else -> value.toString()
}

internal fun favDuration(seconds: Int): String? {
    if (seconds <= 0) return null
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

internal fun parseFavFolder(item: JSONObject): FavFolder? {
    val id = item.optLong("id")
    if (id <= 0) return null
    val attr = if (item.has("attr") && !item.isNull("attr")) item.optInt("attr", -1) else -1
    val upper = item.obj("upper")
    return FavFolder(id, item.str("title").ifBlank { "收藏夹 $id" }, item.optInt("media_count").coerceAtLeast(0), attr,
        item.str("cover").https(), item.str("intro").trim(), item.optInt("fav_state"),
        item.optLong("mid").takeIf { it > 0 } ?: upper.optLong("mid"), upper.str("name"))
}

/** `data` of created/list-all and created/list. */
internal fun parseFavFolders(data: JSONObject): FavPage<FavFolder> {
    val items = data.list("list").mapNotNull(::parseFavFolder).distinctBy { it.id }
    return FavPage(items, data.optBoolean("has_more", false) && items.isNotEmpty())
}

internal fun parseFavMedia(item: JSONObject): FavMedia? {
    val id = item.str("id").positiveId() ?: return null
    val type = item.optInt("type", FavType.VIDEO)
    if (id <= 0 || !FavType.valid(type)) return null
    val upper = item.obj("upper")
    val count = item.obj("cnt_info")
    val ogv = item.obj("ogv")
    return FavMedia(id, type, item.str("title").ifBlank { "已失效内容" }, item.str("cover").https(),
        upper.str("name"), upper.optLong("mid"), item.optInt("attr"), item.optInt("duration"),
        count.optLong("play"), count.optLong("danmaku"), item.optLong("fav_time"),
        item.str("bvid").ifEmpty { item.str("bv_id") }, item.str("intro"), ogv.str("type_name"), ogv.optLong("season_id"))
}

/** `data` of /x/v3/fav/resource/list. */
internal fun parseFavDetail(data: JSONObject): FavDetailPage {
    val raw = data.list("medias")
    val items = raw.mapNotNull(::parseFavMedia).distinctBy { it.token }
    val info = data.optJSONObject("info")?.let(::parseFavFolder)
    return FavDetailPage(info, items, data.optBoolean("has_more", false) && raw.isNotEmpty())
}

/** `data` of /x/space/bangumi/follow/list. */
internal fun parseFavPgc(data: JSONObject, page: Int): FavPage<FavPgc> {
    val raw = data.list("list")
    val items = raw.mapNotNull { item ->
        val id = item.optLong("season_id")
        if (id <= 0) return@mapNotNull null
        val progress = item.str("progress")
        val latest = item.obj("new_ep").str("index_show")
        val info = listOf(item.str("season_type_name"), latest, progress).filter(String::isNotBlank).joinToString(" · ")
        FavPgc(id, Entry("ss:$id", item.str("title").ifBlank { "剧集 $id" }, item.str("cover").https(),
            item.str("badge"), info = info))
    }.distinctBy { it.seasonId }
    val total = data.optInt("total", -1)
    val size = data.optInt("ps", 15).coerceAtLeast(1)
    val more = raw.isNotEmpty() && (if (total >= 0) page * size < total else raw.size >= size)
    return FavPage(items, more)
}

private val resourceToken = Regex("""\d+:\d+""")

private fun requireTokens(resources: List<String>) =
    require(resources.isNotEmpty() && resources.all { resourceToken.matches(it) }) { "没有可操作的内容" }

// ---- signed-in reads ----

/** One page of the user's own folders with cover, intro and privacy (upstream fav/video). */
internal fun AccountApi.favFolderPage(session: Session, page: Int): FavPage<FavFolder> =
    parseFavFolders(signed(FOLDER_PAGE_LIST, session, mapOf("pn" to page, "ps" to FAV_FOLDER_PAGE, "up_mid" to session.mid)))

/** All own folders; with [rid] and [type], each folder's fav_state says whether it holds that item. */
internal fun AccountApi.favFolderAll(session: Session, rid: Long? = null, type: Int? = null): List<FavFolder> {
    val query = mutableMapOf<String, Any>("up_mid" to session.mid)
    if (rid != null) {
        require(rid > 0 && type != null && FavType.valid(type))
        query["rid"] = rid
        query["type"] = type
    }
    return parseFavFolders(signed(FOLDER_ALL, session, query)).items
}

internal fun AccountApi.favFolderInfo(session: Session, folder: Long): FavFolder {
    require(folder > 0)
    return parseFavFolder(signed(FOLDER_INFO, session, mapOf("media_id" to folder))) ?: throw AccountFailure("收藏夹不存在")
}

/**
 * Items of [folder]. [order] is mtime, view or pubtime. [scope] 0 searches this folder, 1 all own
 * folders (upstream fav_search type 1, only meaningful with a keyword).
 */
internal fun AccountApi.favDetail(session: Session, folder: Long, page: Int, order: String = "mtime",
                                  keyword: String = "", scope: Int = 0): FavDetailPage {
    require(folder > 0 && order in listOf("mtime", "view", "pubtime") && scope in 0..1)
    return parseFavDetail(signed(FAV_RESOURCES, session, mapOf("media_id" to folder, "pn" to page, "ps" to 20,
        "keyword" to keyword, "order" to order, "type" to scope, "tid" to 0, "platform" to "web")))
}

/** 追番 ([type] 1) or 追剧 (2), optionally filtered by follow status 1 想看, 2 在看, 3 看过. */
internal fun AccountApi.favPgc(session: Session, type: Int, status: Int, page: Int): FavPage<FavPgc> {
    require(type in 1..2 && status in 0..3)
    val query = mutableMapOf<String, Any>("vmid" to session.mid, "type" to type, "pn" to page)
    if (status > 0) query["follow_status"] = status
    return parseFavPgc(signed(FAV_PGC, session, query), page)
}

// ---- signed-in writes (only after ConfirmWrite) ----

/** Creates ([folder] null) or edits a folder; returns the saved folder when the service sends it. */
internal fun AccountApi.saveFavFolder(session: Session, folder: Long?, title: String, intro: String,
                                      public: Boolean, cover: String): FavFolder? {
    val name = title.trim()
    require(name.isNotEmpty() && name.length <= FAV_FOLDER_TITLE_LIMIT) { "名称不能为空" }
    require(intro.length <= FAV_FOLDER_INTRO_LIMIT && (folder == null || folder > 0))
    require(cover.isEmpty() || cover.startsWith("https://")) { "封面地址无效" }
    val form = mutableMapOf<String, Any>("title" to name, "intro" to intro, "privacy" to if (public) 0 else 1,
        "cover" to cover)
    if (folder != null) form["media_id"] = folder
    return parseFavFolder(signed(if (folder == null) FOLDER_ADD else FOLDER_EDIT, session, form = form))
}

internal fun AccountApi.deleteFavFolder(session: Session, folder: Long) {
    require(folder > 0)
    signed(FOLDER_DEL, session, form = mapOf("media_ids" to folder, "platform" to "web"))
}

/** 清除失效内容 of [folder]. */
internal fun AccountApi.cleanFavFolder(session: Session, folder: Long) {
    require(folder > 0)
    signed(RESOURCE_CLEAN, session, form = mapOf("media_id" to folder, "platform" to "web"))
}

/** Favorites ([add] true) or unfavorites someone else's folder. */
internal fun AccountApi.favFolderFollow(session: Session, folder: Long, add: Boolean) {
    require(folder > 0)
    signed(if (add) FOLDER_FAV else FOLDER_UNFAV, session, form = mapOf("media_id" to folder))
}

/** batch-deal for any resource type: adds [resources] to [add] folders and removes them from [remove]. */
internal fun AccountApi.dealFavResources(session: Session, resources: List<String>, add: Set<Long>, remove: Set<Long>) {
    requireTokens(resources)
    require(add.intersect(remove).isEmpty() && (add + remove).isNotEmpty() && (add + remove).all { it > 0 })
    signed(RESOURCE_DEAL, session, form = mapOf("resources" to resources.joinToString(","),
        "add_media_ids" to add.joinToString(","), "del_media_ids" to remove.joinToString(",")))
}

/** 复制 ([copy] true) or 移动 folder items to [target]; copy also names the owner, as upstream does. */
internal fun AccountApi.copyOrMoveFav(session: Session, copy: Boolean, source: Long, target: Long, resources: List<String>) {
    requireTokens(resources)
    require(source > 0 && target > 0 && source != target) { "请选择其他收藏夹" }
    val form = mutableMapOf<String, Any>("src_media_id" to source, "tar_media_id" to target,
        "resources" to resources.joinToString(","), "platform" to "web")
    if (copy) form["mid"] = session.mid
    signed(if (copy) RESOURCE_COPY else RESOURCE_MOVE, session, form = form)
}

/** 稍后再看 items ([aids]) copied or moved into folder [target]. */
internal fun AccountApi.copyOrMoveLater(session: Session, copy: Boolean, target: Long, aids: List<Long>) {
    require(aids.isNotEmpty() && aids.all { it > 0 } && target > 0) { "没有可操作的内容" }
    val form = mutableMapOf<String, Any>("tar_media_id" to target, "resources" to aids.joinToString(","),
        "platform" to "web")
    if (copy) form["mid"] = session.mid
    signed(if (copy) TOVIEW_COPY else TOVIEW_MOVE, session, form = form)
}
