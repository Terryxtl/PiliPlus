package com.example.piliplus.nativeapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState

// lib/utils/accounts/api_type.dart. Match the full, static route before adding cookies.
// The web client uses /search/type for both live categories and web-interface for area pages.
private val discoveryPaths = RANK_PATHS + setOf(
    "/x/web-interface/wbi/search/default", "/x/web-interface/suggest",
    "/x/web-interface/wbi/search/all/v2", "/x/web-interface/wbi/search/type",
    "/x/v2/search/trending/ranking", "https://app.bilibili.com/x/v2/search/recommend",
    "/x/space/wbi/arc/search", "/x/polymer/web-dynamic/v1/feed/space/search",
    "/x/web-interface/popular", "/x/web-interface/popular/series/list",
    "/x/web-interface/popular/series/one", "/x/web-interface/popular/precious",
    "/pgc/season/index/result", "/x/web-interface/archive/related",
    "$LIVE_CHAT_HOST/xlive/web-interface/v1/second/getUserRecommend",
    "$LIVE_CHAT_HOST/xlive/web-interface/v1/second/getList", "$LIVE_CHAT_HOST/room/v1/Area/getList"
)
private val roomPaths = setOf(
    "$LIVE_CHAT_HOST/xlive/web-room/v1/index/getH5InfoByRoom",
    "$LIVE_CHAT_HOST/xlive/web-room/v2/index/getRoomPlayInfo",
    "$LIVE_CHAT_HOST/xlive/web-room/v1/dM/gethistory",
    "$LIVE_CHAT_HOST/av/v1/SuperChat/getMessageList"
)

internal fun Purpose.requestPaths(): List<String> = when (this) {
    Purpose.RECOMMEND -> discoveryPaths + setOf("/x/web-interface/wbi/index/top/feed/rcmd") +
        AppFeedRoute.entries.map { "https://app.bilibili.com" + it.path }
    Purpose.HISTORY -> roomPaths + setOf(LIVE_DANMU_INFO, "$LIVE_CHAT_HOST/xlive/web-room/v1/index/getInfoByUser",
        "$LIVE_CHAT_HOST/xlive/app-ucenter/v1/like_info_v3/like/likeReportV3",
        "/x/player/wbi/v2", "/x/click-interface/web/heartbeat", "/pgc/view/web/season/user/status",
        "/pugv/view/web/season")
    Purpose.VIDEO -> setOf("/x/player/wbi/playurl", "/ogv/player/playview", "/pgc/player/web/v2/playurl", "/x/tv/playurl",
        "/pgc/view/web/season", "/pugv/view/web/season", "/pugv/player/web/playurl")
}.sorted()

internal data class PurposeReader(
    val app: PiliApp, val purpose: Purpose?, val owner: Active?,
    private val consent: Any? = owner?.personalization
) {
    // Keep a consent marker in the word cache, never an Active or Session.
    val cacheKey: Any? get() = consent

    suspend fun <T> read(load: Bili.() -> T): T {
        if (owner == null) return app.api.guest(load)
        fun allowed() {
            if (app.prefs.getBoolean("private", false) ||
                (purpose == Purpose.RECOMMEND && (consent == null || owner.personalization !== consent)))
                throw AccountFailure("账号授权已更改，请刷新")
        }
        return cancellableCalls { started ->
            app.accounts.scopedFor(owner, purpose) { session ->
                allowed()
                val gateway = observing(started)
                val result = Bili(owner.profile.webKey) { path, params ->
                    require(when (purpose) {
                        Purpose.RECOMMEND -> path in discoveryPaths
                        Purpose.HISTORY -> path in roomPaths
                        null -> path == "$LIVE_CHAT_HOST/xlive/general-interface/v1/rank/queryContributionRank"
                        Purpose.VIDEO -> false
                    }) { "此用途不允许该请求" }
                    val host = if (path.startsWith("https://")) "https://" +
                        path.removePrefix("https://").substringBefore('/') else null
                    allowed()
                    gateway.signedRoot(path.removePrefix(host.orEmpty()) + "?" + params, session, host = host)
                }.load()
                allowed()
                result
            }
        }
    }

    suspend fun play(id: Long, quality: Int): LivePlay {
        val result = read { livePlay(id, quality) }
        if (owner != null && result.lines.any { !owner.session.mediaUrl(it.url) })
            throw AccountFailure("直播地址不受信任")
        return result
    }
}

internal fun PiliApp.reader(identity: Identity, purpose: Purpose?): PurposeReader {
    val main = (identity as? Identity.Signed)?.account
    val owner = if (prefs.getBoolean("private", false)) null else when (purpose) {
        Purpose.RECOMMEND -> identity.forUse(purpose)?.takeIf { it.recommendations.value }
        // Existing installs have never authorized authenticated room playback by default.
        Purpose.HISTORY -> identity.forUse(purpose)?.takeIf { main == null || main.explicit(purpose) }
        null -> main
        Purpose.VIDEO -> error("请使用视频取流接口")
    }
    return PurposeReader(this, purpose, owner)
}

@Composable
internal fun purposeReader(purpose: Purpose? = Purpose.RECOMMEND): PurposeReader {
    val app = LocalApp.current
    return app.reader(app.accounts.state.collectAsState().value, purpose)
}

@Composable
internal fun liveViewer(): Active? {
    val app = LocalApp.current
    val identity = app.accounts.state.collectAsState().value
    return if (app.prefs.getBoolean("private", false)) null else identity.forUse(Purpose.HISTORY)
}
