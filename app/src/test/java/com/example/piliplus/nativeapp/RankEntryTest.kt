package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal const val HOME_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
private const val PGC = """{"title":"剧集","url":"//www.bilibili.com/bangumi/play/ep77?from=rank","new_ep":{"index_show":"更新至第9集"},"stat":{"view":314,"follow":42}}"""

class RankApp : TestApp() {
    val requests = CopyOnWriteArrayList<HttpUrl>()
    @Volatile var seasonFixture: ((String) -> String?)? = null
    @Volatile var fixture: ((String) -> String?)? = null
    override val api = Bili { raw ->
        val url = raw.toHttpUrl()
        requests += url
        val rid = url.queryParameter("rid")
        val type = url.queryParameter("season_type")
        when {
            url.encodedPath.endsWith("/nav") -> HOME_NAV
            "/feed/rcmd" in raw -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            rid != null -> fixture?.invoke(rid)
                ?: """{"code":0,"data":{"list":[${VIDEO.replace("测试投稿","投稿$rid")}]}}"""
            type != null -> seasonFixture?.invoke(type) ?: run {
                val root = if (type == "1") "result" else "data"
                """{"code":0,"$root":{"list":[${PGC.replace("剧集","剧集$type")}]}}"""
            }
            "/view/web/season" in raw -> """{"code":0,"result":{"season_id":99,"title":"榜单详情","episodes":[{"id":77,"title":"番外"}]}}"""
            "/view?" in raw -> """{"code":0,"data":$VIDEO}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RankApp::class, qualifiers = "w411dp-h850dp")
class RankEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as RankApp
    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text).assertIsDisplayed()
    }
    private fun start() {
        see("测试投稿")
        rule.onNodeWithText("分区").performClick()
        see("投稿0")
    }
    private fun pick(rank: Rank) {
        val tab = rule.onNodeWithTag("rank-" + rank.name)
        tab.performScrollTo().assertIsDisplayed().performClick()
        tab.assertIsSelected()
    }

    @Test fun allTabsInOrderUseExactSignedRoutesAndDistinctEnvelopes() {
        start()
        val labels = "全站 番剧 国创 动画 音乐 舞蹈 游戏 知识 科技 运动 汽车 美食 动物 鬼畜 时尚 娱乐 影视 记录 电影 剧集 综艺".split(" ")
        val ids = listOf(0,-1,-4,1005,1003,1004,1008,1010,1012,1018,1013,1020,1024,1007,1014,1002,1001,-3,-2,-5,-7)
        assertEquals(labels, Rank.entries.map { it.label })
        ids.forEachIndexed { index, id ->
            val rank = Rank.entries[index]
            if (index != 0) pick(rank)
            see(if (id < 0) "剧集${-id}" else "投稿$id")
            rule.onNodeWithTag("rank-" + rank.name).assertTextEquals(labels[index]).assertIsSelected()
            val request = app.requests.last { "/rank" in it.encodedPath }
            assertEquals("api.bilibili.com", request.host)
            assertTrue(request.isHttps)
            assertNotNull(request.queryParameter("w_rid"))
            assertNotNull(request.queryParameter("wts"))
            if (id < 0) {
                assertEquals(if (id == -1) "/pgc/web/rank/list" else "/pgc/season/rank/web/list", request.encodedPath)
                assertEquals("3", request.queryParameter("day"))
                assertEquals((-id).toString(), request.queryParameter("season_type"))
                assertNull(request.queryParameter("rid"))
                see("更新至第9集")
                see("314 播放 · 42 追剧")
            } else {
                assertEquals("/x/web-interface/ranking/v2", request.encodedPath)
                assertEquals(id.toString(), request.queryParameter("rid"))
                assertEquals("all", request.queryParameter("type"))
                assertNull(request.queryParameter("season_type"))
            }
        }
        see("剧集7").performClick()
        see("榜单详情")
        assertTrue(app.requests.any { it.queryParameter("ep_id") == "77" })
        rule.onNodeWithContentDescription("返回").performClick()
        see("剧集7")
        rule.onNodeWithTag("rank-VARIETY").assertIsDisplayed().assertIsSelected()
        assertEquals(21, app.requests.count { "/rank" in it.encodedPath })
    }

    @Test fun bothSeriesEndpointsRejectErrorsAndWrongEnvelopesBeforeRetry() {
        start()
        for ((rank, season) in listOf(Rank.ANIME to "1", Rank.TV to "5")) {
            val wrong = if (season == "1") "data" else "result"
            val expected = if (season == "1") "result" else "data"
            var calls = 0
            app.seasonFixture = { type ->
                if (type != season) null else when (++calls) {
                    1 -> """{"code":-101,"$expected":{"list":[$PGC]}}"""
                    2 -> """{"code":0,"$wrong":{"list":[$PGC]}}"""
                    3 -> """{"code":0,"$expected":{"list":[]}}"""
                    else -> null
                }
            }
            pick(rank)
            see("接口 -101 · 需要登录")
            rule.onNodeWithText("更新至第9集").assertDoesNotExist()
            see("重试").performClick()
            see("数据格式异常，暂时无法显示")
            rule.onNodeWithText("更新至第9集").assertDoesNotExist()
            see("重试").performClick()
            see("暂无内容")
            see("重试").performClick()
            see("剧集$season")
            assertEquals(4, calls)
            assertEquals(4, app.requests.count { it.queryParameter("season_type") == season })
            assertFalse(app.requests.any { it.queryParameter("ep_id") != null })
        }
    }

    @Test fun pullRefreshAndCardBlockAreScopedToUserVideos() {
        start()
        app.fixture = { rid -> if (rid == "0") """{"code":0,"data":{"list":[$VIDEO]}}""" else null }
        rule.onNodeWithTag("rank-grid").performTouchInput { swipeDown() }
        see("测试投稿")
        rule.onNodeWithContentDescription("更多操作").performClick()
        see("屏蔽：测试作者").performClick()
        see("暂无内容")
        assertEquals(setOf(42L), RcmdRules.read(app.prefs).blockedUps)
        see("重试").performClick()
        rule.waitUntil(UI_WAIT) {
            rule.waitForIdle()
            app.requests.count { it.queryParameter("rid") == "0" } == 3
        }
        see("暂无内容")
        rule.onNodeWithText("测试投稿").assertDoesNotExist()
        pick(Rank.ANIME)
        see("剧集1")
    }

    @Test fun retryEmptyRefreshAndFilterAcrossCategories() {
        var attempt = 0
        app.prefs.edit().putString(PREF_ZONE_WORDS, "禁区").putInt(PREF_RCMD_DURATION, 120).apply()
        app.fixture = { rid ->
            if (rid != "1008") null else when (++attempt) {
                1 -> """{"code":-352}"""
                2 -> """{"code":0,"data":{"list":[]}}"""
                3 -> """{"code":0,"data":{"list":[null,{},{"bvid":"BV1234567890","title":"隐藏","tname":"禁区"},$VIDEO,$VIDEO]}}"""
                else -> null
            }
        }
        start()
        pick(Rank.GAME)
        see("接口 -352 · 服务限制了本次访问，请稍后重试")
        see("重试").performClick()
        see("暂无内容")
        see("重试").performClick()
        see("测试投稿")
        rule.onNodeWithText("隐藏").assertDoesNotExist()
        see("刷新").performClick()
        see("投稿1008")
        assertEquals(4, attempt)
        rule.onNodeWithText("分区").performClick()
        rule.onNodeWithTag("rank-GAME").assertIsSelected()
        see("投稿1008")
        assertEquals(5, attempt)
    }

    @Test fun switchingCancelsOldLoadAndLateCompletionCannotOverwriteNewRank() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        app.fixture = { rid ->
            if (rid == "1003") {
                started.countDown()
                try { release.await(UI_WAIT, TimeUnit.MILLISECONDS) }
                catch (_: InterruptedException) { cancelled.countDown(); release.await(UI_WAIT, TimeUnit.MILLISECONDS) }
                finally { done.countDown() }
            }
            null
        }
        try {
            start()
            pick(Rank.MUSIC)
            rule.waitUntil(UI_WAIT) { started.count == 0L }
            pick(Rank.ANIME)
            see("剧集1")
            rule.waitUntil(UI_WAIT) { cancelled.count == 0L }
        } finally { release.countDown() }
        rule.waitUntil(UI_WAIT) { done.count == 0L }
        see("剧集1")
        rule.onNodeWithText("投稿1003").assertDoesNotExist()
        pick(Rank.MUSIC)
        see("投稿1003")
        assertEquals(2, app.requests.count { it.queryParameter("rid") == "1003" })
    }

    @Test fun gridPositionSurvivesVideoBackRankSwitchAndRecreateThenReselectGoesToTop() {
        val rows = (1..45).joinToString(",") {
            """{"bvid":"${aidToBvid(it.toLong())}","title":"长榜$it"}"""
        }
        app.fixture = { if (it == "1005") """{"code":0,"data":{"list":[$rows]}}""" else null }
        start()
        pick(Rank.ANIMATION)
        see("长榜1")
        rule.onNodeWithTag("rank-grid").performScrollToIndex(30)
        see("长榜31").performClick()
        see("视频简介内容")
        rule.onNodeWithContentDescription("返回").performClick()
        see("长榜31")
        pick(Rank.ALL)
        see("投稿0")
        pick(Rank.ANIMATION)
        see("长榜31")
        rule.activityRule.scenario.recreate()
        see("长榜31")
        rule.onNodeWithTag("rank-ANIMATION").assertIsSelected()
        pick(Rank.ANIMATION)
        see("长榜1")
        pick(Rank.ANIMATION)
        rule.waitUntil(UI_WAIT) { app.requests.count { it.queryParameter("rid") == "1005" } == 3 }
        see("长榜1")
    }

    @Config(qualifiers = "w1280dp-h800dp-land")
    @Test fun tabletRanksShowAdjacentCardsAndOpenOnlyTrustedSeriesRedirects() {
        start()
        app.fixture = { """{"code":0,"data":{"list":[
            {"title":"联合投稿","bvid":"BV17x411w7KC","duration":90,"progress":30,
             "owner":{"name":"作者甲","mid":77},"rights":{"is_cooperation":1},
             "stat":{"view":12000,"danmaku":32},"redirect_url":"//www.bilibili.com/bangumi/play/ep77"},
            {"title":"普通投稿","bvid":"BV1234567890","duration":90,"progress":-1,
             "redirect_url":"https://invalid.test/bangumi/play/ep77"}
        ]}}""" }
        pick(Rank.GAME)
        val first = see("联合投稿").getUnclippedBoundsInRoot()
        val second = see("普通投稿").getUnclippedBoundsInRoot()
        assertTrue(first.right < second.left)
        assertEquals(first.top, second.top)
        see("合作")
        see("0:30/1:30")
        see("1.2万 播放 · 32 弹幕")
        see("已看完")
        see("联合投稿").performClick()
        see("榜单详情")
        rule.onNodeWithContentDescription("返回").performClick()
        see("普通投稿").performClick()
        see("视频简介内容")
        assertTrue(app.requests.any { it.queryParameter("bvid") == "BV1234567890" })
        assertEquals(1, app.requests.count { it.queryParameter("ep_id") == "77" })
    }

    @Config(qualifiers = "w320dp-h640dp")
    @Test fun compactScreenKeepsMenuAndBottomCategoryReachable() {
        start()
        rule.onNodeWithContentDescription("更多操作").assertIsDisplayed().performClick()
        see("移除").performClick()
        see("暂无内容")
        pick(Rank.VARIETY)
        see("剧集7")
        see("314 播放 · 42 追剧")
        rule.onNodeWithContentDescription("更多操作").assertDoesNotExist()
        pick(Rank.ALL)
        see("重试").performClick()
        see("投稿0")
    }
}
