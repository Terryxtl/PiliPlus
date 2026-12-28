package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class PreferencesJourneyApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls += url
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/search/recommend?" in url -> """{"code":0,"data":{"list":[{"keyword":"kotlin","show_name":"发现词条"}]}}"""
            "/search/trending" in url -> """{"code":0,"data":{"list":[{"keyword":"热词"}]}}"""
            "/search/all/v2" in url -> """{"code":0,"data":{"result":[{"result_type":"video","data":[$VIDEO]}]}}"""
            "/pgc/web/timeline?" in url && "types=1" in url -> """{"code":0,"result":[{"date":"3-1","is_today":1,
                "date_ts":12345,"episodes":[{"episode_id":101,"title":"合成新番","pub_time":"12:00"}]}]}"""
            "/pgc/web/timeline?" in url && "types=4" in url -> """{"code":0,"result":[{"date":"3-1","is_today":1,
                "date_ts":12345,"episodes":[{"season_id":88,"title":"合成国创","pub_time":"16:00"}]}]}"""
            "/view/web/season?" in url -> """{"code":0,"result":{"season_id":88,"title":"时间表剧集详情","evaluate":"剧集简介"}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/archive/related?" in url -> """{"code":0,"data":[{"bvid":"BV17x411w7KA","title":"屏蔽项目"},
                {"bvid":"BV17x411w7KB","title":"保留项目"}]}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PreferencesJourneyApp::class, qualifiers = "w411dp-h850dp")
class PreferencesJourneyTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PreferencesJourneyApp

    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    private fun tap(text: String) = see(text).performScrollTo().performClick()
    private fun back() = rule.onNodeWithContentDescription("返回").performClick()
    private fun enter(section: String) {
        see("我的").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        tap(section)
    }
    private fun saved(key: String, value: Any?) {
        rule.waitForMainCallback { app.prefs.all[key] == value }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithTag("settings-ready").fetchSemanticsNodes().size == 1 }
    }
    private fun home() {
        back()
        back()
        see("首页").performClick()
    }

    @Test fun discoverySubmitsCanonicalKeywordAndDisablingStopsRequests() {
        ActivityScenario.launch(MainActivity::class.java).use {
            see("搜索视频、番剧、用户").performClick()
            see("发现词条").performClick()
            see("测试投稿").assertIsDisplayed()
            assertTrue(app.calls.any { "/search/all/v2" in it && "keyword=kotlin" in it })
            back()
            enter("其它设置")
            tap("搜索发现")
            saved("enableSearchRcmd", false)
            tap("显示热门推荐")
            saved("showHotRcmd", false)
            home()
            see("热门").performClick()
            see("重试").assertIsDisplayed()
            rule.onNodeWithText("每周必看").assertDoesNotExist()
            val before = app.calls.count { "/search/recommend?" in it }
            see("搜索视频、番剧、用户").performClick()
            see("热词").assertIsDisplayed()
            rule.onNodeWithText("搜索发现").assertDoesNotExist()
            assertEquals(before, app.calls.count { "/search/recommend?" in it })
        }
    }

    @Test fun privateModeHidesHistoryAndSuppressesDiscoveryWithoutErasingQueries() {
        app.library.put(Shelf.QUERY, Entry("历史样本", "历史样本"))
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("隐私设置")
            tap("无痕模式")
            saved("private", true)
            tap("了解账号模式")
            see("播放进度同步已由无痕模式暂停").assertExists()
            see("确认").performClick()
            home()
            see("搜索视频、番剧、用户").performClick()
            see("无痕模式 · 已隐藏搜索历史").assertIsDisplayed()
            rule.onNodeWithText("历史样本").assertDoesNotExist()
            rule.onNodeWithText("搜索发现").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextInput("主动搜索")
            see("搜索").performClick()
            see("测试投稿").assertIsDisplayed()
            runBlocking { app.writes.launch { }.join() }
            assertFalse(app.calls.any { "/search/recommend?" in it || "/suggest?" in it })
            assertEquals(listOf("历史样本"), app.library.list(Shelf.QUERY).map { it.id })
        }
    }

    @Test fun cardVisibilityAndOrderPersistAndSettingsRemainReachable() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("导航设置")
            tap("我的页卡片")
            rule.onNodeWithTag("nav-visible-0").performClick()
            rule.onNodeWithContentDescription("上移 我的收藏").performClick()
            see("保存").performClick()
            saved("mineCardOrder", "213456")
            back()
            back()
            rule.onNodeWithText("离线缓存").assertDoesNotExist()
            assertTrue(see("我的收藏").fetchSemanticsNode().boundsInRoot.top <
                see("观看记录").fetchSemanticsNode().boundsInRoot.top)
            rule.onNodeWithContentDescription("打开设置").assertIsDisplayed()
        }
    }

    @Test fun animeAndChineseSeriesMergeOpenAndStopFetchingWhenDisabled() {
        ActivityScenario.launch(MainActivity::class.java).use {
            see("番剧").performClick()
            see("3-1 今天").assertIsSelected()
            see("合成新番").assertIsDisplayed()
            see("合成国创").performScrollTo().performClick()
            see("时间表剧集详情").assertExists()
            assertTrue(app.calls.any { "/view/web/season?" in it && "season_id=88" in it })
            back()
            enter("其它设置")
            tap("展示追番时间表")
            saved("showPgcTimeline", false)
            val count = app.calls.count { "/pgc/web/timeline" in it }
            home()
            see("番剧").performClick()
            see("索引").assertIsDisplayed()
            rule.onNodeWithText("追番时间表").assertDoesNotExist()
            assertEquals(count, app.calls.count { "/pgc/web/timeline" in it })
        }
    }

    @Test fun disablingExtrasHidesSummaryAndSuppressesChapterLoad() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("其它设置")
            tap("启用AI总结")
            saved("enableAi", false)
            back()
            tap("播放器设置")
            tap("显示视频分段信息")
            saved("showViewPoints", false)
            home()
            see("测试投稿").performClick()
            see("视频简介内容").assertExists()
            rule.onNodeWithText("AI 摘要").assertDoesNotExist()
            assertFalse(app.calls.any { "/player/wbi/v2?" in it || "/conclusion/get?" in it })
        }
    }

    @Test @Config(application = MailApp::class)
    fun disablingLikesLeavesOtherSignedInCategoriesReachable() {
        val accountApp = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MailApp
        ActivityScenario.launch(MainActivity::class.java).use {
            see("3").assertExists()
            enter("隐私设置")
            tap("消息页禁用“收到的赞”功能")
            rule.waitForMainCallback { accountApp.prefs.getBoolean("disableLikeMsg", false) }
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithTag("settings-ready").fetchSemanticsNodes().size == 1 }
            home()
            rule.onNodeWithContentDescription("消息中心").performClick()
            see("甲 回复了你").assertIsDisplayed()
            rule.onNodeWithText("收到的赞", substring = true).assertDoesNotExist()
            tap("系统通知")
            see("合成系统通知").assertIsDisplayed()
            assertFalse(accountApp.portal.calls.any { it.url.encodedPath.endsWith("/like") })
        }
    }

    @Test fun floatingCompactBarAndMotionKeepRootNavigationUsable() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val originalLeft = see("首页").getUnclippedBoundsInRoot().left
            enter("导航设置")
            tap("MD3样式底栏")
            saved("enableMYBar", false)
            tap("悬浮底栏")
            saved("floatingNavBar", true)
            tap("首页切换页面动画")
            saved("mainTabBarView", true)
            tap("页面过渡动画")
            see("左右滑入").performClick()
            see("保存").performClick()
            saved("nativePageTransition", 2)
            home()
            see("首页").assertIsSelected()
            assertTrue(see("首页").getUnclippedBoundsInRoot().left > originalLeft)
            see("搜索视频、番剧、用户").performClick()
            see("发现词条").assertIsDisplayed()
            back()
            see("测试投稿").assertIsDisplayed()
            see("我的").performClick()
            rule.onNodeWithContentDescription("打开设置").assertIsDisplayed()
        }
    }

    @Test fun filtersApplyOnActualVideoRelatedTab() {
        app.prefs.edit().putString(PREF_RCMD_BAN_WORDS, "屏蔽").putBoolean("applyFilterToRelatedVideos", false).commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("其它设置")
            tap("过滤器也应用于详情页相关视频")
            saved("applyFilterToRelatedVideos", true)
            home()
            see("测试投稿").performClick()
            see("相关推荐").performClick()
            see("保留项目").assertIsDisplayed()
            rule.onNodeWithText("屏蔽项目").assertDoesNotExist()
        }
    }
}
