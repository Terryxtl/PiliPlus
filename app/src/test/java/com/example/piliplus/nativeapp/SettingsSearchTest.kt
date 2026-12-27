package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

private const val ALL_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val ALL_PAGE_1 = """{"page":1,"numPages":3,
 "top_tlist":{"video":1000,"bili_user":2,"media_bangumi":5,"media_ft":0,"live_room":7,"article":9},
 "result":[
  {"result_type":"media_bangumi","data":[
   {"season_id":11,"title":"<em class=\"keyword\">合成</em>番剧","cover":"//i0.hdslb.com/s.jpg","index_show":"全12话"},
   {"season_id":12,"title":"第二部番剧"},
   {"season_id":0,"title":"无编号番剧"}]},
  {"result_type":"media_ft","data":[]},
  {"result_type":"bili_user","data":[
   {"mid":42,"uname":"合成用户","upic":"//i0.hdslb.com/u.jpg","fans":12345,"videos":8,"usign":"签名"},
   {"mid":0,"uname":"无效用户"}]},
  {"result_type":"live_room","data":[
   {"roomid":41,"title":"合成直播间","uname":"主播","user_cover":"//i0.hdslb.com/l.jpg","live_status":1},
   {"roomid":0,"title":"无效直播"}]},
  {"result_type":"activity","data":[{"title":"活动卡片"}]},
  {"result_type":"video","data":[
   {"bvid":"BV17x411w7KC","title":"合成<em class=\"keyword\">视频</em>","pic":"//i0.hdslb.com/v.jpg","author":"作者","mid":7,"play":23456,"duration":"3:21"},
   {"bvid":"bad","title":"无效视频"}]}
 ]}"""

private const val ALL_PAGE_2 = """{"page":2,"numPages":3,"result":[
  {"result_type":"video","data":[{"bvid":"BV1xx411c7mD","title":"第二页视频","owner":{"mid":8,"name":"另一位"},"play":5}]}]}"""

class SearchAllApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/nav" in url -> ALL_NAV
            "/search/type" in url && "search_type=video" in url && "page=2" in url ->
                """{"code":0,"data":{"numPages":2,"result":[{"bvid":"BV1xx411c7mD","title":"第二页视频"}]}}"""
            "/search/all/v2" in url -> """{"code":0,"data":$ALL_PAGE_1}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SearchAllApp::class, qualifiers = "w411dp-h850dp")
class SettingsSearchTest {
    @get:Rule val rule = createComposeRule()

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    private fun press(text: String) {
        see(text)
        rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
    }

    private val app get() = RuntimeEnvironment.getApplication() as SearchAllApp

    // ---- settings registry ----

    @Test fun registryCoversNativeSettingsWithValidRoutes() {
        val titles = SETTING_ENTRIES.map { it.title }
        assertEquals(titles.size, titles.toSet().size)
        val pages = setOf("homeTabs", "feedSettings", "danmakuBlock", "sponsorBlock", "accounts", "login", "profile", "followGroups", "followTagSort",
            "blacklist", "subscriptions", "fansMedals", "loginDevices", "spaceSettings", "favFolderSort", "whisperSettings", "webdav")
        val prefixes = listOf("settings:", "accountLogs:", "whisperFolded:")
        for (entry in SETTING_ENTRIES) {
            val target = entry.target ?: continue
            assertTrue(target, target in pages || prefixes.any { target.startsWith(it) })
        }
        assertEquals(setOf("theme", "auto", "dm", "resume", "continuePlayingPart", "private", "separateTracks", "quality", "about"),
            SETTING_ENTRIES.filter { it.route == "settings" }.mapNotNull { it.key }.toSet())
        assertTrue(SETTING_ENTRIES.filter { it.toggle != null }.all { it.route == "settings" && it.key != null })
        assertEquals("homeTabs", searchSettings("首页标签页").single().target)
        assertEquals("feedSettings", searchSettings("推荐来源").single().target)
        assertEquals("settings:auto", SETTING_ENTRIES.first { it.key == "auto" }.target)
        assertNull(SETTING_ENTRIES.first { it.title == "直播弹幕屏蔽" }.target)
        assertEquals("auto", settingsFocus("settings:auto"))
        assertNull(settingsFocus("settings"))
    }

    @Test fun searchMatchesTitlesKeywordsAndRanksTitlesFirst() {
        assertTrue(searchSettings("").isEmpty())
        assertTrue(searchSettings("   ").isEmpty())
        val danmaku = searchSettings("弹幕").map { it.title }
        assertEquals("弹幕屏蔽", danmaku.first())
        assertTrue(danmaku.containsAll(listOf("显示弹幕", "直播弹幕屏蔽")))
        assertEquals(listOf("请求分离音视频轨道（DASH）"), searchSettings("dash").map { it.title })
        assertEquals(listOf("空降助手"), searchSettings("sponsorblock").map { it.title })
        assertEquals(listOf("空间设置"), searchSettings("隐私  投币").map { it.title })
        assertTrue(searchSettings("账号记录").map { it.title }.containsAll(listOf("登录记录", "经验记录", "硬币记录")))
        assertTrue(searchSettings("不存在的设置xyz").isEmpty())
    }

    @Test fun settingsSearchPageOpensAndToggles() {
        app.prefs.edit().putBoolean("private", false).commit()
        val opened = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { SettingsSearchPage({ opened += it }, {}) } }
        }
        see("输入关键词查找设置，例如“弹幕”“隐私”“清晰度”")
        rule.onNode(hasSetTextAction()).performTextInput("弹幕")
        see("直播弹幕屏蔽")
        press("弹幕屏蔽")
        assertEquals("danmakuBlock", opened.last())
        press("直播弹幕屏蔽")
        assertEquals(1, opened.size)

        rule.onNode(hasSetTextAction()).performTextReplacement("清晰度")
        press("默认清晰度")
        assertEquals("settings:quality", opened.last())

        rule.onNode(hasSetTextAction()).performTextReplacement("无痕")
        press("无痕模式")
        rule.waitUntil(UI_WAIT) { app.prefs.getBoolean("private", false) }
        assertEquals(2, opened.size)
        press("无痕模式")
        rule.waitUntil(UI_WAIT) { !app.prefs.getBoolean("private", true) }

        rule.onNode(hasSetTextAction()).performTextReplacement("不存在的设置xyz")
        see("没有找到相关设置")
        rule.onNodeWithContentDescription("清空输入").performClick()
        see("输入关键词查找设置，例如“弹幕”“隐私”“清晰度”")
    }

    @Test fun focusedSettingIsBroughtIntoView() {
        rule.setContent {
            MaterialTheme {
                Column(Modifier.height(200.dp).verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(1200.dp))
                    Text("目标设置", Modifier.settingFocus("about", "about"))
                    Text("其他设置", Modifier.settingFocus("theme", "about"))
                }
            }
        }
        rule.waitUntil(UI_WAIT) {
            runCatching { rule.onNodeWithText("目标设置").assertIsDisplayed() }.isSuccess
        }
    }

    // ---- 综合搜索 ----

    @Test fun parseGroupsCountsAndDropBadItems() {
        val page = parseSearchAll(JSONObject(ALL_PAGE_1))
        assertEquals(listOf("BV17x411w7KC"), page.videos.map { it.id })
        val video = page.videos.single()
        assertEquals("合成视频", video.title)
        assertEquals("https://i0.hdslb.com/v.jpg", video.image)
        assertEquals("7", video.mid)
        assertEquals("2.3万播放 · 3:21", video.info)
        assertEquals(listOf("media_bangumi", "bili_user", "live_room"), page.groups.map { it.type })
        assertEquals(listOf("ss:11", "ss:12"), page.groups[0].entries.map { it.id })
        assertEquals("合成番剧", page.groups[0].entries[0].title)
        val user = page.groups[1].entries.single()
        assertEquals("user:42", user.id)
        assertEquals("1.2万粉丝 · 8个视频", user.info)
        assertEquals("https://i0.hdslb.com/u.jpg", user.image)
        assertEquals(listOf("live:41"), page.groups[2].entries.map { it.id })
        assertEquals(2, page.counts["bili_user"])
        assertEquals(0, page.counts["media_ft"])
        assertEquals(1000, page.counts["video"])
        assertEquals(3, page.pages)

        val fallback = parseSearchAll(JSONObject("""{"pageinfo":{"video":{"numResults":50}},"result":"oops"}"""))
        assertEquals(50, fallback.counts["video"])
        assertTrue(fallback.videos.isEmpty() && fallback.groups.isEmpty())
        val empty = parseSearchAll(JSONObject("{}"))
        assertTrue(empty.counts.isEmpty() && empty.pages == 0)
        val second = parseSearchAll(JSONObject(ALL_PAGE_2)).videos.single()
        assertEquals("另一位", second.by)
        assertEquals("8", second.mid)
    }

    @Test fun searchAllUsesSignedEndpoint() {
        val urls = mutableListOf<String>()
        val api = Bili { url ->
            urls += url
            (if ("/nav" in url) ALL_NAV else """{"code":0,"data":$ALL_PAGE_2}""").toByteArray()
        }
        assertEquals(1, api.searchAll("合成", 2).videos.size)
        val call = urls.last()
        assertTrue(call, call.startsWith("https://api.bilibili.com/x/web-interface/wbi/search/all/v2?"))
        assertTrue(call, "page=2" in call && "w_rid=" in call && "keyword=%E5%90%88%E6%88%90" in call)
    }

    @Test fun searchAllResultsShowGroupsMoreAndPaging() {
        val opened = mutableListOf<String>()
        val shown = mutableListOf<Int>()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { SearchAllResults("合成", { opened += it }) { shown += it } }
            }
        }
        see("相关番剧")
        // The group header and the result rows must replace the loading state together.
        rule.onNodeWithText("没有找到相关结果").assertDoesNotExist()
        rule.onAllNodesWithTag("skeleton").assertCountEquals(0)
        see("合成番剧")
        see("第二部番剧")
        see("合成用户")
        press("查看全部 2 个")
        assertEquals(listOf(SEARCH_TYPE_ORDER.indexOf("bili_user")), shown)
        assertEquals(4, shown.last())
        press("查看全部 5 个")
        assertEquals(1, shown.last())
        press("合成用户")
        assertEquals("user:42", opened.last())
        rule.onNodeWithTag("searchAll").performScrollToNode(hasText("合成视频"))
        press("合成视频")
        assertEquals("BV17x411w7KC", opened.last())
        rule.onNodeWithTag("searchAll").performScrollToNode(hasText("加载更多"))
        press("加载更多")
        see("第二页视频")
        rule.onNodeWithText("没有找到相关结果").assertDoesNotExist()
        rule.onNodeWithText("重试").assertDoesNotExist()
        assertEquals(1, app.calls.count { "/search/all/v2" in it })
        assertTrue(app.calls.any { "/search/type" in it && "page=2" in it && "search_type=video" in it })
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        rule.onNodeWithTag("searchAll").performScrollToNode(hasText("合成用户"))
        see("合成用户")
        rule.onNodeWithText("无效视频").assertDoesNotExist()
        rule.onNodeWithText("无效用户").assertDoesNotExist()
    }
}
