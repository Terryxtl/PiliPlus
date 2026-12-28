package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class PlayerApp : TestApp() {
    var active: ExoPlayer? = null
    var last: Stream? = null
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this).setClock(androidx.media3.common.util.Clock.DEFAULT).build().also { active = it }
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item).also {
        assertSame("Media source delivered off the player thread", active!!.applicationLooper, android.os.Looper.myLooper())
        last = stream
    }
    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/playurl?" in url -> """{"code":0,"data":$STREAM}"""
            "/player/wbi/v2?" in url -> """{"code":0,"data":{"subtitle":{"subtitles":[{"lan_doc":"简体中文","subtitle_url":"//i0.hdslb.com/demo"}]}}}"""
            url == "https://i0.hdslb.com/demo" -> """{"body":[{"from":1,"to":4,"content":"同步字幕"}]}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlayerApp::class)
class PlayerEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as PlayerApp

    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun press(text: String) {
        see(text)
        rule.onNodeWithText(text).performClick()
    }
    private fun ready() {
        // Wait for both the composed surface and the Media3 callback on Robolectric's paused looper.
        val surface = rule.onNodeWithTag("videoSurface")
        rule.waitUntil(UI_WAIT) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            surface.isDisplayed() && app.active?.playbackState == Player.STATE_READY
        }
    }

    @Test fun switchCaptionsAndReopenAtSavedOffset() {
        press("测试投稿")
        see("480P")
        ready()
        val player = app.active!!
        rule.runOnIdle {
            player.play()
            assertTrue(player.isPlaying)
            player.pause()
            player.seekTo(2300)
        }
        ready()
        press("480P")
        press("360P")
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithText("360P").fetchSemanticsNodes().isNotEmpty() && app.last?.quality == 16
        }
        rule.waitForIdle()
        assertSame(player, app.active)
        ready()
        rule.runOnIdle {
            assertSame(player, app.active)
            assertEquals(16, app.last!!.quality)
            assertEquals(160, player.currentTracks.groups.first { it.isSelected && it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }.getTrackFormat(0).width)
            assertFalse(player.playWhenReady)
            assertEquals(2300L, player.currentPosition)
        }
        rule.onNodeWithText("音轨 · 192K").performScrollTo().performClick()
        press("64K")
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithText("音轨 · 64K").fetchSemanticsNodes().isNotEmpty() &&
                app.last?.audio?.endsWith("30216.m4a") == true
        }
        ready()
        assertTrue(app.last!!.audio!!.endsWith("30216.m4a"))
        rule.onNodeWithText("字幕").performScrollTo().performClick()
        press("简体中文")
        see("同步字幕")
        rule.onNodeWithText("全屏").performScrollTo().performClick()
        press("退出全屏")
        rule.onNodeWithContentDescription("返回").performClick()
        see("测试投稿")
        rule.runOnIdle { assertTrue(player.isReleased) }
        assertEquals(2300L, runBlocking { app.resumePosition(Shelf.HISTORY, "BV17x411w7KC#0") })
        press("测试投稿")
        see("480P")
        ready()
        rule.runOnIdle {
            assertNotSame(player, app.active)
            assertEquals(2300L, app.active!!.currentPosition)
        }
        rule.onNodeWithContentDescription("返回").performClick()
    }

    @Test fun localShelfUpdatesAndResumesWithoutCreatingOnlineHistory() {
        val id = "content://test/16.mp4"
        app.library.put(Shelf.LOCAL, Entry(id, "本地合成样本"), 1100)
        press("我的")
        press("离线缓存")
        press("本地合成样本")
        see("全屏")
        ready()
        rule.runOnIdle {
            val player = app.active!!
            assertEquals(1100L, player.currentPosition)
            player.play()
            player.pause()
            player.seekTo(3100L)
        }
        ready()
        rule.onNodeWithContentDescription("返回").performClick()
        see("本地合成样本")
        assertEquals(3100L, runBlocking { app.resumePosition(Shelf.LOCAL, id) })
        assertTrue(app.library.list(Shelf.HISTORY).isEmpty())
        press("本地合成样本")
        see("全屏")
        ready()
        rule.runOnIdle { assertEquals(3100L, app.active!!.currentPosition) }
        rule.onNodeWithContentDescription("返回").performClick()
    }

    @Test fun privateModeIgnoresAndPreservesExistingPosition() {
        supportPip()
        val id = "BV17x411w7KC#0"
        app.library.put(Shelf.HISTORY, Entry(id, "合成样本"), 1200)
        app.prefs.edit().putBoolean("private", true).apply()
        press("测试投稿")
        see("480P")
        ready()
        rule.onNodeWithText("画中画").assertDoesNotExist()
        rule.runOnIdle {
            val player = app.active!!
            assertEquals(0L, player.currentPosition)
            player.play()
            player.pause()
            player.seekTo(3000L)
        }
        ready()
        rule.onNodeWithContentDescription("返回").performClick()
        see("测试投稿")
        app.prefs.edit().putBoolean("private", false).apply()
        assertEquals(1200L, runBlocking { app.resumePosition(Shelf.HISTORY, id) })
    }

    private fun gestures(): SemanticsNodeInteraction {
        val layer = rule.onNodeWithTag("playerGestures")
        if (rule.onAllNodesWithTag("playerGestures").fetchSemanticsNodes().isEmpty()) {
            rule.onNodeWithTag("videoSurface").performTouchInput { click(percentOffset(.12f, .12f)) }
        }
        return layer.assertIsDisplayed()
    }

    @Test fun seekAndAdjustLevelsFromVideoSurface() {
        press("测试投稿")
        ready()
        val player = app.active!!
        gestures().performTouchInput { swipe(percentOffset(.15f, .4f), percentOffset(.65f, .4f)) }
        ready()
        rule.runOnIdle {
            assertTrue("drag seek ${player.currentPosition}", player.currentPosition in 1800L..3300L)
            assertFalse(player.playWhenReady)
        }
        gestures().performTouchInput { doubleClick(percentOffset(.15f, .5f)) }
        rule.runOnIdle { assertEquals(0L, player.currentPosition) }
        gestures().performTouchInput { doubleClick(percentOffset(.85f, .5f)) }
        rule.runOnIdle { assertTrue(player.currentPosition in (player.duration - 1)..player.duration) }
        rule.runOnIdle { player.seekTo(1000) }
        ready()
        gestures().performTouchInput { swipe(percentOffset(.8f, .15f), percentOffset(.8f, .8f)) }
        val window = rule.activity.window
        val original = window.attributes.screenBrightness
        rule.runOnIdle {
            assertTrue("volume ${player.volume}", player.volume in .2f.. .7f)
            assertEquals(original, window.attributes.screenBrightness)
        }
        gestures().performTouchInput { swipe(percentOffset(.2f, .8f), percentOffset(.2f, .15f)) }
        rule.runOnIdle { assertTrue(window.attributes.screenBrightness > 0f) }
        rule.onNodeWithContentDescription("返回").performClick()
        see("测试投稿")
        rule.runOnIdle { assertEquals(original, window.attributes.screenBrightness) }
    }

    @Test fun doubleTapAndHoldRestoreChosenSpeed() {
        press("测试投稿")
        ready()
        press("1.0 ×")
        press("1.5 ×")
        val player = app.active!!
        gestures().performTouchInput { doubleClick(center) }
        rule.runOnIdle { assertTrue(player.isPlaying) }
        val surface = gestures()
        surface.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(650)
        rule.runOnIdle { assertEquals(3f, player.playbackParameters.speed) }
        surface.performTouchInput { up() }
        rule.runOnIdle { assertEquals(1.5f, player.playbackParameters.speed) }
        gestures().performTouchInput { doubleClick(center) }
        rule.runOnIdle { assertFalse(player.playWhenReady) }
        rule.onNodeWithContentDescription("返回").performClick()
    }

    private fun supportPip() {
        org.robolectric.Shadows.shadowOf(rule.activity.packageManager)
            .setSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
    }

    @Test fun pictureInPictureKeepsPlayerAndRestoresFullScreen() {
        supportPip()
        press("测试投稿")
        ready()
        press("全屏")
        val player = app.active!!
        rule.runOnIdle { player.play() }
        rule.onNodeWithText("画中画").performScrollTo().performClick()
        val activity = rule.activity
        rule.runOnIdle {
            // ShadowActivity records entry but does not dispatch the platform callbacks.
            assertTrue(activity.isInPictureInPictureMode)
            activity.onPictureInPictureModeChanged(true, activity.resources.configuration)
        }
        rule.onNodeWithTag("videoSurface").assertIsDisplayed()
        rule.onNodeWithText("退出全屏").assertDoesNotExist()
        rule.onNodeWithText("简介").assertDoesNotExist()
        rule.onNodeWithTag("playerGestures").assertDoesNotExist()
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        rule.activityRule.scenario.onActivity {
            assertSame(player, app.active)
            assertTrue(player.isPlaying)
            activity.onPictureInPictureModeChanged(false, activity.resources.configuration)
        }
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        press("退出全屏")
        see("简介")
        rule.runOnIdle { assertSame(player, app.active) }
        rule.onNodeWithContentDescription("返回").performClick()
    }

    @Test fun backgroundPausesAndDoesNotAutoResume() {
        press("测试投稿")
        ready()
        val player = app.active!!
        rule.runOnIdle {
            player.seekTo(1300L)
            player.play()
        }
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        rule.activityRule.scenario.onActivity {
            assertFalse(player.playWhenReady)
            assertTrue(player.currentPosition >= 1300L)
        }
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        rule.runOnIdle {
            assertSame(player, app.active)
            assertFalse(player.playWhenReady)
        }
        rule.onNodeWithContentDescription("返回").performClick()
    }
}
