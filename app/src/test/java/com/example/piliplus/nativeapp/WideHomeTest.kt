package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Reuses TestApp (EntryTest.kt) on a landscape tablet: rail header buttons, start-aligned tabs, two-pane search.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w1280dp-h800dp-land")
class WideHomeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    @Test fun homeBarAndTabsStayCompact() {
        shown("测试投稿").assertIsDisplayed()
        // Wide windows move 个人中心, 消息中心 and 搜索 into the rail beside the content, as upstream.
        rule.onNodeWithText("搜索视频、番剧、用户").assertDoesNotExist()
        val mail = rule.onNodeWithContentDescription("消息中心").assertIsDisplayed().getUnclippedBoundsInRoot()
        val profile = rule.onNodeWithContentDescription("个人中心").assertIsDisplayed().getUnclippedBoundsInRoot()
        val search = rule.onAllNodesWithContentDescription("搜索").onFirst().assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(mail.right < 160.dp)
        assertTrue(profile.right < 160.dp)
        assertTrue(search.right < 160.dp)
        // Six tabs no longer stretch over the whole width.
        val last = rule.onNodeWithText("影视").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(last.right < 1000.dp)
        rule.onNodeWithText("热门").performClick()
        shown("综合热门").assertIsDisplayed()
    }

    @Test fun searchShowsTrendingBesideResults() {
        shown("测试投稿")
        rule.onAllNodesWithContentDescription("搜索").onFirst().performClick()
        shown("编程").assertIsDisplayed()
        shown("输入关键词或从左侧选择开始搜索").assertIsDisplayed()
        val trending = rule.onNodeWithText("热搜").assertIsDisplayed().getUnclippedBoundsInRoot()
        rule.onNodeWithText("编程").performClick()
        val result = shown("测试投稿").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(result.left > trending.right)
        rule.onNodeWithText("综合").assertIsSelected()
        rule.onNodeWithText("输入关键词或从左侧选择开始搜索").assertDoesNotExist()
        rule.onNodeWithText("搜索历史").assertIsDisplayed()
    }
}
