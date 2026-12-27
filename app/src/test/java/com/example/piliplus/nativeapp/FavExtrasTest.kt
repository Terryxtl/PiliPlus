package com.example.piliplus.nativeapp

import android.os.Looper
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

private const val FAV_ARTICLES = """{"code":0,"data":{"items":[
  {"opus_id":"9001","jump_url":"//www.bilibili.com/opus/9001","content":"合成图文","author":{"name":"作者甲"},"cover":{"url":"//i0.hdslb.com/a.jpg"},"stat":{"like":"12"},"pub_time":"2026-12-01"},
  {"opus_id":"8002","jump_url":"https://www.bilibili.com/read/cv8002","content":"合成专栏"},
  {"content":"没有编号"},{"opus_id":"abc","content":"坏编号"}],"has_more":true}}"""
private const val FAV_COURSES = """{"code":0,"data":{"items":[
  {"season_id":31,"title":"合成课程","cover":"https://i0.hdslb.com/c.jpg","status":"已完结","ctime":"1700000000","marks":["课程"]},
  {"title":"缺少编号"}],"page":{"next":false}}}"""
private const val FAV_TOPICS = """{"code":0,"data":{"topic_list":{"topic_items":[
  {"id":55,"name":"合成话题"},{"id":0,"name":"坏话题"},{"id":56,"name":""}],"page_info":{"total":30}}}}"""
private const val DRAFT_NOTES = """{"code":0,"data":{"list":[
  {"note_id":71,"title":"草稿笔记","summary":"草稿摘要","message":"更新于今天","web_url":"https://www.bilibili.com/h5/note-app?note_id=71"},
  {"title":"没有编号的笔记"}],"page":{"total":1}}}"""
private const val PUBLISHED_NOTES = """{"code":0,"data":{"list":[
  {"cvid":81,"note_id":0,"title":"已发布的笔记","summary":"公开摘要","arc":{"pic":"//i0.hdslb.com/n.jpg"}}],"page":{"total":1}}}"""
private const val SORT_ITEMS = """{"code":0,"data":{"medias":[
  {"id":11,"type":2,"title":"视频甲","upper":{"name":"UP甲"}},{"id":12,"type":2,"title":"视频乙"},
  {"id":13,"type":12,"title":"音频丙"},{"id":0,"title":"坏条目"}],"has_more":false}}"""
private const val FAV_FOLDERS = """{"code":0,"data":{"list":[{"id":1,"title":"默认收藏夹","media_count":3},
  {"id":2,"title":"收藏夹乙","media_count":1},{"id":3,"title":"收藏夹丙","media_count":0}]}}"""

private fun Request.favFields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

private fun Request.favText(): String = okio.Buffer().also { body!!.writeTo(it) }.readUtf8()

private fun favFixture(request: Request): String = when (request.url.encodedPath) {
    "/x/web-interface/nav" -> FakePortal.profile
    "/x/polymer/web-dynamic/v1/opus/feed/fav" -> FAV_ARTICLES
    "/pugv/app/web/favorite/page" -> FAV_COURSES
    "/x/topic/web/fav/list" -> FAV_TOPICS
    "/x/note/list" -> DRAFT_NOTES
    "/x/note/publish/list/user" -> PUBLISHED_NOTES
    "/x/v3/fav/resource/list" -> SORT_ITEMS
    "/x/v3/fav/folder/created/list-all" -> FAV_FOLDERS
    "/x/community/cosmo/interface/simple_action", "/pugv/app/web/favorite/del", "/x/topic/fav/sub/cancel",
    "/x/v3/fav/folder/sort", "/x/v3/fav/resource/sort" -> """{"code":0,"data":null}"""
    else -> """{"code":-352}"""
}

class FavExtrasApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::favFixture
    }
    override val accounts get() = portal.accounts
}

class FavGuestApp : TestApp() {
    val portal = FakePortal().apply { onCall = ::favFixture }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FavExtrasParseTest {
    private fun sortItems() = parseFavSortItems(JSONObject(SORT_ITEMS).getJSONObject("data")).items

    @Test fun articlesKeepRoutesAndDropBadItems() {
        val page = parseFavArticles(JSONObject(FAV_ARTICLES).getJSONObject("data"))
        assertEquals(listOf("9001", "8002"), page.items.map { it.opusId })
        assertEquals(listOf("dynamic:9001", "article:8002"), page.items.map { it.entry.id })
        val first = page.items[0].entry
        assertEquals("合成图文", first.title)
        assertEquals("作者甲", first.by)
        assertEquals("https://i0.hdslb.com/a.jpg", first.image)
        assertEquals("12赞 · 2026-12-01", first.info)
        assertTrue(page.more)
    }

    @Test fun coursesTopicsAndNotes() {
        val courses = parseFavCourses(JSONObject(FAV_COURSES).getJSONObject("data"))
        assertEquals(listOf(31L), courses.items.map { it.seasonId })
        assertEquals("https://www.bilibili.com/cheese/play/ss31", courses.items[0].entry.id)
        assertEquals("课程", courses.items[0].entry.by)
        assertTrue(courses.items[0].entry.info.startsWith("已完结 · 收藏于"))
        assertFalse(courses.more)

        val topics = parseFavTopics(JSONObject(FAV_TOPICS).getJSONObject("data"), 1)
        assertEquals(listOf(FavTopic(55, "合成话题")), topics.items)
        assertTrue(topics.more)
        assertFalse(parseFavTopics(JSONObject(FAV_TOPICS).getJSONObject("data"), 2).more)

        val drafts = parseFavNotes(JSONObject(DRAFT_NOTES).getJSONObject("data"), 1)
        assertEquals(listOf(71L), drafts.items.map { it.noteId })
        assertNull(drafts.items[0].route)
        assertFalse(drafts.more)
        val published = parseFavNotes(JSONObject(PUBLISHED_NOTES).getJSONObject("data"), 1).items.single()
        assertEquals("article:81", published.route)
        assertEquals("https://i0.hdslb.com/n.jpg", published.cover)
    }

    @Test fun sortItemsKeepTypesAndMovesMatchUpstreamTokens() {
        val items = sortItems()
        assertEquals(listOf("11:2", "12:2", "13:12"), items.map { it.token })
        val (up, upToken) = moveFavItem(items, 1, 0)!!
        assertEquals(listOf(12L, 11L, 13L), up.map { it.id })
        assertEquals("0:0:12:2", upToken)
        val (down, downToken) = moveFavItem(items, 0, 1)!!
        assertEquals(listOf(12L, 11L, 13L), down.map { it.id })
        assertEquals("12:2:11:2", downToken)
        assertEquals("13:12:12:2", moveFavItem(items, 1, 2)!!.second)
        assertNull(moveFavItem(items, 0, 3))
        assertNull(moveFavItem(items, 1, 1))
    }

    @Test fun defaultFolderNeverMoves() {
        val folders = listOf(Folder(1, "默认", 0, false), Folder(2, "乙", 0, false), Folder(3, "丙", 0, false))
        assertNull(moveFolder(folders, 1, 0))
        assertNull(moveFolder(folders, 0, 1))
        assertEquals(listOf(1L, 3L, 2L), moveFolder(folders, 1, 2)!!.map { it.id })
    }

    @Test fun appSignCoversGatewayCsrf() {
        val form = appSignedForm(mapOf("media_id" to 5L, "sort" to "0:0:11:2,11:2:12:2"), "mock-csrf", 1700000000)
        assertEquals("dfca71928277209b", form["appkey"])
        assertEquals("1700000000", form["ts"])
        assertEquals("ec2ddb6567072207f88ae0b7dfff9428", form["sign"])
        assertFalse(form.containsKey("csrf"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FavExtrasApiTest {
    @Test fun readsAndWritesUseTheSignedGateway() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::favFixture
        val notes = f.accounts.scoped(active) { favNotes(it, 1, true) }
        assertEquals("已发布的笔记", notes.items.single().title)
        assertEquals("/x/note/publish/list/user", f.calls.last().url.encodedPath)
        assertEquals("10", f.calls.last().url.queryParameter("ps"))
        assertEquals(listOf(31L), f.accounts.scoped(active) { favCourses(it, 1) }.items.map { it.seasonId })
        assertEquals("42", f.calls.last().url.queryParameter("mid"))

        f.accounts.scoped(active) { unfavCourse(it, 31) }
        assertEquals(mapOf("season_id" to "31", "csrf" to "mock-csrf"), f.calls.last().favFields())
        f.accounts.scoped(active) { unfavTopic(it, 55) }
        assertEquals(mapOf("topic_id" to "55", "csrf" to "mock-csrf"), f.calls.last().favFields())

        f.accounts.scoped(active) { sortFolders(it, listOf(1L, 3L, 2L)) }
        val folders = f.calls.last().favFields()
        assertEquals("/x/v3/fav/folder/sort", f.calls.last().url.encodedPath)
        assertEquals("1,3,2", folders["sort"])
        assertEquals("mock-csrf", folders["csrf"])
        assertTrue(folders["sign"]!!.matches(Regex("[0-9a-f]{32}")))

        f.accounts.scoped(active) { sortFavorites(it, 5, listOf("12:2:11:2")) }
        val sort = f.calls.last().favFields()
        assertEquals("5", sort["media_id"])
        assertEquals("12:2:11:2", sort["sort"])
        assertEquals("dfca71928277209b", sort["appkey"])
        assertThrows(IllegalArgumentException::class.java) {
            f.accounts.scoped(active) { sortFavorites(it, 5, listOf("bad")) }
        }

        f.accounts.scoped(active) { unfavOpus(it, "9001") }
        val call = f.calls.last()
        assertEquals("POST", call.method)
        assertEquals("/x/community/cosmo/interface/simple_action", call.url.encodedPath)
        assertEquals("mock-csrf", call.url.queryParameter("csrf"))
        val body = JSONObject(call.favText())
        assertEquals(4, body.getInt("action"))
        assertEquals("9001", body.getJSONObject("entity").getString("object_id_str"))
        assertEquals(2, body.getJSONObject("entity").getJSONObject("type").getInt("biz"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FavExtrasApp::class)
class FavExtrasEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as FavExtrasApp
    private val opened = mutableListOf<String>()
    private var closed = false

    private fun show(content: @androidx.compose.runtime.Composable (Open, () -> Unit) -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { content({ opened += it }, { closed = true }) }
            }
        }
    }

    private fun shown(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onNodeWithText(text)
    }

    private fun posts() = app.portal.calls.filter { it.method == "POST" }

    @Test fun feedAndConfirmationPublishOnMainLooper() {
        val feedOnMain = java.util.concurrent.atomic.AtomicReference<Boolean>()
        val doneOnMain = java.util.concurrent.atomic.AtomicReference<Boolean>()
        show { _, _ ->
            signedIn()?.let { active ->
                rememberFavFeed<Int>(active, 0, {
                    feedOnMain.set(Looper.myLooper() == Looper.getMainLooper())
                    it
                }) { _, _ -> FavPage(listOf(1, 2), false) }
                ConfirmWrite("确认操作", "测试内容", "提交", {}, {}) {
                    doneOnMain.set(Looper.myLooper() == Looper.getMainLooper())
                }
            }
        }
        shown("提交").performClick()
        rule.waitForMainCallback { feedOnMain.get() != null && doneOnMain.get() != null }
        assertEquals(true, feedOnMain.get())
        assertEquals(true, doneOnMain.get())
    }

    @Test fun topicRemovalOnlyAfterConfirmation() {
        show { open, back -> FavTopicsPage(open, back) }
        shown("# 合成话题").performClick()
        assertEquals("topic:55", opened.last())
        rule.onNodeWithContentDescription("移除").performSemanticsAction(SemanticsActions.OnClick)
        shown("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts().isEmpty())
        rule.onNodeWithContentDescription("移除").performSemanticsAction(SemanticsActions.OnClick)
        shown("取消收藏").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("# 合成话题").fetchSemanticsNodes().isEmpty() }
        val post = posts().single()
        assertEquals("/x/topic/fav/sub/cancel", post.url.encodedPath)
        assertEquals("55", post.favFields()["topic_id"])
    }

    @Test fun sortMovesAreSavedAfterConfirmation() {
        show { open, back -> FavSortPage("favSort:5", open, back) }
        shown("视频甲")
        rule.onNodeWithContentDescription("下移 视频甲").performSemanticsAction(SemanticsActions.OnClick)
        shown("已调整 1 次")
        assertTrue(posts().isEmpty())
        shown("保存排序").performClick()
        shown("保存").performClick()
        rule.waitForMainCallback { closed }
        val post = posts().single()
        assertEquals("/x/v3/fav/resource/sort", post.url.encodedPath)
        assertEquals("5", post.favFields()["media_id"])
        assertEquals("12:2:11:2", post.favFields()["sort"])
    }

    @Test fun notesOpenReaderAndPublishedNoteReadsNatively() {
        show { open, back -> FavNotesPage(open, back) }
        shown("草稿笔记").performClick()
        shown("在浏览器打开")
        assertTrue(rule.onAllNodesWithText("阅读全文").fetchSemanticsNodes().isEmpty())
        shown("返回笔记列表").performClick()
        shown("公开笔记").performClick()
        shown("已发布的笔记").performClick()
        shown("阅读全文").performClick()
        assertEquals("article:81", opened.last())
        assertTrue(posts().isEmpty())
    }

    @Test fun shortcutsOpenRoutes() {
        show { open, _ -> FavExtrasRow(open) }
        shown("收藏夹排序").performClick()
        assertEquals("favFolderSort", opened.last())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FavGuestApp::class)
class FavExtrasGuestTest {
    @get:Rule val rule = createComposeRule()

    @Test fun signedOutAsksToSignIn() {
        val app = RuntimeEnvironment.getApplication() as FavGuestApp
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { FavArticlesPage({}, {}) } }
        }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("请先登录").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(app.portal.calls.none { it.url.encodedPath.contains("/opus/feed/fav") })
    }
}
