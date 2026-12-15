package com.example.piliplus.nativeapp

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import kotlin.random.Random

// Public user space (F3). Endpoints follow upstream lib/http/member.dart and lib/http/fav.dart;
// the web variants are used because the app ones need app signing and headers that the guest
// client does not send. Paths containing /wbi/ are signed by Bili.api().

/** Header card for a user space: /x/web-interface/card. */
data class SpaceCard(
    val mid: String, val name: String, val face: String = "", val sign: String = "",
    val level: Int = -1, val following: Long = -1, val fans: Long = -1, val likes: Long = -1,
    val videos: Long = -1, val official: String = "", val vip: String = "", val sex: String = "",
)

/** Optional public profile fields from /x/space/wbi/acc/info; blank when hidden or not returned. */
data class SpaceDetails(
    val birthday: String = "", val school: String = "", val profession: String = "",
    val sex: String = "", val level: Int = -1, val sign: String = "", val official: String = "",
    val vip: String = "", val live: String = "",
)

/** A 合集 (season) or 系列 (series) owned by the user. */
data class SpaceCollection(
    val id: Long, val series: Boolean, val name: String, val cover: String = "",
    val total: Int = 0, val description: String = "",
) {
    val key get() = (if (series) "series:" else "season:") + id
}

/** One page of collections; [more] is false once the reported total is reached. */
data class SpaceCollections(val items: List<SpaceCollection>, val more: Boolean)

/** A public favourite folder. */
data class SpaceFolder(val id: Long, val title: String, val cover: String = "", val count: Int = 0, val intro: String = "")

data class SpaceFolders(val items: List<SpaceFolder>, val more: Boolean)

private fun validMid(mid: String) = require(mid.toLongOrNull()?.let { it > 0 } == true) { "无效的用户" }

// Same idea as upstream Utils.base64EncodeRandomString: web space endpoints expect these
// fingerprint fields and reject requests without them more often.
private fun randomText(min: Int, max: Int): String {
    val encoded = Base64.encodeToString(Random.nextBytes(Random.nextInt(min, max + 1)), Base64.NO_WRAP)
    return encoded.dropLast(2)
}

private fun webSpaceParams(): Array<Pair<String, Any>> = arrayOf(
    "platform" to "web", "web_location" to 1550101,
    "dm_img_list" to "[]", "dm_img_str" to randomText(16, 64),
    "dm_cover_img_str" to randomText(32, 128),
    "dm_img_inter" to """{"ds":[],"wh":[0,0,0],"of":[0,0,0]}""",
)

private fun JSONObject.number(key: String): Long = when (val value = opt(key)) {
    is Number -> value.toLong()
    is String -> value.toLongOrNull() ?: -1
    else -> -1
}

/** Video entry from the various space list shapes (arc/search, seasons, series, favourites). */
internal fun JSONObject.spaceVideo(by: String = "", mid: String = ""): Entry? {
    val id = videoId(str("bvid").ifBlank { str("bv_id") }) ?: return null
    val owner = optJSONObject("owner") ?: optJSONObject("upper") ?: JSONObject()
    val plays = obj("stat").number("view").takeIf { it >= 0 }
        ?: obj("cnt_info").number("play").takeIf { it >= 0 }
        ?: number("play").takeIf { it >= 0 }
    return Entry(id, str("title").clean(), str("pic").ifBlank { str("cover") }.https(),
        owner.str("name").ifBlank { str("author") }.ifBlank { by },
        owner.str("mid").ifBlank { str("mid") }.ifBlank { mid },
        if (plays == null) "" else "${spaceCount(plays)} 播放")
}

/** Counts in the style the app shows them: 1.2万, 3.4亿. */
fun spaceCount(value: Long): String = when {
    value < 0 -> "-"
    value >= 100_000_000 -> String.format(Locale.ROOT, "%.1f亿", value / 100_000_000.0).replace(".0亿", "亿")
    value >= 10_000 -> String.format(Locale.ROOT, "%.1f万", value / 10_000.0).replace(".0万", "万")
    else -> value.toString()
}

private fun JSONObject.officialTitle(): String {
    val official = optJSONObject("Official") ?: optJSONObject("official") ?: JSONObject()
    val title = official.str("title").ifBlank { official.str("desc") }
    if (title.isNotBlank()) return title
    val verify = obj("official_verify")
    return if (verify.optInt("type", -1) >= 0) verify.str("desc") else ""
}

private fun JSONObject.vipLabel(): String {
    val vip = optJSONObject("vip") ?: return ""
    val active = vip.optInt("status", vip.optInt("vipStatus")) == 1
    if (!active) return ""
    return vip.obj("label").str("text").ifBlank { if (vip.optInt("type", vip.optInt("vipType")) == 2) "年度大会员" else "大会员" }
}

internal fun parseSpaceCard(mid: String, data: JSONObject): SpaceCard {
    val card = data.obj("card")
    val name = card.str("name").ifBlank { "UID $mid" }
    return SpaceCard(mid, name, card.str("face").https(), card.str("sign").trim(),
        card.obj("level_info").optInt("current_level", -1),
        card.number("attention"),
        data.number("follower").takeIf { it >= 0 } ?: card.number("fans"),
        data.number("like_num"), data.number("archive_count"),
        card.officialTitle(), card.vipLabel(), card.str("sex").takeUnless { it == "保密" }.orEmpty())
}

internal fun parseSpaceDetails(data: JSONObject): SpaceDetails {
    val live = data.obj("live_room")
    return SpaceDetails(
        birthday = data.str("birthday"),
        school = data.obj("school").str("name"),
        profession = data.obj("profession").str("name").ifBlank { data.obj("profession").str("title") },
        sex = data.str("sex").takeUnless { it == "保密" }.orEmpty(),
        level = data.optInt("level", -1),
        sign = data.str("sign").trim(),
        official = data.officialTitle(),
        vip = data.vipLabel(),
        live = if (live.optInt("liveStatus") == 1) live.str("title").ifBlank { "直播中" } else "",
    )
}

internal fun parseSpaceCollections(lists: JSONObject, page: Int, size: Int): SpaceCollections {
    fun items(key: String, series: Boolean) = lists.list(key).mapNotNull { item ->
        val meta = item.obj("meta")
        val id = meta.number(if (series) "series_id" else "season_id")
        if (id <= 0) return@mapNotNull null
        SpaceCollection(id, series, meta.str("name").clean().ifBlank { if (series) "系列" else "合集" },
            meta.str("cover").https(), meta.optInt("total"), meta.str("description").trim())
    }
    val items = items("seasons_list", false) + items("series_list", true)
    val total = lists.obj("page").optInt("total", -1)
    val more = if (total >= 0) page * size < total else items.isNotEmpty()
    return SpaceCollections(items, more && items.isNotEmpty())
}

internal fun parseSpaceFolders(data: JSONObject): SpaceFolders {
    // attr bit 0 marks a private folder (upstream FavUtils.isPublicFav).
    val items = data.list("list").filter { (it.optInt("attr") and 1) == 0 }.mapNotNull {
        val id = it.optLong("id")
        if (id <= 0) null else SpaceFolder(id, it.str("title").clean().ifBlank { "收藏夹" },
            it.str("cover").https(), it.optInt("media_count"), it.str("intro").trim())
    }
    return SpaceFolders(items, data.optBoolean("has_more"))
}

internal fun Bili.spaceCard(mid: String): SpaceCard {
    validMid(mid)
    return parseSpaceCard(mid, api("/x/web-interface/card", "mid" to mid, "photo" to "false").obj("data"))
}

internal fun Bili.spaceDetails(mid: String): SpaceDetails {
    validMid(mid)
    return parseSpaceDetails(api("/x/space/wbi/acc/info", "mid" to mid, "token" to "", *webSpaceParams()).obj("data"))
}

/** 投稿视频. [order] is "pubdate" (最新发布) or "click" (最多播放). */
internal fun Bili.spaceVideos(mid: String, page: Int, order: String): List<Entry> {
    validMid(mid)
    require(order == "pubdate" || order == "click")
    return api("/x/space/wbi/arc/search", "mid" to mid, "ps" to 30, "tid" to 0, "pn" to page,
        "order" to order, "order_avoided" to "true", *webSpaceParams())
        .obj("data").obj("list").list("vlist").mapNotNull { it.spaceVideo(mid = mid) }
}

internal fun Bili.spaceCollections(mid: String, page: Int): SpaceCollections {
    validMid(mid)
    val size = 10
    return parseSpaceCollections(api("/x/polymer/web-space/seasons_series_list",
        "mid" to mid, "page_num" to page, "page_size" to size).obj("data").obj("items_lists"), page, size)
}

/** Videos of a 合集 or 系列, page by page. */
internal fun Bili.spaceCollectionVideos(mid: String, collection: SpaceCollection, page: Int): List<Entry> {
    validMid(mid)
    val data = if (collection.series) api("/x/series/archives", "mid" to mid, "series_id" to collection.id,
        "only_normal" to "true", "sort" to "desc", "pn" to page, "ps" to 30).obj("data")
    else api("/x/polymer/web-space/seasons_archives_list", "mid" to mid, "season_id" to collection.id,
        "sort_reverse" to "false", "page_num" to page, "page_size" to 30).obj("data")
    return data.list("archives").mapNotNull { it.spaceVideo(mid = mid) }
}

internal fun Bili.spaceFolders(mid: String, page: Int): SpaceFolders {
    validMid(mid)
    return parseSpaceFolders(api("/x/v3/fav/folder/created/list", "up_mid" to mid, "pn" to page, "ps" to 20).obj("data"))
}

/** Videos in a public folder; other media types (audio, courses) and removed videos are left out. */
internal fun Bili.spaceFolderVideos(folder: Long, page: Int): List<Entry> {
    require(folder > 0)
    return api("/x/v3/fav/resource/list", "media_id" to folder, "pn" to page, "ps" to 20, "keyword" to "",
        "order" to "mtime", "type" to 0, "tid" to 0, "platform" to "web")
        .obj("data").list("medias").filter { it.optInt("type", 2) == 2 && it.optInt("attr") !in setOf(1, 9) }
        .mapNotNull { it.spaceVideo() }
}

// G5: 专栏、图文、投币与点赞视频、追番追剧、空间搜索. Upstream reads 专栏, 投币, 点赞 and 追番 from App
// endpoints (app.bilibili.com, App-signed); the guest client cannot sign those, so the web
// equivalents are used, as for the lists above.

/**
 * One page of a space list. [more] is false at the end, [hidden] when the owner keeps the list
 * private (the service's privacy code), and [next] is the cursor for the following page where
 * the endpoint pages by offset instead of page number.
 */
data class SpacePage(val items: List<Entry>, val more: Boolean, val hidden: Boolean = false, val next: String = "")

/** The service's "用户隐私设置未公开" code for space lists. */
internal const val SPACE_PRIVATE_CODE = 53013

/**
 * Upstream signs these with WBI although their paths have no /wbi/. [Bili.api] does not sign
 * them yet; the integrator can add `|| path in SPACE_SIGNED_PATHS` to its signing condition.
 */
internal val SPACE_SIGNED_PATHS = setOf("/x/polymer/web-dynamic/v1/opus/feed/space")

/** Route for a dynamic or opus id; the dynamic detail page is another module's "dynamic:" route. */
internal fun spaceDynamicRoute(id: String): String? =
    id.trim().takeIf { it.isNotEmpty() && it.length <= 20 && it.all(Char::isDigit) && it.any { c -> c != '0' } }
        ?.let { "dynamic:$it" }

private const val BV_TABLE = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"

/** av to BV, as upstream IdUtils.av2bv; App-shaped lists give only the aid. */
internal fun aidToBvid(aid: Long): String {
    require(aid > 0)
    val chars = "BV1000000000".toCharArray()
    var index = chars.size - 1
    var rest = ((1L shl 51) or aid) xor 23442827791579L
    while (rest > 0 && index >= 0) {
        chars[index--] = BV_TABLE[(rest % 58).toInt()]
        rest /= 58
    }
    chars[3] = chars[9].also { chars[9] = chars[3] }
    chars[4] = chars[7].also { chars[7] = chars[4] }
    return String(chars)
}

private fun privateList(error: IOException) = error.message?.startsWith("接口 $SPACE_PRIVATE_CODE ") == true

/** Runs [load]; the privacy code becomes an empty hidden page instead of an error. */
private inline fun orHidden(load: () -> SpacePage): SpacePage = try {
    load()
} catch (e: IOException) {
    if (privateList(e)) SpacePage(emptyList(), false, hidden = true) else throw e
}

private fun pageMore(count: Int, page: Int, size: Int, items: List<Entry>) =
    items.isNotEmpty() && (if (count >= 0) page * size < count else items.size >= size)

/** A 专栏 article from the web list (articles) or the App list (item). */
internal fun JSONObject.spaceArticle(): Entry? {
    val id = optLong("id").takeIf { it > 0 } ?: return null
    val image = optJSONArray("image_urls")?.optString(0).orEmpty().ifBlank { str("banner_url") }
        .ifBlank { optJSONArray("origin_image_urls")?.optString(0).orEmpty() }.https()
    val stats = obj("stats")
    val info = listOfNotNull(stats.number("view").takeIf { it >= 0 }?.let { "${spaceCount(it)} 阅读" },
        stats.number("like").takeIf { it > 0 }?.let { "${spaceCount(it)} 点赞" }).joinToString(" · ")
    val author = obj("author")
    return Entry("article:$id", str("title").clean().ifBlank { "专栏 cv$id" }, image,
        author.str("name"), author.str("mid"), info)
}

internal fun parseSpaceArticles(data: JSONObject, page: Int, size: Int): SpacePage {
    val list = data.optJSONArray("articles") ?: data.optJSONArray("item")
    val items = list.objects().mapNotNull { it.spaceArticle() }
    return SpacePage(items, pageMore(data.optInt("count", -1), page, size, items))
}

/** 图文 (opus) feed item: opus_id, content, cover.url, stat.like, jump_url. */
internal fun JSONObject.spaceOpus(by: String = "", mid: String = ""): Entry? {
    val fromUrl = Regex("""(?:https?:)?//(?:www|m)\.bilibili\.com/opus/(\d+)""")
        .find(str("jump_url"))?.groupValues?.get(1).orEmpty()
    val route = spaceDynamicRoute(str("opus_id")) ?: spaceDynamicRoute(fromUrl) ?: return null
    val text = str("content").trim().ifBlank { str("title").trim() }.ifBlank { "图文" }
    val likes = obj("stat").str("like").trim()
    return Entry(route, text.take(200), obj("cover").str("url").https(), by, mid,
        if (likes.isEmpty() || likes == "0") "" else "$likes 点赞")
}

internal fun parseSpaceOpus(data: JSONObject, by: String = "", mid: String = ""): SpacePage {
    val items = data.list("items").mapNotNull { it.spaceOpus(by, mid) }
    val next = data.str("offset")
    return SpacePage(items, data.optBoolean("has_more") && next.isNotEmpty(), next = next)
}

/** Video from a web list (bvid) or an App list (param or aid only). */
private fun JSONObject.spaceArc(): Entry? {
    spaceVideo()?.let { return it }
    val aid = optLong("aid").takeIf { it > 0 } ?: str("param").toLongOrNull()?.takeIf { it > 0 } ?: return null
    return JSONObject(toString()).put("bvid", aidToBvid(aid)).spaceVideo()
}

/** 投币 / 点赞 videos: web data is a list or {list}, App data is {item}. Removed videos are left out. */
internal fun parseSpaceArcs(response: JSONObject): SpacePage {
    val data = response.opt("data")
    val list: JSONArray? = when (data) {
        is JSONArray -> data
        is JSONObject -> data.optJSONArray("list") ?: data.optJSONArray("item")
        else -> null
    }
    val items = list.objects().filter { it.optInt("state", 0) >= 0 }.mapNotNull { it.spaceArc() }.distinctBy { it.id }
    return SpacePage(items, false)
}

/** 追番 / 追剧 follow list entry. */
internal fun JSONObject.spaceSeason(): Entry? {
    val id = optLong("season_id").takeIf { it > 0 } ?: return null
    val progress = obj("new_ep").str("index_show").ifBlank { str("progress") }
    return Entry("ss:$id", str("title").clean().ifBlank { "剧集 $id" }, str("cover").https(),
        str("season_type_name"), "", progress)
}

internal fun parseSpaceSeasons(data: JSONObject, page: Int, size: Int): SpacePage {
    val items = data.list("list").mapNotNull { it.spaceSeason() }
    return SpacePage(items, pageMore(data.optInt("total", -1), page, size, items))
}

/** A dynamic from a feed/space style list, for 空间搜索. Videos and articles open natively. */
internal fun JSONObject.spaceDynamic(mid: String = ""): Entry? {
    val modules = obj("modules")
    val author = modules.obj("module_author")
    val dynamic = modules.obj("module_dynamic")
    val major = dynamic.obj("major")
    val archive = major.obj("archive")
    val article = major.obj("article")
    val opus = major.obj("opus")
    val route = videoId(archive.str("bvid"))
        ?: article.optLong("id").takeIf { it > 0 }?.let { "article:$it" }
        ?: spaceDynamicRoute(str("id_str"))
        ?: return null
    val text = dynamic.obj("desc").str("text").trim()
        .ifBlank { opus.obj("summary").str("text").trim() }
        .ifBlank { opus.str("title").trim() }
        .ifBlank { archive.str("title").clean() }
        .ifBlank { article.str("title").clean() }
        .ifBlank { if (optJSONObject("orig") != null) "转发动态" else "" }
    if (text.isBlank()) return null
    val image = archive.str("cover").ifBlank { opus.list("pics").firstOrNull()?.str("url").orEmpty() }
        .ifBlank { major.obj("draw").list("items").firstOrNull()?.str("src").orEmpty() }
        .ifBlank { article.optJSONArray("covers")?.optString(0).orEmpty() }.https()
    return Entry(route, text.take(200), image, author.str("name"), author.str("mid").ifBlank { mid },
        author.str("pub_time"))
}

internal fun parseSpaceDynamics(data: JSONObject, mid: String = ""): SpacePage {
    val items = data.list("items").mapNotNull { it.spaceDynamic(mid) }
    val next = data.str("offset")
    return SpacePage(items, data.optBoolean("has_more") && items.isNotEmpty(), next = next)
}

/** 专栏: /x/space/wbi/article (web counterpart of upstream App /x/v2/space/article). */
internal fun Bili.spaceArticles(mid: String, page: Int): SpacePage {
    validMid(mid)
    val size = 12
    return parseSpaceArticles(api("/x/space/wbi/article", "mid" to mid, "pn" to page, "ps" to size,
        "sort" to "publish_time", *webSpaceParams()).obj("data"), page, size)
}

/** 图文: offset-paged opus feed; [offset] is the previous page's [SpacePage.next]. */
internal fun Bili.spaceOpus(mid: String, page: Int, offset: String, by: String = ""): SpacePage {
    validMid(mid)
    return parseSpaceOpus(api("/x/polymer/web-dynamic/v1/opus/feed/space", "host_mid" to mid,
        "page" to page, "offset" to offset, "type" to "all", "web_location" to "333.1387").obj("data"), by, mid)
}

/** 投币视频 (web /x/space/coin/video); hidden when the user keeps it private. */
internal fun Bili.spaceCoinVideos(mid: String): SpacePage {
    validMid(mid)
    return orHidden { parseSpaceArcs(api("/x/space/coin/video", "vmid" to mid)) }
}

/** 点赞视频 (web /x/space/like/video); hidden when the user keeps it private. */
internal fun Bili.spaceLikedVideos(mid: String): SpacePage {
    validMid(mid)
    return orHidden { parseSpaceArcs(api("/x/space/like/video", "vmid" to mid)) }
}

/** 追番 ([cinema] false) or 追剧 ([cinema] true) follow list. */
internal fun Bili.spaceSeasons(mid: String, cinema: Boolean, page: Int): SpacePage {
    validMid(mid)
    val size = 15
    return orHidden {
        parseSpaceSeasons(api("/x/space/bangumi/follow/list", "type" to (if (cinema) 2 else 1),
            "follow_status" to 0, "vmid" to mid, "pn" to page, "ps" to size).obj("data"), page, size)
    }
}

/** 空间搜索 · 视频: the submissions endpoint with a keyword, as upstream searchArchive. */
internal fun Bili.spaceSearchVideos(mid: String, keyword: String, page: Int): SpacePage {
    validMid(mid)
    val term = keyword.trim()
    require(term.isNotEmpty())
    val size = 30
    val data = api("/x/space/wbi/arc/search", "mid" to mid, "ps" to size, "tid" to 0, "pn" to page,
        "keyword" to term, "order" to "pubdate", "order_avoided" to "true", *webSpaceParams()).obj("data")
    val items = data.obj("list").list("vlist").mapNotNull { it.spaceVideo(mid = mid) }
    return SpacePage(items, pageMore(data.obj("page").optInt("count", -1), page, size, items))
}

/** 空间搜索 · 动态, as upstream dynSearch; [offset] is the previous page's [SpacePage.next]. */
internal fun Bili.spaceSearchDynamics(mid: String, keyword: String, page: Int, offset: String): SpacePage {
    validMid(mid)
    val term = keyword.trim()
    require(term.isNotEmpty())
    return parseSpaceDynamics(api("/x/polymer/web-dynamic/v1/feed/space/search", "host_mid" to mid,
        "page" to page, "offset" to offset, "keyword" to term,
        "features" to "itemOpusStyle,listOnlyfans,onlyfansQaCard", "web_location" to "333.1387").obj("data"), mid)
}

// ---- 主页 (upstream member_home): the App space summary, read without App signing as upstream does ----

/**
 * One block of the 主页 tab. [key] names the list it previews ("videos", "favorites", "coins", "likes",
 * "opus", "audio", "comic", "seasons"); [count] is the list's total as the service reports it.
 */
data class SpaceHomeSection(val key: String, val title: String, val count: Int, val items: List<Entry>)

/** The 主页 blocks that have items, in upstream order. */
data class SpaceHome(val sections: List<SpaceHomeSection>)

private fun JSONObject.homeBlock(key: String) = optJSONObject(key) ?: JSONObject()

internal fun parseSpaceHome(data: JSONObject, mid: String): SpaceHome {
    fun section(key: String, title: String, block: JSONObject, parse: (JSONObject) -> Entry?): SpaceHomeSection? {
        val items = block.list("item").mapNotNull(parse).distinctBy { it.id }
        if (items.isEmpty()) return null
        return SpaceHomeSection(key, title, block.optInt("count", items.size).coerceAtLeast(items.size), items)
    }
    val folder: (JSONObject) -> Entry? = { item ->
        val id = item.number("media_id").takeIf { it > 0 } ?: item.number("id").takeIf { it > 0 }
        id?.let {
            Entry("folder:$it", item.str("title").clean().ifBlank { "收藏夹" }, item.str("cover").https(),
                info = item.number("media_count").takeIf { count -> count >= 0 }?.let { count -> "$count 个内容" }.orEmpty())
        }
    }
    val season: (JSONObject) -> Entry? = { item ->
        (item.str("param").toLongOrNull() ?: item.optLong("season_id")).takeIf { it > 0 }?.let {
            Entry("ss:$it", item.str("title").clean().ifBlank { "剧集 $it" }, item.str("cover").https())
        }
    }
    val video: (JSONObject) -> Entry? = { it.spaceArc()?.let { entry -> if (entry.mid.isEmpty()) entry.copy(mid = mid) else entry } }
    return SpaceHome(listOfNotNull(
        section("videos", "视频", data.homeBlock("archive"), video),
        section("favorites", "收藏", data.homeBlock("favourite2"), folder),
        section("coins", "最近投币的视频", data.homeBlock("coin_archive")) { it.spaceArc() },
        section("likes", "最近点赞的视频", data.homeBlock("like_archive")) { it.spaceArc() },
        section("opus", "图文", data.homeBlock("article")) { it.spaceArticle() },
        section("audio", "音频", data.homeBlock("audios")) { it.spaceAudio() },
        section("comic", "漫画", data.homeBlock("comic")) { it.spaceComic() },
        section("seasons", "追番", data.homeBlock("season"), season),
    ))
}

/** 主页: app.bilibili.com/x/v2/space, which upstream reads without App signing. */
internal fun Bili.spaceHome(mid: String): SpaceHome {
    validMid(mid)
    return parseSpaceHome(api("https://app.bilibili.com/x/v2/space", "build" to 8430300, "version" to "8.43.0",
        "c_locale" to "zh_CN", "channel" to "master", "mobi_app" to "android", "platform" to "android",
        "s_locale" to "zh_CN", "statistics" to """{"appId":1,"platform":3,"version":"8.43.0","abtest":""}""",
        "vmid" to mid).obj("data"), mid)
}
