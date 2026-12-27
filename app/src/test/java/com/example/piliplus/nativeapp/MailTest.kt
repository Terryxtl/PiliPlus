package com.example.piliplus.nativeapp

import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

private const val WEB = """"wbi_img":{"img_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png"}"""
private const val ROW = """{"id":6,"user":{"nickname":"甲"},"item":{"source_content":"合成回复","target_reply_content":"原评论"}}"""
private const val FIRST = """{"code":0,"data":{"items":[$ROW,$ROW],"cursor":{"id":6,"time":100,"is_end":false}}}"""
private const val SECOND = """{"code":0,"data":{"items":[$ROW,{"id":4,"user":{"nickname":"乙"},"item":{"source_content":"更早的回复"}}],"cursor":{"id":6,"time":100,"is_end":false}}}"""
private const val LIKE = """{"id":10,"users":[{"nickname":"甲"}],"item":{"title":"合成投稿"},"counts":2}"""
private const val TEXT = """{"sender_uid":77,"receiver_id":84,"receiver_type":1,"msg_seqno":300,"msg_type":1,"content":"{\"content\":\"你好\"}"}"""
private const val CHAT = """{"code":0,"data":{"messages":[$TEXT,$TEXT,{"sender_uid":84,"receiver_id":77,"msg_type":2,"msg_seqno":299}],"has_more":1}}"""
private const val THREADS = """{"code":0,"data":{"session_list":[{"session_type":1,"talker_id":77,"unread_count":2,"last_msg":$TEXT,"session_ts":12345}],"has_more":1}}"""

private fun profile(mid: Long) = """{"code":0,"data":{"mid":$mid,"uname":"合成账号$mid","isLogin":true,$WEB}}"""

class MailApp : TestApp() {
    @Volatile var approve = false
    @Volatile var fail = false
    val portal = FakePortal().apply {
        vault.stored = Session(84, "other-test", "other-test-csrf")
        onCall = { fixture(it) }
    }
    override val accounts get() = portal.accounts

    private fun fixture(request: Request): String = when (request.url.encodedPath.substringAfterLast('/')) {
        "generate" -> FakePortal.qr
        "poll" -> FakePortal.poll(if (approve) 0 else 86101)
        "nav" -> profile(if (request.header("Cookie")!!.contains("DedeUserID=42")) 42 else 84)
        "unread" -> """{"code":0,"data":{"reply":1,"at":0,"like":0,"sys_msg":0}}"""
        "single_unread" -> """{"code":0,"data":{"follow_unread":2}}"""
        "reply" -> when {
            fail -> throw IOException("synthetic outage")
            request.url.queryParameter("id") != null -> SECOND
            else -> FIRST
        }
        "at" -> """{"code":0,"data":{"items":[]}}"""
        "like" -> """{"code":0,"data":{"latest":{"items":[$LIKE]},"total":{"items":[$LIKE]}}}"""
        "like_detail" -> """{"code":0,"data":{"items":[{"user":{"mid":13,"nickname":"丙"}}],"page":{"is_end":true}}}"""
        "query_notify_list" -> """{"code":0,"data":[{"id":7,"title":"合成系统通知","content":"{\"web\":\"通知正文\"}"}]}"""
        "get_sessions" -> THREADS
        "fetch_session_msgs" -> CHAT
        "user_infos" -> """{"code":0,"data":[{"mid":77,"name":"私信甲","face":""}]}"""
        "get_msg_dnd" -> """{"code":0,"data":{"uid_settings":[{"id":77,"setting":0}]}}"""
        "update_ack" -> """{"code":0}"""
        else -> error("unexpected test endpoint")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MailApp::class)
class MailEntryTest {
    // Resume effects on the Compose test scheduler after IO, never inline on an IO worker.
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = rule.activity.application as MailApp
    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    private fun tap(text: String) { shown(text).performScrollTo().performClick() }
    private fun back() { rule.onNodeWithContentDescription("返回").performClick() }
    private fun inbox() {
        shown("3").assertExists()
        rule.onNodeWithContentDescription("消息中心").performClick()
    }

    @Test fun mineAddByQrSwitchAndRemoveOnlyInactiveLogin() {
        rule.onNodeWithText("我的").performClick()
        shown("合成账号84").assertIsDisplayed()
        tap("账号管理")
        tap("扫码添加账号")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription("登录二维码").fetchSemanticsNodes().isNotEmpty() }
        app.approve = true
        rule.mainClock.advanceTimeBy(2200)
        shown("当前账号 · 合成账号42").assertIsDisplayed()
        tap("切换")
        shown("当前账号 · 合成账号84").assertIsDisplayed()
        tap("移除")
        rule.onNodeWithText("取消").performClick()
        assertEquals(2, app.accounts.roster.value.ids.size)
        tap("移除")
        rule.onNodeWithText("确认移除").performClick()
        rule.waitUntil(UI_WAIT) { app.accounts.roster.value.ids == listOf(84L) }
        back()
        shown("合成账号84").assertIsDisplayed()
        assertTrue(app.portal.calls.all { it.method == "GET" })
        assertTrue(app.portal.calls.filter { it.url.encodedPath.endsWith("/poll") }.all { it.header("Cookie") == null })
    }

    @Test fun homeBadgeReplyBackPaginationFailureRetryAndEmptyTab() {
        inbox()
        tap("甲 回复了你")
        assertTrue(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        shown("合成回复\n原评论").assertIsDisplayed()
        back()
        shown("本次已查看").assertIsDisplayed()
        app.fail = true
        tap("加载更多")
        shown("网络连接失败，请检查网络").assertExists()
        shown("甲 回复了你").assertExists()
        app.fail = false
        tap("重试")
        shown("更早的回复").assertExists()
        rule.onAllNodesWithText("甲 回复了你").assertCountEquals(1)
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals(2, app.portal.calls.count { it.url.queryParameter("reply_time") == "100" })
        tap("@我的")
        shown("暂无消息").assertIsDisplayed()
        back()
        rule.waitForIdle()
        assertEquals(0, rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
        assertEquals(1, app.portal.calls.count { it.url.encodedPath.endsWith("/unread") })
    }

    @Test fun expiredOwnerLeavesDetailAndGuestDoesNotFetchMessages() {
        inbox()
        tap("甲 回复了你")
        shown("合成回复\n原评论").assertIsDisplayed()
        val owner = (app.accounts.state.value as Identity.Signed).account
        app.portal.onCall = { """{"code":-101}""" }
        assertThrows(Expired::class.java) { app.accounts.scoped(owner) { folders(it) } }
        shown("登录后查看账号消息").assertIsDisplayed()
        rule.onNodeWithText("合成回复\n原评论").assertDoesNotExist()
        val count = app.portal.calls.size
        back()
        rule.onNodeWithContentDescription("消息中心").performClick()
        shown("登录后查看账号消息").assertIsDisplayed()
        rule.onNodeWithText("前往个人中心").performClick()
        shown("扫码登录").assertIsDisplayed()
        assertEquals(count, app.portal.calls.size)
    }

    @Test fun mineLikesSystemAndPrivateConversationAck() {
        rule.onNodeWithText("我的").performClick()
        tap("消息中心")
        tap("收到的赞")
        tap("合成投稿")
        shown("丙").assertIsDisplayed()
        back()
        tap("系统通知")
        tap("合成系统通知")
        shown("通知正文").assertIsDisplayed()
        back()
        tap("私信 · 2")
        shown("私信甲").assertExists()
        shown("未读 2").assertExists()
        tap("你好")
        shown("［图片］").assertExists()
        rule.onAllNodesWithText("你好").assertCountEquals(1)
        rule.waitUntil(UI_WAIT) { app.portal.calls.any { it.url.encodedPath.endsWith("/update_ack") } }
        back()
        shown("私信甲").assertExists()
        rule.onNodeWithText("未读 2").assertDoesNotExist()
        val calls = app.portal.calls
        // Reading and the read ack are GETs; nothing is sent without a button press.
        assertTrue(calls.all { it.method == "GET" && it.url.isHttps })
        val ack = calls.single { it.url.encodedPath.endsWith("/update_ack") }
        assertEquals("300", ack.url.queryParameter("ack_seqno"))
        assertEquals("77", ack.url.queryParameter("talker_id"))
        assertTrue(calls.all { it.header("Cookie") == app.portal.vault.stored!!.cookie() })
        assertEquals("10", calls.single { it.url.encodedPath.endsWith("/like_detail") }.url.queryParameter("card_id"))
        assertEquals("message.bilibili.com", calls.single { it.url.encodedPath.endsWith("query_notify_list") }.url.host)
        val chat = calls.single { it.url.encodedPath.endsWith("fetch_session_msgs") }
        assertEquals("api.vc.bilibili.com", chat.url.host)
        assertEquals("77", chat.url.queryParameter("talker_id"))
        assertNotNull(chat.url.queryParameter("w_rid"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MailApiTest {
    private val f = FakePortal()
    private val accounts = f.accounts
    private fun owner(): Active {
        f.onCall = { profile(84) }
        accounts.verify(accounts.ticket(), Session(84, "example", "example-csrf"))
        return (accounts.state.value as Identity.Signed).account
    }

    @Test fun chatAndSessionCursorsRejectWrongParticipants() {
        val owner = owner()
        f.onCall = { THREADS }
        val list = accounts.messages(owner, Inbox.PRIVATE, null, null)
        accounts.messages(owner, Inbox.PRIVATE, null, list.next)
        assertEquals("12345", f.calls.last().url.queryParameter("end_ts"))
        f.onCall = { CHAT }
        val chat = accounts.messages(owner, Inbox.PRIVATE, 77, null)
        accounts.messages(owner, Inbox.PRIVATE, 77, chat.next)
        assertEquals("299", f.calls.last().url.queryParameter("end_seqno"))
        assertThrows(IllegalArgumentException::class.java) { accounts.messages(owner, Inbox.PRIVATE, 78, null) }
        assertTrue(f.calls.all { it.method == "GET" && !it.url.toString().contains("example-csrf") })
    }

    @Test fun statusSuppressionAndCursorCycles() {
        val owner = owner()
        f.onCall = { CHAT.replace("\"msg_type\":1", "\"msg_status\":1,\"msg_type\":1") }
        val list = MailList()
        list.accept(accounts.messages(owner, Inbox.PRIVATE, 77, null), true)
        assertEquals(listOf("［撤回消息］", "［图片］"), list.rows.map { it.body })
        list.accept(MailPage(listOf(Notice(7, "x", "y")), MailCursor(7)), false)
        list.accept(MailPage(listOf(Notice(5, "x", "y")), MailCursor(299)), false)
        assertNull(list.next)
        list.accept(MailPage(listOf(Notice(5, "x", "y")), MailCursor(5)), false)
        assertNull(list.next)
    }

    @Test fun malformedRestrictionRedirectAndExpiredAreNotEmpty() {
        val owner = owner()
        fun read() = accounts.messages(owner, Inbox.MENTIONS, null, null)
        f.onCall = { """{"code":0,"data":{}}""" }
        assertTrue(runCatching { read() }.isFailure)
        f.code = 302
        val count = f.calls.size
        assertThrows(AccountFailure::class.java) { read() }
        assertEquals(count + 1, f.calls.size)
        f.code = 200
        f.onCall = { """{"code":-352}""" }
        assertThrows(AccountFailure::class.java) { read() }
        assertTrue(accounts.state.value is Identity.Signed)
        f.onCall = { """{"code":-101}""" }
        assertThrows(Expired::class.java) { read() }
        assertNull(f.vault.stored)
        assertTrue(accounts.state.value is Identity.Guest)
    }
}
