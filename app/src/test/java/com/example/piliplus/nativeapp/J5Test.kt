package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList

private const val J5_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val J5_VIDEOS = """{"code":0,"data":{"page":1,"numPages":3,"result":[
    {"type":"video","bvid":"BV17x411w7KC","title":"<em class=\"keyword\">合成</em>视频","pic":"//i0.hdslb.com/a.jpg","author":"测试UP","duration":"4:31"},
    {"type":"video","bvid":"bad","title":"无效编号"},
    {"type":"video","bvid":"BV17x411w7KC","title":"重复"},
    {"type":"video","bvid":"BV1xx411c7mD","title":"","pic":"//i0.hdslb.com/b.jpg"}]}}"""

private const val J5_ARTICLES = """{"code":0,"data":{"page":1,"numPages":1,"result":[
    {"id":77,"title":"合成<em class=\"keyword\">专栏</em>","image_urls":["//i0.hdslb.com/c.jpg"]},
    {"id":0,"title":"无编号"}]}}"""

private const val J5_CONTEST = """{"code":0,"data":{"contest":{"id":7,"game_stage":"决赛","stime":1700000000,
    "home_id":1,"away_id":2,"home_score":2,"away_score":1,"live_room":123,"contest_status":2,
    "season":{"title":"合成联赛","logo":"/bfs/esport/s.png"},
    "home_team":{"title":"红队","logo":"/bfs/esport/r.png"},
    "away_team":{"title":"蓝队","logo":"https://i0.hdslb.com/b.png"}}}}"""

private const val J5_REPLIES = """{"code":0,"data":{"cursor":{"is_end":true,"all_count":1},
    "replies":[{"rpid":5,"member":{"uname":"观众","mid":"9"},"content":{"message":"比赛评论"}}]}}"""

private fun j5Answer(url: String): String = when {
    "/nav" in url -> J5_NAV
    "/search/type" in url && "search_type=video" in url -> J5_VIDEOS
    "/search/type" in url && "search_type=article" in url -> J5_ARTICLES
    "/x/esports/match/info" in url -> J5_CONTEST
    "/x/v2/reply/main" in url -> J5_REPLIES
    else -> """{"code":-352}"""
}

private fun Request.bodyText(): String = okio.Buffer().also { body!!.writeTo(it) }.readUtf8()

/** Guest calls answer the synthetic fixtures; SponsorBlock posts are recorded and answered with [sponsorReply]. */
class J5App : TestApp() {
    val urls = CopyOnWriteArrayList<String>()
    val posts = CopyOnWriteArrayList<Request>()
    @Volatile var sponsorReply: Pair<Int, String> = Pair(200, """[{"UUID":"n1","category":"sponsor","segment":[0,65]}]""")
    override val api = Bili { url -> urls += url; j5Answer(url).toByteArray() }
    override val mediaClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        posts += request
        val (code, body) = sponsorReply
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
            .message("fixture").body(body.toResponseBody()).build()
    }.build()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = J5App::class)
class J5ApiTest {
    private val app get() = RuntimeEnvironment.getApplication() as J5App

    @Test fun replySearchParsesResultsAndDropsBadOnes() {
        val urls = mutableListOf<String>()
        val bili = Bili { url -> urls += url; j5Answer(url).toByteArray() }
        val videos = bili.replySearchItems(" 合成 ", ReplySearchKind.VIDEO, 1)
        assertEquals(listOf("合成视频"), videos.items.map { it.title })
        val video = videos.items.single()
        assertEquals("https://www.bilibili.com/video/BV17x411w7KC", video.url)
        assertEquals("https://www.bilibili.com/video/BV17x411w7KC ", video.insertText)
        assertEquals("BV17x411w7KC", video.route)
        assertEquals("https://i0.hdslb.com/a.jpg", video.cover)
        assertEquals("测试UP", video.up)
        assertEquals("4:31", video.duration)
        assertEquals(2, videos.next)
        val search = urls.single { "/search/type" in it }
        assertTrue(search.contains("keyword=%E5%90%88%E6%88%90&"))
        assertTrue(search.contains("search_type=video"))
        assertTrue(search.contains("w_rid="))

        val articles = bili.replySearchItems("合成", ReplySearchKind.ARTICLE, 1)
        assertEquals(listOf(ReplySearchItem("合成专栏", "https://www.bilibili.com/read/cv77", "article:77",
            "https://i0.hdslb.com/c.jpg")), articles.items)
        assertNull(articles.next)
        assertThrows(IllegalArgumentException::class.java) { bili.replySearchItems("  ", ReplySearchKind.VIDEO, 1) }
    }

    @Test fun matchContestParsingRouteAndTexts() {
        val contest = parseMatchContest(JSONObject(J5_CONTEST).getJSONObject("data").getJSONObject("contest"))!!
        assertEquals(MatchTeam("红队", "https://i1.hdslb.com/bfs/esport/r.png"), contest.home)
        assertEquals(MatchTeam("蓝队", "https://i0.hdslb.com/b.png"), contest.away)
        assertEquals("https://i1.hdslb.com/bfs/esport/s.png", contest.seasonLogo)
        assertEquals("合成联赛  决赛", contest.headline)
        assertEquals("2 : 1", contest.scoreText())
        assertEquals(123L, contest.liveRoom)
        assertEquals("", contest.timeText(TimeZone.getTimeZone("UTC")))
        assertEquals("VS", contest.copy(status = 1).scoreText())
        assertEquals("23-11-14 22:13", contest.copy(status = 1).timeText(TimeZone.getTimeZone("UTC")))
        assertEquals("2023-11-14 已结束", contest.copy(status = 3).timeText(TimeZone.getTimeZone("UTC")))

        val single = parseMatchContest(JSONObject("""{"id":8,"home_id":0,"away_id":2,"away_team":{"title":"","logo":""},
            "season":{"logo":"//i0.hdslb.com/s.png"}}"""))!!
        assertNull(single.home)
        assertNull(single.away)
        assertEquals("https://i0.hdslb.com/s.png", single.seasonLogo)
        assertNull(parseMatchContest(JSONObject("""{"home_id":1}""")))

        assertEquals("match:12345", matchRoute("https://www.bilibili.com/match/data/detail/12345"))
        assertEquals("match:678", matchRoute("https://m.bilibili.com/h5/match/singledata/678?x=1"))
        assertEquals("match:9", matchRoute("https://www.bilibili.com/game/match/data/detail/9"))
        assertNull(matchRoute("https://www.bilibili.com/match/home"))
        assertNull(matchRoute("https://evil.example.com/match/data/detail/1"))
        assertNull(matchRoute("https://www.bilibili.com/video/match/data/detail/1"))
    }

    @Test fun segmentDraftFollowsUpstreamRules() {
        assertEquals(listOf(SegmentActionType.SKIP, SegmentActionType.MUTE, SegmentActionType.FULL), SegmentCategory.SPONSOR.actionTypes)
        assertEquals(listOf(SegmentActionType.POI), SegmentCategory.POI_HIGHLIGHT.actionTypes)
        assertEquals(listOf(SegmentActionType.SKIP), SegmentCategory.MUSIC_OFFTOPIC.actionTypes)
        val draft = SegmentDraft(1000, 9000)
        assertEquals(SegmentDraft(4000, 9000), draft.withBound(true, 4000))
        // A highlight is a point: changing to it moves the end onto the start.
        val point = draft.withCategory(SegmentCategory.POI_HIGHLIGHT)
        assertEquals(SegmentDraft(1000, 1000, SegmentCategory.POI_HIGHLIGHT, SegmentActionType.POI), point)
        assertEquals(SegmentDraft(3000, 3000, SegmentCategory.POI_HIGHLIGHT, SegmentActionType.POI), point.withBound(true, 3000))
        assertFalse(point.showsEnd)
        val exclusive = draft.withCategory(SegmentCategory.EXCLUSIVE_ACCESS)
        assertEquals(SegmentDraft(0, 0, SegmentCategory.EXCLUSIVE_ACCESS, SegmentActionType.FULL), exclusive)
        assertFalse(exclusive.showsBounds)
        assertEquals(SegmentDraft(0, 0, action = SegmentActionType.FULL), draft.withAction(SegmentActionType.FULL))
        assertEquals(draft, draft.withAction(SegmentActionType.POI))
        assertEquals(draft.copy(category = SegmentCategory.INTRO), draft.withCategory(SegmentCategory.INTRO))

        assertNull(segmentProblem(listOf(draft, point, exclusive), 10_000))
        assertEquals("请先添加片段", segmentProblem(emptyList(), 10_000))
        assertEquals("视频时长未知，请等视频加载后再提交", segmentProblem(listOf(draft), 0))
        assertEquals("第 1 个片段的结束时间需晚于开始时间", segmentProblem(listOf(SegmentDraft(5000, 5000)), 10_000))
        assertEquals("第 2 个片段超出了视频时长", segmentProblem(listOf(draft, SegmentDraft(0, 12_000)), 10_000))

        assertEquals("1:05", segmentClock(65_000))
        assertEquals("1:05.250", segmentClock(65_250))
        assertEquals(65_250L, parseSegmentClock("1:05.25"))
        assertEquals(3_605_000L, parseSegmentClock("1:00:05"))
        assertEquals(12_000L, parseSegmentClock("12"))
        assertNull(parseSegmentClock("1:2:3:4"))
        assertNull(parseSegmentClock("1..2"))
        assertNull(parseSegmentClock("a"))

        assertEquals("服务返回 409：重复提交（duplicate）", sponsorSubmitError(409, "duplicate"))
        assertEquals("服务返回 502：请求失败", sponsorSubmitError(502, "<html>bad</html>"))
    }

    @Test fun submitSendsNothingWhileOffAndPostsUpstreamBodyWhenOn() {
        val segments = listOf(SegmentDraft(1500, 65_000), SegmentDraft(0, 0, action = SegmentActionType.FULL))
        assertThrows(java.io.IOException::class.java) { app.submitSegments("BV17x411w7KC", 19, 120_000, segments) }
        assertTrue(app.posts.isEmpty())

        app.sponsorBlock.setEnabled(true)
        val answer = app.submitSegments("BV17x411w7KC", 19, 120_000, segments)
        assertEquals(listOf("n1"), answer.map { it.uuid })
        val post = app.posts.single()
        assertEquals("POST", post.method)
        assertEquals("$SPONSOR_BLOCK_SERVER/api/skipSegments", post.url.toString())
        assertEquals("PiliPlus", post.header("origin"))
        val body = JSONObject(post.bodyText())
        assertEquals("BV17x411w7KC", body.getString("videoID"))
        assertEquals("19", body.getString("cid"))
        assertEquals(120.0, body.getDouble("videoDuration"), 0.0)
        assertTrue(body.getString("userAgent").startsWith("PiliPlus/"))
        val user = body.getString("userID")
        assertTrue(Regex("[0-9a-f]{32}").matches(user))
        val first = body.getJSONArray("segments").getJSONObject(0)
        assertEquals(1.5, first.getJSONArray("segment").getDouble(0), 0.0)
        assertEquals(65.0, first.getJSONArray("segment").getDouble(1), 0.0)
        assertEquals("sponsor", first.getString("category"))
        assertEquals("skip", first.getString("actionType"))
        assertEquals("full", body.getJSONArray("segments").getJSONObject(1).getString("actionType"))
        // The id is made once and kept.
        assertEquals(user, app.sponsorUserId())

        app.sponsorReply = Pair(429, "slow down")
        val error = assertThrows(java.io.IOException::class.java) { app.submitSegments("BV17x411w7KC", 19, 120_000, segments) }
        assertEquals("服务返回 429：提交太快（触发速率控制）（slow down）", error.readable())
        assertEquals(2, app.posts.size)
    }
}

private fun ComposeContentTestRule.j5See(text: String, substring: Boolean = false) {
    try { waitUntil(UI_WAIT) { onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty() } }
    catch (e: ComposeTimeoutException) {
        throw AssertionError("Missing $text\n" + runCatching { onRoot(useUnmergedTree = true).printToString() }.getOrDefault(""), e)
    }
}

private fun ComposeContentTestRule.j5Tap(text: String) {
    j5See(text)
    onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = J5App::class)
class J5EntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as J5App

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } } }
    }

    @Test fun replySearchFindsAndPicksVideosAndArticles() {
        val picked = mutableListOf<ReplySearchItem>()
        show { ReplySearchPanel({ picked += it }, {}) }
        rule.j5See("输入关键词搜索视频或专栏")
        assertTrue(app.urls.none { "/search/type" in it })
        rule.onNode(hasSetTextAction()).performTextInput("合成")
        rule.onNodeWithContentDescription("搜索").performSemanticsAction(SemanticsActions.OnClick)
        rule.j5See("合成视频")
        rule.j5See("UP: 测试UP")
        rule.j5See("加载更多")
        rule.j5Tap("合成视频")
        assertEquals("https://www.bilibili.com/video/BV17x411w7KC", picked.single().url)
        rule.j5Tap("专栏")
        rule.j5See("合成专栏")
        rule.j5See("没有更多了")
        rule.j5Tap("合成专栏")
        assertEquals("article:77", picked.last().route)
    }

    @Test fun matchPageShowsTeamsScoreLiveAndComments() {
        val opened = mutableListOf<String>()
        show { MatchInfoPage("match:7", { opened += it }, {}) }
        rule.j5See("比赛详情")
        rule.j5See("红队")
        rule.j5See("蓝队")
        rule.j5See("2 : 1")
        rule.j5See("合成联赛  决赛")
        rule.j5See("比赛评论")
        assertTrue(app.urls.any { "/x/v2/reply/main" in it && "type=27" in it && "oid=7" in it })
        rule.j5Tap("看直播")
        assertEquals("live:123", opened.single())
    }

    @Test fun badMatchRouteSendsNothing() {
        show { MatchInfoPage("match:abc", {}, {}) }
        rule.j5See("无效的比赛")
        assertTrue(app.urls.none { "/esports/" in it })
    }

    @Test fun submitButtonIsHiddenWhileSponsorBlockIsOff() {
        show { SponsorSubmitEntry("BV17x411w7KC", 19, { 65_000L }, { 120_000L }, { true }, {}, {}) }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("提交片段").fetchSemanticsNodes().isEmpty())
        assertTrue(app.posts.isEmpty())
    }

    @Test fun segmentsAreSentOnlyAfterConfirmation() {
        app.sponsorBlock.setEnabled(true)
        var resumed = 0
        show { SponsorSubmitEntry("BV17x411w7KC", 19, { 65_000L }, { 120_000L }, { true }, { resumed++ }, {}) }
        rule.j5Tap("提交片段")
        rule.j5See("开始：0:00")
        rule.j5See("结束：1:05")
        rule.j5See("www.bsbsb.top", substring = true)
        rule.j5Tap("提交")
        rule.j5See("确定无误再提交")
        rule.j5See("赞助/恰饭 · 跳过 · 0:00 – 1:05", substring = true)
        assertTrue(app.posts.isEmpty())
        rule.j5Tap("取消")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("确定无误再提交").fetchSemanticsNodes().isEmpty() }
        assertTrue(app.posts.isEmpty())
        rule.j5Tap("提交")
        rule.j5Tap("确定提交")
        rule.waitForMainCallback { resumed == 1 }
        val body = JSONObject(app.posts.single().bodyText())
        assertEquals(65.0, body.getJSONArray("segments").getJSONObject(0).getJSONArray("segment").getDouble(1), 0.0)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("结束：1:05").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun failedSubmitShowsReasonKeepsSegmentsAndDoesNotRetry() {
        app.sponsorBlock.setEnabled(true)
        app.sponsorReply = Pair(409, "duplicate")
        show { SponsorSubmitEntry("BV17x411w7KC", 19, { 65_000L }, { 120_000L }, { true }, {}, {}) }
        rule.j5Tap("提交片段")
        rule.j5Tap("提交")
        rule.j5Tap("确定提交")
        rule.j5See("服务返回 409：重复提交（duplicate），请刷新确认结果")
        assertEquals(1, app.posts.size)
        rule.j5Tap("取消")
        rule.j5See("结束：1:05")
        assertEquals(1, app.posts.size)
    }
}
