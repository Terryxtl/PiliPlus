package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// Upstream lib/pages/match_info and lib/http/match.dart (MatchHttp.matchInfo, /x/esports/match/info):
// one esports contest with its teams and score, and its comment area (type 27, oid = contest id).

/** Comment area type of a contest, upstream MatchInfoController.replyType. */
internal const val MATCH_REPLY_TYPE = 27

internal data class MatchTeam(val title: String, val logo: String)

/**
 * [status] is upstream contest_status: 1 not started, 2 live, 3 finished.
 * [home] and [away] are null for a contest without teams (home_id / away_id 0); [stime] is in seconds.
 */
internal data class MatchContest(
    val id: Long, val season: String, val seasonLogo: String, val stage: String, val stime: Long,
    val status: Int, val home: MatchTeam?, val away: MatchTeam?, val homeScore: Int, val awayScore: Int,
    val liveRoom: Long,
) {
    val headline get() = listOf(season, stage).filter { it.isNotBlank() }.joinToString("  ")
    val hasTeams get() = home != null && away != null
}

internal fun Bili.matchInfo(cid: Long): MatchContest? {
    require(cid > 0) { "无效的比赛" }
    return api("/x/esports/match/info", "cid" to cid, "platform" to 2).obj("data")
        .optJSONObject("contest")?.let(::parseMatchContest)
}

/** Null when the contest has no id. A side whose team is missing is shown as no team. */
internal fun parseMatchContest(contest: JSONObject): MatchContest? {
    val id = contest.optLong("id").takeIf { it > 0 } ?: return null
    val season = contest.obj("season")
    fun team(idKey: String, key: String): MatchTeam? {
        if (contest.optLong(idKey) == 0L) return null
        val team = contest.optJSONObject(key) ?: return null
        val title = team.str("title").ifBlank { team.str("sub_title") }.ifBlank { return null }
        return MatchTeam(title, matchImage(team.str("logo")))
    }
    return MatchContest(
        id = id, season = season.str("title"), seasonLogo = matchImage(season.str("logo")),
        stage = contest.str("game_stage"), stime = contest.optLong("stime").coerceAtLeast(0),
        status = contest.optInt("contest_status"),
        home = team("home_id", "home_team"), away = team("away_id", "away_team"),
        homeScore = contest.optInt("home_score"), awayScore = contest.optInt("away_score"),
        liveRoom = contest.optLong("live_room").coerceAtLeast(0),
    )
}

/** Upstream prefixes https://i1.hdslb.com to the logo path; full addresses are kept as https. */
internal fun matchImage(raw: String): String = when {
    raw.isBlank() -> ""
    raw.startsWith("/") && !raw.startsWith("//") -> "https://i1.hdslb.com$raw"
    else -> raw.https()
}

/** Score or VS (not started), as upstream. */
internal fun MatchContest.scoreText() = if (status == 1) "VS" else "$homeScore : $awayScore"

/** The line under the score: start time before the contest, date and 已结束 after it, nothing while live. */
internal fun MatchContest.timeText(zone: TimeZone = TimeZone.getDefault()): String {
    if (stime <= 0) return ""
    fun format(pattern: String) = SimpleDateFormat(pattern, Locale.CHINA).apply { timeZone = zone }.format(Date(stime * 1000))
    return when (status) {
        1 -> format("yy-MM-dd HH:mm")
        3 -> format("yyyy-MM-dd") + " 已结束"
        else -> ""
    }
}

private val matchAddress = Regex("""/(\d+)""")

/**
 * Route `match:<id>` for a contest page address, as upstream PiliScheme does for www.bilibili.com
 * links whose first path part (after mobile, h5 or v) is match or game and whose path holds
 * match/data/detail or match/singledata. Null for anything else.
 */
fun matchRoute(url: String): String? {
    val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() != "https" && uri.scheme?.lowercase() != "http") return null
    val host = uri.host?.lowercase() ?: return null
    if (host != "bilibili.com" && !host.endsWith(".bilibili.com")) return null
    val path = uri.path.orEmpty()
    val parts = path.split('/').filter { it.isNotEmpty() }
    val area = if (parts.firstOrNull() in setOf("mobile", "h5", "v")) parts.getOrNull(1) else parts.firstOrNull()
    if (area != "match" && area != "game") return null
    if ("match/data/detail" !in path && "match/singledata" !in path) return null
    val id = matchAddress.find(path)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    return "match:$id"
}
