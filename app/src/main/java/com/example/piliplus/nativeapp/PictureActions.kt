package com.example.piliplus.nativeapp

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal val photoMenu = Flag(SettingsGroup.OTHER, "enableImgMenu", "长按/右键显示图片菜单", false,
    "长按动态图片可保存、分享或批量保存")
internal val silentSave = Flag(SettingsGroup.OTHER, "silentDownImg", "静默下载图片", false,
    "隐藏下载进度，保留完成与失败提示")
internal val motionPhoto = Flag(SettingsGroup.OTHER, "enableLivePhoto", "预览 Live Photo", true,
    "查看动态实况图时静音循环播放，失败时显示静态图片")

internal fun pictureSource(raw: String, video: Boolean): String? {
    val url = raw.https().toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val hosts = if (video) listOf(".hdslb.com", ".bilivideo.com", ".bilivideo.cn", ".bilivideo.net", ".biliimg.com")
        else listOf(".hdslb.com", ".biliimg.com")
    return url.toString().takeIf { hosts.any(url.host::endsWith) }
}

private val pictureHttp by lazy {
    OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(35, TimeUnit.SECONDS).build()
}

internal fun fetchPicture(url: String): ByteArray {
    val request = Request.Builder().url(requireNotNull(pictureSource(url, false)))
        .header("Referer", REFERER).header("User-Agent", AGENT).build()
    return pictureHttp.newCall(request).execute().use {
        val body = requireNotNull(it.body)
        val limit = 16 * 1024 * 1024
        require(it.isSuccessful && body.contentLength() <= limit)
        body.byteStream().readNBytesCompat(limit + 1).also { bytes -> require(bytes.size in 1..limit) }
    }
}

private fun imageBounds(bytes: ByteArray) = BitmapFactory.Options().apply {
    inJustDecodeBounds = true
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
    require(outWidth > 0 && outHeight > 0 && outWidth.toLong() * outHeight <= 120_000_000L)
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun publishPicture(context: Context, bytes: ByteArray): Uri {
    val mime = imageBounds(bytes).outMimeType
    val ext = when (mime) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> error("不支持的图片格式")
    }
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, shareFileName().removeSuffix(".png") + "." + ext)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/PiliPlus")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
        return uri
    } catch (failure: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw failure
    }
}

private fun sharePreview(context: Context, bytes: ByteArray): Uri {
    val bounds = imageBounds(bytes)
    bounds.inJustDecodeBounds = false
    bounds.inSampleSize = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > 2048) bounds.inSampleSize *= 2
    val image = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds))
    return try { checkNotNull(shareCopy(context, image)) } finally { image.recycle() }
}

@Composable
internal fun Modifier.pictureTap(pictures: List<DynamicPicture>, index: Int, view: (Int) -> Unit): Modifier {
    if (!photoMenu.read(LocalAppearance.current)) return clickable { view(index) }
    val feedback = rememberFeedback()
    val show = pictureMenu(pictures, index)
    return pointerInput(show) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    show()
                }
            }
        }
    }.combinedClickable(onLongClickLabel = "图片操作", onLongClick = { feedback(); show() }, onClick = { view(index) })
}

@Composable
internal fun pictureMenu(pictures: List<DynamicPicture>, index: Int): () -> Unit {
    val app = LocalApp.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var show by remember(pictures, index) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    fun run(items: List<DynamicPicture>, share: Boolean) {
        if (busy) return
        show = false
        busy = true
        scope.launch {
            var done = 0
            try {
                for ((i, item) in items.withIndex()) {
                    ensureActive()
                    progress = "正在下载图片 ${i + 1} / ${items.size}"
                    try {
                        val uri = withContext(Dispatchers.IO) {
                            val bytes = app.pictureBytes(item.url)
                            ensureActive()
                            if (share) sharePreview(context, bytes) else {
                                check(Build.VERSION.SDK_INT >= 29)
                                publishPicture(context, bytes)
                            }
                        }
                        if (share) sharePicture(context, uri)
                        done++
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        // Continue the batch. Report only completed files.
                    }
                }
                if (done == 0) app.note(if (share) "图片分享失败" else "图片保存失败")
                else if (!share) app.note("已保存 $done / ${items.size} 张图片到相册")
            } finally { busy = false }
        }
    }
    if (busy && !silentSave.read(LocalAppearance.current)) AlertDialog({}, confirmButton = {}, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(progress)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    })
    if (show) AlertDialog({ show = false }, title = { Text("图片操作") }, text = {
        Column {
            val current = listOf(pictures[index])
            TextButton({ run(current, true) }) { Text("分享") }
            if (gallerySaveAllowed()) {
                TextButton({ run(current, false) }) { Text("保存图片") }
                if (pictures.size > 1) TextButton({ run(pictures, false) }) { Text("保存全部") }
            } else Text("此系统版本请通过分享保存图片")
        }
    }, confirmButton = { TextButton({ show = false }) { Text("取消") } })
    return { if (!busy) show = true }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun MotionPreview(picture: DynamicPicture, current: Boolean) {
    if (!current || !motionPhoto.read(LocalAppearance.current)) return
    val url = picture.live ?: return
    val app = LocalApp.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) return
    val player = remember(url, lifecycle) { app.createPlayer() }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failed = true }
        })
        player.volume = 0f
        player.repeatMode = Player.REPEAT_MODE_ONE
        val data = OkHttpDataSource.Factory(pictureHttp).setUserAgent(AGENT)
            .setDefaultRequestProperties(mapOf("Referer" to REFERER))
        player.setMediaSource(ProgressiveMediaSource.Factory(data).createMediaSource(MediaItem.fromUri(url)))
        player.prepare()
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    AndroidView({ PlayerView(it).apply { useController = false } }, Modifier.fillMaxSize(), update = { it.player = player })
    Text("LIVE", Modifier.padding(16.dp, 82.dp), color = Color.White)
}
