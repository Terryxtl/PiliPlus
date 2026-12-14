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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlayerApp::class, qualifiers = "w1280dp-h800dp-land")
class WideVideoTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as PlayerApp

    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun playerBesideTabsAndKeptThroughFullscreen() {
        see("测试投稿")
        rule.onNodeWithText("测试投稿").performClick()
        see("480P")
        see("选集 · 2 P")
        val surface = rule.onNodeWithTag("videoSurface").assertIsDisplayed().getUnclippedBoundsInRoot()
        val tab = rule.onNodeWithText("评论").assertIsDisplayed().getUnclippedBoundsInRoot()
        // Side by side rather than stacked.
        assertTrue(surface.right <= tab.left)
        assertTrue(tab.top < surface.bottom)
        // Fills the pane at 16:9 instead of the compact 42%-of-height cap.
        val width = surface.right - surface.left
        val height = surface.bottom - surface.top
        assertTrue(height > (800 * .42f).dp)
        assertEquals(16f / 9f, width.value / height.value, .02f)

        val player = rule.runOnIdle { app.active!! }
        rule.onNodeWithText("全屏").performClick()
        see("退出全屏")
        rule.onNodeWithText("评论").assertDoesNotExist()
        rule.onNodeWithText("退出全屏").performClick()
        see("评论")
        rule.runOnIdle {
            // Moving between the fullscreen and side-by-side layouts keeps the same player.
            assertSame(player, app.active)
            assertFalse(player.isReleased)
        }
        rule.onNodeWithContentDescription("返回").performClick()
        see("测试投稿")
    }
}
