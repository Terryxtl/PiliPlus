package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlayerApp::class)
class VideoPlaylistTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as PlayerApp
    private val first = Entry("BV17x411w7KC", "测试投稿")
    private val second = Entry("BV17x411w7KD", "列表第二项")

    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(text: String) {
        see(text)
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    private fun ready(previous: Player? = null) {
        rule.waitUntil(UI_WAIT) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            app.active !== previous && app.active?.playbackState == Player.STATE_READY
        }
    }

    @Test fun orderedPartsWrapOnlyInCycleAndPlaylistIsOwnerScoped() {
        val detail = Detail(first, 3, "", listOf(Part(19, "A"), Part(20, "B")))
        val entries = listOf(first.id, second.id)
        var target = ""
        fun go(index: Int, dir: Int, mode: VideoOrder, outer: List<String> = entries) =
            videoStep(detail, index, outer, dir, mode, { target = "P$it" }, { target = it })
        go(0, 1, VideoOrder.ORDER)!!.invoke()
        assertEquals("P1", target)
        go(1, 1, VideoOrder.ORDER)!!.invoke()
        assertEquals(second.id, target)
        assertNull(go(0, -1, VideoOrder.ORDER))
        go(0, -1, VideoOrder.CYCLE)!!.invoke()
        assertEquals(second.id, target)
        go(1, 1, VideoOrder.CYCLE, emptyList())!!.invoke()
        assertEquals("P0", target)
        assertEquals(listOf("播完暂停", "顺序播放", "单个循环", "列表循环", "自动连播"),
            VideoOrder.entries.map { it.label })
        val list = VideoPlaylist(app, 1)
        list.replace(listOf(first, second, first, Entry("content://private", "导入文件")))
        list.mark(second.id, 20)
        assertEquals(listOf(first, second), VideoPlaylist(app, 1).videos)
        assertTrue(VideoPlaylist(app, 1).route()!!.endsWith("&cid=20"))
        assertNull(VideoPlaylist(app, 2).route())
        app.prefs.edit().putBoolean("private", true).apply()
        list.mark(first.id, 19)
        assertTrue(list.route()!!.startsWith(first.id))
        app.prefs.edit().putBoolean("private", false).apply()
        assertTrue(list.route()!!.endsWith("&cid=20"))
    }

    @Test fun settingsApplyToPlaybackAndBlockedNeighborsCannotAdvance() {
        val detail = Detail(first, 3, "", listOf(Part(19, "A")))
        assertNull(videoStep(detail, 0, listOf(first.id, second.id), 1, VideoOrder.CYCLE, {}, {}) { false })
        app.prefs.edit().putFloat("playSpeedDefault", 1.25f).putBoolean("showRelatedVideo", false)
            .putInt("subtitlePreferenceV2", 1).commit()
        click("测试投稿")
        ready()
        see("简体中文")
        rule.onNodeWithText("相关推荐").assertDoesNotExist()
        rule.runOnIdle { assertEquals(1.25f, app.active!!.playbackParameters.speed) }
    }

    @Test fun favoritePlayAllOrderManualCycleAndAutoAdvance() {
        app.library.put(Shelf.FAVORITE, first)
        click("我的")
        click("我的收藏")
        click("播放全部")
        ready()
        click("播放模式 · 顺序播放")
        click("列表循环")
        val start = app.active!!
        click("上一集")
        ready(start)
        assertEquals(20L, VideoPlaylist(app, 0).route()!!.option("cid"))
        val last = app.active!!
        rule.runOnIdle {
            last.seekTo(last.duration - 200)
            last.play()
        }
        ready(last)
        assertEquals(19L, VideoPlaylist(app, 0).route()!!.option("cid"))
        click("播放模式 · 列表循环")
        click("单个循环")
        rule.runOnIdle { assertEquals(Player.REPEAT_MODE_ONE, app.active!!.repeatMode) }
        click("播放模式 · 单个循环")
        click("播完暂停")
        rule.runOnIdle { assertEquals(Player.REPEAT_MODE_OFF, app.active!!.repeatMode) }
    }

    @Test fun addAndOpenFromIntroThenRestoreFromLater() {
        click("测试投稿")
        ready()
        rule.onNodeWithText("加入播放列表").performScrollTo().assertIsDisplayed().performClick()
        see("已在播放列表")
        assertEquals(first.id, VideoPlaylist(app, 0).videos.single().id)
        rule.onNodeWithText("播放列表").performScrollTo().assertIsDisplayed().performClick()
        see("播放列表 (1)")
        click("关闭")
        rule.onNodeWithContentDescription("返回").performClick()
        click("我的")
        click("稍后再看")
        click("播放列表")
        click("继续列表")
        ready()
        assertEquals(first.id, VideoPlaylist(app, 0).videos.single().id)
        see("播放模式 · 顺序播放")
    }
}
