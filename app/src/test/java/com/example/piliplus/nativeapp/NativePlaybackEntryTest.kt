package com.example.piliplus.nativeapp

import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.media.MediaFormat
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit

private val courseCatalog = """{"code":0,"data":{"season_id":82,"title":"合成课程","rights":{"can_watch":1},
    "episodes":[{"id":7,"aid":271,"cid":61,"title":"免费课","status":2,"is_free":1},
    {"id":8,"aid":272,"cid":62,"title":"受保护课","status":2,"rights":{"can_watch":1},"is_drm":true},
    {"id":9,"aid":273,"cid":63,"title":"无授权课","status":2}],"user_status":{"progress":{"last_ep_id":8}}}}"""
private val accountStream = STREAM.replace("example.org", "test.bilivideo.com")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = EpisodeApp::class, qualifiers = "w411dp-h850dp")
class NativePlaybackEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as EpisodeApp

    private fun press(label: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    private fun send(url: String) = rule.runOnIdle {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity, intent)
    }

    private fun ready() {
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            app.active?.playbackState == Player.STATE_READY && rule.onNodeWithTag("videoSurface").isDisplayed()
        }
    }

    @Test fun courseIntentUsesCatalogAuthorizationAndScopedMediaWithoutPgcOrTvRequests() {
        app.portal.signIn()
        app.enableSignedVideo()
        app.portal.onCall = { req ->
            when (req.url.encodedPath) {
                "/pugv/view/web/season" -> courseCatalog
                "/pugv/player/web/playurl" -> """{"code":0,"data":$accountStream}"""
                else -> """{"code":-403}"""
            }
        }
        send("https://www.bilibili.com/cheese/play/ss82")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("当前 · 受保护课").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("服务要求受保护播放，未提供可用的 DRM 授权").assertExists()
        rule.onNodeWithText("播放本集").assertDoesNotExist()
        press("无授权课")
        rule.onNodeWithText("播放本集").assertDoesNotExist()
        assertFalse(app.portal.calls.any { it.url.encodedPath.endsWith("/playurl") })
        send("https://www.bilibili.com/cheese/play/ep7?t=2")
        press("播放本集")
        ready()
        rule.onNodeWithText("投屏").assertDoesNotExist()
        rule.onNodeWithText("下一集").assertDoesNotExist()
        rule.runOnIdle {
            val player = app.active!!
            player.pause()
            assertTrue("offset ${player.currentPosition}", player.currentPosition in 2000L..3500L)
        }
        val request = app.portal.calls.single { it.url.encodedPath.endsWith("/playurl") }
        assertEquals("/pugv/player/web/playurl", request.url.encodedPath)
        assertEquals("7", request.url.queryParameter("ep_id"))
        assertEquals("61", request.url.queryParameter("cid"))
        assertTrue(request.header("Cookie")!!.contains("DedeUserID=42"))
        assertTrue(app.portal.calls.none { it.method == "POST" || it.url.encodedPath.startsWith("/pgc/") })
        assertTrue(app.calls.any { it.endsWith("32.mp4") })
        rule.onNodeWithContentDescription("返回").performClick()
        assertTrue(runBlocking { app.resumePosition(Shelf.HISTORY, "lesson:7", 42) } >= 2000L)
        assertNull(app.library.progress(Shelf.HISTORY, "ep:7", 42))
    }

    @Test fun manualPgcCheckUsesTheSelectedGrantBeforeStartingAnEpisode() {
        app.portal.signIn()
        app.enableSignedVideo()
        app.portal.onCall = { req ->
            when (req.url.encodedPath) {
                "/pgc/view/web/season" -> """{"code":0,"result":{"season_id":28,"title":"合成动画",
                    "rights":{"can_watch":1},"episodes":[{"id":10,"cid":46,"status":2,"title":"第三话"}]}}"""
                "/pgc/view/web/season/user/status" -> """{"code":0,"result":{"follow":0}}"""
                "/pgc/player/web/v2/playurl" -> """{"code":0,"result":{"ep_id":10,"cid":46,"season_id":28,
                    "video_info":$accountStream}}"""
                else -> """{"code":-403}"""
            }
        }
        send("https://www.bilibili.com/bangumi/play/ep10")
        press("用取流账号核对播放权限")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("播放本集").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(app.portal.calls.any { it.url.encodedPath.endsWith("/playurl") })
        val check = app.portal.calls.single { it.url.encodedPath == "/pgc/view/web/season" }
        assertTrue(check.header("Cookie")!!.contains("DedeUserID=42"))
        assertEquals("10", check.url.queryParameter("ep_id"))
        press("播放本集")
        ready()
        val media = app.portal.calls.single { it.url.encodedPath.endsWith("/playurl") }
        assertEquals("10", media.url.queryParameter("ep_id"))
        assertEquals("46", media.url.queryParameter("cid"))
    }

    @Test fun selectingDolbyDeliversTheAuthorizedEac3TrackToThePlayer() {
        val capabilities = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createAudioFormat("audio/eac3", 48000, 2)).build()
        ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName("fixture.eac3")
            .setIsEncoder(false).setCapabilities(capabilities).build())
        val source = JSONObject(accountStream)
        source.getJSONObject("dash").put("dolby", JSONObject("""{"audio":[
            {"id":30250,"codecs":"ec-3","base_url":"https://test.bilivideo.com/verify-eac3.mp4"}]}"""))
        app.portal.onCall = { req ->
            when (req.url.encodedPath) {
                "/x/web-interface/nav" -> J2_NAV
                "/x/player/wbi/playurl" -> """{"code":0,"data":$source}"""
                else -> """{"code":0,"data":{}}"""
            }
        }
        assertTrue(app.accounts.verify(app.accounts.ticket(), Session(42, "synthetic", "mock-csrf")))
        app.enableSignedVideo()
        press("测试投稿")
        ready()
        val player = app.active!!
        press("音轨 · 192K")
        press("杜比全景声")
        rule.waitUntil(UI_WAIT) { app.last?.audio?.endsWith("verify-eac3.mp4") == true }
        ready()
        rule.runOnIdle {
            assertSame(player, app.active)
            assertFalse(player.playWhenReady)
            assertTrue(player.currentTracks.groups.any { group ->
                group.isSelected && group.getTrackFormat(0).sampleMimeType == "audio/eac3"
            })
        }
        assertEquals(30250, app.prefs.getInt("preferredAudioQuality", 0))
    }

    @Test fun dolbyRequiresBothAnAuthorizedResponseAndADecoder() {
        val data = JSONObject(accountStream)
        val group = JSONObject("""{"audio":[
            {"id":30255,"codecs":"ec+3","base_url":"https://test.bilivideo.com/dolby"},
            {"id":30250,"codecs":"ec-3","base_url":"https://test.bilivideo.com/dolby2","drm_info":{}},
            {"id":30250,"codecs":"ec-3","base_url":"https://test.invalid/foreign"}]}""")
        data.getJSONObject("dash").put("dolby", group)
        assertEquals(2, data.playable(32).audioTracks.size)
        assertEquals(2, data.authorizedDash(32, dolbySupported = { false }).audioTracks.size)
        val stream = data.authorizedDash(32, dolbySupported = { true })
        assertEquals(listOf(30280, 30216, 30255), stream.audioTracks.map { it.id })
        assertEquals("https://test.bilivideo.com/dolby", stream.select(32, 2).audio)
        group.put("rights", JSONObject().put("can_watch", 0))
        assertEquals(2, data.authorizedDash(32, dolbySupported = { true }).audioTracks.size)
        for (key in listOf("pssh", "license_url", "widevine", "drm_info", "contentProtection"))
            assertThrows(IOException::class.java) { JSONObject(accountStream).put(key, "present").authorizedDash(32) }
        assertNull(incomingRoute("https://www.bilibili.com/cheese/play/ep7/other"))
        assertNull(incomingRoute("https://www.bilibili.com@other.invalid/cheese/play/ss82"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RoutedApp::class)
class SeparatedProgressTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun statusAndMediaUseDifferentGrantsAndOnlyMatchingHistoryOverridesLocal() {
        val app = rule.activity.application as RoutedApp
        app.prepare()
        assertTrue(app.accounts.assign(app.accounts.ticket(), app.main, Purpose.VIDEO, 84))
        val ep = Episode(22, 19, "第一集", "", true)
        val series = Season(Entry("ss:7", "测试番剧"), "", emptyList(), emptyList())
        app.library.put(Shelf.HISTORY, Entry("ep:22", "本机进度"), 1250, 42)
        var recent = 22
        app.portal.onCall = { req ->
            when (req.url.encodedPath) {
                "/ogv/player/playview" -> """{"code":0,"data":{"video_info":$accountStream,
                    "play_view_business_info":{"user_status":{"watch_progress":{"current_watch_progress":9000}}}}}"""
                "/pgc/view/web/season/user/status" -> """{"code":0,"result":{"season_id":7,
                    "progress":{"last_ep_id":$recent,"last_time":3}}}"""
                else -> """{"code":-403}"""
            }
        }
        fun start(offset: Long? = null) = runBlocking { app.episodeStart(app.main, series, ep, offset) }
        val watched = start()
        assertEquals(3000L, watched.second)
        assertNull(watched.first.remotePosition)
        assertEquals(0L, start(0).second)
        recent = 23
        assertEquals(1250L, start().second)
        app.prefs.edit().putBoolean("resume", false).commit()
        assertEquals(0L, start().second)
        val status = app.portal.calls.filter { it.url.encodedPath.endsWith("/status") }
        assertEquals(2, status.size)
        assertTrue(status.all { it.header("Cookie")!!.contains("DedeUserID=42") })
        val media = app.portal.calls.filter { it.url.encodedPath.endsWith("/playview") }
        assertEquals(4, media.size)
        assertTrue(media.all { it.header("Cookie")!!.contains("DedeUserID=84") })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlayerApp::class, qualifiers = "w411dp-h850dp")
class PlaybackGestureEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as PlayerApp
    private fun press(label: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    private fun gestures(): SemanticsNodeInteraction {
        if (rule.onAllNodesWithTag("playerGestures").fetchSemanticsNodes().isEmpty())
            rule.onNodeWithTag("videoSurface").performTouchInput { click(percentOffset(.12f, .12f)) }
        return rule.onNodeWithTag("playerGestures").assertIsDisplayed()
    }

    private fun ready() {
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            app.active?.playbackState == Player.STATE_READY && rule.onNodeWithTag("videoSurface").isDisplayed()
        }
    }

    @Test fun settingsAndSurfaceChangeOrientationSeekAndTemporaryAudioChoice() {
        val original = rule.activity.requestedOrientation
        press("我的")
        rule.onNodeWithContentDescription("打开设置").performClick()
        press("播放器设置")
        press("全屏手势反向")
        rule.waitUntil(UI_WAIT) { app.prefs.getBoolean("fullScreenGestureReverse", false) }
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("设置").assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        app.prefs.edit().putInt("fullScreenMode", 3).putInt("sliderDuration", 25)
            .putBoolean("useRelativeSlide", true).putBoolean("tempPlayerConf", true).commit()
        press("首页")
        press("测试投稿")
        ready()
        val player = app.active!!
        gestures().performTouchInput { swipe(percentOffset(.5f, .15f), percentOffset(.5f, .82f)) }
        rule.onNodeWithText("退出全屏").assertExists()
        rule.runOnIdle { assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, rule.activity.requestedOrientation) }
        gestures().performTouchInput { swipe(percentOffset(.5f, .82f), percentOffset(.5f, .15f)) }
        rule.onNodeWithText("全屏").assertExists()
        rule.runOnIdle { assertEquals(original, rule.activity.requestedOrientation) }
        gestures().performTouchInput { swipe(percentOffset(.15f, .5f), percentOffset(.65f, .5f)) }
        ready()
        rule.runOnIdle { assertTrue("position ${player.currentPosition}", player.currentPosition in 350L..900L) }
        gestures() // The thin progress bar is only shown when the native controller is hidden.
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("bottomPlaybackProgress").assertIsDisplayed()
        press("音轨 · 192K")
        press("64K")
        rule.waitUntil(UI_WAIT) { app.last?.audio?.endsWith("30216.m4a") == true }
        ready()
        assertFalse(app.prefs.contains("preferredAudioQuality"))
        assertSame(player, app.active)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun keyboardMuteRestoresVolumeAndFullscreenShowsTheFrameExporter() {
        press("测试投稿")
        ready()
        val surface = rule.onNodeWithTag("videoSurface")
        surface.performSemanticsAction(SemanticsActions.RequestFocus)
        surface.performKeyInput { pressKey(Key.M) }
        rule.runOnIdle { assertEquals(0f, app.active!!.volume) }
        surface.performKeyInput { pressKey(Key.M) }
        rule.runOnIdle { assertEquals(1f, app.active!!.volume) }
        surface.performKeyInput { pressKey(Key.F) }
        rule.onNodeWithText("截图").assertExists()
        app.prefs.edit().putBoolean("showFsScreenshotBtn", false).apply()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("截图").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun subtitleDragUpdatesTheBottomInsetAndRespectsPrivacy() {
        app.prefs.edit().putBoolean("enableDragSubtitle", true).apply()
        press("测试投稿")
        ready()
        rule.runOnIdle { app.active!!.seekTo(1300L) }
        ready()
        press("字幕")
        press("简体中文")
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            rule.onAllNodesWithText("同步字幕").fetchSemanticsNodes().isNotEmpty()
        }
        fun drag() = rule.onNodeWithText("同步字幕").performTouchInput {
            swipe(center, center.copy(y = center.y - 90f))
        }
        drag()
        rule.waitUntil(UI_WAIT) { app.prefs.getInt("subtitlePaddingB", 0) > 24 }
        val saved = app.prefs.getInt("subtitlePaddingB", 0)
        app.prefs.edit().putBoolean("private", true).apply()
        drag()
        assertEquals(saved, app.prefs.getInt("subtitlePaddingB", 0))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SteinApp::class, qualifiers = "w411dp-h850dp")
class TimedStoryEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun seekingInAndOutNeverCommitsABranchWithoutAnExplicitTap() {
        val app = rule.activity.application as SteinApp
        app.edges = { if (it == null) """{"edges":{"questions":[{"start_time":1000,"duration":2200,
            "choices":[{"id":72,"cid":39,"option":"进入下一段"},{"id":75,"cid":42,"option":"受限选项","need_login":1}]}]}}"""
            else """{"edge_id":72,"edges":null}""" }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("测试投稿").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("测试投稿").performClick()
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.player?.playbackState == Player.STATE_READY
        }
        val root = app.player!!
        rule.onNodeWithText("进入下一段").assertDoesNotExist()
        fun seekTo(ms: Long, visible: Boolean) {
            rule.runOnIdle { root.seekTo(ms) }
            rule.waitUntil(UI_WAIT) {
                shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
                root.playbackState == Player.STATE_READY &&
                    rule.onAllNodesWithText("进入下一段").fetchSemanticsNodes().isNotEmpty() == visible
            }
        }
        seekTo(1400, true)
        rule.onNodeWithText("受限选项").assertDoesNotExist()
        seekTo(4300, false)
        assertSame(root, app.player)
        seekTo(2100, true)
        rule.onNodeWithText("进入下一段").assertIsDisplayed().performClick()
        rule.onNodeWithText("上一节点").assertExists()
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            val player = app.player
            player?.playerError?.let { throw it }
            player !== root && player?.playbackState == Player.STATE_READY
        }
        rule.runOnIdle { assertEquals(160, app.player!!.videoFormat!!.width) }
        assertEquals("39", app.calls.last { it.encodedPath.endsWith("/playurl") }.queryParameter("cid"))
    }

    @Test fun legacyLeboPathStaysOnRendererAndProjectionDenialsHaveNoFallback() {
        val location = "http://192.168.0.2:8888/a/description.xml"
        val path = "_urn:schemas-upnp-org:service:AVTransport:1/control"
        assertEquals("http://192.168.0.2:8888/a/$path", resolveOnDevice(location, "", path))
        assertNull(resolveOnDevice(location, "http://192.168.0.9/", path))
        for (response in listOf("""{"code":-403}""", """{"code":0,"data":{"drm_info":{}}}""",
                """{"code":0,"allow_cast":0,"data":{"durl":[{"url":"https://a.bilivideo.com/v"}]}}""",
                """{"code":0,"data":{"durl":[{"allow_cast":false,"url":"https://a.bilivideo.com/v"}]}}""",
                """{"code":0,"data":{"durl":[{"url":"https://a.bilivideo.com/v?access_key=synthetic"}]}}""",
                """{"code":0,"data":{"rights":{"allow_cast":0},"durl":[{"url":"https://a.bilivideo.com/v"}]}}""")) {
            var requests = 0
            val api = Bili { requests++; response.toByteArray() }
            assertThrows(IOException::class.java) { api.castStream(CastTarget(false, 22, 33, "测试"), 32) }
            assertEquals(1, requests)
        }
    }
}
