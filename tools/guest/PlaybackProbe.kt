package com.example.piliplus.nativeapp

import okhttp3.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

// Explicit guest-only diagnostic. Never print signed URLs or store a full remote video.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackProbe {
    @Test fun publicVideo() {
        val api = Bili()
        val bv = "BV17x411w7KC"
        fun probe(label: String, block: () -> Unit) {
            runCatching(block).onFailure { println("$label " + it.javaClass.simpleName + " " + it.readable()) }
        }
        probe("detail") {
            val part = api.detail(bv).parts.first()
            println("cid=" + part.cid)
            probe("captions") {
                val tracks = api.captions(bv, part.cid)
                println("captions=" + tracks.size)
                tracks.firstOrNull()?.let { println("cues=" + api.cues(it).size) }
            }
            probe("stream") {
                val stream = api.stream(bv, part.cid, 32, System.getenv("PILIPLUS_PROBE_DASH") == "1")
                println("quality=" + stream.quality + " options=" + stream.options + " audio=" + stream.audioTracks.map { it.id })
                val client = OkHttpClient.Builder().followRedirects(false).build()
                fun checkTrack(type: String, url: String) = probe(type) {
                    val request = Request.Builder().url(url).header("User-Agent", AGENT)
                        .header("Referer", REFERER).header("Range", "bytes=0-524287").build()
                    println(type + " CDN " + request.url.topPrivateDomain())
                    require(request.url.isHttps && request.url.topPrivateDomain() in setOf("bilivideo.com", "bilivideo.cn", "bilivideo.net", "hdslb.com", "upos-hz-mirrorakam.akamaized.net"))
                    client.newCall(request).execute().use { response ->
                        println(type + " HTTP " + response.code)
                        if (response.code == 206) {
                            val bytes = response.peekBody(524288).bytes()
                            println(type + " bytes=" + bytes.size)
                            val tmp = File.createTempFile("guest", ".mp4")
                            try {
                                tmp.writeBytes(bytes)
                                val process = ProcessBuilder("ffmpeg", "-v", "error", "-i", tmp.path, "-t", "1",
                                    "-progress", "pipe:1", "-f", "null", "-").redirectErrorStream(true).start()
                                val lines = process.inputStream.bufferedReader().readLines()
                                println(type + " ffmpeg=" + process.waitFor() + " " + lines.lastOrNull { it.startsWith("out_time_us=") })
                            } finally { tmp.delete() }
                        }
                    }
                }
                checkTrack("video", stream.urls.first())
                stream.audio?.let { checkTrack("audio", it) }
            }
        }
    }
}
