package com.example.piliplus.nativeapp

import androidx.sqlite.driver.AndroidSQLiteDriver
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataTest {
    @Test fun localLibraryKeepsShelvesSeparate() {
        AndroidSQLiteDriver().open(":memory:").use { db ->
            val library = Library(db)
            val item = Entry("BV17x411w7KC", "第一部")
            library.put(Shelf.FAVORITE, item)
            library.put(Shelf.HISTORY, item, 1908)
            library.put(Shelf.HISTORY, item, 3800)
            assertEquals(3800L, library.progress(Shelf.HISTORY, item.id))
            assertEquals(listOf(item), library.list(Shelf.HISTORY))
            library.remove(Shelf.HISTORY)
            assertNull(library.progress(Shelf.HISTORY, item.id))
            assertEquals(listOf(item), library.list(Shelf.FAVORITE))
            repeat(35) { library.put(Shelf.QUERY, Entry("$it", "查询 $it")) }
            val queries = library.list(Shelf.QUERY)
            assertEquals(30, queries.size)
            assertEquals("34", queries.first().id)
        }
    }

    @Test fun timedDanmakuSortedAndUnsupportedModesExcluded() {
        val xml = """<i><d p="3,4,25,255">底部</d><d p="0.5,1,25,0">滚动</d><d p="1,7,25,1">高级</d><d p="bad">忽略</d></i>"""
        val list = parseDanmaku(xml.toByteArray())
        assertEquals(listOf(500L, 3000L), list.map { it.ms })
        assertEquals("滚动", list.first().message)
        assertEquals(4, list.last().mode)
    }

    @Test fun streamMatchesAuthorizedQualityAndAudio() {
        val dash = """{"dash":{"video":[{"codecs":"avc1","id":16,"baseUrl":"https://example.org/360"},{"codecs":"avc1","id":80,"baseUrl":"https://example.org/1080"}],"audio":[{"baseUrl":"https://example.org/a"}]}}"""
        val api = streamApi(dash)
        val result = api.stream("BV17x411w7KC", 1, 32)
        assertEquals(listOf(16, 80), result.options)
        assertEquals(listOf("https://example.org/360"), result.urls)
        assertEquals("https://example.org/a", result.audio)
    }

    @Test(expected = IOException::class)
    fun drmFailsClosed() {
        streamApi("""{"is_drm":true,"durl":[{"url":"https://example.org/restricted"}]}""")
            .stream("BV17x411w7KC", 1, 32)
    }

    @Test(expected = IOException::class)
    fun accessRestrictionIsNotAnEmptyFeed() {
        Bili { """{"code":-352}""".toByteArray() }.feed("热门", 1, 0)
    }

    private fun streamApi(data: String) = Bili {
        if ("/nav" in it) """{"code":-101,"data":{"wbi_img":{"img_url":"${"a".repeat(32)}","sub_url":"${"b".repeat(32)}"}}}""".toByteArray()
        else """{"code":0,"data":$data}""".toByteArray()
    }
}
