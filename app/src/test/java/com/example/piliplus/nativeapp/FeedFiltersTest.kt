package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val FILTER_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val RCMD = """{"item":[
 {"goto":"av","id":170001,"bvid":"BV17x411w7KC","title":"正常视频","pic":"//i0.hdslb.com/a.jpg","duration":300,
  "owner":{"mid":42,"name":"作者甲"},"stat":{"view":10000,"like":900},"is_followed":0},
 {"goto":"av","id":2,"bvid":"BV1xx411c7mD","title":"广告推广","duration":300,"owner":{"mid":43,"name":"作者乙"},"stat":{"view":10000,"like":900}},
 {"goto":"live","bvid":"BV1xx411c7mE","title":"直播卡片"},
 {"goto":"av","bvid":"","title":"没有编号"}]}"""

private const val ALL = """{"numPages":1,"result":[{"result_type":"video","data":[
 {"bvid":"BV17x411w7KC","aid":170001,"title":"测试投稿","author":"作者甲","mid":42,"play":12}]}]}"""

class FeedFiltersApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    @Volatile var gate: CountDownLatch? = null
    override val api = Bili { url ->
        calls.add(URLDecoder.decode(url, "UTF-8"))
        when {
            "/nav" in url -> FILTER_NAV
            "/feed/rcmd" in url -> """{"code":0,"data":$RCMD}"""
            "/search/all/v2" in url -> {
                gate?.await(20, TimeUnit.SECONDS)
                """{"code":0,"data":$ALL}"""
            }
            "/search/type" in url -> """{"code":0,"data":{"numPages":1,"result":[{"bvid":"BV17x411w7KC","aid":170001,"title":"视频结果"}]}}"""
            "/search/default" in url -> """{"code":0,"data":{"name":"默认搜索词","show_name":"展示词"}}"""
            "/search/trending" in url -> """{"code":0,"data":{"list":[{"keyword":"编程"}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FeedFiltersApp::class)
class FeedFiltersTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as FeedFiltersApp

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    // A semantics click only writes state; nothing else here makes Compose apply that write and recompose
    // (a touch click or a node lookup does). Idle each round so the new filter reaches the request.
    private fun waitCall(match: (String) -> Boolean) {
        rule.waitUntil(UI_WAIT) {
            rule.waitForIdle()
            app.calls.any(match)
        }
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } } }
    }

    private fun video(title: String = "视频", duration: Long = 300, view: Long = 1000, like: Long = 100,
                      followed: Boolean = false, mid: String = "7", id: String = "BV17x411w7KC") =
        RcmdVideo(Entry(id, title, mid = mid), 1, duration, view, like, followed)

    @Test fun parsesRecommendAndDropsNonVideos() {
        val list = parseRecommend(JSONObject(RCMD))
        assertEquals(listOf("BV17x411w7KC", "BV1xx411c7mD"), list.map { it.entry.id })
        val first = list.first()
        assertEquals(Entry("BV17x411w7KC", "正常视频", "https://i0.hdslb.com/a.jpg", "作者甲", "42", "10000 播放"), first.entry)
        assertEquals(170001L, first.aid)
        assertEquals(300L, first.duration)
        assertEquals(900L, first.like)
        assertTrue(parseRecommend(JSONObject("{}")).isEmpty())
        // Items without stats are never filtered by the thresholds.
        val bare = parseRecommend(JSONObject("""{"item":[{"bvid":"BV17x411w7KC","title":"t"}]}""")).single()
        assertEquals(-1L, bare.view)
        assertFalse(RcmdRules(minPlay = 1000, minLikeRatio = 4).blocks(bare))
    }

    @Test fun recommendRulesFollowUpstream() {
        assertFalse(RcmdRules().blocks(video()))
        assertTrue(RcmdRules(minDuration = 60).blocks(video(duration = 30)))
        assertFalse(RcmdRules(minDuration = 60).blocks(video(duration = 0)))
        assertTrue(RcmdRules(minPlay = 500).blocks(video(view = 100)))
        // 100 likes on 1000 views is 10%.
        assertFalse(RcmdRules(minLikeRatio = 4).blocks(video(like = 100)))
        assertTrue(RcmdRules(minLikeRatio = 4).blocks(video(like = 30)))
        assertTrue(RcmdRules(banWords = "广告|推广").blocks(video(title = "这是推广")))
        assertTrue(RcmdRules(banWords = "abc").blocks(video(title = "ABC 合集")))
        // An invalid pattern filters nothing instead of failing.
        assertFalse(RcmdRules(banWords = "(").blocks(video(title = "(")))
        // Followed uploaders are exempt from thresholds but not from local blocks.
        assertFalse(RcmdRules(minPlay = 500).blocks(video(view = 1, followed = true)))
        assertTrue(RcmdRules(minPlay = 500, exemptFollowed = false).blocks(video(view = 1, followed = true)))
        assertTrue(RcmdRules(blockedUps = setOf(7)).blocks(video(followed = true)))
        assertTrue(RcmdRules(disliked = setOf("BV17x411w7KC")).blocks(video()))
    }

    @Test fun localRulesPersist() {
        val prefs = app.prefs
        RcmdRules.blockUp(prefs, BlockedUp(43, "作者乙"))
        RcmdRules.blockUp(prefs, BlockedUp(43, "作者乙"))
        RcmdRules.dislike(prefs, "BV17x411w7KC")
        RcmdRules.dislike(prefs, "not a video")
        val rules = RcmdRules.read(prefs)
        assertEquals(setOf(43L), rules.blockedUps)
        assertEquals(setOf("BV17x411w7KC"), rules.disliked)
        RcmdRules.unblockUp(prefs, 43)
        RcmdRules.clearDisliked(prefs)
        assertTrue(RcmdRules.read(prefs).blockedUps.isEmpty())
        assertTrue(RcmdRules.read(prefs).disliked.isEmpty())
        assertNull(BlockedUp.decode("0\tx"))
        assertEquals(BlockedUp(5, "名\t字".replace('\t', ' ')), BlockedUp.decode(BlockedUp(5, "名\t字").encode()))
    }

    @Test fun dynamicRulesFollowUpstream() {
        fun item(desc: String = "", major: String = "{}", additional: String = "{}", mid: Long = 1, orig: String? = null) =
            JSONObject("""{"modules":{"module_author":{"mid":$mid},"module_dynamic":{"desc":{"text":"$desc"},
                "major":$major,"additional":$additional}}${if (orig != null) ",\"orig\":$orig" else ""}}""")
        val goods = """{"type":"ADDITIONAL_TYPE_GOODS"}"""
        assertFalse(DynamicFilterRules().blocks(item(additional = goods)))
        assertTrue(DynamicFilterRules(antiGoods = true).blocks(item(additional = goods)))
        assertTrue(DynamicFilterRules(antiGoods = true).blocks(item(orig = item(additional = goods).toString())))
        val words = DynamicFilterRules(banWords = "抽奖")
        assertTrue(words.blocks(item(desc = "转发抽奖")))
        assertTrue(words.blocks(item(major = """{"type":"MAJOR_TYPE_ARCHIVE","archive":{"title":"抽奖视频"}}""")))
        assertTrue(words.blocks(item(major = """{"type":"MAJOR_TYPE_OPUS","opus":{"summary":{"text":"抽奖"}}}""")))
        assertTrue(words.blocks(item(orig = item(desc = "抽奖").toString())))
        // Titles are read only for their own major type.
        assertFalse(words.blocks(item(major = """{"type":"MAJOR_TYPE_DRAW","archive":{"title":"抽奖"}}""")))
        val temp = DynamicFilterRules(tempBanned = setOf(9))
        assertTrue(temp.blocks(item(mid = 9)))
        assertFalse(temp.blocks(item(mid = 9), useTempBan = false))
        assertFalse(temp.blocks(item(mid = 8)))
        DynamicTempBan.add(9)
        assertTrue(DynamicFilterRules.read(app.prefs).blocks(item(mid = 9)))
        DynamicTempBan.clear()
        assertFalse(DynamicFilterRules.read(app.prefs).active)
    }

    @Test fun unreadBadgeUsesChosenTypes() {
        val counts = mapOf(Inbox.REPLIES to 3, Inbox.PRIVATE to 2, Inbox.LIKES to 0)
        val all = MsgUnreadType.entries.toSet()
        assertEquals("5", unreadBadge(counts, all, BadgeMode.NUMBER))
        assertEquals("2", unreadBadge(counts, setOf(MsgUnreadType.PM), BadgeMode.NUMBER))
        assertEquals("", unreadBadge(counts, all, BadgeMode.POINT))
        assertNull(unreadBadge(counts, all, BadgeMode.HIDDEN))
        assertNull(unreadBadge(counts, setOf(MsgUnreadType.LIKE), BadgeMode.NUMBER))
        assertEquals("99+", unreadBadge(mapOf(Inbox.SYSTEM to 120), all, BadgeMode.NUMBER))
        assertEquals(all, unreadTypes(app.prefs))
        assertEquals(BadgeMode.NUMBER, badgeMode(app.prefs))
        app.prefs.edit().putStringSet(PREF_MSG_UNREAD_TYPES, setOf("AT", "bogus")).putInt(PREF_MSG_BADGE_MODE, 1).apply()
        assertEquals(setOf(MsgUnreadType.AT), unreadTypes(app.prefs))
        assertEquals(BadgeMode.POINT, badgeMode(app.prefs))
    }

    @Test fun searchIdsAndFilters() {
        assertEquals("BV17x411w7KC", searchJumpRoute("av170001"))
        assertEquals("BV17x411w7KC", searchJumpRoute(" AV170001 "))
        assertEquals("BV17x411w7KC", searchJumpRoute("bv17x411w7KC"))
        assertNull(searchJumpRoute("av"))
        assertNull(searchJumpRoute("编程 av170001"))
        assertEquals("BV17x411w7KC", searchAidRoute("170001", 170001))
        assertNull(searchAidRoute("170001", 2))
        assertNull(searchAidRoute("", 0))

        val filter = SearchVideoFilter("click", 2, 188, 100, 200)
        assertEquals(listOf("order" to "click", "duration" to 2, "tids" to 188, "pubtime_begin_s" to 100L,
            "pubtime_end_s" to 200L), filter.args(true))
        assertFalse(filter.args(false).any { it.first == "duration" })
        assertTrue(SearchVideoFilter().args(true).isEmpty())

        val now = java.util.Calendar.getInstance().apply { set(2026, 11, 15, 13, 30, 0) }
        assertEquals(0L to 0L, pubTimeRange(0, now))
        val (begin, end) = pubTimeRange(2, now)
        assertEquals(7 * 86400L - 1, end - begin)
        assertEquals(dayEnd(now), end)

        val urls = mutableListOf<String>()
        val bili = Bili { url ->
            urls += URLDecoder.decode(url, "UTF-8")
            if ("/nav" in url) FILTER_NAV.toByteArray()
            else if ("/search/all/v2" in url) """{"code":0,"data":$ALL}""".toByteArray()
            else """{"code":0,"data":{"numResults":9,"numPages":2,"result":[{"bvid":"BV17x411w7KC","aid":170001,"title":"甲"},{"bvid":"bad"}]}}""".toByteArray()
        }
        val videos = bili.searchVideos("编程", 2, filter)
        assertEquals(listOf("BV17x411w7KC"), videos.videos.map { it.id })
        assertEquals(170001L, videos.firstAid)
        assertEquals(2, videos.pages)
        val video = urls.last()
        for (part in listOf("search_type=video", "order=click", "duration=2", "tids=188", "pubtime_begin_s=100",
            "pubtime_end_s=200", "page=2", "w_rid=")) assertTrue(part, part in video)
        val all = bili.searchAll("编程", 1, filter)
        assertEquals(170001L, all.firstAid)
        assertTrue("tids=188" in urls.last())
        assertFalse("duration=" in urls.last())
    }

    @Test fun defaultWordLoads() {
        val bili = Bili { url -> (if ("/nav" in url) FILTER_NAV else """{"code":0,"data":{"name":" 默认 "}}""").toByteArray() }
        assertEquals("默认", bili.searchDefaultWord())
    }

    @Test fun homeRecommendHidesFilteredAndDisliked() {
        app.prefs.edit().putString(PREF_RCMD_BAN_WORDS, "广告").apply()
        show { Home({}, LiveAreaState()) }
        see("正常视频")
        rule.onNodeWithText("广告推广").assertDoesNotExist()
        rule.onNodeWithText("直播卡片").assertDoesNotExist()
        rule.onNodeWithContentDescription("更多操作").performSemanticsAction(SemanticsActions.OnClick)
        see("屏蔽：作者甲")
        rule.onNodeWithText("不感兴趣").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("正常视频").fetchSemanticsNodes().isEmpty() }
        assertEquals(setOf("BV17x411w7KC"), RcmdRules.read(app.prefs).disliked)
        // Nothing is sent to the server for 不感兴趣.
        assertTrue(app.calls.none { "dislike" in it })
    }

    @Test fun searchUsesDefaultWordSkeletonAndAvJump() {
        val opened = CopyOnWriteArrayList<String>()
        app.gate = CountDownLatch(1)
        show { Search({ opened += it }, {}, hint = "默认搜索词") }
        see("默认搜索词")
        rule.onNodeWithText("搜索").performClick()
        try {
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithTag("skeleton").fetchSemanticsNodes().isNotEmpty() }
            // The skeleton can render before the IO dispatcher starts the request.
            waitCall { "/search/all/v2" in it && "keyword=默认搜索词" in it }
            rule.onAllNodesWithTag("skeleton").onFirst().assertExists()
        } finally {
            app.gate!!.countDown()
        }
        see("测试投稿")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithTag("skeleton").fetchSemanticsNodes().isEmpty() }
        assertTrue(opened.isEmpty())

        rule.onNode(hasSetTextAction()).performTextReplacement("av170001")
        rule.onNodeWithText("搜索").performClick()
        rule.waitUntil(UI_WAIT) { opened.isNotEmpty() }
        assertEquals("BV17x411w7KC", opened.single())

        // Digits equal to the first result's aid open that video once.
        rule.onNode(hasSetTextAction()).performTextReplacement("170001")
        rule.onNodeWithText("搜索").performClick()
        rule.waitUntil(UI_WAIT) {
            // The numeric jump arrives on the main thread after the search response.
            rule.waitForIdle()
            opened.size == 2
        }
        assertTrue(app.calls.any { "/search/all/v2" in it && "keyword=170001" in it })
        assertEquals("BV17x411w7KC", opened.last())
    }

    @Test fun videoTabSendsZoneOrderAndTime() {
        show { Search({}, {}, keyword = "编程", hint = "") }
        see("测试投稿")
        rule.onNodeWithText("视频").performClick()
        see("视频结果")
        rule.onNodeWithText("播放多").performSemanticsAction(SemanticsActions.OnClick)
        waitCall { "search_type=video" in it && "order=click" in it }
        rule.onNodeWithText("筛选").performClick()
        see("内容分区")
        rule.onNodeWithText("科技").performSemanticsAction(SemanticsActions.OnClick)
        waitCall { "search_type=video" in it && "tids=188" in it && "order=click" in it }
        rule.onNodeWithText("筛选").performClick()
        see("最近一周")
        rule.onNodeWithText("最近一周").performSemanticsAction(SemanticsActions.OnClick)
        waitCall { "search_type=video" in it && "pubtime_begin_s=" in it && "tids=188" in it }
        // Each tab owns its filters. An unfiltered 综合 tab resumes the original groups.
        val searches = app.calls.count { "/wbi/search/" in it }
        rule.onNodeWithText("综合").performClick()
        see("测试投稿")
        rule.onNodeWithText("默认排序").assertIsSelected()
        assertEquals(searches, app.calls.count { "/wbi/search/" in it })
        assertTrue(app.calls.filter { "/search/all/v2" in it }.none {
            "duration=" in it || "tids=" in it || "pubtime_end_s=" in it
        })
        rule.onNodeWithText("筛选").performClick()
        rule.onNodeWithText("0-10分钟").performSemanticsAction(SemanticsActions.OnClick)
        waitCall { "search_type=video" in it && "duration=1" in it && "page=1" in it }
        rule.onNodeWithText("视频").performClick()
        rule.onNodeWithText("播放多").assertIsSelected()
        rule.onNodeWithText("筛选").performClick()
        rule.onNodeWithText("科技").assertIsSelected()
        rule.onNodeWithText("最近一周").assertIsSelected()
        rule.onNodeWithText("全部时长").assertIsSelected()
    }

    @Test fun liveCategoryHasAnchorTab() {
        show { Search({}, {}, keyword = "编程", hint = "") }
        see("直播间")
        rule.onNodeWithText("直播间").performClick()
        see("主播")
        rule.waitUntil(UI_WAIT) { app.calls.any { "search_type=live_room" in it } }
        rule.onNodeWithText("主播").performClick()
        rule.waitUntil(UI_WAIT) { app.calls.any { "search_type=live_user" in it } }
    }

    @Test fun settingsPageEditsLocalRules() {
        RcmdRules.blockUp(app.prefs, BlockedUp(43, "作者乙"))
        show { FeedSettingsPage({}, {}) }
        see("推荐与动态过滤")
        val list = { rule.onNode(hasScrollToIndexAction()) }
        fun click(text: String) {
            list().performScrollToNode(hasText(text))
            rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        }
        click("搜索默认词")
        rule.waitUntil(UI_WAIT) { app.prefs.getBoolean(PREF_SEARCH_DEFAULT_WORD, false) }
        click("标题关键词过滤")
        rule.onNode(hasSetTextAction()).performTextInput("广告|推广")
        rule.onNodeWithText("保存").performClick()
        rule.waitUntil(UI_WAIT) { app.prefs.getString(PREF_RCMD_BAN_WORDS, "") == "广告|推广" }
        list().performScrollToNode(hasText("作者乙"))
        rule.onNodeWithText("解除").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { RcmdRules.blockedUps(app.prefs).isEmpty() }
        click("屏蔽带货动态")
        rule.waitUntil(UI_WAIT) { app.prefs.getBoolean(PREF_DYN_ANTI_GOODS, false) }
    }
}
