package com.example.piliplus.nativeapp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class OfflineRecoveryTest {
    private val fixture = OfflineFixture()

    @Test fun prioritySurvivesRecreationAndResolvedDashMetadataSurvivesPlayback() = runBlocking {
        fixture.useDash = true
        fixture.extra = {
            if (it.url.encodedPath.endsWith("playurl")) {
                val data = JSONObject(fixture.dash)
                data.obj("dash").list("video").single().put("width", 1280).put("height", 720)
                """{"code":0,"data":$data}""".toByteArray()
            } else null
        }
        var queue = fixture.queue()
        fixture.enqueue(queue, setOf(19L, 20L), OfflineOptions(OfflineFormat.DASH))
        queue.ready()
        queue.flush()
        val key = queue.snapshot.value.items.last().key
        queue.prioritize(key)
        queue.flush()
        queue.shutdown()
        fixture.wifi = true
        queue = fixture.queue()
        withTimeout(8000) { queue.snapshot.first { it.items.size == 2 && it.items.all { row -> row.state == OfflineState.READY } } }
        assertEquals("20", fixture.requests.first { it.url.encodedPath.endsWith("playurl") }.url.queryParameter("cid"))
        queue.shutdown()
        fixture.online = false
        queue = fixture.queue()
        queue.ready()
        val item = queue.snapshot.value.items.first()
        assertEquals(key, item.key)
        assertEquals(30216, item.metadata.audio)
        assertTrue(item.mediaLabel().contains("1280×720 · 64K"))
        assertTrue(queue.media(key).stream.audio!!.startsWith("file:"))
        queue.shutdown()
    }

    @Test fun changingSessionOnTheSameActiveObjectRestartsBlockedReadAndRevalidates() = runBlocking {
        val owner = Active(Profile(42, "合成", ""), Session(42, "first", "mock-csrf"))
        fixture.account = { owner }
        fixture.wifi = true
        fixture.mode = "block"
        val queue = fixture.queue()
        fixture.enqueue(queue)
        withTimeout(8000) { while (!fixture.blocked) delay(5) }
        owner.update(Session(42, "second", "mock-csrf"))
        fixture.authorized = false
        queue.changed()
        withTimeout(8000) { queue.snapshot.first { it.items.singleOrNull()?.state == OfflineState.FAILED } }
        val checks = fixture.requests.filter { it.url.encodedPath.endsWith("/view") }
        assertTrue(checks.first().header("Cookie")!!.contains("first"))
        assertTrue(checks.last().header("Cookie")!!.contains("second"))
        assertNull(fixture.media.single().header("Cookie"))
        assertFalse(fixture.root.resolve("queue.json").readText().contains("second"))
        queue.shutdown()
    }

    @Test fun courseLinksNumberingAndProtectedTracks() {
        assertEquals("lesson:31?seek=2000", incomingRoute("https://www.bilibili.com/cheese/play/ep31?t=2"))
        assertEquals("course:99", incomingRoute("https://bilibili.com/cheese/play/ss99"))
        assertEquals("lesson:31", incomingRoute("http://m.bilibili.com/cheese/play/ep31"))
        assertEquals("course-cache:ss99", incomingRoute("https://m.bilibili.com/cheese/play/ss99?offline=1"))
        assertNull(incomingRoute("https://www.bilibili.com@other.invalid/cheese/play/ss99?offline=1"))
        assertEquals("course-cache:ep31", incomingRoute("https://www.bilibili.com/cheese/play/ep31?offline=1"))
        assertNull(incomingRoute("https://space.bilibili.com/cheese/play/ep31"))
        assertNull(incomingRoute("https://www.bilibili.com/cheese/play/ss0"))
        assertNull(incomingRoute("https://www.bilibili.com/cheese/play/ep31/extra"))
        val data = JSONObject(TEST_CATALOG)
        data.list("episodes")[0].put("is_preview", 1)
        data.list("episodes")[1].put("duration", 90).obj("rights").put("allow_download", 1)
        val row = JSONObject().put("data", data).cacheCatalog(OfflineKind.COURSE, 99).episodes.single()
        assertEquals(2, row.number)
        assertEquals(90000L, row.duration)
        val task = OfflineItem("", row.cid, "课程", "P2", 16, episode = row.target)
        val api = Bili { url ->
            if (url.contains("/season?")) """{"code":0,"data":$data}""".toByteArray()
            else """{"code":0,"data":{"video_info":${fixture.stream},"play_view_business_info":{"is_trial":1}}}""".toByteArray()
        }
        assertThrows(OfflineError::class.java) { api.offlinePlan(task) }
    }

    @Test fun collectionRechecksEachUploadAndRejectsMismatchedParts() {
        val row = UgcEpisode(17, "BV17x411w7KC", 19, "首条")
        val api = Bili { fixture.api(it).toByteArray() }
        assertEquals(2, api.collectionDetail(row).parts.size)
        assertThrows(OfflineError::class.java) { api.collectionDetail(row.copy(cid = 999)) }
        assertThrows(OfflineError::class.java) { api.collectionDetail(row.copy(charging = true)) }
        fixture.authorized = false
        assertThrows(OfflineError::class.java) { api.collectionDetail(row) }
    }
}
