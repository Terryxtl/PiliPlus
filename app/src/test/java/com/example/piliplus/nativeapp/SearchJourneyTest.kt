package com.example.piliplus.nativeapp

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val JOURNEY_GROUPS = """{"result":[
    {"result_type":"bili_user","data":[{"mid":42,"uname":"<em>作者甲</em>"},{"mid":0},{"mid":-2},{"mid":"NaN"},{"mid":3.5},{"uname":"无效"}]},
    {"result_type":"media_bangumi","data":[{"media_id":22,"season_id":99,"title":"动画甲"}]},
    {"result_type":"media_ft","data":[{"season_id":88,"title":"电影甲"}]},
    {"result_type":"article","data":[{"id":73,"title":"文章甲"}]},
    {"result_type":"live_room","data":[{"roomid":71,"title":"房间甲"}]},
    {"result_type":"unknown","data":[$VIDEO]},
    {"result_type":"video","data":[{"type":"live_room","roomid":72,"title":"房间乙","bvid":"BV17x411w7KC"},$VIDEO]}
],"pageinfo":{"video":{"pages":2}}}"""

class SearchJourneyApp : TestApp() {
    val queries = CopyOnWriteArrayList<HttpUrl>()
    @Volatile var respond: (HttpUrl) -> String = { JOURNEY_GROUPS }
    override val api = Bili { raw ->
        val url = raw.toHttpUrl()
        val data = when (url.encodedPath) {
            "/x/web-interface/nav" -> """{"wbi_img":{"img_url":"${"a".repeat(32)}.png","sub_url":"${"b".repeat(32)}.png"}}"""
            "/x/web-interface/wbi/index/top/feed/rcmd" -> """{"item":[$VIDEO]}"""
            "/x/v2/search/trending/ranking" -> """{"list":[{"keyword":"编程"}]}"""
            "/x/web-interface/wbi/search/type", "/x/web-interface/wbi/search/all/v2" -> {
                queries += url
                respond(url)
            }
            "/xlive/web-room/v1/index/getH5InfoByRoom" ->
                """{"room_info":{"title":"房间详情${url.queryParameter("room_id")}","live_status":0}}"""
            "/x/web-interface/wbi/view" -> VIDEO
            "/x/web-interface/view/detail/tag" -> """[{"tag_id":55,"tag_name":"编程 教程","tag_type":"old_channel"}]"""
            "/x/article/view" -> """{"id":${url.queryParameter("id")},"title":"正文${url.queryParameter("id")}","content":"合成内容"}"""
            else -> "{}"
        }
        """{"code":0,"data":$data}""".toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SearchJourneyApp::class, qualifiers = "w411dp-h850dp")
class SearchJourneyTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as SearchJourneyApp

    private fun shown(label: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        return node.assertIsDisplayed()
    }
    private fun press(label: String) { shown(label).performClick() }
    private fun start() {
        if (rule.activity.resources.configuration.screenWidthDp >= 840) {
            shown("测试投稿")
            rule.onAllNodesWithContentDescription("搜索").onFirst().assertIsDisplayed().performClick()
        } else press("搜索视频、番剧、用户")
        press("编程")
    }
    private fun back() = rule.onNodeWithContentDescription("返回").performClick()
    private fun grid(label: String) = rule.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasText(label))
    )

    @Test fun secondPageArticleReturnsToSamePosition() = returnFromArticle()
    @Config(qualifiers = "w1280dp-h800dp-land")
    @Test fun wideSecondPageArticleReturnsToSamePosition() = returnFromArticle()

    private fun returnFromArticle() {
        app.respond = { url ->
            val items = when (url.queryParameter("page")) {
                "1" -> 1..2
                "2" -> 2..22
                else -> 23..23
            }
            val rows = items.joinToString { """{"id":$it,"title":"专栏$it"}""" }
            """{"result":[$rows],"numPages":3}"""
        }
        start()
        press("专栏")
        press("加载更多")
        shown("专栏3")
        grid("专栏3").performScrollToIndex(16)
        val article = rule.onNodeWithText("专栏17")
        val before = article.assertIsDisplayed().getUnclippedBoundsInRoot()
        article.performClick()
        shown("正文17")
        back()
        shown("专栏").assertIsSelected()
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("专栏1") or hasText("专栏17")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("1", "2"), app.queries.filter { it.queryParameter("search_type") == "article" }.map { it.queryParameter("page") })
        assertEquals(before, article.assertIsDisplayed().getUnclippedBoundsInRoot())
        grid("专栏17").performScrollToNode(hasText("加载更多"))
        press("加载更多")
        shown("专栏23")
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals(listOf("1", "2", "3"), app.queries.filter { it.queryParameter("search_type") == "article" }
            .map { it.queryParameter("page") })
    }

    private fun page(rows: String, pages: Int = 2) =
        """{"numPages":$pages,"result":[{"result_type":"video","data":[$rows]}]}"""
    private fun videos(rows: String, pages: Int = 2) = """{"numPages":$pages,"result":[$rows]}"""
    private val first = """{"bvid":"BV17x411w7KD","title":"第一页"}"""
    private fun pages() = app.queries.map { it.queryParameter("page") }

    private fun returnFromSecondPage() {
        app.respond = { url ->
            if (url.queryParameter("page") == "1") page(first) else {
                val rows = (1..14).joinToString { """{"bvid":"BV${it.toString().padStart(10,'0')}","title":"投稿$it"}""" }
                videos("$rows,$VIDEO")
            }
        }
        start()
        shown("第一页")
        press("加载更多")
        shown("投稿1")
        val grid = rule.onNodeWithTag("searchAll")
        grid.performScrollToNode(hasText("测试投稿"))
        val result = shown("测试投稿")
        val before = result.getUnclippedBoundsInRoot()
        rule.onNodeWithText("第一页").assertIsNotDisplayed()
        result.performClick()
        shown("视频简介内容")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        shown("综合").assertIsSelected()
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("第一页") or hasText("测试投稿")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("1", "2"), pages())
        assertEquals(listOf(null, "video"), app.queries.map { it.queryParameter("search_type") })
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals(before, result.assertIsDisplayed().getUnclippedBoundsInRoot())
    }

    @Test fun narrowSecondPageBack() = returnFromSecondPage()
    @Config(qualifiers = "w1280dp-h800dp-land")
    @Test fun wideSecondPageBack() = returnFromSecondPage()

    @Test fun firstAndAppendRetryThenDedup() {
        var reject = true
        app.respond = { url ->
            if (reject) throw IOException("服务连接失败")
            if (url.queryParameter("page") == "1") page(first) else videos("$first,$VIDEO")
        }
        start()
        shown("服务连接失败")
        reject = false
        press("重试")
        shown("第一页")
        reject = true
        press("加载更多")
        shown("服务连接失败")
        shown("第一页")
        reject = false
        press("重试")
        shown("测试投稿")
        shown("刷新")
        rule.onAllNodesWithText("第一页").assertCountEquals(1)
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals(listOf("1","1","2","2"),pages())
    }

    @Test fun cancelAppendWhenTermChangesThenRetryEmpty() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        app.respond = { url ->
            when {
                url.queryParameter("keyword") == "空白" -> """{"result":[]}"""
                url.queryParameter("page") == "1" -> page(first)
                else -> {
                    started.countDown()
                    try { release.await(UI_WAIT, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {
                        cancelled.countDown()
                        release.await(UI_WAIT, TimeUnit.MILLISECONDS)
                    }
                    returned.countDown()
                    videos(VIDEO)
                }
            }
        }
        start()
        shown("第一页")
        press("加载更多")
        try {
            rule.waitForIdle()
            assertTrue("waiting to start: ${pages()}", started.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("1", "2"), pages())
            rule.onNode(hasSetTextAction()).performTextReplacement("空白")
            rule.onNode(hasSetTextAction()).performImeAction()
            shown("没有找到相关结果")
            assertTrue("waiting to cancel: ${pages()}", cancelled.await(2, TimeUnit.SECONDS))
        } finally {
            release.countDown()
        }
        assertTrue("waiting for stale page: ${pages()}", returned.await(2, TimeUnit.SECONDS))
        rule.onNodeWithText("测试投稿").assertDoesNotExist()
        rule.onNodeWithText("第一页").assertDoesNotExist()
        app.respond = { JOURNEY_GROUPS }
        press("重试")
        shown("动画甲")
        assertEquals(listOf("1","2","1","1"),pages())
    }

    @Test fun voucherNotEmpty() {
        app.respond = { """{"v_voucher":"denied"}""" }
        assertThrows(IOException::class.java) { app.api.searchAll("编程", 1) }
        assertThrows(IOException::class.java) { app.api.searchVideos("编程", 1, SearchVideoFilter()) }
        assertThrows(IOException::class.java) { app.api.search("编程", "article", 1, "", 0) }
        assertThrows(IOException::class.java) { app.api.liveSearch("编程", LiveSearchType.USER, 1) }
    }

    @Test fun mixedLiveCardRoutesToRoom() {
        app.respond = { JOURNEY_GROUPS }
        val data = app.api.searchAll("编程",1)
        val items = data.groups.flatMap { it.entries } + data.videos
        assertEquals("live:72", items.single { it.title == "房间乙" }.id)
        assertEquals("BV17x411w7KC", items.single { it.title == "测试投稿" }.id)
        start()
        // Wait for the first group before asking the lazy grid to scroll past it.
        shown("相关番剧")
        rule.onNodeWithTag("searchAll").performScrollToNode(hasText("房间乙"))
        press("房间乙")
        shown("房间详情72")
        back()
        shown("房间乙")
    }

    @Test fun typedUserDropsInvalidIds() {
        app.respond = { """{"result":[{"mid":42,"uname":"作者甲"},{"mid":0},{"mid":-2},{"mid":"NaN"},{"mid":3.5},{"uname":"无效"}]}""" }
        assertEquals(listOf("user:42"), app.api.search("编程","bili_user",1,"",0).map { it.id })
    }

    @Test fun oneTypedPageEnds() {
        app.respond = { """{"result":[{"id":1,"title":"一篇文章"}],"numPages":1}""" }
        start()
        press("专栏")
        shown("一篇文章")
        rule.onNodeWithText("加载更多").assertDoesNotExist()
    }

    @Test fun moreUsersOpensNativeSpace() {
        app.respond = { url ->
            if (url.queryParameter("search_type") == "bili_user") """{"result":[{"mid":42,"uname":"用户甲"}]}"""
            else """{"top_tlist":{"bili_user":2},"result":[{"result_type":"bili_user","data":[{"mid":42,"uname":"作者甲"}]}]}"""
        }
        start()
        press("查看全部 2 个")
        shown("用户").assertIsSelected()
        press("用户甲")
        shown("投稿")
        assertEquals("bili_user",app.queries.last().queryParameter("search_type"))
        back()
        shown("用户").assertIsSelected()
        shown("用户甲")
    }

    @Test fun tagOpensPopulatedSearchThenReturnsToVideo() {
        app.respond = { page(first,1) }
        press("测试投稿")
        shown("视频简介内容")
        shown("编程 教程").performScrollTo().assertIsDisplayed().performClick()
        shown("综合").assertIsSelected()
        shown("第一页")
        rule.onNode(hasSetTextAction()).assertTextContains("编程 教程")
        assertEquals("编程 教程",app.queries.single().queryParameter("keyword"))
        back()
        shown("视频简介内容")
    }

    @Test fun filteredVideoStartsFirstPageWithoutAllGroups() {
        app.respond = { url ->
            when {
                url.encodedPath.endsWith("all/v2") -> page(first)
                url.queryParameter("duration") == "1" -> """{"result":[{"bvid":"BV17x411w7KF","title":"短视频"}]}"""
                url.queryParameter("order") == "click" -> """{"result":[{"bvid":"BV17x411w7KE","title":"播放排序"}]}"""
                else -> """{"result":[$VIDEO]}"""
            }
        }
        start()
        shown("第一页")
        press("视频")
        shown("测试投稿")
        press("播放多")
        shown("播放排序")
        press("筛选")
        rule.onNodeWithText("0-10分钟").performScrollTo().assertIsDisplayed().performClick()
        shown("短视频")
        rule.onNodeWithText("播放排序").assertDoesNotExist()
        rule.onNodeWithText("第一页").assertDoesNotExist()
        assertEquals("click",app.queries.last().queryParameter("order"))
        assertEquals("1",app.queries.last().queryParameter("duration"))
        assertEquals(listOf("1","1","1","1"),pages())
    }

    @Test fun voucherVisibleOnLaunch() {
        app.respond = { """{"v_voucher":"denied"}""" }
        start()
        shown("服务限制了本次访问，请稍后重试")
        shown("重试")
        assertEquals(listOf("1"), pages())
        app.respond = { page(first, 1) }
        press("重试")
        shown("第一页")
        assertEquals(listOf("1", "1"), pages())
        rule.onNodeWithText("没有找到相关结果").assertDoesNotExist()
    }

    @Test fun filterCancelsOldAppendAndStartsFromFirstPage() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        app.respond = { url ->
            when {
                url.queryParameter("order") == "click" -> videos("""{"bvid":"BV17x411w7KE","title":"新排序"}""", 1)
                url.queryParameter("page") == "1" -> page(first)
                else -> {
                    started.countDown()
                    try { release.await(UI_WAIT, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {
                        cancelled.countDown()
                        release.await(UI_WAIT, TimeUnit.MILLISECONDS)
                    }
                    returned.countDown()
                    videos(VIDEO)
                }
            }
        }
        start()
        shown("第一页")
        press("加载更多")
        try {
            rule.waitForIdle()
            assertTrue(started.await(2,TimeUnit.SECONDS))
            press("播放多")
            shown("新排序")
            assertTrue(cancelled.await(2,TimeUnit.SECONDS))
        } finally { release.countDown() }
        assertTrue(returned.await(2,TimeUnit.SECONDS))
        shown("新排序")
        rule.onNodeWithText("测试投稿").assertDoesNotExist()
        rule.onNodeWithText("第一页").assertDoesNotExist()
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals(listOf("1","2","1"),pages())
        assertEquals("click",app.queries.last().queryParameter("order"))
        press("默认排序")
        shown("第一页")
        assertNull(app.queries.last().queryParameter("order"))
        assertEquals("1",app.queries.last().queryParameter("page"))
    }

    @Test fun filtersAcrossTabsKeywordsAndClear() {
        app.respond = { url ->
            when {
                url.queryParameter("search_type") == "article" -> """{"result":[{"id":2,"title":"文章乙"}]}"""
                url.encodedPath.endsWith("all/v2") -> page(first)
                else -> """{"result":[$VIDEO]}"""
            }
        }
        start()
        shown("第一页")
        press("视频")
        shown("测试投稿")
        fun choose(label:String) {
            press("筛选")
            rule.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            shown("测试投稿")
        }
        press("播放多")
        shown("测试投稿")
        choose("0-10分钟")
        choose("科技")
        choose("最近一周")
        val filtered = app.queries.last()
        assertEquals("click",filtered.queryParameter("order"))
        assertEquals("1",filtered.queryParameter("duration"))
        assertEquals("188",filtered.queryParameter("tids"))
        assertNotNull(filtered.queryParameter("pubtime_begin_s"))
        assertNotNull(filtered.queryParameter("pubtime_end_s"))
        press("专栏")
        shown("文章乙")
        val article = app.queries.last()
        assertNull(article.queryParameter("tids"))
        assertNull(article.queryParameter("pubtime_begin_s"))
        assertNull(article.queryParameter("duration"))
        assertNull(article.queryParameter("order"))
        assertEquals("0", article.queryParameter("category_id"))
        val requests = app.queries.size
        press("综合")
        shown("第一页")
        shown("默认排序").assertIsSelected()
        press("视频")
        shown("测试投稿")
        shown("播放多").assertIsSelected()
        assertEquals(requests, app.queries.size)
        rule.onNode(hasSetTextAction()).performTextReplacement("另一词")
        rule.onNode(hasSetTextAction()).performImeAction()
        shown("测试投稿")
        val other = app.queries.last()
        assertEquals("另一词",other.queryParameter("keyword"))
        assertEquals("1",other.queryParameter("page"))
        rule.onNodeWithContentDescription("清空输入").performClick()
        shown("热搜")
        rule.onNode(hasSetTextAction()).performTextInput("第三词")
        press("搜索")
        shown("测试投稿")
        val cleared = app.queries.last()
        assertEquals("第三词",cleared.queryParameter("keyword"))
        assertTrue("new keyword still carries previous filters",listOf("order","duration","tids","pubtime_begin_s","pubtime_end_s").all { other.queryParameter(it)==null && cleared.queryParameter(it)==null })
    }

    @Test fun restrictedAppendRetriesSamePageWithoutLeakingVoucher() {
        var denied = true
        app.respond = { url ->
            when {
                url.queryParameter("page") == "1" -> page(first)
                denied -> """{"v_voucher":"private"}"""
                else -> videos(VIDEO)
            }
        }
        start()
        press("加载更多")
        shown("第一页")
        shown("服务限制了本次访问，请稍后重试")
        rule.onNodeWithText("private", substring = true).assertDoesNotExist()
        denied = false
        press("重试")
        shown("测试投稿")
        assertEquals(listOf("1", "2", "2"), pages())
        assertTrue(app.queries.none { "private" in it.toString() })
    }

    @Test fun videoOnePageEnds() {
        app.respond = { url ->
            if (url.encodedPath.endsWith("all/v2")) page(first) else """{"numPages":1,"result":[$VIDEO]}"""
        }
        start()
        shown("第一页")
        press("视频")
        shown("测试投稿")
        rule.onNodeWithText("加载更多").assertDoesNotExist()
    }

    @Test fun articleAndUserFiltersUseIndependentParametersAndResetForNextTerm() {
        app.respond = { url ->
            when (url.queryParameter("search_type")) {
                "article" -> """{"result":[{"id":2,"title":"专栏结果"}],"numPages":1}"""
                "bili_user" -> """{"result":[{"mid":42,"uname":"用户结果"}],"numPages":1}"""
                else -> page(first)
            }
        }
        fun choose(label: String, result: String) {
            val count = app.queries.size
            press("筛选")
            rule.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            shown(result)
            rule.onNodeWithText("没有找到相关结果").assertDoesNotExist()
            rule.onAllNodesWithTag("skeleton").assertCountEquals(0)
            rule.onNodeWithText("加载更多").assertDoesNotExist()
            assertEquals(count + 1, app.queries.size)
            assertEquals("1", app.queries.last().queryParameter("page"))
        }
        start()
        press("专栏")
        shown("专栏结果")
        choose("最多评论", "专栏结果")
        choose("笔记", "专栏结果")
        val article = app.queries.last()
        assertEquals("41", article.queryParameter("category_id"))
        assertEquals("scores", article.queryParameter("order"))
        assertNull(article.queryParameter("user_type"))
        press("用户")
        shown("用户结果")
        choose("粉丝数由低到高", "用户结果")
        choose("认证用户", "用户结果")
        val user = app.queries.last()
        assertEquals("fans", user.queryParameter("order"))
        assertEquals("1", user.queryParameter("order_sort"))
        assertEquals("3", user.queryParameter("user_type"))
        assertNull(user.queryParameter("category_id"))
        press("专栏")
        shown("分区：笔记")
        shown("排序：最多评论")
        rule.onNode(hasSetTextAction()).performTextReplacement("文学")
        rule.onNode(hasSetTextAction()).performImeAction()
        shown("专栏结果")
        assertNull(app.queries.last().queryParameter("order"))
        assertEquals("0", app.queries.last().queryParameter("category_id"))
        press("用户")
        shown("用户结果")
        assertNull(app.queries.last().queryParameter("order"))
        assertEquals("0", app.queries.last().queryParameter("user_type"))
    }
}
