package com.example.piliplus.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.roundToInt

private const val AVATAR_LIMIT = 12 * 1024 * 1024

internal fun decodeAvatar(input: InputStream): Bitmap {
    val bytes = input.readNBytesCompat(AVATAR_LIMIT + 1)
    if (bytes.size !in 1..AVATAR_LIMIT) throw AccountFailure("请选择 12 MB 以内的图片")
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    if (opts.outWidth !in 1..32768 || opts.outHeight !in 1..32768) throw AccountFailure("不支持的图片尺寸")
    opts.inJustDecodeBounds = false
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 1600)
        opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: throw AccountFailure("无法解码图片")
    val orientation = runCatching { ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
        .getOrDefault(1)
    val matrix = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
    }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
}

internal fun Bitmap.avatarCrop(zoom: Float, x: Float, y: Float): android.graphics.Rect {
    val size = (minOf(width, height) / zoom.coerceIn(1f, 4f)).roundToInt().coerceAtLeast(1)
    val left = ((width - size) * x.coerceIn(0f, 1f)).roundToInt()
    val top = ((height - size) * y.coerceIn(0f, 1f)).roundToInt()
    return android.graphics.Rect(left, top, left + size, top + size)
}

// Render a new JPEG so neither EXIF (including location) nor uncropped pixels leave the device.
internal fun Bitmap.avatarJpeg(crop: android.graphics.Rect): ByteArray {
    val edge = minOf(640, crop.width())
    val out = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(out).apply {
        drawColor(android.graphics.Color.WHITE)
        drawBitmap(this@avatarJpeg, crop, android.graphics.Rect(0, 0, edge, edge),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    }
    return ByteArrayOutputStream().apply { check(out.compress(Bitmap.CompressFormat.JPEG, 93, this)) }.toByteArray()
}

@Composable
internal fun SpaceAvatarRow(active: Active, face: String, open: Open, reload: () -> Unit) = key(active) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri == null || uri.scheme != "content") return@rememberLauncherForActivityResult
        reading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.contentResolver.openInputStream(uri)?.use(::decodeAvatar) ?: error("无法打开图片") }
            }
            reading = false
            result.onSuccess { image = it }.onFailure { app.note(it.readable()) }
        }
    }
    ListItem({ Text("头像") }, Modifier.clickable(enabled = !reading) { menu = true },
        leadingContent = { if (face.isNotEmpty()) AsyncImage(face, "当前头像", Modifier.size(48.dp)) },
        trailingContent = { Text(if (reading) "读取中" else "选择新头像") })
    if (menu) AlertDialog({ menu = false }, title = { Text("修改头像") },
        text = { Text("选择图片后可调整裁剪范围。确认上传后将替换 UID ${active.profile.mid} 的头像。") },
        dismissButton = { TextButton({ menu = false; open("https://account.bilibili.com/account/face/upload") }) {
            Text("官方页面")
        } },
        confirmButton = { TextButton({
            menu = false
            try {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            } catch (_: android.content.ActivityNotFoundException) {
                app.note("未找到系统图片选择器")
            }
        }) { Text("选择图片") } })
    image?.let { bitmap ->
        AvatarEditor(active, bitmap, { image = null }) {
            image = null
            app.note("头像已提交")
            reload()
        }
    }
}

@Composable
internal fun AvatarEditor(active: Active, bitmap: Bitmap, close: () -> Unit, saved: () -> Unit) {
    val accounts = LocalApp.current.accounts
    var zoom by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(.5f) }
    var y by remember { mutableFloatStateOf(.5f) }
    var confirm by remember { mutableStateOf(false) }
    val crop = bitmap.avatarCrop(zoom, x, y)
    if (confirm) ConfirmWrite("替换头像？", "UID ${active.profile.mid} · 只上传裁剪后的图片", "确认上传",
        { confirm = false }, {
            val bytes = bitmap.avatarJpeg(crop)
            accounts.scoped(active) { updateAvatar(it, bytes) }
        }, saved)
    else AlertDialog(close, title = { Text("裁剪头像") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            androidx.compose.foundation.Canvas(Modifier.align(Alignment.CenterHorizontally).size(180.dp)) {
                drawRect(androidx.compose.ui.graphics.Color.White)
                drawImage(bitmap.asImageBitmap(), srcOffset = androidx.compose.ui.unit.IntOffset(crop.left, crop.top),
                    srcSize = androidx.compose.ui.unit.IntSize(crop.width(), crop.height()),
                    dstSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt(), size.height.roundToInt()))
            }
            Text("缩放")
            Slider(zoom, { zoom = it }, valueRange = 1f..4f)
            if (crop.width() < bitmap.width) { Text("左右移动"); Slider(x, { x = it }) }
            if (crop.height() < bitmap.height) { Text("上下移动"); Slider(y, { y = it }) }
        }
    }, dismissButton = { TextButton(close) { Text("取消") } },
        confirmButton = { TextButton({ confirm = true }) { Text("下一步") } })
}
