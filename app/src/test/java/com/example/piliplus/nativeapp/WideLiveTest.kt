package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Reuses LiveApp (LiveEntryTest.kt) on a landscape tablet, where the live room is two-pane.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LiveApp::class, qualifiers = "w1280dp-h800dp-land")
class WideLiveTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun press(text: String) {
        see(text)
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    @Test fun roomInfoBesideRecentDanmaku() {
        press("直播")
        press("合成直播")
        see("直播详情")
        see("观众  合成弹幕")
        val title = rule.onNodeWithText("直播详情").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val chat = rule.onNodeWithText("观众  合成弹幕").assertIsDisplayed().getUnclippedBoundsInRoot()
        rule.onNodeWithText("近期弹幕 · 每 15 秒刷新").assertIsDisplayed()
        rule.onNodeWithText("开播后显示近期弹幕").assertDoesNotExist()
        // Danmaku sit in their own pane to the right of the room info.
        assertTrue(chat.left > title.right)
        press("关闭弹幕")
        rule.onNodeWithText("观众  合成弹幕").assertDoesNotExist()
        rule.onNodeWithText("直播详情").assertExists()
        press("开启弹幕")
        see("观众  合成弹幕")
        press("高清")
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("高清") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        see("观众  合成弹幕")
        rule.onNodeWithText("线路 1 · TS").assertIsSelected()
    }
}
