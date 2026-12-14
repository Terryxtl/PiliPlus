package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

private const val DC_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
private const val DC_MENTION = """{"code":0,"data":{"groups":[
 {"group_name":"我的关注","group_type":2,"items":[
   {"uid":"7","name":"用户乙","face":"https://i0.hdslb.com/a.jpg","fans":12345},
   {"uid":"0","name":"无效编号"},{"uid":"8","name":""},{"uid":"7","name":"重复"}]},
 {"group_name":"空组","items":[]},
 {"group_name":"其他","items":[{"uid":"9","name":"用户丙","face":"https://evil.example.com/x.jpg","fans":3}]}]}}"""
private const val DC_TOPICS = """{"code":0,"data":{"topic_items":[
 {"id":55,"name":"合成话题","view":12345,"discuss":67},{"id":0,"name":"无效"},{"id":56,"name":" "}],
 "page_info":{"offset":20,"has_more":false}}}"""
private const val DC_CREATED = """{"code":0,"data":{"dyn_id":900000000000000123,"dyn_id_str":"900000000000000123","dyn_type":4}}"""
private const val DC_VOTE = """{"code":0,"data":{"vote_id":321}}"""
private const val DC_RESERVE = """{"code":0,"data":{"sid":654}}"""
private const val DC_FORWARD = """{"id_str":"900000000000000001","type":"DYNAMIC_TYPE_FORWARD",
    "modules":{
      "module_author":{"name":"作者甲","mid":42,"pub_time":"3小时前"},
      "module_dynamic":{"desc":{"text":"raw","rich_text_nodes":[
          {"type":"RICH_TEXT_NODE_TYPE_TEXT","orig_text":"转发理由 ","text":"转发理由 "},
          {"type":"RICH_TEXT_NODE_TYPE_AT","orig_text":"@乙","text":"@乙","rid":"7"},
          {"type":"RICH_TEXT_NODE_TYPE_EMOJI","orig_text":"[doge]","text":"[doge]"},
          {"type":"RICH_TEXT_NODE_TYPE_WEB","orig_text":"https://www.bilibili.com/video/BV17x411w7KC","text":"网页链接"}]},
        "major":null},
      "module_stat":{"forward":{"count":3}}},
    "orig":{"id_str":"800000000000000002","type":"DYNAMIC_TYPE_AV","modules":{
      "module_author":{"name":"UP主","mid":"8"},
      "module_dynamic":{"desc":{"text":"视频简介","rich_text_nodes":[]},"major":{"type":"MAJOR_TYPE_ARCHIVE",
        "archive":{"bvid":"BV17x411w7KC","aid":170001,"title":"合成视频","cover":"http://i0.hdslb.com/c.jpg"}}}}}}"""
private const val DC_PLAIN = """{"id_str":"800000000000000002","type":"DYNAMIC_TYPE_AV","modules":{
      "module_author":{"name":"UP主","mid":"8"},
      "module_dynamic":{"desc":null,"major":{"type":"MAJOR_TYPE_ARCHIVE",
        "archive":{"bvid":"BV17x411w7KC","title":"合成视频","cover":"http://i0.hdslb.com/c.jpg"}}}}}"""

private fun dynCreateFixture(request: Request): String = when (request.url.encodedPath) {
    "/x/web-interface/nav" -> FakePortal.profile
    "/x/polymer/web-dynamic/v1/mention/search" -> DC_MENTION
    "/x/topic/pub/search" -> DC_TOPICS
    "/x/dynamic/feed/create/dyn" -> DC_CREATED
    "/x/vote/create", "/x/vote/update" -> DC_VOTE
    "/x/new-reserve/up/reserve/create", "/x/new-reserve/up/reserve/update" -> DC_RESERVE
    else -> """{"code":-352}"""
}

private fun Request.dcJson(): JSONObject = JSONObject(okio.Buffer().also { body!!.writeTo(it) }.readUtf8())
private fun Request.dcForm(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}
private fun JSONObject.dcParts(): List<DynPart> {
    val list: JSONArray = getJSONObject("dyn_req").getJSONObject("content").getJSONArray("contents")
    return (0 until list.length()).map { list.getJSONObject(it) }
        .map { DynPart(it.getString("raw_text"), it.getInt("type"), it.getString("biz_id")) }
}

class DynCreateApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::dynCreateFixture
    }
    override val accounts get() = portal.accounts
    override val api = Bili { url ->
        when {
            "/nav" in url -> DC_NAV
            "/web-dynamic/v1/detail?" in url -> """{"code":0,"data":{"item":$DC_FORWARD}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

class DynCreateGuestApp : TestApp()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DynamicCreateApiTest {
    @Test fun routesParse() {
        assertEquals(DynCreateRoute.Create(), dynCreateRoute("dynamicCreate"))
        assertEquals(DynCreateRoute.Create(55, null), dynCreateRoute("dynamicCreate:topic:55"))
        assertEquals(DynCreateRoute.Create(55, "名字:带冒号"), dynCreateRoute("dynamicCreate:topic:55:名字:带冒号"))
        assertEquals(DynCreateRoute.Repost("900000000000000001"), dynCreateRoute("dynamicRepost:900000000000000001"))
        assertNull(dynCreateRoute("dynamicCreate:topic:0"))
        assertNull(dynCreateRoute("dynamicRepost:abc"))
        assertNull(dynCreateRoute("dynamicRepost:"))
        assertNull(dynCreateRoute("dynamicCreateX"))
    }

    @Test fun contentsSplitTokens() {
        val tokens = listOf(dynMentionToken("用户乙", "7"), dynEmoteToken("[doge]"), dynVoteToken("午饭吃什么", 321))
        assertEquals(listOf(DynPart("你好", 1), DynPart("@用户乙", 2, "7"), DynPart(" 看", 1), DynPart("[doge]", 9),
            DynPart("我发起了一个投票 ", 1), DynPart("午饭吃什么", 4, "321"), DynPart(" ", 1)),
            dynContents("你好@用户乙 看[doge]我发起了一个投票 午饭吃什么 ", tokens))
        assertTrue(dynContents("", tokens).isEmpty())
        // A token the user broke up is plain text again.
        assertEquals(listOf(DynPart("@用户 乙[dog]", 1)), dynContents("@用户 乙[dog]", tokens))
        // The longer of two overlapping tokens wins.
        assertEquals(listOf(DynPart("@用户乙乙", 2, "8")),
            dynContents("@用户乙乙", listOf(dynMentionToken("用户乙", "7"), dynMentionToken("用户乙乙", "8"))))
    }

    @Test fun publishBodyMatchesUpstream() {
        val body = dynPublishBody(DynPublish(listOf(DynPart("hi", 1)), "标题", DynamicTopic(55, "合成话题"), reply = 1,
            publishAt = 1_700_000_000, reserveId = 654), 42, 1_700_000_000, 1234)
        val request = body.getJSONObject("dyn_req")
        assertEquals(listOf(DynPart("hi", 1)), body.dcParts())
        assertEquals("标题", request.getJSONObject("content").getString("title"))
        val option = request.getJSONObject("option")
        assertEquals(1_700_000_000L, option.getLong("timer_pub_time"))
        assertEquals(1, option.getInt("close_comment"))
        assertFalse(option.has("private_pub") || option.has("up_choose_comment"))
        assertEquals(1, request.getInt("scene"))
        val card = request.getJSONObject("attach_card").getJSONObject("common_card")
        assertEquals(14, card.getInt("type"))
        assertEquals(654L, card.getLong("biz_id"))
        assertEquals("42_1700000000_1234", request.getString("upload_id"))
        assertEquals("create.dynamic.web", request.getJSONObject("meta").getJSONObject("app_meta").getString("from"))
        assertEquals(55L, request.getJSONObject("topic").getLong("id"))
        assertEquals("dyn.web.list", request.getJSONObject("topic").getString("from_source"))
        assertFalse(body.has("web_repost_src"))

        val hidden = dynPublishBody(DynPublish(listOf(DynPart("x", 1)), privatePub = true, reply = 2), 42, 1, 1000)
            .getJSONObject("dyn_req").getJSONObject("option")
        assertEquals(1, hidden.getInt("private_pub"))
        assertEquals(1, hidden.getInt("up_choose_comment"))

        val repost = dynPublishBody(DynPublish(emptyList(), repostId = "900000000000000001"), 42, 1, 1000)
        val repostRequest = repost.getJSONObject("dyn_req")
        assertEquals(listOf(DynPart("", 1)), repost.dcParts())
        assertEquals(4, repostRequest.getInt("scene"))
        assertFalse(repostRequest.has("option") || repostRequest.has("topic"))
        assertTrue(repostRequest.isNull("attach_card"))
        assertEquals("900000000000000001", repost.getJSONObject("web_repost_src").getString("dyn_id_str"))
    }

    @Test fun mentionTopicAndRepostParse() {
        val groups = parseMentionGroups(JSONObject(DC_MENTION).getJSONObject("data"))
        assertEquals(listOf("我的关注", "其他"), groups.map { it.name })
        assertEquals(listOf(DynMentionUser("7", "用户乙", "https://i0.hdslb.com/a.jpg", 12345)), groups[0].users)
        assertEquals("", groups[1].users.single().face)

        val topics = parseTopicSearch(JSONObject(DC_TOPICS).getJSONObject("data"))
        assertEquals(listOf(DynamicTopic(55, "合成话题", "", 12345, 67)), topics.topics)
        assertFalse(topics.more)
        val full = JSONArray((1..20).map { JSONObject().put("id", it).put("name", "t$it") })
        assertTrue(parseTopicSearch(JSONObject().put("topic_items", full)).more)
        assertFalse(parseTopicSearch(JSONObject()).more)

        assertEquals(listOf(DynPart("//", 1), DynPart("@作者甲", 2, "42"), DynPart(":", 1), DynPart("转发理由 ", 1),
            DynPart("@乙", 2, "7"), DynPart("[doge]", 9), DynPart("https://www.bilibili.com/video/BV17x411w7KC", 1)),
            dynRepostChain(JSONObject(DC_FORWARD)))
        assertTrue(dynRepostChain(JSONObject(DC_PLAIN)).isEmpty())

        val urls = mutableListOf<String>()
        val source = Bili { url -> urls += url; """{"code":0,"data":{"item":$DC_PLAIN}}""".toByteArray() }
            .repostSource("800000000000000002")
        assertTrue(urls.single(), "/x/polymer/web-dynamic/v1/detail?" in urls.single() && "id=800000000000000002" in urls.single())
        assertTrue(source.chain.isEmpty())
        assertEquals("合成视频", source.previewText)
        assertEquals("https://i0.hdslb.com/c.jpg", source.previewImage)
        assertThrows(IllegalArgumentException::class.java) { Bili { ByteArray(0) }.repostSource("abc") }
    }

    @Test fun timeLimits() {
        val now = dynAt(System.currentTimeMillis(), 12, 0)
        assertNotNull(dynTimerProblem(now + 5 * 60_000L, now))
        assertNull(dynTimerProblem(now + 10 * 60_000L, now))
        assertNull(dynTimerProblem(dynAddDays(now, 7), now))
        assertNotNull(dynTimerProblem(dynAddDays(now, 9), now))
        assertNotNull(dynDeadlineProblem(now + 4 * 60_000L, now))
        assertNull(dynDeadlineProblem(dynAddDays(now, 30), now))
        assertNotNull(dynDeadlineProblem(dynAddDays(now, 92), now))
        val day = dynDayStart(now)
        assertEquals(20, dynHour(dynAt(day, 20, 5)))
        assertEquals(5, dynMinute(dynAt(day, 20, 5)))
    }

    @Test fun signedCallsUseExpectedRequests() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::dynCreateFixture

        assertEquals(2, f.accounts.scoped(active) { mentionSearch(it, " 乙 ") }.size)
        val mention = f.calls.last()
        assertEquals("GET", mention.method)
        assertEquals("乙", mention.url.queryParameter("keyword"))
        assertEquals("333.1365", mention.url.queryParameter("web_location"))
        f.accounts.scoped(active) { mentionSearch(it, "") }
        assertNull(f.calls.last().url.queryParameter("keyword"))

        f.accounts.scoped(active) { topicSearch(it, "话题", 1) }
        assertEquals("app.bilibili.com", f.calls.last().url.host)
        assertEquals("1", f.calls.last().url.queryParameter("page_num"))
        f.accounts.scoped(active) { topicSearch(it, "话题", 3) }
        assertEquals("40", f.calls.last().url.queryParameter("offset"))
        assertNull(f.calls.last().url.queryParameter("page_num"))

        assertEquals("900000000000000123", f.accounts.scoped(active) { publishDynamic(it, DynPublish(listOf(DynPart("hi", 1)), reply = 0)) })
        val create = f.calls.last()
        assertEquals("POST", create.method)
        assertEquals("/x/dynamic/feed/create/dyn", create.url.encodedPath)
        assertEquals("mock-csrf", create.url.queryParameter("csrf"))
        assertEquals("web", create.url.queryParameter("platform"))
        assertTrue(create.dcJson().getJSONObject("dyn_req").getString("upload_id").startsWith("42_"))

        val now = System.currentTimeMillis()
        val draft = DynVoteDraft("午饭吃什么", "", listOf("面", "饭"), 1, now + 86_400_000L)
        assertEquals(321L, f.accounts.scoped(active) { saveVote(it, draft, now) })
        val vote = f.calls.last()
        assertEquals("/x/vote/create", vote.url.encodedPath)
        assertEquals("mock-csrf", vote.url.queryParameter("csrf"))
        val info = vote.dcJson().getJSONObject("vote_info")
        assertEquals(86_400L, info.getLong("duration"))
        assertEquals(42L, info.getLong("vote_publisher"))
        assertEquals("饭", info.getJSONArray("options").getJSONObject(1).getString("opt_desc"))
        assertFalse(info.has("vote_id"))
        f.accounts.scoped(active) { saveVote(it, draft.copy(id = 321), now) }
        assertEquals("/x/vote/update", f.calls.last().url.encodedPath)
        assertEquals(321L, f.calls.last().dcJson().getJSONObject("vote_info").getLong("vote_id"))

        assertEquals(654L, f.accounts.scoped(active) { saveReserve(it, DynReserveDraft(" 周末直播 ", 1_800_000_000, guard = true)) })
        assertEquals("/x/new-reserve/up/reserve/create", f.calls.last().url.encodedPath)
        assertEquals(mapOf("type" to "2", "sub_type" to "1", "from" to "1", "title" to "周末直播",
            "live_plan_start_time" to "1800000000", "csrf" to "mock-csrf"), f.calls.last().dcForm())
        f.accounts.scoped(active) { saveReserve(it, DynReserveDraft("周末直播", 1_800_000_000, id = 654)) }
        assertEquals("/x/new-reserve/up/reserve/update", f.calls.last().url.encodedPath)
        assertEquals("654", f.calls.last().dcForm()["id"])

        val sent = f.calls.size
        for (bad in listOf<() -> Unit>(
            { f.accounts.scoped(active) { publishDynamic(it, DynPublish(listOf(DynPart("  ", 1)))) } },
            { f.accounts.scoped(active) { publishDynamic(it, DynPublish(emptyList(), repostId = "abc")) } },
            { f.accounts.scoped(active) { publishDynamic(it, DynPublish(listOf(DynPart("x", 1)), privatePub = true, publishAt = 1)) } },
            { f.accounts.scoped(active) { publishDynamic(it, DynPublish(listOf(DynPart("x", 1)), "一".repeat(21))) } },
            { f.accounts.scoped(active) { saveVote(it, draft.copy(options = listOf("只有一个")), now) } },
            { f.accounts.scoped(active) { saveVote(it, draft.copy(endAt = now - 1), now) } },
            { f.accounts.scoped(active) { saveReserve(it, DynReserveDraft("一".repeat(15), 1)) } },
        )) assertThrows(IllegalArgumentException::class.java) { bad() }
        assertEquals(sent, f.calls.size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DynCreateApp::class)
class DynamicCreateEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as DynCreateApp
    private val posts get() = app.portal.calls.filter { it.method == "POST" }

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun tap(text: String) { see(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }
    private fun field(description: String) = rule.onNode(hasSetTextAction() and hasContentDescription(description))

    private fun show(route: String, opened: MutableList<String> = mutableListOf()) {
        val deadline = System.currentTimeMillis() + UI_WAIT
        while (app.accounts.state.value !is Identity.Signed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(app.accounts.state.value is Identity.Signed)
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { DynamicCreatePage(route, { opened += it }, {}) } }
        }
    }

    @Test fun publishOnlyAfterConfirmation() {
        show("dynamicCreate")
        see("说点什么吧")
        field("动态正文").performTextInput("今天天气不错")
        tap("发布")
        see("发布这条动态？")
        assertTrue(posts.isEmpty())
        tap("取消")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("发布这条动态？").fetchSemanticsNodes().isEmpty() }
        assertTrue(posts.isEmpty())
        tap("发布")
        tap("确认发布")
        see("发布成功")
        val request = posts.single()
        assertEquals("/x/dynamic/feed/create/dyn", request.url.encodedPath)
        val body = request.dcJson()
        assertEquals(listOf(DynPart("今天天气不错", 1)), body.dcParts())
        assertEquals(1, body.getJSONObject("dyn_req").getInt("scene"))
        assertEquals(0, body.getJSONObject("dyn_req").getJSONObject("option").length())
    }

    @Test fun mentionAndTopicAreInserted() {
        show("dynamicCreate")
        tap("@用户")
        see("选择要@的人")
        tap("用户乙")
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodes(hasSetTextAction() and hasText("@用户乙", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        field("动态正文").performTextInput("你好")
        tap("# 选择话题")
        see("选择话题")
        tap("# 合成话题")
        see("# 合成话题")
        assertTrue(app.portal.calls.none { it.method == "POST" })
        tap("发布")
        tap("确认发布")
        see("发布成功")
        val body = posts.single().dcJson()
        assertEquals(listOf(DynPart("@用户乙", 2, "7"), DynPart(" 你好", 1)), body.dcParts())
        assertEquals(55L, body.getJSONObject("dyn_req").getJSONObject("topic").getLong("id"))
    }

    @Test fun voteIsCreatedThenSentWithTheDynamic() {
        show("dynamicCreate")
        tap("投票")
        see("文字投票（暂不支持图片投票）")
        val fields = rule.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("午饭吃什么")
        fields[2].performTextInput("面")
        fields[3].performTextInput("饭")
        tap("发起投票")
        see("发起投票？")
        assertTrue(posts.isEmpty())
        tap("确认")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        assertEquals("/x/vote/create", posts.single().url.encodedPath)
        see("编辑投票")
        tap("发布")
        tap("确认发布")
        see("发布成功")
        val parts = posts.last().dcJson().dcParts()
        assertEquals(listOf(DynPart("我发起了一个投票 ", 1), DynPart("午饭吃什么", 4, "321"), DynPart(" ", 1)), parts)
    }

    @Test fun repostSendsChainAfterConfirmation() {
        val opened = mutableListOf<String>()
        show("dynamicRepost:900000000000000001", opened)
        see("@作者甲")
        field("转发附言").performTextInput("附言")
        tap("转发")
        see("转发这条动态？")
        assertTrue(posts.isEmpty())
        tap("确认转发")
        see("转发成功")
        val body = posts.single().dcJson()
        assertEquals("900000000000000001", body.getJSONObject("web_repost_src").getString("dyn_id_str"))
        assertEquals(4, body.getJSONObject("dyn_req").getInt("scene"))
        val parts = body.dcParts()
        assertEquals(DynPart("附言", 1), parts.first())
        assertEquals(DynPart("@作者甲", 2, "42"), parts[2])
        tap("查看动态")
        assertEquals(listOf("dynamic:900000000000000123"), opened)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DynCreateGuestApp::class)
class DynamicCreateGuestTest {
    @get:Rule val rule = createComposeRule()

    @Test fun signedOutAsksToSignIn() {
        val app = RuntimeEnvironment.getApplication() as DynCreateGuestApp
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { DynamicCreatePage("dynamicCreate", {}, {}) } }
        }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("请先登录").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(rule.onAllNodesWithText("发布").fetchSemanticsNodes().isEmpty())
    }
}
