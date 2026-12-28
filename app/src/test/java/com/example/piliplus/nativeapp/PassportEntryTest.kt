package com.example.piliplus.nativeapp

import android.util.Base64
import android.view.WindowManager
import android.widget.EditText
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val IMPORT = "SESSDATA=fixture=; bili_jct=fixture-csrf; DedeUserID=42; unrelated=ignored"
private const val AUTH = """{"code":0,"data":{"status":0,"token_info":{"mid":42,"access_token":"mock-access","expires_in":3600},
    "cookie_info":{"cookies":[{"name":"SESSDATA","value":"fixture"},{"name":"DedeUserID","value":"42"},
    {"name":"bili_jct","value":"fixture-csrf"}]}}}"""
private const val CARDS = """{"code":0,"data":{"items":[{"card_goto":"av","goto":"av","param":"170001",
    "can_play":1,"title":"授权推荐投稿","three_point_v2":[{"type":"feedback","reasons":[{"id":7,"name":"内容不符"}]}]}]}}"""

class PassportApp : TestApp() {
    private val key by lazy {
        val publicKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public
        JSONObject().put("code", 0).put("data", JSONObject().put("hash", "fixture-salt")
            .put("key", Base64.encodeToString(publicKey.encoded, Base64.NO_WRAP))).toString()
    }
    @Volatile var gate: CountDownLatch? = null
    val entered = CountDownLatch(1)
    val returned = CountDownLatch(1)
    val portal = FakePortal().apply {
        onCall = { request ->
            when (request.url.encodedPath) {
                "/x/passport-login/web/qrcode/generate" -> FakePortal.qr
                "/x/passport-login/web/qrcode/poll" -> FakePortal.poll(86101)
                PassportRoute.KEY.path -> key
                PassportRoute.SEND.path -> """{"code":0,"data":{"captcha_key":"synthetic-ticket","recaptcha_url":""}}"""
                PassportRoute.SMS.path, PassportRoute.PASSWORD.path -> AUTH
                "/x/web-interface/nav" -> {
                    entered.countDown()
                    gate?.await(UI_WAIT, TimeUnit.MILLISECONDS)
                    returned.countDown()
                    FakePortal.profile
                }
                AppFeedRoute.FEED.path -> CARDS
                AppFeedRoute.DISLIKE.path, AppFeedRoute.CANCEL.path -> """{"code":0}"""
                else -> """{"code":0,"data":{}}"""
            }
        }
    }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PassportApp::class, qualifiers = "w411dp-h850dp")
class PassportEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as PassportApp
    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    private fun tap(text: String) = see(text).performClick()
    private fun input(label: String, value: String) {
        rule.runOnIdle {
            val field = rule.activity.window.decorView.findViewWithTag<EditText>(label)
            assertFalse(field.isSaveEnabled)
            assertTrue(field.isEnabled)
            field.setText(value)
        }
    }
    private fun open(method: String) {
        tap("我的")
        tap("扫码登录")
        tap(method)
        rule.runOnIdle { assertTrue(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) }
    }

    @Test fun importRejectsDuplicateThenVerifiesAndRestoresOnlyAllowedFields() {
        open("Cookie")
        input("本人账号的 Cookie", "$IMPORT; DedeUserID=84")
        tap("验证并导入")
        see("会话无效，请检查 SESSDATA、bili_jct 和 DedeUserID 是否完整且唯一").assertIsDisplayed()
        assertTrue(app.portal.calls.none { it.url.encodedPath.endsWith("/nav") })
        input("本人账号的 Cookie", IMPORT)
        tap("验证并导入")
        see("模拟账号").assertIsDisplayed()
        val saved = checkNotNull(app.portal.vault.read())
        assertFalse(saved.canUseApp())
        assertFalse(saved.cookie().contains("unrelated"))
        assertTrue(saved.cookie().contains("SESSDATA=fixture="))
        val restored = Accounts(app.accounts.api, app.portal.vault)
        restored.restore()
        assertEquals(42L, (restored.state.value as Identity.Signed).account.profile.mid)
        rule.runOnIdle { assertEquals(0, rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) }
    }

    @Test fun signedShelfAndLogoutKeepGuestFavoritesSeparate() {
        app.library.put(Shelf.FAVORITE, Entry("BV17x411w7KC", "游客独有"))
        app.library.put(Shelf.FAVORITE, Entry("BV17x411w7KC", "账号独有"), owner = 42)
        open("Cookie")
        input("本人账号的 Cookie", IMPORT)
        tap("验证并导入")
        see("模拟账号").assertIsDisplayed()
        see("我的收藏").performScrollTo().performClick()
        see("账号独有").assertIsDisplayed()
        rule.onNodeWithText("游客独有").assertDoesNotExist()
        rule.onNodeWithContentDescription("返回").performClick()
        see("退出登录").performScrollTo().performClick()
        tap("确认退出")
        see("游客").assertIsDisplayed()
        see("我的收藏").performScrollTo().performClick()
        see("游客独有").assertIsDisplayed()
        rule.onNodeWithText("账号独有").assertDoesNotExist()
        assertEquals("账号独有", app.library.list(Shelf.FAVORITE, 42).single().title)
    }

    @Test fun leavingFormWhileNavIsBlockedCannotSaveItsLateResponse() {
        open("Cookie")
        val gate = CountDownLatch(1)
        app.gate = gate
        try {
            input("本人账号的 Cookie", IMPORT)
            tap("验证并导入")
            rule.waitUntil(UI_WAIT) { app.entered.count == 0L }
            tap("密码")
            see("登录密码").assertIsDisplayed()
        } finally { gate.countDown() }
        rule.waitUntil(UI_WAIT) { app.returned.count == 0L }
        rule.waitForIdle()
        assertNull(app.portal.vault.read())
        assertTrue(app.accounts.state.value is Identity.Guest)
    }

    @Test fun smsRejectsBadInputBindsNumberAndSendsOnlyOnExplicitRequest() {
        open("短信")
        input("手机号", "1")
        tap("获取验证码")
        see("请检查区号和手机号").assertIsDisplayed()
        assertTrue(app.portal.calls.none { it.method == "POST" })
        input("手机号", "10000000000")
        tap("获取验证码")
        see("验证码已发送，5 分钟内有效").assertIsDisplayed()
        input("手机号", "10000000001")
        input("短信验证码", "000000")
        tap("确认登录")
        see("请先为此手机号获取验证码").assertIsDisplayed()
        input("手机号", "10000000000")
        input("短信验证码", "000000")
        tap("确认登录")
        see("模拟账号").assertIsDisplayed()
        assertEquals(listOf(PassportRoute.SEND.path, PassportRoute.SMS.path),
            app.portal.calls.filter { it.method == "POST" }.map { it.url.encodedPath })
        assertTrue(app.portal.vault.read()!!.canUseApp())
    }

    @Test fun passwordLoginThenOptInSubmitAndUndoFromHome() {
        open("密码")
        tap("确认登录")
        see("请输入账号和密码").assertIsDisplayed()
        input("手机号或邮箱", "fixture@example.invalid")
        input("登录密码", "synthetic-pass")
        tap("确认登录")
        see("模拟账号").assertIsDisplayed()
        val request = app.portal.calls.single { it.url.encodedPath == PassportRoute.PASSWORD.path }
        assertEquals("passport.bilibili.com", request.url.host)
        assertNull(request.url.query)
        assertNull(request.header("Cookie"))
        val form = request.body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertFalse(fields.values.any { it.contains("synthetic-pass") })
        assertEquals(256, Base64.decode(fields.getValue("password"), Base64.DEFAULT).size)
        assertFalse(String(app.portal.vault.read()!!.encode()).contains("synthetic-pass"))
        assertTrue(app.portal.calls.none { it.url.host == "app.bilibili.com" })
        app.prefs.edit().putInt(SOURCE_PREF, RecommendSource.APP.ordinal).apply()
        tap("账号管理")
        see("个性化推荐").assertExists()
        rule.onNode(isToggleable()).performScrollTo().assertIsDisplayed().assertIsOff().performClick()
        rule.waitForIdle()
        assertTrue((app.accounts.state.value as Identity.Signed).account.recommendations.value)
        rule.onNode(isToggleable()).assertIsOn()
        rule.onNodeWithContentDescription("返回").performClick()
        tap("首页")
        see("授权推荐投稿").assertIsDisplayed()
        rule.onNodeWithContentDescription("更多操作").performClick()
        tap("不感兴趣")
        see("提交 · 内容不符").assertIsDisplayed()
        assertFalse(app.portal.calls.any { "dislike" in it.url.encodedPath })
        tap("提交 · 内容不符")
        see("已提交平台 · 内容不符").assertIsDisplayed()
        tap("撤销")
        see("授权推荐投稿").assertIsDisplayed()
        val calls = app.portal.calls.filter { it.url.host == "app.bilibili.com" }
        assertEquals(AppFeedRoute.entries.map { it.path }, calls.map { it.url.encodedPath })
        for (call in calls) {
            assertNull(call.header("Cookie"))
            assertEquals("mock-access", call.url.queryParameter("access_key"))
            assertNotNull(call.url.queryParameter("sign"))
        }
        calls.drop(1).forEach {
            assertEquals("7", it.url.queryParameter("feedback_id"))
            assertNull(it.url.queryParameter("reason_id"))
            assertEquals("170001", it.url.queryParameter("id"))
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class PassportStateTest {
    @Test fun negativeInputsAndRiskResponsesAreRedactedAndNeverPersisted() {
        val portal = FakePortal()
        val api = portal.accounts.api
        listOf("", "SESSDATA=fixture", "$IMPORT\r\nx=1", "$IMPORT; bili_jct=c", "$IMPORT; bad").forEach {
            assertThrows(AccountFailure::class.java) { importedSession(it) }
        }
        val ticket = SmsTicket("86", "10000000000", "mock", 1)
        assertThrows(AccountFailure::class.java) { api.smsLogin(ticket, "86", ticket.phone, "000000", 300001) }
        assertEquals(60, ticket.remaining(1))
        assertEquals(0, ticket.remaining(60001))
        assertTrue(portal.calls.isEmpty())
        for (body in listOf("""{"code":-105,"message":"sensitive"}""",
            """{"code":0,"data":{"status":2,"url":"sensitive"}}""",
            """{"code":0,"data":{"recaptcha_url":"sensitive"}}""")) {
            portal.onCall = { body }
            val e = assertThrows(AccountFailure::class.java) { api.requestSms("86", ticket.phone) }
            assertFalse(e.readable().contains("sensitive"))
            assertTrue(e.readable().contains("验证"))
            assertNull(portal.vault.read())
        }
        assertThrows(AccountFailure::class.java) { passportSession(JSONObject(AUTH.replace("mid\":42", "mid\":84")).getJSONObject("data")) }
    }

    @Test fun accountReplacementCancelsTransportAndRejectsAnInFlightPage() {
        val f = FakePortal()
        val first = f.signIn()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val current = java.util.concurrent.atomic.AtomicReference<okhttp3.Call>()
        f.onCall = {
            if (it.url.encodedPath.endsWith("/nav")) FakePortal.profile.replace("42", "84")
            else {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                """{"code":0,"data":{}}"""
            }
        }
        val attempt = java.util.concurrent.FutureTask {
            runCatching {
                f.accounts.scoped(first) {
                    observing(current::set).signed("/x/web-interface/wbi/index/top/feed/rcmd", it)
                }
            }.exceptionOrNull()
        }
        Thread(attempt).start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(f.accounts.verify(f.accounts.ticket(), Session(84, "other", "csrf")))
            assertTrue(current.get().isCanceled())
        } finally { resume.countDown() }
        assertTrue(attempt.get(5, TimeUnit.SECONDS) is Expired)
        assertEquals(84L, f.vault.read()!!.mid)
    }

    @Test fun appAccessIsEncryptedSurvivesRestartAndExpiresIndependentlyOfWebLogin() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<TestApp>()
        val file = app.noBackupFilesDir.resolve("access-test")
        val keys = mutableMapOf<String, javax.crypto.SecretKey>()
        fun vault() = EncryptedVault(file, { alias ->
            keys.getOrPut(alias) { javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        }) { keys.remove(it) }
        val session = passportSession(JSONObject(AUTH).getJSONObject("data"))
        val f = FakePortal()
        f.onCall = { FakePortal.profile }
        vault().save(session)
        assertFalse(file.readText().contains("mock-access"))
        val restored = Accounts(f.accounts.api, vault())
        restored.restore()
        val owner = (restored.state.value as Identity.Signed).account
        assertFalse(owner.recommendations.value)
        assertTrue(owner.session.canUseApp())
        assertFalse(owner.session.canUseApp(Long.MAX_VALUE))
        assertFalse(owner.session.cookie().contains("mock-access"))
        owner.personalize(true)
        f.onCall = { """{"code":-101}""" }
        assertThrows(AccountFailure::class.java) { runBlocking { restored.personalFeed(owner, 1, RecommendSource.APP) } }
        assertSame(owner, (restored.state.value as Identity.Signed).account)
        assertEquals(42L, vault().read()!!.mid)
        vault().clear()
        assertTrue(keys.isEmpty())
    }

    @Test fun partitionsSeparateHistoryFiltersQueriesAndWebRequestsAcrossLogins() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<TestApp>()
        val f = FakePortal()
        val first = f.signIn()
        val row = Entry("BV17x411w7KC", "合成")
        for (id in listOf(0L, 42L, 84L)) {
            app.library.put(Shelf.HISTORY, row, 1000 + id, id)
            repeat(34) { app.library.put(Shelf.QUERY, Entry("q$it", "user$id"), owner = id) }
        }
        app.library.remove(Shelf.HISTORY, owner = 84L)
        assertNull(app.library.progress(Shelf.HISTORY, row.id, 84))
        assertEquals(1042L, app.library.progress(Shelf.HISTORY, row.id, 42))
        assertEquals(1000L, app.library.progress(Shelf.HISTORY, row.id))
        for (id in listOf(0L, 42L, 84L)) {
            val queries = app.library.list(Shelf.QUERY, id)
            assertEquals(30, queries.size)
            assertTrue(queries.all { it.title == "user$id" })
        }
        RcmdRules.dislike(app.feedbackPrefs(first), row.id)
        assertTrue(RcmdRules.read(app.prefs).disliked.isEmpty())
        val reason = FeedReason(false, 3, "合成", "av", 170001)
        first.personalize(true)
        assertThrows(AccountFailure::class.java) { runBlocking { f.accounts.feedback(first, reason, false) } }
        val key = "a".repeat(32)
        f.onCall = { FakePortal.profile.replace("42", "84").replace("\"isLogin\":true",
            """"isLogin":true,"wbi_img":{"img_url":"$key.png","sub_url":"$key.png"}""") }
        f.accounts.verify(f.accounts.ticket(), Session(84, "fixture", "csrf"))
        val other = (f.accounts.state.value as Identity.Signed).account
        assertFalse(first.recommendations.value)
        assertTrue(RcmdRules.read(app.feedbackPrefs(other)).disliked.isEmpty())
        assertFalse(other.recommendations.value)
        f.onCall = { """{"code":0,"data":{"item":[$VIDEO]}}""" }
        assertThrows(Expired::class.java) { runBlocking { f.accounts.personalFeed(first, 1, RecommendSource.WEB) } }
        other.personalize(true)
        for (source in listOf(RecommendSource.WEB, RecommendSource.DESKTOP)) {
            assertEquals(row.id, runBlocking { f.accounts.personalFeed(other, 1, source) }.single().entry.id)
            val request = f.calls.last()
            assertEquals("api.bilibili.com", request.url.host)
            assertNotNull(request.url.queryParameter("w_rid"))
            assertNull(request.url.queryParameter("access_key"))
            assertEquals(other.session.cookie(), request.header("Cookie"))
        }
    }
}
