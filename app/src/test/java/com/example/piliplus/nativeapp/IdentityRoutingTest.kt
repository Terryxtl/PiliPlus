package com.example.piliplus.nativeapp

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal const val HD_KEY = "0123456789abcdef0123456789abcdef"
internal const val HD_QR = """{"code":0,"data":{"auth_code":"$HD_KEY","url":"https://passport.bilibili.com/x/passport-tv-login/h5/qrcode/auth?auth_code=$HD_KEY"}}"""
internal const val HD_GRANT = """{"code":0,"data":{"mid":42,"access_token":"fake-app","refresh_token":"fake-refresh","expires_in":3600,
    "cookie_info":{"cookies":[{"name":"DedeUserID","value":"42"},{"name":"SESSDATA","value":"fake-session"},{"name":"bili_jct","value":"fake-csrf"}]}}}"""
internal const val RISK = """{"code":0,"data":{"status":2,"url":"https://passport.bilibili.com/h5-app/passport/risk/verify?tmp_token=testtmp&request_id=testreq&source=risk"}}"""
internal const val INFO = """{"code":0,"data":{"account_info":{"mid":42,"tel_verify":true,"bind_tel":true,"hide_tel":"100*****000"}}}"""
internal const val REG = """{"code":0,"data":{"gee_gt":"samplegt","gee_challenge":"challenge","recaptcha_token":"private-token"}}"""
private const val PROOF = """{"geetest_challenge":"challenge","geetest_validate":"verified","geetest_seccode":"verified|jordan"}"""

internal class TemporaryVault(context: Context) {
    val file = context.noBackupFilesDir.resolve("routing-test")
    private val keys = mutableMapOf<String, SecretKey>()
    val vault = EncryptedVault(file, { alias ->
        keys.getOrPut(alias) { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
    }) { keys.remove(it) }
}

private fun Request.form(): Map<String,String> {
    val fields = body as FormBody
    return (0 until fields.size).associate { fields.name(it) to fields.value(it) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class IdentityRoutingTest {
    private val f = FakePortal()
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val api = f.accounts.api

    @Test fun hdUsesSignedPostChecksQrAndMatchesGrantToCookie() {
        f.onCall = { HD_QR }
        val qr = api.hdChallenge()
        val call = f.calls.single()
        assertEquals("POST", call.method)
        assertEquals("passport.bilibili.com", call.url.host)
        assertEquals("/x/passport-tv-login/qrcode/auth_code", call.url.encodedPath)
        assertEquals("android_hd", call.url.queryParameter("mobi_app"))
        assertEquals("0", call.url.queryParameter("local_id"))
        assertNotNull(call.url.queryParameter("sign"))
        for ((code, state) in listOf(86039 to Scan.Waiting, 86090 to Scan.Confirm, 86038 to Scan.Timeout)) {
            f.onCall = { """{"code":$code}""" }
            assertSame(state, api.hdPoll(qr))
        }
        f.onCall = { HD_GRANT }
        val session = (api.hdPoll(qr) as Scan.Approved).session
        assertEquals("fake-refresh", session.refresh)
        assertEquals("fake-app", session.accessKey)
        assertTrue(session.canUseApp())
        assertFalse(session.cookie().contains("refresh"))
        f.calls.drop(1).forEach {
            assertNull(it.header("Cookie"))
            assertEquals(HD_KEY, it.url.queryParameter("auth_code"))
            assertEquals("POST", it.method)
        }
        for (bad in listOf(HD_QR.replace("passport.bilibili.com", "evil.invalid"),
            HD_QR.replace("?auth_code=", "?redirect=x&auth_code="), HD_QR.replaceFirst(HD_KEY, HD_KEY.reversed()))) {
            f.onCall = { bad }
            assertThrows(AccountFailure::class.java) { api.hdChallenge() }
        }
        f.onCall = { HD_GRANT.replace("\"mid\":42", "\"mid\":84") }
        assertThrows(AccountFailure::class.java) { api.hdPoll(qr) }
        assertNull(f.vault.read())
    }

    @Test fun boundVerificationKeepsTokenNativeAndConfirmsOnlyViaPassport() {
        val check = assertThrows(PhoneCheck::class.java) { checkPassportResponse(JSONObject(RISK)) }
        assertFalse(check.readable().contains("testtmp"))
        f.onCall = { INFO }
        val phone = api.boundPhone(check)
        assertEquals("100*****000", phone.masked)
        assertEquals("testtmp", f.calls.last().url.queryParameter("tmp_code"))
        f.onCall = { REG }
        val registration = api.registration()
        assertFalse(captchaHtml(registration).contains("private-token"))
        assertThrows(AccountFailure::class.java) { registration.proof(JSONObject()) }
        val proof = registration.proof(JSONObject(PROOF))
        assertEquals(2, f.calls.size)
        f.onCall = { """{"code":0,"data":{"captcha_key":"ticket"}}""" }
        val ticket = api.sendBoundSms(phone, proof)
        assertEquals("private-token", f.calls.last().form()["recaptcha_token"])
        assertEquals("verified", f.calls.last().form()["gee_validate"])
        assertEquals(check.referer, f.calls.last().header("Referer"))
        assertThrows(AccountFailure::class.java) {
            api.confirmBoundSms(BoundSms(phone, "expired", SystemClock.elapsedRealtime() - 300001L), "000000")
        }
        assertEquals(3, f.calls.size)
        f.onCall = {
            when (it.url.encodedPath) {
                VerificationStep.VERIFY.path -> """{"code":0,"data":{"code":"grant"}}"""
                VerificationStep.EXCHANGE.path -> HD_GRANT
                else -> error("unexpected request")
            }
        }
        assertEquals(42L, api.confirmBoundSms(ticket, "000000").mid)
        assertEquals(VerificationStep.entries.map { it.path }, f.calls.map { it.url.encodedPath })
        assertEquals("testreq", f.calls[3].form()["request_id"])
        assertEquals("grant", f.calls.last().form()["code"])
        assertEquals("authorization_code", f.calls.last().form()["grant_type"])
        assertTrue(f.calls.all { it.header("Cookie") == null && it.url.host == "passport.bilibili.com" })
        assertNull(f.vault.read())
    }

    @Test fun urlTrustAndBindingChecksRejectInjectionAndUnverifiedPhone() {
        for (body in listOf(RISK.replace("passport.bilibili.com", "attacker.invalid"),
            RISK.replace("source=risk", "source=risk&source=risk"), RISK.replace("https:", "http:"))) {
            val err = assertThrows(AccountFailure::class.java) { checkPassportResponse(JSONObject(body)) }
            assertFalse(err is PhoneCheck)
            assertFalse(err.readable().contains("testtmp"))
        }
        val check = assertThrows(PhoneCheck::class.java) { checkPassportResponse(JSONObject(RISK)) }
        f.onCall = { INFO.replace("true", "false") }
        assertThrows(AccountFailure::class.java) { api.boundPhone(check) }
        assertEquals(1, f.calls.size)
        assertThrows(AccountFailure::class.java) { Registration("x\"></script>", "abc", "token") }
    }

    @Test fun refreshRotatesAfterNavWithoutChangingSelectionOrReplayingFeedback() {
        val store = TemporaryVault(app)
        store.vault.save(Session(42, "old", "web", "", "old-access", 1, "old-refresh"))
        store.vault.save(Session(84, "main", "csrf"))
        store.vault.assign(84, Purpose.RECOMMEND, 42)
        val accounts = Accounts(api, store.vault)
        f.onCall = { request ->
            when (request.url.encodedPath) {
                "/x/web-interface/nav" -> if ("DedeUserID=84" in request.header("Cookie").orEmpty())
                    J2_NAV.replace("42", "84") else J2_NAV
                "/x/passport-login/oauth2/refresh_token" -> HD_GRANT
                AppFeedRoute.FEED.path -> """{"code":0,"data":{"items":[]}}"""
                AppFeedRoute.DISLIKE.path -> """{"code":-101}"""
                else -> error("unexpected request")
            }
        }
        accounts.restore()
        val main = (accounts.state.value as Identity.Signed).account
        val rec = main.forUse(Purpose.RECOMMEND)!!
        rec.personalize(true)
        runBlocking { accounts.personalFeed(rec, 1, RecommendSource.APP) }
        val refresh = f.calls.single { it.url.encodedPath.endsWith("/refresh_token") }
        assertNull(refresh.url.query)
        assertNull(refresh.header("Cookie"))
        assertEquals("old-refresh", refresh.form()["refresh_token"])
        assertEquals("old-access", refresh.form()["access_key"])
        assertEquals("fake-app", f.calls.last().url.queryParameter("access_key"))
        assertFalse(store.file.readText().contains("fake-refresh"))
        assertEquals("fake-refresh", store.vault.read(42).refresh)
        assertEquals(84L, store.vault.read()!!.mid)
        assertThrows(GrantRejected::class.java) {
            runBlocking { accounts.feedback(rec, FeedReason(true, 1, "反馈", "av", 17), false) }
        }
        assertEquals(1, f.calls.count { it.url.encodedPath == AppFeedRoute.DISLIKE.path })
        assertFalse(store.vault.read(42).canUseApp())
        assertTrue(store.vault.read(42).cookie().contains("fake-session"))
        assertSame(main, (accounts.state.value as Identity.Signed).account)
        store.vault.clear()
    }

    @Test fun expiredWebCookieRenewsOnlyTheAlreadySavedAccount() {
        f.vault.save(Session(42, "old", "web", "", "old-access", 1, "old-refresh"))
        f.onCall = {
            if (it.url.encodedPath.endsWith("/refresh_token")) HD_GRANT
            else if ("fake-session" in it.header("Cookie").orEmpty()) J2_NAV
            else """{"code":-101}"""
        }
        f.accounts.restore()
        assertTrue(f.accounts.state.value is Identity.Signed)
        assertEquals("fake-refresh", f.vault.read()!!.refresh)
        assertEquals(listOf("/x/web-interface/nav", "/x/passport-login/oauth2/refresh_token",
            "/x/web-interface/nav"), f.calls.map { it.url.encodedPath })
        val retry = Accounts(api, f.vault)
        f.onCall = { """{"code":-101}""" }
        retry.restore()
        assertTrue(retry.state.value is Identity.Guest)
        assertNull(f.vault.read())
    }

    @Test fun captchaRetryBindsOnlyTheServerRegistrationAndTheEnteredPhone() {
        f.onCall = { """{"code":-105,"data":{"recaptcha_url":"https://passport.bilibili.com/verify?gee_gt=samplegt&gee_challenge=challenge&recaptcha_token=private-token"}}""" }
        val registration = assertThrows(Registration::class.java) { api.requestSms("86", "10000000000") }
        assertEquals(1, f.calls.size)
        assertFalse(registration.readable().contains("private-token"))
        f.onCall = { """{"code":0,"data":{"captcha_key":"bound"}}""" }
        val ticket = api.requestSms("86", "10000000000", registration.proof(JSONObject(PROOF)))
        assertEquals("bound", ticket.key)
        val request = f.calls.last()
        assertEquals("private-token", request.form()["recaptcha_token"])
        assertEquals("verified", request.form()["gee_validate"])
        assertEquals("challenge", request.form()["gee_challenge"])
        assertEquals("10000000000", request.form()["tel"])
        assertNull(request.url.query)
        assertNull(request.header("Cookie"))
    }

    @Test fun feedbackIsNeverBorrowedFromMainEvenWithTwoValidGrants() {
        val store = TemporaryVault(app).vault
        store.save(Session(84, "other", "b", "", "second-access", Long.MAX_VALUE))
        store.save(Session(42, "primary", "a", "", "main-access", Long.MAX_VALUE))
        val accounts = Accounts(api, store)
        f.onCall = {
            if (it.url.host == "app.bilibili.com") """{"code":0}"""
            else if ("DedeUserID=84" in it.header("Cookie").orEmpty()) J2_NAV.replace("42", "84") else J2_NAV
        }
        accounts.restore()
        fun main() = (accounts.state.value as Identity.Signed).account
        assertTrue(accounts.assign(accounts.ticket(), main(), Purpose.RECOMMEND, 84))
        val selected = main().forUse(Purpose.RECOMMEND)!!
        val reason = FeedReason(false, 2, "测试原因", "av", 170001)
        assertThrows(AccountFailure::class.java) { runBlocking { accounts.feedback(selected, reason, false) } }
        selected.personalize(true)
        runBlocking { accounts.feedback(selected, reason, false) }
        assertEquals("second-access", f.calls.last().url.queryParameter("access_key"))
        assertNull(f.calls.last().header("Cookie"))
        assertNotSame(app.feedbackPrefs(main()), app.feedbackPrefs(selected))
        assertTrue(accounts.assign(accounts.ticket(), main(), Purpose.RECOMMEND, 0))
        assertThrows(Expired::class.java) { runBlocking { accounts.feedback(selected, reason, true) } }
        assertEquals(1, f.calls.count { it.url.host == "app.bilibili.com" })
        assertNull(main().forUse(Purpose.RECOMMEND))
        store.clear()
    }

    @Test fun untrustedHostCannotReceiveCookiesOrCsrf() {
        val session = Session(42, "web", "csrf")
        for (host in listOf("https://api.bilibili.com.invalid", "http://api.bilibili.com",
            "https://api.bilibili.com:1234", "https://other@api.bilibili.com")) {
            assertThrows(IllegalArgumentException::class.java) {
                api.signed("/x/example", session, form = emptyMap(), host = host)
            }
        }
        assertTrue(f.calls.isEmpty())
    }

    @Test fun invalidOrInterruptedRefreshCannotReplaceOrResurrect() {
        val old = Session(42, "old", "web", "", "old-access", 1, "old-refresh")
        f.vault.save(old)
        f.onCall = { J2_NAV }
        f.accounts.restore()
        val main = (f.accounts.state.value as Identity.Signed).account
        f.onCall = { HD_GRANT.replace("42", "84") }
        assertThrows(AccountFailure::class.java) { f.accounts.ensureGrant(main, null, {}) }
        assertSame(old, f.vault.read())
        f.onCall = { throw IOException("offline") }
        assertThrows(IOException::class.java) { f.accounts.ensureGrant(main, null, {}) }
        assertSame(old, f.vault.read())
        f.onCall = {
            f.onCall = { """{"code":0}""" }
            f.accounts.logout()
            HD_GRANT
        }
        assertThrows(Expired::class.java) { f.accounts.ensureGrant(main, null, {}) }
        assertNull(f.vault.read())
    }

    @Test fun removalDetachesAllUsesAndStaleRolesCannotSubmit() {
        val store = TemporaryVault(app).vault
        store.save(Session(84, "other", "b"))
        store.save(Session(42, "main", "a"))
        val accounts = Accounts(api, store)
        f.onCall = { if ("DedeUserID=84" in it.header("Cookie").orEmpty()) J2_NAV.replace("42", "84") else J2_NAV }
        accounts.restore()
        fun main() = (accounts.state.value as Identity.Signed).account
        assertNull(main().forUse(Purpose.VIDEO))
        for (purpose in Purpose.entries) assertTrue(accounts.assign(accounts.ticket(), main(), purpose, 84))
        val history = main().forUse(Purpose.HISTORY)!!
        val rec = main().forUse(Purpose.RECOMMEND)!!
        rec.personalize(true)
        history.setReporting(true)
        assertThrows(Expired::class.java) { accounts.scoped(history) { profile(it) } }
        accounts.removeSaved(84, accounts.roster.value)
        assertFalse(history.reportHistory.value)
        assertFalse(rec.recommendations.value)
        val count = f.calls.size
        assertThrows(Expired::class.java) { accounts.scopedFor(history, Purpose.HISTORY) { profile(it) } }
        assertEquals(count, f.calls.size)
        assertTrue(Purpose.entries.all { main().forUse(it) == null })
        store.save(Session(84, "replacement", "b"))
        store.select(42)
        val restart = Accounts(api, store)
        restart.restore()
        assertTrue(Purpose.entries.all { (restart.state.value as Identity.Signed).account.forUse(it) == null })
        store.clear()
    }
}
