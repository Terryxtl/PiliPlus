package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

private const val ACTION_NAV = """{"code":0,"data":{"mid":42,"uname":"模拟账号","isLogin":true,"money":5.3}}"""
private const val ACTION_RELATION = """{"code":0,"data":{"like":false,"coin":0,"favorite":false}}"""
private const val ACTION_NOTES = """{"code":0,"data":{"list":[
  {"cvid":81,"title":"笔记标题","summary":"开头 01:23 讲到重点，1:02:03 结尾，9:75 不算","pubtime":"2026-12-01",
   "author":{"mid":7,"name":"笔记作者","face":"//i0.hdslb.com/f.jpg"},"likes":3},
  {"cvid":0,"summary":"坏笔记"},{"summary":"没有编号"}],"page":{"total":1}}}"""

private fun Request.actionFields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

private fun actionGuestApi(calls: MutableList<String>) = Bili { url ->
    calls.add(url)
    when {
        "/x/web-interface/view?" in url -> """{"code":0,"data":{"aid":17,"copyright":1}}"""
        "/x/note/publish/list/archive?" in url -> ACTION_NOTES
        else -> """{"code":-352}"""
    }.toByteArray()
}

class CoinTestApp : TestApp() {
    val guestCalls = CopyOnWriteArrayList<String>()
    @Volatile var coinReply = """{"code":0,"data":{"like":true}}"""
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = {
            when (it.url.encodedPath) {
                "/x/web-interface/nav" -> ACTION_NAV
                "/x/web-interface/archive/relation" -> ACTION_RELATION
                "/x/web-interface/coin/add" -> coinReply
                "/x/note/publish/list/archive" -> ACTION_NOTES
                "/pgc/review/short/post", "/pgc/review/short/modify" -> """{"code":0,"message":"0"}"""
                else -> """{"code":-352}"""
            }
        }
    }
    override val accounts get() = portal.accounts
    override val api = actionGuestApi(guestCalls)
}

class CoinGuestApp : TestApp() {
    val guestCalls = CopyOnWriteArrayList<String>()
    val portal = FakePortal().apply { onCall = { """{"code":-101}""" } }
    override val accounts get() = portal.accounts
    override val api = actionGuestApi(guestCalls)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoActionsParseTest {
    @Test fun coinOptionsFollowUpstreamLimits() {
        assertEquals(CoinOptions(one = true, two = true, showTwo = true, reason = null), coinOptions(CoinInfo(0, false, 5.0, 1)))
        // One coin given: only one more on an original work.
        assertEquals(CoinOptions(one = true, two = false, showTwo = true, reason = null), coinOptions(CoinInfo(1, false, 5.0, 1)))
        assertEquals("达到投币上限啦~", coinOptions(CoinInfo(2, false, 5.0, 1)).reason)
        // Reposts take one coin at most.
        assertEquals(CoinOptions(one = true, two = false, showTwo = false, reason = null), coinOptions(CoinInfo(0, false, 5.0, 2)))
        assertEquals("达到投币上限啦~", coinOptions(CoinInfo(1, false, 5.0, 2)).reason)
        assertFalse(coinOptions(CoinInfo(0, false, 1.5, 1)).two)
        assertEquals("硬币不足", coinOptions(CoinInfo(0, false, 0.5, 1)).reason)
        // An unknown balance does not block, as upstream.
        assertTrue(coinOptions(CoinInfo(0, false, null, 1)).two)
    }

    @Test fun relationBalanceAndCoinText() {
        assertEquals(1 to true, parseCoinRelation(JSONObject("""{"coin":1,"like":true}""")))
        assertEquals(0 to false, parseCoinRelation(JSONObject("{}")))
        assertEquals(2 to false, parseCoinRelation(JSONObject("""{"coin":9}""")))
        assertEquals(5.3, parseCoinBalance(JSONObject(ACTION_NAV).getJSONObject("data"))!!, 0.0001)
        assertNull(parseCoinBalance(JSONObject("""{"money":null}""")))
        assertNull(parseCoinBalance(JSONObject("""{"money":"abc"}""")))
        assertEquals("5.3", coinText(5.3))
        assertEquals("3", coinText(3.0))
        assertEquals("0", coinText(-1.0))
        assertEquals("1.3", coinText(1.25 + 0.04))
    }

    @Test fun coinErrorsAreNamed() {
        assertEquals("超过投币上限", AccountFailure("请求未完成（34005）").coinReadable())
        assertEquals("硬币不足", AccountFailure("请求未完成（-104）").coinReadable())
        assertEquals("请求未完成（777）", AccountFailure("请求未完成（777）").coinReadable())
        assertEquals("登录状态已失效，请重新登录", Expired().coinReadable())
    }

    @Test fun notesDropItemsWithoutCvAndFindTimePoints() {
        val page = parseVideoNotes(JSONObject(ACTION_NOTES).getJSONObject("data"))
        val note = page.notes.single()
        assertEquals(81L, note.cvid)
        assertEquals("7", note.mid)
        assertEquals("笔记作者", note.author)
        assertEquals("https://i0.hdslb.com/f.jpg", note.face)
        assertEquals(1, page.total)
        assertFalse(page.more(1, 1))
        val unknown = VideoNotePage(List(NOTE_PAGE_SIZE) { note.copy(cvid = it + 1L) }, -1)
        assertTrue(unknown.more(10, 1))
        assertFalse(VideoNotePage(emptyList(), -1).more(10, 2))

        val marks = noteMarks(note.summary)
        assertEquals(listOf("01:23", "1:02:03"), marks.map { it.label })
        assertEquals(listOf(83L, 3723L), marks.map { it.seconds })
        assertEquals(listOf(65L), noteMarks("全角 1：05 也算").map { it.seconds })
        assertTrue(noteMarks("2026-12-01 12:345 无").isEmpty())
        assertEquals("https://www.bilibili.com/h5/note-app?oid=17&pagefrom=ugcvideo&is_stein_gate=0", noteEditorUrl(17))
    }

    @Test fun scoreLabelsAndLongReviewLink() {
        assertEquals(listOf("轻触评分", "很差", "较差", "还行", "很好", "佳作"), (0..5).map(::pgcScoreLabel))
        assertEquals("https://member.bilibili.com/article-text/mobile?theme=0&media_id=990", pgcLongReviewUrl(990, false))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoActionsApiTest {
    @Test fun coinReadsThenWritesThroughSignedGateway() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = {
            when (it.url.encodedPath) {
                "/x/web-interface/nav" -> ACTION_NAV
                "/x/web-interface/archive/relation" -> """{"code":0,"data":{"like":true,"coin":1}}"""
                else -> """{"code":0,"data":{"like":true}}"""
            }
        }
        val info = f.accounts.scoped(active) { coinInfo(it, 17, 1) }
        assertEquals(CoinInfo(1, true, 5.3, 1), info)
        assertTrue(f.calls.none { it.method == "POST" })
        assertTrue(f.calls.any { it.url.encodedPath == "/x/web-interface/archive/relation" && it.url.queryParameter("aid") == "17" })

        assertTrue(f.accounts.scoped(active) { payCoins(it, 17, 2, true) })
        val post = f.calls.last()
        assertEquals("POST", post.method)
        assertEquals("api.bilibili.com", post.url.host)
        assertEquals("/x/web-interface/coin/add", post.url.encodedPath)
        assertEquals(mapOf("aid" to "17", "multiply" to "2", "select_like" to "1", "csrf" to "mock-csrf"), post.actionFields())
        assertThrows(IllegalArgumentException::class.java) { f.accounts.scoped(active) { payCoins(it, 17, 3, false) } }

        f.onCall = { if (it.url.encodedPath == "/x/web-interface/nav") ACTION_NAV else """{"code":34005,"message":"超过投币上限"}""" }
        val failure = assertThrows(AccountFailure::class.java) { f.accounts.scoped(active) { payCoins(it, 17, 1, false) } }
        assertEquals("超过投币上限", failure.coinReadable())
    }

    @Test fun missingBalanceStillLoads() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = {
            when (it.url.encodedPath) {
                "/x/web-interface/archive/relation" -> ACTION_RELATION
                else -> """{"code":-500}"""
            }
        }
        assertEquals(CoinInfo(0, false, null, 2), f.accounts.scoped(active) { coinInfo(it, 17, 2) })
    }

    @Test fun reviewPostAndModifyFields() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { """{"code":0}""" }
        f.accounts.scoped(active) { postPgcReview(it, 990, 4, "好看", true) }
        assertEquals("/pgc/review/short/post", f.calls.last().url.encodedPath)
        assertEquals(mapOf("media_id" to "990", "score" to "8", "content" to "好看", "share_feed" to "1", "csrf" to "mock-csrf"),
            f.calls.last().actionFields())
        f.accounts.scoped(active) { postPgcReview(it, 990, 5, "", false) }
        assertFalse("share_feed" in f.calls.last().actionFields())
        f.accounts.scoped(active) { modifyPgcReview(it, 990, 11, 3, "改了") }
        assertEquals("/pgc/review/short/modify", f.calls.last().url.encodedPath)
        assertEquals(mapOf("media_id" to "990", "score" to "6", "content" to "改了", "review_id" to "11", "csrf" to "mock-csrf"),
            f.calls.last().actionFields())
        assertThrows(IllegalArgumentException::class.java) { f.accounts.scoped(active) { postPgcReview(it, 990, 0, "x", false) } }
        assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { postPgcReview(it, 990, 3, "长".repeat(101), false) }
        }
    }

    @Test fun notesSignedAndGuest() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { ACTION_NOTES }
        assertEquals(81L, f.accounts.scoped(active) { videoNotes(it, 17, 2) }.notes.single().cvid)
        val call = f.calls.last()
        assertEquals("GET", call.method)
        assertEquals("17", call.url.queryParameter("oid"))
        assertEquals("0", call.url.queryParameter("oid_type"))
        assertEquals("2", call.url.queryParameter("pn"))
        assertEquals("10", call.url.queryParameter("ps"))

        val urls = mutableListOf<String>()
        val guest = actionGuestApi(urls)
        assertEquals(81L, guest.videoNotes(17, 1).notes.single().cvid)
        assertTrue(urls.last().startsWith("https://api.bilibili.com/x/note/publish/list/archive?"))
        assertEquals(1, guest.videoCopyright(17))
        assertEquals(2, Bili { """{"code":0,"data":{"copyright":2}}""".toByteArray() }.videoCopyright(17))
        assertEquals(1, Bili { """{"code":0,"data":{}}""".toByteArray() }.videoCopyright(17))
    }
}

private fun awaitAccounts(accounts: Accounts) {
    repeat(400) {
        if (accounts.state.value !is Identity.Checking) return
        Thread.sleep(25)
    }
    error("accounts did not settle")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CoinTestApp::class)
class VideoActionsEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as CoinTestApp
    private val opened = mutableListOf<String>()

    private fun show(content: @Composable () -> Unit) {
        awaitAccounts(app.accounts)
        assertTrue(app.accounts.state.value is Identity.Signed)
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } } }
    }

    private fun shown(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onNodeWithText(text)
    }

    private fun posts() = app.portal.calls.filter { it.method == "POST" }

    @Test fun coinsAreSentOnlyOnConfirm() {
        show { CoinButton(17, { opened += it }) }
        shown("投币").performClick()
        shown("硬币余额：5.3")
        shown("将投出 1 枚硬币，投后剩余 4.3 枚")
        shown("2 枚").performClick()
        shown("将投出 2 枚硬币，投后剩余 3.3 枚")
        shown("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())

        shown("投币").performClick()
        shown("2 枚").performClick()
        shown("同时点赞").performClick()
        shown("将投出 2 枚硬币，投后剩余 3.3 枚，并点赞")
        assertTrue(posts().isEmpty())
        shown("确定").performClick()
        shown("已投 2 币")
        val post = posts().single()
        assertEquals("/x/web-interface/coin/add", post.url.encodedPath)
        assertEquals("2", post.actionFields()["multiply"])
        assertEquals("1", post.actionFields()["select_like"])
        assertTrue(app.guestCalls.any { "/x/web-interface/view?" in it && "aid=17" in it })
    }

    @Test fun coinFailureShowsReasonAndDoesNotRetry() {
        app.coinReply = """{"code":34005,"message":"超过投币上限"}"""
        show { CoinButton(17, { opened += it }, copyright = 2) }
        shown("投币").performClick()
        shown("将投出 1 枚硬币，投后剩余 4.3 枚")
        assertTrue(rule.onAllNodesWithText("2 枚").fetchSemanticsNodes().isEmpty())
        shown("确定").performClick()
        shown("超过投币上限")
        rule.waitForIdle()
        assertEquals(1, posts().size)
        shown("确定").assertIsEnabled()
        assertTrue(app.guestCalls.none { "/x/web-interface/view?" in it })
    }

    @Test fun notesSeekAndOpenTheReader() {
        val seeks = mutableListOf<Long>()
        show { VideoNotesPanel(17, { seeks += it }, { opened += it }) }
        assertTrue(app.portal.calls.none { it.url.encodedPath.startsWith("/x/note/") })
        shown("笔记").performClick()
        shown("笔记(1)")
        shown("笔记作者")
        assertTrue(rule.onAllNodesWithText("坏笔记").fetchSemanticsNodes().isEmpty())
        shown("跳转 01:23").performSemanticsAction(SemanticsActions.OnClick)
        shown("跳转 1:02:03").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(83_000L, 3_723_000L), seeks)
        shown("查看全部").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("article:81", opened.last())
        shown("笔记作者").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("user:7", opened.last())
        shown("开始记笔记").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(noteEditorUrl(17), opened.last())
        assertTrue(posts().isEmpty())
    }

    @Test fun reviewPostsOnlyAfterScoringAndPublish() {
        var done = false
        show { PgcReviewEditor(990, "写短评", dismiss = {}, done = { done = true }) }
        shown("轻触评分")
        shown("发布").assertIsNotEnabled()
        rule.onNodeWithContentDescription("评 4 星").performClick()
        shown("很好")
        rule.onNode(hasSetTextAction()).performTextInput("好看")
        shown("2/100")
        assertTrue(posts().isEmpty())
        shown("发布").performClick()
        rule.waitUntil(UI_WAIT) { done }
        val post = posts().single()
        assertEquals("/pgc/review/short/post", post.url.encodedPath)
        assertEquals(mapOf("media_id" to "990", "score" to "8", "content" to "好看", "csrf" to "mock-csrf"), post.actionFields())
    }

    @Test fun reviewEditKeepsScoreAndOnlyOwnReviewsOfferIt() {
        var done = false
        val mine = PgcReview(11, "42", "模拟账号", "", 3, "", "原来的", 0, "", "", 0, "")
        val theirs = mine.copy(id = 12, mid = "43")
        show {
            androidx.compose.foundation.layout.Column {
                PgcReviewEditAction(990, theirs)
                PgcReviewEditor(990, "编辑短评", reviewId = 11, score = mine.stars, content = mine.content,
                    dismiss = {}, done = { done = true })
            }
        }
        shown("还行")
        shown("原来的")
        assertTrue(rule.onAllNodesWithText("分享到动态").fetchSemanticsNodes().isEmpty())
        shown("编辑").assertIsEnabled().performClick()
        rule.waitUntil(UI_WAIT) { done }
        assertEquals(mapOf("media_id" to "990", "score" to "6", "content" to "原来的", "review_id" to "11", "csrf" to "mock-csrf"),
            posts().single().actionFields())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CoinGuestApp::class)
class VideoActionsGuestTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as CoinGuestApp

    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    @Test fun signedOutAsksToLogInAndReadsNotesAsGuest() {
        val opened = mutableListOf<String>()
        awaitAccounts(app.accounts)
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme {
                    androidx.compose.foundation.layout.Column {
                        CoinButton(17, { opened += it })
                        VideoNotesPanel(17, {}, { opened += it })
                    }
                }
            }
        }
        shown("投币").performClick()
        shown("请先登录")
        shown("去登录").performClick()
        assertEquals("login", opened.last())
        shown("笔记").performClick()
        shown("笔记作者")
        assertTrue(app.guestCalls.any { "/x/note/publish/list/archive?" in it && "oid=17" in it })
        assertTrue(app.portal.calls.none { it.method == "POST" })
    }
}
