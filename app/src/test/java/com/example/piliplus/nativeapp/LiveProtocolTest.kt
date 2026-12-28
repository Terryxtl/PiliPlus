package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.DeflaterOutputStream

private const val tokenData = """{"token":"fixture","host_list":[{"host":"a.chat.bilibili.com","wss_port":443},{"host":"b.chat.bilibili.com","wss_port":443}]}"""
private const val message = """{"cmd":"DANMU_MSG:4:0","info":[[0,1,25,16777215,0,0,0,0,0,0,0,0,0,0,0,{"user":{"uid":34,"base":{"name":"合成观众"}},"extra":"{\"id_str\":\"123\",\"color\":255}"}],"实时消息",[22,"old"]]}"""
private const val superChat = """{"cmd":"SUPER_CHAT_MESSAGE","data":{"id":55,"uid":34,"user_info":{"uname":"合成观众"},"price":30,"message":"合成醒目留言","end_time":4102444800}}"""
private fun frame(json: String) = livePacket(5, json.toByteArray())

internal class FakeLiveSocket(private val request: Request, val listener: WebSocketListener) : WebSocket {
    val sent = CopyOnWriteArrayList<ByteString>()
    @Volatile var cancelled = false
    override fun request() = request
    override fun queueSize() = 0L
    override fun send(text: String) = false
    override fun send(bytes: ByteString) = sent.add(bytes)
    override fun close(code: Int, reason: String?) = true
    override fun cancel() { cancelled = true }
    fun emit(bytes: ByteString) = listener.onMessage(this, bytes)
}

internal class FakeLiveFactory : WebSocket.Factory {
    val opened = CopyOnWriteArrayList<FakeLiveSocket>()
    var reject = false
    override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
        val socket = FakeLiveSocket(request, listener)
        listener.onOpen(socket, Response.Builder().request(request).code(101).message("ok").protocol(Protocol.HTTP_1_1).build())
        socket.emit(livePacket(8, (if (reject) """{"code":-101}""" else """{"code":0}""").toByteArray()))
        opened.add(socket)
        return socket
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveProtocolTest {
    @Test fun modernLegacyCompressedNestedAndDeleted() {
        val raw = frame(message).toByteArray() + frame(superChat).toByteArray()
        fun zipped(input: ByteArray) = ByteArrayOutputStream().also {
            DeflaterOutputStream(it).use { zip -> zip.write(input) }
        }.toByteArray()
        val packed = frameData(zipped(raw), 2)
        val brotli = "1b0f00f8a7012006028641a1924886db15".decodeHex().toByteArray()
        assertEquals(LiveEvent.Heartbeat, decodeLive(frameData(brotli, 3), 41).single())
        val events = decodeLive(packed, 41)
        assertEquals(2, events.size)
        val msg = (events.first() as LiveEvent.Message).chat
        assertEquals(34L, msg.uid)
        assertEquals("123", msg.id)
        assertEquals(255, msg.color)
        val feed = LiveFeed()
        feed.update(events, LiveDmRules(uids = setOf(34)), 200)
        assertTrue(feed.messages.isEmpty() && feed.paid.isEmpty())
        feed.update(events + events, LiveDmRules(), 200)
        assertEquals(1, feed.messages.size)
        assertEquals(30, feed.paid.single().price)
        feed.update(decodeLive(frame("""{"cmd":"SUPER_CHAT_MESSAGE_DELETE","data":{"ids":[55]}}""").toByteArray(), 41), LiveDmRules())
        feed.update(events, LiveDmRules(), 200)
        assertTrue(feed.paid.isEmpty())
        val old = frame("""{"cmd":"DANMU_MSG","info":[[],"旧格式",[42,"观众"]]}""")
        assertEquals(42L, (decodeLive(old.toByteArray(), 41).single() as LiveEvent.Message).chat.uid)
        assertTrue(decodeLive(frame("""{"cmd":"PREPARING","roomid":7}""").toByteArray(), 41).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { decodeLive(raw.dropLast(1).toByteArray(), 41) }
        assertThrows(IllegalArgumentException::class.java) { decodeLive(frameData(zipped(packed), 2), 41) }
        assertThrows(java.util.zip.ZipException::class.java) { decodeLive(frameData(packed, 2), 41) }
    }

    private fun frameData(data: ByteArray, version: Int) = livePacket(5, data).toByteArray().apply { this[7] = version.toByte() }

    @Test fun rejectForeignHostAndStopAtAuthDenial() = runBlocking {
        val data = JSONObject(tokenData)
        val info = liveTicket(data, 0)
        for (bad in listOf("bilibili.com.evil", "evil.com/x.bilibili.com", "localhost", "127.0.0.1"))
            assertThrows(IllegalArgumentException::class.java) {
                liveTicket(JSONObject(tokenData.replace(Regex("[ab]\\.chat\\.bilibili\\.com"), bad)), 0)
            }
        val factory = FakeLiveFactory().apply { reject = true }
        var status = ""
        streamLive(41, { info }, factory, { status = it }, { fail("rejected") })
        assertEquals("服务拒绝了弹幕连接", status)
        assertTrue(factory.opened.single().cancelled)
    }

    @Test fun networkLossRenewsTokenAndRotatesHost() = runBlocking {
        var tickets = 0
        val factory = FakeLiveFactory()
        val job = launch {
            streamLive(41, { tickets++; liveTicket(JSONObject(tokenData), 0) }, factory, {}, {})
        }
        yield()
        val first = factory.opened.single()
        first.listener.onFailure(first, IOException(), null)
        withTimeout(UI_WAIT) { while (factory.opened.size < 2) delay(10) }
        assertTrue(first.cancelled)
        assertEquals(2, tickets)
        assertEquals("b.chat.bilibili.com", factory.opened.last().request().url.host)
        job.cancelAndJoin()
        assertTrue(factory.opened.last().cancelled)
    }
}

internal class StreamRoomApp : LiveApp(), LiveSocketProvider {
    override val liveSockets = FakeLiveFactory()
    override val api = Bili { url ->
        calls.add(url)
        val data = when {
            "/nav" in url -> """{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}"""
            "/feed/rcmd" in url -> """{"item":[$VIDEO]}"""
            "getUserRecommend" in url -> """{"list":[{"roomid":41,"title":"测试直播入口"}]}"""
            "getH5InfoByRoom" in url -> """{"room_info":{"room_id":41,"uid":7,"title":"直播详情","live_status":1}}"""
            "getRoomPlayInfo" in url -> """{"room_id":41,"live_status":1,"playurl_info":{"playurl":{"stream":[{"format":[{"format_name":"ts","codec":[{"codec_name":"avc","current_qn":80,"base_url":"/80.m3u8","url_info":[{"host":"https://a.bilivideo.com"}]}]}]}]}}}"""
            "getDanmuInfo" in url -> tokenData
            "getMessageList" in url -> """{"list":[]}"""
            "gethistory" in url -> """{"room":[]}"""
            else -> "{}"
        }
        """{"code":0,"data":$data}""".toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StreamRoomApp::class, qualifiers = "w411dp-h850dp")
class LiveStreamEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun press(text: String) {
        see(text)
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    @Test fun homeToChatSuperToggleAndServerEnd() {
        val app = rule.activity.application as StreamRoomApp
        press("直播")
        press("测试直播入口")
        see("实时弹幕已连接")
        val socket = app.liveSockets.opened.single()
        assertNull(socket.request().header("Cookie"))
        val auth = JSONObject(socket.sent.first().substring(16).utf8())
        assertEquals(41L, auth.getLong("roomid"))
        assertEquals("fixture", auth.getString("key"))
        assertEquals(3, auth.getInt("protover"))
        assertTrue(app.calls.single { "getDanmuInfo" in it }.contains("w_rid="))
        socket.emit(frame(message))
        socket.emit(frame(superChat))
        see("合成观众  实时消息")
        see("合成醒目留言")
        press("醒目留言")
        rule.onNodeWithText("合成醒目留言").assertDoesNotExist()
        press("纯享")
        rule.onNodeWithText("合成观众  实时消息").assertDoesNotExist()
        press("退出纯享")
        press("关闭弹幕")
        rule.waitUntil(UI_WAIT) { socket.cancelled }
        press("开启弹幕")
        see("实时弹幕已连接")
        assertEquals(2, app.liveSockets.opened.size)
        val resumed = app.liveSockets.opened.last()
        resumed.emit(frame("""{"cmd":"PREPARING","roomid":41}"""))
        see("未开播或已下播")
        rule.waitUntil(UI_WAIT) { resumed.cancelled && app.active?.isReleased == true }
    }
}
