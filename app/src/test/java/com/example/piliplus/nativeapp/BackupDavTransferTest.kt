package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

private fun Request.response(code: Int, body: ResponseBody = "".toResponseBody()) =
    Response.Builder().request(this).code(code).message("synthetic").protocol(Protocol.HTTP_1_1).body(body)

private val testConfig = WebDavConfig("https://backup.invalid/", "fixture", "never-transfer")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DiskRecoveryApp::class)
class BackupDavTransferTest {
    private val app get() = RuntimeEnvironment.getApplication() as DiskRecoveryApp
    private val name = backupFileName(false)

    @Test fun onlyResumeAtExactOffsetUnderSameStrongValidator() {
        for (mode in listOf("ok", "weak", "changed", "shift", "full", "conflict")) {
            val requests = mutableListOf<Request>()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += request
                assertEquals("GET", request.method)
                assertEquals("identity", request.header("Accept-Encoding"))
                if (requests.size == 1) {
                    val truncated = object : ResponseBody() {
                        override fun contentType() = null
                        override fun contentLength() = 6L
                        override fun source() = Buffer().writeUtf8("abc")
                    }
                    request.response(200, truncated).header("ETag", if (mode == "weak") "W/\"1\"" else "\"1\"").build()
                } else {
                    assertEquals("bytes=3-", request.header("Range"))
                    assertEquals("\"1\"", request.header("If-Match"))
                    request.response(when (mode) { "full" -> 200; "conflict" -> 412; else -> 206 }, "def".toResponseBody())
                        .header("ETag", if (mode == "changed") "\"2\"" else "\"1\"")
                        .header("Content-Range", if (mode == "shift") "bytes 2-5/6" else "bytes 3-5/6").build()
                }
            }.build()
            val client = WebDavClient(testConfig, http)
            if (mode == "ok") assertEquals("abcdef", String(client.download(name)))
            else assertThrows(IOException::class.java) { client.download(name) }
            assertEquals(if (mode == "weak") 1 else 2, requests.size)
        }
    }

    @Test fun putConflictIsFinalButReadbackFailureIsUncertainAcrossReopen() {
        val requests = mutableListOf<Request>()
        var reject = true
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests += req
            when (req.method) {
                "MKCOL" -> req.response(405)
                "PUT" -> req.response(if (reject) 412 else 201)
                "GET" -> req.response(412)
                else -> error("unexpected")
            }.build()
        }.build()
        val client = WebDavClient(testConfig, http)
        val target = client.target(7, name)
        val old = DavFile(name, null, null, "\"a\"")
        fun write() = app.library.uploadBackup(client, name, 7, "test".toByteArray(), old)
        assertThrows(DavPutRejected::class.java) { write() }
        assertEquals("\"a\"", requests.last().header("If-Match"))
        assertNull(app.library.pendingUpload(target))
        reject = false
        assertThrows(BackupError::class.java) { write() }
        val receipt = app.reopen().pendingUpload(target)!!
        assertNull(app.library.pendingUpload(client.target(8, name)))
        val count = requests.size
        assertThrows(BackupError::class.java) { write() }
        assertThrows(BackupError::class.java) { app.library.verifyUpload(client, name, 8, receipt) }
        assertEquals(count, requests.size)
        app.library.dismissUpload(receipt)
        assertNull(app.reopen().pendingUpload(target))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupDavTransferEntryTest {
    @get:Rule val rule = createComposeRule()

    @Test fun conflictingWriteReturnsToPreviewEntryWithoutRetry() {
        val app = RuntimeEnvironment.getApplication() as TestApp
        app.webDavStore.save(testConfig)
        val calls = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += request.method
            when (request.method) {
                "PROPFIND" -> request.response(207, """<d:multistatus xmlns:d="DAV:"><d:response>
                    <d:href>${request.url.encodedPath}</d:href><d:propstat><d:prop><d:getetag>"v1"</d:getetag>
                    </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>""".toResponseBody())
                "MKCOL" -> request.response(405)
                "PUT" -> {
                    assertEquals("\"v1\"", request.header("If-Match"))
                    request.response(412)
                }
                else -> error("Unexpected request")
            }.build()
        }.build()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { WebDavScreen({}) { WebDavClient(it, http) } }
            }
        }
        rule.onNodeWithText("备份设置").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("将被覆盖", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("PROPFIND"), calls)
        rule.onNodeWithText("备份").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText("服务上的备份已变化，请重新预览").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("备份设置").assertIsEnabled()
        rule.onNodeWithText("核对上次上传").assertDoesNotExist()
        assertEquals(listOf("PROPFIND", "MKCOL", "PUT"), calls)
    }

    @Test fun lostPutResponseCanBeCheckedInUiWithoutReplayingWrite() {
        val app = RuntimeEnvironment.getApplication() as TestApp
        app.webDavStore.save(testConfig)
        val requests = CopyOnWriteArrayList<Request>()
        var bytes = byteArrayOf()
        var mismatch = true
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            when (request.method) {
                "PROPFIND" -> request.response(404)
                "MKCOL" -> request.response(405)
                "PUT" -> {
                    assertTrue(request.body!!.isOneShot())
                    assertEquals("*", request.header("If-None-Match"))
                    bytes = Buffer().apply { request.body!!.writeTo(this) }.readByteArray()
                    throw IOException("lost response")
                }
                "GET" -> request.response(200, (if (mismatch) byteArrayOf(1) else bytes).toResponseBody())
                else -> error("Unexpected request")
            }.build()
        }.build()
        rule.setContent {
            CompositionLocalProvider(LocalApp provides app) {
                MaterialTheme { WebDavScreen({}) { WebDavClient(it, http) } }
            }
        }
        fun see(label: String) = rule.waitUntil(UI_WAIT) {
            rule.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(label: String) {
            see(label)
            rule.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        }
        click("备份设置")
        click("备份")
        see("上传结果未确认")
        click("核对上次上传")
        see("云端内容与上次上传不一致")
        rule.onNodeWithText("备份设置").assertIsNotEnabled()
        mismatch = false
        click("核对上次上传")
        see("已核对，云端内容与上次上传一致")
        rule.onNodeWithText("备份设置").assertIsEnabled()
        assertFalse(String(bytes).contains("never-transfer"))
        assertEquals(listOf("PROPFIND", "MKCOL", "PUT", "GET", "GET"), requests.map { it.method })
    }
}
