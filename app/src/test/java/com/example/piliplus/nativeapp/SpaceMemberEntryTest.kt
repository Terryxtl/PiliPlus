package com.example.piliplus.nativeapp

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

private const val EMPTY_SPACE = """{"code":0,"data":{}}"""
private const val HIDDEN_SPACE = """{"code":53013,"message":"用户隐私设置未公开"}"""

open class MemberFixture : TestApp() {
    val requests = CopyOnWriteArrayList<HttpUrl>()
    @Volatile var foldersPrivate = true
    @Volatile var relation = 0
    @Volatile var failPage = false
    val portal = FakePortal().apply {
        onCall = { request ->
            val url = request.url
            when (url.encodedPath) {
                "/x/web-interface/nav" -> FakePortal.profile
                "/x/member/web/account" -> """{"code":0,"data":{"mid":42,"uname":"模拟账号","sign":"旧签名","sex":"女","birthday":"2000-02-29"}}"""
                "/x/relation" -> """{"code":0,"data":{"mid":7,"attribute":$relation}}"""
                "/x/relation/modify" -> {
                    val form = request.body as FormBody
                    val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
                    check(fields["fid"] == "7" && fields["csrf"] == "mock-csrf")
                    relation = when (fields["act"]) {
                        "1" -> 2
                        "2", "6" -> 0
                        "5" -> 128
                        else -> error("unexpected change")
                    }
                    EMPTY_SPACE
                }
                "/x/polymer/web-dynamic/v1/feed/space" -> {
                    val page = if (url.queryParameter("offset") == "next") 2 else 1
                    """{"code":0,"data":{"offset":"next","has_more":true,"items":[{"id_str":"10$page","type":"DYNAMIC_TYPE_WORD",
                       "modules":{"module_author":{"mid":42,"name":"模拟账号"},"module_dynamic":{"desc":{"text":"动态正文$page"}}}}]}}"""
                }
                else -> """{"code":-352}"""
            }
        }
    }
    override val accounts get() = portal.accounts
    override val api = Bili { raw ->
        val url = raw.toHttpUrl()
        requests += url
        val page = url.queryParameter("pn")
        when (url.encodedPath) {
            "/x/web-interface/nav" -> HOME_NAV
            "/x/web-interface/card" -> """{"code":0,"data":{"card":{"mid":"${url.queryParameter("mid")}","name":"测试空间","attention":1,"fans":2}}}"""
            "/x/v2/space" -> EMPTY_SPACE
            "/x/space/wbi/arc/search" -> {
                val zone = url.queryParameter("tid")
                val sort = url.queryParameter("order")
                if (failPage && page == "2") """{"code":-352}"""
                else """{"code":0,"data":{"list":{"tlist":{"4":{"name":"游戏","count":35}},
                    "vlist":[{"title":"投稿-$zone-$sort-$page","bvid":"BV17x411w7KC"}]},"page":{"count":35}}}"""
            }
            "/x/v3/fav/folder/created/list" -> if (foldersPrivate) HIDDEN_SPACE else
                """{"code":0,"data":{"list":[{"id":3,"title":"自建夹"},{"id":5,"title":"私密夹","attr":1}]}}"""
            "/x/v3/fav/folder/collected/list" -> if (page == "1")
                """{"code":0,"data":{"list":[{"id":21,"type":21,"title":"订阅合集"}],"has_more":true}}"""
            else """{"code":0,"data":{"list":[{"id":22,"type":11,"title":"订阅夹"}],"has_more":false}}"""
            "/x/space/fav/season/list" -> """{"code":0,"data":{"medias":[$VIDEO],"has_more":false}}"""
            "/x/v3/fav/resource/list" -> """{"code":0,"data":{"medias":[{"bvid":"BV17x411w7KC","title":"收藏视频"}]}}"""
            "/x/polymer/web-dynamic/v1/feed/space/search" ->
                """{"code":0,"data":{"items":[{"id_str":"110","modules":{"module_dynamic":{"desc":{"text":"搜索命中"}}}}]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
}

class SignedMemberFixture : MemberFixture() {
    init { portal.vault.stored = Session(42, "synthetic", "mock-csrf") }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SignedMemberFixture::class, qualifiers = "w411dp-h900dp")
class SpaceMemberEntryTest {
    // Schedule IO completions on the Compose test clock, outside the current layout pass.
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = rule.activity.application as MemberFixture
    private val writes get() = app.portal.calls.filter { it.method == "POST" }

    private fun enter(mid: Int = 7) {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value !is Identity.Checking }
        rule.runOnIdle {
            val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://space.bilibili.com/$mid"))
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity, link)
        }
        see("测试空间")
    }

    private fun see(label: String): SemanticsNodeInteraction {
        try {
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Missing $label " + rule.onRoot().printToString(), e)
        }
        return rule.onNodeWithText(label)
    }

    private fun tap(label: String) {
        val node = see(label)
        if (hasAnyAncestor(hasScrollAction()).matches(node.fetchSemanticsNode())) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun icon(label: String) = rule.onNodeWithContentDescription(label).assertIsDisplayed().performClick()

    @Test fun submissionZoneSortRetrySearchAndReturnRestoreThePage() {
        enter()
        icon("收起资料")
        tap("投稿")
        see("投稿-0-pubdate-1")
        tap("游戏 35")
        see("投稿-4-pubdate-1")
        tap("最多收藏")
        see("投稿-4-stow-1")
        app.failPage = true
        tap("下一页")
        see("接口 -352 · 服务限制了本次访问，请稍后重试")
        app.failPage = false
        tap("重试")
        see("投稿-4-stow-2").assertIsDisplayed()
        icon("搜索空间")
        rule.onNode(hasSetTextAction()).performTextInput("词")
        tap("动态")
        tap("搜索")
        see("搜索命中")
        icon("返回")
        see("投稿-4-stow-2").assertIsDisplayed()
        see("游戏 35").assertIsSelected()
        see("下一页").assertIsNotEnabled()
        val query = app.requests.last { it.encodedPath.endsWith("/arc/search") }
        assertEquals("2", query.queryParameter("pn"))
        assertEquals("4", query.queryParameter("tid"))
        assertEquals("stow", query.queryParameter("order"))
        assertTrue(writes.isEmpty())
    }

    @Test fun separateFolderPaginationPrivacySeasonAndBothBackPaths() {
        enter()
        icon("收起资料")
        tap("收藏")
        see("该用户未公开这一栏")
        app.foldersPrivate = false
        tap("重试")
        see("自建夹")
        rule.onNodeWithText("私密夹").assertDoesNotExist()
        tap("创建的收藏夹")
        rule.onNodeWithText("自建夹").assertDoesNotExist()
        tap("加载更多")
        see("订阅夹")
        tap("订阅合集")
        see("测试投稿").assertIsDisplayed()
        assertEquals("21", app.requests.last { it.encodedPath.endsWith("/season/list") }.queryParameter("season_id"))
        icon("返回")
        tap("订阅夹")
        see("收藏视频")
        tap("最多播放")
        rule.waitUntil(UI_WAIT) { app.requests.any { it.queryParameter("order") == "view" } }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        see("订阅夹").assertIsDisplayed()
        assertEquals(2, app.requests.count { it.encodedPath.endsWith("/collected/list") })
        assertTrue(writes.isEmpty())
    }

    @Test fun relationshipChangesRequireConfirmationAndReloadServerState() {
        enter()
        tap("在线关注")
        see("关注这个用户？")
        assertTrue(writes.isEmpty())
        tap("取消")
        assertTrue(writes.isEmpty())
        tap("在线关注")
        tap("确认")
        see("已关注 · 在线")
        see("设置分组")
        tap("加入黑名单")
        assertEquals(1, writes.size)
        tap("确认")
        tap("移除黑名单")
        rule.onNodeWithText("发私信").assertDoesNotExist()
        tap("确认")
        see("在线关注")
        assertEquals(3, writes.size)
    }

    @Test fun ownDraftDoesNotWriteOrAlterServerFieldsAndTimelineStopsAtRepeatedCursor() {
        enter(42)
        tap("编辑资料")
        tap("昵称")
        rule.onNode(hasSetTextAction()).performTextReplacement("演示昵称")
        see("复制昵称").assertIsEnabled()
        tap("取消")
        tap("性别")
        tap("男")
        tap("取消")
        tap("出生年月")
        rule.onNode(hasSetTextAction()).performTextReplacement("2001-02-29")
        see("请输入有效日期，如 2000-01-01")
        see("复制出生年月").assertIsNotEnabled()
        tap("取消")
        see("2000-02-29")
        icon("返回")
        see("空间隐私")
        icon("收起资料")
        tap("动态")
        see("发动态")
        see("动态正文1")
        tap("加载更多")
        see("动态正文2")
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        assertTrue(writes.isEmpty())
    }

    @Test @Config(application = MemberFixture::class)
    fun guestShopLaunchesBrowserChooserInsteadOfReopeningMember() {
        enter()
        icon("更多空间内容")
        tap("商品橱窗")
        tap("在浏览器打开空间")
        val chooser = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val target = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals("https://space.bilibili.com/7", target.dataString)
        assertTrue(app.portal.calls.isEmpty())
    }
}
