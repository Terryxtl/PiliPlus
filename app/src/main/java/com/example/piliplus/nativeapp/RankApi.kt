package com.example.piliplus.nativeapp

import org.json.JSONObject

// lib/models/common/rank_type.dart. Preserve server order and keep season types separate from RIDs.
internal enum class Rank(val label: String, val rid: Int? = null, val season: Int? = null) {
    ALL("全站", 0), ANIME("番剧", season = 1), GUOCHUANG("国创", season = 4),
    ANIMATION("动画", 1005), MUSIC("音乐", 1003), DANCE("舞蹈", 1004),
    GAME("游戏", 1008), KNOWLEDGE("知识", 1010), TECH("科技", 1012),
    SPORT("运动", 1018), CAR("汽车", 1013), FOOD("美食", 1020),
    ANIMAL("动物", 1024), KICHIKU("鬼畜", 1007), FASHION("时尚", 1014),
    ENTERTAINMENT("娱乐", 1002), FILM("影视", 1001), DOCUMENTARY("记录", season = 3),
    MOVIE("电影", season = 2), TV("剧集", season = 5), VARIETY("综艺", season = 7)
}

private const val UGC_RANK = "/x/web-interface/ranking/v2"
private const val ANIME_RANK = "/pgc/web/rank/list"
private const val SEASON_RANK = "/pgc/season/rank/web/list"
internal val RANK_PATHS = setOf(UGC_RANK, ANIME_RANK, SEASON_RANK)

// Keep transient ranking fields out of the user's local library. A redirected
// video still uses its original BV as the menu, block and lazy list identity.
internal data class RankRow(
    val entry: Entry,
    val route: String = entry.id,
    val published: String = "",
    val badge: String = "",
    val time: String? = null,
    val progress: Float? = null
)

internal fun Bili.rank(rank: Rank, rules: RcmdRules) = rankRows(rank, rules).map { it.entry }

internal fun Bili.rankRows(rank: Rank, rules: RcmdRules): List<RankRow> {
    val response = if (rank.rid != null) api(UGC_RANK, "rid" to rank.rid, "type" to "all")
    else api(if (rank.season == 1) ANIME_RANK else SEASON_RANK,
        "day" to 3, "season_type" to requireNotNull(rank.season))
    val rows = response.getJSONObject(if (rank.season == 1) "result" else "data").getJSONArray("list").objects()
    return if (rank.rid != null) videoRows(rows, rules)
    else rows.mapNotNull { it.rankedSeries() }.distinctBy { it.id }.map { RankRow(it) }
}

internal fun rankedVideos(rows: List<JSONObject>, rules: RcmdRules) = videoRows(rows, rules).map { it.entry }

private fun videoRows(rows: List<JSONObject>, rules: RcmdRules) = rows.mapNotNull { row ->
    val id = videoId(row.str("bvid")) ?: return@mapNotNull null
    val owner = row.obj("owner")
    val stat = row.obj("stat")
    val view = stat.optLong("view", -1)
    val title = row.str("title").clean().ifBlank { id }
    if (rules.blocksRank(owner.optLong("mid"), title, row.str("tname"), stat.optLong("like", -1), view))
        return@mapNotNull null
    val duration = row.optInt("duration").coerceAtLeast(0)
    val watched = row.optInt("progress").let { if (it == -1) -1 else it.coerceIn(0, duration) }
    val time = when {
        watched == -1 -> "已看完"
        watched > 0 -> "${favDuration(watched)}/${favDuration(duration)}"
        else -> favDuration(duration)
    }
    val progress = when {
        watched == -1 -> 1f
        watched > 0 -> watched.toFloat() / duration
        else -> null
    }
    val badge = when {
        !row.obj("charging_pay").isNull("level") -> "充电专属"
        row.obj("rights").optInt("is_cooperation") == 1 -> "合作"
        else -> row.str("pgc_label")
    }
    val entry = Entry(id, title, articleImage(row.str("pic")).orEmpty(), owner.str("name"), owner.str("mid"),
        stat.counts("danmaku", "弹幕"))
    RankRow(entry, seriesRoute(row.str("redirect_url")) ?: id,
        replyTime(row.optLong("pubdate")), badge, time, progress)
}.distinctBy { it.entry.id }

private fun JSONObject.counts(key: String, label: String) =
    listOf("view" to "播放", key to label).mapNotNull { (field, unit) ->
        optLong(field, -1).takeIf { it >= 0 }?.let { "${countText(it)} $unit" }
    }.joinToString(" · ")

private fun seriesRoute(raw: String): String? {
    val url = raw.trim()
    if (url.isEmpty()) return null
    return (if (url.startsWith("bilibili:")) incomingRoute(url) else contentRoute(url.https().ifEmpty { url }))
        ?.takeIf { it.startsWith("ep:") || it.startsWith("ss:") }
}

private fun JSONObject.rankedSeries(): Entry? {
    val target = seriesRoute(str("url"))
        ?: str("season_id").positiveId()?.let { "ss:$it" }
        ?: return null
    return Entry(target, str("title").clean().ifBlank { return null }, articleImage(str("cover")).orEmpty(),
        obj("new_ep").str("index_show").ifBlank { str("index_show") }, info = obj("stat").counts("follow", "追剧"))
}
