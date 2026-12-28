package com.example.piliplus.nativeapp

import android.graphics.drawable.Animatable
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.request.Options
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = InboxActionsApp::class)
class NoticeMotionTest {
    @Test fun safeMixedSystemLinksAndUnknownSchemes() {
        val rows = noticeSpans("""前缀【BV17x411w7KC】【42】（987）#{详情}{"https://space.bilibili.com/88"}#{不安全}{javascript:alert(1)} www.bilibili.com/audio/au7""")
        assertEquals(listOf("BV17x411w7KC", dynamicAvToBv(42), "dynamic:987", "user:88", "audio:7"), rows.mapNotNull { it.route })
        assertTrue(rows.any { it.route == null && "不安全" in it.text })
        assertEquals(128, noticeSpans("（42）".repeat(256)).count { it.route != null })
    }

    @Test fun subCardCoversDetailsSuffixesAndCustomFaces() {
        val card = JSONObject("""{"main_title":"合集","sub_cards":[{"jump_url":"https://www.bilibili.com/audio/au7",
            "field1":"标题","field2":"作者","field3":"时长","cover_url":"//i0.hdslb.com/test.png"}]}""").whisperCard(16)!!
        assertEquals(WhisperLinkTarget("标题", "audio:7", "https://i0.hdslb.com/test.png", "作者\n时长"), card.links.single())
        val notify = JSONObject("""{"jump_uri_2":"https://space.bilibili.com/7","jump_text_2":"作者",
            "jump_uri_3":"https://www.bilibili.com/audio/au9","jump_text_3":"下一首"}""").whisperCard(10)!!
        assertEquals(listOf("user:7", "audio:9"), notify.links.map { it.route })
        val msg = JSONObject("""{"messages":[{"msg_seqno":1,"sender_uid":7,"receiver_id":42,"msg_type":6,
            "content":{"url":"//i0.hdslb.com/animate.gif","width":24,"height":21}}]}""")
        assertEquals(WhisperImage("https://i0.hdslb.com/animate.gif", 24, 21), parseWhisperChat(msg, 42, 7).rows.single().image)
        assertThrows(java.io.IOException::class.java) {
            parseAudioStream(JSONObject("""{"is_drm":1,"cdns":["https://a.bilivideo.com/1"]}"""))
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun gifDecoderUsesTwoFrameContentWithoutFileSuffix() {
        val app = RuntimeEnvironment.getApplication() as InboxActionsApp
        // Two 1x1 frames, black followed by white, 100 ms each.
        val bytes = ("47494638396101000100800000000000ffffff" +
            "21f904000a0000002c0000000001000100000202440100" +
            "21f904000a0000002c00000000010001000002024c01003b").decodeHex()
        val loader = app.newImageLoader()
        try {
            ImageSource(Buffer().write(bytes), app.cacheDir).use { source ->
                val result = SourceResult(source, null, DataSource.MEMORY)
                val decoder = requireNotNull(WhisperMotion.create(result, Options(app), loader))
                val decoded = runBlocking { requireNotNull(decoder.decode()) }
                assertTrue(decoded.drawable is Animatable)
                assertEquals(1, decoded.drawable.intrinsicHeight)
            }
        } finally { loader.shutdown() }
    }
}
