package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class SocialPagesApp : TestApp() {
    val pages = java.util.concurrent.CopyOnWriteArrayList<Int>()
    val stalled = CountDownLatch(1)
    val interrupted = AtomicBoolean()
    var block = false
    override val api = Bili { url ->
        val page = android.net.Uri.parse(url).getQueryParameter("pn")!!.toInt()
        pages += page
        if (block && page == 2) {
            try {
                stalled.await()
            } catch (e: InterruptedException) {
                interrupted.set(true)
                throw e
            }
        }
        val id = 100 + page
        """{"code":0,"data":{"page":{"num":$page,"size":1,"count":40},
          "root":{"rpid":7,"content":{"message":"主评论"}},
          "replies":[{"rpid":$id,"root":7,"parent":7,"content":{"message":"第$page 页"}}]}}""".toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SocialPagesApp::class)
class SocialPagingTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as SocialPagesApp
    private fun show() {
        val application = app
        rule.setContent {
            CompositionLocalProvider(LocalApp provides application) {
                MaterialTheme { ReplyList(17, 1, {}, initialRoot = 7, initialReply = 123) }
            }
        }
    }

    @Test fun continuePastFirstBatchAndRevealFilteredTargetFromCache() {
        app.prefs.edit().putString("banWordForReply", "第23 页").apply()
        show()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("继续定位").fetchSemanticsNodes().isNotEmpty() && app.pages.size == 20 }
        rule.onNodeWithText("继续定位").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("这条回复已被过滤").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("第23 页").assertDoesNotExist()
        rule.runOnIdle { app.prefs.edit().remove("banWordForReply").apply() }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("第23 页").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("第23 页").assertIsDisplayed()
        assertEquals((1..23).toList(), app.pages)
    }

    @Test fun stopSearchCancelsBlockedRequestAndKeepsCompletedPage() {
        app.block = true
        try {
            show()
            rule.waitForMainCallback { app.pages.size == 2 }
            rule.onNodeWithContentDescription("结束定位").performClick()
            rule.onNodeWithContentDescription("结束定位").assertDoesNotExist()
            rule.waitForMainCallback { app.interrupted.get() }
            rule.onNodeWithText("第1 页").assertIsDisplayed()
            assertEquals(listOf(1, 2), app.pages)
            rule.onNodeWithText("加载更多").assertIsDisplayed()
        } finally {
            app.stalled.countDown()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SocialApp::class, qualifiers = "w600dp-h850dp")
class SocialFrameTest {
    @get:Rule val rule = createComposeRule()

    @Test fun captureRemoveAndConfirmInVideoComposer() {
        val app = RuntimeEnvironment.getApplication() as SocialApp
        val frames = ReplyFrames().apply {
            position = { 123_456L }
            capture = {
                val output = java.io.ByteArrayOutputStream()
                android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
                    .compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, output)
                output.toByteArray()
            }
        }
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app, LocalReplyFrames provides frames) {
                MaterialTheme { ReplyList(17, 1, {}) }
            }
        }
        rule.onNodeWithContentDescription("表情").performClick()
        rule.onNodeWithText("视频进度").performClick()
        rule.onNode(hasSetTextAction()).assertTextContains(" 2:03 ")
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNodeWithText("视频截图").performClick()
        rule.onNodeWithContentDescription("移除图片1").assertIsDisplayed().performClick()
        rule.onNodeWithText("发送").assertIsNotEnabled()
        rule.onNodeWithText("视频截图").performClick()
        rule.onNodeWithContentDescription("收起表情").performClick()
        rule.onNodeWithText("发送").performClick()
        rule.onNodeWithText("取消").performClick()
        assertTrue(app.mediaRequests.isEmpty())
        assertTrue(app.portal.calls.none { it.method == "POST" })
        rule.onNodeWithText("发送").performClick()
        rule.onNode(hasText("发送") and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("已收到提及").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("/x/dynamic/feed/draw/upload_bfs", app.mediaRequests.single().url.encodedPath)
        assertEquals(REPLY_ADD, app.portal.calls.single { it.method == "POST" }.url.encodedPath)
    }
}

class SocialVideoApp : SocialApp() {
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", false).putBoolean("private", true).apply()
    }

    override fun createPlayer() = androidx.media3.test.utils.TestExoPlayerBuilder(this)
        .setClock(androidx.media3.common.util.Clock.DEFAULT).build()
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item)
    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/playurl?" in url -> """{"code":0,"data":$STREAM}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SocialVideoApp::class, qualifiers = "w411dp-h900dp")
class SocialVideoEntryTest {
    @get:Rule val rule = androidx.compose.ui.test.junit4.createAndroidComposeRule<MainActivity>()

    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text).assertIsDisplayed()
    }

    @Test fun actualPlayerBindsProgressAndFrameActionsAndRejectsSecureWindow() {
        val app = rule.activity.application as SocialVideoApp
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        see("测试投稿").performClick()
        see("480P")
        see("评论").performClick()
        rule.onNodeWithContentDescription("表情").performClick()
        see("视频进度").performClick()
        rule.onNode(hasSetTextAction()).assertTextContains(" 0:00 ")
        rule.runOnIdle { rule.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
        see("视频截图").performClick()
        rule.waitForMainCallback {
            org.robolectric.shadows.ShadowToast.getTextOfLatestToast() == "当前视频画面不可截图"
        }
        rule.onNodeWithContentDescription("移除图片1").assertDoesNotExist()
        assertTrue(app.mediaRequests.none { it.url.encodedPath.contains("upload_bfs") })
        assertTrue(app.portal.calls.none { it.url.encodedPath == REPLY_ADD })
    }
}
