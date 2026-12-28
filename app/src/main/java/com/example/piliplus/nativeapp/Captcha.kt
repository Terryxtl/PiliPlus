package com.example.piliplus.nativeapp

import android.annotation.SuppressLint
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import java.io.ByteArrayInputStream

internal class CaptchaPrompt(val registration: Registration) {
    val answer = CompletableDeferred<CaptchaProof>()
    fun stop(message: String = "已取消安全验证") { answer.completeExceptionally(AccountFailure(message)) }
}

private const val ORIGIN = "https://verification.invalid/"
private const val RESULT = "PiliPlusVerify"

internal fun captchaHtml(registration: Registration): String {
    val callback = "geetest_" + System.currentTimeMillis()
    // gt and challenge are restricted to ASCII identifiers by Registration.
    return """
        <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <meta name="referrer" content="no-referrer">
        <meta http-equiv="Content-Security-Policy" content="default-src https://*.geetest.com https://*.geevisit.com; script-src 'unsafe-inline' https://*.geetest.com https://*.geevisit.com; style-src 'unsafe-inline' https://*.geetest.com https://*.geevisit.com; img-src data: https://*.geetest.com https://*.geevisit.com; frame-src 'none'; form-action 'none'; base-uri 'none'">
        <script>
          function finish(payload) { window.prompt("$RESULT",JSON.stringify(payload)); }
          function failed() { finish({}); }
          function $callback(config) {
            if (!config || config.status !== "success") return failed();
            const widget = Geetest(Object.assign({}, config.data, {
              gt:"${registration.gt}", challenge:"${registration.challenge}",
              offline:false,new_captcha:true,product:"bind",width:"100%",https:true,protocol:"https://"
            }));
            widget.onSuccess(()=>finish(widget.getValidate())).onClose(failed).onError(failed);
            widget.onReady(()=>widget.verify());
          }
        </script>
        <script src="https://static.geetest.com/static/js/fullpage.0.0.0.js" onerror="failed()"></script>
        <script src="https://api.geetest.com/gettype.php?gt=${registration.gt}&callback=$callback" onerror="failed()"></script>
    """.trimIndent()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun CaptchaWidget(prompt: CaptchaPrompt) {
    BackHandler { prompt.stop() }
    Text("请本人完成安全验证")
    TextButton({ prompt.stop() }) { Text("取消验证") }
    AndroidView(modifier = Modifier.fillMaxWidth().height(410.dp), factory = { context ->
        WebView(context).apply {
            isSaveEnabled = false
            settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                setGeolocationEnabled(false)
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val uri = request.url
                    val host = uri.host.orEmpty()
                    if (uri.scheme == "https" && uri.port in setOf(-1, 443) && uri.userInfo == null &&
                        (host.endsWith(".geetest.com") || host.endsWith(".geevisit.com"))) return null
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?,
                                        result: JsPromptResult): Boolean {
                    result.cancel()
                    val proof = if (url == ORIGIN && message == RESULT && defaultValue != null && defaultValue.length <= 4096)
                        runCatching { prompt.registration.proof(JSONObject(defaultValue)) }.getOrNull() else null
                    if (proof == null) prompt.stop("验证未完成，请重试") else prompt.answer.complete(proof)
                    return true
                }
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true
            }
            loadDataWithBaseURL(ORIGIN, captchaHtml(prompt.registration), "text/html", "utf-8", null)
        }
    }, onReset = null, onRelease = { it.stopLoading(); it.destroy() })
}
