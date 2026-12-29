package com.example.piliplus.nativeapp

import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList
import java.io.IOException
import java.util.concurrent.TimeUnit

private val variants = STREAM.replaceFirst("\"video\":[", """"video":[
    {"codecs":"av01.0.08M.08","id":32,"baseUrl":"https://example.org/av1/32.mp4"},
    {"codecs":"hev1.1.6","id":32,"base_url":"https://example.org/hevc/32.mp4"},
    {"codecs":"hvc1.1.6","id":32,"base_url":"https://example.org/duplicate/32.mp4"},
    {"codecs":"hvc1","id":64,"is_drm":1,"base_url":"https://example.org/forbidden/32.mp4"},
    {"codecs":"av01","id":80,"base_url":"https://example.org/vip/32.mp4"},
    {"codecs":"dvh1","id":120,"base_url":"https://example.org/dv/32.mp4"},""")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class PlaybackExpansionTest {
    @Test fun restrictedAndUnsupportedTracksNeverAppearAndQualityFallbackKeepsAudio() {
        val stream = JSONObject(variants).playable(120, VideoCodec.entries.toSet())
        assertEquals(listOf(16, 32), stream.options)
        assertEquals(VideoCodec.AVC, stream.videoCodec)
        assertEquals(listOf(VideoCodec.AVC, VideoCodec.HEVC, VideoCodec.AV1),
            stream.videoTracks.filter { it.id == 32 }.map { it.codec })
        assertEquals(VideoCodec.HEVC, VideoCodec.from("hvc1.1.6"))
        val av1 = stream.select(32, 1, VideoCodec.AV1)
        assertEquals("https://example.org/av1/32.mp4", av1.urls.single())
        assertEquals("https://example.org/30216.m4a", av1.audio)
        assertEquals(VideoCodec.AVC, av1.select(16, 1).videoCodec)
        val hevc = JSONObject(variants).playable(16, setOf(VideoCodec.HEVC))
        assertEquals(listOf(32), hevc.options)
        assertEquals("https://example.org/hevc/32.mp4", hevc.urls.single())
        assertThrows(IOException::class.java) { JSONObject(variants).playable(32, emptySet()) }
    }

    @Test fun rejectWrongEpisodeForeignHostsNestedAccessFlagsAndBadClips() {
        val ep = Episode(8, 44, "1", "", true)
        val good = STREAM.replace("example.org", "a.bilivideo.com")
        fun read(video: String) = Bili {
            """{"code":0,"result":{"video_info":$video}}""".toByteArray()
        }.episodeMedia(ep, 32, true)
        for (bad in listOf(good.replace("a.bilivideo.com", "a.bilivideo.com.example.org"),
                good.replace("https://a.bilivideo.com/302", "https://other.invalid/302"),
                JSONObject(good).put("ep_id", 9).toString(), JSONObject(good).put("cid", 45).toString(),
                JSONObject(good).put("rights", JSONObject().put("can_watch", 0)).toString(),
                good.replaceFirst("\"dash\":{", "\"dash\":{\"need_login\":true,")))
            assertThrows(IOException::class.java) { read(bad) }
        assertThrows(IOException::class.java) { Bili { error("locked request") }.episodeMedia(ep.copy(available = false), 32, true) }
        val clips = parseEpisodeClips(JSONObject("""{"timelength":6000,"clip_info_list":[
            {"clipType":"CLIP_TYPE_ED","start":5,"end":6},{"clipType":"CLIP_TYPE_OP","start":0.01,"end":1.2},
            {"clipType":"CLIP_TYPE_ED","start":4,"end":9},{"clipType":"CLIP_TYPE_OP","start":-1,"end":2},
            {"clipType":"unknown","start":2,"end":3},{"clipType":"CLIP_TYPE_OP","start":3,"end":2}]}"""))
        assertEquals(listOf(SkipSegment(SegmentCategory.INTRO, 10, 1200),
            SkipSegment(SegmentCategory.OUTRO, 5000, 6000)), clips)
    }
}

private class PlaybackVault : MemoryVault(), PurposeVault {
    private val uses = mutableMapOf<Long, MutableMap<Purpose, Long>>()
    override fun assignments(main: Long) = uses[main]?.toMap().orEmpty()
    override fun assign(main: Long, purpose: Purpose, target: Long) {
        uses.getOrPut(main) { mutableMapOf() }[purpose] = target
    }
    override fun replace(session: Session) {
        check(stored?.mid == session.mid)
        save(session)
    }
}

class EpisodeApp : LiveApp() {
    val portal = FakePortal(PlaybackVault())
    fun enableSignedVideo(): Active {
        val main = (accounts.state.value as Identity.Signed).account
        check(main.forUse(Purpose.VIDEO) == null)
        check(accounts.assign(accounts.ticket(), main, Purpose.VIDEO, main.profile.mid))
        return (accounts.state.value as Identity.Signed).account
    }
    override val accounts get() = portal.accounts
    @Volatile var last: Stream? = null
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("dm", false).putBoolean("separateTracks", true).apply()
    }
    override fun sourceFor(stream: Stream, item: Entry?) = (if (item?.id?.startsWith("ep:") == true || item?.id?.startsWith("lesson:") == true)
        stream.source(this, item) else mapMedia(stream).source(this, item)).also { last = stream }
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> J2_NAV
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/season/index" in url -> """{"code":0,"data":{"list":[{"season_id":28,"title":"合成动画"}]}}"""
            "/view/web/season" in url -> """{"code":0,"result":{"season_id":28,"title":"合成动画","rights":{"can_watch":1},
                "episodes":[{"id":8,"cid":44,"status":2,"title":"第一话","bvid":"BV17x411w7KC"},
                {"id":9,"cid":45,"status":2,"title":"第二话"},{"id":10,"cid":46,"status":13,"title":"第三话"}]}}"""
            "/pgc/player" in url -> {
                val media = STREAM.replace("example.org", "test.bilivideo.com").replaceFirst("{",
                    """{"clip_info_list":[{"clipType":"CLIP_TYPE_OP","start":0,"end":2},{"clipType":"CLIP_TYPE_ED","start":5,"end":6}],""")
                """{"code":0,"result":{"video_info":$media}}"""
            }
            "/playurl?" in url -> """{"code":0,"data":$variants}"""
            "/player/wbi/v2?" in url -> """{"code":0,"data":{"subtitle":{"subtitles":[
              {"lan_doc":"中文","subtitle_url":"//i0.hdslb.com/cn"},{"lan_doc":"英文","subtitle_url":"//i0.hdslb.com/en"}]}}}"""
            url == "https://i0.hdslb.com/cn" -> """{"body":[{"from":1,"to":4,"content":"第一行"}]}"""
            url == "https://i0.hdslb.com/en" -> """{"body":[{"from":1,"to":4,"content":"Line one"}]}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = EpisodeApp::class, qualifiers = "w411dp-h850dp")
class EpisodePlaybackEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as EpisodeApp
    private fun see(label: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun press(label: String) {
        see(label)
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun ready(old: ExoPlayer? = null): ExoPlayer {
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            val player = app.active
            player?.playerError?.let { throw it }
            player !== old && player?.playbackState == Player.STATE_READY
        }
        return rule.runOnIdle { app.active!!.also { it.pause() } }
    }

    @Test fun seasonCardToClipFullscreenNextPreviousAndResume() {
        press("番剧")
        press("合成动画")
        press("播放本集")
        val first = ready()
        assertTrue(app.calls.any { "/pgc/player" in it && "ep_id=8&cid=44" in it && "fnval=4048" in it })
        rule.runOnIdle { first.seekTo(300) }
        press("跳过片头")
        rule.runOnIdle { assertEquals(2000L, first.currentPosition) }
        press("全屏")
        rule.onNodeWithText("剧集详情").assertDoesNotExist()
        rule.runOnIdle { assertSame(first, app.active) }
        press("下一集")
        val second = ready(first)
        assertTrue(first.isReleased)
        assertTrue(app.calls.any { "ep_id=9&cid=45" in it })
        rule.onNodeWithText("下一集").assertDoesNotExist()
        press("上一集")
        val again = ready(second)
        assertTrue(second.isReleased)
        back()
        see("剧集详情")
        press("下一集")
        val last = ready(again)
        rule.runOnIdle { last.play(); last.pause(); last.seekTo(3150) }
        back()
        see("合成动画")
        assertEquals(3150L, runBlocking { app.resumePosition(Shelf.HISTORY, "ep:9") })
        press("合成动画")
        see("当前 · 第二话")
        press("播放本集")
        val restored = ready(last)
        rule.runOnIdle { assertTrue(restored.currentPosition in 3150L..3999L) }
        assertFalse(app.calls.any { "ep_id=10" in it || "bsbsb.top" in it })
        back()
    }

    @Test fun accountFollowNeedsConfirmationToRemoveAndUsesScopedForm() {
        app.portal.signIn()
        app.portal.onCall = { request -> when (request.url.encodedPath) {
            "/pgc/view/web/season/user/status" -> """{"code":0,"result":{"follow":0}}"""
            "/pgc/web/follow/add", "/pgc/web/follow/del" -> """{"code":0}"""
            else -> """{"code":-352}"""
        } }
        press("番剧")
        press("合成动画")
        press("账号追番")
        press("已追番 · 取消")
        press("保留")
        assertFalse(app.portal.calls.any { it.url.encodedPath.endsWith("/del") })
        press("已追番 · 取消")
        press("确定取消")
        see("账号追番")
        val calls = app.portal.calls.filter { "/pgc/web/follow/" in it.url.encodedPath }
        assertEquals(listOf("add", "del"), calls.map { it.url.pathSegments.last() })
        for (request in calls) {
            assertEquals("POST", request.method)
            val body = request.body as FormBody
            assertEquals(mapOf("season_id" to "28", "csrf" to "mock-csrf"),
                (0 until body.size).associate { body.name(it) to body.value(it) })
        }
        assertTrue(app.library.list(Shelf.SERIES).isEmpty())
        back()
    }

    @Test fun codecSwitchMaintainsPausedPositionAndRestoresPreferenceAcrossQualities() {
        for (codec in VideoCodec.entries) {
            val capability = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
                .setMediaFormat(MediaFormat.createVideoFormat(codec.mime, 320, 180))
                .setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)).build()
            ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName("fixture.$codec")
                .setIsEncoder(false).setCapabilities(capability).build())
        }
        press("测试投稿")
        val player = ready()
        assertEquals("4048", app.calls.single { "/playurl?" in it }.toHttpUrl().queryParameter("fnval"))
        rule.runOnIdle { player.seekTo(2210) }
        press("编码 · AVC")
        press("HEVC")
        rule.waitUntil(UI_WAIT) { app.last?.videoCodec == VideoCodec.HEVC }
        ready()
        press("编码 · HEVC")
        press("AV1")
        rule.waitUntil(UI_WAIT) { app.last?.videoCodec == VideoCodec.AV1 }
        ready()
        press("480P")
        press("360P")
        see("编码 · AVC")
        ready()
        press("360P")
        press("480P")
        see("编码 · AV1")
        ready()
        rule.runOnIdle {
            assertSame(player, app.active)
            assertFalse(player.playWhenReady)
            assertEquals(2210L, player.currentPosition)
            assertTrue(app.last!!.urls.single().contains("/av1/"))
        }
        back()
    }
    @Test fun lastPartCyclesToFirstAndSingleRepeatDisablesListMode() {
        press("测试投稿")
        val first = ready()
        press("下一集")
        val second = ready(first)
        press("列表循环")
        rule.onNodeWithText("列表循环").assertIsSelected()
        rule.runOnIdle { second.seekTo(second.duration - 250); second.play() }
        val again = ready(second)
        assertTrue(app.calls.last { "/playurl?" in it }.contains("cid=19"))
        press("单集循环")
        rule.onNodeWithText("列表循环").assertIsNotSelected()
        rule.runOnIdle { assertEquals(Player.REPEAT_MODE_ONE, again.repeatMode) }
        back()
    }

    @Test fun dualCaptionsAtSharedPositionAndBackgroundLifecycle() {
        press("测试投稿")
        val player = ready()
        rule.runOnIdle { player.seekTo(2200) }
        press("字幕")
        press("中文")
        see("第一行")
        press("中文")
        press("选择副字幕")
        press("英文")
        see("第一行\nLine one")
        press("中文")
        press("关闭副字幕")
        see("第一行")
        press("后台播放")
        rule.onNodeWithText("后台播放").assertIsSelected()
        rule.runOnIdle {
            assertSame(player, AudioHub.session?.player)
            player.play()
        }
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        rule.activityRule.scenario.onActivity {
            assertTrue(player.playWhenReady)
            assertSame(player, AudioHub.session?.player)
        }
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        press("后台播放")
        rule.runOnIdle { assertNull(AudioHub.session) }
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        rule.activityRule.scenario.onActivity { assertFalse(player.playWhenReady) }
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        back()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SponsorApp::class, qualifiers = "w411dp-h850dp")
class SkipVoteEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as SponsorApp
    private fun press(label: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(label).assertIsDisplayed().performClick()
    }

    @Test fun manualSkipVoteThenUndoAndRefuseWhenDisabled() {
        press("测试投稿")
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            app.active?.playbackState == Player.STATE_READY
        }
        press("跳过")
        rule.runOnIdle { assertEquals(2000L, app.active!!.currentPosition) }
        press("投票")
        assertEquals(1, app.calls.size)
        press("赞成票")
        rule.waitUntil(UI_WAIT) { app.calls.size == 2 }
        val vote = app.calls.last().toHttpUrl()
        assertEquals("/api/voteOnSponsorTime", vote.encodedPath)
        assertEquals("u1", vote.queryParameter("UUID"))
        assertEquals("1", vote.queryParameter("type"))
        assertEquals(app.sponsorUserId(), vote.queryParameter("userID"))
        press("撤销跳过")
        rule.runOnIdle { assertEquals(0L, app.active!!.currentPosition) }
        app.sponsorBlock.setEnabled(false)
        assertThrows(IOException::class.java) { app.voteSkip("u1", false) }
        assertEquals(2, app.calls.size)
    }
}
