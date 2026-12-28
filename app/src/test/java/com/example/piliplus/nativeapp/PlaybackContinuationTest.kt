package com.example.piliplus.nativeapp

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivity
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val HIRES = """{"id":30251,"codecs":"fLaC","base_url":"https://test.bilivideo.com/30251.m4a"}"""
private fun dash(track: String = HIRES) = STREAM.replace("example.org", "test.bilivideo.com")
    .replaceFirst("\"dash\":{", """"dash":{"flac":{"display":true,"audio":$track},""")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = EpisodeApp::class, qualifiers = "w411dp-h850dp")
class PlaybackContinuationTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as EpisodeApp
    private fun press(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun ready(): ExoPlayer {
        val surface = rule.onNodeWithTag("videoSurface")
        try {
            rule.waitUntil(UI_WAIT) {
                shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
                app.active?.playerError?.let { throw it }
                surface.isDisplayed() && app.active?.playbackState == Player.STATE_READY
            }
        } catch (e: ComposeTimeoutException) {
            val paths = app.portal.calls.map { it.url.encodedPath }
            throw AssertionError("Signed fixture paths $paths, state ${app.active?.playbackState}\n" +
                rule.onRoot().printToString(), e)
        }
        return rule.runOnIdle { app.active!!.also { it.pause() } }
    }

    @Test fun signedSeasonToRecentEpisodeUsesScopedAudioAndCompletionForm() {
        app.portal.signIn()
        val owner = app.enableSignedVideo()
        owner.setReporting(true)
        app.prefs.edit().putInt("preferredAudioQuality", 30251).apply()
        app.portal.onCall = { req ->
            when (req.url.encodedPath) {
                "/pgc/view/web/season/user/status" -> """{"code":0,"result":{"follow":0,"progress":{"last_ep_id":9}}}"""
                "/pgc/player/web/v2/playurl" -> """{"code":0,"result":{"ep_id":9,"cid":45,"season_id":28,
                    "arc":{"season_type":1},"video_info":${dash()},
                    "play_view_business_info":{"user_status":{"watch_progress":{"current_watch_progress":2100}}}}}"""
                "/x/v2/history/shadow" -> """{"code":0,"data":false}"""
                "/x/click-interface/web/heartbeat" -> """{"code":0}"""
                else -> """{"code":-352}"""
            }
        }
        press("番剧")
        press("合成动画")
        press("播放本集")
        val p = ready()
        rule.onNodeWithText("当前 · 第二话").assertExists()
        rule.onNodeWithText("音轨 · Hi-Res无损").assertExists()
        rule.runOnIdle {
            assertTrue(p.currentPosition in 2100..3999L)
            assertEquals("audio/flac", p.audioFormat?.sampleMimeType)
            assertEquals("https://test.bilivideo.com/30251.m4a", app.last?.audio)
            p.seekTo(p.duration - 180)
            p.play()
        }
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            p.playbackState == Player.STATE_ENDED
        }
        runBlocking { app.reports.async { Unit }.await() }
        val get = app.portal.calls.single { it.url.encodedPath.endsWith("/playurl") }
        assertEquals("9", get.url.queryParameter("ep_id"))
        assertEquals("45", get.url.queryParameter("cid"))
        assertEquals("4048", get.url.queryParameter("fnval"))
        assertNotNull(get.header("Cookie"))
        val body = app.portal.calls.last { it.url.encodedPath.endsWith("/heartbeat") }.body as FormBody
        assertEquals(mapOf("epid" to "9", "sid" to "28", "cid" to "45", "type" to "4", "sub_type" to "1",
            "played_time" to "-1", "csrf" to "mock-csrf"), (0 until body.size).associate { body.name(it) to body.value(it) })
        assertEquals(0L, runBlocking { app.resumePosition(Shelf.HISTORY, "ep:9", 42) })
        assertNull(app.library.progress(Shelf.HISTORY, "ep:9", 0))
    }

    @Test fun privateSeasonDoesNotReadOrWriteSignedProgressOrChangeGuestHistory() {
        app.portal.signIn()
        val owner = app.enableSignedVideo()
        owner.setReporting(true)
        app.prefs.edit().putBoolean("private", true).apply()
        app.library.put(Shelf.HISTORY, Entry("ep:9", "游客"), 1500)
        app.library.put(Shelf.HISTORY, Entry("ep:9", "账号"), 2500, 42)
        app.portal.onCall = { """{"code":0,"result":{"follow":1,"progress":{"last_ep_id":9}}}""" }
        press("番剧")
        press("合成动画")
        press("播放本集")
        val p = ready()
        rule.onNodeWithText("当前 · 第一话").assertExists()
        rule.onNodeWithText("后台播放").assertDoesNotExist()
        rule.runOnIdle { p.seekTo(3000); p.play(); p.pause() }
        rule.onNodeWithContentDescription("返回").performClick()
        val queue = app.reports
        runBlocking { queue.async { Unit }.await() }
        assertTrue(app.portal.calls.none { it.url.encodedPath.endsWith("/playurl") || it.url.encodedPath.endsWith("/heartbeat") })
        assertEquals(1500L, app.library.progress(Shelf.HISTORY, "ep:9"))
        assertEquals(2500L, app.library.progress(Shelf.HISTORY, "ep:9", 42))
        assertNull(app.library.progress(Shelf.HISTORY, "ep:8", 42))
    }

    @Test fun settingsToSignedDashTrackSwitchAndPreference() {
        press("我的")
        rule.onNodeWithContentDescription("打开设置").performClick()
        press("音视频设置")
        press("首选音轨")
        press("Hi-Res无损")
        press("保存")
        rule.waitUntil(UI_WAIT) {
            app.prefs.getInt("preferredAudioQuality", 0) == 30251 &&
                rule.onAllNodesWithTag("settings-ready").fetchSemanticsNodes().size == 1
        }
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("设置").assertIsDisplayed()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithContentDescription("打开设置").assertIsDisplayed()
        press("首页")
        app.portal.onCall = { req ->
            when (req.url.encodedPath) {
                "/x/web-interface/nav" -> J2_NAV
                "/x/player/wbi/playurl" -> """{"code":0,"data":${dash()}}"""
                else -> """{"code":0,"data":{}}"""
            }
        }
        assertTrue(app.accounts.verify(app.accounts.ticket(), Session(42, "synthetic", "mock-csrf")))
        app.enableSignedVideo()
        press("测试投稿")
        val p = ready()
        val request = app.portal.calls.single { it.url.encodedPath == "/x/player/wbi/playurl" }
        assertNotNull(request.header("Cookie"))
        assertNotNull(request.url.queryParameter("w_rid"))
        rule.runOnIdle { p.seekTo(1500) }
        press("音轨 · Hi-Res无损")
        press("64K")
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithText("音轨 · 64K").fetchSemanticsNodes().isNotEmpty() &&
                app.last?.audio?.endsWith("30216.m4a") == true
        }
        assertSame(p, ready())
        rule.runOnIdle { assertEquals(1500L, p.currentPosition) }
        assertEquals(30216, app.prefs.getInt("preferredAudioQuality", 0))
    }

    @Test fun rejectRestrictedFlacAndMismatchAndDoNotConfuseCancelWithDecoderFailure() {
        assertFalse(JSONObject(dash()).playable(32).audioTracks.any { it.id == 30251 })
        for (bad in listOf("is_drm", "need_vip", "need_login", "is_preview", "area_limit", "is_encrypted"))
            assertFalse(JSONObject(dash(JSONObject(HIRES).put(bad, 1).toString())).authorizedDash(32).audioTracks.any { it.id == 30251 })
        assertFalse(JSONObject(dash(HIRES.replace("test.bilivideo.com", "test.invalid"))).authorizedDash(32)
            .audioTracks.any { it.id == 30251 })
        val ep = Episode(9, 45, "test", "", true)
        val data = JSONObject("""{"season_id":29,"video_info":${dash()}}""")
        assertThrows(IOException::class.java) { data.parseEpisode(ep, 32, 28) }
        assertNull(PlaybackException("cancelled", CancellationException(), 2000).playerMessage())
        assertTrue(PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
            .playerMessage()!!.contains("解码"))
        assertTrue(PlaybackException("timeout", java.net.SocketTimeoutException(), 2002)
            .playerMessage()!!.contains("网络"))
    }

    @Test fun savedPathSurvivesDatabaseReopenAndHistoryClearsOnlyThisOwner() {
        val file = app.filesDir.resolve("interactive-test.db").absolutePath
        val key = "BV17x411w7KC#0"
        val path = "19|7|1500|19:0,39:72"
        AndroidSQLiteDriver().open(file).use {
            val library = Library(it)
            library.saveInteractive(42, key, path)
            library.saveInteractive(43, key, path)
        }
        AndroidSQLiteDriver().open(file).use {
            val library = Library(it)
            assertEquals(path, library.interactive(42, key))
            assertNull(library.interactive(0, key))
            library.remove(Shelf.HISTORY, key, 42)
            assertNull(library.interactive(42, key))
            assertEquals(path, library.interactive(43, key))
            library.remove(Shelf.HISTORY, owner = 43)
            assertNull(library.interactive(43, key))
        }
    }
}

@Implements(Activity::class)
class PipParamsShadow : ShadowActivity() {
    var published: PictureInPictureParams? = null
    @Implementation fun setPictureInPictureParams(params: PictureInPictureParams) { published = params }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlayerApp::class, qualifiers = "w411dp-h850dp", shadows = [PipParamsShadow::class])
class PlaybackWindowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun autoPipTracksPlayAndPauseAndFullScreenUnlockRestoresControls() {
        val app = rule.activity.application as PlayerApp
        app.prefs.edit().putBoolean("autoPiP", true).putBoolean("enableAutoEnter", true)
            .putBoolean("backgroundPlayback", true).apply()
        shadowOf(rule.activity.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        val window = Shadow.extract<PipParamsShadow>(rule.activity)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("测试投稿").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("测试投稿").performClick()
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.active?.playbackState == Player.STATE_READY
        }
        val player = app.active!!
        rule.runOnIdle {
            assertSame(player, AudioHub.session?.player)
            assertEquals(false, window.published?.isAutoEnterEnabled)
            player.play()
        }
        rule.onNodeWithText("锁定").assertIsDisplayed().performClick()
        rule.onNodeWithText("退出全屏").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(true, window.published?.isAutoEnterEnabled)
            player.pause()
            assertEquals(false, window.published?.isAutoEnterEnabled)
        }
        rule.onNodeWithText("解锁").performClick()
        rule.onNodeWithText("退出全屏").assertIsDisplayed()
        rule.runOnIdle { player.seekTo(player.duration - 200); player.play() }
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            rule.onAllNodesWithText("简介").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("返回").performClick()
        rule.runOnIdle { assertNull(AudioHub.session) }
    }
}
