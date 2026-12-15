package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.FormBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal const val GAP_SHOP = """{"code":0,"data":{"haveNextPage":true,"nextSearchAfter":8,"showMoreTab":true,
 "showMoreDesc":"查看全部商品","clickUrl":"https://mall.bilibili.com/neul/index.html?url=https%3A%2F%2Fmall.bilibili.com%2Fall",
 "data":[
 {"contentId":"c1","title":"周边手办","cover":{"url":"//i0.hdslb.com/shop.jpg"},"cardUrl":"https://mall.bilibili.com/detail?id=1",
  "belowLabels":[{"title":"包邮"},{"title":"现货"}],"netPrice":{"pricePrefix":"券后","priceSymbol":"¥","netPrice":"99"},
  "benefitInfos":[{"prefix":"满","amount":"100","suffix":"减10"}],"itemSourceName":"会员购"},
 {"itemCode":77,"title":"外部商品","cardUrl":"https://shop.example.com/item/77"},
 {"contentId":"c3","title":"坏链接","cardUrl":"javascript:alert(1)"},
 {"contentId":"","title":"没有编号"},
 {"contentId":"c5","title":""}]}}"""

private const val GAP_HOME = """{"archive":{"count":40,"item":[{"param":"170001","title":"主页视频","cover":"//i0.hdslb.com/v.jpg","play":12},{"title":"无编号"}]},
 "favourite2":{"count":2,"item":[{"media_id":100,"title":"公开夹","cover":"http://i0.hdslb.com/f.jpg","media_count":5},{"title":"坏"}]},
 "coin_archive":{"count":0,"item":[]},
 "like_archive":{"count":1,"item":[{"bvid":"BV17x411w7KC","title":"点赞的视频"}]},
 "article":{"count":1,"item":[{"id":123,"title":"专栏一"}]},
 "audios":{"count":1,"item":[{"id":5,"title":"音频一"}]},
 "comic":{"count":1,"item":[{"param":"9","title":"漫画一"}]},
 "season":{"count":3,"item":[{"param":"33","title":"追番一"},{"param":"0","title":"坏"}]}}"""

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpaceGapsApiTest {
    @Test fun collectionRoutesCarryTheName() {
        val season = SpaceCollection(7, false, "合集:一")
        assertEquals("spaceSeason:42:7", spaceCollectionRoute(42, season))
        val named = spaceCollectionRoute(42, season, withName = true)
        assertTrue(named.startsWith("spaceSeason:42:7:"))
        assertEquals(SpaceExtraRoute.Collection(42, 7, false, "合集:一"), parseSpaceExtraRoute(named))
        assertEquals(SpaceExtraRoute.Collection(42, 9, true, ""), parseSpaceExtraRoute("spaceSeries:42:9"))
        assertEquals("spaceSeries:42:9", spaceCollectionRoute(42, SpaceCollection(9, true, " "), withName = true))
        assertNull(parseSpaceExtraRoute("spaceExtra:audio:42:x"))
        assertNull(parseSpaceExtraRoute("spaceSeason:42:7:a:b"))
    }

    @Test fun shopItemsParseAndRouteByHost() {
        val page = parseShopPage(JSONObject(GAP_SHOP).getJSONObject("data"))
        assertEquals(listOf("c1", "77", "c3"), page.items.map { it.id })
        val first = page.items[0]
        assertEquals("https://i0.hdslb.com/shop.jpg", first.cover)
        assertEquals("券后 ¥99", first.price)
        assertEquals("包邮|现货", first.labels)
        assertEquals("满100减10", first.benefit)
        assertEquals("来自会员购", first.source)
        assertEquals("https://mall.bilibili.com/detail?id=1", first.route)
        assertEquals(webRouteFor("https://shop.example.com/item/77"), page.items[1].route)
        assertEquals("", page.items[2].route)
        assertEquals(8L, page.next)
        assertEquals("查看全部商品", page.moreText)
        assertEquals("https://mall.bilibili.com/all", page.moreRoute)
        assertEquals("", shopItemRoute("https://user@mall.bilibili.com/x"))
        assertEquals("https://b23.tv/abc", shopItemRoute("http://b23.tv/abc"))
        assertNull(parseShopPage(JSONObject("""{"haveNextPage":true,"nextSearchAfter":8,"data":[]}""")).next)
    }

    @Test fun shopIsAnAppSignedJsonPostToTheMall() {
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { GAP_SHOP }
        val page = f.accounts.scoped(active) { spaceShop(it, 42, 8, seconds = 1_700_000_000) }
        assertEquals(3, page.items.size)
        val request = f.calls.last()
        assertEquals("POST", request.method)
        assertEquals("mall.bilibili.com", request.url.host)
        assertEquals("/community-hub/small_shop/feed/tab/item", request.url.encodedPath)
        val url = request.url
        assertEquals("dfca71928277209b", url.queryParameter("appkey"))
        assertEquals("1700000000", url.queryParameter("ts"))
        assertEquals("mock-csrf", url.queryParameter("csrf"))
        val expected = shopSignedQuery(mapOf("actionKey" to "appkey", "build" to 8430300, "mVersion" to 309,
            "mallVersion" to 8430300, "statistics" to """{"appId":1,"platform":3,"version":"8.43.0","abtest":""}""",
            "csrf" to "mock-csrf"), 1_700_000_000)["sign"]
        assertEquals(expected, url.queryParameter("sign"))
        val body = request.gapJson()
        assertEquals("42", body.getString("upMid"))
        assertEquals(8, body.getInt("searchAfter"))
        assertEquals("cps_productTab_42", body.getString("from"))
        // The md5 of the sorted, encoded query plus the app secret.
        val sign = shopSignedQuery(mapOf("a" to "1"), 1)["sign"] as String
        assertEquals(32, sign.length)
    }

    @Test fun homeSectionsKeepOrderAndDropEmptyOnes() {
        val home = parseSpaceHome(JSONObject(GAP_HOME), "42")
        assertEquals(listOf("videos", "favorites", "likes", "opus", "audio", "comic", "seasons"), home.sections.map { it.key })
        val videos = home.sections[0]
        assertEquals(40, videos.count)
        assertEquals("42", videos.items.single().mid)
        assertEquals("folder:100", home.sections[1].items.single().id)
        assertEquals("article:123", home.sections[3].items.single().id)
        assertEquals("ss:33", home.sections.last().items.single().id)
        val urls = mutableListOf<String>()
        val api = Bili { url -> urls += url; """{"code":0,"data":$GAP_HOME}""".toByteArray() }
        assertEquals(7, api.spaceHome("42").sections.size)
        assertTrue(urls.single().startsWith("https://app.bilibili.com/x/v2/space?") && "vmid=42" in urls.single())
    }

    @Test fun accountParsesAndSignIsAFormPost() {
        val account = parseMyAccount(JSONObject("""{"mid":42,"uname":" 名字 ","sign":"签名","birthday":"2000-01-02","sex":"男"}"""))
        assertEquals(MyAccount(42, "名字", "签名", "2000-01-02", "男"), account)
        assertEquals("", parseMyAccount(JSONObject("""{"mid":42,"birthday":"0000"}""")).birthday)
        assertThrows(IllegalArgumentException::class.java) { parseMyAccount(JSONObject("""{"uname":"无编号"}""")) }
        val f = FakePortal()
        val active = f.signIn()
        f.onCall = { """{"code":0,"data":{}}""" }
        f.accounts.scoped(active) { updateSign(it, " 新签名 ") }
        val request = f.calls.last()
        assertEquals("/x/member/web/sign/update", request.url.encodedPath)
        val form = request.body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals(mapOf("user_sign" to "新签名", "csrf" to "mock-csrf"), fields)
        val before = f.calls.size
        assertThrows(IllegalArgumentException::class.java) { f.accounts.scoped(active) { updateSign(it, "字".repeat(71)) } }
        assertEquals(before, f.calls.size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = L5GapsApp::class)
class SpaceGapsEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as L5GapsApp
    private val posts get() = app.portal.calls.filter { it.method == "POST" }

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }
    private fun tap(text: String) { see(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }

    private fun waitSigned() {
        val deadline = System.currentTimeMillis() + UI_WAIT
        while (app.accounts.state.value !is Identity.Signed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(app.accounts.state.value is Identity.Signed)
    }

    @Test fun signatureIsSavedOnlyAfterConfirmation() {
        waitSigned()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { EditProfilePage({}, {}) } }
        }
        see("模拟账号")
        see("旧签名")
        tap("修改")
        rule.onNode(hasSetTextAction()).performTextReplacement("新的签名")
        see("4/$SIGN_LIMIT")
        tap("保存")
        see("保存个性签名？")
        assertTrue(posts.isEmpty())
        tap("保存")
        rule.waitUntil(UI_WAIT) { posts.isNotEmpty() }
        val form = posts.single().body as FormBody
        assertEquals("新的签名", (0 until form.size).first { form.name(it) == "user_sign" }.let { form.value(it) })
        see("新的签名")
    }

    @Test fun shopListOpensItemsByHost() {
        waitSigned()
        val opened = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) { MaterialTheme { SpaceShopTab(42, { opened += it }) } }
        }
        see("周边手办")
        see("券后 ¥99")
        tap("周边手办")
        assertEquals("https://mall.bilibili.com/detail?id=1", opened.last())
        tap("外部商品")
        assertEquals(webRouteFor("https://shop.example.com/item/77"), opened.last())
        tap("加载更多")
        // The semantics click only writes the next cursor; idle each round so Compose applies it,
        // recomposes and starts the second request (nothing else in this wait would).
        rule.waitUntil(UI_WAIT) {
            rule.waitForIdle()
            posts.count { it.url.encodedPath.endsWith("/feed/tab/item") } == 2
        }
        assertEquals(8, posts.last().gapJson().getInt("searchAfter"))
    }
}
