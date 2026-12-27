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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val FORWARD = """{"id_str":"900000000000000001","type":"DYNAMIC_TYPE_FORWARD",
    "basic":{"comment_id_str":"900000000000000001","comment_type":17,"rid_str":"900000000000000001"},
    "modules":{
      "module_author":{"name":"作者甲","mid":42,"face":"//i0.hdslb.com/face.jpg","pub_time":"3小时前","pub_action":""},
      "module_dynamic":{"desc":{"text":"raw","rich_text_nodes":[
          {"type":"RICH_TEXT_NODE_TYPE_TEXT","orig_text":"转发理由 ","text":"转发理由 "},
          {"type":"RICH_TEXT_NODE_TYPE_AT","orig_text":"@乙","text":"@乙","rid":"7"},
          {"type":"RICH_TEXT_NODE_TYPE_EMOJI","orig_text":"[doge]","text":"[doge]","emoji":{"icon_url":"https://i0.hdslb.com/e.png"}},
          {"type":"RICH_TEXT_NODE_TYPE_WEB","orig_text":"https://www.bilibili.com/video/BV17x411w7KC","text":"网页链接","jump_url":"https://www.bilibili.com/video/BV17x411w7KC"},
          {"type":"RICH_TEXT_NODE_TYPE_TEXT","orig_text":"\n","text":"\n"}]},
        "major":null,"topic":{"id":55,"name":"合成话题","jump_url":"//m.bilibili.com/topic-detail?topic_id=55"}},
      "module_stat":{"forward":{"count":3},"comment":{"count":12},"like":{"count":12345}}},
    "orig":{"id_str":"800000000000000002","type":"DYNAMIC_TYPE_AV","modules":{
      "module_author":{"name":"UP主","mid":"8","pub_action":"投稿了视频"},
      "module_dynamic":{"desc":{"text":"视频简介","rich_text_nodes":[]},"major":{"type":"MAJOR_TYPE_ARCHIVE",
        "archive":{"bvid":"BV17x411w7KC","aid":170001,"title":"合成视频","cover":"http://i0.hdslb.com/c.jpg",
          "duration_text":"03:00","stat":{"play":"1.2万"}}}}}}}"""

private const val DRAW = """{"id_str":"700000000000000003","type":"DYNAMIC_TYPE_DRAW",
    "basic":{"comment_id_str":"123","comment_type":11},
    "modules":{"module_author":{"name":"画师","mid":9,"pub_time":"昨天"},
      "module_dynamic":{"desc":null,"major":{"type":"MAJOR_TYPE_OPUS","opus":{"title":"图文标题",
        "summary":{"text":"图文正文","rich_text_nodes":[{"type":"RICH_TEXT_NODE_TYPE_TEXT","orig_text":"图文正文","text":"图文正文"}]},
        "pics":[{"url":"http://i0.hdslb.com/bfs/a.jpg","width":800,"height":600},{"url":"https://evil.example.com/b.jpg"},
          {"url":"//i1.hdslb.com/bfs/c.png","width":10,"height":20},{"url":"http://i0.hdslb.com/bfs/a.jpg"}]}},
        "additional":{"type":"ADDITIONAL_TYPE_VOTE","vote":{"title":"投票标题","join_num":12000}}},
      "module_stat":{"forward":{"count":0},"comment":{"count":1},"like":{"count":2}}}}"""

private const val REPOSTS = """{"has_more":true,"offset":"next1","total":2,"items":[
    {"id_str":"500000000000000005","pub_time":"1小时前","user":{"mid":7,"name":"转发者乙","face":"https://i0.hdslb.com/f.jpg"},
      "desc":{"text":"转发了","rich_text_nodes":[{"type":"RICH_TEXT_NODE_TYPE_TEXT","orig_text":"转发了","text":"转发了"}]}},
    {"user":{"mid":0,"name":"无号"},"desc":{"text":""}}]}"""

private const val LIKES = """{"has_more":false,"offset":"","total":1,"items":[
    {"mid":"8","name":"点赞者丙","face":"//i0.hdslb.com/g.jpg","action":"赞了","desc":""}]}"""

private const val TOPIC_FEED = """{"has_more":false,"offset":"","items":[{"topic_type":"DYNAMIC","dynamic_card_item":$DRAW},
    {"topic_type":"DYNAMIC","dynamic_card_item":{"type":"DYNAMIC_TYPE_NONE"}}],
    "topic_sort_by_conf":{"show_sort_by":2,"all_sort_by":[{"sort_by":2,"sort_name":"热门"},{"sort_by":3,"sort_name":"最新"}]}}"""

private const val TOPIC_TOP = """{"top_details":{"topic_item":{"id":55,"name":"合成话题","view":12345,"discuss":67,"description":"话题简介"}}}"""

private const val DYN_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

class DynamicApp : TestApp() {
    @Volatile var headerGate: CountDownLatch? = null
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> DYN_NAV
            "/detail/forward?" in url -> """{"code":0,"data":$REPOSTS}"""
            "/detail/reaction?" in url -> """{"code":0,"data":$LIKES}"""
            "/web-dynamic/v1/detail?" in url -> """{"code":0,"data":{"item":$FORWARD}}"""
            "/feed/topic?" in url && "sort_by=3" in url -> {
                val latest = TOPIC_FEED.replace("图文标题", "最新投稿").replace("\"show_sort_by\":2", "\"show_sort_by\":3")
                """{"code":0,"data":{"topic_card_list":$latest}}"""
            }
            "/feed/topic?" in url -> """{"code":0,"data":{"topic_card_list":$TOPIC_FEED}}"""
            "/topic/web/details/top?" in url -> {
                check(headerGate?.await(UI_WAIT, TimeUnit.MILLISECONDS) != false)
                """{"code":0,"data":$TOPIC_TOP}"""
            }
            "/topic/web/dynamic/rcmd?" in url -> """{"code":0,"data":{"topic_items":[{"id":55,"name":"合成话题","view":100,"discuss":2},{"id":0,"name":"坏"}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DynamicApp::class)
class DynamicTest {
    @get:Rule val rule = createComposeRule()

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    private fun show(route: String, opened: MutableList<String>) {
        val app = RuntimeEnvironment.getApplication() as DynamicApp
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { DynamicPage(route, { opened += it }, {}) }
            }
        }
    }

    private fun api(body: (String) -> String) = Bili { url -> body(url).toByteArray() }

    @Test fun forwardWithTextLinksTopicAndOriginalVideo() {
        val urls = mutableListOf<String>()
        val post = api { urls += it; """{"code":0,"data":{"item":$FORWARD}}""" }.dynamic("900000000000000001")
        val url = urls.single()
        assertTrue(url, "/x/polymer/web-dynamic/v1/detail?" in url && "id=900000000000000001" in url &&
            "features=itemOpusStyle" in url)
        assertEquals("900000000000000001", post.id)
        assertEquals(DynamicUser("作者甲", "42", "https://i0.hdslb.com/face.jpg"), post.author)
        assertEquals("user:42", post.author.route)
        assertEquals("3小时前", post.time)
        assertEquals("转发理由 @乙[doge]网页链接", post.text)
        assertEquals(listOf(DynamicLink(5, 7, "user:7"), DynamicLink(13, 17, "BV17x411w7KC")), post.links)
        assertEquals(DynamicTopic(55, "合成话题"), post.topic)
        assertEquals(900000000000000001L, post.commentId)
        assertEquals(17, post.commentType)
        assertEquals(Triple(3L, 12L, 12345L), Triple(post.forwards, post.comments, post.likes))
        assertNull(post.target)
        assertTrue(post.pictures.isEmpty())
        assertEquals("https://t.bilibili.com/900000000000000001", post.url)

        val original = post.original!!
        assertEquals("800000000000000002", original.id)
        assertEquals("UP主", original.author.name)
        assertEquals("投稿了视频", original.time)
        assertEquals("视频简介", original.text)
        assertEquals(DynamicTarget("视频", "合成视频", "https://i0.hdslb.com/c.jpg", "03:00 · 1.2万播放", "BV17x411w7KC"),
            original.target)
        assertNull(original.original)
    }

    @Test fun opusPicturesAreFilteredAndAdditionalCardsKept() {
        val post = parseDynamic(JSONObject(DRAW))
        assertEquals("图文标题", post.title)
        assertEquals("图文正文", post.text)
        assertEquals(listOf(DynamicPicture("https://i0.hdslb.com/bfs/a.jpg", 800, 600),
            DynamicPicture("https://i1.hdslb.com/bfs/c.png", 10, 20)), post.pictures)
        assertEquals(DynamicTarget("投票", "投票标题", "", "1.2万人参与", ""), post.extra)
        assertNull(post.target)
        assertEquals(123L, post.commentId)
        assertEquals(11, post.commentType)
        assertEquals("图文标题", post.shareTitle)
    }

    @Test fun targetsForArticleLivePgcSeasonAndDeletedOriginal() {
        val article = parseDynamic(JSONObject("""{"id_str":"600000000000000004","type":"DYNAMIC_TYPE_ARTICLE",
            "basic":{"comment_id_str":"777","comment_type":12,"rid_str":"777"},"modules":{"module_author":{"name":"作者"},
            "module_dynamic":{"major":{"type":"MAJOR_TYPE_OPUS","opus":{"title":"专栏标题","jump_url":"//www.bilibili.com/read/cv777",
            "summary":{"text":"专栏摘要"},"pics":[{"url":"//i0.hdslb.com/bfs/article/x.jpg"}]}}}}}"""))
        assertEquals("", article.title)
        assertEquals("专栏摘要", article.text)
        assertEquals(DynamicTarget("专栏", "专栏标题", "https://i0.hdslb.com/bfs/article/x.jpg", "", "article:777"), article.target)

        val live = parseDynamic(JSONObject("""{"id_str":"1","type":"DYNAMIC_TYPE_LIVE_RCMD","modules":{"module_dynamic":{"major":{
            "type":"MAJOR_TYPE_LIVE_RCMD","live_rcmd":{"content":"{\"live_play_info\":{\"room_id\":123,\"title\":\"直播标题\",\"cover\":\"//i0.hdslb.com/l.jpg\",\"area_name\":\"单机\"}}"}}}}}"""))
        assertEquals(DynamicTarget("直播", "直播标题", "https://i0.hdslb.com/l.jpg", "单机", "live:123"), live.target)

        val pgc = parseDynamic(JSONObject("""{"id_str":"2","type":"DYNAMIC_TYPE_PGC_UNION","modules":{"module_dynamic":{"major":{
            "pgc":{"epid":333,"season_id":44,"title":"番剧标题","badge":{"text":"番剧"}}}}}}"""))
        assertEquals("ep:333", pgc.target?.route)
        assertEquals("番剧标题", pgc.target?.title)

        val season = parseDynamic(JSONObject("""{"id_str":"3","type":"DYNAMIC_TYPE_UGC_SEASON","modules":{"module_dynamic":{"major":{
            "ugc_season":{"aid":170001,"title":"合集视频"}}}}}"""))
        assertEquals("BV17x411w7KC", season.target?.route)
        assertEquals("合集", season.target?.kind)

        val deleted = parseDynamic(JSONObject("""{"id_str":"4","type":"DYNAMIC_TYPE_FORWARD","modules":{"module_dynamic":{
            "desc":{"text":"转发"}}},"orig":{"type":"DYNAMIC_TYPE_NONE","modules":{"module_dynamic":{"major":{
            "type":"MAJOR_TYPE_NONE","none":{"tips":"源动态已被作者删除"}}}}}}"""))
        assertEquals("", deleted.original?.id)
        assertEquals("源动态已被作者删除", deleted.original?.notice)
        assertEquals(0L, deleted.commentId)
    }

    @Test fun repostAndLikeLists() {
        val urls = mutableListOf<String>()
        val reposts = api { urls += it; """{"code":0,"data":$REPOSTS}""" }.repostList("900000000000000001")
        assertTrue("/x/polymer/web-dynamic/v1/detail/forward?" in urls.single() && "id=900000000000000001" in urls.single())
        assertEquals(listOf(
            DynamicPerson(DynamicUser("转发者乙", "7", "https://i0.hdslb.com/f.jpg"), "转发了", "1小时前", "dynamic:500000000000000005"),
            DynamicPerson(DynamicUser("无号", "0", ""), "", "", "")), reposts.people)
        assertEquals("next1", reposts.next)
        assertEquals(2L, reposts.total)
        // The same cursor coming back ends the list.
        assertNull(parseReposts(JSONObject(REPOSTS), "next1").next)

        urls.clear()
        val likes = api { urls += it; """{"code":0,"data":$LIKES}""" }.likeList("900000000000000001", "abc")
        assertTrue("/detail/reaction?" in urls.single() && "offset=abc" in urls.single())
        assertEquals(listOf(DynamicPerson(DynamicUser("点赞者丙", "8", "https://i0.hdslb.com/g.jpg"), "", "赞了", "user:8")),
            likes.people)
        assertNull(likes.next)
    }

    @Test fun topicFeedHeaderAndRecommend() {
        val app = RuntimeEnvironment.getApplication() as DynamicApp
        val feed = app.api.topic(55, 0)
        assertEquals(listOf("700000000000000003"), feed.posts.map { it.id })
        assertNull(feed.next)
        assertEquals(listOf(DynamicTopicSort(2, "热门"), DynamicTopicSort(3, "最新")), feed.sorts)
        assertEquals(2, feed.sort)
        assertTrue(app.calls.any { "/feed/topic?" in it && "topic_id=55" in it && "sort_by=0" in it })
        assertEquals(DynamicTopic(55, "合成话题", "话题简介", 12345, 67), app.api.topicHeader(55))
        assertTrue(app.calls.any { it.startsWith("https://app.bilibili.com/x/topic/web/details/top?") })
        assertEquals(listOf(DynamicTopic(55, "合成话题", "", 100, 2)), app.api.topicRecommend())
    }

    @Test fun routesAndIds() {
        assertEquals("dynamic:900000000000000001", dynamicRoute("https://t.bilibili.com/900000000000000001"))
        assertEquals("dynamic:900000000000000001", dynamicRoute("https://t.bilibili.com/900000000000000001?share_source=x#reply"))
        assertEquals("dynamic:123", dynamicRoute("https://www.bilibili.com/opus/123/"))
        assertEquals("dynamic:123", dynamicRoute("https://m.bilibili.com/opus/123"))
        assertEquals("dynamic:123", dynamicRoute("https://m.bilibili.com/dynamic/123"))
        for (bad in listOf("https://t.bilibili.com/", "https://t.bilibili.com/0", "https://t.bilibili.com/12a",
            "http://t.bilibili.com/123", "https://t.bilibili.com.evil.org/123", "https://evil.org/opus/123",
            "https://www.bilibili.com/dynamic/123", "123"))
            assertNull(bad, dynamicRoute(bad))
        assertEquals("topic:55", topicRoute("https://m.bilibili.com/topic-detail?topic_id=55&topic_name=x"))
        assertEquals("topic:55", topicRoute("https://www.bilibili.com/v/topic/detail/?from=a&topic_id=55"))
        assertNull(topicRoute("https://m.bilibili.com/topic-detail?topic_id=0"))
        assertEquals("BV17x411w7KC", dynamicAvToBv(170001))
        assertEquals("BV1xx411c7mD", dynamicAvToBv(2))
        assertNull(dynamicAvToBv(0))
        assertEquals("BV17x411w7KC", dynamicLink("//www.bilibili.com/video/av170001"))
        assertEquals("article:7", dynamicLink("https://www.bilibili.com/read/cv7"))
        assertEquals("live:9", dynamicLink("https://live.bilibili.com/9"))
        assertEquals("https://space.bilibili.com/1", dynamicLink("https://space.bilibili.com/1"))
        assertEquals("", dynamicLink("https://evil.example.com/"))
        assertEquals("", dynamicLink("javascript:alert(1)"))
        assertTrue(validDynamicId("900000000000000001"))
        assertFalse(validDynamicId("0") || validDynamicId("") || validDynamicId("1 2"))
    }

    @Test fun detailPageOpensAuthorOriginalAndLists() {
        val opened = mutableListOf<String>()
        show("dynamic:900000000000000001", opened)
        see("作者甲")
        see("转发理由 @乙[doge]网页链接")
        see("合成视频")
        rule.onNodeWithText("作者甲").performClick()
        assertEquals("user:42", opened.last())
        rule.onNodeWithText("合成视频").performScrollTo().performClick()
        assertEquals("BV17x411w7KC", opened.last())

        rule.onNodeWithText("转发 3").performScrollTo().performClick()
        see("转发者乙")
        rule.onNodeWithText("转发者乙").performClick()
        assertEquals("dynamic:500000000000000005", opened.last())

        rule.onNodeWithText("点赞 1.2万").performScrollTo().performClick()
        see("点赞者丙")
        rule.onNodeWithText("点赞者丙").performClick()
        assertEquals("user:8", opened.last())
    }

    @Test fun topicPageAndRecommendOpenDynamics() {
        val opened = mutableListOf<String>()
        show("topic:55", opened)
        see("#合成话题")
        see("话题简介")
        see("最新")
        see("图文标题")
        rule.onNodeWithText("图文标题").performClick()
        assertEquals("dynamic:700000000000000003", opened.last())
    }

    @Test fun delayedTopicHeaderKeepsLatestSortAndFirstPostVisible() {
        val app = RuntimeEnvironment.getApplication() as DynamicApp
        val gate = CountDownLatch(1)
        app.headerGate = gate
        val opened = mutableListOf<String>()
        try {
            show("topic:55", opened)
            see("图文标题")
            rule.onNodeWithText("话题简介").assertDoesNotExist()
            rule.onNodeWithText("最新").performClick()
            see("最新投稿")
        } finally { gate.countDown() }
        see("话题简介")
        rule.onNodeWithText("话题简介").assertIsDisplayed()
        rule.onNodeWithText("图文标题").assertDoesNotExist()
        rule.onNodeWithText("最新投稿").assertIsDisplayed().performClick()
        assertEquals(listOf("dynamic:700000000000000003"), opened)
        assertEquals(2, app.calls.count { "/feed/topic?" in it })
    }

    @Test fun recommendedTopicsOpenTopicPages() {
        val opened = mutableListOf<String>()
        show("topics", opened)
        see("# 合成话题")
        rule.onNodeWithText("# 合成话题").performClick()
        assertEquals("topic:55", opened.last())
    }

    @Test fun invalidRoutesShowMessages() {
        show("dynamic:abc", mutableListOf())
        see("无效的动态编号")
    }
}
