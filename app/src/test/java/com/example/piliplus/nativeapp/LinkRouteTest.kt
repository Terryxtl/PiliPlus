package com.example.piliplus.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audio and music links route to their native pages. */
class LinkRouteTest {
    @Test fun audioLinks() {
        assertEquals("audio:12345", contentRoute("https://www.bilibili.com/audio/au12345"))
        assertEquals("audio:7", contentRoute("https://m.bilibili.com/audio/au7?share=1"))
        assertNull(contentRoute("https://www.bilibili.com/audio/au0"))
        assertNull(contentRoute("http://www.bilibili.com/audio/au7"))
    }

    @Test fun musicLinks() {
        assertEquals("music:MA123abc", contentRoute("https://music.bilibili.com/pc/music-detail?music_id=MA123abc"))
        assertEquals("music:MA9", contentRoute("https://music.bilibili.com/h5-music-detail?from=x&music_id=MA9#top"))
        assertEquals("music:MA9", contentRoute("https://music.bilibili.com/h5/music-detail?music_id=MA9"))
        assertNull(contentRoute("https://music.bilibili.com/pc/music-detail?music_id=XY9"))
        assertNull(contentRoute("https://evil.example/music.bilibili.com/pc/music-detail?music_id=MA9"))
    }
}
