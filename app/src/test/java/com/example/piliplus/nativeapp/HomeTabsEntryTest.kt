package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RankApp::class, qualifiers = "w411dp-h850dp")
class HomeTabsEntryTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as RankApp

    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    private fun edit() {
        see("我的").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        see("首页标签页").performScrollTo().performClick()
        see("首页标签页编辑").assertIsDisplayed()
    }

    @Test fun draftSurvivesRotationOrderAppliesNextLaunchAndResetRestoresDefault() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            see("测试投稿")
            edit()
            see("推荐").performClick()
            repeat(3) { rule.onNodeWithContentDescription("上移 分区").performClick() }
            activity.recreate()
            see("推荐").assertIsOff()
            rule.onNodeWithContentDescription("上移 分区").assertIsNotEnabled()
            see("保存").performClick()
            rule.waitForIdle()
            assertEquals(listOf(HomeTab.RANK, HomeTab.LIVE, HomeTab.HOT, HomeTab.ANIME, HomeTab.CINEMA), readHomeTabs(app.prefs))
            repeat(2) { rule.onNodeWithContentDescription("返回").performClick() }
            see("首页").performClick()
            see("测试投稿")
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            see("投稿0").assertIsDisplayed()
            see("分区").assertIsSelected()
            rule.onNodeWithText("推荐").assertDoesNotExist()
            edit()
            see("重置").performClick()
            see("设置")
            assertFalse(app.prefs.contains(HOME_TABS))
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            see("测试投稿").assertIsDisplayed()
            see("推荐").assertIsSelected()
        }
    }

    @Test fun dragHandleMovesRankAboveHotWithoutTogglingIt() {
        ActivityScenario.launch(MainActivity::class.java).use {
            see("测试投稿").assertIsDisplayed()
            edit()
            val handle = rule.onNodeWithContentDescription("拖动排序 分区", useUnmergedTree = true)
            val hot = rule.onNodeWithContentDescription("拖动排序 热门", useUnmergedTree = true)
            val dy = hot.fetchSemanticsNode().boundsInRoot.center.y - handle.fetchSemanticsNode().boundsInRoot.center.y
            assertTrue(dy < 0)
            handle.performTouchInput {
                down(center)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100L)
                moveBy(androidx.compose.ui.geometry.Offset(0f, dy))
                up()
            }
            see("分区").assertIsOn()
            see("保存").performClick()
            rule.waitForIdle()
            assertEquals(listOf(HomeTab.LIVE, HomeTab.RECOMMEND, HomeTab.RANK, HomeTab.HOT,
                HomeTab.ANIME, HomeTab.CINEMA), readHomeTabs(app.prefs))
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            see("测试投稿").assertIsDisplayed()
            val rank = see("分区")
            assertTrue(rank.fetchSemanticsNode().boundsInRoot.left < see("热门").fetchSemanticsNode().boundsInRoot.left)
            rank.performClick()
            see("投稿0").assertIsDisplayed()
        }
    }

    @Test fun noEmptyPagerAndUnknownDuplicatesNeverChangeTabIdentity() {
        app.prefs.edit().putString(HOME_TABS, "obsolete,RANK,RANK").commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            see("投稿0").assertIsDisplayed()
            edit()
            see("分区").performClick()
            see("至少保留一个标签页")
            see("保存").assertIsNotEnabled()
            see("推荐").performClick()
            see("保存").assertIsEnabled().performClick()
            rule.waitForIdle()
            assertEquals(listOf(HomeTab.RECOMMEND), readHomeTabs(app.prefs))
        }
        app.prefs.edit().putString(HOME_TABS, "obsolete").commit()
        assertEquals(HomeTab.entries, readHomeTabs(app.prefs))
    }
}
