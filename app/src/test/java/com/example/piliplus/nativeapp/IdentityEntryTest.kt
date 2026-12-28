package com.example.piliplus.nativeapp

import android.util.Base64
import android.widget.EditText
import android.webkit.JsPromptResult
import android.webkit.WebView
import androidx.core.view.allViews
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator

private const val UGC = "/x/player/wbi/playurl"
private const val OGV = "/ogv/player/playview"
private const val TV = "/x/tv/playurl"

class RoutedApp : TestApp() {
    private val key by lazy {
        val public = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public
        JSONObject().put("code", 0).put("data", JSONObject().put("hash", "fixture")
            .put("key", Base64.encodeToString(public.encoded, Base64.NO_WRAP))).toString()
    }
    val portal = FakePortal().apply {
        onCall = {
            when (it.url.encodedPath) {
                "/x/passport-login/web/qrcode/generate" -> FakePortal.qr
                "/x/passport-login/web/qrcode/poll" -> FakePortal.poll(86101)
                "/x/passport-tv-login/qrcode/auth_code" -> HD_QR
                "/x/passport-tv-login/qrcode/poll" -> HD_GRANT
                PassportRoute.KEY.path -> key
                PassportRoute.PASSWORD.path -> RISK
                VerificationStep.INFO.path -> INFO
                VerificationStep.PRE.path -> REG
                VerificationStep.SEND.path -> """{"code":0,"data":{"captcha_key":"fixture-ticket"}}"""
                VerificationStep.VERIFY.path -> """{"code":0,"data":{"code":"fixture-grant"}}"""
                VerificationStep.EXCHANGE.path -> HD_GRANT
                "/x/web-interface/nav" -> if ("DedeUserID=84" in it.header("Cookie").orEmpty())
                    J2_NAV.replace("42", "84").replace("模拟账号", "取流账号") else J2_NAV
                UGC -> """{"code":0,"data":${STREAM.replace("example.org","example.bilivideo.com")}}"""
                OGV -> """{"code":0,"data":{"video_info":${STREAM.replace("example.org","example.bilivideo.com")}}}"""
                TV -> """{"code":0,"data":{"quality":32,"durl":[{"url":"https://example.bilivideo.com/32.mp4"}]}}"""
                "/x/player/wbi/v2" -> """{"code":0,"data":{"last_play_cid":19,"last_play_time":0}}"""
                else -> """{"code":0,"data":{}}"""
            }
        }
    }
    internal val storage by lazy { TemporaryVault(this) }
    override val accounts by lazy { Accounts(portal.accounts.api, storage.vault) }
    override fun createPlayer(): ExoPlayer = TestExoPlayerBuilder(this).build()
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item)
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
    }
    fun prepare() {
        storage.vault.save(Session(84, "video-only", "b", "", "synthetic-access", Long.MAX_VALUE))
        check(accounts.verify(accounts.ticket(), Session(42, "primary", "a")))
    }
    val main get() = (accounts.state.value as Identity.Signed).account
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RoutedApp::class, qualifiers = "w411dp-h850dp")
class IdentityEntryTest {
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = rule.activity.application as RoutedApp
    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    private fun tap(text: String) {
        val item = see(text)
        if (!item.isDisplayed()) item.performScrollTo()
        item.assertIsDisplayed().performClick()
    }
    private fun input(label: String, value: String) {
        rule.runOnIdle { rule.activity.window.decorView.findViewWithTag<EditText>(label).setText(value) }
    }

    @Test fun hdScanFromMinePersistsOnlyAfterApprovalAndNav() {
        tap("我的")
        tap("扫码登录")
        tap("HD 扫码")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("等待扫码").fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1200)
        see("模拟账号").assertIsDisplayed()
        assertTrue(app.storage.vault.read()!!.canUseApp())
        assertEquals("fake-refresh", app.storage.vault.read()!!.refresh)
        assertEquals(listOf("/x/passport-tv-login/qrcode/auth_code", "/x/passport-tv-login/qrcode/poll",
            "/x/web-interface/nav"), app.portal.calls.map { it.url.encodedPath }.filterNot { "/web/qrcode/" in it }
            .filter { "/passport-tv-login/" in it || it.endsWith("/nav") })
    }

    @Test fun passwordRiskRequiresUserActionAndCancellationNeverSendsSms() {
        tap("我的")
        tap("扫码登录")
        tap("密码")
        input("手机号或邮箱", "synthetic@example.invalid")
        input("登录密码", "synthetic-password")
        tap("确认登录")
        see("绑定手机验证 · 100*****000").assertIsDisplayed()
        assertTrue(app.portal.calls.none { it.url.encodedPath == VerificationStep.PRE.path })
        tap("获取绑定手机验证码")
        see("请本人完成安全验证").assertIsDisplayed()
        tap("取消验证")
        see("已取消安全验证").assertExists()
        tap("取消手机验证")
        see("登录密码").assertExists()
        assertTrue(app.portal.calls.none { it.url.encodedPath == VerificationStep.SEND.path })
        assertNull(app.storage.vault.read())
    }

    @Test fun boundPhoneAfterSyntheticWidgetCallbackStillRequiresSmsAndNav() {
        tap("我的")
        tap("扫码登录")
        tap("密码")
        input("手机号或邮箱", "synthetic@example.invalid")
        input("登录密码", "synthetic-password")
        tap("确认登录")
        tap("获取绑定手机验证码")
        see("请本人完成安全验证").assertIsDisplayed()
        assertTrue(app.portal.calls.none { it.url.encodedPath == VerificationStep.SEND.path })
        // Robolectric never loads the external widget. Supply only its synthetic callback to
        // the actual WebChromeClient. The Passport and navigation checks remain in the UI path.
        rule.runOnIdle {
            val view = rule.activity.window.decorView.allViews.filterIsInstance<WebView>().single()
            assertFalse(view.isSaveEnabled)
            assertFalse(view.settings.allowFileAccess)
            assertFalse(view.settings.allowContentAccess)
            val callback = Class.forName("android.webkit.JsResult\$ResultReceiver")
            val receiver = java.lang.reflect.Proxy.newProxyInstance(callback.classLoader, arrayOf(callback)) { _, _, _ -> null }
            val result = JsPromptResult::class.java.getConstructor(callback).newInstance(receiver)
            val answer = """{"geetest_challenge":"challenge","geetest_validate":"fixture","geetest_seccode":"fixture|jordan"}"""
            assertTrue(view.webChromeClient!!.onJsPrompt(view, "https://verification.invalid/", "PiliPlusVerify", answer, result))
        }
        see("验证码已发送，5 分钟内有效").assertExists()
        assertNull(app.storage.vault.read())
        assertTrue(app.portal.calls.none { it.url.encodedPath == VerificationStep.VERIFY.path })
        input("绑定手机验证码", "000000")
        tap("确认登录")
        see("模拟账号").assertIsDisplayed()
        val requests = app.portal.calls.map { it.url.encodedPath }
        assertEquals(VerificationStep.entries.map { it.path } + "/x/web-interface/nav",
            requests.filter { path -> VerificationStep.entries.any { it.path == path } || path.endsWith("/nav") })
        assertEquals(42L, app.storage.vault.read()!!.mid)
    }

    @Test fun selectDifferentVideoAccountAndPlayFromHomeWithoutSharingHistory() {
        see("测试投稿")
        app.prepare()
        tap("我的")
        see("模拟账号").assertIsDisplayed()
        tap("账号管理")
        tap("视频取流")
        rule.onNode(hasText("UID 84") and hasAnyAncestor(isDialog())).performClick()
        see("UID 84 · 取流账号").assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        tap("首页")
        tap("测试投稿")
        see("480P").assertExists()
        val play = app.portal.calls.single { it.url.encodedPath == UGC }
        assertTrue(play.header("Cookie")!!.contains("DedeUserID=84"))
        assertNotNull(play.url.queryParameter("w_rid"))
        assertEquals("BV17x411w7KC", play.url.queryParameter("bvid"))
        assertEquals("19", play.url.queryParameter("cid"))
        assertEquals("1", play.url.queryParameter("fourk"))
        assertNull(play.url.queryParameter("access_key"))
        val progress = app.portal.calls.single { it.url.encodedPath == "/x/player/wbi/v2" }
        assertTrue(progress.header("Cookie")!!.contains("DedeUserID=42"))
        assertEquals(42L, app.storage.vault.roster().selected)
    }

    @Test fun incognitoLeavesSelectedPlaybackAccountOutOfEveryStreamRequest() {
        see("测试投稿")
        app.prepare()
        assertTrue(app.accounts.assign(app.accounts.ticket(), app.main, Purpose.VIDEO, 84))
        app.prefs.edit().putBoolean("private", true).apply()
        val uses = app.portal.calls.size
        // The public TestApp deliberately refuses playurl. No retry may borrow a signed grant.
        assertThrows(java.io.IOException::class.java) {
            runBlocking { app.authorizedVideo(app.main, "BV17x411w7KC", 19, 32, true) }
        }
        assertThrows(java.io.IOException::class.java) {
            runBlocking { app.authorizedEpisode(app.main, Episode(22, 19, "第一集", "", true), 32, true) }
        }
        assertThrows(java.io.IOException::class.java) {
            runBlocking { app.authorizedCast(app.main, CastTarget(true, 22, 19, "第一集"), 32) }
        }
        assertEquals(uses, app.portal.calls.size)
    }

    @Test fun episodeDoesNotAdoptMediaUidProgressOrForwardItsAccessKeyToFlac() {
        see("测试投稿")
        app.prepare()
        assertTrue(app.accounts.assign(app.accounts.ticket(), app.main, Purpose.VIDEO, 84))
        val episode = Episode(22, 19, "第一集", "", true)
        val season = Season(Entry("ss:7", "测试番剧"), "", emptyList(), emptyList())
        app.library.put(Shelf.HISTORY, Entry("ep:22", "主账号进度"), 1234, 42)
        app.prefs.edit().putBoolean("separateTracks", true).commit()
        val raw = JSONObject(STREAM.replace("example.org", "example.bilivideo.com"))
        val flac = JSONObject().put("id", 30251).put("codecs", "flac")
            .put("base_url", "https://example.bilivideo.com/track?access_key=synthetic-access")
        raw.getJSONObject("dash").put("flac", JSONObject().put("audio", flac))
        val result = JSONObject().put("ep_id", 22).put("cid", 19).put("season_id", 7).put("video_info", raw)
            .put("play_view_business_info", JSONObject("""{"user_status":{"watch_progress":{"current_watch_progress":9999}}}"""))
        app.portal.onCall = { request ->
            check(request.url.encodedPath == OGV && request.header("Cookie")!!.contains("DedeUserID=84"))
            JSONObject().put("code", 0).put("data", result).toString()
        }
        val (media, offset) = runBlocking { app.episodeStart(app.main, season, episode, null) }
        assertEquals(1234L, offset)
        assertNull(media.remotePosition)
        assertFalse(media.stream.audioTracks.any { it.id == 30251 })
        assertEquals(7L, media.seasonId)
        result.put("season_id", 8)
        assertThrows(java.io.IOException::class.java) {
            runBlocking { app.episodeStart(app.main, season, episode, null) }
        }
    }

    @Test fun ogvAndCastCarryOnlyTheSelectedGrantAndRejectRestrictedMedia() {
        see("测试投稿")
        app.prepare()
        assertTrue(app.accounts.assign(app.accounts.ticket(), app.main, Purpose.VIDEO, 84))
        val episode = Episode(22, 19, "第一集", "", true)
        val cast = CastTarget(true, 22, 19, "第一集")
        val media = runBlocking { app.authorizedEpisode(app.main, episode, 32, true) }
        assertEquals(32, media.stream.quality)
        val ogv = app.portal.calls.last()
        assertEquals(OGV, ogv.url.encodedPath)
        assertTrue(ogv.header("Cookie")!!.contains("DedeUserID=84"))
        assertEquals("ogv", ogv.url.queryParameter("biz_type"))
        assertNotNull(ogv.url.queryParameter("w_rid"))
        val stream = runBlocking { app.authorizedCast(app.main, cast, 32) }
        assertEquals("https://example.bilivideo.com/32.mp4", stream.url)
        val request = app.portal.calls.last()
        assertEquals(TV, request.url.encodedPath)
        assertEquals("synthetic-access", request.url.queryParameter("access_key"))
        assertEquals("synthetic-access", request.url.queryParameter("mobile_access_key"))
        assertNotNull(request.url.queryParameter("sign"))
        for (extra in listOf("\"is_drm\":1", "\"cid\":20", "\"rights\":{\"can_watch\":0}")) {
            app.portal.onCall = { """{"code":0,"data":{$extra,"video_info":${STREAM.replace("example.org","example.bilivideo.com")}}}""" }
            assertThrows(AccountFailure::class.java) { runBlocking { app.authorizedEpisode(app.main, episode, 32, true) } }
            assertEquals(OGV, app.portal.calls.last().url.encodedPath)
        }
        app.portal.onCall = { """{"code":0,"data":{"quality":32,"durl":[{"url":"https://example.bilivideo.com/video?access_key=synthetic-access"}]}}""" }
        assertThrows(AccountFailure::class.java) { runBlocking { app.authorizedCast(app.main, cast, 32) } }
    }
}
