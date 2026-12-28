package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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

private const val GAP_POST_A = """{"id_str":"900000000000000011","type":"DYNAMIC_TYPE_WORD","modules":{
 "module_author":{"mid":42,"name":"作者甲","pub_time":"昨天","is_top":true},
 "module_dynamic":{"desc":{"text":"第一条动态","rich_text_nodes":[]}},
 "module_stat":{"forward":{"count":2},"comment":{"count":3},"like":{"count":5,"status":false}}}}"""

private const val GAP_POST_B = """{"id_str":"900000000000000012","type":"DYNAMIC_TYPE_FORWARD","modules":{
 "module_tag":{"text":"置顶"},"module_author":{"mid":42,"name":"作者甲"},
 "module_dynamic":{"desc":{"text":"转发附言","rich_text_nodes":[]}},
 "module_stat":{"like":{"count":1,"status":true}}},
 "orig":{"id_str":"900000000000000013","type":"DYNAMIC_TYPE_WORD","modules":{"module_author":{"mid":7,"name":"原作者"},
  "module_dynamic":{"desc":{"text":"被转发的原文","rich_text_nodes":[]}}}}}"""

private const val GAP_FEED = """{"has_more":true,"offset":"off-2","items":[$GAP_POST_A,$GAP_POST_B,
 {"id_str":"","modules":{"module_dynamic":{"desc":{"text":"没有编号"}}}},$GAP_POST_A]}"""

internal fun Request.gapJson(): JSONObject = JSONObject(okio.Buffer().also { body!!.writeTo(it) }.readUtf8())

private fun gapFixture(request: Request): String = when (request.url.encodedPath) {
    "/x/web-interface/nav" -> FakePortal.profile
    "/x/dynamic/feed/dyn/thumb", "/x/dynamic/feed/space/set_top", "/x/dynamic/feed/space/rm_top",
    "/x/member/web/sign/update" -> """{"code":0,"data":{}}"""
    "/x/member/web/account" -> """{"code":0,"data":{"mid":42,"uname":"模拟账号","userid":"bili_42","sign":"旧签名",
        "birthday":"2000-01-02","sex":"保密","nick_free":false}}"""
    "/community-hub/small_shop/feed/tab/item" -> GAP_SHOP
    else -> """{"code":-352}"""
}

/** Signed-in app for the L5 gap tests: every account request goes to [portal]. */
class L5GapsApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::gapFixture
    }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DynamicGapsApiTest {
    @Test fun feedKeepsLikesPinsAndDropsBadItems() {
        val page = parseDynamicFeed(JSONObject(GAP_FEED), "")
        assertEquals(listOf("900000000000000011", "900000000000000012"), page.posts.map { it.id })
        assertEquals("off-2", page.next)
        val (a, b) = page.posts
        assertTrue(a.pinned && !a.liked && a.likes == 5L)
        assertTrue(b.pinned && b.liked)
        assertEquals("被转发的原文", b.original?.text)
        assertNull(parseDynamicFeed(JSONObject(GAP_FEED), "off-2").next)
        assertNull(parseDynamicFeed(JSONObject("""{"has_more":false,"offset":"x","items":[]}"""), "").next)
        assertEquals(6L, a.withLike(true).likes)
        assertTrue(a.withLike(true).liked)
        assertSame(a, a.withLike(false))
        assertEquals(0L, b.withLike(false).likes)
    }

    @Test fun likeAndPinSendJsonWithCsrf() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::gapFixture
        f.accounts.scoped(active) { likeDynamic(it, "900000000000000011", true) }
        var request = f.calls.last()
        assertEquals("POST", request.method)
        assertEquals("/x/dynamic/feed/dyn/thumb", request.url.encodedPath)
        assertEquals("mock-csrf", request.url.queryParameter("csrf"))
        var body = request.gapJson()
        assertEquals("900000000000000011", body.getString("dyn_id_str"))
        assertEquals(1, body.getInt("up"))
        f.accounts.scoped(active) { likeDynamic(it, "900000000000000011", false) }
        assertEquals(2, f.calls.last().gapJson().getInt("up"))

        f.accounts.scoped(active) { pinDynamic(it, "900000000000000012", true) }
        request = f.calls.last()
        assertEquals("/x/dynamic/feed/space/set_top", request.url.encodedPath)
        body = request.gapJson()
        assertEquals("900000000000000012", body.getString("dyn_str"))
        f.accounts.scoped(active) { pinDynamic(it, "900000000000000012", false) }
        assertEquals("/x/dynamic/feed/space/rm_top", f.calls.last().url.encodedPath)
        val before = f.calls.size
        assertThrows(IllegalArgumentException::class.java) { f.accounts.scoped(active) { likeDynamic(it, "0", true) } }
        assertEquals(before, f.calls.size)
    }

    @Test fun picturesMakeASceneTwoBody() {
        val pic = DynPicture("https://i0.hdslb.com/bfs/new_dyn/a.jpg", 640, 480, 12.5)
        val body = dynPublishBody(DynPublish(emptyList(), pics = listOf(pic)), 42, 1_700_000_000, 1234)
        val request = body.getJSONObject("dyn_req")
        assertEquals(2, request.getInt("scene"))
        val sent = request.getJSONArray("pics").getJSONObject(0)
        assertEquals("https://i0.hdslb.com/bfs/new_dyn/a.jpg", sent.getString("img_src"))
        assertEquals(640, sent.getInt("img_width"))
        assertEquals(480, sent.getInt("img_height"))
        assertEquals(12.5, sent.getDouble("img_size"), 0.0)
        val text = dynPublishBody(DynPublish(listOf(DynPart("文字", 1))), 42, 1, 1000).getJSONObject("dyn_req")
        assertEquals(1, text.getInt("scene"))
        assertFalse(text.has("pics"))
        val repost = dynPublishBody(DynPublish(emptyList(), repostId = "900000000000000011", pics = listOf(pic)), 42, 1, 1000)
        assertEquals(4, repost.getJSONObject("dyn_req").getInt("scene"))
        assertFalse(repost.getJSONObject("dyn_req").has("pics"))
        val f = FakePortal()
        val active = f.signIn()
        val before = f.calls.size
        assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { publishDynamic(it, DynPublish(emptyList(), pics = List(10) { pic })) }
        }
        assertEquals(before, f.calls.size)
    }

    @Test fun uploadSendsMultipartFieldsOnce() {
        val calls = CopyOnWriteArrayList<Request>()
        var reply = """{"code":0,"data":{"image_url":"http://i0.hdslb.com/bfs/new_dyn/b.png","image_width":10,"image_height":20,"img_size":1.5}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += request
            Response.Builder().request(request).code(200).protocol(Protocol.HTTP_1_1).message("fixture")
                .body(reply.toResponseBody()).build()
        }.build()
        val session = Session(42, "synthetic", "mock-csrf")
        val picture = uploadDynamicPicture(client, session, byteArrayOf(1, 2, 3), "image/png", "vote")
        assertEquals(DynPicture("https://i0.hdslb.com/bfs/new_dyn/b.png", 10, 20, 1.5), picture)
        val request = calls.single()
        assertEquals("https://api.bilibili.com/x/dynamic/feed/draw/upload_bfs", request.url.toString())
        assertTrue(request.header("Cookie")!!.contains("bili_jct=mock-csrf"))
        val parts = (request.body as MultipartBody).parts.associate { part ->
            val name = Regex("name=\"([^\"]+)\"").find(part.headers!!["Content-Disposition"]!!)!!.groupValues[1]
            name to okio.Buffer().also { part.body.writeTo(it) }.readByteArray()
        }
        assertEquals(setOf("file_up", "category", "biz", "csrf"), parts.keys)
        assertArrayEquals(byteArrayOf(1, 2, 3), parts["file_up"])
        assertEquals("daily", String(parts["category"]!!))
        assertEquals("vote", String(parts["biz"]!!))
        assertEquals("mock-csrf", String(parts["csrf"]!!))

        reply = """{"code":-101}"""
        assertThrows(Expired::class.java) { uploadDynamicPicture(client, session, byteArrayOf(1), "image/jpeg") }
        reply = """{"code":0,"data":{}}"""
        assertThrows(IOException::class.java) { uploadDynamicPicture(client, session, byteArrayOf(1), "image/jpeg") }
        assertEquals(3, calls.size)
        assertThrows(IllegalArgumentException::class.java) { uploadDynamicPicture(client, session, ByteArray(0), "image/jpeg") }
        assertThrows(IllegalArgumentException::class.java) { uploadDynamicPicture(client, session, byteArrayOf(1), "image/jpeg", "other") }
        assertEquals(3, calls.size)
    }

    @Test fun imageVoteBodyCarriesOptionPictures() {
        val now = 1_700_000_000_000L
        val draft = DynVoteDraft("吃什么", "", listOf("面", "饭"), 1, now + 86_400_000L,
            images = listOf("https://i0.hdslb.com/a.jpg", "https://i0.hdslb.com/b.jpg"))
        assertTrue(draft.valid && draft.imageVote)
        val info = dynVoteBody(draft, 42, now).getJSONObject("vote_info")
        assertEquals(1, info.getInt("type"))
        assertEquals("https://i0.hdslb.com/b.jpg", info.getJSONArray("options").getJSONObject(1).getString("img_url"))
        val text = dynVoteBody(draft.copy(images = emptyList()), 42, now).getJSONObject("vote_info")
        assertEquals(0, text.getInt("type"))
        assertEquals("", text.getJSONArray("options").getJSONObject(0).getString("img_url"))
        assertFalse(draft.copy(images = listOf("https://i0.hdslb.com/a.jpg")).valid)
        assertFalse(draft.copy(images = listOf("https://i0.hdslb.com/a.jpg", "content://x")).valid)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = L5GapsApp::class)
class DynamicGapsEntryTest {
    // A suspended fetch must deliver its result on the Compose scheduler, not inline on the IO worker.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createComposeRule(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = RuntimeEnvironment.getApplication() as L5GapsApp
    private val posts get() = app.portal.calls.filter { it.method == "POST" }

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun tap(text: String) { see(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }

    private fun active(): Active {
        val deadline = System.currentTimeMillis() + UI_WAIT
        while (app.accounts.state.value !is Identity.Signed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        return (app.accounts.state.value as Identity.Signed).account
    }

    @Test fun feedCardLikesOnlyAfterConfirmationAndShowsTheOriginal() {
        val account = active()
        val opened = mutableListOf<String>()
        val page = parseDynamicFeed(JSONObject(GAP_FEED), "")
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { DynamicFeedList("gaps", "暂无动态", { opened += it }, account) { DynamicFeedPage(page.posts, null) } }
            }
        }
        see("第一条动态")
        see("被转发的原文")
        assertEquals(2, rule.onAllNodesWithText("置顶").fetchSemanticsNodes().size)
        rule.onAllNodes(hasContentDescription("点赞"))[0].performSemanticsAction(SemanticsActions.OnClick)
        see("点赞这条动态？")
        assertTrue(posts.isEmpty())
        tap("取消")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("点赞这条动态？").fetchSemanticsNodes().isEmpty() }
        assertTrue(posts.isEmpty())
        rule.onAllNodes(hasContentDescription("点赞"))[0].performSemanticsAction(SemanticsActions.OnClick)
        tap("确定")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        val request = posts.single()
        assertEquals("/x/dynamic/feed/dyn/thumb", request.url.encodedPath)
        assertEquals(1, request.gapJson().getInt("up"))
        see("6")
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasContentDescription("取消点赞")).fetchSemanticsNodes().size == 2 }

        rule.onAllNodes(hasContentDescription("转发"))[0].performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("dynamicRepost:900000000000000011", opened.last())
    }
}
