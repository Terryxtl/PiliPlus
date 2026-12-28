package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.test.utils.TestExoPlayerBuilder
import okhttp3.*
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
import kotlinx.coroutines.test.StandardTestDispatcher

private const val IM_PROFILE = """{"code":0,"data":{"mid":42,"uname":"测试登录","isLogin":true,
    "wbi_img":{"img_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png",
    "sub_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png"}}}"""
private const val GROUP_CHAT = """{"code":0,"data":{"messages":[
    {"receiver_type":2,"sender_uid":55,"receiver_id":77,"msg_type":7,"msg_seqno":300,"content":{"source":6,"id":"42","title":"测试卡片"}},
    {"receiver_type":2,"sender_uid":66,"receiver_id":77,"msg_type":1,"msg_seqno":299,"content":{"content":"合成[笑]"}},
    {"receiver_type":1,"sender_uid":77,"receiver_id":42,"msg_type":1,"msg_seqno":301,"content":{"content":"同号个人会话"}},
    {"receiver_type":2,"sender_uid":55,"receiver_id":78,"msg_type":1,"msg_seqno":302,"content":{"content":"其他群组"}}
    ],"e_infos":[{"text":"[笑]","url":"//i0.hdslb.com/test.png"}]}}"""

private fun Request.rpcBody(): ImFields {
    val buffer = Buffer()
    body!!.writeTo(buffer)
    assertEquals(0, buffer.readByte().toInt())
    assertEquals(buffer.readInt().toLong(), buffer.size)
    return ImFields(buffer.readByteArray())
}

class InboxActionsApp : TestApp(), coil.ImageLoaderFactory {
    override fun newImageLoader() = coil.ImageLoader.Builder(this).okHttpClient(transport).build()
    val calls = CopyOnWriteArrayList<Request>()
    @Volatile var deny = false
    @Volatile var holdList = false
    @Volatile var pending: Call? = null
    val releaseList = java.util.concurrent.CountDownLatch(1)
    @Volatile var malformed = false
    @Volatile var audioCard = false
    @Volatile var rich = false
    val vault = MemoryVault().apply {
        stored = Session(42, "mock", "synthetic-csrf", accessKey = "synthetic-app", expires = Long.MAX_VALUE)
    }
    private val transport = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        calls.add(request)
        val response = Response.Builder().request(request).code(200).message("synthetic").protocol(Protocol.HTTP_2)
        val name = request.url.encodedPath.substringAfterLast('/')
        if (request.url.host == "app.bilibili.com") {
            if (holdList && name == "KeywordBlockingList") {
                pending = chain.call()
                check(releaseList.await(UI_WAIT, java.util.concurrent.TimeUnit.MILLISECONDS))
            }
            val bytes = when (name) {
                "KeywordBlockingList" -> byteArrayOf(10, 5, 10, 3, 97, 100, 115, 16, 2, 24, 3)
                "KeywordBlockingAdd", "KeywordBlockingDelete", "ThumbUp", "CoinAdd" -> byteArrayOf()
                "TripleLike" -> byteArrayOf(16, 1, 24, 0, 32, 1)
                "PinSession", "UnpinSession", "ClearUnread", "DeleteSessionList" -> byteArrayOf()
                "Playlist" -> if (rich) {
                    val detail = ImProto().data(1, ImProto().number(1, 3).number(3, 7).bytes())
                        .data(2, ImProto().number(1, 7).string(2, "远端标题").string(4, "远端简介").string(7, "音乐").bytes())
                        .data(4, ImProto().number(1, 55).string(2, "音频创作者").bytes())
                        .data(5, ImProto().number(1, 23).number(2, 11).number(3, 3).number(5, 2).bytes())
                    ImProto().data(4, detail.bytes()).bytes()
                } else byteArrayOf(34, 8, 10, 4, 8, 3, 24, 7, 42, 0)
                else -> error("unmapped RPC")
            }
            val frame = Buffer().writeByte(0).writeInt(bytes.size + if (malformed) 1 else 0).write(bytes)
            response.header("grpc-status", if (deny) "7" else "0").body(frame.readByteArray().toResponseBody())
        } else {
            val body = when (name) {
                "nav" -> IM_PROFILE
                "unread" -> """{"code":0,"data":{"reply":0,"at":0,"like":0,"sys_msg":2}}"""
                "single_unread" -> """{"code":0,"data":{"follow_unread":1}}"""
                "reply" -> """{"code":0,"data":{"items":[]}}"""
                "dyn" -> """{"code":0,"data":{"dyn_id_str":"1001"}}"""
                "query_notify_list" -> if (rich) """{"code":0,"data":[{"id":8,"title":"合成通知","cursor":501,
                    "content":{"web":"#{播放合成音频}{https://www.bilibili.com/audio/au7}"}}]}""" else """{"code":0,"data":[{"id":8,"title":"模拟通知","cursor":"501"},
                    {"id":7,"title":"较早通知","cursor":"490"}]}"""
                "update_cursor", "update_ack" -> if (deny) """{"code":-403}""" else """{"code":0}"""
                "v2", "get", "del_notify_list", "send_msg" -> """{"code":0,"data":{"show_unfollowed_msg":1}}"""
                "get_sessions" -> """{"code":0,"data":{"session_list":[
                    {"session_type":2,"talker_id":77,"group_name":"模拟群组","unread_count":3},
                    {"session_type":1,"talker_id":77,"last_msg":{"sender_uid":77,"msg_type":1,"content":{"content":"同号个人会话"}}}]}}"""
                "user_infos" -> """{"code":0,"data":[{"mid":77,"name":"合成用户"}]}"""
                "get_msg_dnd" -> """{"code":0,"data":{"uid_settings":[]}}"""
                "fetch_session_msgs" -> if (audioCard) """{"code":0,"data":{"messages":[
                    {"receiver_type":2,"sender_uid":55,"receiver_id":77,"msg_type":10,"msg_seqno":300,
                     "content":{"title":"音频分享","jump_uri":"https://www.bilibili.com/audio/au7","jump_text":"打开音频"}}]}}"""
                    else GROUP_CHAT
                else -> """{"code":-352}"""
            }
            response.body(body.toResponseBody())
        }
        response.build()
    }.build()
    override val accounts = Accounts(AccountApi(transport), vault)
    override val api = Bili { url ->
        when {
            "/song/info?" in url -> """{"code":0,"data":{"id":7,"uid":55,"title":"合成音频","duration":60}}"""
            "/song/upper?" in url -> """{"code":0,"data":{"data":[]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this).build()
    fun callsTo(name: String) = calls.filter { it.url.encodedPath.endsWith("/$name") }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = InboxActionsApp::class, qualifiers = "w411dp-h850dp")
class InboxActionsEntryTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())
    private val app get() = rule.activity.application as InboxActionsApp
    private fun shown(label: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }
    private fun tap(label: String) { shown(label).performSemanticsAction(SemanticsActions.OnClick) }
    private fun inbox() {
        shown("3").assertExists()
        rule.onNodeWithContentDescription("消息中心").performClick()
        shown("系统通知 · 2")
    }
    private fun keywords() {
        inbox()
        rule.onNodeWithContentDescription("消息设置").performClick()
        tap("消息屏蔽词")
        shown("1/2")
    }

    @Test fun homeRulesLimitsCancelAddDeleteAndAuthorization() {
        keywords()
        tap("添加消息屏蔽词")
        val field = rule.onNode(hasSetTextAction())
        field.performTextInput("ads")
        shown("已存在相同屏蔽词")
        shown("添加").assertIsNotEnabled()
        field.performTextReplacement("四个汉字")
        shown("屏蔽词过长")
        shown("添加").assertIsNotEnabled()
        field.performTextReplacement("测试")
        tap("取消")
        assertTrue(app.callsTo("KeywordBlockingAdd").isEmpty())
        tap("添加消息屏蔽词")
        field.performTextInput("测试")
        tap("添加")
        shown("2/2")
        shown("已达到屏蔽词数量上限").assertIsNotEnabled()
        val add = app.callsTo("KeywordBlockingAdd").single()
        assertEquals("测试", add.rpcBody().string(1))
        assertEquals("identify_v1 synthetic-app", add.header("Authorization"))
        assertNull(add.header("Cookie"))
        assertEquals("/bilibili.app.im.v1.im/KeywordBlockingAdd", add.url.encodedPath)
        tap("ads")
        tap("取消")
        assertTrue(app.callsTo("KeywordBlockingDelete").isEmpty())
        tap("ads")
        tap("删除")
        shown("1/2")
        rule.onNodeWithText("ads").assertDoesNotExist()
        assertEquals("ads", app.callsTo("KeywordBlockingDelete").single().rpcBody().string(1))
        assertTrue(app.callsTo("modify").isEmpty())
    }

    @Test fun leavingKeywordScreenCancelsItsOutstandingCall() {
        inbox()
        rule.onNodeWithContentDescription("消息设置").performClick()
        app.holdList = true
        try {
            tap("消息屏蔽词")
            shown("账号同步")
            rule.waitUntil(UI_WAIT) { app.pending != null }
            rule.onNodeWithContentDescription("返回").performClick()
            shown("黑名单管理")
            rule.waitUntil(UI_WAIT) { app.pending?.isCanceled() == true }
        } finally {
            app.releaseList.countDown()
        }
        shown("黑名单管理")
        rule.onNodeWithText("ads").assertDoesNotExist()
        assertEquals(1, app.callsTo("KeywordBlockingList").size)
    }

    @Test fun refusedListRetriesAndFailedAddNeverAppearsLocally() {
        app.deny = true
        inbox()
        rule.onNodeWithContentDescription("消息设置").performClick()
        tap("消息屏蔽词")
        shown("服务拒绝了此操作，请检查账号权限")
        app.deny = false
        tap("重试")
        shown("1/2")
        tap("添加消息屏蔽词")
        rule.onNode(hasSetTextAction()).performTextInput("拒绝")
        app.deny = true
        tap("添加")
        shown("服务拒绝了此操作，请检查账号权限，请刷新确认结果")
        tap("取消")
        shown("1/2")
        rule.onNodeWithText("拒绝").assertDoesNotExist()
        assertEquals(1, app.callsTo("KeywordBlockingAdd").size)
        assertTrue(app.localWhisperRules(42).words.isEmpty())
    }

    @Test fun localRuleMasksPreviewsAndChatAndStaysWithOwner() {
        keywords()
        tap("仅本机")
        shown("还未添加屏蔽词")
        tap("添加消息屏蔽词")
        rule.onNode(hasSetTextAction()).performTextInput("个人会话")
        tap("添加")
        shown("1/100")
        assertEquals(listOf("个人会话"), app.localWhisperRules(42).words)
        assertTrue(app.localWhisperRules(84).words.isEmpty())
        assertTrue(app.callsTo("KeywordBlockingAdd").isEmpty())
        rule.onNodeWithContentDescription("返回").performClick()
        tap("未关注人消息")
        tap("［已屏蔽］")
        shown("进入会话会发送已读回执 · 长按自己的消息可撤回")
        shown("［已屏蔽］")
        rule.onNodeWithText("同号个人会话").assertDoesNotExist()
    }

    @Test fun systemCursorFailureKeepsBadgeThenRetryAndConfirmedDelete() {
        inbox()
        app.deny = true
        tap("系统通知 · 2")
        shown("模拟通知")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("标记已读失败", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shown("系统通知 · 2")
        app.deny = false
        tap("刷新")
        shown("系统通知")
        val cursors = app.callsTo("update_cursor")
        assertEquals(2, cursors.size)
        assertTrue(cursors.all { it.url.host == "message.bilibili.com" && it.url.queryParameter("cursor") == "501" &&
            it.url.queryParameter("csrf") == "synthetic-csrf" && it.method == "GET" })
        rule.onAllNodesWithContentDescription("通知操作").onFirst().performClick()
        tap("删除")
        tap("取消")
        assertTrue(app.callsTo("del_notify_list").isEmpty())
        rule.onAllNodesWithContentDescription("通知操作").onFirst().performClick()
        tap("删除")
        tap("确定")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("模拟通知").fetchSemanticsNodes().isEmpty() }
        val request = app.callsTo("del_notify_list").single()
        assertEquals("POST", request.method)
        assertEquals(8L, JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).getJSONArray("ids").getLong(0))
        shown("较早通知")
        rule.onNodeWithContentDescription("返回").performClick()
        shown("1")
    }

    @Test fun groupCardOpensAudioViaMainActivityAndAckFailureKeepsBadge() {
        inbox()
        rule.onNodeWithContentDescription("消息设置").performClick()
        tap("应援团消息")
        app.deny = true
        app.audioCard = true
        tap("模拟群组")
        shown("打开音频")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("标记已读失败", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("返回").performClick()
        shown("未读 3 · 应援团")
        app.deny = false
        tap("模拟群组")
        tap("打开音频")
        shown("合成音频")
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("投币") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        tap("投币")
        tap("取消")
        assertTrue(app.callsTo("CoinAdd").isEmpty())
        assertEquals(1, app.callsTo("Playlist").size)
    }

    @Test fun groupMenuEncodesGroupIdsAndLeavesPrivateSessionAlone() {
        inbox()
        rule.onNodeWithContentDescription("消息设置").performClick()
        tap("应援团消息")
        shown("模拟群组")
        fun menu() = rule.onNodeWithContentDescription("管理群聊 模拟群组").performClick()
        menu()
        tap("置顶群聊")
        tap("取消")
        assertTrue(app.callsTo("PinSession").isEmpty())
        menu()
        tap("置顶群聊")
        tap("确定")
        shown("置顶 · 未读 3 · 应援团")
        val id = ImFields(app.callsTo("PinSession").single().rpcBody().all(1).single())
        assertTrue(id.all(1).isEmpty())
        assertEquals(77L, ImFields(id.all(2).single()).number(1))
        menu()
        tap("取消群聊置顶")
        tap("确定")
        shown("未读 3 · 应援团")
        assertEquals(1, app.callsTo("UnpinSession").size)
        menu()
        tap("标记群聊已读")
        tap("确定")
        shown("应援团")
        val clear = app.callsTo("ClearUnread").single().rpcBody()
        assertEquals(5L, clear.number(1))
        assertEquals(77L, ImFields(ImFields(clear.all(2).single()).all(2).single()).number(1))
        fun manageList() = rule.onNodeWithContentDescription("管理群聊列表").performClick()
        manageList()
        tap("清空群聊列表")
        tap("取消")
        assertTrue(app.callsTo("DeleteSessionList").isEmpty())
        manageList()
        tap("清空群聊列表")
        tap("确定")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("模拟群组").fetchSemanticsNodes().isEmpty() }
        shown("同号个人会话")
        assertEquals(5L, app.callsTo("DeleteSessionList").single().rpcBody().number(1))
        assertTrue(app.callsTo("remove_session").isEmpty())
    }

    @Test fun deniedBulkReadKeepsGroupUnreadAndPrivateNames() {
        inbox()
        rule.onNodeWithContentDescription("消息设置").performClick()
        tap("应援团消息")
        shown("模拟群组")
        app.deny = true
        rule.onNodeWithContentDescription("管理群聊列表").performClick()
        tap("全部群聊标为已读")
        tap("确定")
        shown("服务拒绝了此操作，请检查账号权限，请刷新确认结果")
        shown("确定").assertIsNotEnabled()
        tap("取消")
        shown("未读 3 · 应援团")
        shown("同号个人会话")
        val clear = app.callsTo("ClearUnread").single().rpcBody()
        assertEquals(5L, clear.number(1))
        assertTrue(clear.all(2).isEmpty())
        assertTrue(app.callsTo("DeleteSessionList").isEmpty())
    }

    @Test fun richSystemLinkOpensAudioAndShareRequiresConfirmation() {
        app.rich = true
        inbox()
        tap("系统通知 · 2")
        shown("播放合成音频")
        shown("系统通知")
        rule.onNodeWithText("播放合成音频", useUnmergedTree = true).performTouchInput { click(center) }
        shown("合成音频")
        tap("在线详情 · 音乐")
        shown("远端标题")
        shown("音频创作者")
        shown("远端简介")
        shown("23 赞 · 11 硬币 · 3 收藏 · 2 分享")
        tap("关闭")
        rule.onNodeWithContentDescription("播放信息").performClick()
        shown("播放器音量 100%")
        rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(1f, 0f..1f)))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.4f) }
        shown("播放器音量 40%")
        tap("关闭")
        rule.onNodeWithContentDescription("分享音频").performClick()
        tap("分享至动态")
        rule.onNode(hasSetTextAction()).performTextInput("试听附言")
        tap("转发")
        tap("取消")
        assertTrue(app.callsTo("dyn").isEmpty())
        tap("转发")
        tap("确认转发")
        rule.waitUntil(UI_WAIT) { app.callsTo("dyn").isNotEmpty() }
        val post = app.callsTo("dyn").single()
        assertEquals("synthetic-csrf", post.url.queryParameter("csrf"))
        val payload = JSONObject(Buffer().also { post.body!!.writeTo(it) }.readUtf8())
        assertEquals(5, payload.getJSONObject("dyn_req").getInt("scene"))
        assertEquals("试听附言", payload.obj("dyn_req").obj("content").getJSONArray("contents").getJSONObject(0).str("raw_text"))
        val src = payload.obj("web_repost_src").obj("revs_id")
        assertEquals(7L, src.getLong("rid"))
        assertEquals(256, src.getInt("dyn_type"))
    }

    @Test fun groupInboxSeparatesEqualIdsAndUsesGroupAckAndSend() {
        inbox()
        rule.onNodeWithContentDescription("消息设置").performClick()
        tap("应援团消息")
        tap("模拟群组")
        shown("［分享］测试卡片")
        shown("查看分享")
        shown("UID 55")
        rule.onNodeWithText("其他群组").assertDoesNotExist()
        rule.onNodeWithText("同号个人会话").assertDoesNotExist()
        rule.onNodeWithContentDescription("聊天设置").assertDoesNotExist()
        assertEquals("2", app.callsTo("fetch_session_msgs").single().url.queryParameter("session_type"))
        val ack = app.callsTo("update_ack").single()
        assertEquals("300", ack.url.queryParameter("ack_seqno"))
        assertEquals("2", ack.url.queryParameter("session_type"))
        assertTrue(app.callsTo("send_msg").isEmpty())
        rule.onNode(hasSetTextAction()).performTextInput("模拟群发言")
        tap("发送")
        rule.waitUntil(UI_WAIT) { app.callsTo("send_msg").isNotEmpty() }
        val form = app.callsTo("send_msg").single().body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("2", fields["msg[receiver_type]"])
        assertEquals("77", fields["msg[receiver_id]"])
        assertEquals("模拟群发言", JSONObject(fields["msg[content]"]!!).getString("content"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = InboxActionsApp::class, qualifiers = "w411dp-h850dp")
class AudioActionsEntryTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createComposeRule(effectContext = StandardTestDispatcher())
    private val app get() = RuntimeEnvironment.getApplication() as InboxActionsApp
    private fun owner(): Active {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        return (app.accounts.state.value as Identity.Signed).account
    }
    private fun show() {
        owner()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { AudioPage("audio:7", {}, {}) } }
        }
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("点赞") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun tap(label: String) {
        rule.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
    }
    private fun waitFor(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun audioPageLikeUndoConfirmCoinsWithLikeAndCancel() {
        show()
        tap("点赞")
        tap("取消")
        assertTrue(app.callsTo("ThumbUp").isEmpty())
        tap("点赞")
        tap("确定")
        waitFor("取消点赞")
        tap("取消点赞")
        tap("确定")
        waitFor("点赞")
        assertEquals(listOf(0L, 1L), app.callsTo("ThumbUp").map { it.rpcBody().number(2) })
        tap("投币")
        tap("2 枚硬币")
        rule.onNode(isToggleable()).performClick()
        assertTrue(app.callsTo("CoinAdd").isEmpty())
        tap("确定")
        waitFor("已投币")
        rule.onNodeWithText("已投币").assertIsNotEnabled()
        rule.onNodeWithText("取消点赞").assertExists()
        val request = app.callsTo("CoinAdd").single()
        assertEquals("/bilibili.app.listener.v1.Listener/CoinAdd", request.url.encodedPath)
        val body = request.rpcBody()
        assertEquals(2L, body.number(2))
        assertEquals(1L, body.number(3))
        assertArrayEquals(byteArrayOf(8, 3, 24, 7, 34, 1, 7), body.all(1).single())
    }

    @Test fun partialTripleDoesNotClaimCoinsAndRejectedRequestDoesNotRetry() {
        show()
        tap("一键三连")
        tap("确定")
        waitFor("已收藏")
        rule.onNodeWithText("投币").assertIsEnabled()
        rule.onNodeWithText("取消点赞").assertExists()
        app.deny = true
        tap("投币")
        tap("确定")
        waitFor("服务拒绝了此操作，请检查账号权限，请刷新确认结果")
        rule.onNodeWithText("确定").assertIsNotEnabled()
        tap("取消")
        rule.onNodeWithText("投币").assertIsEnabled()
        assertEquals(1, app.callsTo("TripleLike").size)
        assertEquals(1, app.callsTo("CoinAdd").size)
    }

    @Test fun webAndExpiredSessionsNeverCallAppRpcAndMalformedReplyFails() {
        val account = owner()
        val api = app.accounts.api
        for (token in listOf("", "expired")) {
            val invalid = Session(42, "mock", "csrf", accessKey = token, expires = 1)
            assertThrows(AccountFailure::class.java) { api.whisperRules(invalid) }
        }
        assertTrue(app.callsTo("KeywordBlockingList").isEmpty())
        app.malformed = true
        assertThrows(IllegalArgumentException::class.java) { app.accounts.scoped(account) { whisperRules(it) } }
        assertTrue(app.accounts.logout())
        assertThrows(Expired::class.java) { app.accounts.scoped(account) { whisperRules(it) } }
        assertEquals(1, app.callsTo("KeywordBlockingList").size)
    }

    @Test fun routesUseKnownSourcesAndSafeSchemesAndEmojiAreBounded() {
        fun route(type: Int, json: String) = JSONObject(json).whisperCard(type)?.links?.singleOrNull()?.route
        assertEquals("article:42", route(7, """{"source":6,"id":"42"}"""))
        assertEquals("ep:9", route(7, """{"source":16,"id":9}"""))
        assertEquals("dynamic:123456789", route(7, """{"source":11,"id":123456789}"""))
        assertEquals("live:12", route(14, """{"source":"直播","sourceID":"12"}"""))
        assertEquals("BV17x411w7KC", route(11, """{"bvid":"BV17x411w7KC"}"""))
        assertEquals("article:93", route(12, """{"rid":93}"""))
        assertNull(route(13, """{"jump_url":"javascript:alert(1)"}"""))
        assertNull(route(10, """{"jump_uri":"file:///test"}"""))
        assertNull("https://i0.hdslb.com.untrusted.invalid/f".whisperCdn())
        val rows = parseWhisperChat(JSONObject(GROUP_CHAT).getJSONObject("data"), 42, 77, true).rows
        assertEquals(listOf(300L, 299L), rows.map { it.seq })
        assertEquals("https://i0.hdslb.com/test.png", rows.last().emotes["[笑]"])
        assertEquals(1, keywordLength("👩‍💻"))
    }
}
