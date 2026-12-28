package com.example.piliplus.nativeapp

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val ROOT_EDGE = """{"edge_id":71,"edges":{"questions":[{"choices":[
    {"id":72,"cid":39,"option":"走左边"},{"id":73,"cid":19,"option":"再选一次"},
    {"id":74,"cid":0,"option":"坏节点"}]},{"choices":[{"id":80,"cid":80,"option":"第二题"}]}]}}"""
private const val LEAF = """{"edge_id":72,"edges":null,"is_leaf":1}"""

class SteinApp : TestApp() {
    val calls = CopyOnWriteArrayList<HttpUrl>()
    val portal = FakePortal()
    override val accounts get() = portal.accounts
    var player: ExoPlayer? = null
    @Volatile var interactive = true
    @Volatile var recommendations = "[]"
    @Volatile var graph = """{"interaction":{"graph_version":3000000001}}"""
    @Volatile var edges: (String?) -> String = { if (it == "72") LEAF else ROOT_EDGE }
    @Volatile var stream: (String?) -> String = { if (it == "39") STREAM.replace("32.mp4","16.mp4") else STREAM }
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this)
        .setClock(androidx.media3.common.util.Clock.DEFAULT).build().also { player = it }
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item)
    override val api = Bili { raw ->
        val url = raw.toHttpUrl()
        calls.add(url)
        val data = when (url.encodedPath) {
            "/x/web-interface/nav" -> return@Bili J2_NAV.toByteArray()
            "/x/web-interface/wbi/index/top/feed/rcmd" -> """{"item":[$VIDEO]}"""
            "/x/web-interface/archive/related" -> recommendations
            "/x/web-interface/wbi/view" -> if (url.queryParameter("bvid") == "BV17x411w7KD")
                VIDEO.replace("BV17x411w7KC", "BV17x411w7KD").replace("测试投稿", "推荐第二项")
            else if (interactive) VIDEO.replaceFirst("{", """{"rights":{"is_stein_gate":1},""") else VIDEO
            "/x/player/wbi/playurl" -> stream(url.queryParameter("cid"))
            "/x/player/wbi/v2" -> graph
            "/x/stein/edgeinfo_v2" -> edges(url.queryParameter("edge_id"))
            else -> "{}"
        }
        """{"code":0,"data":$data}""".toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SteinApp::class, qualifiers = "w411dp-h850dp")
class SteinEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as SteinApp
    private fun shown(label: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        return node.assertIsDisplayed()
    }
    private fun click(label: String) { shown(label).performClick() }
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun ready(cid: Int, old: ExoPlayer? = null, ms: Long = 0): ExoPlayer {
        try {
            shown("480P")
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Player missing for CID $cid. Requests " + app.calls.map { it.encodedPath } +
                "\n" + rule.onRoot().printToString(), e)
        }
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            val p = app.player
            p?.playerError?.let { throw it }
            p !== old && p?.playbackState == Player.STATE_READY
        }
        val source = app.calls.last { it.encodedPath.endsWith("/playurl") }
        assertEquals(cid.toString(), source.queryParameter("cid"))
        val p = app.player!!
        rule.runOnIdle {
            assertEquals(ms, p.currentPosition)
            assertEquals(if (cid == 39) 160 else 320, p.videoFormat!!.width)
        }
        return p
    }
    private fun finish(p: ExoPlayer) {
        rule.runOnIdle { p.seekTo(p.duration - 250); p.play() }
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            p.playerError?.let { throw it }
            p.playbackState == Player.STATE_ENDED || app.player !== p
        }
    }
    private fun edges() = app.calls.filter { it.encodedPath == "/x/stein/edgeinfo_v2" }

    @Test fun activityRecreationRestoresBranchOffsetButGraphEditRestartsRoot() {
        click("测试投稿")
        val root = ready(19)
        finish(root)
        click("走左边")
        val child = ready(39, root)
        watch(child, 1100L)
        // Anchor the offset after pause, independent of elapsed playback between play and pause.
        rule.runOnIdle {
            assertFalse(child.playWhenReady)
            child.seekTo(1700L)
            assertEquals(1700L, child.currentPosition)
        }
        val writes = app.writes
        val history = app.library
        val saved = kotlinx.coroutines.runBlocking {
            writes.async { history.interactive(0, "BV17x411w7KC#0") }.await()
        }
        assertEquals("19|3000000001|1700|19:0,39:72", saved)
        rule.activityRule.scenario.recreate()
        val restored = ready(39, child, 1700L)
        shown("上一节点")
        assertEquals("72", edges().last().queryParameter("edge_id"))
        app.graph = """{"interaction":{"graph_version":3000000002}}"""
        rule.activityRule.scenario.recreate()
        ready(19, restored)
        rule.onNodeWithText("上一节点").assertDoesNotExist()
        assertEquals("3000000002", edges().last().queryParameter("graph_version"))
    }

    @Test fun privatePlaybackLeavesExistingBranchUntouched() {
        val key = "BV17x411w7KC#0"
        val saved = "19|3000000001|1700|19:0,39:72"
        app.library.saveInteractive(0, key, saved)
        app.prefs.edit().putBoolean("private", true).apply()
        click("测试投稿")
        val root = ready(19)
        finish(root)
        click("走左边")
        val leaf = ready(39, root)
        watch(leaf, 2500)
        click("上一节点")
        ready(19, leaf)
        back()
        shown("测试投稿")
        val writes = app.writes
        kotlinx.coroutines.runBlocking { writes.async { Unit }.await() }
        assertEquals(saved, app.library.interactive(0, key))
    }

    @Test fun autoPlayRelatedAtEndOfPartsSkipsSelfAndDoesNotBounceBack() {
        app.interactive = false
        val second = VIDEO.replace("BV17x411w7KC", "BV17x411w7KD")
        app.recommendations = "[$VIDEO,$second]"
        val store = SettingsStore(app.prefs)
        assertTrue(kotlinx.coroutines.runBlocking { store.save(AppSettings.byKey.getValue("autoNext"), true) })
        click("测试投稿")
        val first = ready(19)
        shown("播放模式 · 自动连播")
        finish(first)
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.player !== first && app.player?.isPlaying == true
        }
        val last = app.player!!
        rule.runOnIdle { last.pause() }
        assertEquals("20", app.calls.last { it.encodedPath.endsWith("/playurl") }.queryParameter("cid"))
        assertTrue(app.calls.none { it.encodedPath.endsWith("/related") })
        finish(last)
        shown("推荐第二项")
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.player !== last && app.player?.isPlaying == true
        }
        val next = app.player!!
        rule.runOnIdle { next.pause() }
        assertEquals("BV17x411w7KD", app.calls.last { it.encodedPath.endsWith("/playurl") }.queryParameter("bvid"))
        finish(next)
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.player !== next && app.player?.isPlaying == true
        }
        val end = app.player!!
        finish(end)
        rule.waitUntil(UI_WAIT) { app.calls.count { it.encodedPath.endsWith("/related") } == 2 }
        rule.waitForIdle()
        assertSame(end, app.player)
        assertEquals(4, app.calls.count { it.encodedPath.endsWith("/playurl") })
    }

    @Test fun choicesWaitForEndAndSwitchMediaEvenInFullscreen() {
        click("测试投稿")
        val root = ready(19)
        click("全屏")
        rule.onNodeWithText("走左边").assertDoesNotExist()
        finish(root)
        rule.onNodeWithText("坏节点").assertDoesNotExist()
        rule.onNodeWithText("第二题").assertDoesNotExist()
        click("走左边")
        val leaf = ready(39, root)
        shown("退出全屏")
        assertEquals(listOf(null, "72"), edges().map { it.queryParameter("edge_id") })
        assertTrue(edges().all { it.isHttps && it.host == "api.bilibili.com" &&
            it.queryParameter("bvid") == "BV17x411w7KC" && it.queryParameter("graph_version") == "3000000001" })
        finish(leaf)
        shown("本分支已结束")
        click("重播本段")
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            leaf.isPlaying
        }
        rule.onNodeWithText("本分支已结束").assertDoesNotExist()
        finish(leaf)
        click("从头开始")
        ready(19, leaf)
        rule.onNodeWithText("上一节点").assertDoesNotExist()
        back()
        shown("简介")
        back()
        shown("测试投稿")
    }

    @Test fun sameCidStillChangesNodeAndBackRestoresParent() {
        app.edges = { if (it == "73") LEAF.replace("72","73") else ROOT_EDGE }
        click("测试投稿")
        val root = ready(19)
        click("单集循环")
        finish(root)
        click("再选一次")
        val second = ready(19, root)
        shown("上一节点")
        assertEquals("73", edges().last().queryParameter("edge_id"))
        back()
        val restored = ready(19, second)
        rule.onNodeWithText("上一节点").assertDoesNotExist()
        finish(restored)
        click("走左边")
        val child = ready(39, restored)
        click("上一节点")
        ready(19, child)
    }

    @Test fun invalidGraphAndOptionsCanRetryAndProtectedMediaCannotPlay() {
        app.graph = """{"interaction":{"graph_version":-1}}"""
        click("测试投稿")
        val root = ready(19)
        finish(root)
        shown("互动选项加载失败")
        assertTrue(edges().isEmpty())
        app.graph = """{"interaction":{"graph_version":8}}"""
        app.edges = { ROOT_EDGE.replace("39","0").replace("\"id\":73","\"id\":-1") }
        click("重试互动选项")
        rule.waitUntil(UI_WAIT) { edges().isNotEmpty() }
        shown("互动选项加载失败")
        app.edges = { ROOT_EDGE }
        app.stream = { """{"need_vip":true}""" }
        click("重试互动选项")
        click("走左边")
        shown("服务要求授权或受保护播放，无法公开播放")
        assertSame(root, app.player)
        app.stream = { STREAM }
        back()
        ready(19, root)
    }

    @Test fun partChangeCancelsEdgeInFlight() {
        val waiting = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val release = CountDownLatch(1)
        app.edges = {
            if (waiting.count != 0L) {
                waiting.countDown()
                try { release.await(UI_WAIT, TimeUnit.MILLISECONDS) }
                catch (e: InterruptedException) { cancelled.countDown(); throw e }
                ROOT_EDGE
            } else LEAF
        }
        try {
            click("测试投稿")
            val root = ready(19)
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            click("P2 结尾")
            val second = ready(20, root)
            assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            finish(second)
            shown("本分支已结束")
            rule.onNodeWithText("走左边").assertDoesNotExist()
        } finally { release.countDown() }
    }

    @Test fun pendingEdgeBlocksAutoNextUntilRealLeaf() {
        val release = CountDownLatch(1)
        app.prefs.edit().putBoolean("autoNext", true).apply()
        app.edges = {
            if (it == null) { release.await(UI_WAIT, TimeUnit.MILLISECONDS); ROOT_EDGE } else LEAF
        }
        click("测试投稿")
        val root = ready(19)
        try {
            finish(root)
            shown("正在加载互动选项…")
            assertSame(root, app.player)
        } finally { release.countDown() }
        click("走左边")
        val leaf = ready(39, root)
        finish(leaf)
        ready(20, leaf)
        assertEquals(listOf("19","39","20"), app.calls.filter { it.encodedPath.endsWith("/playurl") }
            .map { it.queryParameter("cid") })
    }

    private fun login(mid: Long = 42, reply: (okhttp3.Request) -> String): Active {
        shown("测试投稿")
        rule.waitUntil(UI_WAIT) { app.accounts.state.value !== Identity.Checking }
        val accounts = app.accounts
        app.portal.onCall = {
            if (it.url.encodedPath == "/x/web-interface/nav") J2_NAV.replace("\"mid\":42", "\"mid\":$mid")
            else reply(it)
        }
        assertTrue(accounts.verify(accounts.ticket(), Session(mid, "synthetic$mid", "mock-csrf$mid")))
        rule.waitForIdle()
        return (accounts.state.value as Identity.Signed).account
    }

    private fun reports() = app.portal.calls.filter { it.url.encodedPath == "/x/click-interface/web/heartbeat" }
    private fun drain() {
        val queue = app.reports
        kotlinx.coroutines.runBlocking { queue.async { Unit }.await() }
    }
    private fun okhttp3.Request.fields(): Map<String, String> {
        val form = body as okhttp3.FormBody
        return (0 until form.size).associate { form.name(it) to form.value(it) }
    }
    private fun watch(p: ExoPlayer, at: Long) {
        rule.runOnIdle { p.seekTo(at) }
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            p.playbackState == Player.STATE_READY
        }
        rule.runOnIdle { p.play(); assertTrue(p.isPlaying); p.pause() }
    }

    @Test fun optInPersistsOnlyNewSignedProgressAndCompletion() {
        app.interactive = false
        val position = java.util.concurrent.atomic.AtomicLong(0)
        val owner = login { req ->
            when (req.url.encodedPath) {
                "/x/player/wbi/v2" -> """{"code":0,"data":{"last_play_cid":20,"last_play_time":${position.get()}}}"""
                "/x/v2/history/shadow" -> """{"code":0,"data":false}"""
                "/x/click-interface/web/heartbeat" -> {
                    position.set(req.fields().getValue("played_time").toLong() * 1000)
                    """{"code":0}"""
                }
                else -> """{"code":0,"data":{}}"""
            }
        }
        click("测试投稿")
        val first = ready(20)
        watch(first, 1200)
        back()
        shown("测试投稿")
        drain()
        assertTrue(reports().isEmpty())
        click("我的")
        shown("同步播放进度")
        rule.onNodeWithTag("reportHistory")
            .performScrollTo().assertIsOff().performClick().assertIsOn()
        assertTrue(owner.reportHistory.value)
        click("首页")
        click("测试投稿")
        val p = ready(20, first)
        watch(p, 2300)
        back()
        click("测试投稿")
        val reopened = ready(20, p, 2000)
        val report = reports().single()
        assertEquals("POST", report.method)
        assertEquals("api.bilibili.com", report.url.host)
        assertEquals(mapOf("cid" to "20", "bvid" to "BV17x411w7KC", "type" to "3",
            "played_time" to "2", "csrf" to "mock-csrf42"), report.fields())
        finish(reopened)
        back()
        shown("测试投稿")
        drain()
        assertEquals("-1", reports().last().fields()["played_time"])
        assertTrue(app.library.list(Shelf.HISTORY).isEmpty())
        assertTrue(edges().isEmpty())
    }

    @Test fun disabledPartResumeAndPrivateModeDoNotLeakGuestOffsets() {
        app.interactive = false
        val guestKey = "BV17x411w7KC#0"
        app.library.put(Shelf.HISTORY, Entry(guestKey, "游客"), 1800)
        assertEquals(1800L, app.library.progress(Shelf.HISTORY, guestKey))
        val owner = login { req ->
            if (req.url.encodedPath == "/x/player/wbi/v2")
                """{"code":0,"data":{"last_play_cid":20,"last_play_time":3200}}"""
            else """{"code":0,"data":false}"""
        }
        app.prefs.edit().putBoolean("continuePlayingPart", false).apply()
        click("测试投稿")
        val first = ready(19)
        back()
        shown("测试投稿")
        app.prefs.edit().putBoolean("private", true).apply()
        owner.setReporting(true)
        click("测试投稿")
        val p = ready(19, first)
        watch(p, 2600)
        back()
        shown("测试投稿")
        drain()
        assertTrue(reports().isEmpty())
        assertEquals(1, app.portal.calls.count { it.url.encodedPath == "/x/player/wbi/v2" })
        assertEquals(1800L, app.library.progress(Shelf.HISTORY, guestKey))
        assertNull(app.library.progress(Shelf.HISTORY, "BV17x411w7KC"))
    }

    @Test fun oldConsentDoesNotReviveWhileWaitingForServerPrivacyCheck() {
        app.interactive = false
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val owner = login { req ->
            if (req.url.encodedPath.endsWith("/shadow")) {
                waiting.countDown()
                release.await(UI_WAIT, TimeUnit.MILLISECONDS)
                """{"code":0,"data":false}"""
            } else """{"code":0,"data":{}}"""
        }
        owner.setReporting(true)
        click("测试投稿")
        val p = ready(19)
        try {
            watch(p, 1300)
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            back()
            shown("测试投稿")
            owner.setReporting(false)
            owner.setReporting(true)
        } finally { release.countDown() }
        drain()
        assertTrue(reports().isEmpty())
        assertTrue(owner.reportHistory.value)
    }

    @Test fun pausedAccountAndFailureBothDisableFurtherWrites() {
        app.interactive = false
        val paused = java.util.concurrent.atomic.AtomicBoolean(true)
        val owner = login { req ->
            when (req.url.encodedPath) {
                "/x/v2/history/shadow" -> """{"code":0,"data":${paused.get()}}"""
                "/x/click-interface/web/heartbeat" -> """{"code":-352}"""
                else -> """{"code":0,"data":{}}"""
            }
        }
        owner.setReporting(true)
        click("测试投稿")
        val p = ready(19)
        watch(p, 1200)
        drain()
        assertFalse(owner.reportHistory.value)
        assertTrue(reports().isEmpty())
        paused.set(false)
        owner.setReporting(true)
        watch(p, 2400)
        drain()
        assertFalse(owner.reportHistory.value)
        watch(p, 3300)
        back()
        shown("测试投稿")
        drain()
        assertEquals("2", reports().single().fields()["played_time"])
    }

    @Test fun loginSwitchAndLogoutReplacePlayerAndDiscardBranch() {
        val owner = login { """{"code":0,"data":false}""" }
        owner.setReporting(true)
        click("测试投稿")
        val first = ready(19)
        finish(first)
        click("走左边")
        val branch = ready(39, first)
        watch(branch, 2100)
        drain()
        assertEquals("39", reports().last().fields()["cid"])
        assertEquals("2", reports().last().fields()["played_time"])
        val count = reports().size
        val accounts = app.accounts
        app.portal.onCall = { req ->
            when (req.url.encodedPath) {
                "/x/web-interface/nav" -> J2_NAV.replace("\"mid\":42", "\"mid\":43")
                "/x/player/wbi/v2" -> """{"code":0,"data":{"last_play_cid":20,"last_play_time":3000}}"""
                else -> """{"code":0,"data":{}}"""
            }
        }
        assertTrue(accounts.verify(accounts.ticket(), Session(43, "synthetic43", "mock-csrf43")))
        val other = ready(20, branch, 3000)
        rule.onNodeWithText("上一节点").assertDoesNotExist()
        assertFalse(owner.reportHistory.value)
        assertFalse((accounts.state.value as Identity.Signed).account.reportHistory.value)
        watch(other, 3500)
        assertTrue(accounts.logout())
        ready(19, other)
        drain()
        assertEquals(count, reports().size)
        assertTrue(app.library.list(Shelf.HISTORY).isEmpty())
    }

    @Test fun leavingBranchCancelsBothSourceAndNewEdge() {
        val waiting = CountDownLatch(2)
        val cancelled = CountDownLatch(2)
        val release = CountDownLatch(1)
        fun block() {
            waiting.countDown()
            try { release.await(UI_WAIT, TimeUnit.MILLISECONDS) }
            catch (e: InterruptedException) { cancelled.countDown(); throw e }
        }
        app.stream = { if (it == "39") block(); STREAM }
        app.edges = { if (it == "72") block(); ROOT_EDGE }
        try {
            click("测试投稿")
            val root = ready(19)
            finish(root)
            click("走左边")
            shown("上一节点")
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            back()
            val restored = ready(19, root)
            assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            finish(restored)
            shown("走左边")
            rule.onNodeWithText("上一节点").assertDoesNotExist()
        } finally { release.countDown() }
    }

    @Test fun mismatchedEdgeNeverOffersAnotherNodesChoices() {
        app.edges = { ROOT_EDGE }
        click("测试投稿")
        val root = ready(19)
        finish(root)
        click("走左边")
        val child = ready(39, root)
        finish(child)
        shown("互动选项加载失败")
        rule.onNodeWithText("走左边").assertDoesNotExist()
        app.edges = { LEAF }
        click("重试互动选项")
        shown("本分支已结束")
        assertEquals(listOf(null, "72", "72"), edges().map { it.queryParameter("edge_id") })
    }

    @Test fun pendingSignedReadCannotReplaceGuestPlaybackAfterLogout() {
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        app.interactive = false
        login { request ->
            if (request.url.encodedPath == "/x/player/wbi/v2") {
                waiting.countDown()
                release.await(UI_WAIT, TimeUnit.MILLISECONDS)
                done.countDown()
                """{"code":0,"data":{"last_play_cid":20,"last_play_time":3100}}"""
            } else """{"code":0,"data":{}}"""
        }
        try {
            click("测试投稿")
            shown("BV17x411w7KC")
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            assertTrue(app.accounts.logout())
            ready(19)
        } finally { release.countDown() }
        assertTrue(done.await(2, TimeUnit.SECONDS))
        rule.waitForIdle()
        assertEquals(listOf("19"), app.calls.filter { it.encodedPath.endsWith("/playurl") }
            .map { it.queryParameter("cid") })
        assertEquals(0L, app.player!!.currentPosition)
    }

    @Test fun nestedChoicesBackAndGuestReopenDoNotUseBranchOffsets() {
        app.edges = { id ->
            when (id) {
                null -> ROOT_EDGE
                "72" -> """{"edge_id":72,"edges":{"questions":[{"choices":[
                    {"id":91,"cid":39,"option":"穿过山洞"}]}]}}"""
                "91" -> """{"edge_id":91,"is_leaf":1}"""
                else -> error("Unexpected edge $id")
            }
        }
        click("测试投稿")
        val root = ready(19)
        finish(root)
        click("走左边")
        val child = ready(39, root)
        rule.onNodeWithText("穿过山洞").assertDoesNotExist()
        finish(child)
        click("穿过山洞")
        val leaf = ready(39, child)
        click("全屏")
        back()
        shown("简介")
        assertSame(leaf, app.player)
        finish(leaf)
        shown("本分支已结束")
        back()
        val parent = ready(39, leaf)
        finish(parent)
        shown("穿过山洞")
        rule.onNodeWithText("走左边").assertDoesNotExist()
        click("重播本段")
        watch(parent, 2700)
        back()
        val restored = ready(19, parent)
        back()
        shown("测试投稿")
        val queue = app.writes
        kotlinx.coroutines.runBlocking { queue.async { Unit }.await() }
        assertEquals(0L, app.library.progress(Shelf.HISTORY, "BV17x411w7KC#0"))
        click("测试投稿")
        ready(19, restored)
        rule.waitUntil(UI_WAIT) { edges().size >= 6 }
        assertEquals(listOf(null, "72", "91", "72", null, null), edges().map { it.queryParameter("edge_id") })
    }
}
