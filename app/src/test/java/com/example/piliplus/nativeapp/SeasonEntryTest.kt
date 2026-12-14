package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

private const val SERIES = """{"season_id":99,"title":"合成剧集","evaluate":"测试简介","rights":{"can_watch":1},
    "seasons":[{"season_id":99,"season_title":"第一季"},{"season_id":100,"season_title":"第二季"}],
    "episodes":[{"id":1,"cid":12,"status":2,"title":"1","long_title":"出发"},
    {"id":2,"cid":13,"status":13,"title":"2","badge":"会员"}],
    "section":[{"title":"花絮","episodes":[{"ep_id":3,"cid":14,"status":2,"title":"幕后"}]}]}"""

class SeasonApp : LiveApp() {
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/season/index" in url -> """{"code":0,"data":{"list":[{"season_id":99,"title":"剧集卡片"}]}}"""
            "/search/type" in url -> """{"code":0,"data":{"result":[{"season_id":99,"title":"搜索结果"}]}}"""
            deny -> """{"code":-352}"""
            "season_id=100" in url -> """{"code":0,"result":{"season_id":100,"title":"第二季详情"}}"""
            "/view/web/season" in url -> """{"code":0,"result":$SERIES}"""
            "/pgc/player" in url -> """{"code":0,"result":{"video_info":{"quality":16,"durl":[{"url":"https://test.bilivideo.com/16.mp4"}]}}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SeasonApp::class, qualifiers = "w411dp-h850dp")
class SeasonEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as SeasonApp
    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun press(text: String) {
        see(text)
        val node = rule.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun back() = rule.onNodeWithContentDescription("返回").performClick()

    @Test fun homeToEpisodeThenLocalSubscription() {
        press("番剧")
        press("剧集卡片")
        see("测试简介")
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(hasText("本机追番追剧") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        press("本机追番追剧")
        see("✓ 本机追番追剧")
        press("倒序")
        press("2")
        see("本集未明确允许游客播放")
        assertFalse(app.calls.any { "/pgc/player" in it })
        press("花絮")
        press("播放本集")
        rule.waitUntil(UI_WAIT) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(30, java.util.concurrent.TimeUnit.MILLISECONDS)
            app.active?.playerError?.let { throw it }
            app.active?.playbackState == Player.STATE_READY
        }
        assertTrue(app.calls.any { "ep_id=3&cid=14" in it })
        press("正片")
        see("播放本集")
        assertTrue(app.active!!.isReleased)
        back()
        press("我的")
        press("追番追剧")
        press("合成剧集")
        press("✓ 本机追番追剧")
        see("本机追番追剧")
        back()
        see("暂无内容")
    }

    @Test fun cinemaFailureRetrySeasonSwitchReturnAndEmpty() {
        press("影视")
        app.deny = true
        press("剧集卡片")
        see("接口 -352 · 服务限制了本次访问，请稍后重试")
        app.deny = false
        press("重试")
        press("第二季")
        rule.waitForIdle()
        rule.waitUntil(UI_WAIT) { app.calls.any { "season_id=100" in it } }
        see("第二季详情")
        see("暂无分集")
        back()
        see("测试简介")
    }

    @Test fun searchToSeriesAndDeepLinkSelection() {
        press("搜索视频、番剧、用户")
        rule.onNode(hasSetTextAction()).performTextInput("合成")
        press("搜索")
        press("影视")
        press("搜索结果")
        see("测试简介")
        back()
        rule.onNode(hasSetTextAction()).performTextReplacement("https://www.bilibili.com/bangumi/play/ep3")
        press("搜索")
        see("花絮")
        rule.onNodeWithText("花絮").assertIsSelected()
        assertTrue(app.calls.any { "season?ep_id=3" in it })
    }

    @Test fun restrictedOrMismatchedDataCannotStartMedia() {
        assertEquals("ss:99", contentRoute("ss99"))
        assertNull(contentRoute("https://www.bilibili.com.evil.org/bangumi/play/ss99"))
        for (flag in listOf("is_preview","is_drm","area_limit","need_vip","need_login","pay")) {
            val data = SERIES.replace(""""can_watch":1""", """"can_watch":1,"$flag":1""")
            val api = Bili { """{"code":0,"result":$data}""".toByteArray() }
            assertFalse(api.season("ss:99").chapters.first().episodes.first().available)
            val playback = Bili { """{"code":0,"result":{"video_info":{"$flag":1,"quality":16,"durl":[{"url":"https://a.bilivideo.com/16.mp4"}]}}}""".toByteArray() }
            assertThrows(IOException::class.java) { playback.episodeUrl(Episode(1,12,"","",true)) }
        }
        assertThrows(IOException::class.java) { app.api.season("ep:999") }
    }
}
