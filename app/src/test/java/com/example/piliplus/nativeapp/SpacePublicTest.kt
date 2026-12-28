package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class SpacePublicTest {
    @Test fun publicHomeAndFoldersHidePrivateOrUnavailableItems() {
        val items = """[{"id":1,"title":"可见","type":11},{"id":2,"title":"隐藏","attr":3},
            {"id":3,"title":"失效","state":1},{"id":4,"title":"合集","type":21}]"""
        val home = parseSpaceHome(JSONObject("""{"favourite2":{"item":$items}}"""), "7")
        assertEquals(listOf("可见", "合集"), home.sections.single().items.map { it.title })
        val request = mutableListOf<String>()
        val api = Bili { url ->
            request += url
            """{"code":0,"data":{"list":$items,"has_more":true}}""".toByteArray()
        }
        val batch = api.spaceSubscriptions("7", 2)
        assertTrue(batch.more)
        assertEquals(listOf(false, true), batch.items.map { it.season })
        val url = request.single().toHttpUrl()
        assertEquals("/x/v3/fav/folder/collected/list", url.encodedPath)
        assertEquals("7", url.queryParameter("up_mid"))
        assertEquals("2", url.queryParameter("pn"))
        assertEquals("web", url.queryParameter("platform"))
        assertThrows(IllegalArgumentException::class.java) { api.spaceSubscriptions("0", 1) }
        assertEquals(1, request.size)
    }

    @Test fun permissionsAndMalformedResponsesAreDistinct() {
        assertTrue(IOException("接口 53013 · 未公开").isSpacePrivate())
        assertTrue(AccountFailure("请求未完成（53013）").isSpacePrivate())
        assertFalse(IOException("接口 -352 · 请求受限").isSpacePrivate())
        assertFalse(Expired().isSpacePrivate())
        val api = Bili { """{"code":0,"data":{"info":{"attr":1},"medias":[$VIDEO]}}""".toByteArray() }
        val page = api.spaceMedia(12, false, 1)
        assertTrue(page.hidden && !page.more && page.items.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { api.spaceMedia(12, false, 1, "bad") }
        assertThrows(IllegalArgumentException::class.java) {
            parseSpaceCard("1", JSONObject("""{"card":{"mid":"2","name":"错误用户"}}"""))
        }
    }

    @Test fun invalidZoneIdsAndDuplicateCourseBucketAreExcluded() {
        val tags = spaceZones(JSONObject("""{"tlist":{"4":{"tid":4,"name":"游戏","count":2},
          "0":{"name":"全部"},"7":{"tid":8,"name":"错误"},"1":{"name":"动画","count":20},
          "196":{"name":"课程"},"9":{"name":""},"bad":{"name":"无效"}}}"""))
        assertEquals(listOf(1, 4), tags.map { it.tid })
        assertEquals("动画 20", tags.first().label)
    }

    @Test fun profileValidationAndAccountIdentity() {
        assertNull(SpaceField.NAME.issue("🦊".repeat(16), "旧"))
        assertNotNull(SpaceField.NAME.issue("🦊".repeat(17), "旧"))
        assertNotNull(SpaceField.NAME.issue("  旧  ", "旧"))
        assertNull(SpaceField.SEX.issue("保密", "男"))
        assertNotNull(SpaceField.SEX.issue("其他", "男"))
        assertNull(SpaceField.BIRTHDAY.issue("2000-02-29", ""))
        listOf("2001-02-29", "2020-01-01x", "3000-01-01", "0000-00-00").forEach {
            assertNotNull(it, SpaceField.BIRTHDAY.issue(it, ""))
        }
        val fake = FakePortal()
        val active = fake.signIn()
        fake.onCall = { """{"code":0,"data":{"mid":73,"uname":"其他人"}}""" }
        assertThrows(AccountFailure::class.java) { fake.accounts.scoped(active) { myAccount(it) } }
        assertFalse(fake.calls.any { it.method == "POST" })
    }

    @Test fun shopMoreSupportsDirectUrlsAndRejectsBadWrappers() {
        fun more(url: String) = parseShopPage(JSONObject().put("showMoreTab", true)
            .put("showMoreDesc", "更多").put("clickUrl", url)).moreRoute
        assertEquals("https://mall.bilibili.com/all", more("https://mall.bilibili.com/all"))
        assertEquals("", more("javascript:foo?url=https://mall.bilibili.com/all"))
        assertEquals("", more("https://mall.bilibili.com/?url=javascript%3Aalert(1)"))
        assertEquals("", shopItemRoute("https://mall.bilibili.com:1234/test"))
    }
}
