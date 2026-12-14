package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

private const val LIVE_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val WEB_ROOMS = """{"numResults":2,"numPages":1,"result":[
 {"roomid":41,"title":"<em class=\"keyword\">测试</em>直播间","uname":"主播甲","user_cover":"//i0.hdslb.com/r.jpg","cate_name":"单机游戏","live_status":1},
 {"roomid":0,"title":"无效房间"},
 {"roomid":41,"title":"重复房间"}]}"""

private const val WEB_ANCHORS = """{"numResults":3,"numPages":1,"result":[
 {"uid":9,"uname":"<em class=\"keyword\">测试</em>主播","uface":"//i0.hdslb.com/u.jpg","roomid":41,"live_status":1,"attentions":123456,"cate_name":"单机游戏"},
 {"uid":0,"uname":"无 UID","roomid":77,"live_status":0,"attentions":5},
 {"uid":0,"uname":"什么都没有"}]}"""

private const val APP_SEARCH = """{"type":"all","page":1,"pagesize":30,
 "room":{"list":[{"roomid":52,"cover":"http://i0.hdslb.com/c.jpg","title":"应用房间","name":"应用主播","watched_show":{"text_small":"1.2万"}}],"total_room":8,"total_page":1},
 "user":{"list":[{"face":"https://i0.hdslb.com/f.jpg","name":"应用主播","live_status":1,"areaName":"娱乐","fansNum":42,"roomid":52}],"total_user":1,"total_page":1}}"""

private const val RANK = """{"item":[
 {"uid":5,"name":"观众甲","face":"http://i0.hdslb.com/a.jpg","rank":1,"score":120,"medal_info":{"medal_name":"粉丝牌","level":3}},
 {"uid":6,"name":"观众乙","face":"","rank":2,"score":80,"medal_info":{"medal_name":"","level":0}},
 {"uid":0,"name":""}]}"""

private const val FOLLOW = """{"title":"我的关注","pageSize":9,"totalPage":2,"count":12,"live_count":1,"list":[
 {"roomid":41,"uid":9,"uname":"主播甲","title":"关注的直播","room_cover":"//i0.hdslb.com/f.jpg","live_status":1,"area_name":"单机","area_name_v2":"单机游戏","text_small":"3.4万"},
 {"roomid":42,"uid":10,"uname":"主播乙","title":"","room_cover":"","live_status":0},
 {"roomid":0,"title":"无效"}]}"""

class LiveSearchApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> LIVE_NAV
            "/search/type" in url && "search_type=live_user" in url -> """{"code":0,"data":$WEB_ANCHORS}"""
            "/search/type" in url && "search_type=live_room" in url -> """{"code":0,"data":$WEB_ROOMS}"""
            "queryContributionRank" in url -> """{"code":0,"data":$RANK}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LiveSearchApp::class)
class LiveSearchTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as LiveSearchApp

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    private fun show(opened: MutableList<String>) {
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { LiveSearchPage({ opened += it }, {}) }
            }
        }
    }

    @Test fun parsesWebRoomsAndAnchors() {
        val rooms = parseLiveSearch(JSONObject(WEB_ROOMS), LiveSearchType.ROOM)
        assertEquals(listOf("live:41"), rooms.rooms.map { it.id })
        assertEquals("测试直播间", rooms.rooms[0].title)
        assertEquals("主播甲", rooms.rooms[0].by)
        assertEquals("https://i0.hdslb.com/r.jpg", rooms.rooms[0].image)
        assertEquals("单机游戏", rooms.rooms[0].info)
        assertEquals(2, rooms.total)
        assertEquals(1, rooms.pages)

        val anchors = parseLiveSearch(JSONObject(WEB_ANCHORS), LiveSearchType.USER).anchors
        assertEquals(2, anchors.size)
        assertEquals(LiveAnchor(9, "测试主播", "https://i0.hdslb.com/u.jpg", 41, true, "单机游戏", 123456), anchors[0])
        assertEquals("user:9", anchors[0].route)
        // Without a UID the anchor opens the room, as upstream does for every anchor.
        assertEquals("live:77", anchors[1].route)
        assertFalse(anchors[1].live)
    }

    @Test fun parsesAppShapedSearch() {
        val rooms = parseLiveSearch(JSONObject(APP_SEARCH), LiveSearchType.ROOM)
        assertEquals(Entry("live:52", "应用房间", "https://i0.hdslb.com/c.jpg", "应用主播", info = "1.2万"), rooms.rooms.single())
        assertEquals(8, rooms.total)
        val anchors = parseLiveSearch(JSONObject(APP_SEARCH), LiveSearchType.USER)
        assertEquals(LiveAnchor(0, "应用主播", "https://i0.hdslb.com/f.jpg", 52, true, "娱乐", 42), anchors.anchors.single())
        assertEquals(1, anchors.total)
        assertTrue(parseLiveSearch(JSONObject("{}"), LiveSearchType.USER).anchors.isEmpty())
    }

    @Test fun parsesContributionRank() {
        val people = parseContribution(JSONObject(RANK))
        assertEquals(2, people.size)
        assertEquals(LiveContributor(5, "观众甲", "https://i0.hdslb.com/a.jpg", 1, 120, "粉丝牌3"), people[0])
        assertEquals("", people[1].medal)
        assertEquals(listOf("contribution_rank", "today_rank", "current_week_rank", "current_month_rank"),
            LiveRankType.entries.map { it.switch })
        assertEquals(listOf("在线榜", "日榜", "周榜", "月榜"), LiveRankType.entries.map { it.label })
    }

    @Test fun contributionRequestCarriesTypeAndSwitch() {
        val people = app.api.liveContribution(41, 7, LiveRankType.WEEKLY, 1)
        assertEquals(2, people.size)
        val url = app.calls.last { "queryContributionRank" in it }
        assertTrue(url.startsWith("https://api.live.bilibili.com/xlive/general-interface/v1/rank/queryContributionRank?"))
        for (part in listOf("ruid=7", "room_id=41", "type=weekly_rank", "switch=current_week_rank", "page=1"))
            assertTrue(part, part in url)
    }

    @Test fun parsesFollowedRooms() {
        val follow = parseLiveFollow(JSONObject(FOLLOW))
        assertEquals(listOf("live:41", "live:42"), follow.rooms.map { it.id })
        assertEquals("单机游戏 · 3.4万围观", follow.rooms[0].info)
        assertEquals("https://i0.hdslb.com/f.jpg", follow.rooms[0].image)
        assertEquals("9", follow.rooms[0].mid)
        assertEquals("直播间 42", follow.rooms[1].title)
        assertEquals("未开播", follow.rooms[1].info)
        assertEquals(1, follow.liveCount)
        assertEquals(12, follow.total)
        assertEquals(2, follow.pages)
    }

    @Test fun followRequestSendsSessionAndMapsExpiry() {
        val seen = CopyOnWriteArrayList<okhttp3.Request>()
        var body = """{"code":0,"data":$FOLLOW}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seen.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(body.toByteArray().toResponseBody()).build()
        }.build()
        val session = Session(9, "sess", "csrf")
        assertEquals(2, liveFollowing(session, 2, client).rooms.size)
        val request = seen.single()
        assertEquals("api.live.bilibili.com", request.url.host)
        assertEquals("/xlive/web-ucenter/user/following", request.url.encodedPath)
        assertEquals("2", request.url.queryParameter("page"))
        assertEquals("9", request.url.queryParameter("page_size"))
        assertEquals(session.cookie(), request.header("Cookie"))
        body = """{"code":-101}"""
        assertThrows(Expired::class.java) { liveFollowing(session, 1, client) }
        body = """{"code":-352}"""
        assertThrows(AccountFailure::class.java) { liveFollowing(session, 1, client) }
    }

    @Test fun searchPageShowsRoomsThenAnchors() {
        val opened = CopyOnWriteArrayList<String>()
        show(opened)
        rule.onNode(hasSetTextAction()).performTextInput("测试")
        rule.onNodeWithText("搜索").performClick()
        see("测试直播间")
        see("正在直播 2")
        assertTrue(app.calls.any { "search_type=live_room" in it && "/wbi/search/type" in it })
        rule.onNodeWithText("测试直播间").performClick()
        assertEquals("live:41", opened.last())

        rule.onNodeWithText("主播").performClick()
        see("测试主播")
        see("主播 3")
        rule.onNodeWithText("测试主播").performClick()
        assertEquals("user:9", opened.last())
        rule.onAllNodesWithText("进入直播间")[0].performClick()
        assertEquals("live:41", opened.last())
        rule.onNodeWithText("无 UID").performClick()
        assertEquals("live:77", opened.last())
    }

    @Test fun digitsOpenTheRoomDirectly() {
        val opened = CopyOnWriteArrayList<String>()
        show(opened)
        rule.onNode(hasSetTextAction()).performTextInput("41")
        rule.onNodeWithText("搜索").performClick()
        rule.waitForIdle()
        assertEquals(listOf("live:41"), opened.toList())
        assertFalse(app.calls.any { "/search/type" in it })
    }
}
