package com.example.piliplus.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Optional guest-only metadata check. No media URLs, room messages or account requests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContentProbe {
    @Test fun publicMetadata() = runBlocking {
        val api = Bili()
        suspend fun report(label: String, count: Bili.() -> Int) {
            val result = runCatching { api.guest(count) }
            println("$label => " + result.fold({ it.toString() }, { it.readable() }))
        }
        report("live parent areas") { areas().size }
        report("anime") { feed("番剧", 1, 0).size }
        report("cinema") { feed("影视", 1, 0).size }
        report("ss835 main episodes") { season("ss:835").chapters.first().episodes.size }
    }
}
