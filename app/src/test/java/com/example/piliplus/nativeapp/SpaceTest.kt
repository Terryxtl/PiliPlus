package com.example.piliplus.nativeapp

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SPACE_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""

private const val SPACE_CARD = """{"code":0,"data":{"card":{"mid":"42","name":"测试作者","face":"http://i0.hdslb.com/face.jpg",
 "sign":" 简介 ","sex":"保密","attention":12,"fans":3,"level_info":{"current_level":6},
 "Official":{"role":1,"title":"知名UP主","type":0},"vip":{"status":1,"type":2,"label":{"text":"年度大会员"}}},
 "follower":123456,"archive_count":8,"like_num":120000000,"following":false}}"""

private const val SPACE_INFO = """{"code":0,"data":{"mid":42,"name":"测试作者","sex":"女","sign":"简介","level":6,"birthday":"01-02",
 "school":{"name":"某大学"},"profession":{"name":""},"official":{"role":0,"title":"","type":-1},
 "vip":{"status":0},"live_room":{"liveStatus":1,"title":"直播标题"}}}"""

private const val SPACE_ARCHIVES = """{"code":0,"data":{"list":{"vlist":[{"bvid":"BV17x411w7KC","title":"投稿一","pic":"//i0.hdslb.com/a.jpg","author":"测试作者","mid":42,"play":15000},
 {"bvid":"bad","title":"无效"}]}}}"""

private const val SPACE_COLLECTIONS = """{"code":0,"data":{"items_lists":{"page":{"page_num":1,"page_size":10,"total":12},
 "seasons_list":[{"meta":{"season_id":7,"name":"合集一","cover":"https://i0.hdslb.com/s.jpg","total":3,"description":"说明"},"archives":[]}],
 "series_list":[{"meta":{"series_id":9,"name":"系列一","cover":"","total":2},"archives":[]},{"meta":{"name":"无编号"}}]}}}"""

private const val SPACE_SEASON_VIDEOS = """{"code":0,"data":{"archives":[{"bvid":"BV17x411w7KC","title":"合集视频","pic":"https://i0.hdslb.com/v.jpg","stat":{"view":9}}],"page":{"total":1}}}"""

private const val SPACE_FOLDERS = """{"code":0,"data":{"count":3,"has_more":false,"list":[
 {"id":100,"title":"公开夹","attr":0,"media_count":5,"cover":"http://i0.hdslb.com/f.jpg"},
 {"id":101,"title":"私密夹","attr":1,"media_count":2},
 {"id":102,"title":"默认收藏夹","attr":2,"media_count":1}]}}"""

private const val SPACE_FOLDER_VIDEOS = """{"code":0,"data":{"medias":[
 {"type":2,"attr":0,"bvid":"BV17x411w7KC","title":"收藏视频","cover":"https://i0.hdslb.com/c.jpg","upper":{"mid":5,"name":"别人"},"cnt_info":{"play":20000}},
 {"type":2,"attr":9,"bvid":"BV1xx411c7mD","title":"已失效视频"},
 {"type":12,"attr":0,"bvid":"","title":"音频"}],"has_more":false}}"""

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpaceTest {
    private val urls = mutableListOf<String>()
    private val api = Bili { url ->
        urls += url
        when {
            "/nav" in url -> SPACE_NAV
            "/web-interface/card" in url -> SPACE_CARD
            "/acc/info" in url -> SPACE_INFO
            "/arc/search" in url -> SPACE_ARCHIVES
            "/seasons_series_list" in url -> SPACE_COLLECTIONS
            "/seasons_archives_list" in url || "/series/archives" in url -> SPACE_SEASON_VIDEOS
            "/fav/folder/created/list" in url -> SPACE_FOLDERS
            "/fav/resource/list" in url -> SPACE_FOLDER_VIDEOS
            else -> """{"code":-352}"""
        }.toByteArray()
    }

    @Test fun cardAndProfile() {
        val card = api.spaceCard("42")
        assertEquals("测试作者", card.name)
        assertEquals("https://i0.hdslb.com/face.jpg", card.face)
        assertEquals("简介", card.sign)
        assertEquals(6, card.level)
        assertEquals(12L, card.following)
        assertEquals(123456L, card.fans)
        assertEquals("知名UP主", card.official)
        assertEquals("年度大会员", card.vip)
        assertEquals("", card.sex)
        assertEquals("12.3万", spaceCount(card.fans))
        assertEquals("1.2亿", spaceCount(card.likes))
        assertEquals("8", spaceCount(card.videos))

        val details = api.spaceDetails("42")
        assertEquals("01-02", details.birthday)
        assertEquals("某大学", details.school)
        assertEquals("", details.profession)
        assertEquals("女", details.sex)
        assertEquals("", details.official)
        assertEquals("", details.vip)
        assertEquals("直播标题", details.live)
        assertTrue(urls.last().contains("w_rid="))
    }

    @Test fun submissionsAreSignedAndSorted() {
        val videos = api.spaceVideos("42", 2, "click")
        assertEquals(listOf("BV17x411w7KC"), videos.map { it.id })
        assertEquals("https://i0.hdslb.com/a.jpg", videos.single().image)
        assertEquals("1.5万 播放", videos.single().info)
        assertEquals("42", videos.single().mid)
        val url = urls.last()
        assertTrue(url.contains("order=click") && url.contains("pn=2") && url.contains("w_rid="))
    }

    @Test fun collectionsAndTheirVideos() {
        val page = api.spaceCollections("42", 1)
        assertEquals(listOf("season:7", "series:9"), page.items.map { it.key })
        assertEquals("合集一", page.items.first().name)
        assertEquals(3, page.items.first().total)
        assertTrue(page.more)

        val season = api.spaceCollectionVideos("42", page.items[0], 1)
        assertTrue(urls.last().contains("season_id=7"))
        assertEquals("9 播放", season.single().info)
        api.spaceCollectionVideos("42", page.items[1], 1)
        assertTrue(urls.last().contains("/x/series/archives") && urls.last().contains("series_id=9"))
    }

    @Test fun onlyPublicFoldersAndPlayableVideos() {
        val folders = api.spaceFolders("42", 1)
        assertEquals(listOf(100L, 102L), folders.items.map { it.id })
        assertEquals("https://i0.hdslb.com/f.jpg", folders.items.first().cover)
        assertFalse(folders.more)

        val videos = api.spaceFolderVideos(100, 1)
        assertEquals(listOf("收藏视频"), videos.map { it.title })
        assertEquals("别人", videos.single().by)
        assertEquals("5", videos.single().mid)
        assertEquals("2万 播放", videos.single().info)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidUserIsRejectedBeforeRequest() {
        api.spaceCard("0")
    }
}
