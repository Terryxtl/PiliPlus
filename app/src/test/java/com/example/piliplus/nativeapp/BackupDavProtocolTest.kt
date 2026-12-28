package com.example.piliplus.nativeapp

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupDavProtocolTest {
    private val requests = mutableListOf<Request>()
    private fun client(answer: (Request) -> Pair<Int, String>): WebDavClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (code, body) = answer(request)
            Response.Builder().request(request).code(code).message("synthetic").protocol(Protocol.HTTP_1_1)
                .body(body.toResponseBody()).build()
        }.build()
        return WebDavClient(WebDavConfig("https://example.invalid/root/"), http)
    }

    private val multi = """<d:multistatus xmlns:d="DAV:">
        <d:response><d:href>/other</d:href><d:status>HTTP/1.1 403 Forbidden</d:status></d:response>
        <d:response><d:href>https://example.invalid/root/PiliPlus/backup.json</d:href>
        <d:propstat><d:prop><d:getetag>"current"</d:getetag><d:getcontentlength>3</d:getcontentlength>
        <d:getlastmodified>Tue, 01 Dec 2026 08:00:00 GMT</d:getlastmodified></d:prop>
        <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
        <d:propstat><d:prop><d:getetag>"wrong"</d:getetag></d:prop>
        <d:status>HTTP/1.1 404 Not Found</d:status></d:propstat></d:response></d:multistatus>"""

    @Test fun successfulPropertyWinsAndStrongTagGuardsReadback() {
        val client = client {
            when (it.method) {
                "PROPFIND" -> 207 to multi
                "PUT" -> 204 to ""
                "GET" -> 200 to "new"
                else -> error("unexpected")
            }
        }
        val file = client.stat("backup.json")!!
        assertEquals("\"current\"", file.etag)
        assertEquals(3L, file.size)
        client.uploadChecked("backup.json", "new".toByteArray(), file)
        assertEquals(listOf("PROPFIND", "PUT", "GET"), requests.map { it.method })
        assertEquals("0", requests.first().header("Depth"))
        assertEquals(file.etag, requests[1].header("If-Match"))
    }

    @Test fun weakTagUsesModificationTimeAndReadbackMismatchFails() {
        val client = client {
            when (it.method) {
                "PROPFIND" -> 207 to multi.replace("\"current\"", "W/\"current\"")
                "PUT" -> 201 to ""
                "GET" -> 200 to "mismatch"
                else -> error("unexpected")
            }
        }
        val file = client.stat("backup.json")!!
        assertThrows(IOException::class.java) { client.uploadChecked("backup.json", "new".toByteArray(), file) }
        assertEquals(listOf("PROPFIND", "PROPFIND", "PUT", "GET"), requests.map { it.method })
        assertEquals("Tue, 01 Dec 2026 08:00:00 GMT", requests[2].header("If-Unmodified-Since"))
    }

    @Test fun rejectMalformedUnrelatedOrRedirectedResponsesBeforeWriting() {
        for (xml in listOf(multi.dropLast(8), multi.replace("example.invalid", "other.invalid"), "<html/>")) {
            assertThrows(IOException::class.java) { client { 207 to xml }.stat("backup.json") }
        }
        assertThrows(IOException::class.java) { client { 301 to "" }.prepare() }
        assertFalse(requests.any { it.method == "PUT" })
    }
}
