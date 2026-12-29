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
internal data class OfflineSource(val url: HttpUrl, val size: Long, val audio: Boolean = false,
    val duration: Long = 0, val mime: String? = null,
    val audioId: Int = 0, val width: Int = 0, val height: Int = 0)

// A successful playback request alone is never permission to save the media.
internal fun JSONObject.clearForOffline(): Boolean = clearForOffline(false)

internal fun JSONObject.clearForOffline(course: Boolean): Boolean {
    if (!course && listOf("is_course", "is_pugv").any {
            has(it) && opt(it) !in listOf(0, false, "0", "false")
        }) return false
    if (!canWatch() || has("can_watch") && opt("can_watch") !in listOf(1, true)) return false
    if (listOf("rights", "user_status").any { has(it) && !isNull(it) &&
            optJSONObject(it)?.clearForOffline(course) != true }) return false
    return listOf("drm_type", "drm_tech_type", "is_drm", "is_preview", "is_ugc_pay_preview",
        "pay", "ugc_pay", "is_upower_exclusive", "need_vip", "need_login", "is_pay", "only_vip",
        "no_download", "no_cache", "is_locked", "is_chargeable_season", "is_stein_gate",
        "bp", "movie", "pay_free_watch", "area_limit", "ugc_pay_preview", "is_paid",
        "is_vip", "need_pay", "forbid_download", "drm_tech", "is_trial", "trial", "is_hidden",
        "is_preview_only", "is_login_required", "is_area_limit", "vip_only", "is_vip_only", "ban_area_show",
        "is_payed", "is_paid_content", "is_chargeable", "is_drm_video", "is_encrypted_video").all {
        !has(it) || opt(it) in listOf(0, false, "0", "false")
    } && listOf("allow_download", "new_allow_download", "download", "allow_cache").all {
        !has(it) || opt(it) in listOf(1, true)
    } && listOf("drm", "drm_info", "drmInfo", "contentProtection", "content_protection",
        "ContentProtection", "pssh", "kid", "license_url", "widevine", "drmKey", "key_id", "encryption").none { has(it) } &&
        listOf("isDrm", "encrypted", "is_encrypted", "isEncrypted").all {
            !has(it) || opt(it) in listOf(0, false, "0", "false")
        }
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
        url.password.isNotEmpty() || !url.host.endsWith(".bilivideo.com") || size !in 1..MAX_TRACK_BYTES)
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
// Media and subtitle requests never carry account cookies or follow redirects.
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
    private val session: Session? = null,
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

    private val api = Bili { url ->
        checkNetwork()
        val builder = request(url)
        val target = builder.build().url
        // Send the current account only to the first-party metadata endpoints.
        if (session != null && target.isHttps && target.port == 443 && target.host == "api.bilibili.com" &&
            target.encodedPath in metadataPaths) builder.header("Cookie", session.cookie())
        execute(builder.build()).use {
            if (it.code != 200) throw OfflineError("服务返回 HTTP ${it.code}")
            val source = it.body?.source() ?: throw OfflineError("服务未返回信息")
            if (source.request(4_000_001)) throw OfflineError("服务返回信息过大")
            source.readByteArray()
        }
    }

    private fun checkSpace(remaining: Long) {
        if (free() - 32L * 1024 * 1024 < remaining)
            throw OfflineError("可用空间不足，清理后重试（需预留 32 MiB）")
    }

    private fun measured(source: OfflineSource): OfflineSource {
        if (source.size > 0) return source
        val request = request(source.url.toString()).header("Accept-Encoding", "identity").head().build()
        return execute(request).use {
            if (it.code != 200) throw OfflineError("服务返回 HTTP ${it.code}，无法确认媒体大小")
            val size = it.header("Content-Length")?.toLongOrNull() ?: 0L
            if (size !in 1..MAX_TRACK_BYTES) throw OfflineError("服务未提供可验证的媒体大小")
            source.copy(size = size)
        }
    }

    fun download(task: OfflineItem, dir: File, progress: (Long, Long) -> Unit): OfflineFiles {
        val plan = api.offlinePlan(task)
        val sources = plan.sources.map(::measured)
        val total = sources.sumOf { it.size }
        dir.resolve("total").writeText(total.toString())
        var completed = 0L
        for ((index, source) in sources.withIndex()) {
            val file = dir.resolve(if (source.audio) "audio.m4a" else mediaName(index))
            val validator = dir.resolve(if (source.audio) "audio.etag" else if (index == 0) "etag" else "etag-$index")
            fetch(source, file, validator) { bytes -> progress(completed + bytes, total) }
            completed += source.size
            progress(completed, total)
        }
        val chapters = task.options.chapters && task.episode == null
        val info = if (task.options.subtitles || chapters) api.offlineInfo(task) else JSONObject()
        val captions = if (task.options.subtitles) api.offlineCaptions(task, info) else ByteArray(0)
        val marks = if (!chapters) plan.marks else {
            if (info.list("view_points").any { !it.clearForOffline() })
                throw OfflineError("服务未授权缓存章节")
            parseViewPoints(info)
                .filter { it.from <= MAX_POSITION / 1000 && (plan.duration == 0L || it.from * 1000 < plan.duration) }
                .distinctBy { it.from }.take(128).map { OfflineMark(it.from * 1000, it.title.take(120)) }
        }
        val video = sources.firstOrNull { !it.audio }
        val metadata = OfflineMetadata(plan.duration, sources.firstOrNull { it.audio }?.audioId ?: 0,
            video?.width ?: 0, video?.height ?: 0, marks)
        val dm = if (task.options.danmaku) api.offlineDanmaku(task.cid, plan.duration) else ByteArray(0)
        for ((name, bytes) in listOf("captions.json" to captions, "danmaku.json" to dm)) {
            if (bytes.isEmpty()) continue
            checkNetwork()
            checkSpace(bytes.size.toLong())
            dir.resolve(name).outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
        }
        checkNetwork()
        return OfflineFiles(sources.filterNot { it.audio }.sumOf { it.size },
            sources.filter { it.audio }.sumOf { it.size }, captions.size.toLong(), dm.size.toLong(),
            if (sources.size > 1 && sources.none { it.audio }) sources.map { OfflineSegment(it.size, it.duration) }
            else emptyList(), metadata)
    }

    private fun fetch(source: OfflineSource, file: File, validator: File, progress: (Long) -> Unit) {
        val total = source.size
        // Signed queries may change on resume. Never reuse a validator across
        // different origins, paths or declared sizes, or persist the actual URI.
        val identity = "${source.url.host}${source.url.encodedPath}:$total".encodeUtf8().sha256().hex()
        val tag = validator.takeIf { it.isFile }?.readText()?.substringAfter("$identity ", "")
            ?.takeIf { STRONG_ETAG.matches(it) }
        // After pausing between tracks, reuse a verified complete track only if
        // the freshly authorized resource still has the same strong validator.
        if (tag != null && file.length() == total) {
            val probe = request(source.url.toString()).header("Accept-Encoding", "identity").head().build()
            execute(probe).use {
                if (it.code != 200) throw OfflineError("服务返回 HTTP ${it.code}，无法复核媒体")
                if (it.header("ETag") == tag && it.header("Content-Length")?.toLongOrNull() == total) {
                    verify(file, source)
                    return
                }
            }
        }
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
                    "${it.type}/${it.subtype}" } !in if (source.audio) listOf("audio/mp4", "video/mp4", "application/octet-stream")
                    else listOf("video/mp4", "application/octet-stream"))
                throw OfflineError("文件类型或长度不匹配")
            checkSpace(total - bytes)
            if (!append && validator.exists() && !validator.delete()) throw OfflineError("无法更新断点")
            java.io.FileOutputStream(file, append).use { output ->
                if (!append && etag != null) validator.writeText("$identity $etag")
                progress(bytes)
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
                        progress(bytes)
                    }
                }
                output.fd.sync()
            }
            if (bytes != total || file.length() != total) throw OfflineError("媒体不完整，请重试")
        }
        verify(file, source)
    }

    private fun verify(file: File, source: OfflineSource) {
        try {
            verifyOfflineMedia(file, source.audio, source.mime) { stopped }
        } catch (e: OfflineError) {
            if (!stopped && !file.delete()) throw OfflineError("无法清理无效媒体，请删除任务")
            throw e
        }
    }

    companion object {
        private val metadataPaths = OfflineKind.entries.flatMap { listOf(it.view, it.play) }.toSet() +
            setOf("/x/web-interface/wbi/view", "/x/player/wbi/playurl", "/x/player/wbi/v2")
        private val STRONG_ETAG = Regex("\"[a-zA-Z0-9._:-]{1,128}\"")
    }
}
