package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.io.IOException

/** Public pages only. An upstream privacy reply is terminal, including during pagination. */
internal fun Throwable.isSpacePrivate(): Boolean =
    this is IOException && message?.startsWith("接口 $SPACE_PRIVATE_CODE ") == true ||
        this is AccountFailure && message == "请求未完成（$SPACE_PRIVATE_CODE）"

internal fun Throwable.spaceMessage(): String = when {
    isSpacePrivate() -> "该用户未公开这一栏"
    else -> readable()
}

/** Keep the upstream web filters and add regular tlist zones on the native 投稿 tab. */
internal fun spaceZones(list: JSONObject): List<ArchiveTag> {
    val zones = list.obj("tlist")
    return zones.keys().asSequence().mapNotNull { key ->
        val item = zones.optJSONObject(key) ?: return@mapNotNull null
        val tid = key.toIntOrNull()?.takeIf { it > 0 && it != 196 } ?: return@mapNotNull null
        val name = item.str("name").trim()
        if (name.isEmpty() || item.optInt("tid", tid) != tid) return@mapNotNull null
        ArchiveTag(tid, "", name, item.optInt("count", -1))
    }.sortedWith(compareByDescending<ArchiveTag> { it.count }.thenBy { it.tid }).toList()
}

internal fun Bili.spaceSubscriptions(mid: String, page: Int): SpaceFolders {
    require(mid.toLongOrNull()?.let { it > 0 } == true && page > 0)
    val data = api("/x/v3/fav/folder/collected/list", "up_mid" to mid, "pn" to page,
        "ps" to 20, "platform" to "web").getJSONObject("data")
    return parseSpaceFolders(data)
}

internal fun Bili.spaceMedia(id: Long, season: Boolean, page: Int, order: String = "mtime"): SpacePage {
    require(id > 0 && page > 0 && order in listOf("mtime", "view", "pubtime"))
    val data = if (season) api("/x/space/fav/season/list", "season_id" to id, "pn" to page, "ps" to 20)
    else api("/x/v3/fav/resource/list", "media_id" to id, "pn" to page, "ps" to 20, "keyword" to "",
        "order" to order, "type" to 0, "tid" to 0, "platform" to "web")
    val payload = data.getJSONObject("data")
    if (payload.obj("info").optInt("attr") and 1 != 0) return SpacePage(emptyList(), false, hidden = true)
    val raw = payload.list("medias")
    val items = raw.filter { it.optInt("type", 2) == 2 && it.optInt("attr") !in setOf(1, 9) }
        .mapNotNull { it.spaceVideo() }.distinctBy { it.id }
    return SpacePage(items, raw.isNotEmpty() && payload.optBoolean("has_more", raw.size == 20))
}
