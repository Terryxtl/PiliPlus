package com.example.piliplus.nativeapp

import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Reuses MailApp (MailTest.kt) on a landscape tablet, where the message centre is list-detail.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MailApp::class, qualifiers = "w1280dp-h800dp-land")
class WideMailTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    @Test fun inboxListBesideDetailAndBackLeavesScreen() {
        shown("3").assertExists()
        rule.onNodeWithContentDescription("消息中心").performClick()
        shown("甲 回复了你").assertIsDisplayed()
        rule.onNodeWithText("选择一项查看").assertIsDisplayed()
        rule.onNodeWithText("甲 回复了你").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("选择一项查看").fetchSemanticsNodes().isEmpty() }
        // The list keeps its row and the detail pane shows the same notice to its right.
        val copies = rule.onAllNodesWithText("甲 回复了你").assertCountEquals(2)
        val row = copies[0].assertIsDisplayed().getUnclippedBoundsInRoot()
        val detail = copies[1].assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(detail.left > row.right)
        rule.onAllNodesWithContentDescription("返回").assertCountEquals(1)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        // Home on a wide window: 个人中心 sits in the rail header.
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription("个人中心").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("甲 回复了你").assertDoesNotExist()
        rule.waitForIdle()
        assertEquals(0, rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
    }
}

// Reuses SignedTestApp (OnlineTest.kt): online folders on the left, the chosen folder's videos on the right.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SignedTestApp::class, qualifiers = "w1280dp-h800dp-land")
class WideOnlineShelfTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    @Test fun foldersBesideVideos() {
        shown("我的").performClick()
        shown("模拟账号").assertIsDisplayed()
        shown("在线收藏").performClick()
        shown("已选文件夹").assertIsDisplayed()
        rule.onNodeWithText("选择收藏夹查看").assertIsDisplayed()
        rule.onNodeWithText("已选文件夹").performClick()
        val video = shown("云端视频").assertIsDisplayed().getUnclippedBoundsInRoot()
        val other = rule.onNodeWithText("新文件夹").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(video.left > other.right)
        rule.onNodeWithText("选择收藏夹查看").assertDoesNotExist()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        shown("在线历史").assertIsDisplayed()
        rule.onNodeWithText("云端视频").assertDoesNotExist()
    }
}
