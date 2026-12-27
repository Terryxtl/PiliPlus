package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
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
import java.io.IOException

private const val WHISPER_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val WHISPER_NAV = """{"code":0,"data":{"mid":42,"uname":"模拟账号","isLogin":true,
    "wbi_img":{"img_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png",
    "sub_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png"}}}"""
private const val WHISPER_TEXT = """{"sender_uid":77,"receiver_id":42,"receiver_type":1,"msg_type":1,"content":"{\"content\":\"你好\"}","timestamp":1700000000}"""
private const val WHISPER_SESSIONS = """{"has_more":1,"session_list":[
    {"session_type":1,"talker_id":77,"unread_count":2,"top_ts":5,"session_ts":900,"last_msg":$WHISPER_TEXT},
    {"session_type":1,"talker_id":42,"session_ts":800},
    {"session_type":1,"talker_id":0,"session_ts":700},
    {"session_type":9,"talker_id":55,"session_ts":600},
    {"session_type":2,"talker_id":66,"group_name":"合成应援团","group_cover":"//i0.hdslb.com/g.png",
     "last_msg":{"msg_type":2},"session_ts":500}]}"""
private const val WHISPER_CHAT = """{"code":0,"data":{"messages":[{"sender_uid":77,"receiver_id":42,"receiver_type":1,
    "msg_seqno":300,"msg_type":1,"content":"{\"content\":\"你好\"}"}],"has_more":0}}"""

private fun Request.whisperForm(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

class WhisperApp : TestApp() {
    @Volatile var failDnd = false
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { whisperFixture(it) }
    }
    override val accounts get() = portal.accounts

    fun whisperFixture(request: Request): String = when (request.url.encodedPath.substringAfterLast('/')) {
        "nav" -> WHISPER_NAV
        "get_sessions" -> """{"code":0,"data":${WHISPER_SESSIONS.replace("\"has_more\":1", "\"has_more\":0")}}"""
        "user_infos" -> """{"code":0,"data":[{"mid":77,"name":"私信甲","face":"","sign":"合成签名"},{"mid":0,"name":"坏"}]}"""
        "fetch_session_msgs" -> WHISPER_CHAT
        "get_session_ss" -> """{"code":0,"data":{"follow_status":0,"push_setting":0,"show_push_setting":1}}"""
        "get_msg_dnd" -> if (failDnd) throw IOException("synthetic outage")
            else """{"code":0,"data":{"uid_settings":[{"id":77,"setting":0}]}}"""
        "session_detail" -> """{"code":0,"data":{"talker_id":77,"top_ts":0}}"""
        "get" -> """{"code":0,"data":{"show_unfollowed_msg":1,"msg_notify":1}}"""
        "set_msg_dnd", "set_push_ss", "set_top", "modify", "set" -> """{"code":0}"""
        else -> """{"code":-352}"""
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WhisperApp::class)
class WhisperExtrasTest {
    // Resume effects on the Compose test scheduler after IO, never inline on an IO worker.
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @get:Rule val rule = createComposeRule(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = RuntimeEnvironment.getApplication() as WhisperApp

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

    @Test fun threadParsingDropsBadItemsAndKeepsGroups() {
        val page = parseWhisperThreads(JSONObject(WHISPER_SESSIONS), 42,
            parseWhisperUsers(JSONObject("""{"data":[{"mid":77,"name":"私信甲","face":"//i0.hdslb.com/f.png"},{"mid":-1}]}""")))
        assertEquals(listOf(77L, 66L), page.rows.map { it.talker })
        val user = page.rows[0]
        assertEquals("私信甲", user.name)
        assertEquals("https://i0.hdslb.com/f.png", user.face)
        assertEquals("你好", user.preview)
        assertEquals(2, user.unread)
        assertTrue(user.pinned)
        assertFalse(user.group)
        val group = page.rows[1]
        assertTrue(group.group)
        assertEquals("合成应援团", group.name)
        assertEquals("［图片］", group.preview)
        assertEquals(500L, page.next)
        val unnamed = parseWhisperThreads(JSONObject("""{"has_more":1,"session_list":[{"session_type":1,"talker_id":42}]}"""), 42)
        assertTrue(unnamed.rows.isEmpty())
        assertNull(unnamed.next)
        assertEquals("UID 77", parseWhisperThreads(JSONObject(WHISPER_SESSIONS), 42).rows[0].name)
    }

    @Test fun settingParsingAndLocalUpdates() {
        val ss = parseWhisperSessionSs(JSONObject("""{"follow_status":128,"push_setting":1,"show_push_setting":1}"""))
        assertTrue(ss.blocked)
        assertFalse(ss.pushOn)
        assertTrue(ss.showPush)
        assertEquals(true, parseWhisperMuted(JSONObject("""{"uid_settings":[{"id":5,"setting":0},{"id":77,"setting":1}]}"""), 77))
        assertNull(parseWhisperMuted(JSONObject("""{"uid_settings":[]}"""), 77))
        assertNull(parseWhisperPrefs(JSONObject("{}")).showUnfollowed)
        assertEquals(false, parseWhisperPrefs(JSONObject("""{"show_unfollowed_msg":0}""")).showUnfollowed)
        val state = WhisperLinkState(null, ss, false, null, 0)
        assertFalse(state.after(WhisperLinkChange.Block(false)).ss!!.blocked)
        assertEquals(true, state.after(WhisperLinkChange.Mute(true)).muted)
        assertEquals(true, state.after(WhisperLinkChange.Push(true)).ss!!.pushOn)
        assertNull(WhisperFoldedKind.of("dustbin"))
        assertEquals("whisperFolded:unfollowed", WhisperFoldedKind.UNFOLLOWED.route)
    }

    @Test fun signedReadsUseMessageHostAndWritesCarryExpectedFields() {
        val portal = FakePortal()
        val owner = portal.signIn()
        portal.onCall = { app.whisperFixture(it) }
        portal.calls.clear()
        val state = portal.accounts.scoped(owner) { whisperLinkState(it, WHISPER_KEY, 77) }
        assertEquals("私信甲", state.user?.name)
        assertEquals(false, state.muted)
        assertEquals(false, state.pinned)
        assertEquals(0, state.failed)
        assertTrue(portal.calls.all { it.method == "GET" && it.url.host == "api.vc.bilibili.com" })
        assertNotNull(portal.calls.first { it.url.encodedPath.endsWith("/session_detail") }.url.queryParameter("w_rid"))

        portal.calls.clear()
        portal.accounts.scoped(owner) {
            whisperApply(it, WHISPER_KEY, 77, WhisperLinkChange.Mute(true))
            whisperApply(it, WHISPER_KEY, 77, WhisperLinkChange.Push(false))
            whisperApply(it, WHISPER_KEY, 77, WhisperLinkChange.Pin(true))
            whisperApply(it, WHISPER_KEY, 77, WhisperLinkChange.Block(true))
        }
        val (mute, push, pin, block) = portal.calls
        assertEquals(mapOf("build" to "0", "mobi_app" to "web", "csrf_token" to "mock-csrf", "uid" to "42",
            "setting" to "1", "dnd_uid" to "77", "csrf" to "mock-csrf"), mute.whisperForm())
        assertEquals("1", push.whisperForm()["setting"])
        assertEquals("77", push.whisperForm()["talker_uid"])
        val pinFields = pin.whisperForm()
        assertEquals("0", pinFields["op_type"])
        assertNotNull(pinFields["w_rid"])
        assertEquals(1, (0 until (pin.body as FormBody).size).count { (pin.body as FormBody).name(it) == "csrf" })
        assertEquals("api.vc.bilibili.com", pin.url.host)
        assertEquals("api.bilibili.com", block.url.host)
        assertEquals("5", block.whisperForm()["act"])
        assertEquals("77", block.whisperForm()["fid"])

        app.failDnd = true
        val partial = portal.accounts.scoped(owner) { whisperLinkState(it, "", 77) }
        app.failDnd = false
        assertNull(partial.muted)
        assertEquals(1, partial.failed)
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(owner) { whisperApply(it, "", 42, WhisperLinkChange.Mute(true)) }
        }
    }

    @Test fun chatSettingsSendOnlyAfterConfirmation() {
        show { WhisperLinkSettingsPage("whisperLinkSettings:77", {}, {}) }
        shown("私信甲").assertExists()
        shown("消息免打扰").assertExists()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
        rule.onNodeWithText("消息免打扰").performSemanticsAction(SemanticsActions.OnClick)
        shown("开启消息免打扰？").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
        rule.onNodeWithText("消息免打扰").performSemanticsAction(SemanticsActions.OnClick)
        shown("开启消息免打扰？").assertExists()
        rule.onNodeWithText("确定").performClick()
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() && rule.onAllNodesWithText("确定").fetchSemanticsNodes().isEmpty() }
        assertEquals(1, posts().size)
        assertEquals("1", posts().single().whisperForm()["setting"])
        rule.onNodeWithText("消息免打扰").performSemanticsAction(SemanticsActions.OnClick)
        shown("关闭消息免打扰？").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.onNodeWithText("加入黑名单").performSemanticsAction(SemanticsActions.OnClick)
        shown("确认拉黑该用户").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.waitForIdle()
        assertEquals(1, posts().size)
    }

    @Test fun settingsPageConfirmsToggleAndLinksOut() {
        val opened = mutableListOf<String>()
        show { WhisperSettingsPage({ opened += it }, {}) }
        shown("显示未关注人消息").performSemanticsAction(SemanticsActions.OnClick)
        shown("修改消息设置？").assertExists()
        assertTrue(posts().isEmpty())
        rule.onNodeWithText("确定").performClick()
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() }
        assertEquals("0", posts().single().whisperForm()["show_unfollowed_msg"])
        shown("黑名单管理").performSemanticsAction(SemanticsActions.OnClick)
        shown("未关注人消息").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("blacklist", "whisperFolded:unfollowed"), opened)
    }

    @Test fun foldedListOpensReadOnlyChatAndSettings() {
        val opened = mutableListOf<String>()
        show { WhisperFoldedPage("whisperFolded:unfollowed", { opened += it }, {}) }
        shown("私信甲").assertExists()
        shown("合成应援团").assertExists()
        val list = app.portal.calls.first { it.url.encodedPath.endsWith("/get_sessions") }
        assertEquals("2", list.url.queryParameter("session_type"))
        assertNotNull(list.url.queryParameter("w_rid"))
        rule.onNodeWithText("私信甲").performSemanticsAction(SemanticsActions.OnClick)
        shown("你好").assertExists()
        rule.onNodeWithContentDescription("聊天设置").performClick()
        assertEquals(listOf("whisperLinkSettings:77"), opened)
        rule.onNodeWithContentDescription("返回").performClick()
        shown("合成应援团").assertExists()
        assertTrue(posts().isEmpty())
    }
}
