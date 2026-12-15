package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

private const val TAGS_REPLY = """{"code":0,"message":"0","data":[
 {"tag_id":0,"tag_name":"发现《测试之歌》","tag_type":"bgm","music_id":"MA436038343856245020","jump_url":""},
 {"tag_id":1234,"tag_name":"测试话题","tag_type":"topic","music_id":"","jump_url":""},
 {"tag_id":55,"tag_name":"编程 教程","tag_type":"old_channel","music_id":""},
 {"tag_id":56,"tag_name":"","tag_type":"old_channel"},
 {"tag_id":57,"tag_type":"new_channel"},
 "not an object"]}"""

/** Guest app whose only tag reply can be swapped to a failure. */
class VideoTagsApp : TestApp() {
    val calls = CopyOnWriteArrayList<String>()
    @Volatile var reply = TAGS_REPLY
    override val api = Bili { url ->
        calls.add(url)
        when {
            "/x/web-interface/view/detail/tag?" in url -> reply
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = VideoTagsApp::class)
class VideoTagsTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as VideoTagsApp

    private fun see(text: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
        return rule.onAllNodesWithText(text).onFirst()
    }

    private fun show(opened: MutableList<String>) {
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme {
                    androidx.compose.foundation.layout.Column {
                        Text("简介正文")
                        VideoTagRow("BV17x411w7KC", 19, { opened += it })
                    }
                }
            }
        }
    }

    @Test fun parsesTagsAndDropsBadItems() {
        val tags = parseVideoTags(JSONObject(TAGS_REPLY))
        assertEquals(listOf("发现《测试之歌》", "测试话题", "编程 教程"), tags.map { it.name })
        assertEquals(VideoTag(0, "发现《测试之歌》", "bgm", "MA436038343856245020"), tags[0])
        assertEquals(1234L, tags[1].id)
        assertEquals(emptyList<VideoTag>(), parseVideoTags(JSONObject("""{"code":0,"data":null}""")))

        assertEquals(3, app.api.videoTags("BV17x411w7KC", 19).size)
        val url = app.calls.last()
        assertTrue(url.startsWith("https://api.bilibili.com/x/web-interface/view/detail/tag?"))
        assertTrue("bvid=BV17x411w7KC" in url && "cid=19" in url)
        // Not WBI-signed, matching upstream.
        assertFalse("w_rid=" in url)
        app.api.videoTags("BV17x411w7KC", 0)
        assertFalse("cid=" in app.calls.last())
    }

    @Test fun mapsTagsToLabelsAndRoutes() {
        val bgm = VideoTag(0, "发现《测试之歌》", "bgm", "MA436038343856245020")
        assertEquals("♫ BGM：《测试之歌》", videoTagLabel(bgm))
        assertEquals("music:MA436038343856245020", videoTagRoute(bgm))

        val topic = VideoTag(1234, "测试话题", "topic", "")
        assertEquals("#测试话题", videoTagLabel(topic))
        assertEquals("topic:1234", videoTagRoute(topic))

        val plain = VideoTag(55, "编程 教程", "old_channel", "")
        assertEquals("编程 教程", videoTagLabel(plain))
        val route = videoTagRoute(plain)
        assertTrue(route.startsWith("search:"))
        assertEquals("编程 教程", searchKeyword(route))

        // BGM or topic without a usable id falls back to a search for the tag name.
        assertEquals("a/b#c&d", searchKeyword(videoTagRoute(VideoTag(0, "a/b#c&d", "bgm", "bad id!"))))
        assertEquals("无编号话题", searchKeyword(videoTagRoute(VideoTag(0, "无编号话题", "topic", ""))))

        assertNull(searchKeyword("search"))
        assertNull(searchKeyword("search:"))
        assertNull(searchKeyword("music:MA1"))
    }

    @Test fun rowOpensMusicTopicAndSearch() {
        val opened = CopyOnWriteArrayList<String>()
        show(opened)
        see("♫ BGM：《测试之歌》").performSemanticsAction(SemanticsActions.OnClick)
        see("#测试话题").performSemanticsAction(SemanticsActions.OnClick)
        see("编程 教程").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { opened.size == 3 }
        assertEquals("music:MA436038343856245020", opened[0])
        assertEquals("topic:1234", opened[1])
        assertEquals("编程 教程", searchKeyword(opened[2]))
        assertTrue(app.calls.any { "/view/detail/tag?" in it && "bvid=BV17x411w7KC" in it })
    }

    @Test fun failureShowsNothing() {
        app.reply = """{"code":-352,"message":"风控"}"""
        show(CopyOnWriteArrayList())
        see("简介正文")
        rule.waitUntil(UI_WAIT) { app.calls.any { "/view/detail/tag?" in it } }
        rule.waitForIdle()
        rule.onAllNodesWithText("风控", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("接口", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("重试", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("#测试话题").assertCountEquals(0)
    }
}
