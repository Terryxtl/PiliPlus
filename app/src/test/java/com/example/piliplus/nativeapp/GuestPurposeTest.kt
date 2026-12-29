package com.example.piliplus.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

private fun Request.isUid(uid: Long) = header("Cookie").orEmpty().split("; ").contains("DedeUserID=$uid")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RoutedApp::class, qualifiers = "w411dp-h850dp")
class GuestPurposeTest {
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = kotlinx.coroutines.test.StandardTestDispatcher())
    private val app get() = rule.activity.application as RoutedApp
    private val accounts get() = app.accounts
    private val identity get() = accounts.state.value
    private val vault get() = app.storage.vault
    private val calls get() = app.portal.calls

    private fun see(label: String): SemanticsNodeInteraction {
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }
    private fun tap(label: String) {
        val node = see(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun prepare() {
        see("测试投稿")
        app.prepare()
    }
    private fun guest() {
        prepare()
        tap("我的")
        tap("账号管理")
        tap("切到游客主账号")
        see("账号模式 · 主账号为游客")
        assertNull(vault.roster().selected)
        assertEquals(listOf(42L, 84L), vault.roster().ids)
    }
    private fun choose(label: String, mid: Long) {
        tap(label)
        rule.onNode(hasText("UID $mid") and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(UI_WAIT) { identity.forUse(Purpose.entries.single { it.label == label })?.profile?.mid == mid }
        rule.waitForIdle()
    }
    private fun home() {
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("在线收藏").assertDoesNotExist()
        tap("首页")
    }

    @Test fun mineToGuestIndependentVideoAndHistoryStaySeparate() {
        guest()
        choose("视频取流", 84)
        choose("记录观看", 42)
        home()
        tap("测试投稿")
        see("480P")
        assertTrue(calls.single { it.url.encodedPath.endsWith("/playurl") }.isUid(84))
        assertTrue(calls.single { it.url.encodedPath == "/x/player/wbi/v2" }.isUid(42))
        assertTrue(identity is Identity.Guest)
        assertNull(vault.read())
        assertTrue(calls.none { it.method == "POST" })
    }

    @Test fun guestCourseUsesHistoryForCatalogAndVideoOnlyForStream() {
        guest()
        choose("视频取流", 84)
        choose("记录观看", 42)
        home()
        val catalog = "/pugv/view/web/season"
        val media = "/pugv/player/web/playurl"
        val original = app.portal.onCall
        app.portal.onCall = { request ->
            when (request.url.encodedPath) {
                catalog -> """{"code":0,"data":{"season_id":82,"title":"合成课程","rights":{"can_watch":1},
                    "episodes":[{"id":7,"aid":271,"cid":61,"title":"合成课时","status":2,"is_free":1}]}}"""
                media -> """{"code":-403,"message":"合成拒绝"}"""
                else -> original(request)
            }
        }
        rule.runOnIdle {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("https://www.bilibili.com/cheese/play/ep7"))
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .callActivityOnNewIntent(rule.activity, intent)
        }
        see("播放本集")
        assertTrue(calls.single { it.url.encodedPath == catalog }.isUid(42))
        assertFalse(calls.any { it.url.encodedPath == media })
        tap("播放本集")
        rule.waitUntil(UI_WAIT) { calls.any { it.url.encodedPath == media } }
        assertTrue(calls.single { it.url.encodedPath == media }.isUid(84))
        assertTrue(identity is Identity.Guest)
        assertTrue(calls.none { it.method == "POST" || it.url.encodedPath.startsWith("/pgc/") })
        assertTrue(media in Purpose.VIDEO.requestPaths())
        assertFalse(media in Purpose.HISTORY.requestPaths())
    }

    @Test fun guestFullRankingAndRefreshUseConsentingRecommendationOwner() {
        guest()
        choose("推荐", 84)
        choose("记录观看", 42)
        tap("个性化推荐")
        val base = app.portal.onCall
        val full = java.util.concurrent.atomic.AtomicInteger()
        app.portal.onCall = { request ->
            when (request.url.encodedPath.substringAfterLast('/')) {
                "rcmd" -> """{"code":0,"data":{"item":[$VIDEO]}}"""
                "ranking" -> if (request.url.queryParameter("limit") == "30")
                    """{"code":0,"data":{"top_list":[{"keyword":"合成榜首${full.incrementAndGet()}"}]}}"""
                    else """{"code":0,"data":{"list":[{"keyword":"合成热词"}]}}"""
                else -> base(request)
            }
        }
        home()
        tap("搜索视频、番剧、用户")
        see("合成热词")
        tap("完整榜单")
        see("合成榜首1")
        tap("刷新榜单")
        see("合成榜首2")
        val ranking = calls.filter { it.url.encodedPath.endsWith("/trending/ranking") }
        assertEquals(listOf("10", "30", "30"), ranking.map { it.url.queryParameter("limit") })
        assertTrue(ranking.all { it.isUid(84) && it.method == "GET" && it.url.queryParameter("access_key") == null })
        assertTrue(identity is Identity.Guest)
    }

    @Test fun guestSearchLiveListAndRoomUseOnlyTheirRespectiveOwners() {
        guest()
        choose("推荐", 84)
        choose("记录观看", 42)
        tap("个性化推荐")
        val base = app.portal.onCall
        app.portal.onCall = { request ->
            when (request.url.encodedPath.substringAfterLast('/')) {
                "rcmd" -> """{"code":0,"data":{"item":[$VIDEO]}}"""
                "ranking" -> """{"code":0,"data":{"list":[{"keyword":"独立搜索"}]}}"""
                "v2" -> """{"code":0,"data":{"result":[{"result_type":"video","data":[$VIDEO]}]}}"""
                "getUserRecommend" -> """{"code":0,"data":{"list":[{"roomid":41,"title":"独立直播"}]}}"""
                "getH5InfoByRoom" -> """{"code":0,"data":{"room_info":{"room_id":41,"uid":7,"title":"观看身份","live_status":1}}}"""
                "getRoomPlayInfo" -> """{"code":0,"data":{"room_id":41,"live_status":0}}"""
                else -> base(request)
            }
        }
        home()
        tap("搜索视频、番剧、用户")
        tap("独立搜索")
        see("测试投稿")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        tap("直播")
        tap("独立直播")
        see("未开播或已下播")
        for (suffix in listOf("/trending/ranking", "/search/all/v2", "/getUserRecommend"))
            assertTrue(suffix, calls.filter { it.url.encodedPath.endsWith(suffix) }.let { it.isNotEmpty() && it.all { r -> r.isUid(84) } })
        for (suffix in listOf("/getH5InfoByRoom", "/getRoomPlayInfo"))
            assertTrue(suffix, calls.single { it.url.encodedPath.endsWith(suffix) }.isUid(42))
        assertTrue(calls.none { it.method == "POST" || it.url.queryParameter("access_key") != null })
        assertTrue(identity is Identity.Guest)
    }

    @Test fun addOnlyImportsVerifiedCookieWithoutSelectingMain() {
        guest()
        tap("仅添加，不切换主账号")
        tap("Cookie")
        val portal = app.portal
        portal.onCall = { J2_NAV.replace("42", "126") }
        rule.runOnIdle {
            val field = rule.activity.window.decorView.findViewWithTag<android.widget.EditText>("本人账号的 Cookie")
            field.setText("SESSDATA=synthetic; bili_jct=fixture; DedeUserID=126")
        }
        tap("验证并导入")
        see("UID 126")
        assertTrue(identity is Identity.Guest)
        assertNull(vault.read())
        assertEquals(126L, vault.read(126).mid)
        assertTrue(calls.single { it.isUid(126) }.url.encodedPath.endsWith("/nav"))
        choose("视频取流", 126)
        assertNull(identity.forUse(Purpose.HISTORY))
    }

    @Test fun quickSwitchValidatesOnceAndDropsPreviousOptIns() {
        guest()
        choose("推荐", 84)
        tap("个性化推荐")
        val old = identity.forUse(Purpose.RECOMMEND)!!
        assertTrue(old.recommendations.value)
        tap("快速切换全部")
        tap("全部使用 UID 42")
        rule.waitUntil(UI_WAIT) { identity is Identity.Signed }
        assertFalse(old.recommendations.value)
        assertTrue(Purpose.entries.all { identity.forUse(it)?.profile?.mid == 42L })
        tap("快速切换全部")
        tap("全部使用游客")
        rule.waitUntil(UI_WAIT) { identity is Identity.Guest }
        assertTrue(Purpose.entries.all { identity.forUse(it) == null })
        assertTrue(vault.assignments(0).values.all { it == 0L })
        assertEquals(2, vault.roster().ids.size)
        assertTrue(calls.none { it.method == "POST" })
    }

    @Test fun restoreRetriesAnOfflineRoleAndNeverBorrowsOrRevivesAnExpiredOne() {
        prepare()
        assertTrue(accounts.switchMode(accounts.ticket(), 0, false))
        for (purpose in Purpose.entries) vault.assign(0, purpose, if (purpose == Purpose.VIDEO) 42 else 84)
        val base = app.portal.onCall
        app.portal.onCall = { if (it.isUid(84)) throw IOException("fixture offline") else base(it) }
        accounts.restore()
        assertNull(identity.forUse(Purpose.HISTORY))
        assertNull(identity.forUse(Purpose.RECOMMEND))
        assertEquals(84L, identity.pendingUses()[Purpose.RECOMMEND])
        assertEquals(42L, identity.forUse(Purpose.VIDEO)!!.profile.mid)
        assertEquals(1, calls.count { it.isUid(84) })
        app.portal.onCall = base
        accounts.restore()
        val old = identity.forUse(Purpose.HISTORY)!!
        val rec = identity.forUse(Purpose.RECOMMEND)!!
        old.setReporting(true)
        rec.personalize(true)
        assertThrows(Expired::class.java) { accounts.scoped(old) { profile(it) } }
        assertThrows(Expired::class.java) { accounts.scopedFor(old, Purpose.RECOMMEND) { profile(it) } }
        app.portal.onCall = { """{"code":-101}""" }
        assertThrows(Expired::class.java) { accounts.scopedFor(rec, Purpose.RECOMMEND) { profile(it) } }
        assertFalse(old.reportHistory.value)
        assertFalse(rec.recommendations.value)
        assertEquals(0L, vault.assignments(0)[Purpose.RECOMMEND])
        assertEquals(0L, vault.assignments(0)[Purpose.HISTORY])
        assertEquals(listOf(42L), vault.roster().ids)
        assertTrue(identity is Identity.Guest)
        assertEquals(42L, identity.forUse(Purpose.VIDEO)!!.profile.mid)
        val n = calls.size
        assertThrows(Expired::class.java) { accounts.scopedFor(old, Purpose.HISTORY) { profile(it) } }
        assertEquals(n, calls.size)
    }

    @Test fun sharedRenewableSlotRestoresOnceWithoutSelectingMain() {
        prepare()
        vault.replace(Session(42, "old", "fixture", "", "old-app", 1, "old-refresh"))
        assertTrue(accounts.switchMode(accounts.ticket(), 0, false))
        Purpose.entries.forEach { vault.assign(0, it, 42) }
        app.portal.onCall = { when {
            it.url.encodedPath.endsWith("/refresh_token") -> HD_GRANT
            "fake-session" in it.header("Cookie").orEmpty() -> J2_NAV
            else -> """{"code":-101}"""
        } }
        accounts.restore()
        assertTrue(identity is Identity.Guest)
        assertNull(vault.roster().selected)
        assertEquals("fake-refresh", vault.read(42).refresh)
        assertTrue(Purpose.entries.all { identity.forUse(it)?.session?.accessKey == "fake-app" })
        assertNull(calls.single { it.url.encodedPath.endsWith("/refresh_token") }.header("Cookie"))
        app.portal.onCall = { """{"code":-101}""" }
        accounts.restore()
        assertTrue(Purpose.entries.all { identity.forUse(it) == null })
        assertEquals(listOf(84L), vault.roster().ids)
    }

    @Test fun splitLiveViewerGetsOwnTicketAndLikeButCannotSendForMain() {
        prepare()
        val app = app
        assertTrue(accounts.assign(accounts.ticket(), identity, Purpose.HISTORY, 84))
        val viewer = identity.forUse(Purpose.HISTORY)!!
        val main = (identity as Identity.Signed).account
        val base = app.portal.onCall
        app.portal.onCall = { request -> when (request.url.encodedPath.substringAfterLast('/')) {
            "getDanmuInfo" -> """{"code":0,"data":{"token":"ticket84","host_list":[{"host":"a.bilibili.com","wss_port":443}]}}"""
            "likeReportV3", "send" -> """{"code":0,"data":{}}"""
            else -> base(request)
        } }
        val ticket = runBlocking { app.roomTicket(41, viewer) }
        assertTrue(ticket.valid())
        assertEquals(84L, ticket.uid)
        assertTrue(calls.last().isUid(84))
        assertThrows(Expired::class.java) { runBlocking { app.roomTicket(41, main) } }
        assertThrows(Expired::class.java) { accounts.scoped(viewer) { sendLiveMessage(it, 41, "fixture") } }
        val room = Room(41, "合成", "主播", 7, "", "", "", 1)
        accounts.scopedFor(viewer, Purpose.HISTORY) { likeLiveRoom(it, room, viewer.profile.webKey, 2) }
        val like = calls.last()
        assertTrue(like.isUid(84))
        val body = like.body as okhttp3.FormBody
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("84", fields["uid"])
        assertEquals("b", fields["csrf"])
        accounts.scoped(main) { sendLiveMessage(it, 41, "fixture", main.profile.webKey) }
        assertTrue(calls.last().isUid(42))
        assertTrue(accounts.assign(accounts.ticket(), identity, Purpose.HISTORY, 0))
        assertFalse(ticket.valid())
        assertNull(identity.forUse(Purpose.HISTORY))
        assertTrue(identity is Identity.Signed)
    }

    @Test fun restrictedRoutesRevokedConsentAndIncognitoCannotReuseSelectedCookies() {
        prepare()
        val app = app
        assertTrue(accounts.assign(accounts.ticket(), identity, Purpose.RECOMMEND, 84))
        val rec = identity.forUse(Purpose.RECOMMEND)!!
        rec.personalize(true)
        val reader = app.reader(identity, Purpose.RECOMMEND)
        val n = calls.size
        assertThrows(IllegalArgumentException::class.java) { runBlocking { reader.read { room(41) } } }
        rec.personalize(false)
        rec.personalize(true)
        assertThrows(AccountFailure::class.java) { runBlocking { reader.read { trending() } } }
        app.prefs.edit().putBoolean("private", true).apply()
        val guestReader = app.reader(identity, Purpose.RECOMMEND)
        assertNull(guestReader.owner)
        assertEquals(listOf("编程"), runBlocking { guestReader.read { trending() } })
        assertEquals(n, calls.size)
    }
}
