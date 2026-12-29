package com.example.piliplus.nativeapp

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest

// DLNA casting (upstream lib/pages/dlna, which uses the dlna_dart package): SSDP discovery,
// UPnP device description and AVTransport SOAP control. Everything here talks only to private
// IPv4 addresses on the local network, over plain sockets: the app forbids cleartext traffic for
// OkHttp and HttpURLConnection, and renderers only speak http.

internal const val SSDP_HOST = "239.255.255.250"
internal const val SSDP_PORT = 1900
internal const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
internal const val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
private const val MAX_LAN_BODY = 256 * 1024
private const val MAX_LAN_HEADER = 16 * 1024

// ---- what to cast ----

/** The video to cast. [objectId] is the aid for ugc videos and the episode id for pgc. */
data class CastTarget(val pgc: Boolean, val objectId: Long, val cid: Long, val title: String) {
    val route get() = "dlna:${if (pgc) "pgc" else "ugc"}:$objectId:$cid:$title"

    companion object {
        fun ugc(bvid: String, cid: Long, title: String): CastTarget? =
            bvToAv(bvid)?.takeIf { cid > 0 }?.let { CastTarget(false, it, cid, title) }

        fun pgc(episode: Long, cid: Long, title: String): CastTarget? =
            if (episode > 0 && cid > 0) CastTarget(true, episode, cid, title) else null

        /** Parses `dlna:ugc:<aid>:<cid>:<title>` or `dlna:pgc:<ep>:<cid>:<title>`. */
        fun parse(route: String): CastTarget? {
            if (!route.startsWith("dlna:")) return null
            val parts = route.removePrefix("dlna:").split(':', limit = 4)
            if (parts.size < 3) return null
            val objectId = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val cid = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val title = parts.getOrElse(3) { "" }
            return when (parts[0]) {
                "ugc" -> CastTarget(false, objectId, cid, title)
                "pgc" -> CastTarget(true, objectId, cid, title)
                else -> null
            }
        }
    }
}

// Ported from upstream lib/utils/id_utils.dart (bv2av).
private const val BV_TABLE = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
private const val BV_XOR = 23442827791579L
private const val BV_MASK = 2251799813685247L

internal fun bvToAv(bvid: String): Long? {
    if (videoId(bvid) != bvid || !bvid.startsWith("BV1")) return null
    val chars = bvid.substring(3).toCharArray()
    chars[0] = chars[6].also { chars[6] = chars[0] }
    chars[1] = chars[4].also { chars[4] = chars[1] }
    var value = 0L
    for (c in chars) {
        val index = BV_TABLE.indexOf(c)
        if (index < 0) return null
        value = value * 58 + index
    }
    return ((value and BV_MASK) xor BV_XOR).takeIf { it > 0 }
}

/** [mayNeedReferer] is true when the address came from the web player, whose CDN often wants a Referer. */
data class CastStream(val url: String, val quality: Int, val mayNeedReferer: Boolean)

private const val TV_PLAY_URL = "/x/tv/playurl"
private const val CAST_APP_KEY = "dfca71928277209b"
private const val CAST_APP_SEC = "b5475a8825547a4fc26c7d518eaaa02e"

private fun castEncode(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

/** App signing as upstream AppSign.appSign: sorted query plus appsec, md5, appended as `sign`. */
internal fun castSignedArgs(params: Map<String, Any>, seconds: Long): List<Pair<String, Any>> {
    val sorted = (params + mapOf("appkey" to CAST_APP_KEY, "ts" to seconds.toString())).toSortedMap()
    val text = sorted.entries.joinToString("&") { castEncode(it.key) + "=" + castEncode(it.value.toString()) }
    val digest = MessageDigest.getInstance("MD5").digest((text + CAST_APP_SEC).toByteArray(Charsets.UTF_8))
    return sorted.map { it.key to it.value } + ("sign" to digest.joinToString("") { "%02x".format(it) })
}

internal fun JSONObject.requireCastAllowed() {
    requirePlayable()
    for (node in listOf(this, obj("rights"), obj("user_status"))) {
        if (node.has("allow_cast") && node.opt("allow_cast") !in listOf(1, 1L, true, "1"))
            throw IOException("服务未授权投屏")
    }
}

/** First usable address of the first segment, as upstream onCast (durl.first, url then backup_url). */
internal fun parseCastStream(data: JSONObject, mayNeedReferer: Boolean): CastStream {
    data.requireCastAllowed()
    val first = data.list("durl").firstOrNull() ?: throw IOException("服务不支持投屏该视频")
    first.requireCastAllowed()
    val backups = first.optJSONArray("backup_url")
    val candidates = listOf(first.str("url")) +
        (0 until (backups?.length() ?: 0)).map { backups!!.optString(it) }
    // A rejected URL is a trust failure, not a missing media response. Never echo the URL.
    val urls = candidates.map { it.trim() }.filter { it.isNotEmpty() }
    if (urls.isEmpty()) throw IOException("服务不支持投屏该视频")
    val url = urls.firstOrNull(::castableUrl) ?: throw AccountFailure("服务提供的投屏地址不受信任")
    return CastStream(url, data.optInt("quality"), mayNeedReferer)
}

internal fun castableUrl(value: String): Boolean {
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    return uri.rawUserInfo == null && uri.port == -1 &&
        credentialFreeMediaUrl(if (uri.scheme == "http") "https" + value.substring(4) else value)
}

/**
 * The address handed to the TV. Upstream asks the TV playurl (`is_proj=1`), whose CDN addresses are
 * meant for projection and usually play without a Referer. Only if this endpoint is absent for a UGC video, fall
 * back to the web player's single-file address, which may need a Referer the TV will not send.
 */
internal fun Bili.castStream(target: CastTarget, quality: Int, seconds: Long = System.currentTimeMillis() / 1000): CastStream {
    val params = mapOf<String, Any>("actionKey" to "appkey", "cid" to target.cid, "fourk" to 1, "is_proj" to 1,
        "mobi_app" to "android", "object_id" to target.objectId, "platform" to "android",
        "playurl_type" to if (target.pgc) 2 else 1, "protocol" to 0, "qn" to quality)
    val response = try {
        api(TV_PLAY_URL, *castSignedArgs(params, seconds).toTypedArray())
    } catch (e: IOException) {
        // Only the absence of the TV endpoint permits public UGC fallback. Do not retry
        // access denials, DRM, geoblocks, anti-abuse responses or ambiguous failures.
        if (target.pgc || e.message?.startsWith("接口 -404 ·") != true) throw e
        val root = api("/x/player/wbi/playurl", "avid" to target.objectId, "cid" to target.cid, "qn" to quality,
            "fnval" to 1, "fnver" to 0, "platform" to "html5")
        root.requireCastAllowed()
        return parseCastStream(root.obj("data"), true)
    }
    response.requireCastAllowed()
    return parseCastStream(response.obj("data"), false)
}

// ---- local network addresses ----

internal data class LanUrl(val host: String, val port: Int, val path: String)

/** Private (RFC 1918) or link-local IPv4 literal. Host names are refused so nothing resolves via DNS. */
internal fun privateIpv4(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    val n = parts.map { part -> part.toIntOrNull()?.takeIf { it in 0..255 && part == it.toString() } ?: return false }
    return n[0] == 10 || (n[0] == 172 && n[1] in 16..31) || (n[0] == 192 && n[1] == 168) ||
        (n[0] == 169 && n[1] == 254)
}

internal fun lanUrl(value: String): LanUrl? {
    val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() != "http" || uri.rawUserInfo != null) return null
    val host = uri.host ?: return null
    if (!privateIpv4(host)) return null
    val port = if (uri.port == -1) 80 else uri.port
    if (port !in 1..65535) return null
    val path = (uri.rawPath?.ifEmpty { null } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
    return LanUrl(host, port, path)
}

/** Resolves [reference] against [base] and keeps it only on the same LAN host as [location]. */
internal fun resolveOnDevice(location: String, base: String, reference: String): String? {
    val device = lanUrl(location) ?: return null
    // Legacy Lebo renderers return a colon in the first relative path component.
    val path = reference.trim().let { if (it.startsWith("_urn:schemas-upnp-org:service:")) "./$it" else it }
    val resolved = runCatching { URI(base.ifBlank { location }.trim()).resolve(path).toString() }.getOrNull()
        ?: return null
    val target = lanUrl(resolved) ?: return null
    return resolved.takeIf { target.host == device.host }
}

// ---- SSDP ----

internal fun ssdpSearch(target: String, mx: Int = 3): String =
    "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_HOST:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\nMX: $mx\r\n" +
        "ST: $target\r\nUSER-AGENT: Android UPnP/1.1 PiliPlus/1.0\r\n\r\n"

data class SsdpReply(val location: String, val usn: String, val st: String)

internal fun parseSsdpReply(text: String): SsdpReply? {
    val lines = text.split("\r\n", "\n")
    val status = lines.firstOrNull()?.trim() ?: return null
    if (!status.startsWith("HTTP/1.1 200") && !status.startsWith("HTTP/1.0 200")) return null
    val headers = lines.drop(1).mapNotNull { line ->
        val colon = line.indexOf(':')
        if (colon <= 0) null else line.substring(0, colon).trim().uppercase() to line.substring(colon + 1).trim()
    }.toMap()
    val location = headers["LOCATION"]?.takeIf { lanUrl(it) != null } ?: return null
    val usn = headers["USN"].orEmpty().substringBefore("::").ifBlank { location }
    return SsdpReply(location, usn, headers["ST"].orEmpty())
}

internal interface SsdpChannel : Closeable {
    fun send(message: String)
    /** One datagram as text and the sender's address, or null after [timeoutMs] without one. */
    fun receive(timeoutMs: Int): Pair<String, String>?
}

/** UDP M-SEARCH. Replies come back unicast; the multicast lock only helps on drivers that filter them. */
internal class UdpSsdpChannel(context: Context?) : SsdpChannel {
    private val socket = DatagramSocket()
    private val lock = runCatching {
        (context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createMulticastLock("piliplus-dlna")?.apply {
                setReferenceCounted(false)
                acquire()
            }
    }.getOrNull()

    override fun send(message: String) {
        val bytes = message.toByteArray(Charsets.UTF_8)
        socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(SSDP_HOST), SSDP_PORT))
    }

    override fun receive(timeoutMs: Int): Pair<String, String>? {
        socket.soTimeout = timeoutMs
        val buffer = ByteArray(4096)
        val packet = DatagramPacket(buffer, buffer.size)
        return try {
            socket.receive(packet)
            String(packet.data, 0, packet.length, Charsets.UTF_8) to (packet.address?.hostAddress ?: "")
        } catch (_: SocketTimeoutException) { null }
    }

    override fun close() {
        socket.close()
        runCatching { if (lock?.isHeld == true) lock.release() }
    }
}

// ---- device description ----

data class DlnaDevice(val id: String, val name: String, val model: String, val location: String,
                      val control: String, val service: String) {
    val host get() = lanUrl(location)?.host.orEmpty()
}

/** Finds the AVTransport control URL in a UPnP device description. Null when the device can't play. */
internal fun parseDeviceDescription(xml: String, location: String, id: String): DlnaDevice? {
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setInput(StringReader(xml))
    var name = ""
    var model = ""
    var base = ""
    var inService = false
    var serviceType: String? = null
    var control: String? = null
    var found: Pair<String, String>? = null
    val text = StringBuilder()
    try {
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    text.setLength(0)
                    if (parser.name == "service") {
                        inService = true
                        serviceType = null
                        control = null
                    }
                }
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.END_TAG -> {
                    val value = text.toString().trim()
                    when (parser.name) {
                        "friendlyName" -> if (name.isEmpty()) name = value
                        "modelName" -> if (model.isEmpty()) model = value
                        "URLBase" -> base = value
                        "serviceType" -> if (inService) serviceType = value
                        "controlURL" -> if (inService) control = value
                        "service" -> {
                            val type = serviceType
                            val url = control
                            if (found == null && type != null && url != null &&
                                type.startsWith("urn:schemas-upnp-org:service:AVTransport:")) found = type to url
                            inService = false
                        }
                    }
                    text.setLength(0)
                }
                XmlPullParser.END_DOCUMENT -> break
            }
        }
    } catch (_: Exception) {
        return null
    }
    val (service, reference) = found ?: return null
    val controlUrl = resolveOnDevice(location, base, reference) ?: return null
    return DlnaDevice(id, name.ifBlank { lanUrl(location)?.host ?: "未命名设备" }.take(80), model.take(80),
        location, controlUrl, service)
}

// ---- SOAP ----

internal fun xmlEscape(value: String) = buildString {
    for (c in value) append(when (c) {
        '&' -> "&amp;"; '<' -> "&lt;"; '>' -> "&gt;"; '"' -> "&quot;"; '\'' -> "&apos;"
        else -> c.toString()
    })
}

internal fun soapEnvelope(service: String, action: String, args: List<Pair<String, String>>): String =
    "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
        "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
        "<u:$action xmlns:u=\"${xmlEscape(service)}\">" +
        args.joinToString("") { (name, value) -> "<$name>${xmlEscape(value)}</$name>" } +
        "</u:$action></s:Body></s:Envelope>"

internal fun didlMetadata(title: String, url: String): String =
    "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
        "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
        "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${xmlEscape(title.ifBlank { "视频" })}</dc:title>" +
        "<upnp:class>object.item.videoItem</upnp:class>" +
        "<res protocolInfo=\"http-get:*:video/*:*\">${xmlEscape(url)}</res></item></DIDL-Lite>"

/** Leaf element values of a SOAP response by local name (first one wins). */
internal fun soapValues(xml: String): Map<String, String> {
    val values = LinkedHashMap<String, String>()
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setInput(StringReader(xml))
    val text = StringBuilder()
    var leaf = false
    runCatching {
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> { text.setLength(0); leaf = true }
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.END_TAG -> {
                    if (leaf) values.putIfAbsent(parser.name, text.toString().trim())
                    leaf = false
                    text.setLength(0)
                }
                XmlPullParser.END_DOCUMENT -> break
            }
        }
    }
    return values
}

internal fun soapFault(xml: String): String? {
    val values = soapValues(xml)
    val description = values["errorDescription"].orEmpty()
    val code = values["errorCode"].orEmpty()
    if (description.isEmpty() && code.isEmpty() && "Fault" !in xml) return null
    return listOf(description, code.takeIf { it.isNotEmpty() }?.let { "错误码 $it" }.orEmpty())
        .filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "设备拒绝了请求" }
}

/** `H+:MM:SS[.fraction]` to milliseconds; null for `NOT_IMPLEMENTED` or garbage. */
internal fun parseDlnaTime(value: String?): Long? {
    val match = Regex("""(\d+):(\d{1,2}):(\d{1,2})(?:\.(\d+))?""").matchEntire(value?.trim() ?: return null) ?: return null
    val (h, m, s, fraction) = match.destructured
    if (m.toInt() > 59 || s.toInt() > 59) return null
    val millis = fraction.take(3).padEnd(3, '0').ifEmpty { "0" }.toLong()
    return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + millis
}

internal fun formatDlnaTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000)
    return "%02d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
}

// ---- HTTP over a plain socket ----

data class LanResponse(val code: Int, val body: String)

fun interface LanHttp {
    fun exchange(method: String, url: String, headers: Map<String, String>, body: String?): LanResponse
}

/** Reads one HTTP/1.x response: Content-Length, chunked, or until the peer closes. */
internal fun readHttpResponse(input: InputStream): LanResponse {
    val head = ByteArrayOutputStream()
    var matched = 0
    while (matched < 4) {
        val b = input.read()
        if (b < 0) throw IOException("服务连接意外中断")
        head.write(b)
        if (head.size() > MAX_LAN_HEADER) throw IOException("服务响应头过大")
        matched = when {
            (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
            (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
            b == '\r'.code -> 1
            else -> 0
        }
    }
    val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n")
    val code = lines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("服务响应格式无法识别")
    val headers = lines.drop(1).mapNotNull { line ->
        val colon = line.indexOf(':')
        if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
    }.toMap()
    val body = ByteArrayOutputStream()
    fun copy(count: Int) {
        if (body.size() + count > MAX_LAN_BODY) throw IOException("服务响应过大")
        val buffer = ByteArray(4096)
        var left = count
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, left))
            if (read < 0) throw IOException("服务连接意外中断")
            body.write(buffer, 0, read)
            left -= read
        }
    }
    val length = headers["content-length"]?.toIntOrNull()
    when {
        headers["transfer-encoding"]?.contains("chunked", true) == true -> while (true) {
            val sizeLine = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) throw IOException("服务连接意外中断")
                if (b == '\n'.code) break
                if (b != '\r'.code) sizeLine.append(b.toChar())
                if (sizeLine.length > 64) throw IOException("服务响应格式无法识别")
            }
            val size = sizeLine.toString().substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("服务响应格式无法识别")
            if (size == 0) break
            copy(size)
            input.read(); input.read()
        }
        length != null -> copy(length)
        else -> {
            val buffer = ByteArray(4096)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (body.size() + read > MAX_LAN_BODY) throw IOException("服务响应过大")
                body.write(buffer, 0, read)
            }
        }
    }
    return LanResponse(code, body.toString(Charsets.UTF_8.name()))
}

internal object SocketHttp : LanHttp {
    override fun exchange(method: String, url: String, headers: Map<String, String>, body: String?): LanResponse {
        val target = lanUrl(url) ?: throw IOException("服务地址不在局域网内")
        val bytes = body?.toByteArray(Charsets.UTF_8)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName(target.host), target.port), 4000)
            socket.soTimeout = 6000
            val head = buildString {
                append("$method ${target.path} HTTP/1.1\r\n")
                append("Host: ${target.host}:${target.port}\r\n")
                append("Connection: close\r\n")
                append("User-Agent: Android UPnP/1.1 PiliPlus/1.0\r\n")
                for ((name, value) in headers) {
                    require('\r' !in value && '\n' !in value)
                    append("$name: $value\r\n")
                }
                if (bytes != null) append("Content-Length: ${bytes.size}\r\n")
                append("\r\n")
            }
            val out = socket.getOutputStream()
            out.write(head.toByteArray(Charsets.UTF_8))
            if (bytes != null) out.write(bytes)
            out.flush()
            return readHttpResponse(socket.getInputStream().buffered())
        }
    }
}

// ---- discovery and control ----

internal fun describeDevice(http: LanHttp, reply: SsdpReply): DlnaDevice? {
    val response = http.exchange("GET", reply.location, emptyMap(), null)
    if (response.code !in 200..299) return null
    return parseDeviceDescription(response.body, reply.location, reply.usn)
}

/**
 * Sends M-SEARCH a few times and emits each renderer that answers within [windowMs]. A reply is
 * kept only when its LOCATION is a private address and the same host that sent the datagram.
 */
internal fun rendererFlow(open: () -> SsdpChannel, http: LanHttp, windowMs: Long = 12_000): Flow<DlnaDevice> = channelFlow {
    withContext(Dispatchers.IO) {
        open().use { channel ->
            val seen = HashSet<String>()
            val end = System.currentTimeMillis() + windowMs
            var nextSend = 0L
            var sends = 0
            while (isActive && System.currentTimeMillis() < end) {
                if (sends < 3 && System.currentTimeMillis() >= nextSend) {
                    runCatching {
                        channel.send(ssdpSearch(AV_TRANSPORT))
                        channel.send(ssdpSearch(MEDIA_RENDERER))
                    }
                    sends++
                    nextSend = System.currentTimeMillis() + 1500
                }
                val (text, from) = channel.receive(400) ?: continue
                val reply = parseSsdpReply(text) ?: continue
                if (lanUrl(reply.location)?.host != from || !seen.add(reply.location)) continue
                launch {
                    runCatching { describeDevice(http, reply) }.getOrNull()?.let { this@channelFlow.send(it) }
                }
            }
        }
    }
}

data class DlnaPosition(val position: Long, val duration: Long)

/** UPnP AVTransport actions on one renderer (InstanceID 0). Run on an IO thread. */
internal class DlnaControl(private val device: DlnaDevice, private val http: LanHttp = SocketHttp) {
    private fun call(action: String, vararg args: Pair<String, String>): Map<String, String> {
        val response = http.exchange("POST", device.control, mapOf(
            "Content-Type" to "text/xml; charset=\"utf-8\"",
            "SOAPACTION" to "\"${device.service}#$action\""),
            soapEnvelope(device.service, action, listOf("InstanceID" to "0") + args))
        if (response.code !in 200..299)
            throw IOException("服务返回错误：" + (soapFault(response.body) ?: "HTTP ${response.code}"))
        return soapValues(response.body)
    }

    fun load(url: String, title: String) {
        call("SetAVTransportURI", "CurrentURI" to url, "CurrentURIMetaData" to didlMetadata(title, url))
    }
    fun play() { call("Play", "Speed" to "1") }
    fun pause() { call("Pause") }
    fun stop() { call("Stop") }
    fun seek(ms: Long) { call("Seek", "Unit" to "REL_TIME", "Target" to formatDlnaTime(ms)) }
    fun position(): DlnaPosition {
        val values = call("GetPositionInfo")
        return DlnaPosition(parseDlnaTime(values["RelTime"]) ?: 0L, parseDlnaTime(values["TrackDuration"]) ?: 0L)
    }
    /** PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING or NO_MEDIA_PRESENT. */
    fun state(): String = call("GetTransportInfo")["CurrentTransportState"].orEmpty()
}
