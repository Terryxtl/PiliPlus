package com.example.piliplus.nativeapp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

internal const val TEST_CATALOG = """{"season_id":99,"title":"授权示例","rights":{"can_watch":1,"allow_download":1},
 "episodes":[{"id":31,"cid":19,"status":2,"title":"首集","rights":{"allow_download":1}},
 {"id":32,"cid":20,"status":2,"title":"不可缓存","rights":{"allow_download":0}}]}"""

internal fun OfflineFixture.twoParts() = """{"quality":16,"timelength":360001,"durl":[
 {"order":1,"url":"https://test.bilivideo.com/a?token=one","size":${bytes.size},"length":180000},
 {"order":2,"url":"https://test.bilivideo.com/b?token=two","size":${bytes.size},"length":180001}]}"""

internal fun OfflineFixture.waveApi(path: String): ByteArray? = when (path) {
    "/x/player/wbi/playurl" -> """{"code":0,"data":${twoParts()}}"""
    "/pgc/view/web/season" -> """{"code":0,"result":$TEST_CATALOG}"""
    "/pugv/view/web/season" -> """{"code":0,"data":$TEST_CATALOG}"""
    "/pgc/player/web/v2/playurl" -> """{"code":0,"result":{"video_info":$stream}}"""
    "/pugv/player/web/playurl" -> """{"code":0,"data":$stream}"""
    else -> null
}?.toByteArray()

internal val offlineBullet = byteArrayOf(10, 8, 24, 5, 58, 4, 100, 101, 109, 111)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class OfflineWaveTest {
    private val fixture = OfflineFixture()
    private val key = "BV17x411w7KC-19"
    private suspend fun OfflineQueue.waitFor(check: (OfflineSnapshot) -> Boolean) =
        withTimeout(8000) { snapshot.first(check) }

    @Test fun segmentAndBulletResumePersistsAndValidatesAllLocalFiles() = runBlocking {
        fixture.wifi = true
        fixture.extra = {
            if (it.url.encodedPath.endsWith("seg.so")) offlineBullet else fixture.waveApi(it.url.encodedPath)
        }
        var queue = fixture.queue()
        fixture.enqueue(queue, options = OfflineOptions(danmaku = true))
        queue.waitFor { it.items.singleOrNull()?.state == OfflineState.READY }
        val item = queue.snapshot.value.items.single()
        assertEquals(fixture.bytes.size * 2L + item.dmSize, item.size)
        assertEquals(listOf("1", "2"), fixture.requests.filter { it.url.encodedPath.endsWith("seg.so") }
            .map { it.url.queryParameter("segment_index") })
        assertFalse(fixture.root.resolve("queue.json").readText().contains("token"))
        queue.shutdown()
        fixture.online = false
        queue = fixture.queue()
        val media = queue.media(key)
        assertEquals("demo", media.danmaku.single().message)
        assertEquals(listOf(180000L, 180001L), media.stream.lengths)
        assertEquals(listOf("media.mp4", "media-1.mp4"), media.stream.urls.map { it.substringAfterLast('/') })
        queue.shutdown()
        fixture.root.resolve("$key/media-1.mp4").writeBytes(byteArrayOf())
        queue = fixture.queue()
        queue.waitFor { it.items.singleOrNull()?.state == OfflineState.FAILED }
        queue.shutdown()
    }

    @Test fun deniedSecondSegmentRejectedBeforeAnyCdnRequest() = runBlocking {
        fixture.wifi = true
        val data = JSONObject(fixture.twoParts())
        data.list("durl")[1].put("rights", JSONObject().put("download", 0))
        fixture.extra = {
            if (it.url.encodedPath.endsWith("playurl")) """{"code":0,"data":$data}""".toByteArray() else null
        }
        val queue = fixture.queue()
        fixture.enqueue(queue)
        queue.waitFor { it.items.singleOrNull()?.state == OfflineState.FAILED }
        assertTrue(fixture.media.isEmpty())
        queue.shutdown()
    }

    @Test fun retrySurvivesRestartRechecksPermissionAndNeverRetriesForbidden() = runBlocking {
        fixture.wifi = true
        fixture.retryDelay = 800
        fixture.status = 503
        var queue = fixture.queue()
        fixture.enqueue(queue)
        queue.waitFor { it.items.singleOrNull()?.retries == 1 }
        queue.shutdown()
        fixture.status = 403
        queue = fixture.queue()
        queue.waitFor { it.items.singleOrNull()?.state == OfflineState.FAILED }
        assertEquals(2, fixture.requests.count { it.url.encodedPath.endsWith("/view") })
        assertEquals(2, fixture.media.size)
        assertTrue(queue.snapshot.value.items.single().error.contains("403"))
        queue.shutdown()
    }

    @Test fun authorizedSeasonAndCourseRefuseRevocationMismatchPreviewAndProtection() {
        for (kind in OfflineKind.entries) {
            val catalog = JSONObject(String(fixture.waveApi(kind.view)!!)).cacheCatalog(kind, 99)
            val episode = catalog.episodes.single()
            assertEquals(31L, episode.target.id)
            val item = OfflineItem("", episode.cid, catalog.name, "P1 首集", 16, episode = episode.target)
            assertEquals(item, OfflineItem(item.json()))
            val authorized = Bili { fixture.waveApi(it.substringBefore('?').substringAfter(".com"))!! }
            assertEquals(fixture.bytes.size.toLong(), authorized.offlinePlan(item).sources.single().size)
            for (field in listOf("drm", "is_preview", "is_pay", "is_locked", "no_download", "area_limit")) {
                val denied = Bili {
                    val path = it.substringBefore('?').substringAfter(".com")
                    val response = JSONObject(String(fixture.waveApi(path)!!))
                    if (path == kind.play) response.obj(kind.field).put(field, 1)
                    response.toString().toByteArray()
                }
                assertThrows(OfflineError::class.java) { denied.offlinePlan(item) }
            }
            assertThrows(OfflineError::class.java) { authorized.offlinePlan(item.copy(cid = 20)) }
            var calls = 0
            val revoked = Bili {
                calls++
                String(fixture.waveApi(kind.view)!!).replace("allow_download", "unknown").toByteArray()
            }
            assertThrows(OfflineError::class.java) { revoked.offlinePlan(item) }
            assertEquals(1, calls)
        }
    }

    @Test fun advancedDashRequiresMatchingIdCodecContainerAndParentRights() {
        for ((codec, name) in mapOf(VideoCodec.HEVC to "hev1", VideoCodec.AV1 to "av01")) {
            val data = JSONObject(fixture.dash.replace("avc1", name))
            val dash = data.obj("dash")
            val audio = dash.list("audio").first()
            for ((id, kind) in mapOf(30250 to "dolby", 30255 to "dolby", 30251 to "flac")) {
                val track = JSONObject(audio.toString()).put("id", id).put("codecs", if (kind == "dolby") "ec-3" else "fLaC")
                val extra = JSONObject().put("audio", if (kind == "dolby") org.json.JSONArray().put(track) else track)
                dash.put(kind, extra)
                val item = OfflineItem("BV17x411w7KC", 19, "标题", "P1", 16,
                    options = OfflineOptions(OfflineFormat.DASH, id, codec = codec))
                val tracks = data.offlineDash(item)
                assertEquals(codec.mime, tracks.first().mime)
                assertEquals(if (kind == "dolby") "audio/eac3" else "audio/flac", tracks.last().mime)
                extra.put("contentProtection", true)
                assertThrows(OfflineError::class.java) { data.offlineDash(item) }
                extra.remove("contentProtection")
                track.put("codecs", "mp4a.40")
                assertThrows(OfflineError::class.java) { data.offlineDash(item) }
            }
        }
    }

    @Test fun media3ChecksRealCodecSamplesAndRejectsMislabeledTracks() {
        for ((codec, mime) in mapOf("hevc" to "video/hevc", "av1" to "video/av01",
            "flac" to "audio/flac", "eac3" to "audio/eac3")) {
            fixture.root.mkdirs()
            val file = fixture.root.resolve("verify-$codec.mp4")
            javaClass.getResourceAsStream("/player/verify-$codec.mp4")!!.use { file.writeBytes(it.readBytes()) }
            val audio = mime.startsWith("audio/")
            verifyOfflineMedia(file, audio, mime) { false }
            assertThrows(OfflineError::class.java) {
                verifyOfflineMedia(file, audio, if (audio) "audio/mp4a-latm" else "video/avc") { false }
            }
        }
    }

    @Test fun cloudFailureOrChangedOwnerNeverPublishesPartialResults() = runBlocking {
        val portal = FakePortal()
        val owner = portal.signIn()
        val old = PlaylistPage(listOf(Entry("BV17x411w7KC", "视频")), listOf("11"), true)
        assertThrows(IOException::class.java) { runBlocking { readCloudPlaylist({ _, _ -> }) { old } } }
        portal.accounts.logout()
        assertThrows(Expired::class.java) {
            portal.accounts.playlistPage(owner, CloudSource.Later(LaterView.ALL, false, ""), 2)
        }
        Unit
    }
}
