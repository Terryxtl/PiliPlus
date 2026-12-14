package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

private const val CARD = """{"roomid":41,"title":"合成直播","uname":"测试主播"}"""
private fun liveData(qn: Int) = """{"room_id":41,"live_status":1,"playurl_info":{"playurl":{
    "g_qn_desc":[{"qn":80,"desc":"流畅"},{"qn":150,"desc":"高清"},{"qn":400,"desc":"会员","need_vip":1}],
    "stream":[{"protocol_name":"http_hls","format":[{"format_name":"ts","codec":[
    {"codec_name":"avc","current_qn":$qn,"accept_qn":[80,150,400],"base_url":"/$qn.m3u8",
    "url_info":[{"host":"https://a.bilivideo.com","extra":"?demo=1"},
    {"host":"https://b.bilivideo.com"},{"host":"https://foreign.example.org"}]}]}]}]}}}"""

open class LiveApp : TestApp() {
    @Volatile var active: ExoPlayer? = null
    @Volatile var status = 1
    @Volatile var block = false
    @Volatile var deny = false
    @Volatile var empty = false
    @Volatile var http = 200
    val waiting = CountDownLatch(1)
    val interrupted = CountDownLatch(1)
    val calls = CopyOnWriteArrayList<String>()
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this)
        .setClock(androidx.media3.common.util.Clock.DEFAULT).build().also { active = it }
    override val mediaClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        calls.add(request.url.toString())
        val body = when {
            request.url.encodedPath.endsWith(".m3u8") -> """#EXTM3U
#EXT-X-TARGETDURATION:6
#EXT-X-MEDIA-SEQUENCE:0
#EXTINF:6,
live.ts
#EXT-X-ENDLIST
""".toByteArray()
            else -> javaClass.getResourceAsStream("/player/" + request.url.encodedPath.substringAfterLast('/'))!!.use { it.readBytes() }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(http)
            .message("fixture").body(body.toResponseBody()).build()
    }.build()

    override val api = Bili { url ->
        calls.add(url)
        val data = when {
            "/nav" in url || "/feed/rcmd" in url -> null
            "getUserRecommend" in url || "second/getList" in url -> when {
                deny -> null
                empty -> """{"list":[]}"""
                "page=2" in url -> """{"list":[$CARD,{"roomid":42,"title":"第二间"}]}"""
                else -> """{"list":[$CARD]}"""
            }
            "Area/getList" in url -> """[{"id":2,"name":"游戏","list":[{"id":"12","name":"竞速"}]}]"""
            "getH5InfoByRoom" in url -> {
                if (block) {
                    waiting.countDown()
                    try { Thread.sleep(12000) } catch (e: InterruptedException) {
                        interrupted.countDown()
                        throw e
                    }
                }
                """{"room_info":{"room_id":41,"uid":7,"title":"直播详情","live_status":$status},
                    "anchor_info":{"base_info":{"uname":"测试主播"}}}"""
            }
            "getRoomPlayInfo" in url -> liveData(if ("qn=150" in url) 150 else 80)
            "gethistory" in url -> if (deny) null else """{"room":[{"user":{"base":{"name":"观众"}},"text":"合成弹幕"}]}"""
            "search/type" in url -> """{"result":[$CARD]}"""
            else -> null
        }
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            data != null -> """{"code":0,"data":$data}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LiveApp::class, qualifiers = "w411dp-h850dp")
class LiveEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as LiveApp
    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun press(text: String) {
        see(text)
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun ready(url: String) {
        rule.waitUntil(UI_WAIT) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            app.active?.playbackState == Player.STATE_READY && app.calls.any { url in it }
        }
    }

    @Test fun areaToHlsSwitchPauseMessagesAndOffline() {
        press("直播")
        press("直播分区")
        press("竞速")
        press("加载更多")
        see("第二间")
        assertTrue(app.calls.any { "parent_area_id=2&area_id=12&page=2" in it })
        rule.onAllNodesWithText("合成直播").assertCountEquals(1)
        press("合成直播")
        see("直播详情")
        ready("a.bilivideo.com/80.m3u8?demo=1")
        see("观众  合成弹幕")
        press("关闭弹幕")
        rule.onNodeWithText("观众  合成弹幕").assertDoesNotExist()
        press("开启弹幕")
        see("观众  合成弹幕")
        press("播放")
        see("直播中")
        press("暂停")
        press("线路 2 · TS")
        ready("b.bilivideo.com/80.m3u8")
        press("高清")
        ready("a.bilivideo.com/150.m3u8")
        rule.onNodeWithText("高清").assertIsSelected()
        rule.onNodeWithText("线路 1 · TS").assertIsSelected()
        assertFalse(app.active!!.playWhenReady)
        val before = app.calls.count { "getRoomPlayInfo" in it }
        app.status = 0
        press("刷新房间")
        see("未开播或已下播")
        rule.onNodeWithText("高清").assertDoesNotExist()
        rule.onNodeWithText("观众  合成弹幕").assertDoesNotExist()
        assertTrue(app.active!!.isReleased)
        assertEquals(before, app.calls.count { "getRoomPlayInfo" in it })
        rule.onNodeWithContentDescription("返回").performClick()
        see("合成直播")
        rule.onNodeWithText("竞速").assertIsSelected()
    }

    @Test fun restrictionEmptyRetryAndCancelByBack() {
        app.deny = true
        press("直播")
        see("接口 -352 · 服务限制了本次访问，请稍后重试")
        app.empty = true
        app.deny = false
        press("重试")
        see("暂无内容")
        app.empty = false
        app.block = true
        press("重试")
        press("合成直播")
        rule.waitUntil(UI_WAIT) { app.waiting.count == 0L }
        rule.onNodeWithContentDescription("返回").performClick()
        rule.waitUntil(UI_WAIT) { app.interrupted.count == 0L }
        see("合成直播")
        assertFalse(app.calls.any { "getRoomPlayInfo" in it })
    }

    @Test fun directLinkDeniedCdnAndRetry() {
        app.http = 403
        press("搜索视频、番剧、用户")
        rule.onNode(hasSetTextAction()).performTextInput("https://live.bilibili.com/41")
        press("搜索")
        see("媒体服务返回 HTTP 403")
        assertEquals(1, app.calls.count { "bilivideo.com" in it })
        val failed = app.active!!
        app.http = 200
        press("重试")
        rule.waitUntil(UI_WAIT) { app.active !== failed }
        assertTrue(failed.isReleased)
        ready("a.bilivideo.com/live.ts")
        rule.onNodeWithContentDescription("返回").performClick()
        rule.waitForIdle()
        assertTrue(app.active!!.isReleased)
    }

    @Test fun searchThenStopWhenStatusChanges() {
        press("搜索视频、番剧、用户")
        rule.onNode(hasSetTextAction()).performTextInput("测试")
        press("搜索")
        press("直播间")
        press("合成直播")
        ready("a.bilivideo.com/live.ts")
        app.status = 0
        rule.mainClock.advanceTimeBy(46000)
        see("未开播或已下播")
        assertTrue(app.active!!.isReleased)
        rule.onNodeWithText("关闭弹幕").assertDoesNotExist()
    }

    @Test fun parseQualityPermissionsAndMalformedLines() {
        val play = JSONObject(liveData(150)).parsePlay()
        assertEquals(setOf(80, 150), play.options.keys)
        assertEquals(2, play.lines.size)
        for (field in listOf("is_locked", "is_drm", "need_login", "need_vip", "area_limit", "encrypted", "is_pay_room"))
            assertThrows(IOException::class.java) { JSONObject(liveData(150)).put(field, true).parsePlay() }
        assertThrows(IOException::class.java) { JSONObject(liveData(400)).parsePlay() }
        assertThrows(IOException::class.java) { JSONObject(liveData(80).replace("https:", "http:")).parsePlay() }
        assertEquals(0, JSONObject("""{"live_status":0}""").parsePlay().status)
        assertEquals(2, JSONObject("""{"live_status":2}""").parsePlay().status)
        assertNull(contentRoute("https://live.bilibili.com.evil.org/41"))
        assertFalse(allowedMedia("https://media.bilivideo.com@evil.org/live.ts"))
    }
}
