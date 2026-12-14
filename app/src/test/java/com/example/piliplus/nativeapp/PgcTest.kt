package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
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
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

private const val CONDITIONS = """{"order":[{"field":"3","name":"追番人数","sort":"0"},{"field":"0","name":"更新时间","sort":"0"},
    {"field":"","name":"空"}],
    "filter":[{"field":"season_version","name":"类型","values":[{"keyword":"-1","name":"全部"},{"keyword":"1","name":"正片"}]},
    {"field":"page","name":"保留","values":[{"keyword":"9","name":"不该出现"}]},
    {"field":"area","name":"地区","values":[]},
    {"field":"year","name":"年份","values":[{"keyword":"-1","name":"全部"},{"keyword":"[2024,2025)","name":"2024"}]}]}"""

private const val RESULTS = """{"has_next":1,"list":[{"season_id":7,"title":"索引番剧","cover":"//i0.hdslb.com/a.jpg",
    "index_show":"更新至第3话","order":"1.2万追番","badge":"独家","media_id":70},{"title":"无编号"}]}"""

private const val SHORT = """{"count":2,"next":"c1","list":[
    {"review_id":11,"content":"短评正文","score":8,"author":{"mid":42,"uname":"评论者","avatar":"//i0.hdslb.com/f.jpg"},
     "stat":{"likes":12345},"push_time_str":"3天前","progress":"看到第2话"},
    {"review_id":12,"content":"第二条","score":10,"mid":43,"author":{"uname":"另一位"},"ctime":0}]}"""

private const val LONG = """{"total":1,"next":"0","list":[{"review_id":21,"title":"长评标题","content":"长评摘要",
    "score":6,"article_id":9,"author":{"mid":44,"uname":"长评作者"},"stat":{"likes":3}}]}"""

class PgcApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/review/short/list" in url -> """{"code":0,"data":$SHORT}"""
            "/review/long/list" in url -> """{"code":0,"data":$LONG}"""
            "/index/condition" in url -> """{"code":0,"data":$CONDITIONS}"""
            "/index/result" in url -> """{"code":0,"data":$RESULTS}"""
            "/view/web/season" in url -> """{"code":0,"result":{"season_id":99,"media_id":990}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PgcApp::class)
class PgcTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as PgcApp

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    @Test fun conditionsKeepUsableRowsAndDefaults() {
        val conditions = app.api.pgcIndexFilters(1)
        assertTrue(app.calls.last().contains("season_type=1") && app.calls.last().contains("type=0"))
        assertEquals(listOf("3", "0"), conditions.orders.map { it.field })
        assertEquals(listOf("season_version", "year"), conditions.filters.map { it.field })
        assertEquals(mapOf("season_version" to "-1", "year" to "-1"), conditions.selection(emptyMap()))
        assertEquals(mapOf("season_version" to "1", "year" to "-1"),
            conditions.selection(mapOf("season_version" to "1", "year" to "bogus")))
        assertEquals("3", conditions.order(""))
        assertEquals("0", conditions.order("0"))
        app.api.pgcIndexFilters(102)
        assertTrue(app.calls.last().contains("index_type=102"))
        assertFalse(app.calls.last().contains("season_type"))
    }

    @Test fun indexRequestAndResults() {
        val chunk = app.api.pgcIndex(4, mapOf("year" to "[2024,2025)", "page" to "9"), "0", 2)
        val url = app.calls.last()
        assertTrue(url, "/pgc/season/index/result?" in url)
        for (part in listOf("year=%5B2024%2C2025%29", "order=0", "season_type=4", "type=0", "page=2", "pagesize=21"))
            assertTrue(part, part in url)
        assertFalse("page=9" in url)
        assertEquals(1, chunk.entries.size)
        val entry = chunk.entries.single()
        assertEquals("ss:7", entry.id)
        assertEquals("索引番剧", entry.title)
        assertEquals("https://i0.hdslb.com/a.jpg", entry.image)
        assertEquals("更新至第3话 · 1.2万追番", entry.by)
        assertEquals("独家", entry.info)
        assertTrue(chunk.more)
        assertFalse(parsePgcIndex(JSONObject("""{"has_next":0,"list":[{"season_id":1,"title":"末页"}]}""")).more)
        assertEquals(PGC_INDEX_KINDS.first(), pgcIndexKind(12345))
    }

    @Test fun picksSurviveEncoding() {
        val picks = mapOf("season_version" to "1", "year" to "[2024,2025)", "style_id" to "")
        assertEquals(picks, decodePicks(encodePicks(picks)))
        assertEquals(emptyMap<String, String>(), decodePicks(""))
    }

    @Test fun reviewsParseAndPaginate() {
        val first = app.api.pgcReviews(5, PgcReviewKind.SHORT, PgcReviewSort.DEFAULT, "")
        assertFalse("cursor=" in app.calls.last())
        assertTrue("media_id=5" in app.calls.last() && "sort=0" in app.calls.last() && "ps=20" in app.calls.last())
        assertEquals(2, first.total)
        assertEquals("c1", first.next)
        val top = first.reviews.first()
        assertEquals(PgcReview(11, "42", "评论者", "https://i0.hdslb.com/f.jpg", 4, "", "短评正文", 12345,
            "3天前", "看到第2话", 0, ""), top)
        assertNull(top.target)
        assertEquals("43", first.reviews[1].mid)
        assertEquals(5, first.reviews[1].stars)
        assertFalse(first.ends("", 1, PgcReviewKind.SHORT, PgcReviewSort.DEFAULT))
        assertTrue(first.ends("", 2, PgcReviewKind.SHORT, PgcReviewSort.DEFAULT))
        assertTrue(first.ends("c1", 1, PgcReviewKind.SHORT, PgcReviewSort.DEFAULT))
        app.api.pgcReviews(5, PgcReviewKind.LONG, PgcReviewSort.LATEST, "c1")
        assertTrue("cursor=c1" in app.calls.last() && "sort=1" in app.calls.last())
        val long = parsePgcReviews(JSONObject(LONG))
        assertEquals("article:9", long.reviews.single().target)
        assertTrue(long.ends("", 1, PgcReviewKind.LONG, PgcReviewSort.DEFAULT))
        val linked = parsePgcReviews(JSONObject("""{"list":[{"review_id":1,"content":"x","url":"javascript:alert(1)"},
            {"review_id":2,"content":"y","url":"//www.bilibili.com/bangumi/media/md1"}]}"""))
        assertEquals(-1, linked.total)
        assertNull(linked.reviews[0].target)
        assertEquals("https://www.bilibili.com/bangumi/media/md1", linked.reviews[1].target)
        assertThrows(IllegalArgumentException::class.java) { app.api.pgcReviews(0, PgcReviewKind.SHORT, PgcReviewSort.DEFAULT, "") }
    }

    @Test fun mediaIdComesFromSeason() {
        assertEquals(990L, app.api.seasonMediaId("ss:99"))
        assertTrue("season_id=99" in app.calls.last())
        assertEquals(990L, app.api.seasonMediaId("ep:3"))
        assertTrue("ep_id=3" in app.calls.last())
        val missing = Bili { """{"code":0,"result":{"season_id":99}}""".toByteArray() }
        assertThrows(IOException::class.java) { missing.seasonMediaId("ss:99") }
    }

    @Test fun reviewPageOpensAuthorsAndLongReviews() {
        val opened = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { PgcReviewPage("pgcReview:5", { opened += it }, {}) }
            }
        }
        see("短评正文")
        see("共 2 条短评")
        see("1.2万 赞", substring = true)
        rule.onNodeWithText("评论者").performClick()
        assertEquals("user:42", opened.last())
        rule.onNodeWithText("长评").performClick()
        see("长评标题")
        rule.onNodeWithText("长评摘要").performClick()
        assertEquals("article:9", opened.last())
        rule.onNodeWithText("最新").performClick()
        rule.waitUntil(UI_WAIT) { app.calls.any { "/review/long/list" in it && "sort=1" in it } }
    }

    private fun see(text: String, substring: Boolean) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }
}
