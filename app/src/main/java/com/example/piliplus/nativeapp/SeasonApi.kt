package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.io.IOException

internal fun contentRoute(input: String): String? {
    matchRoute(input)?.let { return it }
    videoRoute(input)?.let { return it }
    articleRoute(input)?.let { return it }
    dynamicRoute(input)?.let { return it }
    topicRoute(input)?.let { return it }
    Regex("""https://(?:www|m)\.bilibili\.com/audio/au([1-9]\d{0,17})(?:[/?#].*)?""").matchEntire(input)
        ?.let { return "audio:" + it.groupValues[1] }
    Regex("""https://music\.bilibili\.com/(?:pc/|h5/)?(?:h5-)?music-detail\?(?:.*&)?music_id=(MA[A-Za-z0-9_]{1,62})(?:[&#].*)?""")
        .matchEntire(input)?.let { return "music:" + it.groupValues[1] }
    val room = Regex("""https://live\.bilibili\.com/([1-9]\d*)(?:[/?#].*)?""")
        .matchEntire(input)?.groupValues?.get(1)?.toLongOrNull()
    if (room != null) return "live:$room"
    val match = Regex("""(?:https://(?:www|m)\.bilibili\.com/bangumi/play/)?(ss|ep)([1-9]\d*)(?:[/?#].*)?""")
        .matchEntire(input) ?: return null
    val id = match.groupValues[2].toLongOrNull() ?: return null
    return "${match.groupValues[1]}:$id"
}

internal data class Episode(val id: Long, val cid: Long, val title: String, val badge: String, val available: Boolean)
internal data class Chapter(val title: String, val episodes: List<Episode>)
internal data class Season(val entry: Entry, val summary: String, val chapters: List<Chapter>, val siblings: List<Entry>)

internal fun JSONObject.seasonEntry(): Entry? {
    val id = optLong("season_id")
    if (id <= 0) return null
    return Entry("ss:$id", str("title").ifBlank { str("season_title") }.clean().ifBlank { "剧集 $id" },
        str("cover").https(), str("index_show").ifBlank { obj("new_ep").str("desc") })
}

private fun JSONObject.canWatch(): Boolean {
    val rights = obj("rights")
    if (rights.has("can_watch") && rights.optInt("can_watch") != 1) return false
    return try {
        checkAccess()
        rights.checkAccess()
        true
    } catch (_: IOException) { false }
}

internal fun Bili.season(route: String): Season {
    val id = route.substringAfter(':').toLong()
    val byEpisode = route.startsWith("ep:")
    val data = api("/pgc/view/web/season", (if (byEpisode) "ep_id" else "season_id") to id)
        .getJSONObject("result")
    val entry = requireNotNull(data.seasonEntry())
    require(byEpisode || entry.id == route)
    val allowed = data.canWatch() && data.obj("rights").optInt("can_watch") == 1
    fun chapter(group: JSONObject, title: String): Chapter? {
        val episodes = group.list("episodes").mapNotNull { item ->
            val ep = item.optLong("ep_id", item.optLong("id"))
            if (ep <= 0) return@mapNotNull null
            val cid = item.optLong("cid")
            val name = listOf(item.str("title"), item.str("long_title")).filter(String::isNotBlank)
                .joinToString(" · ").ifBlank { item.str("show_title").ifBlank { "EP$ep" } }
            val badge = item.str("badge")
            val available = allowed && cid > 0 && item.optInt("status") == 2 && item.canWatch() &&
                listOf("会员", "付费", "试看", "购买", "限免", "预告").none { it in badge }
            Episode(ep, cid, name, badge, available)
        }.distinctBy { it.id }
        return if (episodes.isEmpty()) null else Chapter(title, episodes)
    }
    val chapters = listOfNotNull(chapter(data, "正片")) + data.list("section").mapNotNull {
        chapter(it, it.str("title").ifBlank { "其他分集" })
    }
    if (byEpisode && chapters.none { group -> group.episodes.any { it.id == id } })
        throw IOException("服务未返回指定分集")
    val siblings = data.list("seasons").mapNotNull { it.seasonEntry() }.distinctBy { it.id }
    return Season(entry, data.str("evaluate"), chapters, siblings)
}

internal fun Bili.episodeUrl(episode: Episode): String {
    if (!episode.available) throw IOException("服务未明确允许公开播放")
    val data = api("/pgc/player/web/v2/playurl", "ep_id" to episode.id, "cid" to episode.cid,
        "qn" to 16, "fnval" to 1, "fnver" to 0).getJSONObject("result")
    val video = data.getJSONObject("video_info")
    data.checkAccess()
    data.obj("arc").checkAccess()
    video.checkAccess()
    val segment = video.list("durl").singleOrNull()
    segment?.checkAccess()
    val url = segment?.str("url").orEmpty()
    if (video.optInt("quality") != 16 || !allowedMedia(url) ||
        video.list("support_formats").any { it.optInt("quality") == 16 && !it.canWatch() })
        throw IOException("服务未提供可用的公开单段视频")
    return url
}
