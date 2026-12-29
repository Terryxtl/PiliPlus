package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class IntroFilterApp : TestApp() {
    override val api = Bili { url ->
        when {
            "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
            "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
            "/view?" in url -> """{"code":0,"data":$VIDEO}"""
            "/reply/main?" in url -> """{"code":0,"data":{"cursor":{"is_end":true},"replies":[
                {"rpid":1,"content":{"message":" 视频简介内容 "}},{"rpid":2,"content":{"message":"视频简介内容不同"}}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = IntroFilterApp::class, qualifiers = "w411dp-h900dp")
class SocialSettingsEntryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun see(text: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(text)
    }

    @Test fun settingsHideOnlyExactVideoDescriptionAndRestoreLoadedRow() {
        val app = rule.activity.application as IntroFilterApp
        see("我的").performClick()
        rule.onNodeWithContentDescription("打开设置").performClick()
        see("评论设置").performScrollTo().performClick()
        see("屏蔽复制简介评论").performScrollTo().performClick()
        rule.waitForMainCallback { app.prefs.getBoolean("filterIntro", false) }
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithTag("settings-ready").fetchSemanticsNodes().size == 1 }
        repeat(2) { rule.onNodeWithContentDescription("返回").performClick() }
        see("首页").performClick()
        see("测试投稿").performClick()
        see("评论").performClick()
        see("视频简介内容不同").assertIsDisplayed()
        rule.onNodeWithText("视频简介内容").assertDoesNotExist()
        rule.runOnIdle { app.prefs.edit().remove("filterIntro").apply() }
        see("视频简介内容").assertIsDisplayed()
    }
}
