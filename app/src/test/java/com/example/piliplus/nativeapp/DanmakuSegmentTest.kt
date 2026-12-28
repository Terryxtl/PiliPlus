package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.test.utils.TestExoPlayerBuilder
import okhttp3.FormBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

// A pinned, timestamp-zero DanmakuElem with id 123, hash ab01 and four likes.
private val sampleBullet = byteArrayOf(10, 18, 8, 123, 24, 5, 50, 4, 97, 98, 48, 49, 58, 4, 100, 101, 109, 111, 120, 4)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DanmakuSegmentTest {
    @Test fun wireFieldsBoundariesDuplicatesAndRejection() {
        assertEquals(1L, segmentAt(359999))
        assertEquals(2L, segmentAt(360000))
        assertEquals(4L, segmentAt(1080000))
        assertEquals(Bullet(0, 5, -1, "demo", "ab01", 123, 4),
            parseDmSegment(sampleBullet + sampleBullet + byteArrayOf(26, 1, 0)).single())
        assertThrows(IOException::class.java) { parseDmSegment(sampleBullet + byteArrayOf(16, 1)) }
        assertThrows(IllegalArgumentException::class.java) { parseDmSegment(sampleBullet.dropLast(1).toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { parseDmSegment(ByteArray(24) { -1 }) }
        assertThrows(IOException::class.java) { parseDmSegment("""{"code":-352}""".toByteArray()) }
    }

    @Test fun filterAndMergeAfterRules() {
        val dm = parseDmSegment(sampleBullet).single().copy(weight = 5, mode = 1)
        val entries = listOf(dm, dm.copy(mode = 4), dm.copy(weight = 2), dm.copy(color = 33), dm.copy(ms = 90))
        val options = BulletOptions(true, true, true, 4)
        assertEquals("demo ×2", options.applyTo(entries, null, null).single().message)
        val cloud = BlockState(rules = listOf(BlockRule(BlockKind.USER, "ab01"))).filter
        assertTrue(options.applyTo(entries, null, cloud).isEmpty())
    }

    @Test fun cloudAndReportsValidateWithoutRetry() {
        val fake = FakePortal()
        val owner = fake.signIn()
        fake.onCall = { """{"code":0,"data":{"rule":[{"id":9,"type":0,"filter":"abc"},{"id":10,"type":1,"filter":"("}]}}""" }
        fake.accounts.scoped(owner) { session ->
            val rules = readCloudRules(session)
            assertEquals("abc", rules.single().rule.value)
            changeCloudRule(session, rules.single().rule, null)
            assertEquals("/x/dm/filter/user/add", fake.calls.last().url.encodedPath)
            changeCloudRule(session, rules.single().rule, 9)
            assertEquals("/x/dm/filter/user/del", fake.calls.last().url.encodedPath)
            val before = fake.calls.size
            assertThrows(IllegalArgumentException::class.java) { reportBullet(session, 2, 3, 11, "") }
            assertEquals(before, fake.calls.size)
            fake.onCall = { """{"code":-352}""" }
            assertThrows(AccountFailure::class.java) { reportBullet(session, 2, 3, 11, "说明") }
            assertEquals(before + 1, fake.calls.size)
            assertEquals("/x/dm/report/add", fake.calls.last().url.encodedPath)
            val body = fake.calls.last().body as FormBody
            val form = (0 until body.size).associate { body.name(it) to body.value(it) }
            assertEquals("说明", form["content"])
            assertEquals("mock-csrf", form["csrf"])
            assertEquals("2", form["originCid"])
            assertEquals("3", form["dmid"])
        }
    }
}

class SegmentApp : TestApp() {
    val requests = CopyOnWriteArrayList<String>()
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = { if (it.url.encodedPath.endsWith("/nav")) FakePortal.profile else """{"code":0,"data":{}}""" }
    }
    override val accounts get() = portal.accounts
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", true).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this).setClock(androidx.media3.common.util.Clock.DEFAULT).build()
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item)
    override val api = Bili { url ->
        requests.add(url)
        if ("/web/seg.so" in url) sampleBullet else when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/playurl?" in url -> """{"code":0,"data":$STREAM}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SegmentApp::class, qualifiers = "w411dp-h850dp")
class DanmakuVideoEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun press(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(text).assertIsDisplayed().performClick()
    }

    @Test fun mineToCloudRulesWithConfirmationAndNoDeviceCopy() {
        val app = rule.activity.application as SegmentApp
        var ruleList = "[]"
        app.portal.onCall = {
            when (it.url.encodedPath) {
                "/x/web-interface/nav" -> FakePortal.profile
                "/x/dm/filter/user" -> """{"code":0,"data":{"rule":$ruleList}}"""
                "/x/dm/filter/user/add" -> {
                    ruleList = """[{"id":7,"type":0,"filter":"合成词"}]"""
                    """{"code":0,"data":{}}"""
                }
                "/x/dm/filter/user/del" -> {
                    ruleList = "[]"
                    """{"code":0,"data":{}}"""
                }
                else -> """{"code":-352}"""
            }
        }
        press("我的")
        rule.onNodeWithContentDescription("打开设置").assertIsDisplayed().performClick()
        rule.onNodeWithText("弹幕屏蔽").performScrollTo().assertIsDisplayed().performClick()
        press("云端规则")
        press("用户(0)")
        press("关键词(0)")
        rule.onNode(hasSetTextAction()).performTextInput("合成词")
        press("添加到云端")
        assertFalse(app.portal.calls.any { it.url.encodedPath.endsWith("/user/add") })
        press("确认添加")
        press("从云端删除")
        assertTrue(app.danmakuBlock.list(BlockKind.KEYWORD).isEmpty())
        press("确认删除")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("暂无云端关键词规则").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, app.portal.calls.count { it.method == "POST" && "/x/dm/filter" in it.url.encodedPath })
    }

    @Test fun homeToPlayerTapLikeCancelReportAndBlock() {
        val app = rule.activity.application as SegmentApp
        press("测试投稿")
        val description = "弹幕 · demo"
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(description).assertIsDisplayed().performClick()
        assertTrue(app.requests.single { "/web/seg.so" in it }.endsWith("&segment_index=1"))
        press("点赞 4")
        assertFalse(app.portal.calls.any { "thumbup" in it.url.encodedPath })
        press("确认点赞")
        press("取消点赞 5")
        press("确认取消点赞")
        press("举报弹幕")
        press("取消")
        press("本机屏蔽发送者")
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isEmpty() }
        assertEquals("ab01", app.danmakuBlock.list(BlockKind.USER).single().value)
        val posts = app.portal.calls.filter { "thumbup" in it.url.encodedPath }
        assertEquals(listOf("1", "2"), posts.map {
            val form = it.body as FormBody
            form.value((0 until form.size).single { index -> form.name(index) == "op" })
        })
        assertFalse(app.portal.calls.any { "report/add" in it.url.encodedPath })
    }
}
