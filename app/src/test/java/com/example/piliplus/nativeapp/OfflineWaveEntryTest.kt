package com.example.piliplus.nativeapp

import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

class WaveApp : TestApp() {
    val fixture: OfflineFixture by lazy {
        OfflineFixture().apply {
            account = { (accounts.state.value as? Identity.Signed)?.account }
            extra = { req ->
                if (req.url.encodedPath.endsWith("seg.so")) offlineBullet else waveApi(req.url.encodedPath)
            }
        }
    }
    override val offline by lazy { fixture.queue() }
    var player: ExoPlayer? = null
    override fun createPlayer() = TestExoPlayerBuilder(this)
        .setClock(androidx.media3.common.util.Clock.DEFAULT).build().also { player = it }

    val portal: FakePortal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { request ->
            val second = request.url.queryParameter("pn") == "2"
            when (val path = request.url.encodedPath) {
                "/x/web-interface/nav" -> FakePortal.profile
                "/login/exit/v2" -> """{"code":0,"data":{}}"""
                "/x/v2/history/toview/web" -> if (!second)
                    """{"code":0,"data":{"count":21,"list":[{"aid":17,"cid":19,"bvid":"BV17x411w7KC","title":"第一部"}]}}"""
                else """{"code":0,"data":{"count":21,"list":[{"aid":18,"bvid":"BV17x411w7KD","title":"第二部"},
                    {"aid":17,"bvid":"BV17x411w7KC","title":"重复"}]}}"""
                "/x/v3/fav/folder/created/list" -> """{"code":0,"data":{"list":[{"id":7,"title":"测试夹","media_count":3}]}}"""
                "/x/v3/fav/resource/list" -> if (!second)
                    """{"code":0,"data":{"has_more":true,"medias":[{"id":18,"bvid":"BV17x411w7KD","title":"第二部"}]}}"""
                else """{"code":0,"data":{"has_more":false,"medias":[{"id":17,"bvid":"BV17x411w7KC","title":"第一部"},
                    {"id":19,"type":2,"attr":9,"title":"已失效"}]}}"""
                "/pugv/app/web/favorite/page" -> """{"code":0,"data":{"items":[{"season_id":99,"title":"课程一"}]}}"""
                "/pugv/view/web/season", "/pgc/view/web/season" -> String(fixture.waveApi(path)!!)
                else -> """{"code":-352}"""
            }
        }
    }
    override val accounts: Accounts get() = portal.accounts
    override val api = Bili { url ->
        when {
            "/season/index" in url -> """{"code":0,"data":{"list":[{"season_id":99,"title":"合成剧集"}]}}"""
            "/pgc/view/web/season" in url -> """{"code":0,"result":$TEST_CATALOG}"""
            "/playurl?" in url -> """{"code":-352}"""
            else -> fixture.api(url)
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WaveApp::class, qualifiers = "w411dp-h850dp")
class OfflineWaveEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as WaveApp
    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun tap(text: String) {
        see(text)
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun sync(order: List<String>) {
        tap("同步播放列表")
        see("已读取 2 页 · 2 个视频")
        assertTrue(VideoPlaylist(app, 42).videos.isEmpty())
        tap("仅替换")
        rule.waitUntil(UI_WAIT) { VideoPlaylist(app, 42).videos.size == 2 }
        assertEquals(order, VideoPlaylist(app, 42).videos.map { it.title })
        assertTrue(VideoPlaylist(app, 0).videos.isEmpty())
        assertTrue(app.portal.calls.all { it.method == "GET" })
    }
    @Test fun laterSyncFromMineDeduplicatesAcrossTwoPages() {
        tap("我的")
        tap("在线稍后再看")
        sync(listOf("第一部", "第二部"))
    }
    @Test fun favoriteSyncUsesFolderOrderAndSkipsExpiredVideos() {
        tap("我的")
        tap("在线收藏")
        tap("测试夹")
        tap("最多播放")
        sync(listOf("第二部", "第一部"))
        assertEquals("view", app.portal.calls.last { it.url.queryParameter("pn") == "2" }.url.queryParameter("order"))
    }
    private fun verifyEpisode(kind: OfflineKind) {
        tap("360P")
        rule.onNodeWithText("P2 不可缓存").assertDoesNotExist()
        tap("加入队列 (1)")
        see("已缓存 (1)")
        val item = app.offline.snapshot.value.items.single()
        assertEquals(OfflineEpisode(kind, 99, 31), item.episode)
        assertTrue(app.fixture.requests.single { it.url.encodedPath == kind.play }.header("Cookie")!!.contains("synthetic"))
        assertTrue(app.fixture.media.single().header("Cookie") == null)
        assertFalse(app.fixture.root.resolve("queue.json").readText().contains("synthetic"))
    }
    @Test fun seasonToAuthorizedEpisodeDownload() {
        app.fixture.wifi = true
        tap("番剧")
        tap("合成剧集")
        tap("缓存剧集")
        verifyEpisode(OfflineKind.SEASON)
    }
    @Test fun favoriteCourseToAuthorizedEpisodeDownload() {
        app.fixture.wifi = true
        tap("我的")
        tap("在线收藏")
        tap("课堂")
        tap("缓存课程")
        verifyEpisode(OfflineKind.COURSE)
    }
    @Test fun nativePlaybackOfLocalSegmentsAndBulletsStopsNetwork() {
        app.fixture.wifi = true
        app.prefs.edit().putBoolean("auto", false).putBoolean("dm", true).apply()
        tap("测试投稿")
        tap("缓存")
        tap("360P")
        tap("缓存弹幕")
        tap("加入队列 (1)")
        tap("已缓存 (1)")
        see("含弹幕")
        app.fixture.online = false
        val calls = app.fixture.requests.size
        tap("播放")
        see("离线播放")
        rule.waitUntil(UI_WAIT) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.player?.playerError?.let { throw it }
            app.player?.playbackState == Player.STATE_READY
        }
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithContentDescription("弹幕 · demo").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("弹幕 · demo").assertIsDisplayed().performClick()
        see("离线弹幕")
        see("demo")
        tap("关闭")
        tap("弹幕")
        rule.onNodeWithContentDescription("弹幕 · demo").assertDoesNotExist()
        rule.runOnIdle { assertEquals("file", app.player!!.currentMediaItem!!.localConfiguration!!.uri.scheme) }
        assertEquals(calls, app.fixture.requests.size)
    }

    @Test fun switchingToGuestCannotReadTheSignedQueue() {
        tap("我的")
        see("在线收藏")
        app.downloads.activity(false)
        val signed = app.downloads.current()
        app.fixture.enqueue(signed)
        rule.waitUntil(UI_WAIT) { signed.snapshot.value.items.size == 1 }
        rule.runOnIdle { assertTrue(app.accounts.logout()) }
        val guest = app.downloads.current()
        assertNotSame(signed, guest)
        kotlinx.coroutines.runBlocking {
            guest.ready()
            assertTrue(guest.snapshot.value.items.isEmpty())
            assertThrows(java.io.IOException::class.java) {
                kotlinx.coroutines.runBlocking { guest.media("BV17x411w7KC-19") }
            }
        }
        assertTrue(signed.snapshot.value.items.single().state == OfflineState.QUEUED)
        assertTrue(app.fixture.requests.isEmpty())
    }

    @Test fun foregroundNotificationPausesAndResumesTheActualQueue() {
        tap("测试投稿")
        tap("缓存")
        tap("360P")
        tap("加入队列 (1)")
        see("等待 Wi-Fi")
        val manager = app.getSystemService(NotificationManager::class.java)!!
        val notifications = shadowOf(manager)
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        notifications.setNotificationsEnabled(true)
        val controller = Robolectric.buildService(OfflineService::class.java).create()
        val service = controller.get()
        val start = shadowOf(app).nextStartedService
        assertEquals(OfflineService::class.java.name, start.component!!.className)
        service.onStartCommand(start, 0, 1)
        fun action(name: String): Intent {
            fun controls() = notifications.allNotifications.flatMap { it.actions.orEmpty().toList() }
            rule.waitUntil(UI_WAIT) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                controls().any { it.title.toString() == name }
            }
            return shadowOf(controls().first { it.title.toString() == name }.actionIntent).savedIntent
        }
        service.onStartCommand(action("全部暂停"), 0, 2)
        see("已暂停")
        service.onStartCommand(action("全部继续"), 0, 3)
        see("等待 Wi-Fi")
        service.onTimeout(3, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        see("已暂停")
        controller.destroy()
    }
}
