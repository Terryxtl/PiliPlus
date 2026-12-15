package com.example.piliplus.nativeapp

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

// Module J2. Upstream lib/pages/webview: an in-app browser whose links into bilibili.com open native pages
// (PiliScheme.routePush with selfHandle). Only http and https load; http is upgraded to https, because the
// app does not allow cleartext traffic. Other schemes are blocked, except bilibili:// links that map to a
// native page. The page is browsed without the account's cookies.

/** Where a link should go. */
internal sealed interface WebTarget {
    /** A native route, for example "BV1xx411c7mD", "user:42" or "live:7". */
    data class Native(val route: String) : WebTarget
    /** An https page to load in the in-app browser. */
    data class Page(val url: String) : WebTarget
    /** Not http, https or a known bilibili:// link. */
    data object Blocked : WebTarget
}

/** The route for the in-app browser on [url]. */
internal fun webRouteFor(url: String): String = "web:" + URLEncoder.encode(url, "UTF-8")

/** The address in a "web:<url-encoded>" route, or null when it is not one. */
internal fun webAddress(route: String): String? {
    if (!route.startsWith("web:")) return null
    return runCatching { URLDecoder.decode(route.removePrefix("web:"), "UTF-8") }.getOrNull()?.takeIf { it.isNotBlank() }
}

private val bilibiliHosts = listOf("bilibili.com", "b23.tv")
private fun isBilibiliHost(host: String) = bilibiliHosts.any { host == it || host.endsWith(".$it") }
private val avAddressPattern = Regex("""/video/av([1-9]\d{0,15})/?""", RegexOption.IGNORE_CASE)
private val bvPattern = Regex("""BV[a-zA-Z0-9]{10}""")
private val digitsPattern = Regex("""/([1-9]\d{0,17})(?=/|$)""")

private fun firstNumber(path: String): Long? = digitsPattern.find(path)?.groupValues?.get(1)?.toLongOrNull()

private fun queryValue(uri: URI, name: String): String? = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull {
    val pair = it.split('=', limit = 2)
    if (pair[0] == name && pair.size == 2) runCatching { URLDecoder.decode(pair[1], "UTF-8") }.getOrNull() else null
}

private fun avRoute(aid: Long?): String? = aid?.takeIf { it > 0 }?.let(::dynamicAvToBv)

/** Classifies [raw] for the in-app browser: a native page, an https page to load, or blocked. */
internal fun webTarget(raw: String): WebTarget {
    val text = raw.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return WebTarget.Blocked
    val uri = runCatching { URI(text) }.getOrNull() ?: return WebTarget.Blocked
    return when (uri.scheme?.lowercase()) {
        "http", "https" -> {
            val host = uri.host?.lowercase() ?: return WebTarget.Blocked
            if (uri.rawUserInfo != null) return WebTarget.Blocked
            val url = if (uri.scheme.lowercase() == "http") "https" + text.substring(4) else text
            if (isBilibiliHost(host)) webRoute(url)?.let { return WebTarget.Native(it) }
            WebTarget.Page(url)
        }
        "bilibili" -> bilibiliSchemeRoute(uri)?.let { WebTarget.Native(it) } ?: WebTarget.Blocked
        else -> WebTarget.Blocked
    }
}

/**
 * The native route for an https bilibili.com address, or null when no native page shows it.
 * Ported from upstream PiliScheme._fullPathPush for the pages this rewrite has.
 */
internal fun webRoute(input: String): String? {
    val parsed = runCatching { URI(input.trim()) }.getOrNull() ?: return null
    if (parsed.scheme?.lowercase() != "https" || parsed.rawUserInfo != null) return null
    // bilibili.com without www behaves like www.bilibili.com.
    val url = if (parsed.host?.lowercase() == "bilibili.com") "https://www.bilibili.com" + input.trim()
        .substringAfter("://").dropWhile { it != '/' && it != '?' && it != '#' } else input.trim()
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val path = uri.rawPath.orEmpty()
    videoRoute(url)?.let { return it }
    dynamicRoute(url)?.let { return it }
    topicRoute(url)?.let { return it }
    articleRoute(url)?.let { return it }
    contentRoute(url)?.let { return it }
    val segments = path.split('/').filter { it.isNotEmpty() }
    when {
        host == "live.bilibili.com" -> return firstNumber(path)?.let { "live:$it" }
        host == "space.bilibili.com" -> {
            if (path.startsWith("/h5/follow")) {
                val mid = queryValue(uri, "mid")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                return spaceRelationRoute(mid, queryValue(uri, "type"))
            }
            val mid = segments.firstOrNull()?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val relation = Regex("""relation/([a-z]+)""").find(path)?.groupValues?.get(1)
            return spaceRelationRoute(mid, relation)
        }
        host == "t.bilibili.com" -> return segments.lastOrNull()?.takeIf(::validDynamicId)?.let { "dynamic:$it" }
        host != "www.bilibili.com" && host != "m.bilibili.com" -> return null
    }
    val area = if (segments.firstOrNull() in listOf("mobile", "h5", "v")) segments.getOrNull(1) else segments.firstOrNull()
    return when (area) {
        "video" -> {
            avAddressPattern.find(path)?.groupValues?.get(1)?.toLongOrNull()?.let(::avRoute)
                ?: bvPattern.find(path)?.value
        }
        "note", "note-app" -> queryValue(uri, "cvid")?.toLongOrNull()?.takeIf { it > 0 }?.let { "article:$it" }
        "dynamic", "opus" -> segments.lastOrNull()?.takeIf(::validDynamicId)?.let { "dynamic:$it" }
        "space" -> firstNumber(path)?.let { "user:$it" }
        "read" -> Regex("""cv([1-9]\d{0,17})""", RegexOption.IGNORE_CASE).find(path)?.groupValues?.get(1)?.let { "article:$it" }
            ?: Regex("""rl([1-9]\d{0,17})""", RegexOption.IGNORE_CASE).find(path)?.groupValues?.get(1)?.let { "readlist:$it" }
        "bangumi" -> Regex("""/(ss|ep)([1-9]\d{0,17})""").find(path)?.let { "${it.groupValues[1]}:${it.groupValues[2]}" }
        "topic", "topic-detail" -> queryValue(uri, "topic_id")?.toLongOrNull()?.takeIf { it > 0 }?.let { "topic:$it" }
        "bubble", "tribee" -> if (segments.getOrNull(1) == "home") firstNumber(path)?.let { "bubble:$it" } else null
        else -> null
    }
}

private fun spaceRelationRoute(mid: Long, type: String?) = when (type) {
    "follow" -> "followings:$mid"
    "fans" -> "fans:$mid"
    "followed" -> "followed:$mid"
    else -> "user:$mid"
}

/** bilibili:// links that pages use for "open in app", mapped as upstream PiliScheme.routePush does. */
internal fun bilibiliSchemeRoute(uri: URI): String? {
    val path = uri.rawPath.orEmpty()
    return when (uri.host?.lowercase()) {
        "video" -> bvPattern.find(path)?.value ?: avRoute(firstNumber(path))
        "space" -> if (path.startsWith("/realname")) null else firstNumber(path)?.let { "user:$it" }
        "live" -> firstNumber(path)?.let { "live:$it" }
        "pgc" -> firstNumber(path)?.let { if ("/ep/" in path) "ep:$it" else "ss:$it" }
        "bangumi" -> if (path.startsWith("/season")) firstNumber(path)?.let { "ss:$it" } else null
        "opus", "following" -> path.split('/').lastOrNull { it.isNotEmpty() }?.takeIf(::validDynamicId)?.let { "dynamic:$it" }
        "article" -> firstNumber(path)?.let { "article:$it" }
        else -> null
    }
}

/** Requests the in-app browser answers with an empty response: the web password login (upstream does the same). */
internal fun blockedRequest(url: String): Boolean =
    url.startsWith("https://passport.bilibili.com/x/passport-login/web", ignoreCase = true)

/** Opens an http or https address in another app; nothing else is handed out. */
internal fun openOutside(context: Context, url: String): Boolean {
    val uri = Uri.parse(url)
    if (uri.scheme != "https" && uri.scheme != "http") return false
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/** In-app browser for "web:<url-encoded>". */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val address = webAddress(route).orEmpty().trim()
    // A native-routable address still loads here: the caller asked for the web page itself.
    val first = when (val start = webTarget(address)) {
        is WebTarget.Page -> start.url
        is WebTarget.Native -> if (address.startsWith("http:", true)) "https" + address.substring(4)
            else address.takeIf { it.startsWith("https:", true) }
        WebTarget.Blocked -> null
    }
    if (first == null) {
        Column(Modifier.fillMaxSize()) {
            Heading("网页", back)
            Text("只支持打开 http 或 https 链接", Modifier.padding(20.dp))
        }
        return
    }
    val openNow by rememberUpdatedState(open)
    val backNow by rememberUpdatedState(back)
    var pageTitle by rememberSaveable(route) { mutableStateOf("") }
    var current by rememberSaveable(route) { mutableStateOf(first) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var download by remember { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<WebView?>(null) }
    // Until the first page is shown, a redirect to a native page replaces this browser page.
    var shown by remember { mutableStateOf(false) }
    val leave: (String) -> Unit = { target ->
        if (shown) openNow(target) else { backNow(); openNow(target) }
    }
    BackHandler(canBack) { view?.goBack() }
    Column(Modifier.fillMaxSize()) {
        Heading(pageTitle.ifBlank { current }, back) {
            IconButton({ view?.reload() }) { Icon(Icons.Default.Refresh, "刷新") }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("后退") }, { menu = false; view?.goBack() }, enabled = canBack)
                    DropdownMenuItem({ Text("前进") }, { menu = false; view?.goForward() }, enabled = canForward)
                    DropdownMenuItem({ Text("复制链接") }, {
                        menu = false
                        app.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("链接", current))
                        app.note("已复制链接")
                    })
                    DropdownMenuItem({ Text("在外部浏览器打开") }, {
                        menu = false
                        if (!openOutside(app, current)) app.note("未找到浏览器")
                    })
                    DropdownMenuItem({ Text("清除缓存") }, {
                        menu = false
                        view?.clearCache(true)
                        view?.clearHistory()
                        app.note("已清理")
                    })
                }
            }
        }
        if (loadProgress in 1..99) LinearProgressIndicator({ loadProgress / 100f }, Modifier.fillMaxWidth())
        if (blocked) Text("已阻止网页打开外部应用", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        AndroidView<android.view.View>(factory = { context ->
            // Creating a WebView throws while the system WebView is missing or being updated.
            try { WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url.toString()
                        val target = webTarget(url)
                        if (!request.isForMainFrame) return target is WebTarget.Blocked
                        return when (target) {
                            is WebTarget.Native -> { leave(target.route); true }
                            is WebTarget.Blocked -> { blocked = true; true }
                            is WebTarget.Page -> if (target.url != url) { view.loadUrl(target.url); true } else false
                        }
                    }

                    // Upstream blocks the web password login inside its web view; so does this page.
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        if (blockedRequest(request.url.toString())) WebResourceResponse("text/plain", "utf-8",
                            ByteArrayInputStream(ByteArray(0))) else null

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        blocked = false
                        if (url != null && url.startsWith("https://")) current = url
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        if (url != null && url.startsWith("https://")) { current = url; shown = true }
                        loadProgress = 100
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        canBack = view.canGoBack()
                        canForward = view.canGoForward()
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView, newProgress: Int) { loadProgress = newProgress }
                    override fun onReceivedTitle(view: WebView, value: String?) { pageTitle = value.orEmpty() }
                }
                setDownloadListener { url, _, _, _, _ -> download = url }
                view = this
                loadUrl(current)
            } } catch (e: Exception) {
                android.widget.TextView(context).apply {
                    text = "系统网页组件不可用，可从右上角菜单在外部浏览器打开"
                    setPadding(48, 48, 48, 48)
                }
            }
        }, modifier = Modifier.fillMaxWidth().weight(1f), onRelease = release@{ released ->
            val web = released as? WebView ?: return@release
            web.stopLoading()
            web.destroy()
            if (view === web) view = null
        })
    }
    download?.let { url ->
        AlertDialog({ download = null }, title = { Text("下载文件？") },
            text = { Text(url, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            dismissButton = { TextButton({ download = null }) { Text("取消") } },
            confirmButton = { TextButton({
                download = null
                if (!openOutside(app, url)) app.note("未找到浏览器")
            }) { Text("用外部应用打开") } })
    }
}
