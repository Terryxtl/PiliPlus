package com.example.piliplus.nativeapp

import android.util.Base64
import org.json.JSONObject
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
