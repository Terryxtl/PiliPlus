package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

// Never pass untrusted intent data straight to the internal navigation stack.
internal fun incomingRoute(raw: String): String? {
    if (raw.length !in 1..4096 || raw.any { it.isWhitespace() || it.isISOControl() }) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.rawAuthority != uri.host) return null
    val host = uri.host?.lowercase() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme == "https" || scheme == "http") {
        if (host == "b23.tv" || host == "bili2233.cn") {
            if (!uri.rawPath.orEmpty().matches(Regex("/[a-zA-Z0-9_-]{1,80}/?"))) return null
            return "short:https://$host" + uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
        }
        if (host !in setOf("bilibili.com", "www.bilibili.com", "m.bilibili.com", "space.bilibili.com",
                "t.bilibili.com", "live.bilibili.com", "music.bilibili.com")) return null
        if (host in setOf("www.bilibili.com", "m.bilibili.com", "bilibili.com")) {
            Regex("/cheese/play/(ss|ep)([0-9]+)/?").matchEntire(uri.rawPath.orEmpty())?.let {
                val id = it.groupValues[2].positiveId() ?: return null
                // Ordinary links follow webTarget's canonical host, scheme and seek handling.
                if (uri.parameter("offline") == "1")
                    return "course-cache:${it.groupValues[1]}$id"
            }
        }
        if (host in setOf("www.bilibili.com", "m.bilibili.com") && uri.rawPath == "/h5/comment/sub") {
            return commentDestination(uri.parameter("pageType"), uri.parameter("oid"), uri.parameter("root"),
                uri.parameter("comment_secondary_id"))
        }
    } else if (scheme == "bilibili") {
        if (host == "comment") {
            val parts = uri.rawPath.trim('/').split('/')
            if (parts.size !in 4..5 || parts[0] !in setOf("detail", "msg_fold")) return null
            return commentDestination(parts[1], parts[2], parts[3], uri.parameter("anchor") ?: parts.getOrNull(4))
        }
    } else return null
    return (webTarget(raw) as? WebTarget.Native)?.route
}

private fun commentDestination(type: String?, oid: String?, root: String?, reply: String?): String? {
    val id = oid?.positiveId() ?: return null
    val target = when (type) {
        "1" -> dynamicAvToBv(id) ?: return null
        "12" -> "article:$id"
        "17" -> "dynamic:$id"
        else -> return null
    }
    val thread = root?.positiveId() ?: return null
    return "$target?root=$thread" + (reply?.positiveId()?.let { "&reply=$it" } ?: "")
}

// Only fetch short links. Classify the Location header locally, without sending a follow-up
// request to the destination or forwarding account cookies to the shortening service.
internal val shortLinkClient by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES).callTimeout(10, TimeUnit.SECONDS).build()
}

internal suspend fun resolveShortLink(route: String, client: OkHttpClient): String {
    val visited = mutableSetOf<String>()
    var current = route
    repeat(3) {
        val url = current.removePrefix("short:")
        if (incomingRoute(url) != current || !current.startsWith("short:") || !visited.add(url))
            throw IOException("无效的短链接")
        val request = Request.Builder().url(url).head().header("User-Agent", AGENT).build()
        val location = suspendCancellableCoroutine<String> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(IOException("短链接解析失败")))
                }
                override fun onResponse(call: Call, response: Response) {
                    val value = response.use { if (it.isRedirect) it.header("Location") else null }
                    continuation.resumeWith(if (value == null) Result.failure(IOException("短链接已失效"))
                        else Result.success(value))
                }
            })
        }
        val absolute = runCatching { URI(url).resolve(location).toString() }.getOrNull()
        current = absolute?.let(::incomingRoute) ?: throw IOException("不支持的短链接目标")
        if (!current.startsWith("short:")) return current
    }
    throw IOException("短链接跳转次数过多")
}

@Composable
internal fun ShortLinkPage(route: String, back: () -> Unit, replace: Open) {
    val app = LocalApp.current
    val replaceNow by rememberUpdatedState(replace)
    var error by remember(route) { mutableStateOf<String?>(null) }
    var attempt by remember(route) { mutableIntStateOf(0) }
    LaunchedEffect(route, attempt) {
        withContext(Dispatchers.Main.immediate) {
            try {
                replaceNow(resolveShortLink(route, app.linkClient))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                error = e.message ?: "短链接解析失败"
            }
        }
    }
    Column {
        Heading("解析短链接", back)
        error?.let { Failure(it) { error = null; attempt++ } } ?: LinearProgressIndicator()
    }
}
