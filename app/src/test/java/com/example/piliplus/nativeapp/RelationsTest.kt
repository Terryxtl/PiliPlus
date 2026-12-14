package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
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
import java.util.concurrent.CopyOnWriteArrayList

private const val REL_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
private const val REL_CARD = """{"code":0,"data":{"card":{"mid":"42","name":"测试作者","face":"","sign":""},"follower":30}}"""
private const val REL_FANS = """{"code":0,"data":{"list":[
 {"mid":7,"uname":"粉丝甲","face":"http://i0.hdslb.com/f.jpg","sign":" 签名 "},
 {"mid":0,"uname":"无效"},{"uname":"缺编号"}],"total":30}}"""
private const val REL_FOLLOWINGS = """{"code":0,"data":{"list":[{"mid":7,"uname":"关注甲","face":"//i0.hdslb.com/a.jpg"},{"mid":-1}],"total":1}}"""
private const val REL_BLACKS = """{"code":0,"data":{"list":[{"mid":9,"uname":"拉黑甲","mtime":1700000000},{"mid":"x"}],"total":1}}"""
private const val REL_TAGS = """{"code":0,"data":[
 {"tagid":-10,"name":"特别关注","count":1,"tip":"第一时间收到该分组下用户更新稿件的通知"},
 {"tagid":5,"name":"朋友","count":2},{"tagid":6,"name":"同学","count":0},
 {"name":"没有编号"},{"tagid":0,"name":"默认分组","count":3}]}"""
private const val REL_TAG_MEMBERS = """{"code":0,"data":[{"mid":8,"uname":"分组成员"},{"mid":0}]}"""
private const val REL_STATE = """{"code":0,"data":{"mid":7,"attribute":2,"special":0,"tag":null}}"""
private const val REL_OK = """{"code":0,"data":{"tagid":99}}"""

private fun Request.relationFields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

private fun relationFixture(request: Request): String = if (request.method == "POST") REL_OK else when (request.url.encodedPath) {
    "/x/web-interface/nav" -> FakePortal.profile
    "/x/relation/blacks" -> REL_BLACKS
    "/x/relation/tags" -> REL_TAGS
    "/x/relation/tag" -> REL_TAG_MEMBERS
    "/x/relation/followings", "/x/relation/same/followings", "/x/relation/followings/followed_upper" -> REL_FOLLOWINGS
    "/x/relation/fans" -> REL_FANS
    "/x/relation" -> REL_STATE
    else -> """{"code":-352}"""
}

class RelationsApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::relationFixture
    }
    override val accounts get() = portal.accounts
}

class GuestRelationsApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> REL_NAV
            "/web-interface/card" in url -> REL_CARD
            "/relation/fans?" in url -> REL_FANS
            "/relation/followings?" in url -> REL_FOLLOWINGS
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RelationsApiTest {
    @Test fun routesParse() {
        assertEquals(RelationKind.FANS to null, relationRoute("fans"))
        assertEquals(RelationKind.FANS to 42L, relationRoute("fans:42"))
        assertEquals(RelationKind.FOLLOWINGS to 42L, relationRoute("followings:42"))
        assertEquals(RelationKind.SAME to 42L, relationRoute("followSame:42"))
        assertEquals(RelationKind.FOLLOWED to 42L, relationRoute("followed:42"))
        assertNull(relationRoute("followSame"))
        assertNull(relationRoute("fans:abc"))
        assertNull(relationRoute("fans:0"))
        assertNull(relationRoute("blacklist"))
    }

    @Test fun guestListsDropBadUsersAndPage() {
        val urls = mutableListOf<String>()
        val api = Bili { url -> urls += url; (if ("/fans?" in url) REL_FANS else REL_FOLLOWINGS).toByteArray() }
        val fans = api.relationFans(42, 1)
        assertEquals(listOf(RelationUser(7, "粉丝甲", "https://i0.hdslb.com/f.jpg", "签名")), fans.users)
        assertEquals("user:7", fans.users.single().route)
        assertEquals(30, fans.total)
        assertTrue(fans.more)
        assertFalse(api.relationFans(42, 2).more)
        val url = urls.first()
        assertTrue(url, url.startsWith("https://api.bilibili.com/x/relation/fans?") && "vmid=42" in url && "pn=1" in url &&
            "ps=20" in url && "order_type=attention" in url && "w_rid" !in url)
        val followings = api.relationFollowings(42, 1)
        assertEquals(listOf(7L), followings.users.map { it.mid })
        assertFalse(followings.more)
        assertThrows(IllegalArgumentException::class.java) { api.relationFans(0, 1) }
        assertEquals(3, urls.size)
    }

    @Test fun blacklistTagsAndStateParse() {
        val black = parseBlacklist(JSONObject(REL_BLACKS).obj("data"), 1)
        assertEquals(listOf(9L), black.users.map { it.mid })
        assertTrue(black.users.single().info.startsWith("添加时间："))
        assertFalse(black.more)

        val tags = parseFollowTags(JSONObject(REL_TAGS).optJSONArray("data"))
        assertEquals(listOf(-10L, 5L, 6L, 0L), tags.map { it.id })
        assertEquals(listOf(false, true, true, false), tags.map { it.custom })
        assertEquals("第一时间收到该分组下用户更新稿件的通知", tags.first().tip)

        val members = parseTagMembers(JSONObject(REL_TAG_MEMBERS).optJSONArray("data"), 1)
        assertEquals(listOf(8L), members.users.map { it.mid })
        assertFalse(members.more)
        assertTrue(parseTagMembers(JSONArray((1..20).map { JSONObject().put("mid", it) }), 1).more)
        assertTrue(parseTagMembers(null, 1).users.isEmpty())

        val state = parseRelationState(JSONObject("""{"attribute":6,"special":1,"tag":[-10,5]}"""))
        assertEquals(RelationState(6, true, setOf(-10L, 5L)), state)
        assertTrue(state.following)
        assertTrue(parseRelationState(JSONObject(REL_STATE).obj("data")).tags.isEmpty())
    }

    @Test fun signedReadsUseExpectedPaths() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::relationFixture
        assertEquals(listOf(7L), f.accounts.scoped(active) { followSame(it, 7, 1) }.users.map { it.mid })
        assertEquals("/x/relation/same/followings", f.calls.last().url.encodedPath)
        assertEquals("7", f.calls.last().url.queryParameter("vmid"))
        f.accounts.scoped(active) { followedUpper(it, 7, 2) }
        assertEquals("/x/relation/followings/followed_upper", f.calls.last().url.encodedPath)
        assertEquals("2", f.calls.last().url.queryParameter("pn"))
        assertEquals(listOf(9L), f.accounts.scoped(active) { relationBlacklist(it, 1) }.users.map { it.mid })
        assertEquals("50", f.calls.last().url.queryParameter("ps"))
        assertEquals(4, f.accounts.scoped(active) { followTags(it) }.size)
        assertEquals(listOf(8L), f.accounts.scoped(active) { tagMembers(it, 5, 1, true) }.users.map { it.mid })
        assertEquals("42", f.calls.last().url.queryParameter("mid"))
        assertEquals("5", f.calls.last().url.queryParameter("tagid"))
        assertEquals("attention", f.calls.last().url.queryParameter("order_type"))
        f.accounts.scoped(active) { relationFollowings(it, 42, 1, true) }
        assertEquals("attention", f.calls.last().url.queryParameter("order_type"))
        assertTrue(f.calls.none { it.method == "POST" })
    }

    @Test fun signedWritesSendExpectedForms() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::relationFixture
        f.accounts.scoped(active) { removeFan(it, 7) }
        assertEquals(mapOf("fid" to "7", "act" to "7", "re_src" to "11", "csrf" to "mock-csrf"), f.calls.last().relationFields())
        f.accounts.scoped(active) { unblock(it, 9) }
        assertEquals("6", f.calls.last().relationFields()["act"])
        assertEquals(99L, f.accounts.scoped(active) { createFollowTag(it, " 新分组 ") })
        assertEquals("新分组", f.calls.last().relationFields()["tag"])
        assertEquals("/x/relation/tag/create", f.calls.last().url.encodedPath)
        f.accounts.scoped(active) { renameFollowTag(it, 5, "老朋友") }
        assertEquals(mapOf("tagid" to "5", "name" to "老朋友", "csrf" to "mock-csrf"), f.calls.last().relationFields())
        f.accounts.scoped(active) { deleteFollowTag(it, 6) }
        assertEquals("/x/relation/tag/del", f.calls.last().url.encodedPath)
        f.accounts.scoped(active) { sortFollowTags(it, listOf(6L, 5L)) }
        assertEquals("6,5", f.calls.last().relationFields()["tagids"])
        f.accounts.scoped(active) { setUserTags(it, 7, emptySet()) }
        assertEquals(mapOf("fids" to "7", "tagids" to "0", "csrf" to "mock-csrf"), f.calls.last().relationFields())
        f.accounts.scoped(active) { setUserTags(it, 7, setOf(5L, -10L)) }
        assertEquals("-10,5", f.calls.last().relationFields()["tagids"])
        val sent = f.calls.size

        // Invalid writes are rejected before any request.
        for (bad in listOf<() -> Unit>(
            { f.accounts.scoped(active) { removeFan(it, 42) } },
            { f.accounts.scoped(active) { renameFollowTag(it, 0, "名字") } },
            { f.accounts.scoped(active) { deleteFollowTag(it, -10) } },
            { f.accounts.scoped(active) { sortFollowTags(it, listOf(5L, 0L)) } },
            { f.accounts.scoped(active) { createFollowTag(it, "  ") } },
            { f.accounts.scoped(active) { createFollowTag(it, "一".repeat(17)) } },
            { f.accounts.scoped(active) { setUserTags(it, 7, setOf(0L)) } },
        )) assertThrows(IllegalArgumentException::class.java) { bad() }
        assertEquals(sent, f.calls.size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RelationsApp::class)
class RelationsEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as RelationsApp
    private val posts get() = app.portal.calls.filter { it.method == "POST" }

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun tap(text: String) { see(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        // Session restore runs on the app's IO scope; wait for it before composing.
        val deadline = System.currentTimeMillis() + UI_WAIT
        while (app.accounts.state.value !is Identity.Signed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(app.accounts.state.value is Identity.Signed)
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } } }
    }

    @Test fun blacklistRemovalNeedsConfirmation() {
        show { BlacklistPage({}, {}) }
        see("拉黑甲")
        see("黑名单管理：1")
        tap("移除")
        tap("取消")
        assertTrue(posts.isEmpty())
        tap("移除")
        tap("确认移除")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("拉黑甲").fetchSemanticsNodes().isEmpty() }
        val fields = posts.single().relationFields()
        assertEquals("/x/relation/modify", posts.single().url.encodedPath)
        assertEquals(mapOf("fid" to "9", "act" to "6", "re_src" to "11", "csrf" to "mock-csrf"), fields)
    }

    @Test fun myFansCanBeRemovedAfterConfirmation() {
        val opened = mutableListOf<String>()
        show { RelationListPage("fans", { opened += it }, {}) }
        see("我的粉丝")
        see("粉丝甲")
        tap("粉丝甲")
        assertEquals(listOf("user:7"), opened)
        tap("移除")
        see("确定移除粉丝 粉丝甲？")
        assertTrue(posts.isEmpty())
        tap("确认移除")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        assertEquals("7", posts.single().relationFields()["act"])
    }

    @Test fun groupsCreateAndMoveUserOnlyAfterConfirmation() {
        show { FollowGroupsPage({}, {}) }
        see("全部关注")
        see("朋友(2)")
        see("关注甲")
        rule.onNodeWithContentDescription("新建分组").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNode(hasSetTextAction()).performTextInput("新分组")
        tap("下一步")
        see("分组名称：新分组")
        assertTrue(posts.isEmpty())
        tap("确认新建")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        assertEquals("/x/relation/tag/create", posts.last().url.encodedPath)
        assertEquals("新分组", posts.last().relationFields()["tag"])

        tap("设置分组")
        tap("朋友 (2)")
        see("朋友 (3)")
        tap("保存")
        see("移入：朋友")
        assertEquals(1, posts.size)
        tap("确认保存")
        rule.waitUntil(UI_WAIT) { posts.size == 2 }
        assertEquals("/x/relation/tags/addUsers", posts.last().url.encodedPath)
        assertEquals(mapOf("fids" to "7", "tagids" to "5", "csrf" to "mock-csrf"), posts.last().relationFields())
    }

    @Test fun tagSortMovesCustomGroups() {
        show { FollowTagSortPage({}, {}) }
        see("特别关注 (1)")
        see("朋友 (2)")
        rule.onNodeWithContentDescription("下移 朋友").performSemanticsAction(SemanticsActions.OnClick)
        tap("完成")
        see("同学、朋友")
        assertTrue(posts.isEmpty())
        tap("确认保存")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        assertEquals("6,5", posts.single().relationFields()["tagids"])
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = GuestRelationsApp::class)
class RelationsGuestTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as GuestRelationsApp

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun show(route: String) {
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { RelationListPage(route, {}, {}) } } }
    }

    @Test fun guestSeesPublicFansAndPages() {
        show("fans:42")
        see("测试作者的粉丝")
        see("粉丝甲")
        assertTrue(rule.onAllNodesWithText("移除").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("加载更多").performSemanticsAction(SemanticsActions.OnClick)
        // Let the click's recomposition start the next page before polling for its request.
        rule.waitForIdle()
        try { rule.waitUntil(UI_WAIT) { app.calls.any { "/relation/fans?" in it && "pn=2" in it } } }
        catch (e: ComposeTimeoutException) {
            throw AssertionError("No second page. Calls: ${app.calls} " + rule.onRoot().printToString(), e)
        }
    }

    @Test fun sharedFollowingsNeedSignIn() {
        show("followSame:42")
        see("请先登录")
        assertTrue(app.calls.none { "/relation/" in it })
    }
}
