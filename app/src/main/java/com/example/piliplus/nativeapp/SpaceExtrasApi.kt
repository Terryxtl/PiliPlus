package com.example.piliplus.nativeapp

import android.util.Base64
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

// H5 · 用户空间扩展: 音频、课程、漫画、舰队、充电排行、网页投稿列表与合集/系列详情.
// Endpoints follow upstream lib/http/member.dart (MemberHttp.spaceAudio, spaceCheese, spaceArchive
// with the comic type, memberGuard, upowerRank, searchArchive, seasonSeriesWeb). All are read-only
// and guest-readable; 充电排行 retries with the signed-in account when the service asks for login.
// 商品橱窗 (spaceShop) is an App-signed JSON POST to mall.bilibili.com; it is sent through the signed-in JSON
// gateway (the guest client only sends GETs), so the list needs an account.

/** One page of an extras list; [more] is false at the end. */
data class ExtrasPage<T>(val items: List<T>, val more: Boolean)

/** A person in 舰队 or 充电排行: [badge] is the guard rank or the days charged. */
data class SpacePerson(val mid: Long, val name: String, val face: String = "", val badge: String = "") {
    val route get() = "user:$mid"
}

/** A 充电 privilege tier from level_info, used as a tab when there is more than one. */
data class UpowerLevel(val type: Int, val name: String, val total: Int)

data class UpowerRank(val people: List<SpacePerson>, val levels: List<UpowerLevel>)

/** A 投稿 filter from slist (special_type, e.g. 充电专属) or tlist["196"] (课程 tid). */
data class ArchiveTag(val tid: Int, val special: String, val name: String, val count: Int) {
    val label get() = if (count >= 0) "$name $count" else name
}

/** One page of the web 投稿 list; [total] is the reported count (-1 if absent). */
data class ArchivePage(val items: List<Entry>, val total: Int, val tags: List<ArchiveTag>)

/** One page of a 合集 or 系列 from the web endpoints; [name] comes from meta where returned. */
data class SeriesPage(val items: List<Entry>, val total: Int, val name: String = "")

/** Web 投稿 orders, as upstream ArchiveOrderTypeWeb. */
internal val ARCHIVE_ORDERS = listOf("pubdate" to "最新发布", "click" to "最多播放", "stow" to "最多收藏")

internal const val EXTRAS_PAGE_SIZE = 30

private val SHANGHAI: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

/** Seconds or milliseconds since the epoch as yyyy-MM-dd in Beijing time; blank when absent. */
internal fun extrasDate(time: Long): String {
    if (time <= 0) return ""
    val millis = if (time > 100_000_000_000L) time else time * 1000
    return SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = SHANGHAI }.format(Date(millis))
}

private fun JSONObject.count(key: String): Long = when (val value = opt(key)) {
    is Number -> value.toLong()
    is String -> value.toLongOrNull() ?: -1
    else -> -1
}

private fun extrasMid(mid: Long) = require(mid > 0) { "无效的用户" }

// Same fingerprint fields as SpaceApi's web space requests (upstream Utils.base64EncodeRandomString).
private fun extrasRandom(min: Int, max: Int): String =
    Base64.encodeToString(Random.nextBytes(Random.nextInt(min, max + 1)), Base64.NO_WRAP).dropLast(2)

private fun extrasWebParams(): Array<Pair<String, Any>> = arrayOf(
    "platform" to "web", "web_location" to "333.1387",
    "dm_img_list" to "[]", "dm_img_str" to extrasRandom(16, 64),
    "dm_cover_img_str" to extrasRandom(32, 128),
    "dm_img_inter" to """{"ds":[],"wh":[0,0,0],"of":[0,0,0]}""",
)

/** Browser routes for items without a native page. Each is https on a bilibili.com host. */
internal fun audioRoute(id: Long) = "audio:$id"
internal fun courseRoute(seasonId: Long) = "https://www.bilibili.com/cheese/play/ss$seasonId"
internal fun comicRoute(id: Long) = "https://manga.bilibili.com/detail/mc$id"
internal fun upowerPayRoute(mid: Long) = "https://member.bilibili.com/mall/upower-pay?mid=$mid&oid=$mid"

/**
 * Standalone route for a 合集 or 系列 detail. [withName] appends the URL-encoded name as a fourth part, so the
 * page title is right before the first page loads (系列 pages never return their name).
 */
internal fun spaceCollectionRoute(mid: Long, collection: SpaceCollection, withName: Boolean = false): String {
    val base = (if (collection.series) "spaceSeries:" else "spaceSeason:") + "$mid:${collection.id}"
    val name = collection.name.trim()
    return if (!withName || name.isEmpty()) base else base + ":" + java.net.URLEncoder.encode(name.take(80), "UTF-8")
}

// ---- 音频 ----

internal fun JSONObject.spaceAudio(): Entry? {
    val id = optLong("id").takeIf { it > 0 } ?: return null
    val stat = optJSONObject("statistic")
    val info = listOfNotNull(
        stat?.count("play")?.takeIf { it >= 0 }?.let { "${spaceCount(it)} 播放" },
        stat?.count("comment")?.takeIf { it >= 0 }?.let { "${spaceCount(it)} 评论" },
        extrasDate(optLong("ctime")).ifBlank { null },
    ).joinToString(" · ")
    return Entry(audioRoute(id), str("title").clean().ifBlank { "音频 au$id" }, str("cover").https(), info = info)
}

internal fun parseSpaceAudio(data: JSONObject, page: Int, size: Int): ExtrasPage<Entry> {
    val items = data.list("data").mapNotNull { it.spaceAudio() }
    val total = data.optInt("totalSize", -1)
    val more = items.isNotEmpty() && (if (total >= 0) page * size < total else items.size >= size)
    return ExtrasPage(items, more)
}

internal fun Bili.spaceAudio(mid: Long, page: Int): ExtrasPage<Entry> {
    extrasMid(mid)
    val size = 20
    return parseSpaceAudio(api("/audio/music-service/web/song/upper", "pn" to page, "ps" to size,
        "order" to 1, "uid" to mid, "web_location" to "333.1387").obj("data"), page, size)
}

// ---- 课程 ----

internal fun JSONObject.spaceCourse(): Entry? {
    val id = optLong("season_id").takeIf { it > 0 } ?: return null
    val marks = optJSONArray("marks")?.let { array -> (0 until array.length()).map { array.optString(it) } }
        .orEmpty().filter { it.isNotBlank() && it != "null" }
    val info = listOfNotNull(str("status").trim().ifBlank { null }, marks.joinToString("|").ifBlank { null })
        .joinToString(" · ")
    return Entry(courseRoute(id), str("title").clean().ifBlank { "课程 ss$id" }, str("cover").https(), info = info)
}

internal fun parseSpaceCourses(data: JSONObject, size: Int): ExtrasPage<Entry> {
    val items = data.list("items").mapNotNull { it.spaceCourse() }
    val page = data.optJSONObject("page")
    val next = if (page != null && page.has("next")) page.optBoolean("next") else items.size >= size
    return ExtrasPage(items, next && items.isNotEmpty())
}

internal fun Bili.spaceCourses(mid: Long, page: Int): ExtrasPage<Entry> {
    extrasMid(mid)
    val size = 30
    return parseSpaceCourses(api("/pugv/app/web/season/page", "pn" to page, "ps" to size, "mid" to mid,
        "web_location" to "333.1387").obj("data"), size)
}

// ---- 漫画 ----

internal fun JSONObject.spaceComic(): Entry? {
    val id = str("param").trim().toLongOrNull()?.takeIf { it > 0 } ?: return null
    val info = listOf(str("styles").trim(), str("label").trim()).filter { it.isNotEmpty() }.joinToString(" · ")
    return Entry(comicRoute(id), str("title").clean().ifBlank { "漫画 mc$id" }, str("cover").https(), info = info)
}

internal fun parseSpaceComics(data: JSONObject, page: Int, size: Int): ExtrasPage<Entry> {
    val items = data.list("item").mapNotNull { it.spaceComic() }
    val total = data.optInt("count", -1)
    val more = items.isNotEmpty() && (if (total >= 0) page * size < total else data.optBoolean("has_next", items.size >= size))
    return ExtrasPage(items, more)
}

/** 漫画: the App space list, which upstream reads without App signing. */
internal fun Bili.spaceComics(mid: Long, page: Int): ExtrasPage<Entry> {
    extrasMid(mid)
    val size = 20
    return parseSpaceComics(api("https://app.bilibili.com/x/v2/space/comic", "vmid" to mid, "pn" to page,
        "ps" to size, "qn" to 32, "mobi_app" to "android", "platform" to "android", "build" to 8430300,
        "c_locale" to "zh_CN", "s_locale" to "zh_CN").obj("data"), page, size)
}

// ---- 舰队 ----

private fun guardName(level: Int) = when (level) {
    1 -> "总督"
    2 -> "提督"
    3 -> "舰长"
    else -> ""
}

internal fun JSONObject.guardPerson(): SpacePerson? {
    val uid = count("uid").takeIf { it > 0 } ?: return null
    return SpacePerson(uid, str("username").clean().ifBlank { "UID $uid" }, str("face").https(),
        guardName(optInt("guard_level")))
}

internal fun parseSpaceGuard(data: JSONObject): ExtrasPage<SpacePerson> {
    val items = data.list("guard_top_list").mapNotNull { it.guardPerson() }
    return ExtrasPage(items, data.optInt("has_more") == 1 && items.isNotEmpty())
}

/** 大航海: the live anchor's guard list; [mid] is the anchor (ruid). */
internal fun Bili.spaceGuard(mid: Long, page: Int): ExtrasPage<SpacePerson> {
    extrasMid(mid)
    return parseSpaceGuard(api("https://api.live.bilibili.com/xlive/app-ucenter/v1/guard/MainGuardCardAll",
        "page" to page, "page_size" to 20, "ruid" to mid).obj("data"))
}

// ---- 充电排行 ----

internal fun parseUpowerRank(data: JSONObject): UpowerRank {
    val people = data.list("rank_info").mapNotNull {
        val mid = it.count("mid").takeIf { id -> id > 0 } ?: return@mapNotNull null
        val days = it.count("day")
        SpacePerson(mid, it.str("nickname").clean().ifBlank { "UID $mid" }, it.str("avatar").https(),
            if (days >= 0) "$days 天" else "")
    }.distinctBy { it.mid }
    val levels = data.list("level_info").mapNotNull {
        if (!it.has("privilege_type")) return@mapNotNull null
        UpowerLevel(it.optInt("privilege_type"), it.str("name").ifBlank { "全部" }, it.optInt("member_total"))
    }
    return UpowerRank(people, levels)
}

private fun upowerQuery(mid: Long, type: Int?): Map<String, Any> = buildMap {
    put("up_mid", mid)
    put("pn", 1)
    put("ps", 100)
    if (type != null) put("privilege_type", type)
    put("mobi_app", "web")
    put("web_location", "333.1196")
}

/** 充电排行 (one page of up to 100, as upstream); [type] picks a privilege tier. */
internal fun Bili.spaceUpowerRank(mid: Long, type: Int? = null): UpowerRank {
    extrasMid(mid)
    val query = upowerQuery(mid, type)
    return parseUpowerRank(api("/x/upower/up/member/rank/v2", *query.toList().toTypedArray()).obj("data"))
}

/** Signed-in read of the same list, for when the service refuses the guest request. */
internal fun AccountApi.spaceUpowerRank(session: Session, mid: Long, type: Int? = null): UpowerRank {
    extrasMid(mid)
    return parseUpowerRank(signed("/x/upower/up/member/rank/v2", session, upowerQuery(mid, type)))
}

// ---- 网页投稿列表 ----

internal fun parseArchiveTags(list: JSONObject): List<ArchiveTag> {
    val special = list.list("slist").mapNotNull {
        val name = it.str("name").trim()
        if (name.isEmpty()) null
        else ArchiveTag(it.optInt("tid"), it.str("special_type"), name, it.optInt("count", -1))
    }
    // Upstream keeps only the 课程 (pugv) bucket from tlist.
    val course = list.obj("tlist").optJSONObject("196")?.let {
        val name = it.str("name").trim().ifBlank { "课程" }
        ArchiveTag(it.optInt("tid", 196), it.str("special_type"), name, it.optInt("count", -1))
    }
    return (special + listOfNotNull(course)).distinctBy { it.tid to it.special }
}

internal fun parseArchivePage(data: JSONObject, mid: Long): ArchivePage {
    val list = data.obj("list")
    val items = list.list("vlist").mapNotNull { it.spaceVideo(mid = mid.toString()) }.distinctBy { it.id }
    return ArchivePage(items, data.obj("page").optInt("count", -1), parseArchiveTags(list))
}

/** 网页投稿: one page by [order] (see [ARCHIVE_ORDERS]), optionally filtered by a [tag]. */
internal fun Bili.spaceArchive(mid: Long, page: Int, order: String, tag: ArchiveTag? = null,
                               includeZones: Boolean = false): ArchivePage {
    extrasMid(mid)
    require(page > 0)
    require(ARCHIVE_ORDERS.any { it.first == order })
    val filter = buildList<Pair<String, Any>> {
        add("tid" to (if (tag == null || tag.special.isNotEmpty()) 0 else tag.tid))
        if (tag != null && tag.special.isNotEmpty()) add("special_type" to tag.special)
    }
    val data = api("/x/space/wbi/arc/search", "mid" to mid, "ps" to EXTRAS_PAGE_SIZE, "pn" to page,
        "order" to order, "order_avoided" to "true", *filter.toTypedArray(), *extrasWebParams()).getJSONObject("data")
    val list = data.getJSONObject("list")
    val result = parseArchivePage(data, mid)
    if (!includeZones) return result
    return result.copy(tags = (result.tags + spaceZones(list)).distinctBy { it.tid to it.special })
}

// ---- 合集 / 系列 网页详情 ----

internal fun parseSeriesPage(data: JSONObject, mid: Long): SeriesPage {
    val items = data.list("archives").mapNotNull { it.spaceVideo(mid = mid.toString()) }.distinctBy { it.id }
    return SeriesPage(items, data.obj("page").optInt("total", -1), data.obj("meta").str("name").clean())
}

/** A 合集 ([series] false) or 系列 page; [reverse] asks for the opposite of the default order. */
internal fun Bili.spaceSeriesPage(mid: Long, id: Long, series: Boolean, page: Int, reverse: Boolean): SeriesPage {
    extrasMid(mid)
    require(id > 0 && page > 0)
    val data = if (series) api("/x/series/archives", "mid" to mid, "series_id" to id,
        "sort" to (if (reverse) "asc" else "desc"), "ps" to EXTRAS_PAGE_SIZE, "pn" to page, "web_location" to "333.1387")
    else api("/x/polymer/web-space/seasons_archives_list", "mid" to mid, "season_id" to id,
        "sort_reverse" to reverse.toString(), "page_size" to EXTRAS_PAGE_SIZE, "page_num" to page,
        "web_location" to "333.1387")
    return parseSeriesPage(data.obj("data"), mid)
}

/** Total pages for [total] items, at least 1. */
internal fun extrasPages(total: Int) = if (total <= 0) 1 else (total + EXTRAS_PAGE_SIZE - 1) / EXTRAS_PAGE_SIZE

// ---- 路由 ----

/** Kinds of `spaceExtra:<kind>:<mid>` and their labels, in menu order. */
internal val SPACE_EXTRA_KINDS = listOf(
    "videos" to "网页投稿", "audio" to "音频", "cheese" to "课程", "comic" to "漫画",
    "guard" to "舰队", "upower" to "充电排行", "shop" to "商品橱窗",
)

internal sealed interface SpaceExtraRoute {
    data class Extra(val kind: String, val mid: Long) : SpaceExtraRoute
    data class Collection(val mid: Long, val id: Long, val series: Boolean, val name: String = "") : SpaceExtraRoute
}

/**
 * Parses `spaceExtra:<kind>:<mid>`, `spaceSeason:<mid>:<id>` and `spaceSeries:<mid>:<id>`; the collection routes
 * may carry a fourth, URL-encoded name part (see [spaceCollectionRoute]).
 */
internal fun parseSpaceExtraRoute(screen: String): SpaceExtraRoute? {
    val parts = screen.split(':')
    val collection = parts.firstOrNull() == "spaceSeason" || parts.firstOrNull() == "spaceSeries"
    if (parts.size != 3 && !(collection && parts.size == 4)) return null
    fun id(text: String) = text.takeIf { it.length <= 19 && it.all(Char::isDigit) }?.toLongOrNull()?.takeIf { it > 0 }
    return when (parts[0]) {
        "spaceExtra" -> {
            val mid = id(parts[2]) ?: return null
            if (SPACE_EXTRA_KINDS.none { it.first == parts[1] }) null else SpaceExtraRoute.Extra(parts[1], mid)
        }
        "spaceSeason", "spaceSeries" -> {
            val mid = id(parts[1]) ?: return null
            val id = id(parts[2]) ?: return null
            val name = parts.getOrNull(3)?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                ?.trim()?.take(80).orEmpty()
            SpaceExtraRoute.Collection(mid, id, parts[0] == "spaceSeries", name)
        }
        else -> null
    }
}

// ---- 商品橱窗 (upstream MemberHttp.spaceShop, member_shop) ----

/** A 商品橱窗 item. [route] is where a tap goes ("" when the item has no usable https link). */
data class ShopItem(
    val id: String, val title: String, val cover: String = "", val price: String = "", val labels: String = "",
    val benefit: String = "", val source: String = "", val route: String = "",
)

/** One page of the 商品橱窗; [next] is the searchAfter cursor for the following page, or null at the end. */
data class ShopPage(val items: List<ShopItem>, val next: Long?, val moreText: String = "", val moreRoute: String = "")

private val shopBilibiliHosts = listOf("bilibili.com", "b23.tv")

/**
 * Where an item's card link opens: bilibili.com (or b23.tv) https pages go to the system browser through
 * open(), any other https page to the in-app browser, and anything else nowhere.
 */
internal fun shopItemRoute(raw: String): String {
    val url = raw.trim().https()
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return ""
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443)) return ""
    val host = uri.host?.lowercase() ?: return ""
    return if (shopBilibiliHosts.any { host == it || host.endsWith(".$it") }) url else webRouteFor(url)
}

internal fun JSONObject.shopItem(): ShopItem? {
    val title = str("title").clean()
    val id = str("contentId").ifBlank { str("itemCode") }
    if (title.isEmpty() || id.isEmpty()) return null
    val price = optJSONObject("netPrice")?.let { net ->
        val amount = net.str("netPrice")
        if (amount.isEmpty()) "" else listOf(net.str("pricePrefix"), net.str("priceSymbol") + amount)
            .filter { it.isNotBlank() }.joinToString(" ")
    }.orEmpty()
    val labels = list("belowLabels").map { it.str("title").trim() }.filter { it.isNotEmpty() }.joinToString("|")
    val benefit = list("benefitInfos").map { it.str("prefix") + it.str("amount") + it.str("suffix") }
        .filter { it.isNotBlank() }.joinToString("|")
    return ShopItem(id, title, obj("cover").str("url").https(), price, labels, benefit,
        str("itemSourceName").trim().let { if (it.isEmpty()) "" else "来自$it" }, shopItemRoute(str("cardUrl")))
}

internal fun parseShopPage(data: JSONObject): ShopPage {
    val items = data.list("data").mapNotNull { it.shopItem() }.distinctBy { it.id }
    val after = data.optLong("nextSearchAfter", -1)
    val next = after.takeIf { data.optBoolean("haveNextPage") && it > 0 && items.isNotEmpty() }
    val more = if (data.optBoolean("showMoreTab")) data.str("showMoreDesc").trim() else ""
    // As upstream, the 查看更多 button opens the page named by clickUrl's own `url` parameter.
    val click = data.str("clickUrl").trim()
    val target = if (shopItemRoute(click).isEmpty()) "" else
        runCatching { android.net.Uri.parse(click).getQueryParameter("url") ?: click }.getOrDefault("")
    val route = if (more.isEmpty() || target.isBlank()) "" else shopItemRoute(target)
    return ShopPage(items, next, if (route.isEmpty()) "" else more, route)
}

private const val SHOP_APP_KEY = "dfca71928277209b"
private const val SHOP_APP_SEC = "b5475a8825547a4fc26c7d518eaaa02e"

/**
 * App signing as upstream AppSign.appSign over [params]: sorted, form-encoded (a key with an empty value has
 * no "="), appsec appended, md5 as `sign`.
 */
internal fun shopSignedQuery(params: Map<String, Any>, seconds: Long): Map<String, Any> =
    memberSignedFields(params, seconds, false)

internal fun memberSignedFields(params: Map<String, Any>, seconds: Long, componentEncoding: Boolean): Map<String, Any> {
    // AppSign uses Uri.encodeComponent. Keep the existing shop form encoding for its callers.
    fun encode(text: String): String {
        val form = java.net.URLEncoder.encode(text, "UTF-8")
        return if (!componentEncoding) form else form.replace("+", "%20").replace("%7E", "~")
            .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")")
    }
    val withKey = params + mapOf("appkey" to SHOP_APP_KEY, "ts" to seconds.toString())
    val text = withKey.toSortedMap().entries.joinToString("&") { (name, value) ->
        val v = value.toString()
        val key = encode(name)
        if (v.isEmpty() && !componentEncoding) key else key + "=" + encode(v)
    }
    val digest = java.security.MessageDigest.getInstance("MD5").digest((text + SHOP_APP_SEC).toByteArray(Charsets.UTF_8))
    return withKey + ("sign" to digest.joinToString("") { "%02x".format(it) })
}

/**
 * 商品橱窗: upstream's JSON POST to mall.bilibili.com with an App-signed query. The signed-in JSON gateway adds the
 * account's csrf to the query, so it is signed too. [after] is the previous page's [ShopPage.next] (0 first).
 */
internal fun AccountApi.spaceShop(session: Session, mid: Long, after: Long = 0,
                                  seconds: Long = System.currentTimeMillis() / 1000): ShopPage {
    extrasMid(mid)
    require(after >= 0)
    val query = shopSignedQuery(mapOf("actionKey" to "appkey", "build" to 8430300, "mVersion" to 309,
        "mallVersion" to 8430300, "statistics" to """{"appId":1,"platform":3,"version":"8.43.0","abtest":""}""",
        "csrf" to session.csrf), seconds) - "csrf"
    val body = JSONObject().put("from", "cps_productTab_$mid").put("searchAfter", after)
        .put("msource", "cps_productTab_$mid").put("pageSize", 8).put("upMid", mid.toString())
    return parseShopPage(signedJson("/community-hub/small_shop/feed/tab/item", session, body, query,
        host = "https://mall.bilibili.com"))
}
