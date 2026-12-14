package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Collections

private const val SUB = """{"rpid":301,"root":101,"parent":101,"dialog":301,"ctime":0,"like":2,
    "member":{"mid":"8","uname":"乙","avatar":"http://i0.hdslb.com/b.jpg"},
    "content":{"message":"楼中楼回复"},"reply_control":{"time_desc":"3天前发布"}}"""
private const val FIRST = """{"rpid":101,"rpid_str":"101","root":0,"parent":0,"mid":7,"ctime":1700000000,"like":12,"rcount":2,
    "member":{"mid":"7","uname":"甲","avatar":"//i0.hdslb.com/a.jpg"},
    "content":{"message":"第一条评论 &amp; [doge]<br/>第二行","pictures":[{"img_src":"http://i0.hdslb.com/p.jpg"}]},
    "reply_control":{"location":"IP属地：上海"},"replies":[$SUB]}"""
private const val TOP = """{"rpid":99,"mid":9,"like":1,"member":{"mid":"9","uname":"UP主"},"content":{"message":"置顶说明"}}"""
private const val MAIN = """{"code":0,"data":{"cursor":{"is_end":false,"all_count":42,
    "pagination_reply":{"next_offset":"{\"type\":1,\"data\":{}}"}},
    "replies":[$FIRST,$TOP],"top_replies":[$TOP],"top":{"upper":$TOP}}}"""
private const val NEWEST = """{"code":0,"data":{"cursor":{"is_end":true,"all_count":1},
    "replies":[{"rpid":5,"member":{"uname":"丙"},"content":{"message":"最新的评论"}}]}}"""
private const val THREAD = """{"code":0,"data":{"page":{"num":1,"size":20,"count":2},
    "root":$FIRST,"replies":[$SUB,{"rpid":302,"root":101,"parent":301,"member":{"uname":"丁"},"content":{"message":"回复 @乙 :对"}}]}}"""
private const val LEGACY = """{"code":0,"data":{"page":{"num":1,"size":20,"count":30,"acount":45},
    "upper":{"top":$TOP},"replies":[$FIRST]}}"""

class ReplyApp : TestApp() {
    val urls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    override val api = Bili { url ->
        urls += url
        when {
            "/reply/main?" in url && "mode=2" in url -> NEWEST
            "/reply/main?" in url -> MAIN
            "/reply/reply?" in url -> THREAD
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ReplyApp::class)
class RepliesTest {
    @get:Rule val rule = createComposeRule()

    private fun api(body: (String) -> String) = Bili { url -> body(url).toByteArray() }

    @Test fun mainListParsesPinnedCursorAndText() {
        val urls = mutableListOf<String>()
        val page = api { urls += it; MAIN }.replies(17, 1, ReplySort.HOT)
        assertTrue(urls.single().contains("/x/v2/reply/main?"))
        assertTrue("mode=3" in urls.single() && "pagination_str=" in urls.single())
        assertEquals(42, page.total)
        assertEquals(listOf(99L), page.pinned.map { it.id })
        assertTrue(page.pinned.single().pinned)
        // The pinned comment is not repeated in the list.
        assertEquals(listOf(101L), page.replies.map { it.id })
        val first = page.replies.single()
        assertEquals("第一条评论 & [doge]\n第二行", first.message)
        assertEquals("甲", first.author)
        assertEquals("7", first.mid)
        assertEquals("https://i0.hdslb.com/a.jpg", first.avatar)
        assertEquals(listOf("https://i0.hdslb.com/p.jpg"), first.pictures)
        assertEquals(12, first.likes)
        assertEquals(2, first.count)
        assertEquals("IP属地：上海", first.location)
        assertEquals("楼中楼回复", first.preview.single().message)
        assertEquals("3天前", first.preview.single().time)
        assertEquals(ReplyCursor.Offset("""{"type":1,"data":{}}"""), page.next)

        urls.clear()
        api { urls += it; NEWEST }.replies(17, 1, ReplySort.NEW, page.next!!)
        assertTrue("mode=2" in urls.single())
    }

    @Test fun endOfCursorStopsPaging() {
        val page = api { NEWEST }.replies(17, 12, ReplySort.NEW)
        assertNull(page.next)
        assertEquals(1, page.total)
        assertEquals("最新的评论", page.replies.single().message)
        assertTrue(page.pinned.isEmpty())
    }

    @Test fun refusedCursorFallsBackToPagedList() {
        val urls = mutableListOf<String>()
        val page = api {
            urls += it
            if ("/reply/main?" in it) """{"code":-352}""" else LEGACY
        }.replies(17, 1, ReplySort.HOT)
        assertEquals(2, urls.size)
        assertTrue("/x/v2/reply?" in urls[1] && "sort=1" in urls[1] && "pn=1" in urls[1])
        assertEquals(45, page.total)
        assertEquals(listOf(99L), page.pinned.map { it.id })
        assertEquals(ReplyCursor.Page(2), page.next)
        // A later offset page that is refused reports the error instead of restarting the list.
        val error = runCatching {
            api { """{"code":-352}""" }.replies(17, 1, ReplySort.HOT, ReplyCursor.Offset("x"))
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error!!.message!!.startsWith("接口 -352"))
    }

    @Test fun threadParsesRootAndPages() {
        val urls = mutableListOf<String>()
        val thread = api { urls += it; THREAD }.replyThread(17, 1, 101)
        assertTrue("/x/v2/reply/reply?" in urls.single() && "root=101" in urls.single())
        assertEquals(101L, thread.root?.id)
        assertEquals(listOf(301L, 302L), thread.replies.map { it.id })
        assertEquals(301L, thread.replies.last().parent)
        assertEquals(2, thread.total)
        assertNull(thread.next)
        assertTrue(thread.root!!.preview.isEmpty())
    }

    @Test fun textAndTimeLabels() {
        assertEquals("<a> \"b\" 'c' 中", replyText("&lt;a&gt; &quot;b&quot; &#39;c&#39; &#x4e2d;"))
        assertEquals("加粗 和 [笑哭]", replyText("<b>加粗</b> 和 [笑哭]"))
        assertEquals("1 < 2 > 0", replyText("1 < 2 > 0"))
        assertEquals("", replyTime(0))
        assertEquals("刚刚", replyTime(1000, 1030))
        assertEquals("5分钟前", replyTime(1000, 1300))
        assertEquals("2小时前", replyTime(1000, 1000 + 7300))
        assertTrue(Regex("""\d{4}-\d{2}-\d{2}""").matches(replyTime(1_600_000_000, 1_700_000_000)))
    }

    @Test fun listOpensThreadAndReturns() {
        val app = RuntimeEnvironment.getApplication() as ReplyApp
        val opened = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { ReplyList(17, 1, { opened += it }) }
            }
        }
        fun see(text: String) = rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        see("置顶说明")
        rule.onNodeWithText("置顶").assertExists()
        rule.onNodeWithText("42 条评论").assertExists()
        rule.onNodeWithText("甲").performClick()
        rule.runOnIdle { assertEquals(listOf("user:7"), opened) }

        rule.onNodeWithText("共 2 条回复 ›", substring = true).performClick()
        see("回复 @乙 :对")
        rule.onNodeWithText("2 条回复").assertExists()
        rule.onNodeWithContentDescription("返回评论列表").performClick()
        see("42 条评论")
        rule.onNodeWithText("回复 @乙 :对").assertDoesNotExist()

        rule.onNodeWithText("最新").performClick()
        see("最新的评论")
        assertTrue(app.urls.any { "/reply/main?" in it && "mode=2" in it })
    }
}
