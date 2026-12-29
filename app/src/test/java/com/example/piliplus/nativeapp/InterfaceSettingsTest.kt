package com.example.piliplus.nativeapp

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val ART = """{"id_str":"700000000000000003","type":"DYNAMIC_TYPE_DRAW",
 "modules":{"module_author":{"name":"画师","mid":9},
 "module_dynamic":{"major":{"type":"MAJOR_TYPE_OPUS","opus":{"title":"合成图文",
 "pics":[{"url":"//i0.hdslb.com/a.png","live_url":"//a.bilivideo.com/example.mp4"},
 {"url":"//i0.hdslb.com/b.png"}]}}}}}"""

class InterfaceTestApp : TestApp() {
    @Volatile var checks = 0
    val start = CountDownLatch(1)
    val finish = CountDownLatch(1)
    override fun nativeReleases(): JSONArray {
        checks++
        return JSONArray("""[{"target_commitish":"native-android","tag_name":"v1.2.3"}]""")
    }
    override fun pictureBytes(url: String): ByteArray {
        start.countDown()
        finish.await(UI_WAIT, TimeUnit.MILLISECONDS)
        throw IOException("simulated")
    }
    override fun newImageLoader() = coil.ImageLoader.Builder(this).okHttpClient(
        OkHttpClient.Builder().addInterceptor { throw IOException("simulated") }.build()).build()
    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/web-dynamic/v1/detail?" in url -> """{"code":0,"data":{"item":$ART}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = InterfaceTestApp::class, qualifiers = "w411dp-h850dp")
class InterfaceSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PiliApp
    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    private fun tap(text: String) = see(text).performScrollTo().performClick()
    private fun enter(group: String) {
        see("我的").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        tap(group)
    }
    private fun saved(key: String, value: Any) {
        rule.waitForMainCallback { app.prefs.all[key] == value }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithTag("settings-ready").fetchSemanticsNodes().size == 1 }
    }

    @Test fun navigationEdgeRespectsEditorBeforeClosingGroup() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("导航设置")
            tap("侧滑关闭二级页面")
            saved("slideDismissReplyPage", true)
            tap("弹簧质量")
            see("保存").assertExists()
            rule.onRoot().performTouchInput { swipe(Offset(6f, center.y), center, 480) }
            see("侧滑关闭二级页面").assertExists()
            rule.onRoot().performTouchInput { swipe(Offset(width - 6f, center.y), center, 480) }
            see("恢复默认设置").assertExists()
            rule.onNodeWithText("侧滑关闭二级页面").assertDoesNotExist()
        }
    }

    @Test fun networkEditorSavesOnlyValidLocalProxyAndResetRestoresSystem() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("其它设置")
            tap("设置代理")
            see("保存").assertIsDisplayed()
            val input = rule.onNode(hasSetTextAction())
            input.performTextReplacement("user@host:8080")
            see("保存").assertIsNotEnabled()
            input.performTextReplacement("proxy.example:3128")
            see("保存").performClick()
            saved(GUEST_PROXY, "proxy.example:3128")
            val policy = GuestNetwork.from(app.prefs.all)
            assertEquals(guestProxy("proxy.example:3128"), policy.proxy)
            val backup = runBlocking { exportBackup(app.collectBackup(1), BackupFormat.NATIVE) }
            assertFalse(String(backup).contains("proxy.example"))
            tap("重置本组")
            see("确认重置").performClick()
            rule.waitForMainCallback { !app.prefs.contains(GUEST_PROXY) }
            assertNull(GuestNetwork.from(app.prefs.all).proxy)
        }
    }

    @Test fun releaseCheckFromSettingsRejectsOtherBranchesAndDrafts() {
        val feed = JSONArray("""[{"target_commitish":"main","tag_name":"v9.0.0"},
            {"target_commitish":"native-android","tag_name":"v2.0.0","draft":true},
            {"tag_name":"native-android-v1.3.1"},{"tag_name":"native-android-v1.12.0"}]""")
        assertEquals("native-android-v1.12.0", newerNativeTag("1.0.0", feed))
        assertNull(newerNativeTag("1.12.0", feed))
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("其它设置")
            assertEquals(0, (app as InterfaceTestApp).checks)
            tap("检查更新")
            see("发现新版本").assertIsDisplayed()
            see("稍后").performClick()
            assertEquals(1, (app as InterfaceTestApp).checks)
        }
    }

    @Test fun imageGridMenuSuppressesLoadingWhilePreservingNormalTap() {
        val testApp = app as InterfaceTestApp
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("其它设置")
            tap("长按/右键显示图片菜单")
            saved("enableImgMenu", true)
            tap("静默下载图片")
            saved("silentDownImg", true)
            tap("预览 Live Photo")
            saved("enableLivePhoto", false)
        }
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("https://t.bilibili.com/700000000000000003")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            see("合成图文")
            val first = rule.onNodeWithContentDescription("动态图片 1")
            first.performSemanticsAction(SemanticsActions.OnLongClick)
            see("保存全部").assertIsDisplayed()
            see("取消").performClick()
            first.performClick()
            see("1 / 2").assertExists()
            rule.onNodeWithText("LIVE").assertDoesNotExist()
            see("图片操作").performClick()
            see("保存图片").performClick()
            try {
                rule.waitForMainCallback { testApp.start.count == 0L }
                rule.onNodeWithText("正在下载图片", substring = true).assertDoesNotExist()
            } finally { testApp.finish.countDown() }
        }
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    @Test fun physicalSpringCacheAndMediaOrigins() {
        val spec = tabSpring(mapOf("tabPhysical" to true, "tabMass" to 2f, "tabStiffness" to 800f, "tabDamping" to 80f))
        assertEquals(1f, spec.dampingRatio, .001f)
        assertEquals(400f, spec.stiffness, .001f)
        assertNull(pictureSource("https://cdn.hdslb.com.evil.org/a", true))
        assertNull(pictureSource("https://foo@cdn.hdslb.com/a", false))
        assertEquals("https://a.bilivideo.com/example.mp4", parseDynamic(org.json.JSONObject(ART)).pictures.first().live)
        assertNull(guestProxy("127.0.0.1:65536"))
        assertNull(guestProxy("192.999.0.1:1080"))
        val off = app.pictureLoader(mapOf("imageDiskMiB" to 0))
        assertNull(off.diskCache)
        off.shutdown()
        val on = app.pictureLoader(mapOf("imageDiskMiB" to 16))
        assertEquals(16L * 1024 * 1024, on.diskCache!!.maxSize)
        on.shutdown()
    }

    @Test @Config(application = SignedTestApp::class)
    fun quickFavoriteUsesSelectedAccountFolderAndLongPressKeepsChooser() {
        val signed = app as SignedTestApp
        signed.portal.onCall = { req ->
            when (req.url.encodedPath.substringAfterLast('/')) {
                "nav" -> FakePortal.profile
                "list-all" -> """{"code":0,"data":{"list":[{"id":7,"title":"初始夹","fav_state":0},{"id":9,"title":"目标夹","fav_state":0}]}}"""
                "batch-deal" -> """{"code":0}"""
                else -> """{"code":-352}"""
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            enter("其它设置")
            tap("快速收藏")
            saved("enableQuickFav", true)
            tap("快速收藏文件夹")
            see("目标夹").performClick()
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("选择快速收藏文件夹").fetchSemanticsNodes().isEmpty() }
            repeat(2) { rule.onNodeWithContentDescription("返回").performClick() }
            see("首页").performClick()
            see("测试投稿").performClick()
            val chip = see("在线收藏").performScrollTo()
            chip.performSemanticsAction(SemanticsActions.OnLongClick)
            see("选择在线收藏夹").assertExists()
            see("取消").performClick()
            assertFalse(signed.portal.calls.any { it.url.encodedPath.endsWith("batch-deal") })
            chip.performClick()
            rule.waitForMainCallback { signed.portal.calls.any { it.url.encodedPath.endsWith("batch-deal") } }
            val body = signed.portal.calls.single { it.url.encodedPath.endsWith("batch-deal") }.body as FormBody
            val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
            assertEquals("17:2", fields["resources"])
            assertEquals("9", fields["add_media_ids"])
            assertEquals("", fields["del_media_ids"])
            assertEquals("mock-csrf", fields["csrf"])
        }
    }
}
