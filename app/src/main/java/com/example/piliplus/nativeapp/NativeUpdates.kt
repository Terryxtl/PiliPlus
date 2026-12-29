package com.example.piliplus.nativeapp

import android.content.Intent
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

internal val checkNativeUpdates = Flag(SettingsGroup.OTHER, "autoUpdate", "检查更新", false,
    "启用时和每次启动时向 GitHub 查询 Terryxtl/PiliPlus 的原生 Android 正式版本。无痕时暂停，不自动安装")

private val releaseHttp by lazy {
    OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(12, TimeUnit.SECONDS).build()
}

internal fun fetchNativeReleases(): JSONArray {
    val request = Request.Builder().url("https://api.github.com/repos/Terryxtl/PiliPlus/releases?per_page=20")
        .header("User-Agent", "PiliPlus-Native-Android").build()
    return releaseHttp.newCall(request).execute().use { response ->
        check(response.isSuccessful)
        val bytes = checkNotNull(response.body).byteStream().readNBytesCompat(1024 * 1024 + 1)
        check(bytes.size <= 1024 * 1024)
        JSONArray(bytes.toString(Charsets.UTF_8))
    }
}

private val stableVersion = Regex("""(?:native-android-)?v?(\d{1,6})\.(\d{1,6})\.(\d{1,6})""")
private fun versionNumber(tag: String): Long? {
    val parts = stableVersion.matchEntire(tag)?.groupValues ?: return null
    return parts.drop(1).fold(0L) { total, value -> total * 1_000_000 + value.toLong() }
}

internal fun newerNativeTag(current: String, releases: JSONArray): String? {
    val installed = versionNumber(current) ?: return null
    return releases.objects().filterNot { it.optBoolean("draft") || it.optBoolean("prerelease") }
        .filter { it.str("target_commitish") == "native-android" || it.str("tag_name").startsWith("native-android-") }
        .map { it.str("tag_name") }.filter { (versionNumber(it) ?: -1) > installed }
        .maxByOrNull { versionNumber(it)!! }
}

@Composable
internal fun NativeUpdateNotice(app: PiliApp, values: Map<String, *>) {
    val enabled = checkNativeUpdates.read(values) && !AppSettings.incognito.read(values)
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var checked by rememberSaveable { mutableStateOf(false) }
    var initial by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(enabled) {
        val automatic = initial
        initial = false
        if (!enabled) {
            tag = null
            checked = false
        } else if (!checked) {
            try {
                tag = withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    val installed = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
                    newerNativeTag(installed, app.nativeReleases())
                }
                if (!automatic && tag == null) app.note("未发现更高版本的原生 Android 正式版")
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (!automatic) app.note("检查更新失败，请稍后重试") }
            checked = true
        }
    }
    val version = tag?.takeIf { enabled } ?: return
    AlertDialog({ tag = null }, title = { Text("发现新版本") },
        text = { Text("PiliPlus 原生 Android $version\n请在发布页核对包名与签名。") },
        dismissButton = { TextButton({ tag = null }) { Text("稍后") } },
        confirmButton = { TextButton({
            tag = null
            val page = Uri.parse("https://github.com/Terryxtl/PiliPlus/releases/tag/$version")
            try { app.startActivity(Intent(Intent.ACTION_VIEW, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (_: Exception) { app.note("未找到浏览器") }
        }) { Text("查看发布页") } })
}
