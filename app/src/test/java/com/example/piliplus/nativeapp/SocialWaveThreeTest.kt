package com.example.piliplus.nativeapp

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.FormBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val GOODS = """{"type":"ADDITIONAL_TYPE_GOODS","goods":{"items":[
    {"name":"合成商品甲","price":"￥8","jump_desc":"去看看","jump_url":"//www.bilibili.com/read/cv7"},
    {"name":"合成商品乙","jump_desc":"不可用","jump_url":"https://bad.example/a"}]}}"""
private const val EVENT = """{"type":"ADDITIONAL_TYPE_COMMON","common":{"title":"创作活动","desc1":"参与创作",
    "desc2":"合成赛季","jump_url":"//www.bilibili.com/read/cv8",
    "button":{"jump_style":{"text":"查看规则"},"jump_url":"//www.bilibili.com/read/cv7"}}}"""
private const val ARTICLE_BODY = """{"id":7,"title":"图文规则","opus":{"content":{"paragraphs":[
    {"para_type":4,"blockquote":{"children":[{"text":{"nodes":[{"word":{"words":"活动引文"}}]}}]}},
    {"para_type":5,"list":{"children":[{"children":[{"text":{"nodes":[{"word":{"words":"规则一"}}]}}]}]}},
    {"para_type":1,"align":1,"text":{"nodes":[{"word":{"words":"公式 ","style":{"bold":true}}},
        {"formula":{"latex_content":"\\frac{1}{\\sqrt{x}}"}}]}},
    {"para_type":6,"link_card":{"card":{"type":"LINK_CARD_TYPE_VOTE","vote":{"vote_id":65,"desc":"读者投票"}}}},
    {"para_type":6,"link_card":{"card":{"type":"LINK_CARD_TYPE_EVA3_OPUS","eva3_opus":{"info":{
        "title":"查看原动态","jump_url":"//www.bilibili.com/opus/910"}}}}}
]}}}"""
private fun socialPost(card: String) = """{"id_str":"910","type":"DYNAMIC_TYPE_WORD",
    "basic":{"comment_type":17,"comment_id_str":"910"},"modules":{"module_author":{"name":"编辑","mid":"42"},
    "module_stat":{"comment":{"count":3}},"module_dynamic":{"desc":{"text":"合成活动正文"},"additional":$card}}}"""

class SocialCardsApp : SocialApp() {
    @Volatile var card = EVENT
    @Volatile var lazyPictures = false
    private val previous = portal.onCall
    init {
        portal.onCall = { request ->
            val post = if (lazyPictures) socialPost(card).replace("\"text\":\"合成活动正文\"",
                """ "rich_text_nodes":[{"type":"RICH_TEXT_NODE_TYPE_TEXT","text":"合成活动正文"},
                    {"type":"RICH_TEXT_NODE_TYPE_VIEW_PICTURE","rid":"930","text":"查看附图"}] """)
                else socialPost(card)
            when (request.url.encodedPath) {
                DYNAMIC_PICTURES -> """{"code":0,"data":[{"src":"https://not-bilibili.example/1.png"}]}"""
                "/x/polymer/web-dynamic/v1/feed/all" -> """{"code":0,"data":{"items":[$post]}}"""
                "/x/polymer/web-dynamic/v1/detail" -> """{"code":0,"data":{"item":$post}}"""
                "/x/v2/reply/main" -> """{"code":0,"data":{"upper":{"mid":42},"cursor":{"is_end":true},"replies":[
                    {"rpid":71,"rcount":3,"member":{"mid":99,"uname":"甲"},"content":{"message":"合成评论甲"}},
                    {"rpid":72,"member":{"mid":99,"uname":"甲"},"content":{"message":"同一作者"}},
                    {"rpid":73,"member":{"mid":42,"uname":"编辑"},"content":{"message":"自己的评论"}}]}}"""
                "/x/v2/reply/reply" -> """{"code":0,"data":{"root":{"rpid":71,"member":{"mid":99},"content":{"message":"合成评论甲"}},
                    "page":{"count":3},"replies":[
                    {"rpid":80,"parent":71,"root":71,"member":{"mid":50},"content":{"message":"过滤目标"}},
                    {"rpid":81,"parent":80,"root":71,"member":{"mid":51},"content":{"message":"子回复"}},
                    {"rpid":82,"parent":81,"root":71,"member":{"mid":52},"content":{"message":"孙回复"}}]}}"""
                else -> previous(request)
            }
        }
    }
    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/article/view?" in url && android.net.Uri.parse(url).getQueryParameter("id") == "7" -> """{"code":0,"data":$ARTICLE_BODY}"""
            "/article/view?" in url -> """{"code":0,"data":{"id":8,"title":"活动介绍","content":"<p>活动详情页</p>"}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/reply/main?" in url -> """{"code":0,"data":{"cursor":{"is_end":true},"replies":[
                {"rpid":1,"content":{"message":" 视频简介内容 "}},{"rpid":2,"content":{"message":"视频简介内容不同"}}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SocialCardsApp::class, qualifiers = "w411dp-h950dp")
class SocialWaveThreeTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(
        effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = rule.activity.application as SocialCardsApp
    private val writes get() = app.portal.calls.filter { it.method == "POST" }
    private fun see(label: String): SemanticsNodeInteraction {
        try {
            rule.waitForMainCallback { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            val roots = rule.onAllNodes(isRoot())
            val screen = roots.fetchSemanticsNodes().indices.joinToString { roots[it].printToString() }
            throw AssertionError(label + "\n" + screen + "\n" + app.portal.calls.map { it.url.encodedPath }, e)
        }
        return rule.onNodeWithText(label)
    }
    private fun detail(card: String = EVENT) {
        app.card = card
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        see("动态").performClick()
        see("合成活动正文")
        rule.onNodeWithText("合成活动正文", useUnmergedTree = true).performClick()
        see("正文")
        see("合成活动正文")
    }
    private fun comments() {
        detail()
        see("评论 3").performClick()
        see("合成评论甲")
    }
    private fun action(id: Int) = rule.onNodeWithContentDescription("评论操作 $id").performClick()

    @Test fun eventButtonOpensArticleWithNestedBlocksAndReadOnlyPoll() {
        detail()
        see("参与创作\n合成赛季")
        see("查看规则").performClick()
        see("图文规则")
        see("活动引文")
        see("• 规则一")
        see("公式 1/√x")
        see("查看投票 · 读者投票").performClick()
        see("目的地")
        see("仅展示投票结果，缺少关联动态")
        see("关闭").performClick()
        see("查看原动态").performClick()
        see("合成活动正文")
        assertTrue(writes.isEmpty())
    }

    @Test fun cardBodyAndButtonHaveIndependentTargets() {
        detail()
        rule.onNodeWithText("创作活动", useUnmergedTree = true).performClick()
        see("活动详情页")
        assertTrue(writes.isEmpty())
    }

    @Test fun goodsAreIndependentAndRequireExplicitNavigation() {
        detail(GOODS)
        see("合成商品甲")
        see("￥8 起")
        see("合成商品乙")
        see("不可用").assertIsNotEnabled()
        see("去看看").performClick()
        see("打开商品详情？")
        see("取消").performClick()
        rule.onNodeWithText("图文规则").assertDoesNotExist()
        see("去看看").performClick()
        see("查看详情").performClick()
        see("图文规则")
        assertTrue(writes.isEmpty())
    }

    @Test fun blockRequiresConfirmationHidesSameAuthorAndLeavesOwnControlsAlone() {
        comments()
        action(71)
        see("拉黑用户").performClick()
        see("取消").performClick()
        see("同一作者")
        assertTrue(writes.isEmpty())
        action(71)
        see("拉黑用户").performClick()
        see("确认拉黑").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("合成评论甲").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("同一作者").assertDoesNotExist()
        val request = writes.single()
        assertEquals("/x/relation/modify", request.url.encodedPath)
        val form = request.body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("99", fields["fid"])
        assertEquals("5", fields["act"])
        action(73)
        see("删除评论")
        rule.onNodeWithText("拉黑用户").assertDoesNotExist()
        rule.onNodeWithText("举报评论").assertDoesNotExist()
    }

    @Test fun reportUsesOneAtomicRequestAndFailedBlockDoesNotHideAuthor() {
        app.refuse = "/x/relation/modify"
        comments()
        action(71)
        see("拉黑用户").performClick()
        see("确认拉黑").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("请刷新确认结果", substring = true).fetchSemanticsNodes().isNotEmpty() }
        see("取消").performClick()
        see("同一作者")
        action(71)
        see("举报评论").performClick()
        see("违法违规").performClick()
        see("拉黑该用户").performClick()
        see("提交举报").performClick()
        assertEquals(1, writes.size)
        see("确认举报").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("同一作者").fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("/x/relation/modify", "/x/v2/reply/report"), writes.map { it.url.encodedPath })
        val form = writes.last().body as FormBody
        assertEquals("true", form.value((0 until form.size).single { form.name(it) == "add_blacklist" }))
    }

    @Test fun locateFilteredParentWithoutChangingRulesOrRefetchingPage() {
        app.prefs.edit().putString("banWordForReply", "过滤目标").putInt("reply2SortType", 1).apply()
        comments()
        see("共 3 条回复 ›").performClick()
        see("子回复")
        see("按热度")
        action(81)
        see("定位上级回复").performClick()
        see("这条回复已被过滤")
        see("仅查看此条").performClick()
        see("过滤目标")
        assertEquals("过滤目标", app.prefs.getString("banWordForReply", null))
        fun reads() = app.portal.calls.filter { it.url.encodedPath == "/x/v2/reply/reply" }
        assertEquals("1", reads().single().url.queryParameter("sort"))
        see("按热度").performClick()
        see("按时间")
        see("这条回复已被过滤")
        assertEquals(listOf("1", "0"), reads().map { it.url.queryParameter("sort") })
    }

    @Test fun threadThresholdExpandsAndCollapsesLoadedDescendants() {
        app.prefs.edit().putInt("foldDepth", 1).apply()
        comments()
        see("共 3 条回复 ›").performClick()
        see("子回复")
        rule.onNodeWithText("孙回复").assertDoesNotExist()
        see("展开 1 条下级回复").performClick()
        see("孙回复")
        see("收起下级回复").performClick()
        rule.onNodeWithText("孙回复").assertDoesNotExist()
        assertEquals(1, app.portal.calls.count { it.url.encodedPath == "/x/v2/reply/reply" })
    }

    @Test fun nestedFormulaCanBeRevertedInComposer() {
        comments()
        val raw = "\$\\begin{cases}x^2&x>0\\\\\\frac{1}{2}&x=0\\end{cases}\$"
        val field = rule.onNode(hasSetTextAction())
        field.performTextInput(raw)
        rule.onNodeWithContentDescription("表情").performClick()
        see("公式").performClick()
        field.assertTextContains("⎧ x²\u2007\u2007x>0\n⎩ 1/2\u2007\u2007x=0")
        see("还原公式").performClick()
        field.assertTextContains(raw)
        assertTrue(writes.isEmpty())
    }

    @Test fun inlinePictureFetchIsOnDemandAndDeclinesNonBiliImages() {
        app.lazyPictures = true
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        see("动态").performClick()
        see("合成活动正文查看附图")
        assertTrue(app.portal.calls.none { it.url.encodedPath == DYNAMIC_PICTURES })
        rule.onNodeWithText("合成活动正文查看附图", useUnmergedTree = true)
            .performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .82f, height * .5f)) }
        see("没有可查看的图片")
        val request = app.portal.calls.single { it.url.encodedPath == DYNAMIC_PICTURES }
        assertEquals("930", request.url.queryParameter("id"))
        assertEquals("GET", request.method)
        see("关闭").performClick()
        assertTrue(writes.isEmpty())
    }

    @Test fun matchLotteryUnknownAndMixedCardsRespectBoundaries() {
        val match = """{"type":"ADDITIONAL_TYPE_MATCH","match":{"match_info":{"title":"决赛",
            "left_team":{"name":"甲队"},"right_team":{"name":"乙队"},"center_top":[1,":",2],"center_bottom":"已结束"}}}"""
        val teams = parseDynamic(JSONObject(socialPost(match))).attachments.single().teams!!
        assertEquals("甲队", teams.left.name)
        assertEquals("1 : 2", teams.score)
        assertEquals("乙队", teams.right.name)
        val lottery = """{"type":"ADDITIONAL_TYPE_UPOWER_LOTTERY","upower_lottery":{"title":"抽奖",
            "desc":{"text":"开奖","jump_url":"//www.bilibili.com/read/cv9"},
            "button":{"check":{"text":"已参与"},"jump_url":"intent://bad"}}}"""
        val result = parseDynamic(JSONObject(socialPost(lottery))).attachments.single()
        assertEquals("article:9", result.detail?.route)
        assertEquals(CardAction("已参与", ""), result.action)
        val unknown = parseDynamic(JSONObject(socialPost("""{"type":"NEW","future":{"jump_url":"//www.bilibili.com"}}""")))
        assertFalse(unknown.editable)
        assertTrue(unknown.attachments.isEmpty())
        assertFalse(parseDynamic(JSONObject(socialPost(JSONObject(GOODS).put("vote", JSONObject().put("vote_id", 42)).toString()))).editable)
        assertTrue(cardRoute("https://someone@www.bilibili.com/read/cv9").isEmpty())
        assertTrue(cardRoute("https://www.bilibili.com.invalid/read/cv9").isEmpty())
        assertTrue(cardRoute("https://www.bilibili.com:444/read/cv9").isEmpty())
    }

    @Test fun multilineNestedMatrixAndPngFrame() {
        val raw = "\$\\begin{matrix}\\begin{matrix}a&b\\\\c&d\\end{matrix}&x\\\\y&\\text{A\\&B}\\end{matrix}\$"
        val formula = replyFormula(raw)
        assertTrue(formula.warnings.isEmpty())
        assertEquals(2, formula.text.count { it == '┌' })
        assertTrue(formula.text.contains("A&B"))
        assertEquals(raw, formula.spans.restoreFormulas(formula.text))
        val frame = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        assertEquals("image/png", replyFrameMime(encodeReplyFrame(frame)))
        val intent = frameDocument.createIntent(rule.activity, frameExportName(42L))
        assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals(replyFrameMime(encodeReplyFrame(frame)), intent.type)
        assertEquals("PiliPlus-42.png", intent.getStringExtra(android.content.Intent.EXTRA_TITLE))
        frame.recycle()
    }
}
