package com.example.piliplus.nativeapp

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.sqlite.driver.AndroidSQLiteDriver
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

const val STREAM = """{"dash":{
    "video":[{"codecs":"avc1","id":16,"baseUrl":"https://example.org/16.mp4"},
    {"codecs":"avc1","id":32,"base_url":"https://example.org/32.mp4"},
    {"codecs":"avc1","id":80,"base_url":"https://example.org/80.mp4"},
    {"codecs":"avc1","id":64,"base_url":"https://example.org/64.mp4","is_drm":1}],
    "audio":[{"id":30216,"bandwidth":64000,"baseUrl":"https://example.org/30216.m4a"},
    {"id":30280,"bandwidth":192000,"baseUrl":"https://example.org/30280.m4a"},
    {"id":30250,"bandwidth":384000,"baseUrl":"https://example.org/30250.m4a"}]},
    "support_formats":[{"quality":80,"need_vip":true}]}"""

fun Context.fixture(name: String): String {
    val file = cacheDir.resolve(name)
    if (!file.exists()) {
        checkNotNull(PlaybackTest::class.java.getResourceAsStream("/player/$name")).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
    }
    return Uri.fromFile(file).toString()
}

fun Context.mapMedia(stream: Stream) = stream.copy(
    urls = stream.urls.map { fixture(it.substringAfterLast('/')) },
    audio = stream.audio?.let { fixture(it.substringAfterLast('/')) }
)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class PlaybackTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun publicChoicesOnly() {
        val stream = JSONObject(STREAM).playable(80)
        assertEquals(listOf(16, 32), stream.options)
        assertEquals(32, stream.quality)
        assertEquals(listOf("192K", "64K"), stream.audioTracks.map { it.label })
        assertEquals("https://example.org/30216.m4a", stream.select(16, 1).audio)
        for (field in listOf("pay", "need_vip", "is_preview", "is_ugc_pay_preview", "is_drm", "need_login")) {
            assertThrows(IOException::class.java) { JSONObject(STREAM).put(field, 1).playable(32) }
        }
        assertThrows(IOException::class.java) {
            JSONObject("""{"durl":[{"url":"https://example.org/1"},{"url":"https://example.org/2"}]}""").playable(32)
        }
    }

    @Test fun captionsCoverBoundaryOverlapsAndSeeks() {
        val timeline = CueTimeline(parseCues("""{"body":[
            {"from":2,"to":3,"content":"B"},{"from":0.375,"to":4,"content":"A"},
            {"from":-1,"to":5,"content":"X"},{"from":7,"to":6,"content":"Z"}]}""".toByteArray()))
        assertEquals("", timeline.textAt(374))
        assertEquals("A", timeline.textAt(375))
        assertEquals("A\nB", timeline.textAt(2000))
        assertEquals("A", timeline.textAt(3000))
        assertEquals("", timeline.textAt(4000))
        assertEquals("A\nB", timeline.textAt(2999))
        assertTrue(validCaptionUrl("https://aisubtitle.hdslb.com/a"))
        assertFalse(validCaptionUrl("https://hdslb.com.example.org/a"))
        assertFalse(validCaptionUrl("https://abc@a.hdslb.com/a"))
        assertFalse(validCaptionUrl("file:///tmp/sub"))
    }

    @Test fun updateLocalProgressNeverRecreatesDeletedVideos() {
        AndroidSQLiteDriver().open(":memory:").use { connection ->
            val db = Library(connection)
            val item = Entry("content://files/a", "fixture")
            db.put(Shelf.LOCAL, item)
            db.updateLocalPosition(item.id, 3500)
            assertEquals(3500L, db.progress(Shelf.LOCAL, item.id))
            db.remove(Shelf.LOCAL, item.id)
            db.updateLocalPosition(item.id, 0)
            assertNull(db.progress(Shelf.LOCAL, item.id))
        }
    }

    private fun ExoPlayer.await(state: Int) {
        val deadline = System.nanoTime() + 8_000_000_000
        while (playbackState != state && System.nanoTime() < deadline) {
            playerError?.let { throw it }
            shadowOf(Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(2)
        }
        assertEquals(state, playbackState)
    }

    @Test fun mergedMediaReadySwitchAndEnd() {
        val player = TestExoPlayerBuilder(context).build()
        try {
            val stream = JSONObject(STREAM).playable(32)
            val movie = Entry("BV17x411w7KC", "合成测试")
            player.replaceTracks(context.mapMedia(stream).source(context, movie), 2300)
            player.await(Player.STATE_READY)
            assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
            assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
            assertEquals(320, player.videoFormat!!.width)
            assertEquals("合成测试", player.mediaMetadata.title)
            player.setPlaybackSpeed(1.5f)
            player.replaceTracks(context.mapMedia(stream.select(16, 1)).source(context, movie))
            player.await(Player.STATE_READY)
            assertEquals(2300L, player.currentPosition)
            assertEquals(160, player.videoFormat!!.width)
            assertEquals(1.5f, player.playbackParameters.speed)
            assertFalse(player.playWhenReady)
            player.play()
            player.await(Player.STATE_ENDED)
        } finally { player.release() }
    }

    @Test fun segmentedMediaSeeksAcrossBoundaryOnOneTimeline() {
        val player = TestExoPlayerBuilder(context).build()
        try {
            val stream = JSONObject("""{"durl":[{"url":"https://example.org/16.mp4","length":6000},
                {"url":"https://example.org/32.mp4","length":6000}]}""").playable(32)
            player.replaceTracks(context.mapMedia(stream).source(context, null), 7500)
            player.await(Player.STATE_READY)
            assertEquals(1, player.mediaItemCount)
            assertEquals(12000L, player.duration)
            assertEquals(7500L, player.currentPosition)
            assertEquals(320, player.videoFormat!!.width)
            player.seekTo(1500)
            player.await(Player.STATE_READY)
            assertEquals(1500L, player.currentPosition)
            assertEquals(160, player.videoFormat!!.width)
        } finally { player.release() }
    }

    @Test fun pipAspectRatioHandlesUnknownAndExtremeDimensions() {
        fun ratio(w: Int, h: Int) = androidx.media3.common.VideoSize(w, h).pipRatio().toFloat()
        assertEquals(16f / 9f, ratio(0, 0), .001f)
        assertEquals(.42f, ratio(1, 10), .001f)
        assertEquals(2.38f, ratio(10, 1), .001f)
        assertEquals(.5625f, ratio(1080, 1920), .001f)
    }

    @Test fun foregroundControllerSeeksButCannotReplaceMedia() {
        val player = TestExoPlayerBuilder(context).setClock(androidx.media3.common.util.Clock.DEFAULT).build()
        val session = foregroundSession(context, player)
        val future = MediaController.Builder(context, session.token).buildAsync()
        fun pump(until: () -> Boolean) {
            val deadline = System.nanoTime() + 6_000_000_000
            while (!until() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
                Thread.sleep(2)
            }
            assertTrue(until())
        }
        try {
            val stream = JSONObject(STREAM).playable(32)
            player.replaceTracks(context.mapMedia(stream).source(context, Entry("id", "合成测试")))
            player.await(Player.STATE_READY)
            pump { future.isDone }
            val remote = future.get()
            pump { remote.mediaMetadata.title == "合成测试" }
            assertTrue(remote.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            assertFalse(remote.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS))
            assertFalse(remote.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM))
            assertFalse(remote.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
            assertFalse(remote.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH))
            assertFalse(remote.isCommandAvailable(Player.COMMAND_STOP))
            remote.seekTo(3200)
            pump { player.currentPosition == 3200L }
            remote.play()
            pump { player.playWhenReady }
            remote.pause()
            pump { !player.playWhenReady }
        } finally {
            MediaController.releaseFuture(future)
            session.release()
            player.release()
        }
    }
}
