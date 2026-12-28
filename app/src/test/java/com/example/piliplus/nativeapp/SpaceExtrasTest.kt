package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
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

private const val EXTRAS_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val EXTRAS_AUDIO = """{"code":0,"data":{"totalSize":3,"pageSize":20,"data":[
 {"id":7,"uid":42,"title":"音频一","cover":"http://i0.hdslb.com/au.jpg","ctime":1700000000000,"statistic":{"play":12000,"comment":3}},
 {"id":8,"title":"音频二","cover":"","ctime":1700000000},
 {"id":0,"title":"无编号"}]}}"""

private const val EXTRAS_COURSES = """{"code":0,"data":{"items":[
 {"season_id":55,"title":"课程一","cover":"//i0.hdslb.com/c.jpg","status":"已完结","marks":["共10课时",null,""],"ctime":"1700000000"},
 {"season_id":0,"title":"无编号"}],"page":{"next":false}}}"""

private const val EXTRAS_COMICS = """{"code":0,"data":{"count":25,"item":[
 {"title":"漫画一","cover":"https://i0.hdslb.com/m.jpg","param":"26009","styles":"热血/冒险","label":"连载中"},
 {"title":"无编号","param":""}]}}"""

private const val EXTRAS_GUARD = """{"code":0,"data":{"has_more":1,"guard_top_list":[
 {"uid":1,"username":"总督甲","face":"http://i0.hdslb.com/1.jpg","guard_level":1},
 {"uid":2,"username":"提督乙","face":"","guard_level":2},
 {"uid":3,"username":"舰长丙","face":"","guard_level":3},
 {"uid":4,"username":"舰长丁","face":"","guard_level":3},
 {"uid":0,"username":"无编号","guard_level":3}]}}"""

private const val EXTRAS_UPOWER = """{"code":0,"data":{"privilege_type":0,"rank_info":[
 {"mid":11,"nickname":"充电甲","avatar":"//i0.hdslb.com/u.jpg","day":120},
 {"mid":12,"nickname":"充电乙","avatar":"","day":3},
 {"mid":0,"nickname":"无编号","day":1}],
 "level_info":[{"privilege_type":10,"name":"包月充电","member_total":5},{"privilege_type":20,"name":"高档","member_total":1}]}}"""

private const val EXTRAS_ARCHIVE = """{"code":0,"data":{"list":{"vlist":[
 {"bvid":"BV17x411w7KC","title":"网页投稿一","pic":"//i0.hdslb.com/a.jpg","author":"测试作者","mid":42,"play":15000},
 {"bvid":"bad","title":"无效"}],
 "slist":[{"special_type":"charging","name":"充电专属","count":2,"tid":0},{"name":"","count":1}],
 "tlist":{"4":{"tid":4,"name":"游戏","count":3},"196":{"tid":196,"name":"课程","count":1}}},
 "page":{"pn":1,"ps":30,"count":45}}}"""

private const val EXTRAS_ARCHIVE_2 = """{"code":0,"data":{"list":{"vlist":[
 {"bvid":"BV1xx411c7mD","title":"网页投稿二","pic":"//i0.hdslb.com/b.jpg","author":"测试作者","mid":42,"play":5}]},
 "page":{"pn":2,"ps":30,"count":45}}}"""

private const val EXTRAS_CHARGING = """{"code":0,"data":{"list":{"vlist":[
 {"bvid":"BV1xx411c7mD","title":"充电视频","pic":"//i0.hdslb.com/b.jpg","author":"测试作者","mid":42,"play":5}]},
 "page":{"pn":1,"ps":30,"count":2}}}"""

private const val EXTRAS_SEASON = """{"code":0,"data":{"meta":{"name":"合集&amp;名","total":2},"archives":[
 {"bvid":"BV17x411w7KC","title":"合集视频","pic":"https://i0.hdslb.com/v.jpg","stat":{"view":9}},
 {"bvid":"","title":"无效"}],"page":{"page_num":1,"page_size":30,"total":2}}}"""

private const val EXTRAS_SERIES = """{"code":0,"data":{"archives":[
 {"bvid":"BV1xx411c7mD","title":"系列视频","pic":"https://i0.hdslb.com/s.jpg","stat":{"view":10}}],"page":{"num":1,"size":30,"total":61}}}"""

class SpaceExtrasApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> EXTRAS_NAV
            "/audio/music-service/web/song/upper" in url -> EXTRAS_AUDIO
            "/pugv/app/web/season/page" in url -> EXTRAS_COURSES
            "/x/v2/space/comic" in url -> EXTRAS_COMICS
            "/guard/MainGuardCardAll" in url -> EXTRAS_GUARD
            "/upower/up/member/rank/v2" in url -> EXTRAS_UPOWER
            "/arc/search" in url && "special_type=charging" in url -> EXTRAS_CHARGING
            "/arc/search" in url && "pn=2" in url -> EXTRAS_ARCHIVE_2
            "/arc/search" in url -> EXTRAS_ARCHIVE
            "/seasons_archives_list" in url -> EXTRAS_SEASON
            "/series/archives" in url -> EXTRAS_SERIES
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SpaceExtrasApp::class)
class SpaceExtrasTest {
    // Schedule IO completions on the Compose test clock, outside the current layout pass.
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @get:Rule val rule = createComposeRule(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = RuntimeEnvironment.getApplication() as SpaceExtrasApp

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    private fun page(screen: String, opened: MutableList<String>) {
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { SpaceExtraPage(screen, { opened += it }, {}) }
            }
        }
    }

    @Test fun parsesAudioAndDropsItemsWithoutId() {
        val page = parseSpaceAudio(JSONObject(EXTRAS_AUDIO).getJSONObject("data"), 1, 20)
        assertEquals(listOf("audio:7", "audio:8"), page.items.map { it.id })
        assertEquals("https://i0.hdslb.com/au.jpg", page.items[0].image)
        // Milliseconds and seconds both read as the same Beijing date.
        assertEquals("1.2万 播放 · 3 评论 · 2023-11-15", page.items[0].info)
        assertEquals("2023-11-15", page.items[1].info)
        assertFalse(page.more)
        assertEquals("", extrasDate(0))

        app.api.spaceAudio(42, 2)
        val url = app.calls.last()
        assertTrue(url.startsWith("https://api.bilibili.com/audio/music-service/web/song/upper?"))
        assertTrue("uid=42" in url && "pn=2" in url && "ps=20" in url)
    }

    @Test fun parsesCoursesAndComics() {
        val courses = app.api.spaceCourses(42, 1)
        assertEquals(Entry("https://www.bilibili.com/cheese/play/ss55", "课程一", "https://i0.hdslb.com/c.jpg",
            info = "已完结 · 共10课时"), courses.items.single())
        assertFalse(courses.more)
        assertTrue("mid=42" in app.calls.last() && "ps=30" in app.calls.last())

        val comics = app.api.spaceComics(42, 1)
        assertEquals(Entry("https://manga.bilibili.com/detail/mc26009", "漫画一", "https://i0.hdslb.com/m.jpg",
            info = "热血/冒险 · 连载中"), comics.items.single())
        assertTrue(comics.more)
        val url = app.calls.last()
        assertTrue(url.startsWith("https://app.bilibili.com/x/v2/space/comic?") && "vmid=42" in url)
    }

    @Test fun parsesGuardAndUpowerRank() {
        val guard = app.api.spaceGuard(42, 1)
        assertEquals(listOf(1L, 2L, 3L, 4L), guard.items.map { it.mid })
        assertEquals(listOf("总督", "提督", "舰长", "舰长"), guard.items.map { it.badge })
        assertEquals("https://i0.hdslb.com/1.jpg", guard.items[0].face)
        assertEquals("user:1", guard.items[0].route)
        assertTrue(guard.more)
        val guardUrl = app.calls.last()
        assertTrue(guardUrl.startsWith("https://api.live.bilibili.com/xlive/app-ucenter/v1/guard/MainGuardCardAll?"))
        assertTrue("ruid=42" in guardUrl && "page=1" in guardUrl)

        val rank = app.api.spaceUpowerRank(42)
        assertEquals(listOf(SpacePerson(11, "充电甲", "https://i0.hdslb.com/u.jpg", "120 天"),
            SpacePerson(12, "充电乙", "", "3 天")), rank.people)
        assertEquals(listOf(UpowerLevel(10, "包月充电", 5), UpowerLevel(20, "高档", 1)), rank.levels)
        assertTrue("up_mid=42" in app.calls.last() && "privilege_type" !in app.calls.last())
        app.api.spaceUpowerRank(42, 20)
        assertTrue("privilege_type=20" in app.calls.last())
        assertThrows(IllegalArgumentException::class.java) { app.api.spaceGuard(0, 1) }
    }

    @Test fun signedUpowerReadSendsSessionAsGet() {
        val seen = CopyOnWriteArrayList<okhttp3.Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seen.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(EXTRAS_UPOWER.toByteArray().toResponseBody()).build()
        }.build()
        val session = Session(9, "sess", "csrf")
        assertEquals(2, AccountApi(client).spaceUpowerRank(session, 42, 10).people.size)
        val request = seen.single()
        assertEquals("GET", request.method)
        assertEquals("/x/upower/up/member/rank/v2", request.url.encodedPath)
        assertEquals("42", request.url.queryParameter("up_mid"))
        assertEquals("10", request.url.queryParameter("privilege_type"))
        assertEquals(session.cookie(), request.header("Cookie"))
    }

    @Test fun webArchiveIsSignedAndFiltered() {
        val page = app.api.spaceArchive(42, 1, "stow")
        assertEquals(listOf("BV17x411w7KC"), page.items.map { it.id })
        assertEquals(45, page.total)
        assertEquals(2, extrasPages(page.total))
        assertEquals(listOf(ArchiveTag(0, "charging", "充电专属", 2), ArchiveTag(196, "", "课程", 1)), page.tags)
        assertEquals("充电专属 2", page.tags[0].label)
        var url = app.calls.last()
        assertTrue(url.contains("order=stow") && url.contains("w_rid=") && url.contains("tid=0"))

        app.api.spaceArchive(42, 1, "pubdate", page.tags[0])
        url = app.calls.last()
        assertTrue(url.contains("special_type=charging") && url.contains("tid=0"))
        app.api.spaceArchive(42, 1, "pubdate", page.tags[1])
        url = app.calls.last()
        assertTrue(url.contains("tid=196") && !url.contains("special_type"))
        assertThrows(IllegalArgumentException::class.java) { app.api.spaceArchive(42, 1, "random") }
    }

    @Test fun seasonAndSeriesPages() {
        val season = app.api.spaceSeriesPage(42, 7, series = false, page = 1, reverse = true)
        assertEquals(listOf("BV17x411w7KC"), season.items.map { it.id })
        assertEquals("合集&名", season.name)
        assertEquals(2, season.total)
        assertTrue(app.calls.last().contains("season_id=7") && app.calls.last().contains("sort_reverse=true"))

        val series = app.api.spaceSeriesPage(42, 9, series = true, page = 2, reverse = false)
        assertEquals("", series.name)
        assertEquals(3, extrasPages(series.total))
        val url = app.calls.last()
        assertTrue(url.contains("/x/series/archives") && url.contains("series_id=9") && url.contains("sort=desc") && url.contains("pn=2"))
        assertEquals("spaceSeries:42:9", spaceCollectionRoute(42, SpaceCollection(9, true, "系列")))
        assertEquals("spaceSeason:42:7", spaceCollectionRoute(42, SpaceCollection(7, false, "合集")))
    }

    @Test fun routesParseStrictly() {
        assertEquals(SpaceExtraRoute.Extra("audio", 42), parseSpaceExtraRoute("spaceExtra:audio:42"))
        assertEquals(SpaceExtraRoute.Collection(42, 7, false), parseSpaceExtraRoute("spaceSeason:42:7"))
        assertEquals(SpaceExtraRoute.Collection(42, 9, true), parseSpaceExtraRoute("spaceSeries:42:9"))
        for (bad in listOf("spaceExtra:other:42", "spaceExtra:audio:0", "spaceExtra:audio:-1", "spaceExtra:audio",
            "spaceSeason:42", "spaceSeries:42:x", "spaceExtra:audio:42:1", "user:42"))
            assertNull(bad, parseSpaceExtraRoute(bad))
        // Every browser route stays on a bilibili.com host, which PiliApp.external requires.
        assertEquals("audio:1", audioRoute(1))
        for (url in listOf(courseRoute(1), comicRoute(1), upowerPayRoute(1)))
            assertTrue(url, android.net.Uri.parse(url).host!!.endsWith(".bilibili.com"))
    }

    @Test fun audioPageOpensNativeAudioRoute() {
        val opened = CopyOnWriteArrayList<String>()
        page("spaceExtra:audio:42", opened)
        see("音频一")
        see("音频")
        rule.onNodeWithText("音频一").performClick()
        assertEquals("audio:7", opened.last())
        rule.onNodeWithContentDescription("进入空间").performClick()
        assertEquals("user:42", opened.last())
    }

    @Test fun webVideosPageTurnsPagesAndFilters() {
        val opened = CopyOnWriteArrayList<String>()
        page("spaceExtra:videos:42", opened)
        see("网页投稿一")
        see("共 45 视频")
        see("1 / 2")
        rule.onNodeWithText("下一页").performSemanticsAction(SemanticsActions.OnClick)
        see("网页投稿二")
        assertTrue(app.calls.any { "/arc/search" in it && "pn=2" in it })
        see("充电专属 2")
        rule.onNodeWithText("充电专属 2").performSemanticsAction(SemanticsActions.OnClick)
        see("充电视频")
        assertTrue(app.calls.any { "special_type=charging" in it })
    }

    @Test fun guardPageShowsPodiumAndOpensMember() {
        val opened = CopyOnWriteArrayList<String>()
        page("spaceExtra:guard:42", opened)
        see("总督甲")
        see("舰长丁")
        rule.onNodeWithText("舰长丁").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("user:4", opened.last())
    }

    @Test fun menuOpensExtraRoutes() {
        val opened = CopyOnWriteArrayList<String>()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { SpaceExtrasMenu(42, { opened += it }) }
            }
        }
        rule.onNodeWithContentDescription("更多空间内容").performClick()
        see("舰队")
        rule.onNodeWithText("舰队").performClick()
        assertEquals(listOf("spaceExtra:guard:42"), opened.toList())
    }

    @Test fun invalidRouteShowsMessage() {
        page("spaceExtra:nothing:42", mutableListOf())
        see("无效的空间链接")
    }
}
