package com.example.piliplus.nativeapp

import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator

open class MemoryVault : Vault {
    private val entries = mutableMapOf<Long, Session>()
    var stored: Session? = null
        set(value) {
            if (value != null) entries[value.mid] = value
            field = value
        }
    override fun roster() = Roster(stored?.mid, entries.keys.sorted())
    override fun save(session: Session) { stored = session }
    override fun select(mid: Long) { stored = read(mid) }
    override fun read(mid: Long) = entries.getValue(mid)
    override fun remove(mid: Long) {
        entries.remove(mid)
        if (stored?.mid == mid) stored = null
    }
    override fun clear() { entries.clear(); stored = null }
}

// The interceptor never calls proceed. All requests and responses remain inside the test process.
class FakePortal(val vault: MemoryVault = MemoryVault()) {
    val calls = CopyOnWriteArrayList<Request>()
    var onCall: (Request) -> String = { error("unconfigured route") }
    var code = 200
    var cookies = true
    val accounts = Accounts(AccountApi(OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        calls.add(req)
        val json = onCall(req)
        Response.Builder().request(req).code(code).protocol(Protocol.HTTP_1_1)
            .message("fixture").body(json.toResponseBody()).apply {
                if (code == 302) header("Location", "https://untrusted.invalid/")
                if (cookies && req.url.encodedPath.endsWith("/poll")) {
                    for (stub in listOf("SESSDATA=synthetic", "bili_jct=mock-csrf", "DedeUserID=42", "extra=ignore"))
                        addHeader("Set-Cookie", "$stub; Secure; HttpOnly; Path=/")
                }
            }.build()
    }.build()), vault)

    fun signIn(): Active {
        accounts.restore()
        onCall = { profile }
        check(accounts.verify(accounts.ticket(), Session(42, "synthetic", "mock-csrf")))
        return (accounts.state.value as Identity.Signed).account
    }

    companion object {
        const val profile = """{"code":0,"data":{"mid":42,"uname":"模拟账号","isLogin":true}}"""
        const val qr = """{"code":0,"data":{"url":"https://passport.bilibili.com/h5-app/passport/login/scan?qrcode_key=sample","qrcode_key":"sample"}}"""
        fun poll(code: Int) = """{"code":0,"data":{"code":$code}}"""
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionTest {
    private val f = FakePortal()

    @Test fun qrRoundTripPollAndRestore() {
        f.onCall = { FakePortal.qr }
        val challenge = f.accounts.api.challenge()
        val bitmap = qrBitmap(challenge.url)
        val pixels = IntArray(640 * 640)
        bitmap.getPixels(pixels, 0, 640, 0, 0, 640, 640)
        val qr = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(640, 640, pixels)))
        assertEquals(challenge.url, QRCodeReader().decode(qr).text)
        for ((code, state) in listOf(86101 to Scan.Waiting, 86090 to Scan.Confirm, 86038 to Scan.Timeout)) {
            f.onCall = { FakePortal.poll(code) }
            assertEquals(state, f.accounts.api.poll(challenge))
        }
        f.onCall = { FakePortal.poll(0) }
        val approved = f.accounts.api.poll(challenge) as Scan.Approved
        assertTrue(f.calls.all { it.header("Cookie") == null })
        f.onCall = { FakePortal.profile }
        f.accounts.verify(f.accounts.ticket(), approved.session)
        assertFalse(f.calls.last().header("Cookie")!!.contains("extra"))
        assertFalse(approved.session.toString().contains("synthetic"))
        val restart = Accounts(f.accounts.api, f.vault)
        restart.restore()
        assertEquals(42L, (restart.state.value as Identity.Signed).account.profile.mid)
        f.onCall = { """{"code":0}""" }
        assertTrue(restart.logout())
        assertNull(f.vault.read())
        assertEquals("biliCSRF", (f.calls.last().body as FormBody).name(0))
    }

    @Test fun noCookiesNoLoginAndQrHostPinned() {
        f.cookies = false
        f.onCall = { FakePortal.qr.replace("passport.bilibili.com", "untrusted.invalid") }
        assertThrows(AccountFailure::class.java) { f.accounts.api.challenge() }
        f.onCall = { FakePortal.poll(0) }
        assertThrows(AccountFailure::class.java) { f.accounts.api.poll(Challenge("", "sample")) }
        assertNull(f.vault.stored)
    }

    @Test fun cancelledAndMismatchedSessionNeverSaved() {
        val token = f.accounts.ticket()
        f.accounts.cancel(token)
        f.onCall = { FakePortal.profile }
        assertFalse(f.accounts.verify(token, Session(42, "fake", "fake")))
        assertThrows(Expired::class.java) { f.accounts.verify(f.accounts.ticket(), Session(43, "fake", "fake")) }
        assertNull(f.vault.stored)
    }

    @Test fun expiredSessionAndStaleActionsRejected() {
        val account = f.signIn()
        f.onCall = { """{"code":-101}""" }
        assertThrows(Expired::class.java) { f.accounts.scoped(account) { folders(it) } }
        assertTrue(f.accounts.state.value is Identity.Guest)
        assertNull(f.vault.stored)
        f.signIn()
        val count = f.calls.size
        assertThrows(Expired::class.java) { f.accounts.scoped(account) { deleteHistory(it, "archive_1") } }
        assertEquals(count, f.calls.size)
    }

    @Test fun challengeDoesNotFollowRedirectOrEraseSession() {
        f.signIn()
        f.code = 302
        val retry = Accounts(f.accounts.api, f.vault)
        retry.restore()
        assertTrue((retry.state.value as Identity.Guest).retry)
        assertNotNull(f.vault.stored)
        assertEquals(2, f.calls.size)
        f.code = 200
        retry.restore()
        assertTrue(retry.state.value is Identity.Signed)
    }

    @Test fun encryptionRoundTripRandomIvTamperAndDelete() {
        val dir = ApplicationProvider.getApplicationContext<PiliApp>().noBackupFilesDir
        val file = File(dir, "test-vault")
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var removed = false
        val store = EncryptedVault(file, { key }, { removed = true })
        val input = Session(42, "synthetic", "mock-csrf")
        store.save(input)
        val first = file.readBytes()
        assertFalse(String(first).contains("synthetic"))
        store.save(input)
        assertFalse(first.contentEquals(file.readBytes()))
        assertEquals(input.cookie(), store.read()?.cookie())
        first[20] = (first[20].toInt() xor 1).toByte()
        file.writeBytes(first)
        assertTrue(runCatching { store.read() }.isFailure)
        store.clear()
        assertTrue(removed)
        assertNull(store.read())
    }
}
