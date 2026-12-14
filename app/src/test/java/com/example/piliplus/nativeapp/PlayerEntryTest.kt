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
    override fun createPlayer() = TestExoPlayerBuilder(this).build().also { active = it }
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item).also { last = stream }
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
        rule.waitUntil(8000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun press(text: String) {
        see(text)
        rule.onNodeWithText(text).performClick()
    }
    private fun ready() {
        rule.waitUntil(8000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            app.active?.playbackState == Player.STATE_READY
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
        rule.waitUntil(6000) { app.last?.quality == 16 }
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
        rule.waitUntil(6000) { app.last?.audio?.endsWith("30216.m4a") == true }
        ready()
        assertTrue(app.last!!.audio!!.endsWith("30216.m4a"))
        rule.onNodeWithText("字幕").performScrollTo().performClick()
        press("简体中文")
        see("同步字幕")
        rule.onNodeWithText("全屏").performScrollTo().performClick()
        press("退出全屏")
        rule.onNodeWithContentDescription("返回").performClick()
        see("测试投稿")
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
        val id = "BV17x411w7KC#0"
        app.library.put(Shelf.HISTORY, Entry(id, "合成样本"), 1200)
        app.prefs.edit().putBoolean("private", true).apply()
        press("测试投稿")
        see("480P")
        ready()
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
}
