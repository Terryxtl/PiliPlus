package com.example.piliplus.nativeapp

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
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

private const val BV = "BV17x411w7KC"
private const val LINK = "http://www.bilibili.com/video/av170001"
private const val SHORT = "https://b23.tv/Ab31"

private fun view(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)

class IncomingApp : TestApp() {
    val requests = CopyOnWriteArrayList<HttpUrl>()
    val redirects = CopyOnWriteArrayList<Request>()
    @Volatile var redirect: (Call) -> String = { "$LINK?p=2&t=2.5" }
    override val linkClient = shortLinkClient.newBuilder().addInterceptor { chain ->
        redirects.add(chain.request())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("fixture")
            .header("Location", redirect(chain.call())).body("".toResponseBody()).build()
    }.build()
    @Volatile var history = """{"last_play_cid":20,"last_play_time":3200}"""
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { req ->
            val path = req.url.encodedPath
            when (path) {
                "/x/web-interface/nav" -> J2_NAV
                "/x/v3/fav/folder/created/list" -> success("""{"list":[{"id":7,"title":"默认夹","media_count":1}]}""")
                "/x/v3/fav/resource/list" -> success("""{"info":{"id":7,"mid":42,"title":"默认夹"},"medias":[{"id":170001,"type":2,"title":"仅编号收藏"}]}""")
                "/x/v2/history/toview/web" -> success("""{"count":1,"list":[{"aid":170001,"title":"仅编号稍后"}]}""")
                "/x/web-interface/history/cursor" -> success("""{"list":[{"history":{"business":"archive","oid":170001,"page":2},"progress":2,"title":"仅编号历史"}]}""")
                "/x/v2/history/shadow" -> success("false")
                "/x/player/wbi/v2" -> success(history)
                "/x/polymer/web-dynamic/v1/detail" -> success("""{"item":{"id_str":"81","type":"DYNAMIC_TYPE_WORD",
                    "basic":{"comment_id_str":"81","comment_type":17},
                    "modules":{"module_dynamic":{"desc":{"text":"合成动态正文"}}}}}""")
                "/x/v2/reply/reply" -> {
                    val row = if (req.url.queryParameter("pn") == "1") """{"rpid":8,"content":{"message":"第一页"}}"""
                        else """{"rpid":9,"content":{"message":"定位的回复"}}"""
                    success("""{"root":{"rpid":7,"content":{"message":"根评论"}},"replies":[$row],"page":{"size":1,"count":2}}""")
                }
                else -> success("{}")
            }
        }
    }
    override val accounts get() = portal.accounts
    private fun success(data: String) = """{"code":0,"data":$data}"""
    var player: ExoPlayer? = null
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
    }
    override fun createPlayer(): ExoPlayer {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Player created off the main thread" }
        return TestExoPlayerBuilder(this).setClock(androidx.media3.common.util.Clock.DEFAULT)
            .build().also { player = it }
    }
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item)
    override val api = Bili { raw ->
        val url = raw.toHttpUrl()
        requests.add(url)
        when (url.encodedPath) {
            "/x/web-interface/nav" -> J2_NAV
            "/x/web-interface/wbi/index/top/feed/rcmd" -> success("""{"item":[$VIDEO]}""")
            "/x/web-interface/wbi/view" -> success(VIDEO.replace("\"aid\":17,", "\"aid\":170001,"))
            "/x/player/wbi/playurl" -> success(STREAM)
            "/x/web-interface/card" -> success("""{"card":{"name":"合成空间"}}""")
            "/x/article/view" -> success("""{"id":42,"title":"专栏详情","content":"文章内容"}""")
            else -> success("{}")
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = IncomingApp::class, qualifiers = "w411dp-h850dp")
class IncomingVideoTest {
    // Resume effects on the Compose test scheduler after IO, never inline on an IO worker.
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = rule.activity.application as IncomingApp

    private fun send(url: String) = rule.runOnIdle {
        InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity, view(url))
    }
    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    private fun assertReplyLocated() {
        // LazyColumn may precompose the anchor before its automatic scroll is laid out.
        // Observe the viewport without scrolling it on behalf of the app.
        val previous = rule.mainClock.autoAdvance
        rule.mainClock.autoAdvance = false
        try {
            rule.waitUntil(UI_WAIT) {
                rule.mainClock.advanceTimeByFrame()
                rule.onAllNodesWithText("定位的回复").fetchSemanticsNodes().isNotEmpty() &&
                    rule.onNodeWithText("定位的回复").isDisplayed()
            }
            rule.onNodeWithText("定位的回复").assertIsDisplayed()
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Reply never became visible.\n" + rule.onRoot().printToString(), e)
        } finally {
            rule.mainClock.autoAdvance = previous
        }
    }
    private fun click(text: String) {
        val item = shown(text)
        if (!item.isDisplayed()) item.performScrollTo()
        item.assertIsDisplayed().performClick()
    }
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun playing(cid: Long, ms: Long) {
        try {
            shown("480P")
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Missing player for cid=$cid at $ms ms. Requests " +
                app.requests.map { it.encodedPath } + "\n" + rule.onRoot().printToString(), e)
        }
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.player?.playerError?.let { throw it }
            app.player?.playbackState == Player.STATE_READY
        }
        val stream = app.requests.last { it.encodedPath.endsWith("/playurl") }
        assertEquals(BV, stream.queryParameter("bvid"))
        assertEquals(cid.toString(), stream.queryParameter("cid"))
        rule.runOnIdle { assertEquals(ms, app.player!!.currentPosition) }
    }
    private fun resumeRequests() = app.portal.calls.filter { it.url.encodedPath == "/x/player/wbi/v2" }

    @Test fun onlineShelvesOpenAVOnlyAndRestoreSource() {
        click("我的")
        click("在线收藏")
        click("默认夹")
        click("仅编号收藏")
        playing(20, 3200)
        back()
        shown("仅编号收藏")
        back()
        shown("默认夹")
        back()
        click("在线稍后再看")
        click("仅编号稍后")
        playing(20, 3200)
        back()
        shown("仅编号稍后")
        back()
        click("在线历史")
        click("仅编号历史")
        playing(20, 2000)
        back()
        shown("仅编号历史")
        assertEquals(2, resumeRequests().size)
        assertTrue(resumeRequests().all { it.url.queryParameter("w_rid") != null && it.method == "GET" })
    }

    @Test fun historyOwnerAndCidMustMatchBeforeApplyingAnOffset() {
        shown("测试投稿")
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        val active = (app.accounts.state.value as Identity.Signed).account
        val detail = Detail(Entry(BV, "视频"), 170001, "", listOf(Part(19, "一"), Part(20, "二")))
        val route = "$BV#1@2000?cid=20"
        assertEquals(VideoStart(1, 2000), app.videoStart(detail, "$route&historyMid=42", active))
        assertEquals(VideoStart(0, 0), app.videoStart(detail, "$route&historyMid=43", active))
        assertEquals(VideoStart(0, 0), app.videoStart(detail, route, active))
        assertEquals(VideoStart(1, 0), app.videoStart(detail, "$BV#1@2000?cid=99&historyMid=42", active))
        app.prefs.edit().putBoolean("private", true).apply()
        assertEquals(VideoStart(1, 0), app.videoStart(detail, "$route&historyMid=42", active))
        assertTrue(resumeRequests().isEmpty())
    }

    @Test fun returningToOnlineHistoryAfterLogoutDropsAccountPartAndOffset() {
        click("我的")
        click("在线历史")
        click("仅编号历史")
        playing(20, 2000)
        send("bilibili://article/42")
        shown("专栏详情")
        assertTrue(app.accounts.logout())
        assertTrue(app.accounts.state.value is Identity.Guest)
        back()
        playing(19, 0)
        assertTrue(resumeRequests().isEmpty())
    }

    @Test fun warmSpaceDynamicAndArticleLinksUseNativePagesAndKeepBackStack() {
        shown("测试投稿")
        send("https://space.bilibili.com/42")
        shown("合成空间")
        send("bilibili://following/detail/81?comment_root_id=7&comment_secondary_id=9")
        assertReplyLocated()
        back()
        click("正文")
        shown("合成动态正文")
        send("https://www.bilibili.com/read/cv42?comment_root_id=7&comment_secondary_id=9")
        assertReplyLocated()
        val requests = app.portal.calls.filter { it.url.encodedPath.endsWith("/reply/reply") }
        assertEquals(listOf("81", "81", "42", "42"), requests.map { it.url.queryParameter("oid") })
        assertEquals(listOf("17", "17", "12", "12"), requests.map { it.url.queryParameter("type") })
        back()
        back()
        shown("合成动态正文")
        back()
        shown("合成空间")
        back()
        shown("测试投稿")
    }

    @Test fun shortLinkStopsAtThreeAnonymousRequests() {
        shown("测试投稿")
        // The interceptor runs on OkHttp's worker. It must not query ActivityScenario.
        val redirects = app.redirects
        app.redirect = { "/next" + redirects.size }
        send(SHORT)
        shown("短链接跳转次数过多")
        assertEquals(listOf("/Ab31", "/next1", "/next2"), app.redirects.map { it.url.encodedPath })
        assertTrue(app.redirects.all {
            it.url.host == "b23.tv" && it.url.isHttps && it.method == "HEAD" &&
                it.header("Cookie") == null && it.header("Authorization") == null
        })
        back()
        shown("测试投稿")
    }

    @Test fun manualProgressAndCidBeatResumeEvenAtZero() {
        shown("测试投稿")
        send("bilibili://video/170001?cid=20&dm_progress=5300&t=7")
        playing(20, 2300)
        back()
        shown("测试投稿")
        send("$LINK?p=1&start_progress=0&dm_progress=5300")
        playing(19, 0)
        back()
        shown("测试投稿")
        app.prefs.edit().putBoolean("private", true).apply()
        send("$LINK?t=1.25")
        playing(19, 1250)
        assertTrue(resumeRequests().isEmpty())
    }

    @Test fun signedHistoryCannotOverridePartOrResumeUnknownCid() {
        shown("测试投稿")
        send("$LINK?p=1")
        playing(19, 0)
        back()
        shown("测试投稿")
        app.history = """{"last_play_cid":999,"last_play_time":3000}"""
        click("测试投稿")
        playing(19, 0)
        back()
        shown("测试投稿")
        app.prefs.edit().putBoolean("resume", false).apply()
        click("测试投稿")
        playing(19, 0)
        assertEquals(2, resumeRequests().size)
    }

    @Test fun warmLinkLocatesSecondPageReplyThenBackThroughThreadAndArticle() {
        shown("测试投稿")
        send("http://m.bilibili.com/read/cv42")
        shown("专栏详情")
        send("$LINK?comment_root_id=7&comment_secondary_id=9")
        assertReplyLocated()
        shown("评论").assertIsSelected()
        val requests = app.portal.calls.filter { it.url.encodedPath.endsWith("/reply/reply") }
        assertEquals(listOf("1", "2"), requests.map { it.url.queryParameter("pn") })
        assertTrue(requests.all { it.url.queryParameter("root") == "7" && it.url.queryParameter("oid") == "170001" })
        back()
        rule.onNodeWithContentDescription("返回评论列表").assertDoesNotExist()
        shown("评论").assertIsSelected()
        back()
        shown("专栏详情")
        back()
        shown("测试投稿")
    }

    @Test fun shortRedirectReplacesResolverAndRefusesOffsiteOrCyclicTargets() {
        shown("测试投稿")
        send(SHORT)
        playing(20, 2500)
        assertEquals("HEAD", app.redirects.single().method)
        assertNull(app.redirects.single().header("Cookie"))
        back()
        shown("测试投稿")
        app.redirect = { "https://www.bilibili.com.evil.invalid/video/av170001" }
        send(SHORT)
        shown("不支持的短链接目标")
        app.redirect = { SHORT }
        click("重试")
        shown("无效的短链接")
        back()
        shown("测试投稿")
        assertEquals(listOf(SHORT, SHORT, SHORT), app.redirects.map { it.url.toString() })
    }

    @Test fun backAndNewIntentCancelOutstandingRedirect() {
        shown("测试投稿")
        for (replace in listOf(false, true)) {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val done = CountDownLatch(1)
            lateinit var pending: Call
            app.redirect = {
                pending = it
                started.countDown()
                release.await(UI_WAIT, TimeUnit.MILLISECONDS)
                done.countDown()
                LINK
            }
            send(SHORT)
            try {
                shown("解析短链接")
                assertTrue(started.await(2, TimeUnit.SECONDS))
                if (replace) send("bilibili://article/42") else back()
                shown(if (replace) "专栏详情" else "测试投稿")
                rule.waitUntil(UI_WAIT) { pending.isCanceled() }
            } finally { release.countDown() }
            assertTrue(done.await(2, TimeUnit.SECONDS))
            if (replace) back()
            shown("测试投稿")
            rule.onNodeWithText(BV).assertDoesNotExist()
        }
    }

    @Test fun savedManualPartBelongsToTheRestoredAccountOnly() {
        shown("测试投稿")
        send("$LINK?p=1")
        playing(19, 0)
        click("P2 结尾")
        playing(20, 0)
        send("bilibili://article/42")
        shown("专栏详情")
        back()
        playing(20, 0)
        send("bilibili://article/42")
        shown("专栏详情")
        assertTrue(app.accounts.logout())
        assertTrue(app.accounts.state.value is Identity.Guest)
        back()
        playing(19, 0)
        assertEquals(listOf("19", "20", "20", "19"),
            app.requests.filter { it.encodedPath.endsWith("/playurl") }.map { it.queryParameter("cid") })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = IncomingApp::class, qualifiers = "w411dp-h850dp")
class IncomingColdTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun browsableColdLaunchRecreateAndBackDoNotReplayLink() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as IncomingApp
        for (url in listOf(LINK, SHORT, "bilibili://video/170001", "https://space.bilibili.com/42",
            "https://t.bilibili.com/123", "http://m.bilibili.com/read/cv42")) {
            val handlers = app.packageManager.queryIntentActivities(view(url), 0)
            assertTrue(url, handlers.any { it.activityInfo.name == MainActivity::class.java.name })
        }
        val intent = view("$LINK?p=2&t=1.5").setClass(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("480P").fetchSemanticsNodes().isNotEmpty() }
            assertEquals("20", app.requests.last { it.encodedPath.endsWith("/playurl") }.queryParameter("cid"))
            assertFalse(app.requests.any { it.encodedPath.endsWith("/rcmd") })
            activity.recreate()
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("480P").fetchSemanticsNodes().isNotEmpty() }
            activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("搜索视频、番剧、用户").fetchSemanticsNodes().isNotEmpty() }
            activity.recreate()
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("搜索视频、番剧、用户").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(BV).assertDoesNotExist()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IncomingParseTest {
    @Test fun strictIdsAndHosts() {
        for (bad in listOf("av0", "av-1", "av1.2", "av2251799813685248", "av99999999999999999999",
            "BV1000000000", "BVxxxxxxxxxx", BV + "X", "av170001/more", "av170001%2F")) {
            assertNull(bad, incomingRoute("https://www.bilibili.com/video/$bad"))
            assertNull(bad, incomingRoute("bilibili://video/$bad"))
        }
        for (url in listOf("content://video/170001", "settings", "bilibili://video/0", "bilibili://u@video/170001",
            "https://www.bilibili.com:444/video/av1", "http://b23.tv.evil.invalid/abc", "http://b23.tv@evil.invalid/abc",
            "https://b23.tv/../../api", "bilibili://space/-1", "https://www.bilibili.com/video/BV1")) {
            assertNull(url, incomingRoute(url))
        }
        assertEquals(BV, videoRoute("av170001"))
        assertNull(searchJumpRoute("BV1000000000"))
        assertEquals("$BV?cid=20", parseLater(JSONObject("""{"list":[{"aid":170001,"cid":20}]}"""), 1).items.single().entry.id)
        assertEquals("$BV#0@2000?cid=20", parseHistoryRecord(JSONObject(
            """{"history":{"business":"archive","oid":170001,"cid":20},"progress":2}"""))?.route)
        assertEquals(dynamicAvToBv((1L shl 51) - 1), videoRoute("av2251799813685247"))
        assertNull(parseFavMedia(JSONObject("""{"id":1.2,"type":2}""")))
        assertNull(parseFavMedia(JSONObject("""{"id":2251799813685248,"type":2}"""))?.route)
        assertTrue(parseLater(JSONObject("""{"list":[{"aid":1.2},{"aid":-5}]}"""), 1).items.isEmpty())
        assertNull(parseHistoryRecord(JSONObject("""{"history":{"business":"archive","oid":1.5}}""")))
        assertEquals("$BV#1@2000", parseHistoryRecord(JSONObject(
            """{"history":{"business":"archive","oid":170001,"page":2},"progress":2}"""))?.route)
    }

    @Test fun malformedPathsNeverSelectAnotherContentId() {
        for (url in listOf("https://www.bilibili.com/read/cv42bogus",
            "https://www.bilibili.com/read/cv12345678901234567890123",
            "https://www.bilibili.com/bangumi/play/ep42bogus",
            "bilibili://space/-1/42", "bilibili://article/1.5/42",
            "https://b23.tv:/abc", "https://b23.tv/%2F%2Fevil.invalid")) {
            assertNull(url, incomingRoute(url))
        }
    }

    @Test fun supportedPagesAndBoundedSeek() {
        val links = mapOf(
            "$LINK?p=1&start_progress=0&dm_progress=5300" to "$BV#0?seek=0",
            "$LINK?p=3&t=1.2345" to "$BV#2?seek=1234",
            "$LINK?t=9&dm_progress=2999" to "$BV?seek=0",
            "$LINK?dm_progress=7500&t=8&start_progress=90" to "$BV?seek=90",
            "$LINK?start_progress=-2" to BV, "$LINK?t=NaN" to BV, "$LINK?t=1e9999" to BV,
            "$LINK?p=2147483648&dm_progress=-9223372036854775808" to BV,
            "$LINK?comment_root_id=-3&comment_secondary_id=8" to BV,
            "bilibili://comment/detail/1/170001/8?anchor=9" to "$BV?root=8&reply=9",
            "http://www.bilibili.com/h5/comment/sub?pageType=1&oid=170001&root=8" to "$BV?root=8",
            "bilibili://space/42" to "user:42", "http://space.bilibili.com/42" to "user:42",
            "bilibili://following/detail/81?comment_root_id=7" to "dynamic:81?root=7",
            "http://t.bilibili.com/82" to "dynamic:82", "http://m.bilibili.com/read/cv42" to "article:42",
            "https://www.bilibili.com/bangumi/play/ep42?start_progress=6" to "ep:42?seek=6",
            "bilibili://pgc/season/ep/42?t=3" to "ep:42?seek=3000",
            "http://b23.tv/Ab31" to "short:$SHORT")
        links.forEach { (url, expected) -> assertEquals(url, expected, incomingRoute(url)) }
    }
}
