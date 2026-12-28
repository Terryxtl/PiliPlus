package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class SettingsCommentApp : TestApp() {
    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/reply/main?" in url && "next-test" in url ->
                """{"code":0,"data":{"cursor":{"is_end":true},"replies":[{"rpid":2,"content":{"message":"未过滤的第二页"}}]}}"""
            "/reply/main?" in url ->
                """{"code":0,"data":{"cursor":{"is_end":false,"pagination_reply":{"next_offset":"next-test"}},
                    "replies":[{"rpid":1,"content":{"message":"评论内容"}}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w411dp-h850dp")
class AppSettingsEntryTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TestApp
    private fun see(label: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }
    private fun tap(label: String) = see(label).performScrollTo().performClick()
    private fun back() = rule.onNodeWithContentDescription("返回").performClick()
    private fun enter() {
        see("我的").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        see("设置").assertIsDisplayed()
    }
    private fun saved(key: String, expected: Any?) {
        rule.waitForMainCallback { app.prefs.all[key] == expected }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithTag("settings-ready").fetchSemanticsNodes().size == 1 }
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun categoryEditorValidatesDraftRotatesAndResetsWithoutErasingOtherKeys() {
        app.prefs.edit().putString("unrelated", "保留").commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            enter()
            tap("字幕设置")
            tap("字幕底部边距")
            rule.onNode(hasSetTextAction()).performTextReplacement("999")
            rule.onNodeWithText("保存").assertIsNotEnabled()
            rule.onNodeWithText("输入无效", substring = true).assertExists()
            assertFalse(app.prefs.contains("subtitlePaddingB"))
            rule.onNode(hasSetTextAction()).performTextReplacement("36")
            scenario.recreate()
            rule.onNode(hasSetTextAction()).assertTextContains("36")
            see("保存").performClick()
            saved("subtitlePaddingB", 36)
            back()
            tap("弹幕设置")
            tap("合并弹幕")
            saved("mergeDanmaku", true)
            back()
            back()
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            enter()
            tap("字幕设置")
            rule.onNodeWithTag("pref-subtitlePaddingB").assertTextContains("36 dp")
            tap("重置本组")
            see("取消").performClick()
            assertEquals(36, app.prefs.getInt("subtitlePaddingB", -1))
            tap("重置本组")
            see("确认重置").performClick()
            saved("subtitlePaddingB", null)
            assertTrue(app.prefs.getBoolean("mergeDanmaku", false))
            back()
            tap("恢复默认设置")
            see("确认重置").performClick()
            saved("mergeDanmaku", null)
            assertEquals("保留", app.prefs.getString("unrelated", null))
        }
    }

    @Test fun themeSearchAndRailReorderApplyToTheRealLauncher() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter()
            see("暗色").performClick()
            saved("theme", 2)
            see("暗色").assertIsSelected()
            rule.onNodeWithContentDescription("搜索设置").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("改用侧边栏")
            rule.onNode(hasText("改用侧边栏") and !hasSetTextAction()).performClick()
            tap("改用侧边栏")
            see("侧边栏").performClick()
            see("保存").performClick()
            saved("useSideBar", 1)
            tap("Navbar编辑")
            rule.onNodeWithTag("nav-visible-0").performClick()
            rule.onNodeWithTag("nav-visible-2").performClick()
            see("请至少保留首页或我的").assertExists()
            see("保存").assertIsNotEnabled()
            see("恢复默认值").performClick()
            rule.onNodeWithContentDescription("上移 动态").performClick()
            see("保存").performClick()
            saved("navBarSort", "102")
            tap("默认启动页")
            see("动态").performClick()
            see("保存").performClick()
            saved("defaultPage", 1)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            see("搜索用户").assertIsDisplayed()
            val selected = rule.onNode(hasText("动态") and isSelected())
            selected.assertIsSelected()
            assertTrue(selected.fetchSemanticsNode().boundsInRoot.top < see("首页").fetchSemanticsNode().boundsInRoot.top)
            enter()
            see("暗色").assertIsSelected()
            tap("恢复默认设置")
            see("确认重置").performClick()
            saved("theme", null)
            see("跟随系统").assertIsSelected()
            back()
            assertTrue(see("动态").fetchSemanticsNode().boundsInRoot.left > see("首页").fetchSemanticsNode().boundsInRoot.left)
        }
    }

    @Test fun disablingHistoryAndTrendingSuppressesBothOnNextSearch() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter()
            tap("隐私设置")
            tap("记录搜索历史")
            saved("recordSearchHistory", false)
            back()
            tap("其它设置")
            tap("大家都在搜")
            saved("enableHotKey", false)
            back()
            back()
            see("首页").performClick()
            see("搜索视频、番剧、用户").performClick()
            see("搜索历史").assertIsDisplayed()
            rule.onNodeWithText("热搜").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextInput("合成检索")
            see("搜索").performClick()
            see("测试投稿").assertIsDisplayed()
            runBlocking { app.writes.launch { }.join() }
            assertTrue(app.library.list(Shelf.QUERY).isEmpty())
        }
    }

    @Test @Config(application = SettingsCommentApp::class)
    fun commentFilterFromSettingsAppliesToVideo() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter()
            tap("评论设置")
            tap("评论关键词过滤")
            rule.onNode(hasSetTextAction()).performTextInput("评论内容")
            see("保存").performClick()
            saved("banWordForReply", "评论内容")
            back()
            back()
            see("首页").performClick()
            see("测试投稿").performClick()
            see("评论").performClick()
            see("加载更多").assertIsDisplayed().performClick()
            see("未过滤的第二页").assertIsDisplayed()
            rule.onNodeWithText("评论内容").assertDoesNotExist()
        }
    }

    @Test @Config(qualifiers = "w1024dp-h768dp-land")
    fun wideSettingsKeepIndexAndSelectionUntilSplitLayoutIsDisabled() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter()
            tap("导航设置")
            see("隐私设置").assertExists()
            tap("横屏适配")
            saved("horizontalScreen", false)
            rule.onNodeWithText("隐私设置").assertDoesNotExist()
            back()
            see("隐私设置").assertExists()
        }
    }
}
