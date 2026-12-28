package com.example.piliplus.nativeapp

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class OfflineDanmakuRoundTripTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun segmentedCacheRetainsMotionAndVipForTheSharedOverlay() {
        val timeline = """[0.2,0.3,"1-0",4,"离线动画",25,10,0.8,0.9,2000,500,true,"宋体",true]"""
        val frame = ImProto().data(1, ImProto().number(2, 10).number(3, 7)
            .string(7, timeline).number(24, 60001).bytes())
            .data(1, ImProto().number(2, 20).number(3, 6).string(7, "反向").bytes())
            .data(1, ImProto().number(2, 30).number(3, 7).string(7, "无效动画").bytes()).bytes()
        val online = parseDmSegment(frame)
        val api = Bili { url ->
            assertTrue(url.endsWith("/x/v2/dm/web/seg.so?type=1&oid=42&segment_index=1"))
            frame
        }
        val file = dir.newFile()
        file.writeBytes(api.offlineDanmaku(42, 60_000))
        val cached = file.cachedDanmaku()
        assertEquals(online, cached)
        assertEquals(listOf("离线动画", "反向"), cached.map { it.message })
        assertTrue(cached.first().vip)
        assertEquals(.5f, cached.first().motion!!.point(1500).x, .001f)
        assertEquals(6, cached.last().mode)
        assertFalse(cached.last().vip)
    }

    @Test fun existingTextCacheRemainsReadableAndMalformedTimelinesAreSkipped() {
        val file = dir.newFile()
        file.writeText("""[{"ms":7,"mode":1,"text":"旧缓存","color":-1},{"ms":9,"mode":7,"text":"[]","color":-1}]""")
        val old = file.cachedDanmaku().single()
        assertEquals("旧缓存", old.message)
        assertFalse(old.vip)
        assertNull(old.motion)
    }
}
