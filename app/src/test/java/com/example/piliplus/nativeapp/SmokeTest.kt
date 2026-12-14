package com.example.piliplus.nativeapp

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmokeTest {
    @Test fun videoLink() {
        assertEquals("BV17x411w7KC", videoId("https://www.bilibili.com/video/BV17x411w7KC/?p=4"))
        assertEquals("BV17x411w7KC#3", videoRoute("https://www.bilibili.com/video/BV17x411w7KC/?p=4"))
        assertNull(videoId("https://untrusted.invalid/video/BV17x411w7KC"))
    }
}
