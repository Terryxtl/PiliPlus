package com.example.piliplus.nativeapp

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class SearchPanelApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/search/trending" in url -> """{"code":0,"data":{"top_list":[{"keyword":"native","show_name":"置顶展示"}],"list":[{"keyword":"首个热词"}]}}"""
            "/search/all/v2" in url -> """{"code":0,"data":{"result":[{"result_type":"video","data":[$VIDEO]}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SearchPanelApp::class, qualifiers = "w411dp-h850dp")
class SearchPanelJourneyTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SearchPanelApp

    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    @Test fun pausedHistoryAndPinnedCanonicalSearchFromFullBoard() {
        ActivityScenario.launch(MainActivity::class.java).use {
            see("搜索视频、番剧、用户").performClick()
            see("首个热词")
            rule.onNodeWithText("置顶展示").assertDoesNotExist()
            rule.onNodeWithContentDescription("暂停记录搜索").performClick()
            rule.waitForMainCallback { !AppSettings.history.read(app.prefs) }
            see("完整榜单").performClick()
            see("置顶展示").performClick()
            see("测试投稿")
            assertTrue(app.calls.any { "trending/ranking?limit=10" in it })
            assertTrue(app.calls.any { "trending/ranking?limit=30" in it })
            assertTrue(app.calls.any { "/search/all/v2" in it && "keyword=native" in it })
            assertTrue(app.library.list(Shelf.QUERY).isEmpty())
        }
    }

    @Test fun searchHistoryDeletionIsLocalAndClearWaitsForConfirmation() {
        app.library.put(Shelf.QUERY, Entry("删", "单条样本"))
        app.library.put(Shelf.QUERY, Entry("留", "保留样本"))
        app.library.put(Shelf.QUERY, Entry("留", "其他用户"), owner = 42L)
        ActivityScenario.launch(MainActivity::class.java).use {
            see("搜索视频、番剧、用户").performClick()
            see("单条样本").performSemanticsAction(SemanticsActions.OnLongClick)
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("单条样本").fetchSemanticsNodes().isEmpty() }
            see("清空").performClick()
            see("取消").performClick()
            see("保留样本").assertExists()
            see("清空").performClick()
            see("确认清空").performClick()
            rule.waitForMainCallback { app.library.list(Shelf.QUERY).isEmpty() }
            assertEquals("其他用户", app.library.list(Shelf.QUERY, 42L).single().title)
        }
    }

    @Test fun feedSettingsSearchFindsADeepRowAfterBlockedUsers() {
        repeat(12) { RcmdRules.blockUp(app.feedbackPrefs(0L), BlockedUp(it + 1L, "作者$it")) }
        ActivityScenario.launch(MainActivity::class.java).use {
            see("我的").performClick()
            rule.onNodeWithContentDescription("打开设置").performClick()
            rule.onNodeWithContentDescription("搜索设置").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("上次看到位置")
            see("显示上次看到位置提示").performClick()
            see("推荐与动态过滤").assertIsDisplayed()
            see("显示上次看到位置提示").assertIsDisplayed().performClick()
            rule.waitForMainCallback { !app.prefs.getBoolean(MARK_RECOMMENDATIONS, true) }
        }
    }

    @Test fun historyImportRejectsNonStringNestedAndOversizedFilesAndPartitionsRows() {
        fun read(text: String) = readSearchWords(text.byteInputStream())
        listOf("[]", "[[]]", "[1]", "[null]", """["  "]""", """["a"]x""", " ".repeat(65537))
            .forEach { value -> assertTrue(runCatching { read(value) }.isFailure) }
        val words = read("""["first","second","first"]""")
        app.library.put(Shelf.QUERY, Entry("guest", "guest"))
        app.library.put(Shelf.QUERY, Entry("old", "old"), owner = 42L)
        app.library.replaceSearchWords(42L, words)
        assertEquals(listOf("first", "second"), app.library.list(Shelf.QUERY, 42L).map { it.id })
        assertEquals("guest", app.library.list(Shelf.QUERY).single().id)
    }
}
