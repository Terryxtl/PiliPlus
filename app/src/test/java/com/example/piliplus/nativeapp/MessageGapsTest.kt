package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.FormBody
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

// Batch 6 gaps of the message centre: whisper list actions, chat send/recall/ack/images, feed links,
// feed delete and like notice, reply locate, and the whisper report.

private const val GAP_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val GAP_NAV = """{"code":0,"data":{"mid":42,"uname":"模拟账号","isLogin":true,
    "wbi_img":{"img_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png",
    "sub_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png"}}}"""
private const val GAP_TEXT = """{"sender_uid":77,"receiver_id":42,"receiver_type":1,"msg_type":1,"content":"{\"content\":\"来自对方\"}","timestamp":1700000000}"""
private const val GAP_SESSIONS = """{"code":0,"data":{"has_more":0,"session_list":[
    {"session_type":1,"talker_id":77,"unread_count":3,"session_ts":900,"last_msg":$GAP_TEXT},
    {"session_type":1,"talker_id":88,"top_ts":0,"session_ts":800}]}}"""
private const val GAP_CHAT = """{"code":0,"data":{"has_more":1,"messages":[
    {"sender_uid":42,"receiver_id":77,"receiver_type":1,"msg_seqno":310,"msg_type":1,"msg_key":"7300000000000000001","content":"{\"content\":\"我发的消息\"}"},
    {"sender_uid":77,"receiver_id":42,"receiver_type":1,"msg_seqno":309,"msg_type":2,"msg_key":"7300000000000000002","content":"{\"url\":\"//i0.hdslb.com/bfs/im/a.png\",\"width\":40,\"height\":30}"},
    {"sender_uid":77,"receiver_id":42,"receiver_type":1,"msg_seqno":308,"msg_type":5,"content":"7300000000000000000"},
    {"sender_uid":42,"receiver_id":77,"receiver_type":1,"msg_seqno":307,"msg_type":1,"msg_status":1,"msg_key":"7300000000000000003","content":"{\"content\":\"已撤回\"}"},
    {"sender_uid":55,"receiver_id":42,"receiver_type":1,"msg_seqno":306,"msg_type":1,"content":"{\"content\":\"别人的\"}"},
    {"sender_uid":77,"receiver_id":42,"receiver_type":1,"msg_type":1,"content":"{\"content\":\"无序号\"}"}]}}"""
private const val GAP_REPLY = """{"id":51,"user":{"mid":13,"nickname":"评论者","avatar":"//i0.hdslb.com/u.png"},
    "item":{"subject_id":1001,"business_id":1,"root_id":700,"source_id":701,"source_content":"楼中楼回复",
    "native_uri":"bilibili://comment/detail/1/1001/700/?anchor=701&enterUri=bilibili://video/BV1xx411c7mD"},"reply_time":1700000000}"""
private const val GAP_LIKE = """{"id":61,"users":[{"mid":14,"nickname":"点赞者"}],"counts":1,"notice_state":0,
    "item":{"title":"被赞的动态","native_uri":"bilibili://following/detail/123456789012345678"}}"""

private fun Request.gapForm(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

class MessageGapsApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { gapFixture(it) }
    }
    override val accounts get() = portal.accounts
    override val api = Bili { url ->
        when {
            "/x/v2/reply/reply" in url -> """{"code":0,"data":{"page":{"count":2,"num":1,"size":20},
                "root":{"rpid":700,"member":{"mid":"9","uname":"楼主"},"content":{"message":"原评论"}},
                "replies":[{"rpid":701,"root":700,"parent":700,"member":{"mid":"13","uname":"评论者"},"content":{"message":"楼中楼回复"}}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }

    fun gapFixture(request: Request): String = when (request.url.encodedPath.substringAfterLast('/')) {
        "nav" -> GAP_NAV
        "unread" -> """{"code":0,"data":{"reply":1,"at":0,"like":1,"sys_msg":0}}"""
        "single_unread" -> """{"code":0,"data":{"follow_unread":3}}"""
        "reply" -> """{"code":0,"data":{"items":[$GAP_REPLY],"cursor":{"is_end":true}}}"""
        "like" -> """{"code":0,"data":{"latest":{"items":[]},"total":{"items":[$GAP_LIKE],"cursor":{"is_end":true}}}}"""
        "at" -> """{"code":0,"data":{"items":[],"cursor":{"is_end":true}}}"""
        "get_sessions" -> GAP_SESSIONS
        "user_infos" -> """{"code":0,"data":[{"mid":77,"name":"私信甲","face":""},{"mid":88,"name":"私信乙","face":""}]}"""
        "get_msg_dnd" -> """{"code":0,"data":{"uid_settings":[{"id":77,"setting":1}]}}"""
        "fetch_session_msgs" -> GAP_CHAT
        "update_ack", "send_msg", "remove_session", "set_top", "set_msg_dnd", "del", "notice" -> """{"code":0}"""
        else -> """{"code":-352}"""
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MessageGapsApp::class)
class MessageGapsTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as MessageGapsApp

    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } }
        }
    }

    private fun posts() = app.portal.calls.filter { it.method == "POST" }
    private fun owner() = (app.accounts.state.value as Identity.Signed).account

    // ---- parsing ----

    @Test fun chatParsingDropsBadItemsAndReadsImagesAndRecalls() {
        val page = parseWhisperChat(JSONObject(GAP_CHAT).getJSONObject("data"), 42, 77)
        assertEquals(listOf(310L, 309L, 307L), page.rows.map { it.seq })
        val mine = page.rows[0]
        assertTrue(mine.mine)
        assertEquals("我发的消息", mine.text)
        assertTrue(mine.canRecall)
        val picture = page.rows[1]
        assertEquals(WhisperImage("https://i0.hdslb.com/bfs/im/a.png", 40, 30), picture.image)
        assertFalse(picture.canRecall)
        assertTrue(page.rows[2].recalled)
        assertFalse(page.rows[2].canRecall)
        assertEquals(310L, page.ack)
        assertEquals(306L, page.next)
        val tip = parseWhisperChat(JSONObject("""{"has_more":0,"messages":[{"sender_uid":77,"receiver_id":42,
            "msg_seqno":5,"msg_type":18,"content":"{\"content\":[{\"text\":\"最多发送1条消息\"}]}"}]}"""), 42, 77)
        assertEquals("最多发送1条消息", tip.rows.single().text)
        assertNull(tip.ack)
        assertNull(tip.next)
        assertEquals(mapOf(77L to true, 5L to false), parseWhisperMutedAll(JSONObject(
            """{"uid_settings":[{"id":77,"setting":1},{"id":5,"setting":0},{"id":0,"setting":1}]}""")))
    }

    @Test fun feedLinksMapToNativeRoutes() {
        assertEquals("BV1xx411c7mD", feedRoute("bilibili://comment/detail/1/1001/700/?anchor=701&enterUri=bilibili://video/BV1xx411c7mD"))
        assertEquals("article:55", feedRoute("bilibili://comment/detail/12/55/0/"))
        assertEquals("dynamic:123456789012345678", feedRoute("bilibili://following/detail/123456789012345678"))
        assertEquals("BV1xx411c7mD", feedRoute("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertEquals("https://example.org/page", feedRoute("//example.org/page"))
        assertNull(feedRoute(""))
        assertNull(feedRoute("?x=1"))
        assertNull(feedRoute("javascript:alert(1)"))
        val threads = listOf(WhisperThread(1, false, "a", "", "", "", 0, false),
            WhisperThread(2, false, "b", "", "", "", 0, false))
        assertEquals(listOf(2L, 1L), threads.after(2, WhisperAction.PIN).map { it.talker })
        assertTrue(threads.after(2, WhisperAction.PIN)[0].pinned)
        assertEquals(listOf(1L), threads.after(2, WhisperAction.DELETE).map { it.talker })
        assertEquals(true, threads.after(1, WhisperAction.MUTE)[0].muted)
    }

    @Test fun feedParsingKeepsSenderLinkReplyTargetAndNoticeState() {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        val replies = app.accounts.messages(owner(), Inbox.REPLIES, null, null).rows.single()
        assertEquals(13L, replies.user)
        assertEquals("https://i0.hdslb.com/u.png", replies.face)
        assertEquals("BV1xx411c7mD", feedRoute(replies.link))
        val target = replies.reply!!
        assertEquals(FeedReply(1001, 1, 700, 701, "评论者", true), target)
        assertEquals(ReplyTarget(700, 701, "评论者", nested = true), target.target)
        val like = app.accounts.messages(owner(), Inbox.LIKES, null, null).rows.single()
        assertEquals(false, like.muted)
        assertNull(like.reply)
        assertEquals("dynamic:123456789012345678", feedRoute(like.link))
        assertNull(replies.muted)
    }

    // ---- requests ----

    @Test fun writesCarryUpstreamFields() {
        val portal = FakePortal()
        val owner = portal.signIn()
        portal.onCall = { app.gapFixture(it) }
        portal.calls.clear()
        val chat = portal.accounts.scoped(owner) { whisperChat(it, GAP_KEY, 77, 310) }
        assertEquals("310", portal.calls.last().url.queryParameter("end_seqno"))
        assertNotNull(portal.calls.last().url.queryParameter("w_rid"))
        portal.accounts.scoped(owner) {
            ackWhisper(it, GAP_KEY, 77, 310)
            sendWhisperText(it, GAP_KEY, 77, "你好", "DEV")
            recallWhisper(it, GAP_KEY, 77, chat.rows.first(), "DEV")
            sendWhisperImage(it, GAP_KEY, 77, WhisperUpload("https://i0.hdslb.com/x.png", 4, 3, 1.5, "png"), "DEV")
            removeWhisper(it, GAP_KEY, 77)
            deleteFeedNotice(it, Inbox.MENTIONS, 51)
            setLikeNotice(it, 61, true)
        }
        val calls = portal.calls.drop(1)
        val ack = calls[0]
        assertEquals("GET", ack.method)
        assertEquals("api.vc.bilibili.com", ack.url.host)
        assertEquals("310", ack.url.queryParameter("ack_seqno"))
        assertNotNull(ack.url.queryParameter("w_rid"))
        val text = calls[1].gapForm()
        assertEquals("1", text["msg[msg_type]"])
        assertEquals("""{"content":"你好"}""", text["msg[content]"])
        assertEquals("77", text["msg[receiver_id]"])
        val recall = calls[2].gapForm()
        assertEquals("5", recall["msg[msg_type]"])
        assertEquals("7300000000000000001", recall["msg[content]"])
        val image = JSONObject(calls[3].gapForm()["msg[content]"]!!)
        assertEquals("2", calls[3].gapForm()["msg[msg_type]"])
        assertEquals("https://i0.hdslb.com/x.png", image.getString("url"))
        assertEquals(1, image.getInt("original"))
        val remove = calls[4]
        assertTrue(remove.url.encodedPath.endsWith("/remove_session"))
        assertEquals("77", remove.gapForm()["talker_id"])
        assertNotNull(remove.gapForm()["w_rid"])
        assertEquals(1, (0 until (remove.body as FormBody).size).count { (remove.body as FormBody).name(it) == "csrf" })
        assertEquals("2", calls[5].gapForm()["tp"])
        assertEquals("51", calls[5].gapForm()["id"])
        assertEquals("1", calls[6].gapForm()["notice_state"])
        assertEquals("0", calls[6].gapForm()["tp"])
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(owner) { recallWhisper(it, GAP_KEY, 77, chat.rows[1], "DEV") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(owner) { deleteFeedNotice(it, Inbox.SYSTEM, 1) }
        }
    }

    @Test fun uploadAndReportUseTheirOwnFormat() {
        val seen = CopyOnWriteArrayList<Request>()
        var answer = """{"code":0,"data":{"image_url":"http://i0.hdslb.com/bfs/im/up.png","image_width":8,"image_height":6,"img_size":2.5}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seen += chain.request()
            Response.Builder().request(chain.request()).code(200).protocol(Protocol.HTTP_1_1).message("fixture")
                .body(answer.toResponseBody()).build()
        }.build()
        val session = Session(42, "synthetic", "mock-csrf")
        val upload = uploadWhisperImage(session, byteArrayOf(1, 2, 3), "image/png", client)
        assertEquals(WhisperUpload("https://i0.hdslb.com/bfs/im/up.png", 8, 6, 2.5, "png"), upload)
        val parts = seen.single().body as MultipartBody
        val buffer = Buffer().also { parts.writeTo(it) }.readUtf8()
        assertTrue(buffer.contains("name=\"file_up\""))
        assertTrue(buffer.contains("name=\"biz\"") && buffer.contains("im"))
        assertEquals("/x/dynamic/feed/draw/upload_bfs", seen.single().url.encodedPath)
        assertTrue(seen.single().header("Cookie")!!.contains("SESSDATA=synthetic"))

        answer = """{"status":true}"""
        reportWhisperUser(session, 77, setOf(3, 1), 2, client)
        val report = seen.last()
        assertEquals("space.bilibili.com", report.url.host)
        assertEquals(mapOf("mid" to "77", "reason" to "1,3", "reason_v2" to "2", "csrf" to "mock-csrf"), report.gapForm())
        answer = """{"status":false}"""
        assertThrows(AccountFailure::class.java) { reportWhisperUser(session, 77, setOf(1), null, client) }
        answer = """{"code":-101}"""
        assertThrows(Expired::class.java) { reportWhisperUser(session, 77, setOf(1), null, client) }
        assertThrows(IllegalArgumentException::class.java) { reportWhisperUser(session, 77, emptySet(), null, client) }
        assertThrows(IllegalArgumentException::class.java) { uploadWhisperImage(session, ByteArray(0), "image/png", client) }
    }

    // ---- UI ----

    @Test fun chatSendsOnlyOnButtonAndRecallsAfterConfirmation() {
        show { WhisperConversation(owner(), 77, "私信甲", {}, {}) }
        shown("我发的消息").assertExists()
        shown("你撤回了一条消息").assertExists()
        rule.onNodeWithContentDescription("图片消息").assertExists()
        rule.waitUntil(UI_WAIT) { app.portal.calls.any { it.url.encodedPath.endsWith("/update_ack") } }
        assertTrue(posts().isEmpty())

        rule.onNode(hasSetTextAction()).performTextInput("新消息")
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
        rule.onNodeWithText("发送").performClick()
        rule.waitUntil(UI_WAIT) { posts().size == 1 }
        assertEquals("""{"content":"新消息"}""", posts().single().gapForm()["msg[content]"])

        rule.onNodeWithText("我发的消息").performSemanticsAction(SemanticsActions.OnLongClick)
        shown("撤回这条消息？").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.waitForIdle()
        assertEquals(1, posts().size)
        rule.onNodeWithText("我发的消息").performSemanticsAction(SemanticsActions.OnLongClick)
        rule.onNodeWithText("撤回").performClick()
        rule.waitUntil(UI_WAIT) { posts().size == 2 }
        assertEquals("5", posts().last().gapForm()["msg[msg_type]"])
        shown("你撤回了一条消息")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("你撤回了一条消息").fetchSemanticsNodes().size == 2 }
    }

    @Test fun whisperListShowsNamesAndDeletesOnlyAfterConfirmation() {
        val opened = mutableListOf<String>()
        show { PrivateInbox(owner(), { opened += it }, {}, {}) {} }
        shown("私信甲").assertExists()
        shown("私信乙").assertExists()
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodes(hasText("免打扰 · 未读 3", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onAllNodesWithContentDescription("会话操作")[1].performClick()
        rule.onNodeWithText("删除").performClick()
        shown("确定删除该对话？").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
        rule.onAllNodesWithContentDescription("会话操作")[1].performClick()
        rule.onNodeWithText("删除").performClick()
        rule.onNodeWithText("确定").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("私信乙").fetchSemanticsNodes().isEmpty() }
        assertEquals("88", posts().single().gapForm()["talker_id"])
        rule.onAllNodesWithContentDescription("会话操作")[0].performClick()
        shown("关闭免打扰").assertExists()
        rule.onNodeWithText("置顶").performClick()
        shown("置顶聊天？").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.onAllNodesWithContentDescription("查看空间")[0].performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("user:77"), opened)
        assertEquals(1, posts().size)
    }

    @Test fun lateInboxRefreshCannotRestoreAConfirmedDeletion() {
        show { PrivateInbox(owner(), {}, {}, {}) {} }
        shown("私信乙").assertExists()
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        app.portal.onCall = { request ->
            val response = app.gapFixture(request)
            if (request.url.encodedPath.endsWith("/get_sessions")) {
                started.countDown()
                check(release.await(UI_WAIT, java.util.concurrent.TimeUnit.MILLISECONDS))
            }
            response
        }
        try {
            shown("刷新").assertIsEnabled().performClick()
            rule.waitUntil(UI_WAIT) { started.count == 0L }
            rule.onAllNodesWithContentDescription("会话操作")[1].performClick()
            shown("删除").performClick()
            shown("确定删除该对话？")
            assertTrue(posts().isEmpty())
            shown("确定").performClick()
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("私信乙").fetchSemanticsNodes().isEmpty() }
            assertEquals("88", posts().single().gapForm()["talker_id"])
        } finally { release.countDown() }
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("刷新") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        shown("私信甲").assertExists()
        rule.onNodeWithText("私信乙").assertDoesNotExist()
        rule.onNodeWithText("重试").assertDoesNotExist()
        assertEquals(1, posts().size)
    }

    @Test fun feedDeleteNoticeAndReplyLocate() {
        val opened = mutableListOf<String>()
        show { Messages({ opened += it }, {}) }
        shown("评论者 回复了你").assertExists()
        rule.onNodeWithContentDescription("通知操作").performClick()
        rule.onNodeWithText("删除").performClick()
        shown("确定删除该通知?").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())

        rule.onNodeWithText("评论者 回复了你").performClick()
        shown("查看原文").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("BV1xx411c7mD", opened.last())
        shown("原评论").assertExists()
        shown("评论者 · 回复我的评论").assertExists()
        rule.onNodeWithText("回复").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("回复 @评论者").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
    }

    @Test fun reportAsksForReasonThenConfirmation() {
        show { WhisperLinkSettingsPage("whisperLinkSettings:77", {}, {}) }
        shown("私信甲").assertExists()
        shown("举报").performSemanticsAction(SemanticsActions.OnClick)
        shown("举报: 私信甲").assertExists()
        rule.onNodeWithText("确定").performClick()
        shown("至少选择一项作为举报内容").assertExists()
        rule.onNodeWithText("头像违规").performClick()
        rule.onNodeWithText("确定").performClick()
        shown("确认举报 私信甲？").assertExists()
        shown("头像违规").assertExists()
        rule.onNodeWithText("取消").performClick()
        shown("举报: 私信甲").assertExists()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
    }

    @Test fun likeNoticeTogglesAfterConfirmation() {
        show { Messages({}, {}) }
        shown("收到的赞 · 1").performClick()
        shown("被赞的动态").assertExists()
        rule.onNodeWithContentDescription("通知操作").performClick()
        rule.onNodeWithText("不再通知").performClick()
        shown("这条内容的点赞将不再通知，但仍可在列表内查看，是否继续？").assertExists()
        assertTrue(posts().isEmpty())
        rule.onNodeWithText("确定").performClick()
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() }
        assertEquals("1", posts().single().gapForm()["notice_state"])
        shown("不再通知").assertExists()
    }
}
