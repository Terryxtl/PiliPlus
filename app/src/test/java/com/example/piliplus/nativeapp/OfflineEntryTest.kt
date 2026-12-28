package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class OfflineApp : TestApp() {
    val fixture by lazy { OfflineFixture() }
    override val offline by lazy { fixture.queue() }
    @Volatile var allowPlayback = false
    override fun sourceFor(stream: Stream, item: Entry?) =
        if (item == null) super.sourceFor(stream, null) else mapMedia(stream).source(this, item)
    override val api = Bili { url ->
        if (allowPlayback && "/playurl?" in url) """{"code":0,"data":$STREAM}""".toByteArray()
        else
        if ("/playurl?" in url) """{"code":-352}""".toByteArray()
        else fixture.api(url).toByteArray()
    }
    var player: ExoPlayer? = null
    override fun createPlayer() = TestExoPlayerBuilder(this)
        .setClock(androidx.media3.common.util.Clock.DEFAULT).build().also { player = it }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OfflineApp::class)
class OfflineEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as OfflineApp

    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun press(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    private fun ready() {
        see("全屏")
        rule.waitUntil(UI_WAIT) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
            app.player?.playerError?.let { throw it }
            app.player?.playbackState == Player.STATE_READY
        }
    }

    @Test fun deniedDetailExplainsWithoutEnqueue() {
        app.fixture.authorized = false
        press("测试投稿")
        press("缓存")
        see("服务未明确允许")
        press("查看缓存")
        see("暂无内容")
        assertTrue(app.fixture.requests.isEmpty())
    }

    @Test fun queueFromVideoPauseResumeCancel() {
        press("测试投稿")
        press("缓存")
        press("360P")
        press("加入队列 (1)")
        see("等待 Wi-Fi")
        press("暂停")
        see("已暂停")
        press("继续")
        see("等待 Wi-Fi")
        press("取消缓存")
        press("确定删除")
        see("正在缓存 (0)")
        assertTrue(app.fixture.requests.isEmpty())
    }

    @Test fun storageFailureHttpRetryOfflineSeekResumeSearchAndDelete() {
        val mock = app.fixture
        app.prefs.edit().putBoolean("auto", false).apply()
        mock.available = 1
        mock.wifi = true
        press("测试投稿")
        press("缓存")
        press("360P")
        press("加入队列 (1)")
        see("可用空间不足")
        assertTrue(mock.media.isEmpty())
        mock.available = 100_000_000
        mock.status = 403
        press("重试")
        see("HTTP 403")
        mock.status = 200
        press("重试")
        see("已缓存 (1)")
        mock.online = false
        val calls = mock.requests.size
        rule.onNodeWithContentDescription("返回").performClick()
        see("缓存")
        rule.onNodeWithContentDescription("返回").performClick()
        press("我的")
        press("离线缓存")
        see("已缓存 (1)")
        rule.onNode(hasSetTextAction()).performTextInput("结尾")
        see("暂无内容")
        rule.onNode(hasSetTextAction()).performTextReplacement("开场")
        press("播放")
        ready()
        rule.runOnIdle {
            val player = app.player!!
            assertEquals("file", player.currentMediaItem!!.localConfiguration!!.uri.scheme)
            player.play()
            player.pause()
            player.seekTo(2100)
        }
        ready()
        rule.onNodeWithContentDescription("返回").performClick()
        press("播放")
        ready()
        rule.runOnIdle { assertEquals(2100L, app.player!!.currentPosition) }
        rule.onNodeWithContentDescription("返回").performClick()
        press("删除")
        press("保留")
        press("删除")
        press("确定删除")
        see("已缓存 (0)")
        assertFalse(mock.root.resolve("BV17x411w7KC-19").exists())
        assertEquals(calls, mock.requests.size)
        assertTrue(app.library.list(Shelf.HISTORY).isEmpty())
    }

    @Test fun dashSelectionLocalTracksCaptionAndOnlineSwitchAtSameOffset() {
        val mock = app.fixture
        mock.useDash = true
        mock.wifi = true
        app.prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
        press("测试投稿")
        press("缓存")
        press("DASH")
        press("360P")
        press("音质 · 自动")
        press("64K")
        press("缓存字幕")
        press("加入队列 (1)")
        press("已缓存 (1)")
        mock.online = false
        val calls = mock.requests.size
        see("含字幕")
        press("播放")
        ready()
        val local = app.player!!
        rule.runOnIdle {
            val tracks = local.currentTracks.groups.filter { it.isSelected }.map { it.type }
            assertTrue(androidx.media3.common.C.TRACK_TYPE_VIDEO in tracks)
            assertTrue(androidx.media3.common.C.TRACK_TYPE_AUDIO in tracks)
            assertTrue(local.currentMediaItem!!.localConfiguration!!.uri.path!!.endsWith("media.mp4"))
            local.seekTo(2200)
        }
        ready()
        press("离线字幕")
        press("简体中文")
        see("合成离线字幕")
        assertEquals(calls, mock.requests.size)
        app.allowPlayback = true
        press("切换在线")
        see("480P")
        ready()
        val online = app.player!!
        assertNotSame(local, online)
        rule.runOnIdle {
            assertEquals(2200L, online.currentPosition)
            online.seekTo(2500)
        }
        ready()
        press("切换离线")
        see("离线播放")
        ready()
        rule.runOnIdle {
            assertNotSame(online, app.player)
            assertEquals(2500L, app.player!!.currentPosition)
        }
    }

    @Test fun multiSelectAudioPauseResumeAndListSwitch() {
        val mock = app.fixture
        mock.useDash = true
        app.prefs.edit().putBoolean("auto", false).apply()
        press("测试投稿")
        press("缓存")
        press("仅音频")
        press("360P")
        press("全选")
        press("加入队列 (2)")
        press("全部暂停")
        rule.waitUntil(UI_WAIT) { app.offline.snapshot.value.items.count { it.state == OfflineState.PAUSED } == 2 }
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("已暂停").fetchSemanticsNodes().size == 2 }
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        mock.wifi = true
        press("全部继续")
        press("已缓存 (2)")
        press("播放全部")
        ready()
        val first = app.player!!
        rule.runOnIdle {
            assertTrue(first.currentMediaItem!!.localConfiguration!!.uri.path!!.endsWith("/audio.m4a"))
        }
        press("下一集")
        see("P2 结尾")
        ready()
        assertNotSame(first, app.player)
        press("播放列表")
        press("倒序")
        press("P1 开场")
        see("P1 开场")
        ready()
        assertTrue(mock.media.all { it.url.encodedPath == "/audio" })
    }
}
