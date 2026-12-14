package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class VideoExtrasTest {
    @Test fun viewPointsNeedChapterTypeAndSortByStart() {
        val data = JSONObject("""{"view_points":[
            {"type":2,"from":95,"to":200,"content":" 第二章 ","imgUrl":"//i0.hdslb.com/b.jpg"},
            {"type":2,"from":0,"to":95,"content":"开头","imgUrl":"http://i0.hdslb.com/a.jpg"},
            {"type":2,"to":5,"content":"无起点"}]}""")
        val points = parseViewPoints(data)
        assertEquals(listOf(0L, 95L), points.map { it.from })
        assertEquals("第二章", points[1].title)
        assertEquals("https://i0.hdslb.com/a.jpg", points[0].image)
        assertTrue(parseViewPoints(JSONObject("""{"view_points":[{"type":1,"from":0,"to":3,"content":"x"}]}""")).isEmpty())
        assertTrue(parseViewPoints(JSONObject("{}")).isEmpty())
        assertEquals("1:35", clock(95))
        assertEquals("1:00:05", clock(3605))
    }

    @Test fun aiSummaryReadyPendingAndNone() {
        val ready = parseAiSummary(JSONObject("""{"code":0,"data":{"code":0,"model_result":{"result_type":2,
            "summary":"摘要","outline":[{"title":"要点","timestamp":3,"part_outline":[
            {"timestamp":4,"content":"细节"},{"timestamp":5,"content":""}]}]}}}"""))
        assertEquals(AiSummary.Ready("摘要", listOf(AiSection("要点", 3, listOf(AiPart(4, "细节"))))), ready)
        assertEquals(AiSummary.Pending, parseAiSummary(JSONObject("""{"code":0,"data":{"code":1}}""")))
        assertEquals(AiSummary.None, parseAiSummary(JSONObject("""{"code":0,"data":{"code":-1}}""")))
        assertEquals(AiSummary.None, parseAiSummary(JSONObject("""{"code":0,"data":{"code":0,"model_result":{"result_type":0,"summary":""}}}""")))
        assertEquals(AiSummary.None, parseAiSummary(JSONObject("""{"code":0}""")))
    }

    @Test fun sponsorBlockRequestAndSegments() {
        assertEquals("https://www.bsbsb.top/api/skipSegments?videoID=BV17x411w7KC&cid=19", sponsorBlockUrl("BV17x411w7KC", 19))
        assertThrows(IllegalArgumentException::class.java) { sponsorBlockUrl("BV1&x=1", 19) }
        val segments = parseSkipSegments("""[
            {"cid":"19","category":"outro","actionType":"skip","segment":[120.5,130],"UUID":"b"},
            {"cid":"19","category":"sponsor","actionType":"skip","segment":[10,20.25],"UUID":"a"},
            {"category":"unknown","segment":[1,2],"UUID":"c"},
            {"category":"intro","segment":[5,4],"UUID":"d"},
            {"category":"poi_highlight","actionType":"poi","segment":[30,30],"UUID":"e"}]""")
        assertEquals(listOf("a", "e", "b"), segments.map { it.uuid })
        assertEquals(SkipSegment(SegmentCategory.SPONSOR, 10000, 20250, "a"), segments[0])
        assertEquals(120500L, segments[2].start)
        assertFalse(segments[1].skippable)
    }

    @Test fun skipFiresOnceNearTheStartAndPromptsInside() {
        val sponsor = SkipSegment(SegmentCategory.SPONSOR, 10000, 20000, "a")
        val intro = SkipSegment(SegmentCategory.INTRO, 0, 5000, "i")
        val point = SkipSegment(SegmentCategory.POI_HIGHLIGHT, 30000, 30000, "p")
        val list = listOf(intro, sponsor, point)
        val actions = mapOf(SegmentCategory.SPONSOR to SkipAction.SKIP, SegmentCategory.INTRO to SkipAction.PROMPT)
        val action: (SegmentCategory) -> SkipAction = { actions[it] ?: SkipAction.SKIP }
        assertNull(dueSkip(list, action, 9000, emptySet()))
        assertEquals(sponsor, dueSkip(list, action, 9800, emptySet()))
        assertEquals(sponsor, dueSkip(list, action, 11000, emptySet()))
        // Seeking into the middle leaves it alone, except on the first check after loading.
        assertNull(dueSkip(list, action, 15000, emptySet()))
        assertEquals(sponsor, dueSkip(list, action, 15000, emptySet(), anywhere = true))
        assertNull(dueSkip(list, action, 10500, setOf("a")))
        assertNull(dueSkip(list, action, 20000, emptySet()))
        // 提示 segments never skip by themselves; zero-length marks never do anything.
        assertNull(dueSkip(list, action, 100, emptySet()))
        assertNull(dueSkip(list, action, 30000, emptySet(), anywhere = true))
        assertEquals(intro, promptAt(list, action, 100))
        assertNull(promptAt(list, action, 5000))
        assertNull(promptAt(list, action, 30000))
        assertNull(dueSkip(list, { SkipAction.OFF }, 10000, emptySet()))
    }

    @Test fun settingsDefaultOffAndPerCategory() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as PiliApp
        val store = app.sponsorBlock
        assertFalse(store.enabled)
        assertTrue(store.actions().values.all { it == SkipAction.SKIP })
        store.setAction(SegmentCategory.OUTRO, SkipAction.OFF)
        store.setEnabled(true)
        assertTrue(app.sponsorBlock.enabled)
        assertEquals(SkipAction.OFF, app.sponsorBlock.action(SegmentCategory.OUTRO))
        assertEquals(11, SegmentCategory.entries.size)
    }
}

/** Records every request sent through the shared media client; answers SponsorBlock lookups. */
open class ExtrasApp : TestApp() {
    var active: ExoPlayer? = null
    val calls = CopyOnWriteArrayList<String>()
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this).setClock(androidx.media3.common.util.Clock.DEFAULT).build().also { active = it }
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item)
    override val mediaClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        calls.add(request.url.toString())
        val body = """[{"cid":"19","category":"sponsor","actionType":"skip","segment":[0,2],"UUID":"u1"}]"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
            .message("fixture").body(body.toResponseBody()).build()
    }.build()
    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/playurl?" in url -> """{"code":0,"data":$STREAM}"""
            "/player/wbi/v2?" in url -> """{"code":0,"data":{"view_points":[
                {"type":2,"from":0,"to":1,"content":"开头"},{"type":2,"from":1,"to":3,"content":"第二章"}]}}"""
            "/conclusion/get?" in url -> """{"code":0,"data":{"code":0,"model_result":{"result_type":2,"summary":"这是摘要",
                "outline":[{"title":"要点一","timestamp":0,"part_outline":[{"timestamp":2,"content":"细节"}]}]}}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

class SponsorApp : ExtrasApp() {
    override fun onCreate() {
        super.onCreate()
        sponsorBlock.setEnabled(true)
        sponsorBlock.setAction(SegmentCategory.SPONSOR, SkipAction.PROMPT)
    }
}

private fun waitReady(rule: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>, app: ExtrasApp) {
    rule.waitUntil(UI_WAIT) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
        app.active?.playerError?.let { throw it }
        app.active?.playbackState == Player.STATE_READY
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ExtrasApp::class)
class VideoExtrasEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as ExtrasApp

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Missing $text\n" + rule.onAllNodes(androidx.compose.ui.test.isRoot())
                .fetchSemanticsNodes().joinToString("\n") { it.config.toString() } + "\n" +
                runCatching { rule.onRoot(useUnmergedTree = true).printToString() }.getOrDefault(""), e)
        }
    }

    // The info column below the player can be re-laid out while the player ticks, so a scroll-then-click
    // can land outside the node; the semantics action tests the same handler without depending on position.
    private fun tap(text: String) {
        rule.onNodeWithText(text).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    }

    @Test fun chaptersAndSummarySeekWithoutContactingSponsorBlock() {
        see("测试投稿")
        rule.onNodeWithText("测试投稿").performClick()
        waitReady(rule, app)
        val player = app.active!!
        see("章节 · 2")
        tap("章节 · 2")
        see("第二章")
        tap("第二章")
        rule.runOnIdle { assertEquals(1000L, player.currentPosition) }
        tap("AI 摘要")
        see("这是摘要")
        tap("细节")
        rule.runOnIdle { assertEquals(2000L, player.currentPosition) }
        // The switch is off by default: nothing goes to the third-party server.
        rule.onNodeWithText("跳过").assertDoesNotExist()
        assertTrue(app.calls.isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SponsorApp::class)
class SponsorBlockEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as SponsorApp

    @Test fun promptedSegmentSkipsOnPress() {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("测试投稿").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("测试投稿").performClick()
        waitReady(rule, app)
        rule.waitUntil(UI_WAIT) { app.calls.any { it.endsWith("/api/skipSegments?videoID=BV17x411w7KC&cid=19") } }
        assertEquals(1, app.calls.size)
        assertTrue(app.calls.single().startsWith(SPONSOR_BLOCK_SERVER))
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("跳过").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("跳过").performClick()
        rule.runOnIdle { assertEquals(2000L, app.active!!.currentPosition) }
    }
}
