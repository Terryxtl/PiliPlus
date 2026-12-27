package com.example.piliplus.nativeapp

import android.content.Context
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

// Image hosts use the reserved .invalid domain so Coil never reaches a real server.
private const val CHAT_EMOTES = """{"code":0,"data":{"data":[
 {"pkg_name":"通用表情","pkg_type":3,"current_cover":"https://emote.invalid/c.png","emoticons":[
   {"emoji":"[dog]","url":"https://emote.invalid/dog.png","width":20,"height":20},
   {"emoji":"","url":"https://emote.invalid/x.png"},
   {"emoji":"[dog]","url":"https://emote.invalid/dog2.png"}]},
 {"pkg_name":"房间专属","pkg_type":2,"emoticons":[
   {"emoji":"干杯","url":"//emote.invalid/cheers.png","emoticon_unique":"room_5_cheers","width":160,"height":160},
   {"emoji":"缺少编号","url":"https://emote.invalid/y.png"},
   {"emoji":"缺少图片","emoticon_unique":"room_5_none"}]},
 {"pkg_name":"空包","pkg_type":1,"emoticons":[{"emoji":"坏"}]},
 {"pkg_type":1,"emoticons":[{"emoji":"无名","url":"https://emote.invalid/z.png","emoticon_unique":"u1"}]}]}}"""
private const val CHAT_SHIELD = """{"code":0,"data":{"shield_info":{
 "shield_rules":{"rank":0,"verify":0,"level":5},
 "keyword_list":["关键词甲"," ",null,"关键词甲"],
 "shield_user_list":[{"uid":66,"uname":"用户乙"},{"uid":0,"uname":"无效"},{"uname":"缺编号"}]}}}"""
private const val CHAT_OK = """{"code":0,"message":"","data":{}}"""

private fun Request.chatFields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

class LiveChatApp : TestApp() {
    @Volatile var sendReply = CHAT_OK
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { request ->
            when (request.url.encodedPath) {
                "/x/web-interface/nav" -> FakePortal.profile
                "/xlive/web-ucenter/v2/emoticon/GetEmoticons" -> CHAT_EMOTES
                "/xlive/web-room/v1/index/getInfoByUser" -> CHAT_SHIELD
                "/msg/send" -> sendReply
                "/liveact/shield_user" -> """{"code":0,"data":{"uid":77,"uname":"新屏蔽"}}"""
                else -> if (request.method == "POST") CHAT_OK else """{"code":-352}"""
            }
        }
    }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveChatApiTest {
    @Test fun emotePacksDropBadItems() {
        val packs = parseLiveEmotes(JSONObject(CHAT_EMOTES).getJSONObject("data"))
        assertEquals(listOf("通用表情", "房间专属", "表情 4"), packs.map { it.name })
        val inline = packs[0]
        assertTrue(inline.inline)
        assertEquals(listOf("[dog]"), inline.emotes.map { it.name })
        assertEquals("dog", inline.emotes.single().label)
        val sticker = packs[1].emotes.single()
        assertFalse(packs[1].inline)
        assertEquals("room_5_cheers", sticker.unique)
        assertEquals("https://emote.invalid/cheers.png", sticker.url)
        assertTrue(parseLiveEmotes(JSONObject("""{"data":[{"pkg_type":3},"x"]}""")).isEmpty())
    }

    @Test fun shieldInfoParsesAndDropsBadRules() {
        val info = parseShieldInfo(JSONObject(CHAT_SHIELD).getJSONObject("data"))
        assertEquals(5, info.level)
        assertTrue(info.enabled)
        assertEquals(listOf("关键词甲"), info.keywords)
        assertEquals(listOf(LiveShieldUser(66, "用户乙")), info.users)
        assertEquals(LiveShieldInfo(), parseShieldInfo(JSONObject("{}")))
        assertFalse(LiveShieldInfo().enabled)
        assertEquals(1, info.with(LiveSilent.RANK, 1).rank)
        assertEquals(LiveDmRules(listOf("关键词甲"), setOf(66L), setOf("用户乙")), info.rules())
    }

    @Test fun filterHidesKeywordsAndUsers() {
        val rules = LiveDmRules(listOf("剧透", "ABC"), setOf(66L), setOf("用户乙"))
        assertTrue(liveDanmakuAllowed("任何内容", 66, LiveDmRules()))
        assertFalse(liveDanmakuAllowed("不要剧透啊", 1, rules))
        assertFalse(liveDanmakuAllowed("xx abc yy", 0, rules))
        assertFalse(liveDanmakuAllowed("你好", 66, rules))
        assertTrue(liveDanmakuAllowed("你好", 67, rules))
        assertFalse(liveDanmakuAllowed("你好", 0, rules, "用户乙"))
        assertTrue(liveDanmakuAllowed("你好", 67, rules, "用户乙"))
    }

    @Test fun ruleCacheSurvivesANewStore() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("live_chat_test", Context.MODE_PRIVATE)
        val rules = LiveDmRules(listOf("甲"), setOf(9L), setOf("乙"))
        LiveDmRuleStore(prefs).save(42, rules)
        val fresh = LiveDmRuleStore(prefs)
        assertEquals(rules, fresh.rules(42))
        assertEquals(LiveDmRules(), fresh.rules(43))
        assertEquals(rules, fresh.state.value[42L])
        prefs.edit().putString("rules:44", "not json").apply()
        assertEquals(LiveDmRules(), LiveDmRuleStore(prefs).rules(44))
        assertEquals(5L, liveDmBlockRoom("liveDmBlock:5"))
        assertNull(liveDmBlockRoom("liveDmBlock:x"))
        assertNull(liveDmBlockRoom("liveDmBlock:0"))
    }

    @Test fun sendBuildsTheUpstreamForm() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { CHAT_OK }
        f.accounts.scoped(active) { sendLiveMessage(it, 5, "  你好  ") }
        val text = f.calls.last()
        assertEquals("https://api.live.bilibili.com/msg/send?web_location=444.8", text.url.toString())
        val fields = text.chatFields()
        assertEquals("你好", fields["msg"])
        assertEquals("5", fields["roomid"])
        assertEquals("mock-csrf", fields["csrf"])
        assertEquals("mock-csrf", fields["csrf_token"])
        assertEquals("0", fields["reply_mid"])
        assertNull(fields["dm_type"])

        f.accounts.scoped(active) { sendLiveMessage(it, 5, "room_5_cheers", sticker = true) }
        val sticker = f.calls.last().chatFields()
        assertEquals("1", sticker["dm_type"])
        assertEquals("room_5_cheers", sticker["msg"])
        assertEquals("[object Object]", sticker["emoticonOptions"])
        assertNull(sticker["reply_mid"])

        f.accounts.scoped(active) { sendLiveMessage(it, 5, "签名", "0123456789abcdef".repeat(4)) }
        val signed = f.calls.last().url
        assertNotNull(signed.queryParameter("w_rid"))
        assertNotNull(signed.queryParameter("wts"))
        assertEquals("444.8", signed.queryParameter("web_location"))

        f.onCall = { """{"code":0,"message":"k","data":{}}""" }
        assertThrows(AccountFailure::class.java) { f.accounts.scoped(active) { sendLiveMessage(it, 5, "坏词") } }
        f.onCall = { """{"code":10030,"message":"发送频率过快"}""" }
        assertThrows(AccountFailure::class.java) { f.accounts.scoped(active) { sendLiveMessage(it, 5, "快") } }
        val sent = f.calls.size
        assertThrows(IllegalArgumentException::class.java) { f.accounts.scoped(active) { sendLiveMessage(it, 5, "   ") } }
        assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { sendLiveMessage(it, 5, "长".repeat(LIVE_DANMAKU_MAX + 1)) }
        }
        assertEquals(sent, f.calls.size)
    }

    @Test fun shieldWritesUseTheLiveHost() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { CHAT_OK }
        f.accounts.scoped(active) { setLiveSilent(it, LiveSilent.LEVEL, 12) }
        assertEquals("/liveact/user_silent", f.calls.last().url.encodedPath)
        assertEquals(mapOf("type" to "level", "level" to "12", "csrf_token" to "mock-csrf", "csrf" to "mock-csrf"),
            f.calls.last().chatFields())
        f.accounts.scoped(active) { addLiveShieldKeyword(it, " 剧透 ") }
        assertEquals("剧透", f.calls.last().chatFields()["keyword"])
        assertEquals("/xlive/web-ucenter/v1/banned/AddShieldKeyword", f.calls.last().url.encodedPath)
        f.accounts.scoped(active) { removeLiveShieldKeyword(it, "剧透") }
        assertEquals("/xlive/web-ucenter/v1/banned/DelShieldKeyword", f.calls.last().url.encodedPath)
        f.onCall = { """{"code":0,"data":{"uid":77,"uname":"新屏蔽"}}""" }
        assertEquals(LiveShieldUser(77, "新屏蔽"), f.accounts.scoped(active) { shieldLiveUser(it, 77, 5, true) })
        assertEquals("1", f.calls.last().chatFields()["type"])
        f.onCall = { CHAT_OK }
        assertEquals(LiveShieldUser(77, ""), f.accounts.scoped(active) { shieldLiveUser(it, 77, 5, false) })
        assertEquals("0", f.calls.last().chatFields()["type"])
        f.onCall = { CHAT_SHIELD }
        assertEquals(5, f.accounts.scoped(active) { liveShieldInfo(it, 5) }.level)
        assertEquals("5", f.calls.last().url.queryParameter("room_id"))
        assertTrue(f.calls.filter { it.url.encodedPath != "/x/web-interface/nav" }.all { it.url.isHttps && it.url.host == "api.live.bilibili.com" })
        assertThrows(IllegalArgumentException::class.java) { f.accounts.scoped(active) { setLiveSilent(it, LiveSilent.RANK, 2) } }
        assertNull(checkLiveKeyword("  "))
        assertNull(checkLiveKeyword("长".repeat(LIVE_KEYWORD_MAX + 1)))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LiveChatApp::class, qualifiers = "w411dp-h850dp")
class LiveChatEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as LiveChatApp
    private val posts get() = app.portal.calls.filter { it.method == "POST" }

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun tap(text: String) { see(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        val deadline = System.currentTimeMillis() + UI_WAIT
        while (app.accounts.state.value !is Identity.Signed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(app.accounts.state.value is Identity.Signed)
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } } }
    }

    @Test fun danmakuIsSentOnlyAfterConfirmation() {
        var sent = 0
        show { LiveSendBar(5, {}, onSent = { sent++ }) }
        see("发送")
        rule.onNode(hasSetTextAction()).performTextInput("主播好")
        tap("发送")
        see("发送弹幕？")
        tap("取消")
        assertTrue(posts.isEmpty())
        tap("发送")
        tap("确认发送")
        rule.waitForMainCallback { sent == 1 }
        val fields = posts.single().chatFields()
        assertEquals("主播好", fields["msg"])
        assertEquals("5", fields["roomid"])
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("主播好").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun failedSendKeepsTextAndIsNotRetried() {
        app.sendReply = """{"code":10030,"message":"发送频率过快"}"""
        show { LiveSendBar(5, {}) }
        rule.onNode(hasSetTextAction()).performTextInput("再试一次")
        tap("发送")
        tap("确认发送")
        see("请求未完成（10030），请刷新确认结果")
        tap("取消")
        assertEquals(1, posts.size)
        see("再试一次")
    }

    @Test fun emotePanelInsertsTextAndConfirmsStickers() {
        show { LiveSendBar(5, {}) }
        tap("表情")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription("dog").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("dog").performSemanticsAction(SemanticsActions.OnClick)
        see("[dog]")
        assertTrue(posts.isEmpty())
        tap("房间专属")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription("干杯").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("干杯").performSemanticsAction(SemanticsActions.OnClick)
        see("发送表情？")
        assertTrue(posts.isEmpty())
        tap("确认发送")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        val fields = posts.single().chatFields()
        assertEquals("room_5_cheers", fields["msg"])
        assertEquals("1", fields["dm_type"])
        // The sticker does not clear what was typed.
        see("[dog]")
    }

    @Test fun blockPageChangesRulesOnlyAfterConfirmation() {
        show { LiveDmBlockPage("liveDmBlock:5", {}, {}) }
        see("关键词甲")
        see("屏蔽已开启")
        see("5 以下")
        rule.onNode(hasSetTextAction()).performTextInput("剧透")
        tap("添加")
        see("添加关键词屏蔽？")
        tap("取消")
        assertTrue(posts.isEmpty())
        tap("添加")
        tap("确认添加")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        assertEquals("剧透", posts.last().chatFields()["keyword"])
        see("关键词(2)")

        rule.onNodeWithContentDescription("删除 关键词甲").performSemanticsAction(SemanticsActions.OnClick)
        see("确定删除该规则？")
        tap("确认删除")
        rule.waitUntil(UI_WAIT) { posts.size == 2 }
        assertEquals("/xlive/web-ucenter/v1/banned/DelShieldKeyword", posts.last().url.encodedPath)
        see("关键词(1)")
        rule.waitUntil(UI_WAIT) { app.liveDmRules.rules(42).keywords == listOf("剧透") }

        tap("用户(1)")
        see("用户乙")
        rule.onNode(hasSetTextAction()).performTextInput("77")
        tap("添加")
        see("UID 77")
        tap("确认添加")
        see("新屏蔽")
        assertEquals(mapOf("uid" to "77", "roomid" to "5", "type" to "1", "csrf_token" to "mock-csrf", "csrf" to "mock-csrf"),
            posts.last().chatFields())

        tap("非正式会员")
        see("屏蔽非正式会员？")
        tap("确认")
        rule.waitUntil(UI_WAIT) { posts.size == 4 }
        assertEquals(mapOf("type" to "rank", "level" to "1", "csrf_token" to "mock-csrf", "csrf" to "mock-csrf"),
            posts.last().chatFields())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class LiveChatGuestTest {
    @get:Rule val rule = createComposeRule()

    @Test fun signedOutBarAsksToLogIn() {
        val app = RuntimeEnvironment.getApplication() as TestApp
        val opened = mutableListOf<String>()
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { LiveSendBar(5, { opened += it }) } } }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("请先登录").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("扫码登录").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("login"), opened)
        assertTrue(rule.onAllNodesWithText("发送").fetchSemanticsNodes().isEmpty())
    }
}
