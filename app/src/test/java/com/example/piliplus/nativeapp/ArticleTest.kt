package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.json.JSONArray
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

private const val NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val ARTICLE = """{"id":7,"title":"合成专栏标题","author":{"mid":42,"name":"作者甲","face":""},
    "publish_time":1700000000,"stats":{"view":12345,"like":6,"reply":3},"words":800,
    "list":{"id":5,"name":"合成文集"},"type":0,
    "content":"<p>第一段正文</p><h1>小节标题</h1><blockquote>引用内容</blockquote>"}"""

private const val READLIST = """{"list":{"id":5,"name":"合成文集","summary":"文集简介"},"author":{"mid":42,"name":"作者甲"},
    "articles":[{"id":6,"title":"第一篇"},{"id":7,"title":"合成专栏标题"},{"id":8,"title":"第二篇","publish_time":1700000100}]}"""

class ArticleApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> NAV
            "/article/view" in url -> """{"code":0,"data":$ARTICLE}"""
            "/article/list/web/articles" in url -> """{"code":0,"data":$READLIST}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ArticleApp::class)
class ArticleTest {
    @get:Rule val rule = createComposeRule()

    private fun see(text: String) {
        try {
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() || scrollTo(text) }
        } catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    // A lazy list composes only the rows that fit. The article page's bottom bar (收藏 / 点赞) leaves the
    // body little room on the small test screen, so rows below (or, after scrolling, above) the fold are
    // brought in by scrolling the page's one list.
    private fun scrollTo(text: String): Boolean {
        if (rule.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().size != 1) return false
        return try {
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
            rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) {
            false
        }
    }

    private fun tap(text: String) {
        see(text)
        rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun show(route: String, opened: MutableList<String>) {
        val app = RuntimeEnvironment.getApplication() as ArticleApp
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { ArticlePage(route, { opened += it }, {}) }
            }
        }
    }

    @Test fun articlePageShowsBodyAuthorAndNeighbours() {
        val opened = mutableListOf<String>()
        show("article:7", opened)
        see("合成专栏标题")
        see("第一段正文")
        see("小节标题")
        see("引用内容")
        see("文集 · 合成文集")
        tap("作者甲")
        assertEquals("user:42", opened.last())
        see("下一篇 · 第二篇")
        see("上一篇 · 第一篇")
        tap("下一篇 · 第二篇")
        assertEquals("article:8", opened.last())
        tap("文集 · 合成文集")
        assertEquals("readlist:5", opened.last())
        val app = RuntimeEnvironment.getApplication() as ArticleApp
        assertTrue(app.calls.any { "/x/article/view?" in it && "id=7" in it })
    }

    @Test fun readlistPageOpensArticles() {
        val opened = mutableListOf<String>()
        show("readlist:5", opened)
        see("合成文集")
        see("文集简介")
        see("共 3 篇")
        rule.onNodeWithText("第二篇").performClick()
        assertEquals("article:8", opened.last())
    }

    @Test fun routesFromIdsAndAddresses() {
        assertEquals("article:123", articleRoute("cv123"))
        assertEquals("article:123", articleRoute("CV123"))
        assertEquals("article:123", articleRoute("https://www.bilibili.com/read/cv123"))
        assertEquals("article:123", articleRoute("https://www.bilibili.com/read/cv123/?from=search#top"))
        assertEquals("article:123", articleRoute("https://m.bilibili.com/read/mobile/123"))
        assertEquals("readlist:456", articleRoute("https://www.bilibili.com/read/readlist/rl456"))
        assertEquals("readlist:456", articleRoute("rl456"))
        for (bad in listOf("cv0", "cv", "cv12abc", "BV17x411w7KC", "https://www.bilibili.com.evil.org/read/cv1",
            "http://www.bilibili.com/read/cv1", "https://www.bilibili.com/read/readlist/rl0"))
            assertNull(bad, articleRoute(bad))
    }

    @Test fun htmlBodyBecomesBlocksWithoutScriptsOrForeignImages() {
        val html = """<p>第一段&amp;正文</p><h2>小节</h2>
            <figure class="img-box"><img data-src="//i0.hdslb.com/bfs/article/a.jpg" width="1280" height="720"><figcaption>图注</figcaption></figure>
            <blockquote><p>引用</p></blockquote>
            <figure><img class="cut-off-5" src="//i0.hdslb.com/bfs/article/cut.png"></figure>
            <script>alert("脚本")</script><style>p{}</style><iframe src="https://evil.example.com/"></iframe>
            <p>后文<br>第二行</p><img src="https://evil.example.com/x.jpg"><img src="http://i0.hdslb.com/b.png">
            <ul><li>甲</li><li>乙</li></ul><ol><li>一</li></ol><unknown>未知<b>标签</b></unknown><pre>  code
  more</pre>"""
        assertEquals(listOf(
            Block.Paragraph("第一段&正文"), Block.Heading("小节"),
            Block.Image("https://i0.hdslb.com/bfs/article/a.jpg", 1280, 720, "图注"),
            Block.Quote("引用"), Block.Divider, Block.Paragraph("后文\n第二行"),
            Block.Image("https://i0.hdslb.com/b.png"), Block.Paragraph("• 甲"), Block.Paragraph("• 乙"),
            Block.Paragraph("1. 一"), Block.Paragraph("未知标签"), Block.Code("  code\n  more"),
        ), htmlBlocks(html))
        assertEquals(listOf(Block.Paragraph("纯文本")), htmlBlocks("纯文本"))
        assertTrue(htmlBlocks("<script>only</script>").isEmpty())
    }

    @Test fun opusParagraphsBecomeBlocks() {
        val paragraphs = JSONArray("""[
            {"para_type":1,"text":{"nodes":[{"type":"TEXT_NODE_TYPE_WORD","word":{"words":"普通"}},
                {"type":"TEXT_NODE_TYPE_RICH","rich":{"type":"RICH_TEXT_NODE_TYPE_AT","text":"@某人"}}]}},
            {"para_type":8,"heading":{"nodes":[{"type":"TEXT_NODE_TYPE_WORD","word":{"words":"标题"}}]}},
            {"para_type":2,"pic":{"pics":[{"url":"//i0.hdslb.com/p.jpg","width":800,"height":600},{"url":"https://evil.example.com/p.jpg"}]}},
            {"para_type":3,"line":{"pic":{"url":"//i0.hdslb.com/line.png"}}},
            {"para_type":4,"text":{"nodes":[{"type":"TEXT_NODE_TYPE_WORD","word":{"words":"引文"}}]}},
            {"para_type":5,"list":{"style":1,"items":[{"level":1,"order":1,"nodes":[{"type":"TEXT_NODE_TYPE_WORD","word":{"words":"项"}}]}]}},
            {"para_type":6,"link_card":{"card":{"type":"LINK_CARD_TYPE_UGC","ugc":{"title":"视频卡","cover":"//i0.hdslb.com/c.jpg","jump_url":"//www.bilibili.com/video/BV17x411w7KC/"}}}},
            {"para_type":7,"code":{"content":"val x = 1","lang":"kotlin"}},
            {"para_type":99,"text":{"nodes":[{"type":"TEXT_NODE_TYPE_NEW","word":{"words":"未知节点"}}]}},
            {"para_type":1,"text":{"nodes":[]}}
        ]""").objects()
        assertEquals(listOf(
            Block.Paragraph("普通@某人"), Block.Heading("标题"), Block.Image("https://i0.hdslb.com/p.jpg", 800, 600),
            Block.Divider, Block.Quote("引文"), Block.Paragraph("• 项"),
            Block.Card("视频卡", "https://i0.hdslb.com/c.jpg", "BV17x411w7KC"), Block.Code("val x = 1"),
            Block.Paragraph("未知节点"),
        ), opusBlocks(paragraphs))
    }

    @Test fun opsAndArticleSelection() {
        val ops = JSONArray("""[{"insert":"第一行\n第二行\n"},
            {"insert":{"article-card":{"id":"cv8","url":"//i0.hdslb.com/c.jpg","alt":"另一篇"}},"attributes":{"class":"article-card card"}},
            {"insert":{"image-card":{"url":"//i0.hdslb.com/d.jpg","width":100,"height":50}}},
            {"insert":{"vote-card":{"id":"3"}}}]""")
        assertEquals(listOf(Block.Paragraph("第一行"), Block.Paragraph("第二行"),
            Block.Card("另一篇", "https://i0.hdslb.com/c.jpg", "article:8"), Block.Image("https://i0.hdslb.com/d.jpg", 100, 50)),
            opsBlocks(ops))

        // Opus paragraphs win over HTML, like upstream.
        val withOpus = JSONObject(ARTICLE).put("opus", JSONObject("""{"content":{"paragraphs":[{"para_type":1,
            "text":{"nodes":[{"type":"TEXT_NODE_TYPE_WORD","word":{"words":"来自 opus"}}]}}]}}"""))
        assertEquals(listOf(Block.Paragraph("来自 opus")), parseArticle(withOpus, 7).blocks)
        val typed = JSONObject(ARTICLE).put("type", 3).put("content", """{"ops":[{"insert":"json 正文\n"}]}""")
        assertEquals(listOf(Block.Paragraph("json 正文")), parseArticle(typed, 7).blocks)
        val empty = JSONObject(ARTICLE).put("content", "").put("summary", "摘要")
        assertEquals(listOf(Block.Paragraph("摘要")), parseArticle(empty, 7).blocks)

        val article = parseArticle(JSONObject(ARTICLE), 7)
        assertEquals("合成专栏标题", article.title)
        assertEquals(42L, article.mid)
        assertEquals(5L, article.listId)
        assertEquals("合成文集", article.listName)
        assertEquals(12345L, article.views)
        assertEquals("https://www.bilibili.com/read/cv7", article.url)
        assertThrows(IOException::class.java) { parseArticle(JSONObject(ARTICLE), 8) }

        val list = parseArticleList(JSONObject(READLIST), 5)
        assertEquals(listOf(6L, 7L, 8L), list.articles.map { it.id })
        assertEquals(6L to 8L, list.neighbors(7).let { it.first?.id to it.second?.id })
        assertEquals(null to null, list.neighbors(99))
        assertThrows(IOException::class.java) { parseArticleList(JSONObject(READLIST), 6) }
    }

    @Test fun searchResultsOpenNatively() {
        val api = Bili { url ->
            when {
                "/nav" in url -> NAV
                else -> """{"code":0,"data":{"result":[{"id":7,"title":"<em class=\"keyword\">合成</em>专栏",
                    "author":"作者甲","image_urls":["//i0.hdslb.com/a.jpg"]},{"id":0,"title":"无效"}]}}"""
            }.toByteArray()
        }
        assertEquals(listOf(Entry("article:7", "合成专栏", "https://i0.hdslb.com/a.jpg", "作者甲")),
            api.search("合成", "article", 1, "", 0))
        assertEquals("article:7", articleRoute("cv7"))
    }

    @Test fun helpers() {
        assertEquals("<a> 你好 &unknown; &#0;", "&lt;a&gt;&nbsp;&#x4F60;&#22909; &unknown; &#0;".decodeEntities())
        assertEquals("9999", countText(9999))
        assertEquals("1.2万", countText(12345))
        assertEquals("1.5亿", countText(150_000_000))
        assertNull(articleImage("javascript:alert(1)"))
        assertNull(articleImage("https://i0.hdslb.com.evil.org/a.jpg"))
        assertEquals("https://i0.hdslb.com/a.jpg", articleImage("//i0.hdslb.com/a.jpg"))
    }
}
