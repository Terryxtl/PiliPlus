package com.example.piliplus.nativeapp

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as TestApp

    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(label: String) {
        see(label)
        rule.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openBackup() {
        see("测试投稿")
        click("我的")
        click("设置")
        click("WebDAV 备份")
        see("本地备份与迁移")
    }

    @Test fun mineSettingsPasteUpstreamPreviewCancelThenReplace() {
        app.prefs.edit().putBoolean("auto", true).putBoolean("dm", false).putBoolean("private", true).commit()
        openBackup()
        fun preview() {
            click("输入")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                .performTextInput("""{"setting":{"autoPlayEnable":false},"video":{}}""")
            click("预览")
            see("从本地恢复？")
            see("设置 1 项")
            click("覆盖")
        }
        preview()
        click("取消")
        assertTrue(app.prefs.getBoolean("auto", false))
        assertTrue(app.prefs.contains("dm"))
        preview()
        click("恢复")
        see("恢复成功")
        assertFalse(app.prefs.getBoolean("auto", true))
        assertFalse(app.prefs.contains("dm"))
        assertTrue(app.prefs.getBoolean("private", false))
    }

    @Test fun importUpstreamArchiveFromPickerPreviewReplaceAndUndo() {
        RcmdRules.blockUp(app.prefs, BlockedUp(26, "原屏蔽"))
        MyReplies.record(app, SavedReply(7, 17, 1, "之前", 3))
        openBackup()
        val activity = shadowOf(rule.activity)
        val uri = Uri.parse("content://mock.test/PiliPlus.zip")
        shadowOf(app.contentResolver).registerInputStream(uri, archiveFixture(font = triangleFont()).inputStream())
        click("导入文件")
        rule.runOnIdle {
            val intent = activity.nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
            activity.receiveResult(intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        see("从本地恢复？")
        see("本地黑名单 2 条 · 本机 1 → 3")
        see("我的评论 1 条 · 本机 1 → 2")
        see("自定义字体 1 KiB")
        assertEquals("之前", MyReplies.list(app).single().message)
        assertNull(app.backupTypeface.value)
        click("覆盖")
        see("本地黑名单 2 条 · 本机 1 → 2")
        click("恢复")
        see("恢复成功")
        assertEquals("合成评论", MyReplies.list(app).single().message)
        assertEquals(setOf(12L, 9007199254740993L), RcmdRules.read(app.prefs).blockedUps)
        assertNotNull(app.backupTypeface.value)
        click("撤销上次恢复")
        click("确认撤销")
        see("已撤销上次恢复")
        assertEquals("之前", MyReplies.list(app).single().message)
        assertEquals(setOf(26L), RcmdRules.read(app.prefs).blockedUps)
        assertNull(app.backupTypeface.value)
    }

    @Test fun documentPickerCancelThenRoundTripSelectedFileWithNoDav() {
        app.library.put(Shelf.FAVORITE, Entry("BV2", "本地收藏"))
        openBackup()
        val activity = shadowOf(rule.activity)
        val resolver = shadowOf(app.contentResolver)
        val uri = Uri.parse("content://mock.test/backup.json")
        val output = ByteArrayOutputStream()
        resolver.registerOutputStream(uri, output)
        click("导入文件")
        rule.runOnIdle {
            val open = activity.nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, open.action)
            activity.receiveResult(open, Activity.RESULT_CANCELED, null)
        }
        see("已取消导入")
        click("导出文件")
        click("原生 JSON（所选内容）")
        rule.waitUntil(UI_WAIT) { activity.peekNextStartedActivityForResult() != null }
        rule.runOnIdle {
            val create = activity.nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, create.action)
            activity.receiveResult(create, Activity.RESULT_OK, Intent().setData(uri))
        }
        see("导出成功")
        assertTrue(String(output.toByteArray()).contains("本地收藏"))
        app.library.remove(Shelf.FAVORITE)
        resolver.registerInputStream(uri, output.toByteArray().inputStream())
        click("导入文件")
        rule.runOnIdle {
            val open = activity.nextStartedActivityForResult.intent
            activity.receiveResult(open, Activity.RESULT_OK, Intent().setData(uri))
        }
        see("我的收藏 1 条")
        assertTrue(app.library.list(Shelf.FAVORITE).isEmpty())
        click("恢复")
        see("恢复成功")
        assertEquals("本地收藏", app.library.list(Shelf.FAVORITE).single().title)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class UpstreamBackupEntryTest {
    @get:Rule val rule = androidx.compose.ui.test.junit4.createComposeRule()

    @Test fun upstreamDavUsesCorrectFilenameAndNeverUploadsOnRestore() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as TestApp
        app.webDavStore.save(WebDavConfig("https://example.invalid/root/", directory = "/folder/"))
        app.prefs.edit().putBoolean("dm", true).commit()
        val requests = java.util.concurrent.CopyOnWriteArrayList<okhttp3.Request>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .message("ok").code(200)
                .body("""{"setting":{"enableShowDanmaku":false},"video":{}}""".toResponseBody())
                .build()
        }.build()
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalApp provides app) {
                androidx.compose.material3.MaterialTheme { WebDavScreen({}, { WebDavClient(it, http) }) }
            }
        }
        fun click(text: String) = rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        click("上游设置")
        click("恢复设置")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("从 WebDAV 恢复？").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(app.prefs.getBoolean("dm", false))
        click("恢复")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("恢复成功", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(app.prefs.getBoolean("dm", true))
        val file = if (app.isTablet()) "pad" else "phone"
        assertEquals("/root/folder/PiliPlus/piliplus_settings_$file.json", requests.single().url.encodedPath)
        assertEquals("GET", requests.single().method)
    }
}

class InterruptedStartupApp : DiskRecoveryApp() {
    override fun onCreate() {
        prefs.edit().putInt("theme", 1).commit()
        library.put(Shelf.HISTORY, Entry("preserved", "保留"))
        check(!recoverRestore())
        val patch = mapOf("settings" to mapOf("theme" to 2))
        prepareRestore(patch)
        writePreferences(patch)
        reopen()
        super.onCreate()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = InterruptedStartupApp::class)
class BackupStartupEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun reopeningRestoresOriginalPreferencesBeforeRenderingHome() {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("测试投稿", substring = true).fetchSemanticsNodes().isNotEmpty() }
        val app = rule.activity.application as InterruptedStartupApp
        assertEquals(RestoreStartup.READY, app.restoreStartup)
        assertEquals(1, app.prefs.getInt("theme", -1))
        assertEquals("preserved", app.library.list(Shelf.HISTORY).single().id)
        assertNull(app.library.readSlot(BackupSlot.UNDO))
    }
}
