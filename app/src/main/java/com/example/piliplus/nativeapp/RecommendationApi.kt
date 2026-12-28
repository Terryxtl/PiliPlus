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

internal data class FeedReason(val feedback: Boolean, val id: Long, val label: String,
                               val goto: String = "", val param: Long = 0) {
    val supported get() = param > 0 && goto in setOf("av", "bangumi")
}

internal enum class AppFeedRoute(val path: String) {
    FEED("/x/v2/feed/index"), DISLIKE("/x/feed/dislike"), CANCEL("/x/feed/dislike/cancel")
}

private const val WEB_FEED = "/x/web-interface/wbi/index/top/feed/rcmd"
private const val APP_FEED = "https://app.bilibili.com/x/v2/feed/index"

private fun feedParams(page: Int, source: RecommendSource): Map<String, Any> {
    require(page >= 1)
    val index = page - 1
    return when (source) {
        RecommendSource.WEB -> mapOf("fresh_idx" to index, "version" to 1, "homepage_ver" to 1,
            "brush" to index, "fresh_type" to 4, "ps" to 20, "feed_version" to "V8")
        RecommendSource.DESKTOP -> mapOf("plat" to 1, "feed_version" to "V1", "ps" to 30,
            "fresh_idx" to index, "fresh_type" to if (index == 0) 0 else 4, "x_num" to 3, "y_num" to 4,
            "pc_wx_install" to 0, "pc_wx_gm_install" to 0)
        RecommendSource.APP -> mapOf("idx" to index, "pull" to (index == 0), "column" to 2,
            "platform" to "android", "mobi_app" to "android_i", "c_locale" to "zh_CN", "s_locale" to "zh_CN",
            "disable_rcmd" to 0, "flush" to 8, "force_host" to 2, "https_url_req" to 1, "recsys_mode" to 0)
    }
}

internal fun Bili.recommendVideos(page: Int, source: RecommendSource = RecommendSource.WEB): List<RcmdVideo> {
    val path = if (source == RecommendSource.APP) APP_FEED else WEB_FEED
    return feedRows(source, api(path, *feedParams(page, source).toList().toTypedArray()))
}

// Check the identity before consent. Switching accounts also turns off the old instance's
// opt-in, but queued work still belongs to an expired identity, not to the new user.
private fun Accounts.checkRecommendationOwner(owner: Active) {
    if ((state.value as? Identity.Signed)?.account?.forUse(Purpose.RECOMMEND) !== owner) throw Expired()
    if (!owner.recommendations.value) throw AccountFailure("个性化推荐已关闭")
}

internal suspend fun Accounts.personalFeed(owner: Active, page: Int, source: RecommendSource): List<RcmdVideo> =
    cancellableCalls { started ->
        checkRecommendationOwner(owner)
        if (source == RecommendSource.APP) ensureGrant(owner, Purpose.RECOMMEND, started)
        scopedFor(owner, Purpose.RECOMMEND) { session ->
            checkRecommendationOwner(owner)
            val params = feedParams(page, source)
            val api = observing(started)
            val response = if (source == RecommendSource.APP) {
                api.appFeed(AppFeedRoute.FEED, session, params + mapOf("build" to 8430300, "channel" to "master",
                    "device" to "phone", "fnval" to 976, "fnver" to 0, "fourk" to 1, "qn" to 32))
            } else {
                val query = signedQuery(params, owner.profile.webKey, System.currentTimeMillis() / 1000)
                api.signedRoot("$WEB_FEED?$query", session)
            }
            feedRows(source, response)
        }
    }

internal suspend fun Accounts.feedback(owner: Active, reason: FeedReason, undo: Boolean) {
    require(reason.supported && reason.id > 0)
    cancellableCalls { started ->
        checkRecommendationOwner(owner)
        ensureGrant(owner, Purpose.RECOMMEND, started)
        scopedFor(owner, Purpose.RECOMMEND) { session ->
            checkRecommendationOwner(owner)
            val route = if (undo) AppFeedRoute.CANCEL else AppFeedRoute.DISLIKE
            observing(started).appFeed(route, session, mapOf("goto" to reason.goto, "id" to reason.param,
                (if (reason.feedback) "feedback_id" else "reason_id") to reason.id,
                "build" to 1, "mobi_app" to "android"))
            Unit
        }
    }
}

private fun feedRows(source: RecommendSource, response: JSONObject): List<RcmdVideo> {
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
        reason == "已关注" || reason == "新关注", args.str("tname"), row.feedReasons().map {
            it.copy(goto = row.str("goto"), param = row.str("param").positiveId() ?: 0)
        })
}.distinctBy { it.entry.id }
