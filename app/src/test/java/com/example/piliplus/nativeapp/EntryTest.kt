package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

const val VIDEO = """{"bvid":"BV17x411w7KC","title":"测试投稿","aid":17,"cid":19,"owner":{"mid":42,"name":"测试作者"},"desc":"视频简介内容","pages":[{"cid":19,"part":"开场"},{"cid":20,"part":"结尾"}]}"""

// Short API tests can finish while the background restore is still constructing
// OkHttp. Finish client initialization before Robolectric resets its TLS providers.
// Leave the actual account restore and credential reads on the production IO queue.
open class RoboApp : PiliApp() {
    override fun onCreate() {
        accounts
        super.onCreate()
    }

    override fun onTerminate() {
        reports.cancel()
        writes.cancel()
        super.onTerminate()
    }
}

open class TestApp : RoboApp() {
    private val connection = lazy { AndroidSQLiteDriver().open(":memory:") }
    override val library by lazy { Library(connection.value) }

    // Robolectric terminates the application after each test, unlike activity recreation.
    // Do not open a database just to close it. A final queued write may still own it.
    override fun onTerminate() {
        writes.coroutineContext.job.invokeOnCompletion {
            if (connection.isInitialized()) synchronized(library) { connection.value.close() }
        }
        super.onTerminate()
    }

    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/search/all/v2" in url -> """{"code":0,"data":{"result":[{"result_type":"video","data":[$VIDEO]}]}}"""
            "/search/type" in url -> """{"code":0,"data":{"result":[$VIDEO]}}"""
            "/search/trending" in url -> """{"code":0,"data":{"list":[{"keyword":"编程"}]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/reply?" in url -> """{"code":0,"data":{"replies":[{"member":{"uname":"小明"},"content":{"message":"评论内容"}}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class EntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun see(text: String) {
        // The rejected stream replaces the progress bar above the description.
        // Wait for that final layout before scrolling the smaller viewport.
        val description = text == "视频简介内容"
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() &&
                (!description || rule.onAllNodesWithText("重试").fetchSemanticsNodes().isNotEmpty())
        }
        if (description) rule.onNodeWithText(text).performScrollTo()
        rule.onNodeWithText(text).assertIsDisplayed()
    }

    @Test fun launcherSearchVideoAndLibrary() {
        see("测试投稿")
        rule.onNodeWithText("搜索视频、番剧、用户").performClick()
        see("编程")
        rule.onNodeWithText("编程").performClick()
        see("测试投稿")
        rule.onNodeWithText("测试投稿").performClick()
        see("视频简介内容")
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodes(hasText("收藏") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        // Reading the description can scroll the actions above the visible column.
        // Bring the row into view vertically before scrolling to the chip within it.
        val favorite = rule.onNodeWithText("收藏")
        favorite.onParent().performScrollTo()
        favorite.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        see("✓ 收藏")
        rule.onNodeWithText("评论").performClick()
        see("评论内容")
        rule.onNodeWithContentDescription("返回").performClick()
        see("测试投稿")
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("我的").performClick()
        rule.onNodeWithText("我的收藏").performClick()
        see("测试投稿")
        rule.onNodeWithContentDescription("移除").performClick()
        see("暂无内容")
    }

    @Test fun tabsAndSearchById() {
        rule.onNodeWithText("热门").performClick()
        see("重试")
        rule.onNodeWithText("动态").performClick()
        see("搜索用户")
        rule.onNodeWithText("搜索用户").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("BV17x411w7KC")
        rule.onNodeWithText("搜索").performClick()
        see("视频简介内容")
        see("重试")
    }

    @Test fun settingsAndOfflineEntry() {
        rule.onNodeWithText("我的").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        rule.onNodeWithText("暗色").performClick()
        rule.onNodeWithText("暗色").assertIsSelected()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("离线缓存").performClick()
        see("导入视频")
        see("暂无内容")
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        rule.onNodeWithText("暗色").assertIsSelected()
    }

    @Test fun weeklyFailureAndSwipeBackToFeed() {
        rule.onNodeWithText("热门").performClick()
        rule.onNodeWithText("每周必看").performClick()
        see("重试")
        rule.onNodeWithText("重试").performClick()
        see("重试")
        rule.onRoot().performTouchInput { swipeRight() }
        see("测试投稿")
    }
}
