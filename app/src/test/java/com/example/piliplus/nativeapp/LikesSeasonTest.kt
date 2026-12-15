package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.FormBody
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

// Batch 6: 点赞 / 三连 / 合集 / 选集面板 (video), 评论点赞点踩, 专栏点赞收藏, 音频排序 / 定时关闭 / 收藏.

private const val L_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val L_SEASON = """{"id":900,"title":"测试合集","cover":"//i0.hdslb.com/s.jpg","sections":[
 {"id":1,"title":"正片","episodes":[
  {"aid":16,"bvid":"BV1aa411c7aa","cid":160,"title":"第一集","attribute":8,
   "arc":{"pic":"//i0.hdslb.com/1.jpg","duration":65,"pubdate":1700000000,"stat":{"view":12345,"danmaku":6}}},
  {"aid":17,"bvid":"BV17x411w7KC","cid":170,"title":"第二集","pages":[{"cid":170},{"cid":171}]},
  {"bvid":"bad","cid":1,"title":"坏的"},
  {"aid":18,"bvid":"BV1cc411c7cc","page":{"cid":180},"title":"第三集"},
  {"aid":19,"bvid":"BV1ee411c7ee","title":"没有分集"}]},
 {"id":2,"title":"番外","episodes":[{"aid":20,"bvid":"BV1dd411c7dd","cid":200,"title":"番外一"}]},
 {"id":3,"title":"空","episodes":[]}]}"""

private val L_VIEW = """{"code":0,"data":{"aid":17,"bvid":"BV17x411w7KC","copyright":2,"stat":{"like":10},"ugc_season":$L_SEASON}}"""

private const val L_RELATION = """{"code":0,"data":{"like":false,"dislike":false,"coin":0,"favorite":false,"season_fav":false}}"""

private const val L_REPLIES = """{"code":0,"data":{"cursor":{"is_end":true,"all_count":2},"replies":[
 {"rpid":101,"like":12,"action":1,"member":{"mid":"7","uname":"甲"},"content":{"message":"已赞的评论"},
  "replies":[{"rpid":301,"action":2,"member":{"uname":"丙"},"content":{"message":"预览"}}]},
 {"rpid":102,"like":0,"action":0,"member":{"mid":"8","uname":"乙"},"content":{"message":"普通评论"}}]}}"""

private const val L_ARTICLE = """{"id":7,"title":"点赞专栏","author":{"mid":42,"name":"作者甲","face":""},
 "publish_time":1700000000,"stats":{"view":100,"like":6,"reply":3,"favorite":2},"dyn_id_str":"9001","type":0,
 "content":"<p>正文段落</p>"}"""

private fun Request.fields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

private fun Request.json(): JSONObject = JSONObject(Buffer().also { body!!.writeTo(it) }.readUtf8())

private fun settleAccounts(accounts: Accounts) {
    repeat(400) {
        if (accounts.state.value !is Identity.Checking) return
        Thread.sleep(25)
    }
    error("accounts did not settle")
}

private fun likesGuestApi(calls: MutableList<String>) = Bili { url ->
    calls.add(url)
    when {
        "/nav" in url -> L_NAV
        "/article/view" in url -> """{"code":0,"data":$L_ARTICLE}"""
        "/wbi/view?" in url -> L_VIEW
        "/reply/main?" in url -> """{"code":0,"data":{"cursor":{"is_end":true},"replies":[]}}"""
        else -> """{"code":-352}"""
    }.toByteArray()
}

private fun likesRoute(request: Request): String = when (request.url.encodedPath) {
    "/x/web-interface/nav" -> FakePortal.profile
    "/x/web-interface/archive/relation" -> L_RELATION
    "/x/web-interface/archive/like" -> """{"code":0,"data":{"toast":"点赞收到！"}}"""
    "/x/web-interface/archive/like/triple" -> """{"code":0,"data":{"like":true,"coin":true,"fav":true,"multiply":2}}"""
    "/x/v3/fav/season/fav", "/x/v3/fav/season/unfav" -> """{"code":0}"""
    "/x/v2/reply/main" -> L_REPLIES
    "/x/v2/reply/action", "/x/v2/reply/hate" -> """{"code":0}"""
    "/x/article/viewinfo" -> """{"code":0,"data":{"like":0,"favorite":true,"stats":{"like":6,"favorite":2}}}"""
    "/x/dynamic/feed/dyn/thumb" -> """{"code":0,"data":{}}"""
    "/x/article/favorites/add", "/x/article/favorites/del" -> """{"code":0}"""
    "/x/v3/fav/folder/created/list-all" -> """{"code":0,"data":{"list":[{"id":1,"title":"默认收藏夹","fav_state":0},{"id":0}]}}"""
    "/x/v3/fav/resource/batch-deal" -> """{"code":0,"data":{}}"""
    else -> """{"code":-352}"""
}

class LikesTestApp : TestApp() {
    val guestCalls = CopyOnWriteArrayList<String>()
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::likesRoute
    }
    override val accounts get() = portal.accounts
    override val api = likesGuestApi(guestCalls)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LikesSeasonParseTest {
    @Test fun seasonDropsBadEpisodesAndWalksAcrossSections() {
        val meta = parseVideoMeta(JSONObject(L_VIEW).getJSONObject("data"))
        assertEquals(17L, meta.aid)
        assertEquals(2, meta.copyright)
        assertEquals(10L, meta.likes)
        val season = meta.season!!
        assertEquals(900L, season.id)
        assertEquals("测试合集", season.title)
        assertEquals(listOf("正片", "番外"), season.sections.map { it.title })
        assertEquals(listOf("BV1aa411c7aa", "BV17x411w7KC", "BV1cc411c7cc", "BV1dd411c7dd"), season.episodes.map { it.bvid })
        val first = season.episodes.first()
        assertTrue(first.charging)
        assertEquals("https://i0.hdslb.com/1.jpg", first.cover)
        assertEquals(65L, first.duration)
        assertEquals(12345L, first.views)
        assertEquals(2, season.episodes[1].pages)
        assertEquals(180L, season.episodes[2].cid)
        assertEquals(-1L, season.episodes[2].views)

        assertEquals("BV1cc411c7cc", season.neighbor("BV17x411w7KC", 1)?.bvid)
        assertEquals("BV1dd411c7dd", season.neighbor("BV1cc411c7cc", 1)?.bvid)
        assertNull(season.neighbor("BV1aa411c7aa", -1))
        assertNull(season.neighbor("BV1dd411c7dd", 1))
        assertNull(season.neighbor("BV1zz411c7zz", 1))
        assertEquals(1, season.sectionOf("BV1dd411c7dd"))
        assertEquals(-1, season.sectionOf("BV1zz411c7zz"))
        assertTrue(season.contains("BV1aa411c7aa"))

        assertNull(parseUgcSeason(null))
        assertNull(parseUgcSeason(JSONObject("""{"id":1,"sections":[{"episodes":[{"bvid":"bad"}]}]}""")))
        val bare = parseVideoMeta(JSONObject("{}"))
        assertEquals(1, bare.copyright)
        assertEquals(-1L, bare.likes)
        assertNull(bare.season)

        val tabs = season.panelTabs()
        assertEquals(2, tabs.size)
        assertEquals("BV1aa411c7aa", tabs[0].items[0].key)
        assertEquals(listOf("P1 开头", "P2 结尾"), partPanelTabs(listOf(Part(1, "开头"), Part(2, "结尾"))).single().items.map { it.title })
    }

    @Test fun relationTripleAndLabels() {
        assertEquals(VideoRelation(liked = true, coins = 1, favorite = true, seasonFav = true),
            parseVideoRelation(JSONObject("""{"like":true,"coin":1,"favorite":true,"season_fav":true}""")))
        assertEquals(VideoRelation(liked = false, coins = 0, favorite = false, seasonFav = false), parseVideoRelation(JSONObject("{}")))
        assertEquals(TripleResult(like = true, coin = false, fav = true, multiply = 0),
            parseTriple(JSONObject("""{"like":true,"coin":false,"fav":true}""")))
        assertEquals("点赞", likeLabel(false, null))
        assertEquals("点赞", likeLabel(false, 0))
        assertEquals("已点赞 1.2万", likeLabel(true, 12345))
        assertEquals("赞", replyLikeLabel(false, 0))
        assertEquals("已赞 3", replyLikeLabel(true, 3))
        assertEquals("已经点过赞了", AccountFailure("请求未完成（65006）").likeReadable())
        assertEquals("请求未完成（1）", AccountFailure("请求未完成（1）").likeReadable())
    }

    @Test fun replyVotesIncludePinnedPreviewsAndRoot() {
        val votes = replyVotes(JSONObject(L_REPLIES).getJSONObject("data"))
        assertEquals(mapOf(101L to 1, 301L to 2, 102L to 0), votes)
        val thread = replyVotes(JSONObject("""{"root":{"rpid":5,"action":1},"replies":[{"rpid_str":"6","action":9},{"rpid":0,"action":1}]}"""))
        assertEquals(mapOf(5L to 1, 6L to 0), thread)
    }

    @Test fun articleStateAndAudioHelpers() {
        assertEquals(ArticleState(liked = true, favorite = false, likes = 6, favorites = -1),
            parseArticleState(JSONObject("""{"like":1,"stats":{"like":6}}""")))
        assertEquals("9001", parseArticle(JSONObject(L_ARTICLE), 7).dynId)
        assertEquals("", parseArticle(JSONObject(L_ARTICLE).put("dyn_id_str", "12a"), 7).dynId)

        assertEquals(listOf(0, 15, 30, 45, 60), sleepChoices(0))
        assertEquals(listOf(0, 15, 30, 45, 60, 90), sleepChoices(90))
        assertEquals(listOf("禁用", "15分钟", "60分钟", "1小时30分钟", "2小时"), listOf(0, 15, 60, 90, 120).map(::sleepLabel))

        val songs = (1L..5L).map { AudioSong(it, 42, "歌$it") }
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), arrangeAudio(songs, AudioOrder.REVERSE, 0).map { it.id })
        assertEquals(songs, arrangeAudio(songs, AudioOrder.NONE, 0))
        val shuffled = arrangeAudio(songs, AudioOrder.RANDOM, 77)
        assertEquals(songs.toSet(), shuffled.toSet())
        assertEquals(shuffled, arrangeAudio(songs, AudioOrder.RANDOM, 77))
        // Songs loaded later keep the earlier songs' relative places.
        val more = arrangeAudio(songs + AudioSong(6, 42, "歌6"), AudioOrder.RANDOM, 77).filter { it.id != 6L }
        assertEquals(shuffled, more)
        assertEquals(listOf("无序", "正序", "倒序", "随机"), AudioOrder.entries.map { it.label })
    }

    @Test fun queueReordersAndKeepsThePlayingSong() {
        val start = AudioSong(2, 42, "二")
        val queue = AudioQueue(start)
        queue.merge(AudioQueuePage(listOf(AudioSong(1, 42, "一"), AudioSong(2, 42, "二"), AudioSong(3, 42, "三")), more = true))
        assertEquals(listOf(1L, 2L, 3L), queue.items.map { it.id })
        queue.reorder(AudioOrder.REVERSE)
        assertEquals(listOf(3L, 2L, 1L), queue.items.map { it.id })
        assertEquals(1, queue.index)
        assertSame(start, queue.current)
        queue.merge(AudioQueuePage(listOf(AudioSong(4, 42, "四")), more = false))
        assertEquals(listOf(4L, 3L, 2L, 1L), queue.items.map { it.id })
        assertEquals(2L, queue.current.id)
        queue.remove(0)
        queue.reorder(AudioOrder.NORMAL)
        assertEquals(listOf(1L, 2L, 3L), queue.items.map { it.id })
        assertEquals(2L, queue.current.id)
        queue.reorder(AudioOrder.RANDOM)
        assertEquals(setOf(1L, 2L, 3L), queue.items.map { it.id }.toSet())
        assertEquals(2L, queue.current.id)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LikesSeasonApiTest {
    private fun portal(): Pair<FakePortal, Active> {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = ::likesRoute
        return f to active
    }

    @Test fun videoLikeTripleAndSeasonFields() {
        val (f, active) = portal()
        assertEquals(VideoRelation(liked = false, coins = 0, favorite = false, seasonFav = false),
            f.accounts.scoped(active) { videoRelation(it, 17) })
        assertEquals("GET", f.calls.last().method)
        assertEquals("17", f.calls.last().url.queryParameter("aid"))

        f.accounts.scoped(active) { likeVideo(it, 17, true) }
        assertEquals("/x/web-interface/archive/like", f.calls.last().url.encodedPath)
        assertEquals(mapOf("aid" to "17", "like" to "1", "csrf" to "mock-csrf"), f.calls.last().fields())
        f.accounts.scoped(active) { likeVideo(it, 17, false) }
        assertEquals("2", f.calls.last().fields()["like"])

        assertEquals(TripleResult(like = true, coin = true, fav = true, multiply = 2), f.accounts.scoped(active) { tripleVideo(it, 17) })
        val triple = f.calls.last()
        assertEquals("POST", triple.method)
        assertEquals("/x/web-interface/archive/like/triple", triple.url.encodedPath)
        assertEquals("17", triple.fields()["aid"])
        assertEquals("web_normal", triple.fields()["source"])
        assertEquals("mock-csrf", triple.fields()["csrf"])

        f.accounts.scoped(active) { subscribeSeason(it, 900, true) }
        assertEquals("/x/v3/fav/season/fav", f.calls.last().url.encodedPath)
        assertEquals(mapOf("platform" to "web", "season_id" to "900", "csrf" to "mock-csrf"), f.calls.last().fields())
        f.accounts.scoped(active) { subscribeSeason(it, 900, false) }
        assertEquals("/x/v3/fav/season/unfav", f.calls.last().url.encodedPath)
        assertThrows(IllegalArgumentException::class.java) { f.accounts.scoped(active) { likeVideo(it, 0, true) } }
    }

    @Test fun signedRepliesCarryVotesAndFallBackToPages() {
        val (f, active) = portal()
        val voted = f.accounts.scoped(active) { signedReplies(it, 17, 1, ReplySort.HOT) }
        assertEquals(listOf(101L, 102L), voted.value.replies.map { it.id })
        assertEquals(1, voted.actions[101L])
        assertEquals("GET", f.calls.last().method)
        assertEquals("3", f.calls.last().url.queryParameter("mode"))

        f.onCall = {
            when (it.url.encodedPath) {
                "/x/v2/reply/main" -> """{"code":-412}"""
                "/x/v2/reply" -> """{"code":0,"data":{"page":{"num":1,"size":20,"count":1},"replies":[{"rpid":7,"action":1,"member":{"uname":"丁"},"content":{"message":"分页"}}]}}"""
                else -> """{"code":-352}"""
            }
        }
        val paged = f.accounts.scoped(active) { signedReplies(it, 17, 1, ReplySort.NEW) }
        assertEquals(listOf(7L), paged.value.replies.map { it.id })
        assertEquals(1, paged.actions[7L])
        assertNull(paged.value.next)

        f.onCall = ::likesRoute
        f.accounts.scoped(active) { likeReply(it, 17, 1, 101, false) }
        assertEquals("/x/v2/reply/action", f.calls.last().url.encodedPath)
        assertEquals(mapOf("type" to "1", "oid" to "17", "rpid" to "101", "action" to "0", "csrf" to "mock-csrf"), f.calls.last().fields())
        f.accounts.scoped(active) { hateReply(it, 17, 12, 102, true) }
        assertEquals("/x/v2/reply/hate", f.calls.last().url.encodedPath)
        assertEquals(mapOf("type" to "12", "oid" to "17", "rpid" to "102", "action" to "1", "csrf" to "mock-csrf"), f.calls.last().fields())
    }

    @Test fun articleAndAudioWrites() {
        val (f, active) = portal()
        val state = f.accounts.scoped(active) { articleState(it, 7) }
        assertEquals(ArticleState(liked = false, favorite = true, likes = 6, favorites = 2), state)
        assertEquals("7", f.calls.last().url.queryParameter("id"))

        f.accounts.scoped(active) { likeArticle(it, 7, "9001", true) }
        val thumb = f.calls.last()
        assertEquals("/x/dynamic/feed/dyn/thumb", thumb.url.encodedPath)
        assertEquals("mock-csrf", thumb.url.queryParameter("csrf"))
        assertEquals("9001", thumb.json().getString("dyn_id_str"))
        assertEquals(1, thumb.json().getInt("up"))

        f.onCall = { """{"code":0}""" }
        f.accounts.scoped(active) { likeArticle(it, 7, "", false) }
        assertEquals("/x/article/like", f.calls.last().url.encodedPath)
        assertEquals(mapOf("id" to "7", "type" to "2", "csrf" to "mock-csrf"), f.calls.last().fields())
        f.accounts.scoped(active) { favArticle(it, 7, true) }
        assertEquals("/x/article/favorites/add", f.calls.last().url.encodedPath)

        f.onCall = ::likesRoute
        val folders = f.accounts.scoped(active) { audioFolders(it, 7) }
        assertEquals(listOf(1L), folders.map { it.id })
        assertEquals("12", f.calls.last().url.queryParameter("type"))
        assertEquals("7", f.calls.last().url.queryParameter("rid"))
        f.accounts.scoped(active) { changeAudioFolders(it, 7, setOf(1), emptySet()) }
        assertEquals(mapOf("resources" to "7:12", "add_media_ids" to "1", "del_media_ids" to "", "csrf" to "mock-csrf"),
            f.calls.last().fields())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LikesTestApp::class)
class LikesSeasonEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as LikesTestApp
    private val opened = CopyOnWriteArrayList<String>()

    private fun show(content: @Composable () -> Unit) {
        settleAccounts(app.accounts)
        assertTrue(app.accounts.state.value is Identity.Signed)
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } } }
    }

    private fun shown(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onAllNodesWithText(text).onFirst()
    }

    private fun enabled(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        return rule.onAllNodes(hasText(text) and isEnabled()).onFirst()
    }

    private fun click(text: String) { shown(text).performSemanticsAction(SemanticsActions.OnClick) }
    private fun posts() = app.portal.calls.filter { it.method == "POST" }
    private fun waitPosts(count: Int) = rule.waitUntil(UI_WAIT) { posts().size >= count }

    @Test fun likeSendsOnTapAndTripleWaitsForConfirm() {
        show { VideoLikeButton(17, 10, { opened += it }) }
        enabled("点赞 10")
        assertTrue(app.portal.calls.any { it.url.encodedPath == "/x/web-interface/archive/relation" })
        assertTrue(posts().isEmpty())
        enabled("点赞 10").performSemanticsAction(SemanticsActions.OnClick)
        shown("已点赞 11")
        val like = posts().single()
        assertEquals("/x/web-interface/archive/like", like.url.encodedPath)
        assertEquals("1", like.fields()["like"])

        enabled("已点赞 11").performSemanticsAction(SemanticsActions.OnLongClick)
        shown("一键三连？")
        click("取消")
        rule.waitForIdle()
        assertEquals(1, posts().size)
        enabled("已点赞 11").performSemanticsAction(SemanticsActions.OnLongClick)
        click("三连")
        waitPosts(2)
        assertEquals("/x/web-interface/archive/like/triple", posts().last().url.encodedPath)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("一键三连？").fetchSemanticsNodes().isEmpty() }
        shown("已点赞 11")
        // Fully 三连-ed now: a long press only says so.
        enabled("已点赞 11").performSemanticsAction(SemanticsActions.OnLongClick)
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("一键三连？").fetchSemanticsNodes().isEmpty())
        assertEquals(2, posts().size)
    }

    @Test fun seasonBarOpensPanelSubscribesOnConfirmAndPicks() {
        val season = parseUgcSeason(JSONObject(L_SEASON))!!
        var picked = ""
        show { SeasonBar(season, "BV17x411w7KC") { picked = it } }
        shown("合集：测试合集")
        shown("2/3")
        click("合集：测试合集")
        shown("第一集")
        shown("充电专属")
        shown("番外")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("共 2 P", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("跳至当前").assertExists()
        click("订阅")
        shown("订阅合集？")
        assertTrue(posts().isEmpty())
        click("确定")
        shown("取消订阅")
        val fav = posts().single()
        assertEquals("/x/v3/fav/season/fav", fav.url.encodedPath)
        assertEquals("900", fav.fields()["season_id"])
        click("倒序")
        shown("顺序")
        click("第三集")
        rule.waitUntil(UI_WAIT) { picked.isNotEmpty() }
        assertEquals("BV1cc411c7cc", picked)
    }

    @Test fun commentsShowAccountVotesAndToggle() {
        show { ReplyList(17, 1, { opened += it }) }
        shown("已赞的评论")
        shown("已赞 12")
        assertTrue(app.guestCalls.none { "/reply/main?" in it })
        assertTrue(posts().isEmpty())
        click("已赞 12")
        shown("赞 11")
        val like = posts().single()
        assertEquals("/x/v2/reply/action", like.url.encodedPath)
        assertEquals(mapOf("type" to "1", "oid" to "17", "rpid" to "101", "action" to "0", "csrf" to "mock-csrf"), like.fields())
        rule.onAllNodesWithText("踩")[1].performSemanticsAction(SemanticsActions.OnClick)
        shown("已踩")
        waitPosts(2)
        assertEquals("/x/v2/reply/hate", posts().last().url.encodedPath)
        assertEquals("102", posts().last().fields()["rpid"])
    }

    @Test fun articleLikesOnTapAndUnfavouritesOnConfirm() {
        show { ArticlePage("article:7", { opened += it }, {}) }
        shown("正文段落")
        enabled("已收藏 2")
        enabled("点赞 6").performSemanticsAction(SemanticsActions.OnClick)
        shown("已点赞 7")
        val thumb = posts().single()
        assertEquals("/x/dynamic/feed/dyn/thumb", thumb.url.encodedPath)
        assertEquals("9001", thumb.json().getString("dyn_id_str"))

        enabled("已收藏 2").performSemanticsAction(SemanticsActions.OnClick)
        shown("取消收藏这篇专栏？")
        assertEquals(1, posts().size)
        click("确定")
        shown("收藏 1")
        assertEquals("/x/article/favorites/del", posts().last().url.encodedPath)
        assertEquals("7", posts().last().fields()["id"])
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = AudioTestApp::class, qualifiers = "w411dp-h850dp")
class AudioToolsEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as AudioTestApp
    private val opened = CopyOnWriteArrayList<String>()

    // Nothing here waits on playback, so lookups do not advance the main looper's clock, as in
    // AudioEntryTest's own lookups on the same page. Advancing it on every poll let Media3 and its
    // session keep posting work while Espresso waited for the page to go idle.
    private fun shown(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onAllNodesWithText(text).onFirst()
    }

    private fun click(text: String) { shown(text).performSemanticsAction(SemanticsActions.OnClick) }

    @Test fun sortTimerAndFavourite() {
        settleAccounts(app.accounts)
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { AudioPage("audio:7", { opened += it }, {}) } } }
        shown("下一首歌")
        shown("上一首歌")
        click("排序 · 正序")
        click("倒序")
        shown("排序 · 倒序")
        rule.waitUntil(UI_WAIT) {
            val next = rule.onAllNodesWithText("下一首歌").fetchSemanticsNodes().firstOrNull()
            val previous = rule.onAllNodesWithText("上一首歌").fetchSemanticsNodes().firstOrNull()
            next != null && previous != null && next.boundsInRoot.top < previous.boundsInRoot.top
        }

        click("定时关闭")
        shown("额外等待音频播放完毕")
        click("15分钟")
        shown("定时 15分钟")

        click("收藏")
        shown("请先登录")
        click("去登录")
        assertEquals("login", opened.last())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ArticleApp::class)
class ArticleActionsGuestTest {
    @get:Rule val rule = createComposeRule()

    @Test fun signedOutAsksToLogIn() {
        val app = RuntimeEnvironment.getApplication() as ArticleApp
        val opened = mutableListOf<String>()
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { ArticlePage("article:7", { opened += it }, {}) } } }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("点赞 6").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("点赞 6").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("请先登录").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("去登录").performClick()
        assertEquals(listOf("login"), opened)
    }
}
