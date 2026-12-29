package com.example.piliplus.nativeapp

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupPreviewEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun inspectChangesThroughSettingsThenUndoWithoutPrintingPrivateValues() {
        val app = rule.activity.application as TestApp
        app.prefs.edit().putBoolean("enableSearchRcmd", true).putInt("replySortType", 1)
            .putString("banWordForReply", "synthetic-text").commit()
        fun see(text: String) = rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(text: String) {
            see(text)
            rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        }
        see("测试投稿")
        click("我的")
        click("设置")
        click("WebDAV 备份")
        click("输入")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(
            """{"setting":{"enableSearchRcmd":false,"fullScreenMode":3,"replySortType":2,"webdavPassword":"synthetic-secret"},"video":{}}""")
        click("预览")
        see("保留原值")
        click("覆盖")
        click("查看设置变更")
        see("更新  搜索发现")
        see("新增  默认全屏方向")
        see("重置  评论关键词过滤")
        rule.onNodeWithText("synthetic-", substring = true).assertDoesNotExist()
        assertTrue(AppSettings.discovery.read(app.prefs))
        assertFalse(app.prefs.contains("fullScreenMode"))
        click("恢复")
        see("恢复成功")
        assertEquals(3, AppSettings.orientation.read(app.prefs))
        assertFalse(AppSettings.discovery.read(app.prefs))
        assertEquals(1, AppSettings.sort.read(app.prefs))
        assertFalse(app.prefs.contains("banWordForReply"))
        click("撤销上次恢复")
        click("确认撤销")
        see("已撤销上次恢复")
        assertFalse(app.prefs.contains("fullScreenMode"))
        assertTrue(AppSettings.discovery.read(app.prefs))
        assertEquals("synthetic-text", AppSettings.words.read(app.prefs))
    }
}
