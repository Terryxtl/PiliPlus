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

private const val SPACE_ARTICLES = """{"code":0,"data":{"articles":[
 {"id":123,"title":"专栏&amp;一","summary":"摘要","banner_url":"","image_urls":["//i0.hdslb.com/cv.jpg"],
  "author":{"mid":42,"name":"测试作者"},"stats":{"view":25000,"like":3,"reply":1}},
 {"id":0,"title":"无编号"}],"pn":1,"ps":12,"count":30}}"""

private const val SPACE_OPUS = """{"code":0,"data":{"has_more":true,"offset":"next-1","items":[
 {"opus_id":"987654321","content":"图文内容","jump_url":"//www.bilibili.com/opus/987654321","cover":{"url":"http://i0.hdslb.com/o.jpg","width":100,"height":100},"stat":{"like":"12"}},
 {"content":"只有链接","jump_url":"//www.bilibili.com/opus/555","stat":{"like":"0"}},
 {"content":"无编号"}]}}"""

private const val SPACE_COINS = """{"code":0,"data":[
 {"aid":170001,"bvid":"BV17x411w7KC","title":"投币视频","pic":"http://i0.hdslb.com/c.jpg","owner":{"mid":7,"name":"UP甲"},"stat":{"view":321}},
 {"aid":2,"title":"仅有 aid","pic":"//i0.hdslb.com/d.jpg","owner":{"mid":8,"name":"UP乙"},"stat":{"view":5}}]}"""

private const val SPACE_LIKES = """{"code":0,"data":{"item":[
 {"param":"170001","title":"点赞视频","cover":"https://i0.hdslb.com/l.jpg","author":"UP丙","play":12000,"goto":"av"},
 {"param":"","title":"无效"}]}}"""

private const val SPACE_PRIVATE = """{"code":53013,"message":"用户隐私设置未公开","ttl":1}"""

private const val SPACE_SEASONS = """{"code":0,"data":{"list":[
 {"season_id":33,"title":"追番一","cover":"http://i0.hdslb.com/b.jpg","season_type_name":"番剧","new_ep":{"index_show":"全12话"}},
 {"season_id":0,"title":"无编号"}],"pn":1,"ps":15,"total":16}}"""

private const val SPACE_DYN_SEARCH = """{"code":0,"data":{"has_more":true,"offset":"dyn-2","total":3,"items":[
 {"id_str":"111","modules":{"module_author":{"mid":42,"name":"测试作者","pub_time":"昨天"},
  "module_dynamic":{"desc":null,"major":{"type":"MAJOR_TYPE_ARCHIVE","archive":{"bvid":"BV1xx411c7mD","title":"视频动态","cover":"//i0.hdslb.com/a.jpg"}}}}},
 {"id_str":"222","modules":{"module_author":{"mid":42,"name":"测试作者"},
  "module_dynamic":{"major":{"type":"MAJOR_TYPE_OPUS","opus":{"summary":{"text":"关键词图文"},"pics":[{"url":"http://i0.hdslb.com/p.jpg"}]}}}}},
 {"id_str":"","modules":{"module_dynamic":{"desc":{"text":"没有编号"}}}}]}}"""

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
            "/x/space/wbi/article" in url -> SPACE_ARTICLES
            "/opus/feed/space" in url -> SPACE_OPUS
            "/x/space/coin/video" in url -> SPACE_COINS
            "/x/space/like/video" in url -> if ("vmid=43" in url) SPACE_PRIVATE else SPACE_LIKES
            "/bangumi/follow/list" in url -> if ("type=2" in url) SPACE_PRIVATE else SPACE_SEASONS
            "/feed/space/search" in url -> SPACE_DYN_SEARCH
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

    @Test fun articlesOpenNatively() {
        val page = api.spaceArticles("42", 1)
        assertEquals(listOf("article:123"), page.items.map { it.id })
        val article = page.items.single()
        assertEquals("专栏&一", article.title)
        assertEquals("https://i0.hdslb.com/cv.jpg", article.image)
        assertEquals("2.5万 阅读 · 3 点赞", article.info)
        assertTrue(page.more)
        assertFalse(page.hidden)
        val url = urls.last()
        assertTrue(url.contains("/x/space/wbi/article") && url.contains("mid=42") && url.contains("w_rid="))
    }

    @Test fun opusUsesDynamicRoutesAndCursor() {
        val page = api.spaceOpus("42", 1, "", "测试作者")
        assertEquals(listOf("dynamic:987654321", "dynamic:555"), page.items.map { it.id })
        assertEquals("图文内容", page.items.first().title)
        assertEquals("https://i0.hdslb.com/o.jpg", page.items.first().image)
        assertEquals("12 点赞", page.items.first().info)
        assertEquals("", page.items[1].info)
        assertEquals("测试作者", page.items.first().by)
        assertEquals("next-1", page.next)
        assertTrue(page.more)
        api.spaceOpus("42", 2, page.next)
        assertTrue(urls.last().contains("host_mid=42") && urls.last().contains("offset=next-1") && urls.last().contains("page=2"))
        assertNull(spaceDynamicRoute("0"))
        assertNull(spaceDynamicRoute("12a"))
    }

    @Test fun coinAndLikedVideosAcceptWebAndAppShapes() {
        assertEquals("BV17x411w7KC", aidToBvid(170001))
        assertEquals("BV1xx411c7mD", aidToBvid(2))

        val coins = api.spaceCoinVideos("42")
        assertEquals(listOf("BV17x411w7KC", "BV1xx411c7mD"), coins.items.map { it.id })
        assertEquals("UP甲", coins.items.first().by)
        assertEquals("321 播放", coins.items.first().info)
        assertFalse(coins.more)
        assertFalse(coins.hidden)
        assertTrue(urls.last().contains("vmid=42"))

        val likes = api.spaceLikedVideos("42")
        assertEquals(listOf("BV17x411w7KC"), likes.items.map { it.id })
        assertEquals("UP丙", likes.items.single().by)
        assertEquals("1.2万 播放", likes.items.single().info)
        assertEquals("https://i0.hdslb.com/l.jpg", likes.items.single().image)
    }

    @Test fun privateListsAreHiddenNotErrors() {
        val likes = api.spaceLikedVideos("43")
        assertTrue(likes.hidden)
        assertTrue(likes.items.isEmpty())
        assertFalse(likes.more)
        val dramas = api.spaceSeasons("42", cinema = true, page = 1)
        assertTrue(dramas.hidden)
        // Other failures still surface as errors.
        val other = Bili { url -> (if ("/nav" in url) SPACE_NAV else """{"code":-400,"message":"请求错误"}""").toByteArray() }
        assertThrows(java.io.IOException::class.java) { other.spaceCoinVideos("42") }
    }

    @Test fun followedSeasonsOpenSeasonPages() {
        val page = api.spaceSeasons("42", cinema = false, page = 1)
        assertEquals(listOf("ss:33"), page.items.map { it.id })
        assertEquals("追番一", page.items.single().title)
        assertEquals("番剧", page.items.single().by)
        assertEquals("全12话", page.items.single().info)
        assertEquals("https://i0.hdslb.com/b.jpg", page.items.single().image)
        assertTrue(page.more)
        assertTrue(urls.last().contains("type=1") && urls.last().contains("vmid=42"))
    }

    @Test fun spaceSearchCoversVideosAndDynamics() {
        val videos = api.spaceSearchVideos("42", " 关键词 ", 1)
        assertEquals(listOf("BV17x411w7KC"), videos.items.map { it.id })
        assertTrue(urls.last().contains("/arc/search") && urls.last().contains("keyword=") && urls.last().contains("w_rid="))
        assertFalse(urls.last().contains("keyword=%20"))

        val dynamics = api.spaceSearchDynamics("42", "关键词", 1, "")
        assertEquals(listOf("BV1xx411c7mD", "dynamic:222"), dynamics.items.map { it.id })
        assertEquals("视频动态", dynamics.items.first().title)
        assertEquals("昨天", dynamics.items.first().info)
        assertEquals("关键词图文", dynamics.items[1].title)
        assertEquals("https://i0.hdslb.com/p.jpg", dynamics.items[1].image)
        assertEquals("dyn-2", dynamics.next)
        assertTrue(dynamics.more)
        assertTrue(urls.last().contains("host_mid=42") && urls.last().contains("features="))
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankSearchIsRejected() {
        api.spaceSearchVideos("42", "  ", 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidUserIsRejectedBeforeRequest() {
        api.spaceCard("0")
    }
}
