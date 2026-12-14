package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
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

private const val DEVICES = """{"code":0,"data":{"devices":[
    {"device_name":"合成手机","latest_login_at":"2026-12-01 10:00","source":"APP","is_current_device":true},
    {"device_name":"  ","latest_login_at":"2026-11-01"},
    {"device_name":"合成电脑","latest_login_at":"2026-11-20 08:00","source":"网页","is_current_device":false}]}}"""
private const val LOGIN_LOG = """{"code":0,"data":{"count":2,"list":[
    {"ip":"10.0.0.1","time":1,"time_at":"2026-12-01 10:00:00","geo":"合成地区"},{"ip":"x","time_at":""}]}}"""
private const val COIN_LOG = """{"code":0,"data":{"count":3,"list":[
    {"time":"2026-12-01 10:00:00","delta":-1,"reason":"给视频打赏"},
    {"time":"2026-12-02 10:00:00","delta":0.1,"reason":"合成奖励"},
    {"time":"","delta":5,"reason":"坏行"}]}}"""
private const val SUBS = """{"code":0,"data":{"count":3,"has_more":false,"list":[
    {"id":5,"type":21,"title":"合集甲","cover":"//i0.hdslb.com/c.jpg","upper":{"name":"UP甲","mid":8},"media_count":3,"view_count":12345},
    {"id":6,"type":11,"title":"收藏夹乙","upper":{"name":"UP乙","mid":9},"media_count":2,"state":1},
    {"id":0,"type":21,"title":"坏订阅"}]}}"""
private const val SEASON = """{"code":0,"data":{"info":{"id":5,"type":21,"title":"合集甲","upper":{"name":"UP甲","mid":8},"media_count":2,"cnt_info":{"play":300}},
    "medias":[{"id":1,"title":"合集视频","cover":"http://i0.hdslb.com/v.jpg","duration":125,"bvid":"BV17x411w7KC","upper":{"name":"UP甲"},"cnt_info":{"play":12000}},
      {"id":2,"title":"无效视频","bvid":"bad"}]}}"""
private const val MEDALS = """{"code":0,"data":{"total_number":2,"page_info":{"has_more":false},
    "special_list":[{"medal":{"intimacy":120,"next_intimacy":1500,"today_feed":20,"day_limit":1500,"wearing_status":1},
      "anchor_info":{"nick_name":"主播甲"},"uinfo_medal":{"name":"甲牌","level":5,"id":11,"ruid":101}}],
    "list":[{"medal":{"intimacy":3,"next_intimacy":200,"today_feed":0,"day_limit":1500,"wearing_status":0},
      "anchor_info":{"nick_name":"主播乙"},"uinfo_medal":{"name":"乙牌","level":2,"id":12,"ruid":102}},
      {"medal":{},"anchor_info":{"nick_name":"坏勋章"},"uinfo_medal":{}}]}}"""
private const val PRIVACY = """{"code":0,"data":{"privacy":{"fav_video":1,"bangumi":0,"coins_video":1,
    "disable_following":0,"disable_show_fans":1,"close_space_medal":1,"live_playback":1}}}"""

private fun toolsFixture(request: Request): String {
    val path = request.url.encodedPath
    return when {
        path.endsWith("/nav") -> FakePortal.profile
        request.method == "POST" -> """{"code":0}"""
        path == "/x/safecenter/user_login_devices" -> DEVICES
        path == "/x/member/web/login/log" -> LOGIN_LOG
        path == "/x/member/web/coin/log" || path == "/x/member/web/exp/log" -> COIN_LOG
        path == "/x/v3/fav/folder/collected/list" -> SUBS
        path == "/x/space/fav/season/list" -> SEASON
        path == "/xlive/app-ucenter/v1/fansMedal/panel" -> MEDALS
        path == "/x/space/setting/app" -> PRIVACY
        else -> """{"code":-352}"""
    }
}

private fun Request.form(): Map<String, String> {
    val body = body as FormBody
    return (0 until body.size).associate { body.name(it) to body.value(it) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ToolsApp::class)
class AccountToolsApiTest {
    private val f = FakePortal()
    private fun active(): Active = f.signIn().also { f.onCall = ::toolsFixture }

    @Test fun loginDevicesUsePassportHostAndDropUnnamed() {
        val active = active()
        val devices = f.accounts.scoped(active) { loginDevices(it) }
        assertEquals(listOf(LoginDevice("合成手机", "2026-12-01 10:00", "APP", true),
            LoginDevice("合成电脑", "2026-11-20 08:00", "网页", false)), devices)
        val call = f.calls.last()
        assertEquals("passport.bilibili.com", call.url.host)
        assertEquals("GET", call.method)
        assertTrue(call.header("Cookie")!!.contains("SESSDATA=synthetic"))
        // A refusal of the web cookie must not sign the account out.
        f.onCall = { """{"code":-101}""" }
        assertThrows(AccountFailure::class.java) { f.accounts.scoped(active) { loginDevices(it) } }
        assertTrue(f.accounts.state.value is Identity.Signed)
        assertNotNull(f.vault.stored)
    }

    @Test fun logsParseNumbersAndDropRowsWithoutTime() {
        val active = active()
        val login = f.accounts.scoped(active) { accountLog(it, AccountLog.LOGIN) }
        assertEquals(listOf(listOf("2026-12-01 10:00:00", "10.0.0.1", "合成地区")), login)
        assertEquals("jsonp", f.calls.last().url.queryParameter("jsonp"))
        assertEquals("333.33", f.calls.last().url.queryParameter("web_location"))
        val coins = f.accounts.scoped(active) { accountLog(it, AccountLog.COIN) }
        assertEquals(listOf(listOf("2026-12-01 10:00:00", "-1", "给视频打赏"),
            listOf("2026-12-02 10:00:00", "0.1", "合成奖励")), coins)
        f.accounts.scoped(active) { accountLog(it, AccountLog.EXP) }
        assertEquals("/x/member/web/exp/log", f.calls.last().url.encodedPath)
    }

    @Test fun subscriptionsAndSeasonContents() {
        val active = active()
        val batch = f.accounts.scoped(active) { subscriptions(it, 2) }
        assertEquals(listOf(5L, 6L), batch.items.map { it.id })
        assertFalse(batch.more)
        val first = batch.items[0]
        assertEquals("subscription:21:5", first.route)
        assertEquals("合集", first.typeLabel)
        assertEquals("https://i0.hdslb.com/c.jpg", first.cover)
        assertEquals(12345L, first.views)
        assertTrue(batch.items[1].invalid)
        assertEquals("收藏夹", batch.items[1].typeLabel)
        val query = f.calls.last().url
        assertEquals("42", query.queryParameter("up_mid"))
        assertEquals("2", query.queryParameter("pn"))

        val contents = f.accounts.scoped(active) { seasonContents(it, 5, 1) }
        assertEquals("合集甲", contents.info!!.title)
        assertEquals(300L, contents.info!!.views)
        val video = contents.videos.single()
        assertEquals("BV17x411w7KC", video.id)
        assertEquals("https://i0.hdslb.com/v.jpg", video.image)
        assertEquals("2:05 · 1.2万 播放", video.info)
        assertEquals("5", f.calls.last().url.queryParameter("season_id"))
    }

    @Test fun cancelSubscriptionPostsTheRightEndpoint() {
        val active = active()
        val folders = f.accounts.scoped(active) { subscriptions(it, 1) }.items
        f.accounts.scoped(active) { cancelSubscription(it, folders[0]) }
        var post = f.calls.last()
        assertEquals("/x/v3/fav/season/unfav", post.url.encodedPath)
        assertEquals(mapOf("platform" to "web", "season_id" to "5", "csrf" to "mock-csrf"), post.form())
        f.accounts.scoped(active) { cancelSubscription(it, folders[1]) }
        post = f.calls.last()
        assertEquals("/x/v3/fav/folder/unfav", post.url.encodedPath)
        assertEquals(mapOf("media_id" to "6", "csrf" to "mock-csrf"), post.form())
    }

    @Test fun medalsMergeSpecialListAndWearForms() {
        val active = active()
        val batch = f.accounts.scoped(active) { fansMedals(it, 1) }
        assertEquals(listOf(11L, 12L), batch.medals.map { it.id })
        assertEquals(2, batch.total)
        assertFalse(batch.more)
        val first = batch.medals[0]
        assertEquals(FansMedal(11, "甲牌", 5, "主播甲", 101, 120, 1500, 20, 1500, true), first)
        assertEquals("api.live.bilibili.com", f.calls.last().url.host)
        assertEquals("20", f.calls.last().url.queryParameter("page_size"))
        f.accounts.scoped(active) { wearMedal(it, 12) }
        val wear = f.calls.last()
        assertEquals("/xlive/app-ucenter/v1/fansMedal/wear", wear.url.encodedPath)
        assertEquals(mapOf("medal_id" to "12", "target_id" to "0", "room_id" to "0", "csrf_token" to "mock-csrf",
            "csrf" to "mock-csrf"), wear.form())
        f.accounts.scoped(active) { takeOffMedal(it) }
        assertEquals("/xlive/app-ucenter/v1/fansMedal/take_off", f.calls.last().url.encodedPath)
        assertFalse(f.calls.last().form().containsKey("medal_id"))
    }

    @Test fun privacySwitchesHonourReverseKeysAndSkipUnknown() {
        val active = active()
        val groups = f.accounts.scoped(active) { spacePrivacy(it) }
        assertEquals(listOf(9, 3, 3), groups.map { it.size })
        val all = groups.flatten().associateBy { it.key }
        assertTrue(all.getValue("fav_video").on)
        assertFalse(all.getValue("bangumi").on)
        assertTrue(all.getValue("disable_following").on)
        assertFalse(all.getValue("disable_show_fans").on)
        assertFalse(all.getValue("close_space_medal").on)
        assertNull(all.getValue("comic").value)
        assertEquals(0, all.getValue("close_space_medal").turned(true).value)
        assertEquals(1, all.getValue("bangumi").turned(true).value)
        assertEquals(mapOf("fav_video" to 1, "bangumi" to 0, "coins_video" to 1, "disable_following" to 0,
            "disable_show_fans" to 1, "close_space_medal" to 1, "live_playback" to 1), privacyForm(groups))
        assertTrue(f.calls.none { it.method == "POST" })
    }

    @Test fun savedRepliesRoutesAndLocalStore() {
        val app = RuntimeEnvironment.getApplication() as PiliApp
        assertEquals(aidToBvid(170001), SavedReply(1, 170001, 1, "a", 1).route)
        assertEquals("article:42", SavedReply(2, 42, 12, "b", 2).route)
        assertEquals("dynamic:900000000000000001", SavedReply(3, 900000000000000001, 17, "c", 3).route)
        assertNull(SavedReply(4, 5, 11, "d", 4).route)
        assertNull(savedReplyFrom(JSONObject("""{"rpid":0,"oid":3}""")))
        val reply = savedReplyFrom(JSONObject("""{"rpid":7,"oid":170001,"type":1,"ctime":50,"content":{"message":"合成评论"}}"""))!!
        assertEquals(SavedReply(7, 170001, 1, "合成评论", 50), reply)
        MyReplies.record(app, reply)
        MyReplies.record(app, SavedReply(8, 42, 12, "较新", 60))
        MyReplies.record(app, reply)
        assertEquals(listOf(8L, 7L), MyReplies.list(app).map { it.rpid })
        MyReplies.remove(app, 8)
        assertEquals(listOf(reply), MyReplies.list(app))
        app.prefs.edit().putBoolean("saveReply", false).commit()
        MyReplies.record(app, SavedReply(9, 1, 1, "不保存", 70))
        assertEquals(listOf(7L), MyReplies.list(app).map { it.rpid })
    }
}

class ToolsApp : TestApp() {
    val portal = FakePortal().apply {
        vault.stored = Session(42, "synthetic", "mock-csrf")
        onCall = ::toolsFixture
    }
    override val accounts get() = portal.accounts
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ToolsApp::class)
class AccountToolsEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ToolsApp
    private val opened = mutableListOf<String>()
    private val posts get() = app.portal.calls.filter { it.method == "POST" }

    private fun show(page: @Composable () -> Unit) {
        val application = app
        rule.setContent {
            CompositionLocalProvider(LocalApp provides application) { MaterialTheme { page() } }
        }
    }

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    private fun dialogButton(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    @Test fun wearMedalOnlyAfterConfirmation() {
        show { FansMedalsPage({ opened += it }, {}) }
        see("主播乙")
        see("粉丝勋章(2)")
        rule.onNodeWithText("佩戴").performSemanticsAction(SemanticsActions.OnClick)
        see("佩戴这个粉丝勋章？")
        dialogButton("取消").performClick()
        rule.waitForIdle()
        assertTrue(posts.isEmpty())
        rule.onNodeWithText("佩戴").performSemanticsAction(SemanticsActions.OnClick)
        see("佩戴这个粉丝勋章？")
        dialogButton("佩戴").performClick()
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        assertEquals("12", posts.single().form()["medal_id"])
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        // The previously worn medal is now offered for wearing, the chosen one for taking off.
        rule.onAllNodesWithText("取消佩戴").assertCountEquals(1)
        rule.onAllNodesWithText("佩戴").assertCountEquals(1)
        rule.onNodeWithText("主播乙").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("user:102"), opened)
    }

    @Test fun cancelSubscriptionAfterConfirmationAndOpenDetail() {
        show { SubscriptionsPage({ opened += it }, {}) }
        see("合集甲")
        see("收藏夹乙")
        rule.onNodeWithText("合集甲").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("subscription:21:5"), opened)
        // An invalid subscription only shows a notice.
        rule.onNodeWithText("收藏夹乙").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, opened.size)
        rule.onAllNodesWithContentDescription("取消订阅")[0].performSemanticsAction(SemanticsActions.OnClick)
        see("确定取消订阅吗？")
        assertTrue(posts.isEmpty())
        dialogButton("取消订阅").performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("合集甲").fetchSemanticsNodes().isEmpty() }
        assertEquals("/x/v3/fav/season/unfav", posts.single().url.encodedPath)
        assertEquals("5", posts.single().form()["season_id"])
    }

    @Test fun spaceSettingsSaveOnlyAfterConfirmation() {
        show { SpaceSettingsPage({ opened += it }, {}) }
        see("公开我的追番追剧")
        rule.onNodeWithText("公开我的追番追剧").performClick()
        rule.onNodeWithText("保存").performClick()
        see("开启：公开我的追番追剧")
        assertTrue(posts.isEmpty())
        dialogButton("保存").performClick()
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        val form = posts.single().form()
        assertEquals("/x/space/privacy/batch/modify", posts.single().url.encodedPath)
        assertEquals("1", form["bangumi"])
        assertEquals("1", form["fav_video"])
        assertEquals("mock-csrf", form["csrf"])
        assertFalse(form.containsKey("comic"))
    }

    @Test fun logTabsSwitch() {
        show { AccountLogsPage("accountLogs:2", { opened += it }, {}) }
        see("硬币记录")
        see("给视频打赏")
        rule.onNodeWithText("登录").performClick()
        see("合成地区")
        see("登录记录")
    }

    @Test fun loginDevicesMarkThisDevice() {
        show { LoginDevicesPage({ opened += it }, {}) }
        see("合成电脑")
        rule.onNodeWithText("合成手机").assertExists()
        rule.onAllNodesWithText("(本机)").assertCountEquals(1)
        assertTrue(posts.isEmpty())
    }
}
