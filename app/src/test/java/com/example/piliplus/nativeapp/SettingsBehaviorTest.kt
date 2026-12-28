package com.example.piliplus.nativeapp

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class SettingsBehaviorTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestApp

    @Test fun settingsRespectLegacyPlaybackAndIsolateExplicitLocalOrder() = runBlocking {
        val prefs = app.prefs
        val store = SettingsStore(prefs)
        prefs.edit().putBoolean("autoNext", true).putBoolean("videoListCycle", true).commit()
        assertEquals("CYCLE", AppSettings.videoOrder.read(prefs))
        assertEquals("ORDER", AppSettings.localOrder.read(prefs))
        assertFalse(store.save(AppSettings.localOrder, "RELATED"))
        assertTrue(store.save(AppSettings.localOrder, "SINGLE"))
        assertTrue(store.save(AppSettings.videoOrder, "RELATED"))
        assertTrue(prefs.getBoolean("autoNext", false))
        assertFalse(prefs.contains("videoListCycle"))
        assertEquals("SINGLE", AppSettings.localOrder.read(prefs))
        assertTrue(store.save(AppSettings.byKey.getValue("autoNext"), false))
        assertEquals("PAUSE", AppSettings.videoOrder.read(prefs))
        assertEquals("SINGLE", AppSettings.localOrder.read(prefs))
        assertTrue(store.save(AppSettings.byKey.getValue("autoNext"), true))
        assertEquals("RELATED", AppSettings.videoOrder.read(prefs))
        assertTrue(store.save(AppSettings.videoOrder, "ORDER"))
        assertFalse(prefs.getBoolean("autoNext", true))
        assertTrue(store.reset(SettingsGroup.PLAYER))
        assertEquals("PAUSE", AppSettings.localOrder.read(prefs))
    }

    @Test fun networkPolicyRetriesOnlyTransientFailuresAndObservesCancellation() {
        val policy = GuestNetwork.from(mapOf("retryCount" to 2, "retryDelay" to 100, "enableHttp2" to false))
        assertEquals(GuestNetwork(false, 2, 100), policy)
        assertEquals(GuestNetwork(), GuestNetwork.from(mapOf("retryCount" to -2, "retryDelay" to 99999)))
        var elapsed = 0L
        var count = 0
        val result = policy.read({ false }, { elapsed += it }) {
            if (++count < 3) throw java.net.ConnectException()
            "success"
        }
        assertEquals("success", result)
        assertEquals(300L, elapsed)
        for (error in listOf(java.io.IOException("服务返回 HTTP 403"), javax.net.ssl.SSLHandshakeException("TLS"))) {
            var calls = 0
            val caught = assertThrows(java.io.IOException::class.java) {
                policy.read({ false }, { fail() }) { calls++; throw error }
            }
            assertSame(error, caught)
            assertEquals(1, calls)
        }
        var cancelled = false
        var attempts = 0
        assertThrows(java.io.InterruptedIOException::class.java) {
            policy.read({ cancelled }, { cancelled = true }) { attempts++; throw java.net.SocketTimeoutException() }
        }
        assertEquals(1, attempts)
    }

    @Test fun calendarRetainsOneSourceWhenTheOtherIsUnavailable() = runBlocking {
        val api = Bili { url ->
            assertTrue("before=6" in url && "after=6" in url)
            if ("types=4" in url) throw java.io.IOException("synthetic")
            """{"code":0,"result":[{"date":"3-2","date_ts":44,"is_today":1,"episodes":[
                {"title":"无效","episode_id":0},{"title":"节目","episode_id":5},
                {"title":"重复","episode_id":5}]}]}""".toByteArray()
        }
        val today = api.animeCalendar().single()
        assertEquals("3-2 今天", today.label)
        assertEquals("ep:5", today.episodes.single().id)
    }

    @Test fun discoveryUsesPublicEndpointAndDistinctValidKeywords() {
        var path = ""
        val api = Bili {
            path = it
            """{"code":0,"data":{"list":[{"keyword":" aaa ","show_name":"标题"},
                {"keyword":"aaa"},{"keyword":"bbb","show_name":null},{"keyword":null},
                {"keyword":""},{"keyword":42},{"keyword":"${"a".repeat(201)}"}]}}""".toByteArray()
        }
        assertEquals(listOf(SuggestedSearch("aaa", "标题"), SuggestedSearch("bbb", "bbb")), api.discoveryWords())
        assertTrue(path.startsWith("https://app.bilibili.com/x/v2/search/recommend?"))
        assertTrue(path.contains("from=2") && path.contains("platform=android"))
    }

    @Test fun relatedFiltersFollowRecommendationOwnerAndLeaveBackupOwnerAlone() {
        fun active(mid: Long) = Active(Profile(mid, "测试", ""), Session(mid, "test", "mock"))
        val main = active(42)
        val secondary = main.withAssignment(Purpose.RECOMMEND, active(84))
        val guest = main.withAssignment(Purpose.RECOMMEND, null)
        RcmdRules.blockUp(app.feedbackPrefs(42L), BlockedUp(11L, "主账号屏蔽"))
        RcmdRules.blockUp(app.feedbackPrefs(84L), BlockedUp(22L, "推荐屏蔽"))
        RcmdRules.blockUp(app.feedbackPrefs(0L), BlockedUp(33L, "游客屏蔽"))
        assertEquals(setOf(11L), app.relatedRules(main)!!.blockedUps)
        assertEquals(setOf(22L), app.relatedRules(secondary)!!.blockedUps)
        assertEquals(setOf(33L), app.relatedRules(guest)!!.blockedUps)
        assertEquals(listOf(11L), app.collectTransfer(42L, setOf(Extra.BLOCKS)).extras.blocks!!.map { it.mid })
    }

    @Test fun relatedFilterIncludesFollowedAuthorsAndHonorsBlockedZonesAndUploaders() {
        val api = Bili {
            assertTrue(it.contains("/archive/related?bvid=BV17x411w7KC"))
            """{"code":0,"data":[
               {"bvid":"BV17x411w7KA","title":"过滤","duration":2},
               {"bvid":"BV17x411w7KB","title":"过滤","is_followed":1},
               {"bvid":"BV17x411w7KC","title":"普通","owner":{"mid":36}},
               {"bvid":"BV17x411w7KD","title":"普通","tname":"屏蔽分区","is_followed":1},
               {"bvid":"BV17x411w7KE","title":"普通","duration":60,"stat":{"view":900,"like":60}},
               {"bvid":"BV17x411w7KF","title":"普通","stat":{"view":200,"like":1}}
            ]}""".toByteArray()
        }
        val rules = RcmdRules(minLikeRatio = 2, minDuration = 30, banWords = "过滤", exemptFollowed = false,
            blockedUps = setOf(36L), zoneWords = "屏蔽")
        assertEquals(6, api.relatedFor("BV17x411w7KC", null).size)
        assertFalse(app.relatedRules(null)!!.exemptFollowed)
        assertEquals(listOf("BV17x411w7KE"), api.relatedFor("BV17x411w7KC", rules).map { it.id })
    }

    @Test fun staticImagesOnlyPreserveSignedAndAlreadyProcessedUrls() {
        val base = "https://i0.hdslb.com/bfs/a.jpg"
        assertEquals("$base@42q.webp", qualityUrl(base, 42))
        for (unchanged in listOf("$base?sig=abc", "$base#x", "$base@20w.webp", "$base.gif",
            "https://i0.hdslb.com.example.org/a.jpg", "https://user@i0.hdslb.com/a.jpg",
            "content://local/a.png", "https://example.org/p.png")) {
            assertEquals(unchanged, qualityUrl(unchanged, 20))
        }
        assertEquals(base, qualityUrl(base, 100))
        assertEquals(base, qualityUrl(base, 0))
    }

    @Test fun chromeUsesOnlyVerticalScrollAndReturnsWithoutConsumingChildren() {
        val bars = HomeBars(100f, false)
        fun drag(dx: Float, dy: Float) {
            assertEquals(Offset.Zero, bars.onPostScroll(Offset(dx, dy), Offset.Zero, NestedScrollSource.UserInput))
        }
        drag(30f, -10f)
        assertEquals(0f, bars.hidden, 0f)
        drag(0f, -25f)
        assertEquals(.25f, bars.hidden, 0f)
        drag(0f, -200f)
        assertEquals(1f, bars.hidden, 0f)
        bars.onPostScroll(Offset.Zero, Offset(0f, 12f), NestedScrollSource.UserInput)
        assertEquals(0f, bars.hidden, 0f)
        val instant = HomeBars(100f, true)
        instant.onPostScroll(Offset(0f, -1f), Offset.Zero, NestedScrollSource.UserInput)
        assertEquals(1f, instant.hidden, 0f)
    }

    @Test fun displayNeverChangesResolutionAndInvalidLayoutDraftsAreRejected() {
        val current = RefreshMode(1, 1080, 2400, 60f)
        val modes = listOf(current, current.copy(id = 2, hz = 119.88f), RefreshMode(3, 720, 1600, 144f))
        assertEquals(2, requestedDisplayMode(1, current, modes))
        assertEquals(2, requestedDisplayMode(120, current, modes))
        assertEquals(0, requestedDisplayMode(90, current, modes))
        assertEquals(0, requestedDisplayMode(0, current, modes))
        assertFalse(MineOrder.valid("11"))
        assertFalse(MineOrder.valid("7"))
        assertTrue(MineOrder.valid(""))
        assertTrue(AppSettings.homeWidth.valid(0))
        assertFalse(AppSettings.homeWidth.valid(75))
        assertTrue(playerDestination("BV17x411w7KC?seek=20"))
        assertTrue(playerDestination("ep:22"))
        assertFalse(playerDestination("settings:theme"))
    }
}
