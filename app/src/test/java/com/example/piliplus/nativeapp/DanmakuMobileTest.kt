package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.test.utils.TestExoPlayerBuilder
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream

private const val sample = """[0.2,0.3,"1-0",4,"动画弹幕",25,10,0.8,0.9,2000,500,true,"宋体",true]"""
private fun encoded(text: String = sample, mode: Long = 7) = ImProto().data(1,
    ImProto().number(1, 65).number(3, mode).string(7, text).number(24, 60001).bytes()).bytes()
private fun framed(bytes: ByteArray, flag: Int = 0) =
    Buffer().writeByte(flag).writeInt(bytes.size).write(bytes).readByteArray()

private class MobileTransport {
    val requests = CopyOnWriteArrayList<Request>()
    var status = "0"
    var response = framed(encoded())
    val client = AccountApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val reply = Response.Builder().request(request).protocol(Protocol.HTTP_2).code(200).message("OK")
        if (request.url.encodedPath.endsWith("/nav")) reply.body(FakePortal.profile.toResponseBody())
        else {
            requests.add(request)
            reply.header("grpc-status", status).header("grpc-encoding", "gzip").body(response.toResponseBody())
        }
        reply.build()
    }.build())
    val session = Session(42, "synthetic", "mock-csrf", accessKey = "test-access", expires = 4102444800)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DanmakuMobileTest {
    @Test fun authorizedUnaryFrameAndDenialAreStrict() {
        val t = MobileTransport()
        t.response = framed(ByteArrayOutputStream().also { GZIPOutputStream(it).use { s -> s.write(encoded()) } }.toByteArray(), 1)
        assertArrayEquals(encoded(), t.client.mobileSegment(t.session, 5001, 3))
        val request = t.requests.single()
        assertEquals("https://app.bilibili.com/bilibili.community.service.dm.v1.DM/DmSegMobile", request.url.toString())
        assertEquals("identify_v1 test-access", request.header("Authorization"))
        assertNull(request.header("Cookie"))
        val frame = Buffer().also { request.body!!.writeTo(it) }
        assertEquals(0, frame.readByte().toInt())
        assertEquals(frame.readInt().toLong(), frame.size)
        val wire = ImFields(frame.readByteArray())
        assertEquals(5001L, wire.number(2))
        assertEquals(1L, wire.number(3))
        assertEquals(3L, wire.number(4))
        t.status = "7"
        assertThrows(AccountFailure::class.java) { t.client.mobileSegment(t.session, 5001, 3) }
        assertThrows(AccountFailure::class.java) { t.client.mobileSegment(Session(42,"mock","mock"), 5001, 3) }
        assertEquals(2, t.requests.size)
        t.status = "0"
        t.response = framed(encoded()) + byteArrayOf(0)
        assertThrows(IllegalArgumentException::class.java) { t.client.mobileSegment(t.session, 5001, 3) }
    }

    @Test fun motionFilteringAndMalformedElements() {
        val bullet = parseDmSegment(encoded()).single()
        assertEquals("动画弹幕", bullet.message)
        assertTrue(bullet.vip)
        val motion = bullet.motion!!
        assertEquals(.2f, motion.point(250).x, .001f)
        assertEquals(.5f, motion.point(1500).x, .001f)
        assertEquals(.9f, motion.point(3000).y, .001f)
        assertEquals(.5f, motion.alpha(2000), .001f)
        assertEquals(25f, motion.rotateZ)
        val path = parseDmSegment(encoded(sample.dropLast(1) + ""","M0,0L336,0L336,336"]""")).single().motion!!
        assertEquals(.5f, path.point(1500).x, .001f)
        assertEquals(0f, path.point(1500).y, .001f)
        val blocked = BlockState(rules = listOf(BlockRule(BlockKind.KEYWORD, "动画"))).filter
        assertTrue(BulletOptions().applyTo(listOf(bullet), blocked, null).isEmpty())
        assertTrue(BulletOptions(hideColor = true).applyTo(listOf(bullet), null, null).isEmpty())
        for (bad in listOf("[]", "[[[]]]", sample.replace("0.2", "\"NaN\""), sample.replace(",4,", ",999,"),
                sample.dropLast(1) + ""","M0,0C1,1"]""")) {
            assertTrue(parseDmSegment(encoded(bad)).isEmpty())
        }
        assertTrue(parseDmSegment(encoded("script", 8)).isEmpty())
        assertEquals(6, parseDmSegment(encoded("反向", 6)).single().mode)
    }
}

class MobileDmApp : TestApp() {
    private val transport = MobileTransport()
    val requests get() = transport.requests
    override val accounts = Accounts(transport.client, MemoryVault().apply { stored = transport.session })
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", true).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this).setClock(androidx.media3.common.util.Clock.DEFAULT).build()
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item)
    val web = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        web.add(url)
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/playurl?" in url -> """{"code":0,"data":$STREAM}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MobileDmApp::class, qualifiers = "w411dp-h850dp")
class MobileDmEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun homeToMobileAnimationTapAndPreference() {
        val app = rule.activity.application as MobileDmApp
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed &&
            rule.onAllNodesWithText("测试投稿").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("测试投稿").assertIsDisplayed().performClick()
        val text = "弹幕 · 动画弹幕"
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(text).assertIsDisplayed().performClick()
        rule.onNodeWithText("举报弹幕").assertExists()
        rule.onNodeWithText("关闭").performClick()
        app.prefs.edit().putBoolean("showAdvancedDanmaku", false).apply()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, app.requests.count { it.url.encodedPath.endsWith("/DmSegMobile") })
        assertFalse(app.web.any { "/web/seg.so" in it })
    }
}
