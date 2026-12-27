package com.example.piliplus.nativeapp

import android.content.SharedPreferences
import org.json.JSONObject

internal const val SOURCE_PREF = "rcmdSource"
internal enum class RecommendSource(val label: String) {
    APP("App 端"), WEB("Web 端"), DESKTOP("桌面端 / PC");

    companion object {
        // Preserve the native guest Web default and recognize the older two-way setting.
        fun read(prefs: SharedPreferences) = entries.getOrNull(prefs.all[SOURCE_PREF] as? Int ?: -1)
            ?: if (prefs.all["appRcmd"] == true) APP else WEB
    }
}

internal data class FeedReason(val feedback: Boolean, val id: Long, val label: String)
private const val WEB_FEED = "/x/web-interface/wbi/index/top/feed/rcmd"
private const val APP_FEED = "https://app.bilibili.com/x/v2/feed/index"

internal fun Bili.recommendVideos(page: Int, source: RecommendSource = RecommendSource.WEB): List<RcmdVideo> {
    require(page >= 1)
    val index = page - 1
    val response = when (source) {
        RecommendSource.WEB -> api(WEB_FEED, "fresh_idx" to index, "version" to 1, "homepage_ver" to 1,
            "brush" to index, "fresh_type" to 4, "ps" to 20, "feed_version" to "V8")
        RecommendSource.DESKTOP -> api(WEB_FEED, "plat" to 1, "feed_version" to "V1", "ps" to 30,
            "fresh_idx" to index, "fresh_type" to if (index == 0) 0 else 4, "x_num" to 3, "y_num" to 4,
            "pc_wx_install" to 0, "pc_wx_gm_install" to 0)
        // Guest GET only. Do not synthesize app credentials, device fingerprints or session headers.
        RecommendSource.APP -> api(APP_FEED, "idx" to index, "pull" to (index == 0), "column" to 2,
            "platform" to "android", "mobi_app" to "android_i", "c_locale" to "zh_CN", "s_locale" to "zh_CN",
            "disable_rcmd" to 0, "flush" to 8, "force_host" to 2, "https_url_req" to 1, "recsys_mode" to 0)
    }
    val data = response.getJSONObject("data")
    if (source == RecommendSource.APP) return parseAppFeed(data)
    data.getJSONArray("item")
    return parseRecommend(data)
}

private val countPattern = Regex("""([0-9]+(?:\.[0-9]+)?)(万|亿)?""")
private fun feedCount(raw: String): Long {
    val match = countPattern.find(raw.replace(",", "")) ?: return -1
    val scale = when (match.groupValues[2]) { "万" -> 10000; "亿" -> 100000000; else -> 1 }
    val count = (match.groupValues[1].toDoubleOrNull() ?: return -1) * scale
    return if (count < Long.MAX_VALUE.toDouble()) count.toLong() else -1
}

private fun JSONObject.feedReasons(): List<FeedReason> = list("three_point_v2").flatMap { group ->
    val type = group.str("type")
    if (type != "dislike" && type != "feedback") return@flatMap emptyList()
    group.list("reasons").mapNotNull { reason ->
        val id = reason.str("id").positiveId() ?: return@mapNotNull null
        val label = reason.str("name").trim().take(80).ifBlank { return@mapNotNull null }
        FeedReason(type == "feedback", id, label)
    }
}.distinctBy { it.feedback to it.id }.take(30)

internal fun parseAppFeed(data: JSONObject): List<RcmdVideo> = data.getJSONArray("items").objects().mapNotNull { row ->
    if (row.optInt("can_play") != 1 || !row.isNull("ad_info")) return@mapNotNull null
    val args = row.obj("args")
    val player = row.obj("player_args")
    val aid = player.str("aid").positiveId() ?: row.str("param").positiveId() ?: 0L
    val target = when (row.str("card_goto")) {
        "av" -> videoId(row.str("bvid")) ?: dynamicAvToBv(aid)
        "bangumi" -> incomingRoute(row.str("uri"))?.substringBefore('?')?.takeIf { it.startsWith("ss:") || it.startsWith("ep:") }
        else -> null
    } ?: return@mapNotNull null
    val title = row.str("title").clean().ifBlank { return@mapNotNull null }
    val reason = row.str("rcmd_reason")
    val views = feedCount(row.str("cover_left_text_1"))
    val likes = if ("赞" in reason) feedCount(reason) else -1
    val entry = Entry(target, title, row.str("cover").https(),
        args.str("up_name").ifBlank { row.obj("desc_button").str("text") },
        args.str("up_id"), if (views >= 0) "$views 播放" else "")
    RcmdVideo(entry, aid, player.optLong("duration").coerceAtLeast(0), views, likes,
        reason == "已关注" || reason == "新关注", args.str("tname"), row.feedReasons())
}.distinctBy { it.entry.id }
