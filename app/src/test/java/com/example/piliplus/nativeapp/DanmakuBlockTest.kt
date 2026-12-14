package com.example.piliplus.nativeapp

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DanmakuBlockTest {
    private fun bullet(message: String, user: String = "") = Bullet(0, 1, 0, message, user)
    private fun filter(vararg rules: Pair<BlockKind, String>) =
        BlockState(true, rules.map { (kind, value) -> BlockRule(kind, checkBlockRule(kind, value).getOrThrow()) }).filter!!

    @Test fun keywordIgnoresCase() {
        val filter = filter(BlockKind.KEYWORD to "Hello")
        assertTrue(filter.blocked(bullet("say hELLo there")))
        assertFalse(filter.blocked(bullet("hell o")))
    }

    @Test fun regexMatchesAndAcceptsSlashes() {
        val filter = filter(BlockKind.REGEX to "/^2{3,}$/", BlockKind.REGEX to "ab+c")
        assertTrue(filter.blocked(bullet("22222")))
        assertTrue(filter.blocked(bullet("xxABBBCxx")))
        assertFalse(filter.blocked(bullet("22 2")))
        assertEquals("^2{3,}$", checkBlockRule(BlockKind.REGEX, "/^2{3,}$/").getOrThrow())
    }

    @Test fun badRegexIsRejectedAtInput() {
        for (bad in listOf("(", "[a-", "*x", "a*", ".*", "x".repeat(BLOCK_RULE_MAX + 1), "")) {
            assertTrue(bad, checkBlockRule(BlockKind.REGEX, bad).isFailure)
        }
        assertTrue(checkBlockRule(BlockKind.KEYWORD, "   ").isFailure)
    }

    @Test fun userMatchesUidOrSenderHash() {
        assertEquals("83dcefb7", senderHash("1"))
        val byUid = filter(BlockKind.USER to "1")
        assertTrue(byUid.blocked(bullet("任意", "83dcefb7")))
        assertTrue(byUid.blocked(bullet("任意", "83DCEFB7")))
        assertFalse(byUid.blocked(bullet("任意", "deadbeef")))
        assertFalse(byUid.blocked(bullet("任意")))
        val byHash = filter(BlockKind.USER to "0ABC")
        assertTrue(byHash.blocked(bullet("任意", "abc")))
        assertTrue(checkBlockRule(BlockKind.USER, "not-a-user").isFailure)
    }

    @Test fun parsingKeepsSenderHash() {
        val xml = """<i><d p="1,1,25,255,0,0,83dcefb7,1">有哈希</d><d p="2,1,25,255">无哈希</d></i>"""
        val list = parseDanmaku(xml.toByteArray())
        assertEquals(listOf("83dcefb7", ""), list.map { it.user })
    }

    @Test fun noRulesOrSwitchedOffMeansNoFilter() {
        assertNull(BlockState().filter)
        assertNull(BlockState(false, listOf(BlockRule(BlockKind.KEYWORD, "x"))).filter)
    }

    @Test fun storePersistsRules() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("block_test", Context.MODE_PRIVATE)
        val store = DanmakuBlockStore(prefs)
        assertNull(store.add(BlockKind.KEYWORD, " 剧透 "))
        assertNotNull(store.add(BlockKind.KEYWORD, "剧透"))
        assertNotNull(store.add(BlockKind.REGEX, "("))
        assertNull(store.add(BlockKind.USER, "1"))
        store.setEnabled(false)
        val reloaded = DanmakuBlockStore(prefs)
        assertEquals(listOf(BlockRule(BlockKind.KEYWORD, "剧透")), reloaded.list(BlockKind.KEYWORD))
        assertEquals(1, reloaded.state.value.count(BlockKind.USER))
        assertFalse(reloaded.state.value.enabled)
        reloaded.remove(BlockRule(BlockKind.KEYWORD, "剧透"))
        assertTrue(DanmakuBlockStore(prefs).list(BlockKind.KEYWORD).isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class DanmakuBlockPageTest {
    @get:Rule val rule = createComposeRule()

    private fun see(text: String) {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun addRejectAndDeleteRules() {
        val app = RuntimeEnvironment.getApplication() as PiliApp
        rule.setContent { CompositionLocalProvider(LocalApp provides app) { DanmakuBlockPage {} } }
        see("关键词(0)")
        see("暂无关键词规则")
        rule.onNode(hasSetTextAction()).performTextInput("剧透")
        rule.onNodeWithText("添加").performClick()
        see("关键词(1)")
        see("剧透")
        rule.onNodeWithText("正则(0)").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("(")
        rule.onNodeWithText("添加").performClick()
        see("正则表达式无效")
        rule.onNodeWithText("正则(0)").assertExists()
        rule.onNodeWithText("关键词(1)").performClick()
        rule.onNodeWithContentDescription("删除").performClick()
        see("关键词(0)")
        assertTrue(app.danmakuBlock.list(BlockKind.KEYWORD).isEmpty())
    }
}
