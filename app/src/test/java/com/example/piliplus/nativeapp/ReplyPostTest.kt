package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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
import java.util.Collections

private const val EMOTES = """{"code":0,"data":{"packages":[
    {"id":1,"text":"小黄脸","url":"https://example.invalid/p1.png","type":1,"emote":[
      {"text":"[doge]","url":"https://example.invalid/doge.png","meta":{"size":1,"alias":"doge"}},
      {"text":"[微笑]","url":"http://example.invalid/smile.png","meta":{"size":1}},
      {"text":"","url":"https://example.invalid/x.png"},
      {"text":"[无图]","url":""},
      {"text":"[doge]","url":"https://example.invalid/dup.png"}]},
    {"id":2,"text":"颜文字","url":"","type":4,"emote":[{"text":"(=・ω・=)","url":""}]},
    {"id":3,"text":"空包","type":1,"emote":[]}]}}"""
private const val ADDED = """{"code":0,"data":{"rpid":555,"reply":{"rpid":555,"oid":170001,"type":1,"root":0,"parent":0,
    "ctime":1700000000,"member":{"mid":"42","uname":"模拟账号"},"content":{"message":"你好[doge]"}}}}"""
private const val NESTED = """{"rpid":301,"root":101,"parent":101,"member":{"mid":"8","uname":"乙"},"content":{"message":"楼中楼"}}"""
private const val TOP_LEVEL = """{"rpid":101,"root":0,"parent":0,"member":{"mid":"7","uname":"甲"},"content":{"message":"主楼"}}"""

private fun postFixture(request: Request): String {
    val path = request.url.encodedPath
    return when {
        path.endsWith("/nav") -> FakePortal.profile
        path == REPLY_ADD -> if ("重复" in request.sentForm()["message"].orEmpty())
            """{"code":12051,"message":"重复评论，请勿刷屏"}""" else ADDED
        path == EMOTE_PANEL -> EMOTES
        else -> """{"code":-352}"""
    }
}

private fun Request.sentForm(): Map<String, String> {
    val body = body as FormBody
    return (0 until body.size).associate { body.name(it) to body.value(it) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReplyPostApiTest {
    private val f = FakePortal()
    private fun active(): Active = f.signIn().also { f.onCall = ::postFixture }

    @Test fun emotePackagesDropBadItemsAndEmptyGroups() {
        val packages = parseEmotePackages(JSONObject(EMOTES).obj("data"))
        assertEquals(listOf(1L, 2L), packages.map { it.id })
        val faces = packages[0]
        assertEquals("小黄脸", faces.name)
        assertFalse(faces.textOnly)
        assertEquals(listOf(Emote("[doge]", "https://example.invalid/doge.png", "doge", true),
            Emote("[微笑]", "https://example.invalid/smile.png", "微笑", true)), faces.emotes)
        assertTrue(packages[1].textOnly)
        assertEquals("", packages[1].icon)
        assertEquals(listOf("(=・ω・=)"), packages[1].emotes.map { it.text })
        assertTrue(parseEmotePackages(JSONObject()).isEmpty())
    }

    @Test fun guestAndSignedEmoteListsUseThePanelEndpoint() {
        val urls = mutableListOf<String>()
        val guest = Bili { url -> urls += url; EMOTES.toByteArray() }.emotePackages()
        assertEquals(2, guest.size)
        assertTrue(urls.single().contains("$EMOTE_PANEL?") && "business=reply" in urls.single())
        val active = active()
        assertEquals(2, f.accounts.scoped(active) { emotePackages(it) }.size)
        val call = f.calls.last()
        assertEquals("GET", call.method)
        assertEquals("reply", call.url.queryParameter("business"))
        assertTrue(call.header("Cookie")!!.contains("SESSDATA=synthetic"))
    }

    @Test fun targetsAndMessages() {
        val nested = JSONObject(NESTED).reply().asTarget()!!
        assertEquals(ReplyTarget(101, 301, "乙", true), nested)
        assertEquals("回复 @乙", nested.hint)
        assertEquals(" 回复 @乙 : 收到", replyMessage("收到", nested))
        val top = JSONObject(TOP_LEVEL).reply().asTarget()!!
        assertEquals(ReplyTarget(101, 101, "甲", false), top)
        assertEquals("收到", replyMessage("收到", top))
        assertNull(JSONObject("""{"rpid":0}""").reply().asTarget())
        assertEquals(mapOf("type" to 1, "oid" to 5L, "message" to "a"), replyForm(5, 1, "a", null))
        assertEquals(mapOf("type" to 1, "oid" to 5L, "root" to 101L, "parent" to 301L, "message" to "a"),
            replyForm(5, 1, "a", nested))
        assertEquals("请求未完成（12002）：评论区已关闭", replyFailureText("请求未完成（12002）"))
        assertEquals("请求未完成（99）", replyFailureText("请求未完成（99）"))
    }

    @Test fun insertAtReplacesSelectionAndRespectsLimit() {
        val value = TextFieldValue("你好世界", TextRange(2, 4))
        assertEquals(TextFieldValue("你好[doge]", TextRange(8)), insertAt(value, "[doge]"))
        assertEquals(TextFieldValue("[a]x", TextRange(3)), insertAt(TextFieldValue("x", TextRange(0)), "[a]"))
        val full = TextFieldValue("a".repeat(REPLY_LIMIT), TextRange(REPLY_LIMIT))
        assertSame(full, insertAt(full, "@"))
    }

    @Test fun addReplyPostsFormAndParsesReply() {
        val active = active()
        val nested = JSONObject(NESTED).reply().asTarget()
        val sent = f.accounts.scoped(active) { addReply(it, 170001, 1, " 收到 ", nested) }
        val post = f.calls.last()
        assertEquals("POST", post.method)
        assertEquals(REPLY_ADD, post.url.encodedPath)
        assertEquals(mapOf("type" to "1", "oid" to "170001", "root" to "101", "parent" to "301",
            "message" to " 回复 @乙 : 收到", "csrf" to "mock-csrf"), post.sentForm())
        assertEquals(555L, sent.reply!!.id)
        assertEquals("你好[doge]", sent.reply!!.message)
        assertEquals(SavedReply(555, 170001, 1, "你好[doge]", 1700000000), sent.saved)
    }

    @Test fun refusedOrEmptyRepliesExplainAndSendNothingExtra() {
        val active = active()
        val before = f.calls.size
        assertThrows(AccountFailure::class.java) { f.accounts.scoped(active) { addReply(it, 170001, 1, "   ", null) } }
        assertThrows(AccountFailure::class.java) {
            f.accounts.scoped(active) { addReply(it, 170001, 1, "x".repeat(REPLY_LIMIT + 1), null) }
        }
        assertEquals(before, f.calls.size)
        val error = assertThrows(AccountFailure::class.java) {
            f.accounts.scoped(active) { addReply(it, 170001, 1, "重复内容", null) }
        }
        assertEquals("请求未完成（12051）：重复评论，请勿刷屏", error.message)
        assertEquals(1, f.calls.count { it.method == "POST" })
        // The account stays signed in after a refusal.
        assertTrue(f.accounts.state.value is Identity.Signed)
    }
}

class ReplyPostApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::postFixture
    }
    override val accounts get() = portal.accounts
}

class GuestPostApp : TestApp() {
    val urls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val portal = FakePortal()
    override val accounts get() = portal.accounts
    override val api = Bili { url ->
        urls += url
        (if (EMOTE_PANEL in url) EMOTES else """{"code":-352}""").toByteArray()
    }
}

private fun ComposeContentTestRule.waitText(text: String) {
    try { waitUntil(UI_WAIT) { onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
    catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + onRoot().printToString(), e) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ReplyPostApp::class)
class ReplyComposerTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ReplyPostApp
    private val posts get() = app.portal.calls.filter { it.method == "POST" }

    private fun show(page: @Composable () -> Unit) {
        val application = app
        rule.setContent {
            CompositionLocalProvider(LocalApp provides application) { MaterialTheme { page() } }
        }
    }

    private fun dialogButton(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()))
    private fun field() = rule.onNode(hasSetTextAction())

    @Test fun emotesInsertAndSendOnlyAfterConfirmation() {
        val sent = mutableListOf<Reply?>()
        show {
            Column {
                var shown by remember { mutableStateOf("") }
                Text("已发送：$shown")
                ReplyComposer(170001, 1, null, { sent += it; shown = it?.message.orEmpty() })
            }
        }
        rule.waitText("输入回复内容")
        field().performTextInput("你好")
        rule.onNodeWithContentDescription("表情").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription("doge").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("doge").performSemanticsAction(SemanticsActions.OnClick)
        field().assert(hasText("你好[doge]"))
        // Switch to the text group and back out without inserting more.
        rule.onNodeWithText("颜文字").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitText("(=・ω・=)")
        rule.onNodeWithContentDescription("收起表情").performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(posts.isEmpty())

        rule.onNodeWithText("发送").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitText("发表评论？")
        dialogButton("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts.isEmpty())
        field().assert(hasText("你好[doge]"))

        rule.onNodeWithText("发送").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitText("发表评论？")
        dialogButton("发送").performClick()
        rule.waitText("已发送：你好[doge]")
        val form = posts.single().sentForm()
        assertEquals("170001", form["oid"])
        assertEquals("1", form["type"])
        assertEquals("你好[doge]", form["message"])
        assertFalse(form.containsKey("root"))
        assertEquals(555L, sent.single()!!.id)
        assertEquals(listOf(555L), MyReplies.list(app).map { it.rpid })
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodes(hasSetTextAction() and hasText("你好[doge]")).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun refusalKeepsTextAndShowsReason() {
        val target = JSONObject(NESTED).reply().asTarget()!!
        show { ReplyComposer(170001, 1, target, {}, onCancel = {}) }
        rule.waitText("回复 @乙")
        field().performTextInput("重复的话")
        rule.onNodeWithText("发送").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitText("回复 @乙？")
        dialogButton("发送").performClick()
        rule.waitText("重复评论，请勿刷屏")
        assertEquals(1, posts.size)
        assertEquals("101", posts.single().sentForm()["root"])
        assertEquals("301", posts.single().sentForm()["parent"])
        dialogButton("取消").performClick()
        rule.waitForIdle()
        field().assert(hasText("重复的话"))
        assertTrue(MyReplies.list(app).isEmpty())
        assertEquals(1, posts.size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = GuestPostApp::class)
class ReplyComposerGuestTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as GuestPostApp

    @Test fun signedOutAsksToLoginAndPanelUsesGuestList() {
        val opened = mutableListOf<String>()
        val picked = mutableListOf<String>()
        val application = app
        rule.setContent {
            CompositionLocalProvider(LocalApp provides application) {
                MaterialTheme {
                    Column {
                        ReplyComposer(170001, 1, null, {}, open = { opened += it })
                        EmotePanel({ picked += it })
                    }
                }
            }
        }
        rule.waitText("请先登录")
        rule.onNodeWithText("去登录").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("login"), opened)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription("doge").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("doge").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("[doge]"), picked)
        assertTrue(app.urls.any { EMOTE_PANEL in it })
        assertTrue(app.portal.calls.isEmpty())
    }
}
