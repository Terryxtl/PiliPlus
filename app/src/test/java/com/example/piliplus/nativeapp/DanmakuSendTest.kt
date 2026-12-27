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
import java.util.concurrent.CopyOnWriteArrayList

private const val DM_BV = "BV1xx411c7mD"
private const val DM_OK = """{"code":0,"message":"0","data":{"action":"","dm_content":"测试弹幕","dmid":34567,"dmid_str":"34567","visible":true}}"""
private const val DM_TOO_FAST = """{"code":36703,"message":"发送频率过快"}"""

private fun Request.dmFields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

class DanmakuSendApp : TestApp() {
    @Volatile var reply = DM_OK
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { request ->
            when {
                request.url.encodedPath == "/x/web-interface/nav" -> FakePortal.profile
                request.method == "POST" && request.url.encodedPath == "/x/v2/dm/post" -> reply
                else -> """{"code":-352}"""
            }
        }
    }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DanmakuSendApiTest {
    private val draft = DanmakuDraft("测试弹幕", 5, 18, 0xFE0302, 65_000)

    @Test fun sendPostsOriginalFormAndParsesId() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { DM_OK }
        val posted = f.accounts.scoped(active) { sendDanmaku(it, 77, DM_BV, draft, rnd = 123) }
        assertEquals(DanmakuPosted(34567, true, ""), posted)
        val call = f.calls.last()
        assertEquals("POST", call.method)
        assertEquals("https://api.bilibili.com/x/v2/dm/post", call.url.toString())
        assertEquals(mapOf("type" to "1", "oid" to "77", "msg" to "测试弹幕", "mode" to "5", "bvid" to DM_BV,
            "progress" to "65000", "color" to 0xFE0302.toString(), "fontsize" to "18", "rnd" to "123",
            "csrf" to "mock-csrf"), call.dmFields())
    }

    @Test fun invalidDraftsAreRejectedBeforeAnyRequest() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { DM_OK }
        val before = f.calls.size
        for (bad in listOf(
            Triple(77L, DM_BV, draft.copy(message = "   ")),
            Triple(77L, DM_BV, draft.copy(message = "一".repeat(101))),
            Triple(77L, DM_BV, draft.copy(message = "两\n行")),
            Triple(77L, DM_BV, draft.copy(mode = 2)),
            Triple(77L, DM_BV, draft.copy(fontSize = 20)),
            Triple(77L, DM_BV, draft.copy(color = 0x1000000)),
            Triple(77L, DM_BV, draft.copy(progressMs = -1)),
            Triple(0L, DM_BV, draft),
            Triple(77L, "av170001", draft),
        )) assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { sendDanmaku(it, bad.first, bad.second, bad.third) }
        }
        assertEquals(before, f.calls.size)
        assertTrue(draft.copy(message = "一".repeat(100)).valid())
    }

    @Test fun serverRejectionMapsToReadableReason() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { DM_TOO_FAST }
        val error = assertThrows(AccountFailure::class.java) {
            f.accounts.scoped(active) { sendDanmaku(it, 77, DM_BV, draft) }
        }
        assertEquals("发送频率过快，请稍后再试（36703）", danmakuSendError(error))
        assertEquals("请求未完成（99999）", danmakuSendError(AccountFailure("请求未完成（99999）")))
        assertEquals("登录状态已失效，请重新登录", danmakuSendError(Expired()))
    }

    @Test fun responsesParseDefensively() {
        assertEquals(DanmakuPosted(88, false, "x"),
            parseDanmakuPost(JSONObject("""{"dmid_str":"88","visible":false,"action":"x"}""")))
        assertEquals(DanmakuPosted(0, true, ""), parseDanmakuPost(JSONObject("""{"dmid":"bad","dmid_str":null}""")))
        assertEquals(DanmakuPosted(0, true, ""), parseDanmakuPost(JSONObject()))
    }

    @Test fun inputAndStyleHelpers() {
        assertEquals("一 二", cleanDanmakuInput("一\r\n二"))
        val emoji = "😀"
        val long = emoji.repeat(120)
        assertEquals(DANMAKU_LIMIT, danmakuLength(cleanDanmakuInput(long)))
        assertEquals(emoji.repeat(DANMAKU_LIMIT), cleanDanmakuInput(long))
        assertEquals(0xFE0302, parseDanmakuColor("#fe0302"))
        assertEquals(0x00CD00, parseDanmakuColor("00CD00"))
        assertNull(parseDanmakuColor("#12345"))
        assertNull(parseDanmakuColor("#GG0000"))
        assertEquals("#00CD00", danmakuColorLabel(0x00CD00))
        assertEquals("1:05", danmakuTime(65_400))
        assertEquals("0:00", danmakuTime(-5))
        assertEquals(listOf(1 to "滚动", 5 to "顶部", 4 to "底部"), DANMAKU_MODES)
        assertEquals(0xFFFFFF, DANMAKU_COLORS.first())
    }

    @Test fun sentBulletsMergeInTimeOrder() {
        val loaded = listOf(Bullet(1000, 1, -1, "a"), Bullet(3000, 1, -1, "c"))
        assertSame(loaded, mergeSent(loaded, emptyList()))
        val merged = mergeSent(loaded, listOf(Bullet(2000, 5, -1, "我的"), Bullet(3000, 1, -1, "d")))
        assertEquals(listOf("a", "我的", "c", "d"), merged.map { it.message })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DanmakuSendApp::class)
class DanmakuSendEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as DanmakuSendApp
    private val posts get() = app.portal.calls.filter { it.method == "POST" }
    private val sent = CopyOnWriteArrayList<Bullet>()
    private var paused = 0
    private var resumed = 0

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) {
            throw AssertionError("Missing $text " + rule.onAllNodes(isRoot()).fetchSemanticsNodes().size + " roots", e)
        }
    }
    private fun tap(text: String) { see(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }

    private fun show() {
        // Session restore runs on the app's IO scope; wait for it before composing.
        val deadline = System.currentTimeMillis() + UI_WAIT
        while (app.accounts.state.value !is Identity.Signed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(app.accounts.state.value is Identity.Signed)
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme {
                    DanmakuSendEntry(77, DM_BV, position = { 65_000L }, pause = { paused++; true },
                        resume = { resumed++ }, sent = { sent += it })
                }
            }
        }
    }

    private fun typeMessage() {
        tap("发弹幕")
        see("将在 1:05 处出现")
        rule.onNode(hasSetTextAction()).performTextInput("测试弹幕")
        see("4/100")
    }

    @Test fun sendsOnlyAfterConfirmationAndShowsLocally() {
        show()
        typeMessage()
        assertEquals(1, paused)
        tap("顶部")
        rule.onNodeWithContentDescription("颜色 #FE0302").performSemanticsAction(SemanticsActions.OnClick)
        tap("小")
        tap("发送")
        see("发送这条弹幕？")
        see("「测试弹幕」\n1:05 · 顶部 · 小 · #FE0302")
        assertTrue(posts.isEmpty())
        tap("取消")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("发送这条弹幕？").fetchSemanticsNodes().isEmpty() }
        assertTrue(posts.isEmpty())
        tap("发送")
        tap("确认发送")
        rule.waitForMainCallback { sent.isNotEmpty() }
        val fields = posts.single().dmFields()
        assertEquals("/x/v2/dm/post", posts.single().url.encodedPath)
        assertEquals("测试弹幕", fields["msg"])
        assertEquals("5", fields["mode"])
        assertEquals("18", fields["fontsize"])
        assertEquals(0xFE0302.toString(), fields["color"])
        assertEquals("65000", fields["progress"])
        assertEquals("77", fields["oid"])
        assertEquals(Bullet(65_000, 5, 0xFE0302 or (0xff shl 24), "测试弹幕"), sent.single())
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("将在 1:05 处出现").fetchSemanticsNodes().isEmpty() }
        assertEquals(1, resumed)
    }

    @Test fun failureShowsReasonKeepsTextAndDoesNotRetry() {
        app.reply = DM_TOO_FAST
        show()
        typeMessage()
        tap("发送")
        tap("确认发送")
        see("发送频率过快，请稍后再试（36703），请刷新确认结果")
        assertEquals(1, posts.size)
        tap("取消")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("发送这条弹幕？").fetchSemanticsNodes().isEmpty() }
        see("4/100")
        assertTrue(sent.isEmpty())
        assertEquals(1, posts.size)
        tap("关闭")
        rule.waitUntil(UI_WAIT) { resumed == 1 }
        // The draft survives closing and reopening the panel.
        tap("发弹幕")
        see("4/100")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class DanmakuSendGuestTest {
    @get:Rule val rule = createComposeRule()

    @Test fun signedOutButtonExplainsLogin() {
        val app = RuntimeEnvironment.getApplication() as TestApp
        var paused = 0
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { DanmakuSendEntry(77, DM_BV, { 0L }, { paused++; true }, {}, {}) }
            }
        }
        rule.onNodeWithText("发弹幕").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("请先登录").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, paused)
        assertTrue(rule.onAllNodesWithText("输入弹幕内容").fetchSemanticsNodes().isEmpty())
    }
}
