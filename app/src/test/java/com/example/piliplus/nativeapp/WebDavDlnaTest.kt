package com.example.piliplus.nativeapp

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Collections

private const val CAST_NAV = """{"code":-101,"data":{"wbi_img":{"img_url":"https://example.org/0123456789abcdef0123456789abcdef.png","sub_url":"https://example.org/0123456789abcdef0123456789abcdef.png"}}}"""
private const val CAST_TV_PLAY = """{"code":0,"data":{"quality":80,"durl":[{"order":1,"length":1000,"url":"ftp://bad.example/x",
    "backup_url":["http://upos-sz-mirrorcos.bilivideo.com/v.mp4?e=1","https://b.example/v.mp4"]}]}}"""
private const val CAST_WEB_PLAY = """{"code":0,"data":{"quality":32,"durl":[{"length":1000,"url":"https://cn.bilivideo.com/web.mp4"}]}}"""

private const val RENDERER_DESCRIPTION = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>客厅电视</friendlyName>
    <modelName>合成型号 &amp; 1</modelName>
    <serviceList>
      <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service>
      <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>AVTransport/control</controlURL></service>
    </serviceList>
  </device>
</root>"""

private const val RENDERER_POSITION = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
<u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><Track>1</Track>
<TrackDuration>0:10:00</TrackDuration><TrackMetaData>&lt;DIDL-Lite&gt;&lt;/DIDL-Lite&gt;</TrackMetaData>
<RelTime>00:01:05.500</RelTime></u:GetPositionInfoResponse></s:Body></s:Envelope>"""

private const val RENDERER_FAULT = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>
<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
<errorCode>716</errorCode><errorDescription>Resource not found</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""

private const val RENDERER_LOCATION = "http://192.168.1.20:49152/desc.xml"

/** A renderer that answers description, transport and position requests and records SOAP actions. */
private class FakeRenderer : LanHttp {
    val actions: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val bodies: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var fail = false
    override fun exchange(method: String, url: String, headers: Map<String, String>, body: String?): LanResponse {
        if (method == "GET") return if (url == RENDERER_LOCATION) LanResponse(200, RENDERER_DESCRIPTION) else LanResponse(404, "")
        val action = headers["SOAPACTION"].orEmpty().substringAfter('#').trim('"')
        actions += action
        bodies += body.orEmpty()
        if (fail) return LanResponse(500, RENDERER_FAULT)
        return when (action) {
            "GetPositionInfo" -> LanResponse(200, RENDERER_POSITION)
            "GetTransportInfo" -> LanResponse(200, "<r><CurrentTransportState>PLAYING</CurrentTransportState></r>")
            else -> LanResponse(200, "<r/>")
        }
    }
}

/** Answers M-SEARCH once with a good reply and two that must be ignored. */
private class FakeSsdp : SsdpChannel {
    private val replies = ArrayDeque(listOf(
        "HTTP/1.1 200 OK\r\nLOCATION: http://8.8.8.8/desc.xml\r\nUSN: uuid:public\r\n\r\n" to "8.8.8.8",
        "HTTP/1.1 200 OK\r\nLOCATION: $RENDERER_LOCATION\r\nUSN: uuid:spoofed\r\n\r\n" to "192.168.1.99",
        "HTTP/1.1 200 OK\r\nLOCATION: $RENDERER_LOCATION\r\nUSN: uuid:tv::urn:x\r\nST: $AV_TRANSPORT\r\n\r\n" to "192.168.1.20"))
    val sent = mutableListOf<String>()
    override fun send(message: String) { synchronized(sent) { sent += message } }
    override fun receive(timeoutMs: Int): Pair<String, String>? {
        synchronized(replies) { replies.removeFirstOrNull() }?.let { return it }
        Thread.sleep(timeoutMs.toLong().coerceAtMost(50))
        return null
    }
    override fun close() {}
}

/** In-memory WebDAV server behind an OkHttp interceptor. */
private class FakeDav : Interceptor {
    val files = mutableMapOf<String, ByteArray>()
    val folders = mutableSetOf("/dav/")
    val calls: MutableList<Request> = Collections.synchronizedList(mutableListOf())
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        calls += request
        val path = request.url.encodedPath
        fun respond(code: Int, body: String = "") = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("fake").body(body.toResponseBody(null)).build()
        if (request.header("Authorization") != Credentials.basic("用户", "secret-pass", Charsets.UTF_8)) return respond(401)
        return when (request.method) {
            "MKCOL" -> respond(if (folders.add(path)) 201 else 405)
            "PROPFIND" -> if (path in files) respond(207, """<d:multistatus xmlns:d="DAV:"><d:response><d:href>$path</d:href>
                <d:propstat><d:prop><d:getlastmodified>Tue, 01 Dec 2026 08:00:00 GMT</d:getlastmodified>
                <d:getcontentlength>${files[path]!!.size}</d:getcontentlength></d:prop></d:propstat></d:response></d:multistatus>""")
                else respond(404)
            "PUT" -> {
                val buffer = Buffer()
                request.body!!.writeTo(buffer)
                files[path] = buffer.readByteArray()
                respond(201)
            }
            "GET" -> files[path]?.let { respond(200, String(it)) } ?: respond(404)
            else -> respond(405)
        }
    }
}

private val goodConfig = WebDavConfig("https://dav.example.com/dav/", "用户", "secret-pass", "/备份/")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DlnaParsingTest {
    @Test fun bvidConvertsToAid() {
        assertEquals(170001L, bvToAv("BV17x411w7KC"))
        assertNull(bvToAv("BV17x411w7K"))
        assertNull(bvToAv("av170001"))
        assertEquals(CastTarget(false, 170001, 5, "标题"), CastTarget.ugc("BV17x411w7KC", 5, "标题"))
        assertNull(CastTarget.ugc("BV17x411w7KC", 0, "标题"))
    }

    @Test fun routeRoundTripsAndRejectsBadInput() {
        val target = CastTarget(true, 33, 44, "第 1 话: 开始")
        assertEquals("dlna:pgc:33:44:第 1 话: 开始", target.route)
        assertEquals(target, CastTarget.parse(target.route))
        assertEquals(CastTarget(false, 1, 2, ""), CastTarget.parse("dlna:ugc:1:2"))
        for (bad in listOf("dlna:ugc:0:2:x", "dlna:xyz:1:2:x", "dlna:ugc:1", "video:ugc:1:2:x", "dlna:ugc:a:2:x"))
            assertNull(bad, CastTarget.parse(bad))
    }

    @Test fun ssdpRepliesNeedOkStatusAndPrivateLocation() {
        val reply = parseSsdpReply("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nlocation: $RENDERER_LOCATION\r\n" +
            "USN: uuid:abc::urn:schemas-upnp-org:service:AVTransport:1\r\nST: $AV_TRANSPORT\r\n\r\n")
        assertEquals(SsdpReply(RENDERER_LOCATION, "uuid:abc", AV_TRANSPORT), reply)
        assertNull(parseSsdpReply("HTTP/1.1 404 Not Found\r\nLOCATION: $RENDERER_LOCATION\r\n\r\n"))
        assertNull(parseSsdpReply("HTTP/1.1 200 OK\r\nLOCATION: http://example.com/d.xml\r\n\r\n"))
        assertNull(parseSsdpReply("HTTP/1.1 200 OK\r\nLOCATION: https://192.168.1.2/d.xml\r\n\r\n"))
        assertNull(parseSsdpReply("HTTP/1.1 200 OK\r\nUSN: x\r\n\r\n"))
        assertTrue(ssdpSearch(AV_TRANSPORT).startsWith("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"))
        assertTrue(ssdpSearch(AV_TRANSPORT).endsWith("ST: $AV_TRANSPORT\r\nUSER-AGENT: Android UPnP/1.1 PiliPlus/1.0\r\n\r\n"))
    }

    @Test fun lanAddressesOnly() {
        for (ok in listOf("10.0.0.1", "172.16.5.4", "172.31.0.1", "192.168.0.1", "169.254.3.3")) assertTrue(ok, privateIpv4(ok))
        for (bad in listOf("8.8.8.8", "172.32.0.1", "192.169.0.1", "127.0.0.1", "192.168.1", "192.168.01.1", "tv.local"))
            assertFalse(bad, privateIpv4(bad))
        assertEquals(LanUrl("192.168.1.20", 49152, "/a/b?x=1"), lanUrl("http://192.168.1.20:49152/a/b?x=1"))
        assertEquals(LanUrl("10.1.1.1", 80, "/"), lanUrl("http://10.1.1.1"))
        assertNull(lanUrl("http://user:pw@10.1.1.1/"))
    }

    @Test fun descriptionFindsAvTransportAndResolvesRelativeControl() {
        val device = parseDeviceDescription(RENDERER_DESCRIPTION, RENDERER_LOCATION, "uuid:tv")!!
        assertEquals("客厅电视", device.name)
        assertEquals("合成型号 & 1", device.model)
        assertEquals("http://192.168.1.20:49152/AVTransport/control", device.control)
        assertEquals(AV_TRANSPORT, device.service)
        assertEquals("192.168.1.20", device.host)
        // No AVTransport: not a renderer.
        assertNull(parseDeviceDescription(RENDERER_DESCRIPTION.replace("AVTransport:1", "ContentDirectory:1"), RENDERER_LOCATION, "x"))
        // A control URL on another host is refused.
        assertNull(parseDeviceDescription(RENDERER_DESCRIPTION.replace("AVTransport/control", "http://192.168.1.21/c"), RENDERER_LOCATION, "x"))
        assertNull(parseDeviceDescription("<root><device>", RENDERER_LOCATION, "x"))
        // URLBase wins over the description address.
        val based = RENDERER_DESCRIPTION.replace("<device>", "<URLBase>http://192.168.1.20:8080/base/</URLBase><device>")
        assertEquals("http://192.168.1.20:8080/base/AVTransport/control", parseDeviceDescription(based, RENDERER_LOCATION, "x")!!.control)
    }

    @Test fun soapAndDidlAreEscaped() {
        val meta = didlMetadata("A&B <标题>", "http://h/v.mp4?a=1&b=2")
        assertTrue(meta.contains("<dc:title>A&amp;B &lt;标题&gt;</dc:title>"))
        assertTrue(meta.contains(">http://h/v.mp4?a=1&amp;b=2</res>"))
        val envelope = soapEnvelope(AV_TRANSPORT, "SetAVTransportURI", listOf("InstanceID" to "0", "CurrentURIMetaData" to meta))
        assertTrue(envelope.contains("<u:SetAVTransportURI xmlns:u=\"$AV_TRANSPORT\"><InstanceID>0</InstanceID>"))
        // Metadata is escaped again inside the envelope and decodes back to the DIDL text.
        assertEquals(meta, soapValues(envelope)["CurrentURIMetaData"])
    }

    @Test fun soapResponsesAndTimes() {
        val values = soapValues(RENDERER_POSITION)
        assertEquals("00:01:05.500", values["RelTime"])
        assertEquals(65_500L, parseDlnaTime(values["RelTime"]))
        assertEquals(600_000L, parseDlnaTime(values["TrackDuration"]))
        assertNull(parseDlnaTime("NOT_IMPLEMENTED"))
        assertNull(parseDlnaTime("0:61:00"))
        assertNull(parseDlnaTime(null))
        assertEquals("01:02:03", formatDlnaTime(3_723_999))
        assertEquals("00:00:00", formatDlnaTime(-5))
        assertEquals("Resource not found · 错误码 716", soapFault(RENDERER_FAULT))
        assertNull(soapFault(RENDERER_POSITION))
    }

    @Test fun readsContentLengthChunkedAndClosedBodies() {
        fun read(raw: String) = readHttpResponse(ByteArrayInputStream(raw.toByteArray()))
        assertEquals(LanResponse(200, "hello"), read("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello-extra"))
        assertEquals(LanResponse(200, "hello world"),
            read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6;x=y\r\n world\r\n0\r\n\r\n"))
        assertEquals(LanResponse(500, "中文"), read("HTTP/1.0 500 Error\r\n\r\n中文"))
        assertThrows(IOException::class.java) { read("HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\nshort") }
        assertThrows(IOException::class.java) { read("garbage\r\n\r\n") }
    }

    @Test fun controlSendsActionsAndReadsPosition() {
        val renderer = FakeRenderer()
        val device = parseDeviceDescription(RENDERER_DESCRIPTION, RENDERER_LOCATION, "uuid:tv")!!
        val control = DlnaControl(device, renderer)
        control.load("http://h/v.mp4", "标题")
        control.play()
        control.seek(65_000)
        assertEquals(DlnaPosition(65_500, 600_000), control.position())
        assertEquals("PLAYING", control.state())
        assertEquals(listOf("SetAVTransportURI", "Play", "Seek", "GetPositionInfo", "GetTransportInfo"), renderer.actions)
        assertTrue(renderer.bodies[2].contains("<Unit>REL_TIME</Unit><Target>00:01:05</Target>"))
        assertTrue(renderer.bodies[0].contains("<CurrentURI>http://h/v.mp4</CurrentURI>"))
        renderer.fail = true
        val error = assertThrows(IOException::class.java) { control.pause() }
        assertEquals("服务返回错误：Resource not found · 错误码 716", error.message)
    }

    @Test fun castSignatureMatchesUpstreamAppSign() {
        val params = mapOf<String, Any>("actionKey" to "appkey", "cid" to 2, "fourk" to 1, "is_proj" to 1,
            "mobi_app" to "android", "object_id" to 170001L, "platform" to "android", "playurl_type" to 1,
            "protocol" to 0, "qn" to 80)
        val args = castSignedArgs(params, 1_700_000_000)
        assertEquals("sign" to "04b5fd8dfb333142946054b64e65270d", args.last())
        assertEquals(args.dropLast(1).map { it.first }.sorted(), args.dropLast(1).map { it.first })
    }

    @Test fun castStreamUsesTvPlayurlThenWebFallback() {
        val urls = mutableListOf<String>()
        val tv = Bili { url ->
            urls += url
            (if ("/nav" in url) CAST_NAV else if ("/x/tv/playurl" in url) CAST_TV_PLAY else """{"code":-404}""").toByteArray()
        }
        val stream = tv.castStream(CastTarget(false, 170001, 2, "t"), 80, 1_700_000_000)
        assertEquals(CastStream("http://upos-sz-mirrorcos.bilivideo.com/v.mp4?e=1", 80, false), stream)
        assertTrue(urls.single().contains("object_id=170001"))
        assertTrue(urls.single().endsWith("&sign=04b5fd8dfb333142946054b64e65270d"))

        val web = Bili { url ->
            (if ("/nav" in url) CAST_NAV else if ("/x/player/wbi/playurl" in url) CAST_WEB_PLAY else """{"code":-404,"message":"x"}""").toByteArray()
        }
        assertEquals(CastStream("https://cn.bilivideo.com/web.mp4", 32, true), web.castStream(CastTarget(false, 1, 2, "t"), 80))
        // Episodes have no web fallback; the TV error is shown.
        assertThrows(IOException::class.java) { web.castStream(CastTarget(true, 1, 2, "t"), 80) }
        val restricted = JSONObject("""{"is_preview":1,"durl":[{"url":"https://a/v.mp4"}]}""")
        assertThrows(IOException::class.java) { parseCastStream(restricted, false) }
        assertThrows(IOException::class.java) { parseCastStream(JSONObject("""{"durl":[]}"""), false) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class WebDavBackupTest {
    private val app get() = RuntimeEnvironment.getApplication() as PiliApp

    @Test fun addressAndPathRules() {
        assertThrows(IOException::class.java) { webDavRoot("http://dav.example.com/") }
        assertThrows(IOException::class.java) { webDavRoot("https://u:p@dav.example.com/") }
        assertThrows(IOException::class.java) { webDavRoot("not a url") }
        assertThrows(IOException::class.java) { webDavFolders("/a/../b") }
        assertEquals(listOf("a", "b"), webDavFolders(" /a//b/ "))
        assertEquals("piliplus_native_phone.json", backupFileName(false))
        assertEquals("piliplus_native_pad.json", backupFileName(true))
    }

    @Test fun clientCreatesFoldersUploadsAndReadsBack() {
        val dav = FakeDav()
        val client = WebDavClient(goodConfig, OkHttpClient.Builder().addInterceptor(dav).build())
        val name = backupFileName(false)
        assertNull(client.stat(name))
        client.prepare()
        assertTrue(dav.folders.containsAll(listOf("/dav/%E5%A4%87%E4%BB%BD/", "/dav/%E5%A4%87%E4%BB%BD/PiliPlus/")))
        client.prepare() // existing folders answer 405 and are fine
        client.upload(name, "{}".toByteArray())
        assertEquals("{}", String(client.download(name)))
        val stat = client.stat(name)!!
        assertEquals(2L, stat.size)
        assertEquals(1796112000000L, stat.modified)
        assertEquals("https://dav.example.com/dav/%E5%A4%87%E4%BB%BD/PiliPlus/piliplus_native_phone.json", client.describe(name))
        assertTrue(dav.calls.all { it.url.host == "dav.example.com" })
        // A wrong password is reported without the password itself.
        val wrong = WebDavClient(goodConfig.copy(password = "nope"), OkHttpClient.Builder().addInterceptor(dav).build())
        val error = assertThrows(IOException::class.java) { wrong.download(name) }
        assertEquals("服务拒绝登录（401），请检查用户名和密码", error.message)
        assertFalse(webDavMessage(error).contains("nope"))
        assertEquals("服务上没有找到备份文件", assertThrows(IOException::class.java) { client.download("other.json") }.message)
    }

    @Test fun propfindParsingDropsEntriesWithoutHref() {
        val files = parsePropfind("""<D:multistatus xmlns:D="DAV:"><D:response><D:href>/a.json</D:href><D:propstat><D:prop>
            <D:getcontentlength>12</D:getcontentlength><D:getlastmodified>bad date</D:getlastmodified></D:prop></D:propstat></D:response>
            <D:response><D:propstat/></D:response></D:multistatus>""")
        assertEquals(listOf(DavFile("/a.json", null, 12)), files)
        assertTrue(parsePropfind("not xml").isEmpty())
    }

    @Test fun backupRoundTripDropsSensitiveAndBadData() {
        val backup = Backup(5, "phone",
            mapOf("settings" to mapOf("theme" to 2, "dm" to false, "speed" to 1.5f, "big" to 7L, "name" to "x",
                "tags" to setOf("a"), "access_key" to "secret", "SESSDATA" to "s"), "unknown" to mapOf("k" to 1)),
            mapOf(Shelf.HISTORY to listOf(BackupItem(Entry("BV17x411w7KC", "标题", by = "作者"), 9000)),
                Shelf.LOCAL to listOf(BackupItem(Entry("content://x", "本地"), 1))))
        val text = encodeBackup(backup)
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("SESSDATA"))
        assertFalse(text.contains("content://x"))
        val decoded = decodeBackup(text)
        assertEquals(mapOf("theme" to 2, "dm" to false, "speed" to 1.5f, "big" to 7L, "name" to "x", "tags" to setOf("a")),
            decoded.prefs["settings"])
        assertEquals(setOf("settings"), decoded.prefs.keys)
        assertEquals(listOf(Shelf.HISTORY), decoded.library.keys.toList())
        assertEquals(9000L, decoded.library[Shelf.HISTORY]!!.single().progress)

        val tampered = JSONObject(text)
        tampered.getJSONObject("library").put("FAVORITE", org.json.JSONArray("""[{"title":"无编号"},{"id":"BV1"},{"id":"BV1"}]"""))
        tampered.getJSONObject("prefs").getJSONObject("settings").put("csrf", JSONObject("""{"t":"s","v":"x"}"""))
            .put("broken", JSONObject("""{"t":"b","v":"yes"}"""))
        val again = decodeBackup(tampered.toString())
        assertEquals(listOf("BV1"), again.library[Shelf.FAVORITE]!!.map { it.entry.id })
        assertFalse(again.prefs["settings"]!!.containsKey("csrf"))
        assertFalse(again.prefs["settings"]!!.containsKey("broken"))
        assertThrows(IOException::class.java) { decodeBackup("""{"format":"other"}""") }
        assertThrows(IOException::class.java) { decodeBackup("not json") }
        assertThrows(IOException::class.java) { decodeBackup("""{"format":"$BACKUP_FORMAT","version":2}""") }
        assertTrue(backupSummary(decoded).contains("观看记录 1 条"))
    }

    @Test fun collectAndApplyReplaceOnlyBackedUpData() {
        val app = app
        app.prefs.edit().putInt("theme", 2).putBoolean("dm", false).commit()
        app.webDavStore.save(goodConfig)
        val sponsorId = app.sponsorUserId()
        app.sponsorBlock.setEnabled(true)
        app.library.put(Shelf.HISTORY, Entry("BV1older", "旧"), 10)
        app.library.put(Shelf.HISTORY, Entry("BV1newer", "新"), 20)
        app.library.put(Shelf.LOCAL, Entry("content://video", "本地视频"))
        val backup = decodeBackup(encodeBackup(app.collectBackup(now = 1)))
        assertEquals(2, backup.prefs["settings"]!!["theme"])
        assertFalse(encodeBackup(backup).contains("secret-pass"))
        assertFalse(encodeBackup(backup).contains(sponsorId))
        assertEquals(true, backup.prefs["sponsor_block"]!!["enabled"])
        assertNull(backup.library[Shelf.LOCAL])

        app.prefs.edit().putInt("theme", 0).putBoolean("extra", true).commit()
        app.library.remove(Shelf.HISTORY)
        app.library.put(Shelf.HISTORY, Entry("BV1other", "另一个"))
        app.applyBackup(backup)

        assertEquals(2, app.prefs.getInt("theme", 0))
        assertFalse(app.prefs.getBoolean("dm", true))
        assertFalse(app.prefs.contains("extra"))
        assertEquals(listOf("BV1newer", "BV1older"), app.library.list(Shelf.HISTORY).map { it.id })
        assertEquals(20L, app.library.progress(Shelf.HISTORY, "BV1newer"))
        assertEquals(listOf("content://video"), app.library.list(Shelf.LOCAL).map { it.id })
        assertEquals(goodConfig, app.webDavStore.load())
        // The submitter id is neither sent nor replaced by a restore.
        assertEquals(sponsorId, app.sponsorUserId())
        assertEquals("secret-pass", app.getSharedPreferences("webdav", Context.MODE_PRIVATE).getString("password", null))
    }
}

class DlnaTestApp : TestApp() {
    override val api = Bili { url ->
        (if ("/nav" in url) CAST_NAV else if ("/x/tv/playurl" in url) CAST_TV_PLAY else """{"code":-352}""").toByteArray()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DlnaTestApp::class)
class WebDavDlnaEntryTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as PiliApp

    private fun show(page: @Composable () -> Unit) {
        val application = app
        rule.setContent { CompositionLocalProvider(LocalApp provides application) { MaterialTheme { page() } } }
    }

    private fun see(text: String) {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $text " + rule.onRoot().printToString(), e) }
    }

    private fun dialogButton(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()))
    private fun click(text: String) = rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)

    @Test fun backupOnlyAfterConfirmationThenRestoreShowsWhatIsReplaced() {
        val dav = FakeDav()
        val http = OkHttpClient.Builder().addInterceptor(dav).build()
        app.webDavStore.save(goodConfig)
        app.library.put(Shelf.FAVORITE, Entry("BV17x411w7KC", "收藏的视频"))
        show { WebDavScreen({}, { WebDavClient(it, http) }) }
        see("不包含登录账号与 Cookie")
        // Nothing is sent when the page opens.
        assertTrue(dav.calls.isEmpty())
        click("备份设置")
        see("备份到 WebDAV？")
        assertTrue(dav.calls.none { it.method == "PUT" || it.method == "MKCOL" })
        dialogButton("取消").performClick()
        rule.waitForIdle()
        assertTrue(dav.calls.none { it.method == "PUT" })

        click("备份设置")
        see("备份到 WebDAV？")
        dialogButton("备份").performClick()
        see("备份成功")
        assertEquals(1, dav.calls.count { it.method == "PUT" })
        val uploaded = String(dav.files.values.single())
        assertFalse(uploaded.contains("secret-pass"))
        assertTrue(uploaded.contains("收藏的视频"))

        app.library.remove(Shelf.FAVORITE)
        click("恢复设置")
        see("从 WebDAV 恢复？")
        see("我的收藏 1 条")
        assertTrue(app.library.list(Shelf.FAVORITE).isEmpty())
        dialogButton("恢复").performClick()
        see("恢复成功")
        assertEquals(listOf("BV17x411w7KC"), app.library.list(Shelf.FAVORITE).map { it.id })
    }

    @Test fun restoreErrorIsShownInPlace() {
        val http = OkHttpClient.Builder().addInterceptor(FakeDav()).build()
        app.webDavStore.save(goodConfig)
        show { WebDavScreen({}, { WebDavClient(it, http) }) }
        click("恢复设置")
        see("服务上没有找到备份文件")
    }

    @Test fun castToDiscoveredRendererAndControlIt() {
        val renderer = FakeRenderer()
        val ssdp = FakeSsdp()
        var paused = 0
        show { DlnaPanel(CastTarget(false, 170001, 2, "测试投稿"), onCast = { paused++ }, channel = { ssdp }, http = renderer) }
        see("客厅电视")
        see("一般无需来源请求头")
        // The public-address and spoofed replies never became devices.
        rule.onAllNodesWithText("客厅电视").assertCountEquals(1)
        assertTrue(renderer.actions.isEmpty())
        click("客厅电视")
        see("正在投屏到 客厅电视")
        assertEquals(listOf("SetAVTransportURI", "Play"), renderer.actions.take(2))
        assertTrue(renderer.bodies.first().contains("http://upos-sz-mirrorcos.bilivideo.com/v.mp4?e=1"))
        assertEquals(1, paused)
        see("01:05 / 10:00")
        click("暂停")
        rule.waitUntil(UI_WAIT) { "Pause" in renderer.actions }
        click("断开")
        rule.waitUntil(UI_WAIT) { "Stop" in renderer.actions }
        see("已断开 客厅电视")
    }
}
