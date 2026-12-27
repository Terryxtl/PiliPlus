package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val APP_CARD = """{"card_goto":"av","can_play":1,"title":"客户端投稿","param":"170001",
    "player_args":{"aid":170001,"duration":90},"args":{"up_name":"作者","up_id":4242,"tname":"舞蹈"},
    "cover_left_text_1":"1.2万","rcmd_reason":"320人赞",
    "three_point_v2":[{"type":"feedback","reasons":[{"id":4,"name":"内容不符"}]},
        {"type":"dislike","reasons":[{"id":4,"name":"看过了"},{"id":4,"name":"重复"},{}]}]}"""

class RecommendationApp : TestApp() {
    val requests = CopyOnWriteArrayList<HttpUrl>()
    val desktopCancelled = CountDownLatch(1)
    @Volatile var desktopGate: CountDownLatch? = null
    @Volatile var restrict = false
    @Volatile var webResult: String? = null
    override val api = Bili { raw ->
        val url = raw.toHttpUrl()
        requests += url
        when {
            url.encodedPath.endsWith("/nav") -> HOME_NAV
            url.host == "app.bilibili.com" && restrict -> """{"code":-403}"""
            url.host == "app.bilibili.com" -> """{"code":0,"data":{"items":[$APP_CARD]}}"""
            url.queryParameter("feed_version") == "V1" -> {
                try { desktopGate?.await(UI_WAIT, TimeUnit.MILLISECONDS) }
                catch (cancelled: InterruptedException) { desktopCancelled.countDown(); throw cancelled }
                val index = url.queryParameter("fresh_idx")!!.toInt()
                """{"code":0,"data":{"item":[{"bvid":"${aidToBvid(index + 1L)}","title":"桌面投稿$index","goto":"av"}]}}"""
            }
            "/feed/rcmd" in raw -> webResult ?: """{"code":0,"data":{"item":[$VIDEO]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RecommendationApp::class, qualifiers = "w411dp-h850dp")
class RecommendationEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as RecommendationApp
    private fun see(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onNodeWithText(text)
    }

    private fun choose(source: RecommendSource) {
        rule.onNodeWithText("我的").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        see("推荐与动态过滤").performScrollTo().performClick()
        see("首页推荐来源").performClick()
        see(source.label).performClick()
        see(source.label + " · 游客请求").assertIsDisplayed()
        repeat(2) { rule.onNodeWithContentDescription("返回").performClick() }
        rule.onNodeWithText("首页").performClick()
    }

    @Test fun changingSourceWhileDesktopIsPendingCancelsTheOldRequest() {
        see("测试投稿")
        val gate = CountDownLatch(1)
        app.desktopGate = gate
        try {
            choose(RecommendSource.DESKTOP)
            rule.waitUntil(UI_WAIT) {
                rule.waitForIdle()
                app.requests.any { it.queryParameter("plat") == "1" }
            }
            choose(RecommendSource.APP)
            see("客户端投稿").assertIsDisplayed()
            rule.waitUntil(UI_WAIT) { app.desktopCancelled.count == 0L }
        } finally { gate.countDown() }
        rule.onNodeWithText("桌面投稿0").assertDoesNotExist()
        assertEquals(RecommendSource.APP, RecommendSource.read(app.prefs))
    }

    @Test fun desktopPagingAndWebFeedbackUndoStayOnSelectedSource() {
        see("测试投稿")
        val web = app.requests.first { it.encodedPath.endsWith("/rcmd") }
        assertEquals("V8", web.queryParameter("feed_version"))
        assertEquals("20", web.queryParameter("ps"))
        assertEquals("0", web.queryParameter("brush"))
        choose(RecommendSource.DESKTOP)
        see("桌面投稿0").assertIsDisplayed()
        rule.activityRule.scenario.recreate()
        see("桌面投稿0").assertIsDisplayed()
        rule.onNodeWithContentDescription("更多操作").performClick()
        see("不感兴趣").performClick()
        see("仅本机隐藏").assertIsDisplayed()
        rule.onNodeWithText("桌面投稿0").assertDoesNotExist()
        see("撤销").performClick()
        see("桌面投稿0").assertIsDisplayed()
        assertTrue(RcmdRules.read(app.prefs).disliked.isEmpty())
        see("加载更多").performClick()
        see("桌面投稿1").assertIsDisplayed()
        val desktop = app.requests.filter { it.queryParameter("plat") == "1" }
        assertEquals(listOf("0","0","1"), desktop.map { it.queryParameter("fresh_idx") })
        assertEquals(listOf("0","0","4"), desktop.map { it.queryParameter("fresh_type") })
        desktop.forEach {
            assertEquals(web.encodedPath, it.encodedPath)
            assertEquals("30", it.queryParameter("ps"))
            assertEquals("3", it.queryParameter("x_num"))
            assertEquals("4", it.queryParameter("y_num"))
            assertEquals("0", it.queryParameter("pc_wx_install"))
            assertEquals("0", it.queryParameter("pc_wx_gm_install"))
            assertNotNull(it.queryParameter("w_rid"))
            assertNull(it.queryParameter("brush"))
        }
        assertTrue(app.requests.none { "dislike" in it.encodedPath })
    }

    @Test fun appRestrictionIsRetryableWithoutFallbackAndReasonsAreLocalOnly() {
        see("测试投稿")
        app.restrict = true
        choose(RecommendSource.APP)
        see("接口 -403 · 服务限制了本次访问，请稍后重试").assertIsDisplayed()
        app.restrict = false
        see("重试").performClick()
        see("客户端投稿").assertIsDisplayed()
        assertEquals(1, app.requests.count { it.encodedPath.endsWith("/rcmd") })
        val feed = app.requests.filter { it.host == "app.bilibili.com" }
        assertEquals(2, feed.size)
        assertTrue(feed.all { it.isHttps && it.encodedPath == "/x/v2/feed/index" &&
            it.queryParameter("pull") == "true" && it.queryParameter("idx") == "0" &&
            it.queryParameter("access_key") == null })
        rule.onNodeWithContentDescription("更多操作").performClick()
        see("不感兴趣").performClick()
        see("我不想看").assertIsDisplayed()
        see("反馈").assertIsDisplayed()
        see("内容不符").assertIsDisplayed()
        val beforeFeedback = app.requests.toList()
        see("看过了").performClick()
        see("仅本机隐藏 · 看过了")
        rule.onNodeWithText("客户端投稿").assertDoesNotExist()
        assertEquals(setOf("BV17x411w7KC"), RcmdRules.read(app.prefs).disliked)
        see("撤销").performClick()
        see("客户端投稿").assertIsDisplayed()
        assertTrue(RcmdRules.read(app.prefs).disliked.isEmpty())
        assertEquals(beforeFeedback, app.requests.toList())
        assertTrue(app.requests.none { "dislike" in it.encodedPath })
    }

    @Test fun appParsingDropsAdsAndPreservesCountsReasonsAndZoneExclusions() {
        val hidden = APP_CARD.replace("170001","170002")
        val data = JSONObject("""{"items":[$APP_CARD,$APP_CARD,
            ${hidden.replace("\"av\"", "\"ad_av\"")},
            ${hidden.replace("\"can_play\":1", "\"can_play\":0")},
            ${hidden.replace("\"can_play\":1", "\"can_play\":1,\"ad_info\":{}")},
            {"can_play":1,"card_goto":"av","param":"-3","title":"坏数据"}]}""")
        val card = parseAppFeed(data).single()
        assertEquals(12000L, card.view)
        assertEquals(320L, card.like)
        assertEquals(90L, card.duration)
        assertEquals("4242", card.entry.mid)
        assertEquals(listOf("内容不符", "看过了"), card.reasons.map { it.label })
        assertTrue(RcmdRules(zoneWords = "舞蹈").blocks(card.copy(followed = true)))
        assertFalse(RcmdRules(minDuration = 120).blocks(card.copy(followed = true)))
        assertTrue(RcmdRules(minDuration = 120).blocks(card))
    }

    @Test fun pullKeepsThePreviousBatchOnFailureAndRetryPrependsNewRows() {
        see("测试投稿").assertIsDisplayed()
        app.webResult = """{"code":-352}"""
        rule.onNodeWithTag("feed-grid").performTouchInput { swipeDown() }
        see("重试").assertIsDisplayed()
        see("测试投稿").assertIsDisplayed()
        app.webResult = """{"code":0,"data":{"item":[{"bvid":"BV1234567890","title":"刷新后投稿"}]}}"""
        see("重试").performClick()
        see("刷新后投稿").assertIsDisplayed()
        see("测试投稿").assertIsDisplayed()
        see("上次看到这里 · 点击刷新").performClick()
        rule.waitUntil(UI_WAIT) { app.requests.count { it.encodedPath.endsWith("/rcmd") } == 4 }
        see("上次看到这里 · 点击刷新").assertIsDisplayed()
        assertEquals(1, rule.onAllNodesWithText("刷新后投稿").fetchSemanticsNodes().size)
        assertTrue(app.requests.filter { it.encodedPath.endsWith("/rcmd") }.all { it.queryParameter("fresh_idx") == "0" })
    }

    @Test fun retentionCapsOldRowsAndNeverRestoresDuplicatesOrCrossesSources() {
        val rows = (1..201).map { Entry("row$it", "$it") }
        val state = FeedState(RecommendSource.WEB, retainRefresh = true, markRefresh = true)
        state.accept(rows, true)
        state.reload()
        state.accept(listOf(rows[200], rows[3]), true)
        assertEquals(listOf(rows[200], rows[3]) + rows.take(50).filterNot { it == rows[3] }, state.entries)
        assertEquals(49, state.previous.size)
        val disabled = FeedState(RecommendSource.DESKTOP)
        disabled.accept(rows, true)
        disabled.reload()
        assertTrue(disabled.entries.isEmpty())
        assertTrue(disabled.previous.isEmpty())
        val quiet = FeedState(RecommendSource.APP, retainRefresh = true)
        quiet.accept(rows.take(200), true)
        quiet.reload()
        quiet.accept(listOf(rows.last()), true)
        assertEquals(201, quiet.entries.size)
        assertTrue(quiet.previous.isEmpty())
    }
}
