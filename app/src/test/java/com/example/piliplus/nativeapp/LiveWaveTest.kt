package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.PlaybackException
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException

private const val badgeData = """{"name":"星光","id":51,"level":15,"ruid":7,"is_light":1,"v2_medal_color_start":"#12345699","v2_medal_color_text":"#ffffff"}"""
private const val historyData = """{"text":"早上好","id_str":"555","user":{"uid":34,"base":{"name":"小林"},"medal":$badgeData},"reply":{"reply_mid":35,"reply_uname":"小王"},"check_info":{"ts":6,"ct":"fixture"}}"""
private fun event(content: String) = decodeLive(livePacket(5, content.toByteArray()).toByteArray(), 41).single()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveWaveTest {
    @Test fun richFieldsOnBothPathsAndUnlitMedals() {
        val message = JSONObject(historyData).historyMessage()!!
        assertEquals(35L, message.replyUid)
        assertEquals(0x123456, message.badge!!.start)
        assertNull(JSONObject(badgeData).put("is_light", 0).badge(true))
        val extra = JSONObject("""{"id_str":"555","reply_mid":35,"reply_uname":"小王","emots":{"[笑]":{"url":"//i0.hdslb.com/a.png"},"[坏]":{"url":"https://evil.invalid/a"}}}""")
        val text = """{"cmd":"DANMU_MSG","info":[[0,1,25,16777215,0,0,0,0,0,0,0,0,0,{"url":"https://i0.hdslb.com/sticker"},0,{"user":{"uid":34,"base":{"name":"小林"},"medal":$badgeData},"extra":${JSONObject.quote(extra.toString())}}],"早上好[笑]",[]]}"""
        val chat = (event(text) as LiveEvent.Message).chat
        assertEquals(message.badge, chat.badge)
        assertEquals(mapOf("[笑]" to "https://i0.hdslb.com/a.png"), chat.icons)
        assertEquals("https://i0.hdslb.com/sticker", chat.sticker)
        assertEquals(35L, chat.replyUid)
        val feed = LiveFeed()
        feed.update(listOf(event("""{"cmd":"MESSAGEBOX_USER_MEDAL_CHANGE","data":{"uinfo_medal":$badgeData}}"""),
            LiveEvent.Message(chat)), LiveDmRules())
        assertEquals(51L, feed.medalUpdate!!.id)
        feed.select(feed.bullets.single())
        assertSame(chat, feed.selected)
    }

    @Test fun superChatReportAndFullscreenExpiry() {
        val sc = event("""{"cmd":"SUPER_CHAT_MESSAGE","data":{"uid":9,"id":11,"ts":100,"token":"fixture","price":30,"message":"留言","end_time":200,"uinfo":{"medal":$badgeData}}}""")
        val feed = LiveFeed()
        feed.update(listOf(sc), LiveDmRules(), 100)
        val card = feed.recentSuper!!
        assertEquals(15, card.badge!!.level)
        feed.update(emptyList(), LiveDmRules(), 110)
        assertNull(feed.recentSuper)
        assertEquals(1, feed.paid.size)
        val fake = FakePortal()
        val owner = fake.signIn()
        fake.onCall = { """{"code":0}""" }
        fake.accounts.scoped(owner) { reportSuper(it, 41, card, 3) }
        val request = fake.calls.last()
        assertEquals("/av/v1/SuperChat/report", request.url.encodedPath)
        val form = request.body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("垃圾广告", fields["reason_id"])
        assertEquals("fixture", fields["token"])
        assertEquals("41", fields["roomid"])
        assertEquals("mock-csrf", fields["csrf"])
        feed.update(listOf(LiveEvent.Remove(setOf(11L))), LiveDmRules(), 111)
        assertTrue(feed.paid.isEmpty())
    }

    @Test fun networkPolicyAndFreshTicket() = runBlocking {
        val error = PlaybackException("fixture", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        assertTrue(retryLiveMedia(null, error))
        assertTrue(retryLiveMedia(503, error))
        for (code in listOf(401, 403, 412, 429, 451)) assertFalse(retryLiveMedia(code, error))
        val sockets = FakeLiveFactory().apply { reject = true }
        var tickets = 0
        val states = mutableListOf<String>()
        streamLive(41, {
            if (++tickets == 1) throw SocketTimeoutException()
            LiveTicket("fixture", listOf("wss://a.bilibili.com/sub"), 0)
        }, sockets, { states.add(it) }, { fail() })
        assertEquals(2, tickets)
        assertEquals(1, sockets.opened.size)
        assertEquals(listOf("弹幕连接中断，正在重连（1/5）", "服务拒绝了弹幕连接"), states)
        assertFalse(AccountFailure("拒绝").liveTransportLoss())
    }
}

internal class MedalRoomApp : LiveApp(), LiveSocketProvider {
    override val liveSockets = FakeLiveFactory()
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        var wearing = false
        onCall = { request ->
            when (request.url.encodedPath.substringAfterLast('/')) {
                "nav" -> """{"code":0,"data":{"mid":42,"uname":"模拟账号","isLogin":true,"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
                "user_medal_info" -> {
                    val worn = if (wearing) badgeData else "null"
                    """{"code":0,"data":{"lookup_v2":$badgeData,"curr_weared_v2":$worn}}"""
                }
                "wear", "take_off" -> {
                    wearing = request.url.encodedPath.endsWith("wear")
                    """{"code":0,"data":{}}"""
                }
                "send", "likeReportV3" -> """{"code":0,"data":{}}"""
                else -> """{"code":-352}"""
            }
        }
    }
    override val accounts get() = portal.accounts
    override val api = Bili { url ->
        when {
            "gethistory" in url -> """{"code":0,"data":{"room":[$historyData]}}"""
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "getUserRecommend" in url -> """{"code":0,"data":{"list":[{"roomid":41,"title":"直播勋章入口"}]}}"""
            "getH5InfoByRoom" in url -> """{"code":0,"data":{"room_info":{"room_id":41,"uid":7,"title":"直播详情","live_status":1}}}"""
            "getRoomPlayInfo" in url -> """{"code":0,"data":{"room_id":41,"live_status":1,"playurl_info":{"playurl":{"stream":[{"format":[{"format_name":"ts","codec":[{"codec_name":"avc","current_qn":80,"base_url":"/80.m3u8","url_info":[{"host":"https://a.bilivideo.com"}]}]}]}]}}}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MedalRoomApp::class, qualifiers = "w411dp-h850dp")
class LiveWaveEntryTest {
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

    @Test fun medalsAndReplyRequireExplicitConfirmation() {
        val app = rule.activity.application as MedalRoomApp
        press("直播")
        press("直播勋章入口")
        see("星光 15")
        press("粉丝勋章")
        press("佩戴本房勋章")
        assertFalse(app.portal.calls.any { it.method == "POST" })
        press("确认佩戴")
        press("摘下勋章")
        press("取消")
        assertEquals(1, app.portal.calls.count { it.method == "POST" })
        press("摘下勋章")
        press("确认摘下")
        see("佩戴本房勋章")
        press("关闭")
        press("小林  回复 @小王 早上好")
        press("回复此弹幕")
        see("回复 @小林")
        rule.onNode(hasSetTextAction()).performTextInput("收到")
        press("发送")
        see("回复 @小林 · 收到")
        assertFalse(app.portal.calls.any { it.url.encodedPath.endsWith("/send") })
        press("确认发送")
        rule.waitUntil(UI_WAIT) { app.portal.calls.any { it.url.encodedPath.endsWith("/send") } }
        val form = app.portal.calls.single { it.url.encodedPath.endsWith("/send") }.body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("34", fields["reply_mid"])
        assertEquals("555", fields["replay_dmid"])
    }

    @Test fun roomLikeIsBatchedOnlyAfterExplicitConfirmation() {
        val app = rule.activity.application as MedalRoomApp
        press("直播")
        press("直播勋章入口")
        press("直播点赞")
        press("点赞 ×1")
        press("提交点赞")
        press("取消")
        assertFalse(app.portal.calls.any { it.method == "POST" })
        press("提交点赞")
        press("确认点赞")
        see("直播点赞")
        val request = app.portal.calls.single { it.method == "POST" }
        assertEquals("api.live.bilibili.com", request.url.host)
        assertTrue(request.url.encodedPath.endsWith("/likeReportV3"))
        val form = request.body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("2", fields["click_time"])
        assertEquals("7", fields["anchor_id"])
        assertEquals("42", fields["uid"])
        assertTrue("w_rid" in fields)
        assertEquals(1, (0 until form.size).count { form.name(it) == "csrf" })
    }

    @Config(application = LiveApp::class)
    @Test fun failoverThenFullscreenAndOfficialHandoff() {
        val app = rule.activity.application as LiveApp
        app.http = 503
        press("直播")
        press("合成直播")
        see("网络中断，正在重连线路（第 1 次）")
        val first = app.active!!
        app.http = 200
        rule.mainClock.advanceTimeBy(1100)
        rule.waitUntil(UI_WAIT) { app.calls.any { "b.bilivideo.com/80.m3u8" in it } }
        assertTrue(first.isReleased)
        val player = app.active!!
        press("静音")
        press("铺满")
        press("全屏")
        see("退出全屏")
        rule.onNodeWithText("直播详情").assertDoesNotExist()
        assertSame(player, app.active)
        assertEquals(0f, player.volume, 0f)
        press("退出全屏")
        press("送礼与醒目留言")
        press("取消")
        assertNull(shadowOf(app).nextStartedActivity)
        press("送礼与醒目留言")
        press("打开官方页面")
        val chooser = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val target = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("https://live.bilibili.com/41", target.dataString)
        assertNull(target.extras)
        assertEquals(1, app.calls.count { "a.bilivideo.com/80.m3u8" in it })
    }
}
