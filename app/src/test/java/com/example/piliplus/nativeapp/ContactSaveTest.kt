package com.example.piliplus.nativeapp

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.FormBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ContactApp::class, qualifiers = "w411dp-h850dp")
class ContactSaveTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ContactApp

    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } }
        }
    }

    private fun posts() = app.portal.calls.filter { it.method == "POST" }


    // ---- share route, content and parsing ----

    @Test fun shareRoutesAndContent() {
        assertEquals(ShareTarget(ShareKind.VIDEO, "BV17x411w7KC"), parseShareRoute("share:video:BV17x411w7KC"))
        assertEquals(ShareTarget(ShareKind.DYNAMIC, "123"), parseShareRoute("share:dynamic:123"))
        assertEquals(ShareTarget(ShareKind.ARTICLE, "5"), parseShareRoute("share:article:5"))
        for (bad in listOf("share:video:av1", "share:article:0", "share:article:012", "share:article:-1",
            "share:dynamic:abc", "share:music:1", "share:video", "web:share:video:BV17x411w7KC"))
            assertNull(bad, parseShareRoute(bad))
        val detail = Detail(Entry("BV17x411w7KC", "测试投稿", "https://i0.hdslb.com/c.jpg", "测试作者", "42"), 17, "", emptyList())
        val json = JSONObject(videoShareContent(detail).json())
        assertEquals("17", json.getString("id"))
        assertEquals(5, json.getInt("source"))
        assertEquals("测试投稿", json.getString("title"))
        assertEquals("测试投稿", json.getString("headline"))
        assertEquals("https://i0.hdslb.com/c.jpg", json.getString("thumb"))
        assertEquals("测试作者", json.getString("author"))
        assertEquals("42", json.getString("author_id"))
        val noThumb = JSONObject(ShareContent(11, "9", "动态", "", "", "甲", "1").json())
        assertFalse(noThumb.has("thumb"))
        assertEquals("分享成功", shareOutcome(2, 0))
        assertEquals("分享失败", shareOutcome(0, 2))
        assertEquals("部分分享失败", shareOutcome(1, 1))
    }

    @Test fun dynamicShareUsesPicturePostForDrawDynamics() {
        val av = dynamicShareContent(parseDynamic(JSONObject(J2_AV)))
        assertEquals(11, av.source)
        assertEquals("800000000000000002", av.id)
        assertTrue(av.title.contains("视频简介"))
        assertEquals("https://i0.hdslb.com/f.jpg", av.thumb)
        assertEquals("8", av.authorId)
        val draw = dynamicShareContent(parseDynamic(JSONObject(J2_AV.replace("\"comment_type\":1", "\"comment_type\":11"))))
        assertEquals(2, draw.source)
        assertEquals("170001", draw.id)
        assertFalse(JSONObject(draw.json()).has("thumb"))
    }

    @Test fun contactParsingDropsBadUsersAndGroups() {
        val users = parseContactUsers(JSONObject("""{"list":[{"mid":7,"uname":"甲","face":"//i0.hdslb.com/a.jpg"},
            {"mid":0,"uname":"零"},{"mid":42,"uname":"自己"},{"mid":"8","uname":""},{"mid":7,"uname":"重复"},{"uname":"无号"}]}"""), 42)
        assertEquals(listOf(7L, 8L), users.map { it.mid })
        assertEquals("https://i0.hdslb.com/a.jpg", users[0].face)
        assertEquals("UID 8", users[1].name)
        val threads = parseWhisperThreads(JSONObject(J2_SESSIONS).getJSONObject("data"), 42)
        val recent = contactsFromThreads(threads, mapOf(77L to WhisperUser(77, "私信甲", "", "")))
        assertEquals(listOf(77L, 88L), recent.map { it.mid })
        assertEquals("私信甲", recent[0].name)
        assertEquals("UID 88", recent[1].name)
    }

    // ---- signed sends ----

    @Test fun shareSendsCardThenNoteToEachUserAndReportsFailures() {
        val portal = FakePortal()
        val owner = portal.signIn()
        app.failReceiver = 88
        portal.onCall = { app.fixture(it) }
        portal.calls.clear()
        val content = ShareContent(5, "17", "测试投稿", "测试投稿", "", "测试作者", "42")
        val report = portal.accounts.scoped(owner) {
            shareToAll(it, J2_KEY, listOf(ContactUser(77, "私信甲", ""), ContactUser(88, "私信乙", "")), content, "看看这个")
        }
        assertEquals(listOf(77L), report.sent.map { it.mid })
        assertEquals(listOf(88L), report.failed.map { it.mid })
        // 77: card and note; 88: card failed, so no note.
        assertEquals(3, portal.calls.size)
        val (card, note, failed) = portal.calls
        assertTrue(portal.calls.all { it.method == "POST" && it.url.host == "api.vc.bilibili.com" &&
            it.url.encodedPath == "/web_im/v1/web_im/send_msg" })
        val fields = card.j2Form()
        assertEquals("42", fields["msg[sender_uid]"])
        assertEquals("77", fields["msg[receiver_id]"])
        assertEquals("1", fields["msg[receiver_type]"])
        assertEquals("7", fields["msg[msg_type]"])
        assertEquals(5, JSONObject(fields.getValue("msg[content]")).getInt("source"))
        assertEquals("mock-csrf", fields["csrf_token"])
        assertEquals(1, (0 until (card.body as FormBody).size).count { (card.body as FormBody).name(it) == "csrf" })
        assertNotNull(card.url.queryParameter("w_rid"))
        assertEquals("77", card.url.queryParameter("w_receiver_id"))
        assertEquals(fields["msg[dev_id]"], card.url.queryParameter("w_dev_id"))
        assertEquals("1", note.j2Form()["msg[msg_type]"])
        assertEquals("看看这个", JSONObject(note.j2Form().getValue("msg[content]")).getString("content"))
        assertEquals("88", failed.j2Form()["msg[receiver_id]"])

        portal.calls.clear()
        app.failReceiver = 77
        assertThrows(AccountFailure::class.java) {
            portal.accounts.scoped(owner) { shareToAll(it, J2_KEY, listOf(ContactUser(77, "私信甲", "")), content, "") }
        }
        assertEquals(1, portal.calls.size)
        app.failReceiver = 0
        portal.calls.clear()
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(owner) { sendPrivateMessage(it, J2_KEY, 42, PM_TEXT, "{}", "D") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            portal.accounts.scoped(owner) { sendPrivateMessage(it, J2_KEY, 77, 3, "{}", "D") }
        }
        assertTrue(portal.calls.isEmpty())
    }

    @Test fun contactPageSendsOnlyAfterConfirmation() {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        app.failReceiver = 0
        var left = 0
        show { ContactPage("share:video:BV17x411w7KC", { app.opened += it }, { left++ }) }
        shown("分享视频：测试投稿").assertExists()
        shown("私信甲").assertExists()
        shown("发送").performClick()
        shown("请选择分享的用户").assertExists()
        rule.onNodeWithText("私信甲").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription("取消选择私信甲").fetchSemanticsNodes().isNotEmpty() }
        // On a compact window the contact search field comes first and the note field under the list.
        rule.onAllNodes(hasSetTextAction())[1].performTextInput("好看")
        shown("2/$SHARE_MESSAGE_LIMIT").assertExists()
        rule.onNodeWithText("发送").performClick()
        shown("分享给 1 位联系人？").assertExists()
        rule.onNodeWithText("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
        rule.onNodeWithText("发送").performClick()
        shown("确认发送").performClick()
        rule.waitForMainCallback { left == 1 }
        assertEquals(2, posts().size)
        assertEquals(listOf("7", "1"), posts().map { it.j2Form()["msg[msg_type]"] })
        assertTrue(posts().all { it.j2Form()["msg[receiver_id]"] == "77" })
    }

    @Test fun contactTabsAndInvalidRoute() {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        var route by mutableStateOf("share:music:1")
        show { ContactPage(route, {}, {}) }
        shown("无效的分享内容").assertExists()
        rule.runOnIdle { route = "share:video:BV17x411w7KC" }
        shown("我的关注").performClick()
        shown("关注丙").assertExists()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
    }

    // ---- save panel ----

    @Test fun replyAndDynamicSaveCards() {
        val root = Reply(5, 0, 0, 0, "评论者", "7", "https://i0.hdslb.com/a.jpg", "评论正文", 3, "刚刚", "IP属地：上海", 0,
            emptyList(), listOf("https://i0.hdslb.com/p.jpg"))
        val child = root.copy(id = 6, root = 5, parent = 5)
        assertEquals("https://www.bilibili.com/video/av17?comment_on=1&comment_root_id=5", replySaveUri(root, 17, 1))
        assertEquals("https://www.bilibili.com/video/av17?comment_on=1&comment_root_id=5&comment_secondary_id=6",
            replySaveUri(child, 17, 1))
        assertEquals("bilibili://comment/detail/11/9/5/?anchor=6&enterUri=bilibili://following/detail/9", replySaveUri(child, 9, 11))
        assertEquals("bilibili://comment/detail/14/9/5/?", replySaveUri(root, 9, 14))
        assertEquals("", replySaveUri(root, 0, 1))
        val card = replySaveCard(root, 17, 1, "测试投稿", "https://i0.hdslb.com/c.jpg", "测试作者")
        assertEquals("评论", card.itemType)
        assertEquals("刚刚 · IP属地：上海", card.time)
        assertEquals(listOf("https://i0.hdslb.com/a.jpg", "https://i0.hdslb.com/c.jpg", "https://i0.hdslb.com/p.jpg"),
            saveImageUrls(card))
        assertEquals(emptyList<String>(), saveImageUrls(card.copy(face = "https://evil.example.com/a.jpg", sourceCover = "",
            pictures = listOf("javascript:x"))))

        val video = dynamicSaveCard(parseDynamic(JSONObject(J2_AV)))
        assertEquals("视频", video.itemType)
        assertEquals("观看", video.viewType)
        assertEquals("bilibili://video/170001", video.uri)
        assertEquals("UP主", video.author)
        assertTrue(video.text.contains("视频简介"))
        val other = dynamicSaveCard(parseDynamic(JSONObject(J2_AV.replace("DYNAMIC_TYPE_AV", "DYNAMIC_TYPE_WORD"))))
        assertEquals("动态", other.itemType)
        assertEquals("bilibili://following/detail/800000000000000002", other.uri)
    }

    @Test fun pictureNamesRenderingAndSavePolicy() {
        val now = Date(1_700_000_000_000)
        val card = SaveCard("评论", "查看", "评论者", "", "刚刚", "第一行\n第二行", uri = "https://www.bilibili.com/video/av17")
        assertTrue(saveFileName(card, now).matches(Regex("""PiliPlus_评论_\d{14}""")))
        assertTrue(shareFileName(now).matches(Regex("""PiliPlus_\d{14}\.png""")))
        assertFalse(gallerySaveAllowed(24))
        assertFalse(gallerySaveAllowed(28))
        assertTrue(gallerySaveAllowed(29))
        var asked = ""
        val withQr = renderSaveCard(card, emptyMap(), true, now) { asked = it; Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888) }
        val plain = renderSaveCard(card, emptyMap(), false, now) { error("QR not needed") }
        assertEquals(card.uri, asked)
        assertEquals(SAVE_WIDTH, withQr.width)
        assertTrue(withQr.height > plain.height)
        val pictures = renderSaveCard(card.copy(pictures = List(4) { "https://i0.hdslb.com/$it.jpg" }), emptyMap(), false, now)
        assertTrue(pictures.height > plain.height)
        val loaded = loadSaveImages(listOf("https://i0.hdslb.com/a.jpg", "https://i0.hdslb.com/b.jpg")) { url ->
            if (url.endsWith("a.jpg")) throw IOException("offline") else byteArrayOf(1, 2, 3)
        }
        // A failed download is left out; the picture is drawn with a placeholder instead.
        assertFalse(loaded.containsKey("https://i0.hdslb.com/a.jpg"))
        assertTrue(loaded.size <= 1)
    }

    @Test fun savePanelPageRejectsBadIdAndKeepsHeadingOnFailure() {
        var route by mutableStateOf("save:dynamic:bad")
        show { SavePanelPage(route, {}, {}) }
        shown("无效的动态编号").assertExists()
        rule.runOnIdle { route = "save:dynamic:123" }
        // The fixture refuses the dynamic detail; the page keeps its heading and offers a retry.
        shown("重试").assertExists()
        rule.onNodeWithText("保存为图片").assertExists()
        assertTrue(posts().isEmpty())
    }

    @Test fun savePanelPreviewTogglesQrAndShares() {
        val card = SaveCard("评论", "查看", "评论者", "", "刚刚", "评论正文", uri = "https://www.bilibili.com/video/av17")
        var closed = false
        show { SavePanelContent(card, { closed = true }) }
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithContentDescription("评论图片预览").fetchSemanticsNodes().isNotEmpty()
        }
        shown("隐藏二维码").performClick()
        shown("显示二维码").assertExists()
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("分享") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("分享").performClick()
        // The manifest registers SavedImageProvider, so the picture goes to the system share sheet.
        rule.waitUntil(UI_WAIT) { org.robolectric.Shadows.shadowOf(app).peekNextStartedActivity() != null }
        val started = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        assertTrue(started.toString(), started.action == android.content.Intent.ACTION_CHOOSER ||
            started.action == android.content.Intent.ACTION_SEND)
        assertTrue(rule.onAllNodesWithText("当前版本无法分享图片").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("关闭").performClick()
        assertTrue(closed)
    }
}
