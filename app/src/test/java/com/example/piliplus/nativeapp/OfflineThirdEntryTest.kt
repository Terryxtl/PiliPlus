package com.example.piliplus.nativeapp

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WaveApp::class, qualifiers = "w411dp-h850dp")
class OfflineThirdEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as WaveApp
    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onAllNodes(isRoot()).printToString(), e) }
    }
    private fun tap(text: String) {
        see(text)
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    @Test fun favoriteCourseRowOpensNativeCatalogueAndCachesOnlyAnAuthorizedLesson() {
        app.fixture.wifi = true
        tap("我的")
        tap("在线收藏")
        tap("课堂")
        see("课程一")
        tap("离线选课")
        see("课程详情")
        see("P1 首集")
        rule.onNodeWithText("P2 不可缓存").assertDoesNotExist()
        tap("缓存此课")
        tap("360P")
        tap("加入队列 (1)")
        see("已缓存 (1)")
        assertEquals(31L, app.offline.snapshot.value.items.single().episode!!.id)
        assertTrue(app.portal.calls.all { it.method == "GET" })
    }

    @Test fun incomingDeniedLessonNeverFallsBackToAnotherEpisode() {
        see("测试投稿")
        rule.runOnIdle {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity,
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.bilibili.com/cheese/play/ep32?offline=1")))
        }
        see("服务未明确授权此课时离线缓存")
        rule.onNodeWithText("缓存课程").assertDoesNotExist()
        assertTrue(app.fixture.media.isEmpty())
        assertEquals("32", app.portal.calls.last { it.url.encodedPath.endsWith("/season") }.url.queryParameter("ep_id"))
    }

    @Test fun appendCheckedCloudRowsWithoutReplacingLocalQueueOrWritingToService() {
        VideoPlaylist(app, 42).replace(listOf(Entry("BV17x411w7KE", "原条目")))
        tap("我的")
        tap("在线稍后再看")
        tap("同步播放列表")
        see("已读取 2 页 · 2 个视频")
        tap("选择视频")
        rule.onAllNodesWithText("第二部").onLast().performClick()
        tap("追加去重")
        rule.waitUntil(UI_WAIT) { VideoPlaylist(app, 42).videos.size == 2 }
        assertEquals(listOf("原条目", "第一部"), VideoPlaylist(app, 42).videos.map { it.title })
        assertTrue(app.portal.calls.all { it.method == "GET" })
        assertTrue(VideoPlaylist(app, 0).videos.isEmpty())
    }

    @Test fun chapterSeekDualSubtitlesAndAdjustmentsNeedNoNetwork() {
        app.fixture.wifi = true
        app.prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
        app.fixture.extra = {
            when (it.url.encodedPath) {
                "/x/player/wbi/v2" -> """{"code":0,"data":{"cid":19,"view_points":[
                    {"type":2,"from":2,"to":3,"content":"合成章节","imgUrl":"https://i0.hdslb.com/ignored"}],
                    "subtitle":{"subtitles":[{"lan_doc":"简体中文","subtitle_url":"//i0.hdslb.com/caption?token=z"},
                    {"lan_doc":"英语","subtitle_url":"//i0.hdslb.com/second"}]}}}""".toByteArray()
                "/second" -> """{"body":[{"from":1,"to":4,"content":"Synthetic"}]}""".toByteArray()
                else -> null
            }
        }
        tap("测试投稿")
        tap("缓存")
        tap("360P")
        tap("缓存字幕")
        tap("缓存章节")
        tap("加入队列 (1)")
        tap("已缓存 (1)")
        app.fixture.online = false
        val calls = app.fixture.requests.size
        tap("播放")
        see("离线播放")
        see("离线章节")
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.player?.playerError?.let { throw it }
            app.player?.playbackState == Player.STATE_READY
        }
        tap("离线章节")
        tap("0:02 · 合成章节")
        rule.runOnIdle { assertEquals(2000L, app.player!!.currentPosition) }
        tap("离线字幕")
        tap("简体中文")
        tap("选择副字幕")
        tap("英语")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("Synthetic", substring = true).fetchSemanticsNodes().isNotEmpty() }
        tap("调整字幕")
        tap("放大")
        see("18 sp")
        tap("提前")
        see("-250 ms")
        tap("完成")
        assertFalse(app.fixture.root.resolve("queue.json").readText().contains("hdslb"))
        assertEquals(calls, app.fixture.requests.size)
    }

    @Test fun localEditorMovesFiltersAndClearsAfterConfirmation() {
        val first = Entry("BV17x411w7KC", "首条")
        val second = Entry("BV17x411w7KD", "末条")
        VideoPlaylist(app, 42).replace(listOf(first, second))
        tap("我的")
        tap("稍后再看")
        tap("播放列表")
        tap("编辑")
        see("搜索标题或 BV 号")
        rule.onNode(hasSetTextAction() and hasText("搜索标题或 BV 号")).performTextInput("末条")
        see("2. 末条")
        rule.onNodeWithText("1. 首条").assertDoesNotExist()
        rule.onNodeWithText("置顶").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        rule.runOnIdle { assertEquals(listOf(second, first), VideoPlaylist(app, 42).videos) }
        see("1. 末条")
        assertEquals(listOf(second, first), VideoPlaylist(app, 42).videos)
        rule.onNodeWithText("清空列表").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        assertEquals(2, VideoPlaylist(app, 42).videos.size)
        tap("确认清空")
        see("播放列表 (0)")
        assertTrue(VideoPlaylist(app, 42).videos.isEmpty())
    }

    @Test fun stickyRecreationRequiresThePersistedOwner() {
        tap("我的")
        see("在线稍后再看")
        val prefs = app.getSharedPreferences("offline-service", android.content.Context.MODE_PRIVATE)
        prefs.edit().putLong("owner", 51).commit()
        val controller = org.robolectric.Robolectric.buildService(OfflineService::class.java).create()
        val service = controller.get()
        service.onStartCommand(null, 0, 11)
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(service).isStoppedBySelf
        }
        assertEquals(11, shadowOf(service).stopSelfId)
        assertEquals(51L, prefs.getLong("owner", -1))
        controller.destroy()
        assertTrue(app.fixture.requests.isEmpty())
    }

    @Test
    @Config(application = OfflineCollectionApp::class)
    fun selectDifferentUploadInCollectionAndEnqueueItsOwnPart() {
        val guest = rule.activity.application as OfflineCollectionApp
        tap("测试投稿")
        tap("缓存合集")
        tap("2. 第二投稿")
        tap("360P")
        tap("加入队列 (1)")
        see("等待 Wi-Fi")
        val task = guest.offline.snapshot.value.items.single()
        assertEquals("BV17x411w7KD", task.bvid)
        assertEquals(20L, task.cid)
        assertEquals(2, task.page)
        assertTrue(guest.fixture.requests.isEmpty())
    }
}

class OfflineCollectionApp : TestApp() {
    val fixture by lazy { OfflineFixture() }
    override val offline by lazy { fixture.queue() }
    override val api = Bili { url ->
        when {
            "/playurl?" in url -> """{"code":-352}"""
            "/view?" in url -> {
                val detail = fixture.detail
                if ("BV17x411w7KD" in url) detail.put("bvid", "BV17x411w7KD").put("aid", 18)
                else detail.put("ugc_season", org.json.JSONObject("""{"id":77,"title":"测试合集",
                    "sections":[{"id":88,"episodes":[
                    {"bvid":"BV17x411w7KC","cid":19,"aid":17,"title":"第一投稿"},
                    {"bvid":"BV17x411w7KD","cid":20,"aid":18,"title":"第二投稿"}]}]}"""))
                """{"code":0,"data":$detail}"""
            }
            else -> fixture.api(url)
        }.toByteArray()
    }
}
