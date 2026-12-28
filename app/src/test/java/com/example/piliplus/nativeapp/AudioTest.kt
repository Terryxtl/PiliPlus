package com.example.piliplus.nativeapp

import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

private const val AUDIO_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val AUDIO_SONG = """{"code":0,"msg":"success","data":{"id":7,"uid":42,"uname":"音频作者","author":"演唱者",
 "title":"测试音频","cover":"http://i0.hdslb.com/au.jpg","intro":"音频简介","duration":65,"passtime":1700000000,
 "bvid":"BV17x411w7KC","statistic":{"sid":7,"play":12345,"collect":1,"comment":3,"share":0}}}"""

private const val AUDIO_URL = """{"code":0,"msg":"success","data":{"sid":7,"type":1,"cdns":[
 "https://evil.example.org/30216.m4a","http://upos-sz-mirrorkodo.bilivideo.com/ugaxcode/30216.m4a"]}}"""

private const val AUDIO_UPPER = """{"code":0,"data":{"totalSize":3,"pageSize":20,"data":[
 {"id":6,"uid":42,"title":"上一首歌","uname":"音频作者","duration":30,"ctime":1700000000000},
 {"id":7,"uid":42,"title":"测试音频的旧标题"},
 {"id":8,"uid":42,"title":"下一首歌","statistic":{"play":5}},
 {"id":0,"title":"无编号"}]}}"""

private const val MUSIC = """{"code":0,"data":{"music_title":"测试音乐","origin_artist":"原唱者","album":"专辑名",
 "music_source":"","music_publish":"2024-01-01","music_rank":"热歌榜第1名","mv_aid":17,"mv_cid":19,"mv_bvid":"BV17x411w7KC",
 "mv_cover":"//i0.hdslb.com/m.jpg","wish_count":5,"wish_listen":false,"listen_pv":20000,"music_relation":2,
 "artists_list":[{"mid":42,"name":"歌手甲","identity":"演唱"},{"mid":0,"name":"作曲乙","identity":"作曲"},{"name":""}],
 "hot_song_heat":{"last_heat":900,"song_heat":[{"date":1700172800,"heat":900},{"date":1700086400,"heat":300},{"date":1700000000,"heat":100}]},
 "music_comment":{"state":0,"nums":3,"oid":555,"page_type":47},"flow_attr":{"no_share":false,"no_comment":false}}}"""

private const val MUSIC_VIDEOS = """{"code":0,"data":{"list":[
 {"aid":17,"bvid":"BV17x411w7KC","title":"使用这首歌的视频","cover":"//i0.hdslb.com/v.jpg","up_nick_name":"视频作者","mid":9,"play":15000},
 {"bvid":"bad","title":"无效"}]}}"""

private fun audioApi(calls: MutableList<String>) = Bili { url ->
    calls.add(url)
    when {
        "/nav" in url -> AUDIO_NAV
        "/song/info?" in url -> AUDIO_SONG
        "/web/url?" in url -> AUDIO_URL
        "/song/upper?" in url -> AUDIO_UPPER
        "/bgm/detail?" in url -> MUSIC
        "/bgm/recommend_list?" in url -> MUSIC_VIDEOS
        else -> """{"code":-352}"""
    }.toByteArray()
}

private fun Request.formFields(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

private fun settle(accounts: Accounts) {
    repeat(400) {
        if (accounts.state.value !is Identity.Checking) return
        Thread.sleep(25)
    }
    error("accounts did not settle")
}

/** Guest app: synthetic JSON, local media fixtures and a signed-out portal. */
class AudioTestApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    var active: ExoPlayer? = null
    var last: Stream? = null
    val portal = FakePortal().apply { onCall = { """{"code":-101}""" } }
    override val accounts get() = portal.accounts
    override val api = audioApi(calls)
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this).setClock(androidx.media3.common.util.Clock.DEFAULT).build().also { active = it }
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item).also {
        assertSame("Media source delivered off the player thread", active!!.applicationLooper, Looper.myLooper())
        last = stream
    }
}

/** Signed-in app for 点赞 (wish). */
class MusicSignedApp : TestApp() {
    val guestCalls = CopyOnWriteArrayList<String>()
    @Volatile var wishReply = """{"code":0}"""
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = {
            when (it.url.encodedPath) {
                "/x/web-interface/nav" -> FakePortal.profile
                "/x/copyright-music-publicity/bgm/detail" -> MUSIC
                "/x/copyright-music-publicity/bgm/wish/update" -> wishReply
                else -> """{"code":-352}"""
            }
        }
    }
    override val accounts get() = portal.accounts
    override val api = audioApi(guestCalls)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioParseTest {
    @Test fun routesAreStrict() {
        assertEquals(7L, audioId("audio:7"))
        for (bad in listOf("audio:", "audio:0", "audio:-1", "audio:7x", "audio:7:1", "au7", "music:7", "audio:99999999999999999999"))
            assertNull(bad, audioId(bad))
        assertEquals("MA436038343856245020", musicId("music:MA436038343856245020"))
        for (bad in listOf("music:", "music:a/b", "music:a b", "audio:7", "music:" + "x".repeat(65)))
            assertNull(bad, musicId(bad))
    }

    @Test fun songAndQueueParsingDropsBadItems() {
        val song = JSONObject(AUDIO_SONG).getJSONObject("data").audioSong()!!
        assertEquals(AudioSong(7, 42, "测试音频", "https://i0.hdslb.com/au.jpg", "音频作者", "音频简介", 65, 12345, 3,
            1700000000, "BV17x411w7KC"), song)
        assertEquals("audio:7", song.route)
        assertEquals("https://www.bilibili.com/audio/au7", song.shareUrl)
        assertNull(JSONObject("""{"id":9,"bvid":"bad"}""").audioSong()!!.bvid)
        assertNull(JSONObject("""{"id":0,"title":"x"}""").audioSong())

        val page = parseAudioQueue(JSONObject(AUDIO_UPPER).getJSONObject("data"), 1, 20)
        assertEquals(listOf(6L, 7L, 8L), page.items.map { it.id })
        assertFalse(page.more)
        assertEquals(1700000000L, page.items[0].published)
        assertEquals(-1L, page.items[0].plays)
        assertTrue(parseAudioQueue(JSONObject("""{"totalSize":45,"data":[{"id":1}]}"""), 1, 20).more)
        assertFalse(parseAudioQueue(JSONObject("""{"totalSize":45,"data":[]}"""), 1, 20).more)
    }

    @Test fun streamTakesOnlyAllowedHosts() {
        assertEquals("https://upos-sz-mirrorkodo.bilivideo.com/ugaxcode/30216.m4a",
            parseAudioStream(JSONObject(AUDIO_URL).getJSONObject("data")))
        assertThrows(IOException::class.java) {
            parseAudioStream(JSONObject("""{"type":1,"cdns":["https://evil.example.org/a.m4a","ftp://x.bilivideo.com/a"]}"""))
        }
        val preview = assertThrows(IOException::class.java) {
            parseAudioStream(JSONObject("""{"type":-1,"cdns":["https://a.bilivideo.com/a.m4a"]}"""))
        }
        assertTrue(preview.message!!.contains("试听"))
        assertTrue(allowedAudio("https://upos-hz-mirrorakam.akamaized.net/a.m4a"))
        assertFalse(allowedAudio("https://other.akamaized.net/a.m4a"))
        assertFalse(allowedAudio("https://user:pw@a.bilivideo.com/a.m4a"))
    }

    @Test fun playModesFollowUpstream() {
        assertEquals(2, audioNext(1, 3, AudioMode.PAUSE, manual = true))
        assertNull(audioNext(2, 3, AudioMode.CYCLE, manual = true))
        assertNull(audioNext(1, 3, AudioMode.PAUSE, manual = false))
        assertEquals(2, audioNext(1, 3, AudioMode.ORDER, manual = false))
        assertNull(audioNext(2, 3, AudioMode.ORDER, manual = false))
        assertEquals(1, audioNext(1, 3, AudioMode.SINGLE, manual = false))
        assertEquals(0, audioNext(2, 3, AudioMode.CYCLE, manual = false))
        assertEquals(0, audioNext(0, 1, AudioMode.CYCLE, manual = false))
        assertNull(audioNext(0, 0, AudioMode.ORDER, manual = false))
        assertEquals(AudioMode.ORDER, AudioMode.of(9))
        assertEquals(listOf("播完暂停", "顺序播放", "单个循环", "列表循环"), AudioMode.entries.map { it.label })
        assertEquals("1:05", audioClock(65))
        assertEquals("1:01:01", audioClock(3661))
        assertEquals("1.2万", audioCount(12345))
    }

    @Test fun queueMergesSelectsAndRemoves() {
        val start = AudioSong(7, 42, "测试音频")
        val queue = AudioQueue(start)
        assertEquals(1, queue.wanted)
        queue.merge(parseAudioQueue(JSONObject(AUDIO_UPPER).getJSONObject("data"), 1, 20))
        assertEquals(listOf(6L, 7L, 8L), queue.items.map { it.id })
        assertEquals(1, queue.index)
        assertSame(start, queue.current)
        queue.select(2)
        assertEquals(8L, queue.current.id)
        queue.remove(2)
        assertEquals(3, queue.items.size)
        queue.remove(0)
        assertEquals(listOf(7L, 8L), queue.items.map { it.id })
        assertEquals(8L, queue.current.id)
        assertEquals(1, queue.index)

        // The playing song is not on the first page: it stays first, later songs follow without duplicates.
        val other = AudioQueue(AudioSong(99, 42, "别的歌"))
        other.merge(AudioQueuePage(listOf(AudioSong(1, 42, "一"), AudioSong(2, 42, "二")), more = true))
        assertEquals(listOf(99L, 1L, 2L), other.items.map { it.id })
        other.select(2)
        assertEquals(2, other.wanted)
        other.merge(AudioQueuePage(listOf(AudioSong(2, 42, "二"), AudioSong(3, 42, "三")), more = false))
        assertEquals(listOf(99L, 1L, 2L, 3L), other.items.map { it.id })
        assertFalse(other.more)

        val lone = AudioQueue(AudioSong(5, 0, "无上传者"))
        assertEquals(0, lone.wanted)
        assertFalse(lone.more)
    }

    @Test fun musicDetailParsing() {
        val detail = parseMusicDetail("MA1", JSONObject(MUSIC).getJSONObject("data"))
        assertEquals("测试音乐", detail.title)
        assertEquals("https://i0.hdslb.com/m.jpg", detail.cover)
        assertEquals("BV17x411w7KC", detail.mvBvid)
        assertEquals(listOf(MusicArtist("歌手甲", "演唱", 42), MusicArtist("作曲乙", "作曲", 0)), detail.artists)
        assertEquals(listOf(100L, 300L, 900L), detail.trend.map { it.heat })
        assertEquals(900L, detail.heat)
        assertEquals(20000L, detail.plays)
        assertEquals(2L, detail.relations)
        assertEquals(555L, detail.commentOid)
        assertEquals(47, detail.commentType)
        assertEquals(5, detail.wishCount)
        assertFalse(detail.wished)
        assertEquals("", detail.source)
        assertEquals("https://music.bilibili.com/h5/music-detail?music_id=MA1", detail.shareUrl)

        val bare = parseMusicDetail("MA2", JSONObject("""{"music_title":"只有标题","mv_cid":0,"mv_bvid":"BV17x411w7KC"}"""))
        assertNull(bare.mvBvid)
        assertNull(bare.heat)
        assertEquals(47, bare.commentType)
        assertTrue(bare.trend.isEmpty())
        assertThrows(IOException::class.java) { parseMusicDetail("MA3", JSONObject("""{"music_title":""}""")) }

        val videos = parseMusicVideos(JSONObject(MUSIC_VIDEOS).getJSONObject("data"))
        assertEquals(listOf(Entry("BV17x411w7KC", "使用这首歌的视频", "https://i0.hdslb.com/v.jpg", "视频作者", "9", "1.5万 播放")), videos)
    }

    @Test fun guestCallsUseExpectedEndpoints() {
        val calls = CopyOnWriteArrayList<String>()
        val api = audioApi(calls)
        assertEquals("测试音频", api.audioSong(7).title)
        assertTrue(calls.last().startsWith("https://www.bilibili.com/audio/music-service-c/web/song/info?") && "sid=7" in calls.last())
        api.audioStream(7)
        assertTrue(calls.last().startsWith("https://www.bilibili.com/audio/music-service-c/web/url?") && "sid=7" in calls.last())
        assertEquals(3, api.audioQueue(42, 1).items.size)
        assertTrue(calls.last().startsWith("https://api.bilibili.com/audio/music-service/web/song/upper?"))
        assertTrue("uid=42" in calls.last() && "pn=1" in calls.last() && "ps=20" in calls.last())
        assertEquals("测试音乐", api.musicDetail("MA1").title)
        assertTrue("/x/copyright-music-publicity/bgm/detail?" in calls.last() && "music_id=MA1" in calls.last() &&
            "relation_from=bgm_page" in calls.last())
        assertEquals(1, api.musicVideos("MA1").size)
        assertTrue("music_id=MA1" in calls.last())
        assertTrue(MUSIC_DETAIL in MUSIC_SIGNED_PATHS)
        assertThrows(IllegalArgumentException::class.java) { api.audioSong(0) }
        assertThrows(IllegalArgumentException::class.java) { api.musicDetail("a/b") }
        assertThrows(IllegalArgumentException::class.java) { api.audioQueue(0, 1) }
    }

    @Test fun wishWritesThroughSignedGateway() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { if (it.url.encodedPath.endsWith("/bgm/detail")) MUSIC else """{"code":0}""" }
        val detail = f.accounts.scoped(active) { musicDetail(it, "MA1") }
        assertEquals("测试音乐", detail.title)
        assertTrue(f.calls.none { it.method == "POST" })
        assertEquals("MA1", f.calls.last().url.queryParameter("music_id"))

        f.accounts.scoped(active) { musicWish(it, "MA1", wished = false) }
        val post = f.calls.last()
        assertEquals("POST", post.method)
        assertEquals("/x/copyright-music-publicity/bgm/wish/update", post.url.encodedPath)
        assertEquals(mapOf("music_id" to "MA1", "state" to "1", "csrf" to "mock-csrf"), post.formFields())
        f.accounts.scoped(active) { musicWish(it, "MA1", wished = true) }
        assertEquals("2", f.calls.last().formFields()["state"])

        f.onCall = { """{"code":12345,"message":"失败"}""" }
        assertThrows(AccountFailure::class.java) { f.accounts.scoped(active) { musicWish(it, "MA1", false) } }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = AudioTestApp::class, qualifiers = "w411dp-h850dp")
class AudioEntryTest {
    // A suspended fetch must deliver its result on the Compose scheduler, not inline on the IO worker.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createComposeRule(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = RuntimeEnvironment.getApplication() as AudioTestApp
    private val opened = CopyOnWriteArrayList<String>()

    private fun show(content: @Composable () -> Unit) {
        settle(app.accounts)
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { content() } } }
    }

    private fun shown(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onAllNodesWithText(text).onFirst()
    }

    private fun click(text: String) { shown(text).performSemanticsAction(SemanticsActions.OnClick) }

    private fun waitCalls(what: String, done: () -> Boolean) {
        // Media3 and the stream request hand results back through the main looper, as the first-load wait does.
        try {
            rule.waitUntil(UI_WAIT) {
                shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
                rule.waitForIdle()
                done()
            }
        }
        catch (e: ComposeTimeoutException) {
            throw AssertionError("No $what. Calls: ${app.calls.toList()} " + rule.onRoot().printToString(), e)
        }
    }

    private fun streamsFor(id: Long) = app.calls.count { "/web/url?" in it && "sid=$id&" in "$it&" }

    @Test fun playerQueueAndModes() {
        val attached = androidx.compose.runtime.mutableStateOf(true)
        show { if (attached.value) AudioPage("audio:7", { opened += it }, {}) }
        shown("测试音频")
        shown("下一首歌")
        shown("上一首歌")
        assertTrue(rule.onAllNodesWithText("无编号").fetchSemanticsNodes().isEmpty())
        // The playing song keeps the full details instead of the list's older title.
        assertTrue(rule.onAllNodesWithText("测试音频的旧标题").fetchSemanticsNodes().isEmpty())
        assertTrue(app.calls.any { "/song/upper?" in it && "uid=42" in it && "pn=1" in it })

        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            app.active?.playbackState == Player.STATE_READY
        }
        assertEquals(listOf("https://upos-sz-mirrorkodo.bilivideo.com/ugaxcode/30216.m4a"), app.last!!.urls)
        val player = app.active!!
        rule.runOnIdle { assertFalse(player.playWhenReady) }
        click("播放")
        rule.waitForMainCallback { player.playWhenReady }
        rule.runOnIdle { player.pause() }

        click("下一首")
        waitCalls("stream for song 8") { streamsFor(8) >= 1 }
        val loads8 = streamsFor(8)
        val loads7 = streamsFor(7)

        // Remove 上一首歌 (the first row); the playing song stays selected.
        rule.onAllNodesWithContentDescription("移出播放列表")[0].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("上一首歌").fetchSemanticsNodes().isEmpty() }
        assertEquals(loads8, streamsFor(8))
        click("上一首")
        waitCalls("stream for song 7 again") { streamsFor(7) > loads7 }

        click("顺序播放")
        click("列表循环")
        rule.waitForMainCallback { app.prefs.getInt("audioPlayMode", -1) == AudioMode.CYCLE.ordinal }
        shown("列表循环")

        click("简介")
        shown("音频简介")
        click("看MV")
        assertEquals("BV17x411w7KC", opened.last())
        click("音频作者  ›")
        assertEquals("user:42", opened.last())
        rule.onNodeWithContentDescription("分享音频").assertExists()
        rule.runOnIdle { attached.value = false }
        rule.runOnIdle {
            assertTrue(player.isReleased)
            assertNull(AudioHub.session)
        }
    }

    @Test fun invalidAudioRoute() {
        show { AudioPage("audio:abc", { opened += it }, {}) }
        shown("无效的音频链接")
        assertTrue(app.calls.none { "/audio/" in it })
    }

    @Test fun musicDetailTabsAndSignedOutWish() {
        show { MusicPage("music:MA1", { opened += it }, {}) }
        shown("测试音乐")
        shown("发行日期：2024-01-01")
        shown("原唱：原唱者\n专辑：专辑名")
        shown("演唱: 歌手甲")
        rule.onNodeWithContentDescription("热度趋势图").assertExists()
        click("演唱: 歌手甲")
        assertEquals("user:42", opened.last())
        click("看MV")
        assertEquals("BV17x411w7KC", opened.last())

        click("点赞 5")
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("点赞这首音乐？").fetchSemanticsNodes().isEmpty())

        click("使用稿件量 ›")
        shown("使用这首歌的视频")
        assertTrue(rule.onAllNodesWithText("无效").fetchSemanticsNodes().isEmpty())
        click("使用这首歌的视频")
        assertEquals("BV17x411w7KC", opened.last())
        assertTrue(app.calls.any { "/bgm/recommend_list?" in it && "music_id=MA1" in it })
        rule.onNodeWithContentDescription("分享音乐").assertExists()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MusicSignedApp::class, qualifiers = "w411dp-h850dp")
class MusicSignedTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as MusicSignedApp

    private fun shown(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onAllNodesWithText(text).onFirst()
    }

    private fun click(text: String) { shown(text).performSemanticsAction(SemanticsActions.OnClick) }
    private fun posts() = app.portal.calls.filter { it.method == "POST" }

    private fun show() {
        settle(app.accounts)
        assertTrue(app.accounts.state.value is Identity.Signed)
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { MaterialTheme { MusicPage("music:MA1", {}, {}) } } }
    }

    @Test fun wishIsSentOnlyAfterConfirm() {
        show()
        shown("测试音乐")
        // The signed-in read goes through the account gateway, not the guest client.
        assertTrue(app.portal.calls.any { it.method == "GET" && it.url.encodedPath == "/x/copyright-music-publicity/bgm/detail" })
        assertTrue(app.guestCalls.none { "/bgm/detail?" in it })

        click("点赞 5")
        shown("点赞这首音乐？")
        click("取消")
        rule.waitForIdle()
        assertTrue(posts().isEmpty())

        click("点赞 5")
        click("确定")
        shown("已点赞 6")
        val post = posts().single()
        assertEquals("/x/copyright-music-publicity/bgm/wish/update", post.url.encodedPath)
        assertEquals(mapOf("music_id" to "MA1", "state" to "1", "csrf" to "mock-csrf"), post.formFields())
    }

    @Test fun wishFailureShowsReasonAndDoesNotRetry() {
        app.wishReply = """{"code":12345,"message":"失败"}"""
        show()
        click("点赞 5")
        click("确定")
        shown("请求未完成（12345），请刷新确认结果")
        rule.waitForIdle()
        assertEquals(1, posts().size)
        shown("点赞 5")
    }
}
