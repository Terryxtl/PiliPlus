package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

private const val SOCIAL_ID = "900000000000000031"
private const val POST = """{"id_str":"$SOCIAL_ID","type":"DYNAMIC_TYPE_WORD","basic":{"comment_type":17,"comment_id_str":"$SOCIAL_ID"},
    "modules":{"module_author":{"name":"发起人","mid":42},"module_stat":{"comment":{"count":1}},
    "module_dynamic":{"desc":{"text":"周末去哪儿"},"additional":{"vote":{"vote_id":"65","title":"去哪里"}}}}}"""
private const val POLL = """{"vote_id":65,"end_time":4102444800,"choice_cnt":1,"join_num":3,"title":"目的地",
    "options":[{"opt_idx":3,"opt_desc":"公园","cnt":2},{"opt_idx":8,"opt_desc":"图书馆","cnt":1}]}"""
private const val ROOT = """{"rpid":71,"rcount":1,"member":{"uname":"读者","mid":"99"},"content":{"message":"hello"}}"""
private const val CHILD = """{"rpid":72,"root":71,"parent":71,"member":{"uname":"发起人","mid":"42"},"content":{"message":"楼中楼内容"}}"""
private const val NAV = """{"code":0,"data":{"mid":42,"isLogin":true,"uname":"发起人","wbi_img":{
    "img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""

private fun Request.socialForm(): Map<String, String> = (body as FormBody).run {
    (0 until size).associate { name(it) to value(it) }
}

// TranslateReplyResp.translated_replies[71].translated_content.message = "你好"
private fun translationFrame() = Buffer().writeByte(0).writeInt(17)
    .write(byteArrayOf(10,15,8,71,18,11,138.toByte(),1,8,10,6)).writeUtf8("你好")

private fun socialResponse(request: Request): String = when (request.url.encodedPath) {
    "/x/web-interface/nav" -> NAV
    "/x/polymer/web-dynamic/v1/feed/all" -> """{"code":0,"data":{"items":[$POST]}}"""
    "/x/polymer/web-dynamic/v1/detail" -> """{"code":0,"data":{"item":$POST}}"""
    POLL_INFO -> """{"code":0,"data":{"vote_info":$POLL,"my_votes":[]}}"""
    "/x/vote/do_vote" -> """{"code":0,"data":{"vote_info":$POLL,"my_votes":[8]}}"""
    "/x/v2/reply/main" -> """{"code":0,"data":{"upper":{"mid":42},"replies":[$ROOT],"cursor":{"all_count":2,"is_end":true}}}"""
    "/x/v2/reply/reply" -> """{"code":0,"data":{"root":$ROOT,"replies":[$CHILD],"page":{"count":1}}}"""
    EMOTE_PANEL -> """{"code":0,"data":{"packages":[]}}"""
    "/x/polymer/web-dynamic/v1/mention/search" -> """{"code":0,"data":{"groups":[{"items":[{"name":"读者甲","uid":"99"}]}]}}"""
    REPLY_ADD -> """{"code":0,"data":{"reply":{"rpid":89,"oid":$SOCIAL_ID,"type":17,"content":{"message":"已收到提及"}}}}"""
    "/x/dynamic/feed/dyn/private_pub_setting", "/x/dynamic/feed/operate/remove", "/x/dynamic/feed/edit/dyn",
    "/x/dynamic/feed/dynamic_report/add", "/x/v2/reply/top", "/x/v2/reply/report", "/x/v2/reply/del" ->
        """{"code":0,"data":{}}"""
    else -> """{"code":-352}"""
}

class SocialApp : TestApp() {
    @Volatile var refuse = ""
    @Volatile var otherAuthor = false
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { request ->
            if (request.url.encodedPath == refuse) """{"code":-352}"""
            else if (otherAuthor && "/web-dynamic/" in request.url.encodedPath)
                socialResponse(request).replace("\"mid\":42", "\"mid\":99")
            else socialResponse(request)
        }
    }
    override val accounts get() = portal.accounts
    val mediaRequests = CopyOnWriteArrayList<Request>()
    override val mediaClient = OkHttpClient.Builder().addInterceptor {
        val req = it.request()
        mediaRequests += req
        val body = when (req.url.encodedPath) {
            "/x/dynamic/feed/draw/upload_bfs" ->
                """{"code":0,"data":{"image_url":"https://i.invalid/selected.png","image_height":2,"image_width":2}}""".toResponseBody()
            "/bilibili.main.community.reply.v1.Reply/TranslateReply" -> translationFrame().readByteArray().toResponseBody()
            else -> error("Unexpected media request")
        }
        Response.Builder().request(req).code(200).protocol(Protocol.HTTP_2).message("fixture")
            .header("grpc-status", "0").body(body).build()
    }.build()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SocialActionsTest {
    private val portal = FakePortal()
    private val me = portal.signIn().also { portal.onCall = ::socialResponse }
    private val post = parseDynamic(JSONObject(POST))
    private val posts get() = portal.calls.filter { it.method == "POST" }

    @Test fun pollHonorsServerIndicesExpiryAndPreviousVotes() {
        val poll = parsePoll(JSONObject().put("vote_info", JSONObject(POLL)), 65)
        assertEquals(65L, post.voteId)
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(me) { castVote(it, post.id, poll, setOf(0), false) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(me) { castVote(it, post.id, poll, setOf(3, 8), false) }
        }
        assertThrows(AccountFailure::class.java) {
            portal.accounts.scoped(me) { castVote(it, post.id, poll, setOf(8), false, poll.deadline) }
        }
        val result = portal.accounts.scoped(me) { castVote(it, post.id, poll, setOf(8), true) }
        assertEquals(setOf(8), result.voted)
        assertThrows(AccountFailure::class.java) {
            portal.accounts.scoped(me) { castVote(it, post.id, result, setOf(3), true) }
        }
        val request = posts.single()
        assertEquals("mock-csrf", request.url.queryParameter("csrf"))
        val body = request.gapJson()
        assertEquals(8, body.getJSONArray("votes").getInt(0))
        assertEquals(42L, body.getLong("voter_uid"))
        assertEquals(post.id.toLong(), body.getLong("dynamic_id"))
        assertEquals(1, body.getInt("status"))
        assertEquals("mock-csrf", body.getString("csrf_token"))
    }

    @Test fun ownerBoundariesAndDistinctReportCodes() {
        val other = post.copy(author = post.author.copy(mid = "99"))
        assertThrows(IllegalArgumentException::class.java) { portal.accounts.scoped(me) { removePost(it, other) } }
        assertThrows(IllegalArgumentException::class.java) { portal.accounts.scoped(me) { setPostPrivacy(it, other, true) } }
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(me) { reportPost(it, other, SocialReport(0, "")) }
        }
        assertTrue(posts.isEmpty())
        portal.accounts.scoped(me) {
            reportPost(it, other, SocialReport(4, ""))
            setPostPrivacy(it, post, false)
            removePost(it, post)
            manageReply(it, 123, 12, JSONObject(ROOT).reply(), ReplyOperation.REPORT, SocialReport(1, "广告", true))
        }
        assertEquals(4, posts.size)
        assertEquals("99", posts[0].socialForm()["accused_uid"])
        assertEquals("4", posts[0].socialForm()["reason_type"])
        assertEquals("public_pub", posts[1].gapJson().getString("action"))
        assertEquals(post.id, posts[2].gapJson().getString("dyn_id_str"))
        assertEquals("12", posts[3].socialForm()["type"])
        assertEquals("true", posts[3].socialForm()["add_blacklist"])
        assertEquals("1", posts[3].socialForm()["reason"])
        assertFalse(SocialReport(22, " ").valid(true))
    }

    @Test fun imageAndMentionsUseSingleReplyForm() {
        val mentions = replyMentions("@用户甲 @用户乙改 @手写", listOf(DynMentionUser("7","用户甲"), DynMentionUser("9","用户乙")))
        assertEquals(mapOf("用户甲" to 7L), mentions)
        val extras = ReplyExtras(mentions, listOf(DynPicture("https://i.invalid/a", 32, 48, 2.5)), true)
        portal.accounts.scoped(me) { addReply(it, 123, 1, "@用户甲", null, extras) }
        val form = posts.single().socialForm()
        assertEquals("1", form["sync_to_dynamic"])
        assertEquals(7L, JSONObject(form.getValue("at_name_to_mid")).getLong("用户甲"))
        val pic = JSONArray(form.getValue("pictures")).getJSONObject(0)
        assertEquals(32, pic.getInt("img_width"))
        assertEquals("https://i.invalid/a", pic.getString("img_src"))
        assertThrows(IllegalArgumentException::class.java) {
            replyForm(123, 1, "回复", JSONObject(ROOT).reply().asTarget(), extras)
        }
    }

    @Test fun historyCarriesRootAndSecondaryIds() {
        val saved = savedReplyFrom(JSONObject(CHILD).put("type", 17).put("oid", SOCIAL_ID))!!
        assertEquals("dynamic:$SOCIAL_ID?root=71&reply=72", saved.location)
        assertEquals("article:123?root=71&reply=71", SavedReply(71, 123, 12, "原文", 1).location)
    }

    @Test fun translationRejectsWrongIdsAndTruncation() {
        assertEquals("你好", translatedReply(translationFrame(), 71))
        assertThrows(AccountFailure::class.java) { translatedReply(translationFrame(), 72) }
        assertThrows(AccountFailure::class.java) { translatedReply(Buffer().writeByte(0).writeInt(10), 71) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SocialApp::class, qualifiers = "w411dp-h850dp")
class SocialEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as SocialApp
    private val writes get() = app.portal.calls.filter { it.method == "POST" }
    private fun see(text: String): SemanticsNodeInteraction {
        try {
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Missing $text " + rule.onAllNodes(isRoot()).printToString(), e)
        }
        return rule.onNodeWithText(text).assertIsDisplayed()
    }
    private fun detail() {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        rule.onNodeWithText("动态").assertIsDisplayed().performClick()
        see("周末去哪儿")
        // The merged card's center is its poll button. Tap the visible text itself.
        rule.onNodeWithText("周末去哪儿", useUnmergedTree = true).assertIsDisplayed().performClick()
        see("正文")
        see("周末去哪儿")
    }
    private fun comments() {
        detail()
        see("评论 1").performClick()
        see("hello")
    }
    private fun more() = rule.onNodeWithContentDescription("更多").performClick()
    private fun action(id: Int = 71) = rule.onNodeWithContentDescription("评论操作 $id").performClick()

    @Test fun voteFromTimelineDetailWithRefusalThenSuccess() {
        detail()
        see("查看投票 · 去哪里").performClick()
        see("公园").performClick()
        see("图书馆").performClick()
        see("投票").performClick()
        assertTrue(writes.isEmpty())
        app.refuse = "/x/vote/do_vote"
        see("确认投票").performClick()
        see("服务要求额外验证，请在官方客户端处理后重试，请刷新确认结果")
        assertEquals(1, writes.size)
        see("取消").performClick()
        app.refuse = ""
        see("投票").performClick()
        see("确认投票").performClick()
        see("已投票")
        assertEquals(2, writes.size)
        assertEquals("[8]", writes.last().gapJson().getJSONArray("votes").toString())
    }

    @Test fun editUsesSignedUpdateWithoutCreatingAnotherPost() {
        detail()
        more()
        see("编辑动态").performClick()
        see("保存修改")
        rule.onNodeWithContentDescription("动态正文").assertTextContains("周末去哪儿").performTextReplacement("新的正文")
        see("保存修改").performClick()
        assertTrue(writes.isEmpty())
        see("确认修改").performClick()
        see("修改成功")
        val request = writes.single()
        assertEquals("/x/dynamic/feed/edit/dyn", request.url.encodedPath)
        assertEquals(listOf("mock-csrf"), request.url.queryParameterValues("csrf"))
        assertNotNull(request.url.queryParameter("w_rid"))
        val json = request.gapJson()
        assertEquals(SOCIAL_ID, json.getString("dyn_id_str"))
        val draft = json.getJSONObject("dyn_req")
        assertEquals(request.url.queryParameter("w_dyn_req.upload_id"), draft.getString("upload_id"))
        val contents = draft.getJSONObject("content").getJSONArray("contents")
        assertEquals("新的正文", contents.getJSONObject(0).getString("raw_text"))
        assertEquals(4, contents.getJSONObject(1).getInt("type"))
        assertEquals("65", contents.getJSONObject(1).getString("biz_id"))
    }

    @Test fun reportPostDoesNotOfferOwnerControls() {
        app.otherAuthor = true
        detail()
        more()
        see("举报动态")
        rule.onNodeWithText("删除动态").assertDoesNotExist()
        rule.onNodeWithText("编辑动态").assertDoesNotExist()
        see("举报动态").performClick()
        see("垃圾广告").performClick()
        see("提交举报").performClick()
        assertTrue(writes.isEmpty())
        see("确认举报").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        val request = writes.single()
        assertEquals("/x/dynamic/feed/dynamic_report/add", request.url.encodedPath)
        assertEquals("99", request.socialForm()["accused_uid"])
        assertEquals("4", request.socialForm()["reason_type"])
    }

    @Test fun privacyAndDeleteRequireConfirmation() {
        detail()
        more()
        see("可见范围").performClick()
        assertTrue(writes.isEmpty())
        see("仅自己可见").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        see("仅自己可见")
        more()
        see("删除动态").performClick()
        see("取消").performClick()
        assertEquals(1, writes.size)
        assertEquals("private_pub", writes.single().gapJson().getString("action"))
        more()
        see("删除动态").performClick()
        see("确认删除").performClick()
        see("发动态")
        assertEquals("/x/dynamic/feed/operate/remove", writes.last().url.encodedPath)
    }

    @Test fun pinTranslateLocateDeleteAndReportFromCommentList() {
        comments()
        action()
        see("置顶评论").performClick()
        assertTrue(writes.isEmpty())
        see("确定").performClick()
        see("置顶")
        assertEquals("1", writes.single().socialForm()["action"])
        action()
        see("取消置顶").performClick()
        see("确定").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("置顶").fetchSemanticsNodes().isEmpty() }
        assertEquals("0", writes.last().socialForm()["action"])
        action()
        see("翻译").performClick()
        see("你好")
        action()
        see("原文").performClick()
        see("hello")
        assertNull(app.mediaRequests.single().header("Cookie"))
        see("共 1 条回复 ›").performClick()
        see("楼中楼内容")
        action(72)
        see("定位主评论").performClick()
        see("已定位主评论")
        see("共 1 条回复 ›").performClick()
        see("楼中楼内容")
        action(72)
        see("删除评论").performClick()
        see("确定").performClick()
        see("暂无回复")
        assertEquals("72", writes.last().socialForm()["rpid"])
        rule.onNodeWithContentDescription("返回评论列表").performClick()
        action()
        see("举报评论").performClick()
        see("违法违规").performClick()
        see("提交举报").performClick()
        see("确认举报").performClick()
        see("暂无评论")
        assertEquals("9", writes.last().socialForm()["reason"])
        assertEquals("17", writes.last().socialForm()["type"])
    }

    @Test fun selectedPhotoOnlyUploadsAfterConfirmation() {
        comments()
        rule.onNodeWithContentDescription("表情").performClick()
        see("图片").performClick()
        val file = app.cacheDir.resolve("synthetic-test.png")
        file.outputStream().use {
            android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        rule.runOnIdle {
            val activity = rule.activity
            val request = org.robolectric.Shadows.shadowOf(activity).nextStartedActivityForResult
            val result = android.content.Intent().setData(android.net.Uri.fromFile(file))
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, android.app.Activity.RESULT_OK, result))
        }
        rule.onNodeWithContentDescription("移除图片1").assertIsDisplayed()
        rule.onNodeWithContentDescription("收起表情").performClick()
        see("发送").performClick()
        assertTrue(app.mediaRequests.isEmpty())
        assertTrue(writes.isEmpty())
        rule.onNode(hasText("发送") and hasAnyAncestor(isDialog())).performClick()
        see("已收到提及")
        val upload = app.mediaRequests.single()
        assertEquals("/x/dynamic/feed/draw/upload_bfs", upload.url.encodedPath)
        assertTrue(upload.body is MultipartBody)
        val picture = JSONArray(writes.single().socialForm().getValue("pictures")).getJSONObject(0)
        assertEquals("https://i.invalid/selected.png", picture.getString("img_src"))
    }

    @Test fun mentionAndSyncRemainInDraftUntilConfirmed() {
        comments()
        rule.onNodeWithContentDescription("表情").performClick()
        see("@用户").performClick()
        see("读者甲").performClick()
        see("转到动态").performClick()
        rule.onNodeWithContentDescription("收起表情").performClick()
        see("将同步到动态")
        see("发送").performClick()
        see("取消").performClick()
        assertTrue(writes.isEmpty())
        see("发送").performClick()
        rule.onNode(hasText("发送") and hasAnyAncestor(isDialog())).performClick()
        see("已收到提及")
        val form = writes.single().socialForm()
        assertEquals("@读者甲", form["message"])
        assertEquals("1", form["sync_to_dynamic"])
        assertEquals(99L, JSONObject(form.getValue("at_name_to_mid")).getLong("读者甲"))
    }
}
