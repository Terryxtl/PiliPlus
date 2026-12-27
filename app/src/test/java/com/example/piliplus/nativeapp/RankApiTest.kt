package com.example.piliplus.nativeapp

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class RankApiTest {
    private fun response(json: String) = Bili { (if ("/nav" in it) HOME_NAV else json).toByteArray() }

    @Test fun missingListIsDifferentFromEmptyAndInvalidTargetsNeverOpenExternalPages() {
        val wrong = response("""{"code":0,"data":{"list":[]}}""")
        assertThrows(JSONException::class.java) { wrong.rank(Rank.ANIME, RcmdRules()) }
        assertEquals(emptyList<Entry>(), wrong.rank(Rank.TV, RcmdRules()))
        val series = response("""{"code":0,"data":{"list":[null,{},
            {"title":"外链","url":"https://invalid.test/bangumi/play/ep123"},
            {"title":"越界","url":"ss99999999999999999999999"},
            {"title":"错误类型","url":"https://www.bilibili.com/video/BV17x411w7KC"},
            {"title":"无效","season_id":-7},{"title":"第一","season_id":88},
            {"title":"第二","url":"https://www.bilibili.com/bangumi/play/ss22","cover":"//i0.hdslb.com/c.jpg"},
            {"title":"重复","url":"ss88"},{"title":"应用链接","url":"bilibili://pgc/play/ep/23"}]}}""")
        val rows = series.rank(Rank.MOVIE, RcmdRules(banWords = "第"))
        assertEquals(listOf("ss:88", "ss:22", "ep:23"), rows.map { it.id })
        assertEquals("第一", rows.first().title)
        assertEquals("https://i0.hdslb.com/c.jpg", rows[1].image)
    }

    @Test fun titleZoneOwnerPlayAndLikeThresholdsDoNotTreatRankAsPersonalRecommendations() {
        val rules = RcmdRules(2, "广告|test", 120, 50, true, setOf(14), setOf("BV17x411w7KC"), "体育")
        val rows = (0..6).map { index ->
            JSONObject(VIDEO).put("bvid", if (index == 0) "BV17x411w7KC" else aidToBvid(index.toLong()))
                .put("is_followed", 1).put("duration", 1)
                .put("title", if (index == 1) "TEST" else "视频$index")
                .put("owner", JSONObject().put("mid", if (index == 2) 14 else 42))
                .put("tname", if (index == 3) "体育资讯" else "运动")
                .put("stat", if (index == 6) JSONObject() else JSONObject()
                    .put("view", if (index == 4) 49 else 50).put("like", if (index == 5) 0 else 1))
        }
        assertEquals(listOf("视频0","视频6"), rankedVideos(rows, rules).map { it.title })
        assertEquals(7, rankedVideos(rows, RcmdRules(zoneWords = "[")).size)
    }

    @Test fun badProgressAndExternalImagesNeverBecomeRankActions() {
        val api = response("""{"code":0,"data":{"list":[
            {"title":"合作","bvid":"BV1234567890","charging_pay":{"level":0},"duration":90,"progress":-2,
             "rights":{"is_cooperation":1},"pic":"https://example.org/cover.jpg"},
            {"title":"投稿","bvid":"BV17x411w7KC","progress":399,"duration":60,"pgc_label":"特别篇",
             "pubdate":1609459200,"pic":"//i0.hdslb.com/cover.png"}
        ]}}""")
        val (first, second) = api.rankRows(Rank.GAME, RcmdRules())
        assertEquals("", first.entry.image)
        assertEquals("充电专属", first.badge)
        assertNull(first.progress)
        assertEquals("1:30", first.time)
        assertEquals("特别篇", second.badge)
        assertEquals("https://i0.hdslb.com/cover.png", second.entry.image)
        assertTrue(second.published.isNotBlank())
        assertEquals(1f, second.progress!!, 0f)
    }
}
