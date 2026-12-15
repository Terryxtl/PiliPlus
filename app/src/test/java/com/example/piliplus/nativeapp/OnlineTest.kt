package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.FormBody
import okhttp3.Request
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val FOLDERS = """{"code":0,"data":{"list":[{"id":7,"title":"已选文件夹","fav_state":1,"media_count":1},{"id":9,"title":"新文件夹","fav_state":0,"media_count":0}]}}"""
private const val MEDIA = """{"code":0,"data":{"medias":[{"id":17,"type":2,"bv_id":"BV17x411w7KC","title":"云端视频","upper":{"name":"用户"}}],"has_more":false}}"""
private const val HISTORY = """{"code":0,"data":{"list":[{"history":{"oid":17,"business":"archive","page":2,"bvid":"BV17x411w7KC"},"kid":432,"title":"看过的视频","progress":81,"view_at":300}],"cursor":{"max":17,"view_at":300}}}"""
private fun Request.fields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

class SignedTestApp : TestApp() {
    @Volatile var approved = false
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = {
            if (it.url.encodedPath == "/x/v3/fav/folder/created/list") FOLDERS
            else if (it.url.encodedPath == "/x/v2/history/shadow") """{"code":0,"data":false}"""
            else when (it.url.encodedPath.substringAfterLast('/')) {
                "nav" -> FakePortal.profile
                "generate" -> FakePortal.qr
                "poll" -> FakePortal.poll(if (approved) 0 else 86101)
                "list-all" -> FOLDERS
                "list" -> MEDIA
                "cursor" -> HISTORY
                "batch-deal", "delete", "add", "dels", "v2" -> """{"code":0}"""
                else -> """{"code":-352}"""
            }
        }
    }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SignedTestApp::class)
class SignedEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as SignedTestApp

    private fun shown(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }
    // Semantic click: the 我的 page has grown, so rows can sit below the test window.
    private fun click(text: String) { shown(text).performSemanticsAction(SemanticsActions.OnClick) }

    @Test fun foldersToDetailAndSaveMembershipDiff() {
        click("我的")
        shown("模拟账号").assertIsDisplayed()
        click("在线收藏")
        click("已选文件夹")
        click("云端视频")
        shown("在线收藏").performScrollTo().performClick()
        click("已选文件夹")
        click("新文件夹")
        click("保存")
        rule.waitUntil(UI_WAIT) { app.portal.calls.any { it.method == "POST" } }
        val fields = app.portal.calls.last { it.method == "POST" }.fields()
        assertEquals("17:2", fields["resources"])
        assertEquals("9", fields["add_media_ids"])
        assertEquals("7", fields["del_media_ids"])
        assertEquals("mock-csrf", fields["csrf"])
        assertTrue(app.library.list(Shelf.FAVORITE).isEmpty())
    }

    @Test fun onlineHistoryDeleteRequiresConfirmation() {
        click("我的")
        click("在线历史")
        shown("看过的视频").assertIsDisplayed()
        rule.onNodeWithContentDescription("移除").performClick()
        click("取消")
        assertTrue(app.portal.calls.none { it.method == "POST" })
        rule.onNodeWithContentDescription("移除").performClick()
        click("确认移除")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("看过的视频").fetchSemanticsNodes().isEmpty() }
        assertEquals("archive_432", app.portal.calls.last().fields()["kid"])
    }

    @Test fun logoutThenQrLoginThroughLauncher() {
        click("我的")
        click("退出登录")
        click("确认退出")
        click("扫码登录")
        rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithContentDescription("登录二维码").fetchSemanticsNodes().isNotEmpty()
        }
        app.approved = true
        rule.mainClock.advanceTimeBy(2200)
        shown("模拟账号").assertIsDisplayed()
        assertTrue(app.portal.calls.any { it.url.encodedPath.endsWith("/poll") })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnlineApiTest {
    @Test fun historyCursorResumeAndCompletion() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { HISTORY }
        val data = f.accounts.scoped(active) { history(it, Cursor()) }
        assertEquals("BV17x411w7KC#1@81000", data.videos.single().entry.id)
        assertEquals(Cursor(17, 300), data.next)
        f.onCall = { HISTORY.replace(":81,", ":-1,") }
        val last = f.accounts.scoped(active) { history(it, data.next!!) }
        assertEquals("BV17x411w7KC#1@0", last.videos.single().entry.id)
        assertNull(last.next)
        assertEquals("300", f.calls.last().url.queryParameter("view_at"))
    }

    @Test fun mutationsAndPostFailureSurface() {
        val f = FakePortal()
        val active = f.signIn()
        assertFalse(active.reportHistory.value)
        f.onCall = { """{"code":0}""" }
        f.accounts.scoped(active) { setLater(it, 17, true) }
        assertEquals("17", f.calls.last().fields()["aid"])
        f.accounts.scoped(active) { setLater(it, 17, false) }
        assertEquals("17", f.calls.last().fields()["resources"])
        f.accounts.scoped(active) { heartbeat(it, "BV17x411w7KC", 33, -1) }
        assertEquals("-1", f.calls.last().fields()["played_time"])
        assertTrue(f.calls.all { it.url.isHttps && it.url.host == "api.bilibili.com" && !it.url.toString().contains("mock-csrf") })
        assertTrue(f.calls.filter { it.method == "POST" }.all { it.fields()["csrf"] == "mock-csrf" })
        f.onCall = { """{"code":-352}""" }
        assertThrows(AccountFailure::class.java) {
            f.accounts.scoped(active) { changeFolders(it, 17, setOf(2), emptySet()) }
        }
        assertNotNull(f.vault.stored)
    }

    @Test fun followingAndTimelinePagination() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { """{"code":0,"data":{"list":[{"mid":22,"uname":"关注作者"}],"total":21}}""" }
        val people = f.accounts.scoped(active) { follows(it, 1, false) }
        assertEquals("user:22", people.users.single().id)
        assertEquals("42", f.calls.last().url.queryParameter("vmid"))
        f.onCall = { """{"code":0,"data":{"attribute":6}}""" }
        assertTrue(f.accounts.scoped(active) { following(it, 22) })
        f.accounts.scoped(active) { follow(it, 22, false) }
        assertEquals("2", f.calls.last().fields()["act"])
        f.onCall = { """{"code":0,"data":{"items":[{"id_str":"902","modules":{"module_author":{"mid":22,"name":"阿甲"},"module_dynamic":{"major":{"archive":{"bvid":"BV17x411w7KC","title":"新视频"}}}}}],"has_more":true,"offset":"next"}}""" }
        val page = f.accounts.scoped(active) { timeline(it, "video", "") }
        assertEquals("next", page.next)
        assertEquals("BV17x411w7KC", page.posts.single().entry.id)
        assertNull(f.accounts.scoped(active) { timeline(it, "video", "next") }.next)
    }

    @Test fun privateFolderAndOnlineSearch() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { """{"code":0,"data":{"id":8}}""" }
        f.accounts.scoped(active) { createFolder(it, "私人测试", "简介", false) }
        assertEquals("1", f.calls.last().fields()["privacy"])
        f.onCall = { HISTORY }
        f.accounts.scoped(active) { history(it, Cursor(), "音乐 & 现场") }
        assertEquals("音乐 & 现场", f.calls.last().url.queryParameter("keyword"))
        assertEquals("/x/web-interface/history/search", f.calls.last().url.encodedPath)
    }
}
