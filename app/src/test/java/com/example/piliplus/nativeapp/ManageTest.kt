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

// Batch 6: online favorites, 稍后再看, history and follow search. Offline fixtures only.

private const val M_FOLDER_PAGE = """{"code":0,"data":{"list":[
  {"id":7,"title":"默认夹","media_count":2,"attr":0},
  {"id":9,"title":"私密夹","media_count":0,"attr":3,"intro":"夹子简介","cover":"//i0.hdslb.com/f.jpg"},
  {"id":0,"title":"坏夹"}],"has_more":false}}"""
private const val M_FOLDER_ALL = """{"code":0,"data":{"list":[{"id":7,"title":"默认夹","media_count":2,"attr":0},
  {"id":9,"title":"私密夹","media_count":0,"attr":3}]}}"""
private const val M_DETAIL = """{"code":0,"data":{"info":{"id":7,"title":"默认夹","media_count":3,"attr":0,"mid":42,
  "upper":{"mid":42,"name":"我自己"}},"medias":[
  {"id":17,"type":2,"bvid":"BV17x411w7KC","title":"在线视频","attr":0,"upper":{"name":"作者","mid":5},"cnt_info":{"play":12345}},
  {"id":18,"type":2,"title":"已失效视频","attr":9,"upper":{"name":"作者乙","mid":6}},
  {"id":19,"type":12,"title":"一首歌","attr":0},
  {"id":0,"title":"坏条目"},{"id":20,"type":99,"title":"未知类型"}],"has_more":false}}"""
private const val M_LATER = """{"code":0,"data":{"count":2,"list":[
  {"aid":101,"bvid":"BV17x411w7KC","title":"稍后视频","duration":300,"progress":-1,"owner":{"name":"UP","mid":3}},
  {"aid":102,"title":"番剧条目","is_pgc":true,"bangumi":{"ep_id":555},"duration":60,"progress":30},
  {"title":"无编号"}]}}"""
private const val M_HISTORY = """{"code":0,"data":{"tab":[{"type":"archive","name":"视频"},{"type":"live","name":"直播"},
  {"type":"","name":"坏标签"}],"list":[
  {"history":{"oid":17,"business":"archive","page":1,"bvid":"BV17x411w7KC"},"kid":1,"title":"历史视频","progress":-1,"view_at":300},
  {"history":{"oid":88,"business":"live"},"kid":2,"title":"直播间","live_status":0,"view_at":200},
  {"history":{"oid":66,"business":"article"},"title":"专栏文章","view_at":100},
  {"history":{"business":"archive"},"title":"缺编号"},
  {"history":{"oid":5,"business":"BAD"},"title":"坏业务"}],"cursor":{"max":66,"view_at":100,"business":"article"}}}"""
private const val M_PGC = """{"code":0,"data":{"list":[{"season_id":33,"title":"番剧甲","new_ep":{"index_show":"更新至第3话"},
  "progress":"看到第2话","season_type_name":"番剧"},{"title":"无编号"}],"total":1,"ps":15}}"""
private const val M_FOLLOWS = """{"code":0,"data":{"list":[{"mid":77,"uname":"小明同学"},{"uname":"无编号"}],"total":1}}"""
private const val M_OK = """{"code":0,"data":null}"""

private fun Request.manageFields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

private fun manageFixture(request: Request): String = when (request.url.encodedPath) {
    "/x/web-interface/nav" -> FakePortal.profile
    "/x/v3/fav/folder/created/list" -> M_FOLDER_PAGE
    "/x/v3/fav/folder/created/list-all" -> M_FOLDER_ALL
    "/x/v3/fav/resource/list" -> M_DETAIL
    "/x/v2/history/toview/web" -> M_LATER
    "/x/web-interface/history/cursor" -> M_HISTORY
    "/x/v2/history/shadow" -> """{"code":0,"data":false}"""
    "/x/space/bangumi/follow/list" -> M_PGC
    "/x/relation/followings/search" -> M_FOLLOWS
    "/x/v3/fav/resource/move", "/x/v3/fav/resource/copy", "/x/v3/fav/resource/clean", "/x/v3/fav/resource/batch-deal",
    "/x/v2/history/toview/clear", "/x/v2/history/toview/v2/dels", "/x/v2/history/delete", "/x/v2/history/clear",
    "/x/v2/history/shadow/set" -> M_OK
    else -> """{"code":-352}"""
}

class ManageApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::manageFixture
    }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManageParseTest {
    private fun data(json: String) = JSONObject(json).getJSONObject("data")

    @Test fun foldersKeepPrivacyAndDefault() {
        val folders = parseFavFolders(data(M_FOLDER_PAGE)).items
        assertEquals(listOf(7L, 9L), folders.map { it.id })
        assertTrue(folders[0].isDefault && folders[0].isPublic)
        assertFalse(folders[1].isDefault)
        assertEquals("私密", folders[1].privacy)
        assertEquals("https://i0.hdslb.com/f.jpg", folders[1].cover)
        assertEquals("", FavFolder(3, "未知", 0).privacy)
    }

    @Test fun detailKeepsInvalidItemsAndInfo() {
        val page = parseFavDetail(data(M_DETAIL))
        assertEquals(listOf("17:2", "18:2", "19:12"), page.items.map { it.token })
        assertEquals(42L, page.info?.mid)
        assertEquals(3, page.info?.count)
        assertFalse(page.more)
        val (video, gone, audio) = page.items
        assertEquals("BV17x411w7KC", video.entry().id)
        assertTrue(video.entry().info.contains("1.2万播放"))
        assertTrue(gone.invalid)
        assertEquals("user:6", gone.route)
        assertTrue(gone.entry().info.startsWith("已失效"))
        assertEquals("audio:19", audio.route)
    }

    @Test fun laterRoutesProgressAndCount() {
        val page = parseLater(data(M_LATER), 1)
        assertEquals(listOf(101L, 102L), page.items.map { it.aid })
        assertEquals(2, page.count)
        assertFalse(page.more)
        assertEquals("BV17x411w7KC", page.items[0].entry.id)
        assertEquals("已看完", page.items[0].entry.info)
        assertEquals("ep:555", page.items[1].entry.id)
        assertEquals("00:30/01:00", page.items[1].entry.info)
    }

    @Test fun historyKeepsEveryBusinessAndDropsBadRecords() {
        val page = parseHistoryPage(data(M_HISTORY), HistoryCursor())
        assertEquals(listOf("archive_1", "live_2", "article_66"), page.records.map { it.kid })
        assertEquals(listOf("视频", "直播"), page.tabs.map { it.name })
        assertEquals(HistoryCursor(66, 100, "article"), page.next)
        val (video, live, article) = page.records
        assertEquals("BV17x411w7KC#0@0", video.route)
        assertTrue(video.finished)
        assertNull(live.route)
        assertEquals("直播未开播", live.notice)
        assertEquals("article:66", article.route)
        // The same cursor again ends paging.
        assertNull(parseHistoryPage(data(M_HISTORY), HistoryCursor(66, 100, "article")).next)
    }

    @Test fun pgcFollowsOpenSeasons() {
        val page = parseFavPgc(data(M_PGC), 1)
        assertEquals(listOf(33L), page.items.map { it.seasonId })
        assertEquals("ss:33", page.items.single().entry.id)
        assertEquals("番剧 · 更新至第3话 · 看到第2话", page.items.single().entry.info)
        assertFalse(page.more)
    }

    @Test fun reorderByKeyMovesOneRow() {
        val list = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), reorderByKey(list, "a", "c") { it })
        assertEquals(listOf("a", "d", "b", "c"), reorderByKey(list, "d", "b") { it })
        assertNull(reorderByKey(list, "a", "a") { it })
        assertNull(reorderByKey(list, "x", "a") { it })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManageApiTest {
    @Test fun favoriteWritesSendTheServiceForms() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::manageFixture
        f.accounts.scoped(active) { copyOrMoveFav(it, false, 7, 9, listOf("17:2", "19:12")) }
        val move = f.calls.last()
        assertEquals("/x/v3/fav/resource/move", move.url.encodedPath)
        assertEquals(mapOf("src_media_id" to "7", "tar_media_id" to "9", "resources" to "17:2,19:12",
            "platform" to "web", "csrf" to "mock-csrf"), move.manageFields())
        f.accounts.scoped(active) { copyOrMoveFav(it, true, 7, 9, listOf("17:2")) }
        assertEquals("/x/v3/fav/resource/copy", f.calls.last().url.encodedPath)
        assertEquals("42", f.calls.last().manageFields()["mid"])
        f.accounts.scoped(active) { dealFavResources(it, listOf("555:24"), setOf(9), setOf(7)) }
        assertEquals("9", f.calls.last().manageFields()["add_media_ids"])
        assertEquals("7", f.calls.last().manageFields()["del_media_ids"])
        f.accounts.scoped(active) { cleanFavFolder(it, 7) }
        assertEquals("7", f.calls.last().manageFields()["media_id"])
        val before = f.calls.size
        assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { copyOrMoveFav(it, false, 7, 7, listOf("17:2")) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { dealFavResources(it, listOf("bad"), setOf(9), emptySet()) }
        }
        assertEquals(before, f.calls.size)
    }

    @Test fun folderReadsUseTheirQueries() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::manageFixture
        val page = f.accounts.scoped(active) { favFolderPage(it, 2) }
        assertEquals(2, page.items.size)
        assertEquals("2", f.calls.last().url.queryParameter("pn"))
        assertEquals("42", f.calls.last().url.queryParameter("up_mid"))
        f.accounts.scoped(active) { favDetail(it, 7, 1, "view", "关键词", 1) }
        val detail = f.calls.last().url
        assertEquals("view", detail.queryParameter("order"))
        assertEquals("关键词", detail.queryParameter("keyword"))
        assertEquals("1", detail.queryParameter("type"))
        f.accounts.scoped(active) { favPgc(it, 2, 3, 1) }
        assertEquals("3", f.calls.last().url.queryParameter("follow_status"))
        assertEquals("2", f.calls.last().url.queryParameter("type"))
    }

    @Test fun laterAndHistoryCalls() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::manageFixture
        f.accounts.scoped(active) { laterPage(it, 1, LaterView.UNFINISHED, true, "猫") }
        val later = f.calls.last().url
        assertEquals("2", later.queryParameter("viewed"))
        assertEquals("true", later.queryParameter("asc"))
        assertEquals("猫", later.queryParameter("key"))
        f.accounts.scoped(active) { clearLater(it, 2) }
        assertEquals("2", f.calls.last().manageFields()["clean_type"])
        f.accounts.scoped(active) { clearLater(it, null) }
        assertNull(f.calls.last().manageFields()["clean_type"])
        f.accounts.scoped(active) { removeLater(it, listOf(101, 102, 101)) }
        assertEquals("101,102", f.calls.last().manageFields()["resources"])
        f.accounts.scoped(active) { historyPage(it, "live", HistoryCursor(66, 100, "article")) }
        val history = f.calls.last().url
        assertEquals("live", history.queryParameter("type"))
        assertEquals("100", history.queryParameter("view_at"))
        assertEquals("article", history.queryParameter("business"))
        f.accounts.scoped(active) { deleteHistories(it, listOf("archive_1", "live_2")) }
        assertEquals("archive_1,live_2", f.calls.last().manageFields()["kid"])
        f.accounts.scoped(active) { pauseHistory(it, true) }
        assertEquals("/x/v2/history/shadow/set", f.calls.last().url.encodedPath)
        assertEquals("true", f.calls.last().manageFields()["switch"])
        assertFalse(f.accounts.scoped(active) { historyPaused(it) })
        val before = f.calls.size
        assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { deleteHistories(it, listOf("archive_1&x=1")) }
        }
        assertEquals(before, f.calls.size)
    }

    @Test fun followSearchSendsNameAndOwner() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::manageFixture
        val page = f.accounts.scoped(active) { followSearch(it, 42, " 小明 ", 1) }
        assertEquals(listOf(77L), page.users.map { it.mid })
        val url = f.calls.last().url
        assertEquals("/x/relation/followings/search", url.encodedPath)
        assertEquals("小明", url.queryParameter("name"))
        assertEquals("42", url.queryParameter("vmid"))
        assertEquals("attention", url.queryParameter("order_type"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ManageApp::class)
class ManageUiTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ManageApp
    private val opened = mutableListOf<String>()

    private fun show(content: @androidx.compose.runtime.Composable (Open, () -> Unit) -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { content({ opened += it }, {}) }
            }
        }
    }

    private fun shown(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onNodeWithText(text)
    }

    private fun click(text: String) { shown(text).performSemanticsAction(SemanticsActions.OnClick) }
    private fun posts() = app.portal.calls.filter { it.method == "POST" }
    private fun gone(text: String) =
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    @Test fun folderMultiSelectMoveAfterConfirmation() {
        show { open, back -> FavFolderPage("favDetail:7", open, back) }
        shown("已失效视频")
        shown("默认夹")
        rule.onNodeWithText("删除收藏夹").assertDoesNotExist()
        click("多选")
        click("在线视频")
        shown("已选: 1")
        click("移动")
        click("私密夹")
        click("下一步")
        shown("移动到「私密夹」？")
        assertTrue(posts().isEmpty())
        click("确认移动")
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() }
        val move = posts().single()
        assertEquals("/x/v3/fav/resource/move", move.url.encodedPath)
        assertEquals("17:2", move.manageFields()["resources"])
        assertEquals("9", move.manageFields()["tar_media_id"])
        assertNull(move.manageFields()["mid"])
        gone("在线视频")
        shown("已失效视频")
    }

    @Test fun cleanInvalidOnlyAfterConfirmation() {
        show { open, back -> FavFolderPage("favDetail:7", open, back) }
        shown("已失效视频")
        // The third row sits below the fold on the small test screen (header, search and sort take most
        // of it), and a lazy list composes only the rows that fit: scroll it in before checking it.
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("一首歌"))
        shown("一首歌")
        rule.onNodeWithContentDescription("收藏夹操作").performSemanticsAction(SemanticsActions.OnClick)
        click("清除失效内容")
        click("取消")
        assertTrue(posts().isEmpty())
        rule.onNodeWithContentDescription("收藏夹操作").performSemanticsAction(SemanticsActions.OnClick)
        click("清除失效内容")
        click("确认清除")
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() }
        assertEquals("/x/v3/fav/resource/clean", posts().single().url.encodedPath)
        assertEquals("7", posts().single().manageFields()["media_id"])
    }

    @Test fun laterClearWatchedAfterConfirmation() {
        show { open, back -> OnlineShelf(Shelf.LATER, open, back) }
        shown("稍后视频")
        shown("全部(2)")
        assertEquals("0", app.portal.calls.last { it.url.encodedPath == "/x/v2/history/toview/web" }.url.queryParameter("viewed"))
        click("清空")
        click("清空看完")
        shown("确定清空已看完视频吗？")
        click("取消")
        assertTrue(posts().isEmpty())
        click("清空")
        click("清空看完")
        click("确认清空")
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() }
        assertEquals("/x/v2/history/toview/clear", posts().single().url.encodedPath)
        assertEquals("2", posts().single().manageFields()["clean_type"])
    }

    @Test fun laterOpensRoutes() {
        show { open, back -> OnlineShelf(Shelf.LATER, open, back) }
        click("番剧条目")
        assertEquals("ep:555", opened.single())
    }

    @Test fun historyTabsAndBatchDelete() {
        show { open, back -> OnlineShelf(Shelf.HISTORY, open, back) }
        shown("专栏文章")
        shown("直播")
        assertTrue(posts().isEmpty())
        click("专栏文章")
        assertEquals("article:66", opened.single())
        click("多选")
        click("历史视频")
        click("直播间")
        shown("已选: 2")
        click("删除")
        shown("确认删除所选历史记录吗？")
        assertTrue(posts().isEmpty())
        click("确认删除")
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() }
        val delete = posts().single()
        assertEquals("/x/v2/history/delete", delete.url.encodedPath)
        assertEquals("archive_1,live_2", delete.manageFields()["kid"])
        gone("历史视频")
        shown("专栏文章")
    }

    @Test fun historyPauseAfterConfirmation() {
        show { open, back -> OnlineShelf(Shelf.HISTORY, open, back) }
        shown("历史视频")
        rule.onNodeWithContentDescription("更多操作").performSemanticsAction(SemanticsActions.OnClick)
        click("暂停观看记录")
        click("确认暂停")
        rule.waitUntil(UI_WAIT) { posts().isNotEmpty() }
        assertEquals("/x/v2/history/shadow/set", posts().single().url.encodedPath)
        assertEquals("true", posts().single().manageFields()["switch"])
        shown("历史记录功能已关闭")
    }

    @Test fun followSearchQueriesOnlyOnButton() {
        show { open, back -> FollowSearchPage("followSearch", open, back) }
        shown("输入用户名搜索关注列表")
        rule.onNode(hasSetTextAction()).performTextInput("小明")
        assertTrue(app.portal.calls.none { it.url.encodedPath == "/x/relation/followings/search" })
        click("搜索")
        shown("小明同学")
        val url = app.portal.calls.last { it.url.encodedPath == "/x/relation/followings/search" }.url
        assertEquals("小明", url.queryParameter("name"))
        assertEquals("42", url.queryParameter("vmid"))
    }
}
