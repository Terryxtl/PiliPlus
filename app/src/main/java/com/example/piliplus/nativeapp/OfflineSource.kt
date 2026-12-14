package com.example.piliplus.nativeapp

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import okio.ByteString.Companion.encodeUtf8

internal class OfflineError(message: String) : IOException(message)
internal data class OfflineSource(val url: HttpUrl, val size: Long)

// A successful playback request alone is never permission to save the media.
private fun JSONObject.clearForOffline(): Boolean {
    try { requirePublic() } catch (_: IOException) { return false }
    return listOf("drm_type", "drm_tech_type", "is_drm", "is_preview", "is_ugc_pay_preview",
        "pay", "ugc_pay", "is_upower_exclusive", "need_vip", "need_login", "is_pay", "only_vip",
        "no_download", "no_cache", "is_locked", "is_chargeable_season", "is_stein_gate",
        "bp", "movie", "pay_free_watch", "area_limit", "ugc_pay_preview", "is_paid",
        "is_course", "is_vip", "need_pay", "forbid_download", "drm_tech", "is_pugv").all {
        !has(it) || opt(it) in listOf(0, false, "0", "false")
    } && listOf("allow_download", "download", "allow_cache").all {
        !has(it) || opt(it) in listOf(1, true)
    } && !has("drm") && !has("drm_info")
}

internal fun JSONObject.permitsOffline(): Boolean {
    val rights = obj("rights")
    return rights.opt("download") == 1 && rights.clearForOffline() && clearForOffline() &&
        optInt("state", 0) == 0 && str("redirect_url").isEmpty() &&
        list("pages").all { it.clearForOffline() }
}

internal fun JSONObject.offlineSource(qn: Int): OfflineSource {
    val segment = list("durl").singleOrNull()
    if (segment == null || !isNull("dash") || !clearForOffline() || !segment.clearForOffline() ||
        list("support_formats").any { it.optInt("quality") == qn && !it.clearForOffline() } ||
        optInt("quality") != qn || optJSONArray("durl")?.length() != 1)
        throw OfflineError("服务未提供所选画质的可缓存单文件，请检查授权或更换画质")
    val url = segment.str("url").toHttpUrlOrNull()
    val size = segment.optLong("size")
    if (url == null || !url.isHttps || url.port != 443 || url.username.isNotEmpty() ||
        url.password.isNotEmpty() || !url.host.endsWith(".bilivideo.com") || size <= 0)
        throw OfflineError("服务未提供可验证的缓存地址和大小")
    return OfflineSource(url, size)
}

internal fun ConnectivityManager.allowedNetwork(wifiOnly: Boolean): Network? {
    val network = activeNetwork ?: return null
    val caps = getNetworkCapabilities(network) ?: return null
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
    if (wifiOnly && (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))) return null
    return network
}

// Each attempt owns its client. Bind metadata, DNS and media to the same network.
// No account cookies, redirects, fallback CDN or saved playback URLs.
internal fun offlineClient(network: Network) = OkHttpClient.Builder()
    .socketFactory(network.socketFactory)
    .dns(object : Dns {
        override fun lookup(hostname: String) = network.getAllByName(hostname).toList()
    })
    .followRedirects(false).retryOnConnectionFailure(false)
    .readTimeout(18, TimeUnit.SECONDS).build()

internal class OfflineTransfer(
    private val client: OkHttpClient,
    private val free: () -> Long,
    private val allowed: () -> Boolean
) {
    @Volatile private var stopped = false
    @Volatile private var call: Call? = null

    // Synchronous calls leave OkHttp's dispatcher before the body is consumed.
    // Keep the actual call so a pause can interrupt a blocked read too.
    private fun execute(request: Request): Response {
        val next = client.newCall(request)
        call = next
        checkNetwork()
        return next.execute()
    }

    fun stop() {
        stopped = true
        call?.cancel()
    }

    private fun checkNetwork() {
        if (stopped || !allowed()) throw OfflineError("网络已切换，请重试")
    }

    private fun request(url: String) = Request.Builder().url(url)
        .header("Referer", REFERER).header("User-Agent", AGENT)

    private fun resolve(task: OfflineItem) = Bili { url ->
        checkNetwork()
        execute(request(url).build()).use {
            if (it.code != 200) throw OfflineError("服务返回 HTTP ${it.code}")
            it.body?.bytes() ?: throw OfflineError("服务未返回信息")
        }
    }.offlineSource(task)

    private fun checkSpace(remaining: Long) {
        if (free() - 32L * 1024 * 1024 < remaining)
            throw OfflineError("可用空间不足，清理后重试（需预留 32 MiB）")
    }

    fun download(task: OfflineItem, dir: File, progress: (Long, Long) -> Unit): Long {
        val source = resolve(task)
        val file = dir.resolve("media.mp4")
        val validator = dir.resolve("etag")
        val total = source.size
        // Signed queries may change on resume. Never reuse a validator across
        // different origins, paths or declared sizes, or persist the actual URI.
        val identity = "${source.url.host}${source.url.encodedPath}:$total".encodeUtf8().sha256().hex()
        val tag = validator.takeIf { it.isFile }?.readText()?.substringAfter("$identity ", "")
            ?.takeIf { STRONG_ETAG.matches(it) }
        val start = file.length().takeIf { it in 1 until total && tag != null } ?: 0L
        checkNetwork()
        checkSpace(total - start)
        val builder = request(source.url.toString()).header("Accept-Encoding", "identity")
        if (start > 0) builder.header("Range", "bytes=$start-").header("If-Range", tag!!)
        execute(builder.build()).use { response ->
            val body = response.body ?: throw OfflineError("服务未返回媒体")
            val etag = response.header("ETag")?.takeIf { STRONG_ETAG.matches(it) }
            val append = when (response.code) {
                200 -> false
                206 -> {
                    if (start == 0L || tag != etag ||
                        response.header("Content-Range") != "bytes $start-${total - 1}/$total") {
                        validator.delete()
                        throw OfflineError("断点信息不匹配，请从头重试")
                    }
                    true
                }
                else -> {
                    if (response.code == 416) validator.delete()
                    throw OfflineError("服务返回 HTTP ${response.code}，未完成缓存")
                }
            }
            var bytes = if (append) start else 0L
            if (body.contentLength() != total - bytes || body.contentType()?.let {
                    "${it.type}/${it.subtype}" } !in listOf("video/mp4", "application/octet-stream"))
                throw OfflineError("文件类型或长度不匹配")
            checkSpace(total - bytes)
            if (!append && validator.exists() && !validator.delete()) throw OfflineError("无法更新断点")
            java.io.FileOutputStream(file, append).use { output ->
                if (!append && etag != null) validator.writeText("$identity $etag")
                progress(bytes, total)
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var reported = bytes
                while (true) {
                    checkNetwork()
                    val count = input.read(buffer)
                    if (count == -1) break
                    if (count > total - bytes) throw OfflineError("文件超出预期大小")
                    if (bytes == reported) checkSpace(total - bytes)
                    output.write(buffer, 0, count)
                    bytes += count
                    if (bytes - reported >= 512 * 1024) {
                        reported = bytes
                        progress(bytes, total)
                    }
                }
                output.fd.sync()
            }
            if (bytes != total || file.length() != total) throw OfflineError("媒体不完整，请重试")
        }
        validator.delete()
        try {
            verifyOfflineVideo(file) { stopped }
        } catch (e: OfflineError) {
            if (!file.delete()) throw OfflineError("无法清理无效媒体，请删除任务")
            throw e
        }
        return total
    }

    companion object {
        private val STRONG_ETAG = Regex("\"[a-zA-Z0-9._:-]{1,128}\"")
    }
}
