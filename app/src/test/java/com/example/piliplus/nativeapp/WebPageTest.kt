package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

internal const val J2_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
internal const val J2_NAV = """{"code":0,"data":{"mid":42,"uname":"模拟账号","isLogin":true,
    "wbi_img":{"img_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png",
    "sub_url":"https://example.invalid/0123456789abcdef0123456789abcdef.png"}}}"""
internal const val J2_SESSIONS = """{"code":0,"data":{"has_more":0,"session_list":[
    {"session_type":1,"talker_id":77,"session_ts":900},
    {"session_type":1,"talker_id":88,"session_ts":800},
    {"session_type":2,"talker_id":66,"group_name":"合成应援团","session_ts":500},
    {"session_type":1,"talker_id":42,"session_ts":400}]}}"""
internal const val J2_BUBBLE = """{"code":0,"data":{"base_info":{"tribe_info":{"title":"合成"}},
    "content":{"count":"3","dyn_list":[
      {"dyn_id":"900000000000000011","title":"小站帖子","meta":{"author":"站民","time_text":"1小时前","reply_count":"5","view_stat":"10浏览"}},
      {"dyn_id":"bad","title":"坏帖子"},
      {"dyn_id":"900000000000000012","title":"  "}]},
    "category":{"category_list":[{"id":"0","name":"全部"},{"id":"31","name":"讨论"},{"id":"32","name":""}]},
    "sort_info":{"show_sort":true,"cur_sort_type":2,"sort_items":[{"sort_type":1,"text":"最新"},{"sort_type":2,"text":"最热"},{"text":"无类型"}]}}}"""
internal const val J2_AV = """{"id_str":"800000000000000002","type":"DYNAMIC_TYPE_AV",
    "basic":{"comment_id_str":"170001","comment_type":1},
    "modules":{"module_author":{"name":"UP主","mid":"8","face":"https://i0.hdslb.com/f.jpg","pub_time":"昨天","pub_action":"投稿了视频"},
      "module_dynamic":{"desc":{"text":"视频简介","rich_text_nodes":[]},"major":{"type":"MAJOR_TYPE_ARCHIVE",
        "archive":{"bvid":"BV17x411w7KC","aid":170001,"title":"合成视频","cover":"http://i0.hdslb.com/c.jpg"}}}}}"""

internal fun Request.j2Form(): Map<String, String> {
    val form = body as FormBody
    return (0 until form.size).associate { form.name(it) to form.value(it) }
}

class ContactApp : TestApp() {
    val opened = CopyOnWriteArrayList<String>()
    @Volatile var failReceiver = 0L
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { fixture(it) }
    }
    override val accounts get() = portal.accounts
    override val api = Bili { url ->
        when {
            "/nav" in url -> J2_NAV
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/tribee/" in url -> J2_BUBBLE
            else -> """{"code":-352}"""
        }.toByteArray()
    }

    fun fixture(request: Request): String = when (request.url.encodedPath.substringAfterLast('/')) {
        "nav" -> J2_NAV
        "get_sessions" -> J2_SESSIONS
        "user_infos" -> """{"code":0,"data":[{"mid":77,"name":"私信甲","face":""},{"mid":88,"name":"私信乙","face":""}]}"""
        "followings" -> """{"code":0,"data":{"total":1,"list":[{"mid":99,"uname":"关注丙","face":"//i0.hdslb.com/a.jpg"}]}}"""
        "send_msg" -> if (request.j2Form()["msg[receiver_id]"] == failReceiver.toString()) """{"code":21007}"""
            else """{"code":0,"data":{"msg_key":1}}"""
        else -> """{"code":-352}"""
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ContactApp::class, qualifiers = "w411dp-h850dp")
class WebPageTest {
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


    // ---- link routing ----

    @Test fun bilibiliLinksOpenNativePages() {
        val bv = dynamicAvToBv(170001)!!
        val native = mapOf(
            "https://www.bilibili.com/video/BV17x411w7KC?p=2" to "BV17x411w7KC#1",
            "https://bilibili.com/video/BV17x411w7KC" to "BV17x411w7KC",
            "http://m.bilibili.com/video/av170001" to bv,
            "https://www.bilibili.com/video/av170001/?comment_on=1" to bv,
            "https://space.bilibili.com/42" to "user:42",
            "https://space.bilibili.com/42/dynamic" to "user:42",
            "https://space.bilibili.com/42/relation/fans" to "fans:42",
            "https://space.bilibili.com/h5/follow?mid=7&type=follow" to "followings:7",
            "https://m.bilibili.com/space/43" to "user:43",
            "https://live.bilibili.com/22" to "live:22",
            "https://live.bilibili.com/h5/23?from=x" to "live:23",
            "https://www.bilibili.com/read/cv123" to "article:123",
            "https://www.bilibili.com/read/readlist/rl9" to "readlist:9",
            "https://www.bilibili.com/h5/note-app?cvid=55" to "article:55",
            "https://t.bilibili.com/123456" to "dynamic:123456",
            "https://www.bilibili.com/opus/987" to "dynamic:987",
            "https://m.bilibili.com/dynamic/986" to "dynamic:986",
            "https://www.bilibili.com/bangumi/play/ep33" to "ep:33",
            "https://m.bilibili.com/bangumi/play/ss34?x=1" to "ss:34",
            "https://www.bilibili.com/topic-detail/?topic_id=9" to "topic:9",
            "https://www.bilibili.com/bubble/home/5" to "bubble:5",
            "https://www.bilibili.com/tribee/home/6" to "bubble:6",
            "bilibili://video/170001?page=0" to bv,
            "bilibili://video/BV17x411w7KC" to "BV17x411w7KC",
            "bilibili://space/42?frommodule=x" to "user:42",
            "bilibili://live/22" to "live:22",
            "bilibili://pgc/season/ep/77" to "ep:77",
            "bilibili://bangumi/season/78" to "ss:78",
            "bilibili://following/detail/123456" to "dynamic:123456",
        )
        for ((url, route) in native) assertEquals(url, WebTarget.Native(route), webTarget(url))
    }

    @Test fun otherLinksLoadOrAreBlocked() {
        val pages = mapOf(
            "https://example.com/a?b=1" to "https://example.com/a?b=1",
            "http://example.com/a" to "https://example.com/a",
            "https://b23.tv/abcdef" to "https://b23.tv/abcdef",
            "https://www.bilibili.com/blackboard/activity.html" to "https://www.bilibili.com/blackboard/activity.html",
            "https://evil.example.com/video/BV17x411w7KC" to "https://evil.example.com/video/BV17x411w7KC",
            "https://www.bilibili.com.evil.org/video/BV17x411w7KC" to "https://www.bilibili.com.evil.org/video/BV17x411w7KC",
            "https://space.bilibili.com/" to "https://space.bilibili.com/",
            "https://live.bilibili.com/" to "https://live.bilibili.com/",
            "https://search.bilibili.com/all?keyword=x" to "https://search.bilibili.com/all?keyword=x",
        )
        for ((url, page) in pages) assertEquals(url, WebTarget.Page(page), webTarget(url))
        for (bad in listOf("", "javascript:alert(1)", "intent://x#Intent;scheme=bilibili;end", "file:///sdcard/a.html",
            "content://x/y", "about:blank", "data:text/html,x", "bilibili://unknown/1", "bilibili://space/realname/1",
            "https://user:pw@www.bilibili.com/video/BV17x411w7KC", "https://www.bilibili.com/video/BV1 x", "market://details?id=x"))
            assertEquals(bad, WebTarget.Blocked, webTarget(bad))
        assertNull(webRoute("http://www.bilibili.com/video/BV17x411w7KC"))
        assertNull(bilibiliSchemeRoute(URI("bilibili://comment/detail/1/2/3")))
    }

    @Test fun webPasswordLoginRequestsAreBlocked() {
        assertTrue(blockedRequest("https://passport.bilibili.com/x/passport-login/web/login"))
        assertTrue(blockedRequest("https://passport.bilibili.com/x/passport-login/web/sms/send"))
        assertFalse(blockedRequest("https://passport.bilibili.com/h5-app/passport/login/scan"))
        assertFalse(blockedRequest("https://www.bilibili.com/blackboard/activity.html"))
    }

    @Test fun webRouteRoundTrip() {
        val url = "https://www.bilibili.com/blackboard/a.html?x=1&y=中文#top"
        val route = webRouteFor(url)
        assertTrue(route.startsWith("web:"))
        assertFalse(route.substringAfter(':').contains(':'))
        assertEquals(url, webAddress(route))
        assertNull(webAddress("user:42"))
        assertNull(webAddress("web:"))
    }

    @Test fun bubbleParsing() {
        val feed = parseBubble(JSONObject(J2_BUBBLE).getJSONObject("data"))
        assertEquals("合成", feed.name)
        assertEquals(listOf("900000000000000011"), feed.posts.map { it.id })
        assertEquals("10浏览 · 5 评论", feed.posts[0].info)
        assertEquals("1小时前", feed.posts[0].time)
        assertEquals(listOf("全部", "讨论"), feed.categories.map { it.name })
        assertEquals(listOf(1, 2), feed.sorts.map { it.type })
        assertEquals(2, feed.sort)
        val plain = parseBubble(JSONObject("""{"sort_info":{"show_sort":false,"sort_items":[{"sort_type":1,"text":"最新"}]}}"""))
        assertTrue(plain.sorts.isEmpty() && plain.posts.isEmpty() && plain.categories.isEmpty())
        assertNull(plain.sort)
    }

    // ---- browser and 小站 pages ----

    @Test fun webPageShowsAddressAndRejectsOtherSchemes() {
        var route by mutableStateOf(webRouteFor("javascript:alert(1)"))
        show { WebPage(route, {}, {}) }
        shown("只支持打开 http 或 https 链接").assertExists()
        rule.runOnIdle { route = webRouteFor("https://www.bilibili.com/blackboard/activity.html") }
        shown("https://www.bilibili.com/blackboard/activity.html").assertExists()
        rule.onNodeWithContentDescription("刷新").assertExists()
        rule.onNodeWithContentDescription("更多").performClick()
        shown("在外部浏览器打开").assertExists()
        shown("复制链接").assertExists()
    }

    @Test fun bubblePageListsPostsAndOpensDynamic() {
        val opened = mutableListOf<String>()
        show { BubblePage("bubble:5", { opened += it }, {}) }
        shown("合成小站").assertExists()
        shown("讨论").assertExists()
        shown("最热").assertExists()
        shown("小站帖子").performClick()
        assertEquals(listOf("dynamic:900000000000000011"), opened)
    }
}
