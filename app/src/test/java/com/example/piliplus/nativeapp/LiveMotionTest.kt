package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.C
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

private fun codec(name: String, qn: Int, prefix: String = name) = """
    {"codec_name":"$name","current_qn":$qn,"accept_qn":[$qn,400],"base_url":"/$prefix.m3u8",
     "url_info":[{"host":"https://a.bilivideo.com","extra":"?fixture=1"},{"host":"https://b.bilivideo.com"},
                 {"host":"https://a.bilivideo.com/path"},{"host":"https://invalid.example"}]}"""

private fun variants() = """{"room_id":41,"live_status":1,"is_portrait":true,"live_time":1600000000,
    "playurl_info":{"playurl":{"g_qn_desc":[{"qn":400,"need_vip":1}],"stream":[
        {"protocol_name":"http_hls","format":[{"format_name":"ts","codec":[${codec("avc",80,"80")}]},
        {"format_name":"fmp4","codec":[${codec("hevc",150)},${codec("av1",250)}]}]},
        {"protocol_name":"http_stream","format":[{"format_name":"flv","codec":[${codec("hevc",80,"bad")},${codec("avc",80,"flv")}]}]}
    ]}}}"""

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveMotionTest {
    @Test fun pathsFromWireAreTimedCurvesNotStraightChords() {
        fun motion(path: String) = Bullet(0, 7, -1, """[0,0,"0-1",4,"折线",0,0,0,0,2000,500,true,"",true,"$path"]""")
            .decodeMotion()?.motion
        val c = motion("M0,0 c0,438 672,438 672,0")!!
        assertEquals(.5f, c.point(1500).x, .002f)
        assertEquals(.75f, c.point(1500).y, .002f)
        assertEquals(0f, c.point(250).y, 0f)
        assertEquals(1f, c.point(3300).x, 0f)
        assertEquals(.5f, motion("M0 0 Q336 438 672 0")!!.point(1500).y, .002f)
        assertEquals(DmPoint(0f, 0f), motion("M0,0h50v40l10,-20z")!!.point(3500))
        assertEquals(1f, motion("M0 0 Q120 100 336 0 T672 0")!!.point(3500).x, .001f)
        assertNull(motion("M0 0 C1,2"))
        assertNull(motion("M0 0 C1,2 3,4 5,6<script>"))
        assertNull(motion("M0 0" + "l1,1".repeat(256)))
        assertEquals(DmPoint(1080f, 607.5f), dmFrame(1080, 1920, 16f/9, 0))
        assertEquals(DmPoint(1080f, 1920f), dmFrame(1080, 1920, 16f/9, 2))
    }

    @Test fun collisionPredictionCatchesOvertakesAndReverseTravelAndResetsAfterSeek() {
        val a = Bullet(0, 1, -1, "a")
        val b = Bullet(1500, 1, -1, "long")
        val reverse = Bullet(1501, 6, -1, "reverse")
        val tracks = DmTracks(500, 90, 30, 3, 7000, 4000, 3f, false, false)
        val all = listOf(a, b, reverse) + List(150) { Bullet(1502, 5, -1, "多行\n$it") }
        val placed = tracks.layout(all, 1502, true) { if (it == b) 300f else 20f }
        assertEquals(listOf(0, 30, 60), placed.map { it.top })
        for (i in placed.indices) for (j in 0 until i) assertFalse(placed[i].collides(placed[j], 500, 3f))
        assertEquals(2, tracks.layout(all, 7001, true) { fail(); 0f }.size)
        assertEquals(listOf(a), tracks.layout(all, 100, true) { 20f }.map { it.bullet })
        val same = DmTracks(500, 30, 30, 1, 7000, 4000, 3f, true, true)
        val fixed = same.layout(listOf(a.copy(mode=5), b), 1500, true) { if (it == b) 300f else 20f }
        assertEquals(2, fixed.size)
        assertEquals(1, fixed.first().mode)
        assertEquals(fixed.first().x(100, 500) - fixed.first().x(200, 500),
            fixed.last().x(1600, 500) - fixed.last().x(1700, 500), .001f)
    }

    @Test fun explicitAutoBufferFollowsNormalSizeAndBoundsDamagedSettings() {
        assertEquals(8 * 1048576, liveTargetBytes(0, null))
        assertEquals(17 * 1048576, liveTargetBytes(0, 8.5))
        assertEquals(128 * 1048576, liveTargetBytes(0, Int.MAX_VALUE))
        assertEquals(9 * 1048576, liveTargetBytes(9, Double.NaN))
    }

    @Test fun persistentCardsAreStillRemovedAndNeverExtendFullscreenLifetime() {
        val feed = LiveFeed().apply { persistSuper = true }
        val card = LiveSuper(1L, 42L, "测试", "留言", 30, 120L, "", 0L)
        feed.update(listOf(LiveEvent.Super(card)), LiveDmRules(), 100)
        feed.update(emptyList(), LiveDmRules(), 130)
        assertNull(feed.recentSuper)
        assertSame(card, feed.paid.single())
        feed.update(listOf(LiveEvent.Remove(setOf(1L))), LiveDmRules(), 135)
        feed.update(listOf(LiveEvent.Super(card)), LiveDmRules(), 140, historyOnly = true)
        assertTrue(feed.paid.isEmpty())
    }

    @Test fun permittedVariantsRespectDecoderContainerQualityAndOrigin() {
        val all = setOf("avc", "hevc", "av1")
        val play = JSONObject(variants()).parsePlay(all)
        assertEquals(8, play.lines.size)
        assertTrue(play.portrait)
        assertEquals(1600000000L, play.liveTime)
        val index = play.choose("fmp4/hevc", 2, 80)
        assertEquals("https://b.bilivideo.com/hevc.m3u8", play.lines[index].url)
        assertEquals(setOf(150), play.lines[index].options.keys)
        assertEquals(2, play.alternatives(index).size)
        assertEquals(4, JSONObject(variants()).parsePlay(setOf("avc")).lines.size)
        assertThrows(IOException::class.java) { JSONObject(variants()).parsePlay(emptySet()) }
        assertThrows(IOException::class.java) { JSONObject(variants()).put("is_locked", true).parsePlay(all) }
        assertThrows(IOException::class.java) { JSONObject(variants().replace("current_qn\":150", "current_qn\":400")).parsePlay(all) }
        assertTrue(decodeLive(livePacket(5, """{"cmd":"ROOM_LOCK","room_id":900}""".toByteArray()).toByteArray(), 41).isEmpty())
    }
}

internal class PortraitApp : LiveApp(), LiveSocketProvider {
    override val liveSockets = FakeLiveFactory()
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putInt("liveQuality", 150).putInt("liveQualityCellular", 150)
            .putInt("nativeLiveCdnIndex", 2).putString("liveStream", "ts/avc").apply()
    }
    override val api = Bili { url ->
        calls.add(url)
        val data = when {
            "/nav" in url -> """{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}"""
            "/feed/rcmd" in url -> """{"item":[$VIDEO]}"""
            "getUserRecommend" in url -> """{"list":[{"roomid":41,"title":"竖屏合成入口"}]}"""
            "getH5InfoByRoom" in url -> """{"room_info":{"room_id":41,"uid":7,"title":"直播详情","live_status":1}}"""
            "getRoomPlayInfo" in url -> variants()
            "getDanmuInfo" in url -> """{"token":"fixture","host_list":[{"host":"a.chat.bilibili.com","wss_port":443}]}"""
            "gethistory" in url -> """{"room":[]}"""
            else -> "{}"
        }
        """{"code":0,"data":$data}""".toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PortraitApp::class, qualifiers = "w411dp-h850dp")
class LivePortraitEntryTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(
        effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private fun press(label: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    @Test fun homeToNetworkPreferenceFullscreenGesturesAudioAndShare() {
        val app = rule.activity.application as PortraitApp
        press("直播")
        press("竖屏合成入口")
        // Drain recomposition after the room and stream loads as well as Media3's
        // main-loop callbacks. Polling only the interceptor can leave the player unmounted.
        try {
            rule.waitUntil(UI_WAIT) {
                shadowOf(android.os.Looper.getMainLooper()).idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
                rule.waitForIdle()
                app.active?.playerError?.let { throw it }
                app.active?.playbackState == androidx.media3.common.Player.STATE_READY &&
                    app.calls.any { "b.bilivideo.com/80.m3u8" in it }
            }
        } catch (e: ComposeTimeoutException) {
            val paths = app.calls.map { it.toHttpUrl().encodedPath }
            throw AssertionError("Portrait player state=${app.active?.playbackState} paths=$paths " +
                rule.onRoot().printToString(), e)
        }
        val query = app.calls.first { "getRoomPlayInfo" in it }.toHttpUrl()
        assertEquals("0,1,2", query.queryParameter("codec"))
        assertEquals("150", query.queryParameter("qn"))
        val player = app.active!!
        press("全屏")
        val surface = rule.onNodeWithTag("liveGestures").assertIsDisplayed()
        val size = surface.getUnclippedBoundsInRoot()
        assertTrue(size.bottom - size.top > size.right - size.left)
        surface.performTouchInput { swipe(Offset(width * .8f, height * .2f), Offset(width * .8f, height * .75f)) }
        rule.waitUntil(UI_WAIT) { player.volume < .95f }
        val original = rule.activity.window.attributes.screenBrightness
        surface.performTouchInput { swipe(Offset(width * .2f, height * .8f), Offset(width * .2f, height * .25f)) }
        rule.waitUntil(UI_WAIT) { rule.activity.window.attributes.screenBrightness != original }
        press("锁定")
        rule.onNodeWithTag("liveGestures").assertDoesNotExist()
        press("解锁")
        press("只听声音")
        rule.waitUntil(UI_WAIT) { C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes }
        press("恢复画面")
        press("画质与线路")
        rule.onNodeWithText("线路 2 · TS").assertIsSelected()
        press("完成")
        surface.performTouchInput { swipe(Offset(width * .5f, height * .2f), Offset(width * .5f, height * .75f)) }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("直播详情").fetchSemanticsNodes().isNotEmpty() }
        assertSame(player, app.active)
        press("分享直播间")
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, intent.action)
        val share = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("https://live.bilibili.com/41", share.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(app.calls.none { "/send" in it })
    }
}
