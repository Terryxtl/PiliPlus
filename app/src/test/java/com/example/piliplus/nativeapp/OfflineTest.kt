package com.example.piliplus.nativeapp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

// All API calls and CDN bytes are intercepted in memory. Use the real queue,
// disk, MP4 extractor and local Media3 playback source.
class OfflineFixture {
    val root = RuntimeEnvironment.getApplication().filesDir.resolve("offline-test")
    val bytes = javaClass.getResourceAsStream("/player/16.mp4")!!.use { it.readBytes() }
    val detail get() = JSONObject(VIDEO).put("rights", JSONObject().put("download", if (authorized) 1 else 0))
    val stream get() = """{"quality":16,"durl":[{"url":"https://test.bilivideo.com/demo?token=discard","size":${bytes.size}}]}"""
    val requests = CopyOnWriteArrayList<Request>()
    val media get() = requests.filter { it.url.host == "test.bilivideo.com" }
    @Volatile var wifi = false
    @Volatile var online = true
    @Volatile var available = 100_000_000L
    @Volatile var authorized = true
    @Volatile var status = 200
    @Volatile var mode = "complete"
    @Volatile var blocked = false
    @Volatile var apiCode = 0
    val network = ShadowNetwork.newInstance(321)

    fun api(url: String) = when {
        "/nav" in url -> """{"code":-101,"data":{"wbi_img":{"img_url":"0123456789abcdef0123456789abcdef.png","sub_url":"0123456789abcdef0123456789abcdef.png"}}}"""
        "/feed/rcmd" in url -> """{"code":0,"data":{"item":[$VIDEO]}}"""
        "/view?" in url -> """{"code":$apiCode,"data":$detail}"""
        "/playurl?" in url -> """{"code":0,"data":$stream}"""
        else -> """{"code":-352}"""
    }

    internal fun queue() = OfflineQueue(root, { if (online && (!it || wifi)) network else null },
        { OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            if (request.url.host != "test.bilivideo.com") {
                response.code(200).body(api(request.url.toString()).toResponseBody()).build()
            } else {
                val ranged = request.header("Range") != null && mode != "ignore"
                val start = if (ranged) 1024 else 0
                val end = bytes.size
                if (ranged) response.header("Content-Range", "bytes $start-${end - 1}/$end")
                val payload = if (mode == "invalid") ByteArray(end) else bytes
                val data = Buffer().write(payload, start, end - start)
                val source = object : Source {
                    var first = true
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (!first && mode == "short") return -1
                        if (!first && mode == "block") {
                            blocked = true
                            val deadline = System.nanoTime() + 10_000_000_000
                            while (!chain.call().isCanceled() && mode == "block" &&
                                System.nanoTime() < deadline) Thread.sleep(5)
                            throw IOException("cancelled")
                        }
                        first = false
                        return data.read(sink, minOf(1024L, byteCount))
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }
                response.header("ETag", if (mode == "mismatch") "\"bad\"" else "\"v1\"")
                    .code(if (ranged) 206 else status)
                    .body(source.buffer().asResponseBody("video/mp4".toMediaType(), (end - start).toLong())).build()
            }
        }.build() }, { available })

    internal fun enqueue(queue: OfflineQueue, parts: Set<Long> = setOf(19L)) {
        val data = Bili { api(it).toByteArray() }.detail("BV17x411w7KC")
        queue.enqueue(data, parts, 16)
    }
}

private suspend fun OfflineQueue.until(test: (OfflineSnapshot) -> Boolean) =
    withTimeout(8000) { snapshot.first(test) }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class OfflineTest {
    private val mock = OfflineFixture()
    private val key = "BV17x411w7KC-19"
    private val file get() = mock.root.resolve("$key/media.mp4")

    @Test fun explicitPermissionAndClearSingleFileRequired() {
        assertTrue(mock.detail.permitsOffline())
        assertFalse(JSONObject(VIDEO).permitsOffline())
        for (value in listOf(0, true, "1", 2)) {
            val denied = mock.detail
            denied.obj("rights").put("download", value)
            assertFalse(denied.permitsOffline())
        }
        for (field in listOf("is_drm", "is_preview", "need_vip", "need_login", "pay", "no_download",
                "is_upower_exclusive", "only_vip", "area_limit", "drm_type")) {
            assertFalse(mock.detail.put(field, 1).permitsOffline())
            assertThrows(OfflineError::class.java) { JSONObject(mock.stream).put(field, 1).offlineSource(16) }
            val data = JSONObject(mock.stream)
            data.list("durl").first().put(field, 1)
            assertThrows(OfflineError::class.java) { data.offlineSource(16) }
        }
        for (value in listOf("http://test.bilivideo.com", "https://test.bilivideo.com.example.org",
            "https://user@test.bilivideo.com", "https://test.bilivideo.com:8443")) {
            assertThrows(OfflineError::class.java) {
                JSONObject(mock.stream.replace("https://test.bilivideo.com", value)).offlineSource(16)
            }
        }
        assertThrows(OfflineError::class.java) { JSONObject(mock.stream).offlineSource(32) }
        assertThrows(OfflineError::class.java) { JSONObject(STREAM).offlineSource(16) }
    }

    @Test fun activePauseRestartRangeAndLocalPlayback() = runBlocking {
        mock.wifi = true
        mock.mode = "block"
        var queue = mock.queue()
        mock.enqueue(queue)
        withTimeout(8000) { while (!mock.blocked) delay(10) }
        queue.pause(key)
        queue.until { it.active == null && it.items.singleOrNull()?.state == OfflineState.PAUSED }
        assertEquals(1024L, file.length())
        queue.shutdown()
        mock.mode = "complete"
        queue = mock.queue()
        queue.until { it.items.singleOrNull()?.state == OfflineState.PAUSED }
        queue.resume(key)
        queue.until { it.items.singleOrNull()?.state == OfflineState.READY }
        assertEquals("bytes=1024-", mock.media.last().header("Range"))
        assertEquals("\"v1\"", mock.media.last().header("If-Range"))
        assertArrayEquals(mock.bytes, file.readBytes())
        queue.position(key, 2500L)
        queue.until { it.items.first().position == 2500L }
        queue.shutdown()
        mock.online = false
        queue = mock.queue()
        assertEquals(2500L, queue.playback(key).second)
        assertFalse(mock.root.resolve("queue.json").readText().contains("token"))
        assertTrue(mock.requests.none { it.header("Cookie") != null })
        queue.shutdown()
        file.writeBytes(ByteArray(0))
        queue = mock.queue()
        queue.until { it.items.singleOrNull()?.state == OfflineState.FAILED }
        queue.shutdown()
    }

    @Test fun interruptedQueueRestartsInOrderAndCancelsActive() = runBlocking {
        mock.wifi = true
        mock.mode = "block"
        var queue = mock.queue()
        mock.enqueue(queue, setOf(19L, 20L))
        mock.enqueue(queue)
        withTimeout(8000) { while (!mock.blocked) delay(10) }
        queue.shutdown()
        mock.blocked = false
        queue = mock.queue()
        withTimeout(8000) { while (!mock.blocked) delay(10) }
        assertEquals(key, queue.snapshot.value.active)
        assertEquals(2, queue.snapshot.value.items.size)
        queue.remove(key)
        queue.until { it.active == "BV17x411w7KC-20" }
        assertFalse(file.parentFile!!.exists())
        queue.remove("BV17x411w7KC-20")
        queue.until { it.items.isEmpty() }
        queue.shutdown()
    }

    @Test fun revokedOrRiskBlockedBeforeResumeDoesNotContactCdn() = runBlocking {
        val queue = mock.queue()
        mock.enqueue(queue)
        queue.until { it.items.size == 1 }
        assertTrue(mock.requests.isEmpty())
        mock.authorized = false
        mock.wifi = true
        queue.changed()
        queue.until { it.items.single().error.contains("未授权") }
        mock.authorized = true
        mock.apiCode = -352
        queue.resume(key)
        queue.until { it.items.single().error.contains("-352") }
        assertTrue(mock.media.isEmpty())
        assertFalse(file.exists())
        queue.shutdown()
    }

    @Test fun rejectCorruptShortAndChangedResponseThenAllowFullRestart() = runBlocking {
        val queue = mock.queue()
        mock.wifi = true
        mock.mode = "invalid"
        mock.enqueue(queue)
        queue.until { it.items.firstOrNull()?.error?.contains("损坏") == true }
        mock.mode = "short"
        queue.resume(key)
        queue.until { it.items.single().error.contains("不完整") }
        mock.mode = "mismatch"
        queue.resume(key)
        queue.until { it.items.single().error.contains("断点") }
        mock.mode = "short"
        queue.resume(key)
        queue.until { it.items.single().error.contains("不完整") }
        mock.mode = "ignore"
        queue.resume(key)
        queue.until { it.items.single().state == OfflineState.READY }
        assertArrayEquals(mock.bytes, file.readBytes())
        queue.shutdown()
    }

    @Test fun losingWifiStopsBytesUntilExplicitOptOut() = runBlocking {
        val queue = mock.queue()
        mock.wifi = true
        mock.mode = "block"
        mock.enqueue(queue)
        withTimeout(8000) { while (!mock.blocked) delay(10) }
        mock.wifi = false
        queue.changed()
        queue.until { it.active == null && it.items.single().state == OfflineState.QUEUED }
        assertEquals(1024L, file.length())
        mock.mode = "complete"
        queue.wifi(false)
        queue.until { it.items.single().state == OfflineState.READY }
        queue.shutdown()
        val restored = mock.queue()
        restored.until { !it.wifiOnly }
        restored.shutdown()
    }
}
