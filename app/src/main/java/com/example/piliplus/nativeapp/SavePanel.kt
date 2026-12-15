package com.example.piliplus.nativeapp

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

// Module J2. Upstream lib/pages/save_panel: a comment or a dynamic drawn as a picture with a QR code that
// opens it, saved to the gallery or shared. The picture is drawn on an android.graphics.Canvas (not a
// screenshot of the Compose tree), so it looks the same on every screen size. Saving uses MediaStore on
// Android 10 and later, which needs no permission. Before Android 10 the gallery needs the storage
// permission, which this app does not request, so the picture is shared instead.

/** What the picture shows. [uri] is encoded in the QR code; an empty [uri] leaves the QR code out. */
internal data class SaveCard(
    /** 评论, 动态, 视频, 专栏, 直播 ... */
    val itemType: String,
    /** 查看 or 观看, as in "识别二维码，查看评论". */
    val viewType: String,
    val author: String,
    val face: String,
    val time: String,
    val text: String,
    val pictures: List<String> = emptyList(),
    /** The commented video or the forwarded content, drawn as a small card under the text. */
    val sourceTitle: String = "",
    val sourceCover: String = "",
    /** Shown as "@name" beside the QR code (upstream: the uploader of the commented video). */
    val uploader: String = "",
    val uri: String = "",
)

/**
 * The QR address of a comment, as upstream SavePanel builds it: a video address with the comment ids for
 * videos (type 1), otherwise the app's comment detail link.
 */
internal fun replySaveUri(reply: Reply, oid: Long, type: Int): String {
    val hasRoot = reply.root != 0L && reply.root != reply.id
    val rootId = if (hasRoot) reply.root else reply.id
    if (oid <= 0 || rootId <= 0) return ""
    if (type == 1) return "https://www.bilibili.com/video/av$oid?comment_on=1&comment_root_id=$rootId" +
        (if (hasRoot) "&comment_secondary_id=${reply.id}" else "")
    val anchor = if (hasRoot) "anchor=${reply.id}&" else ""
    val enter = if (type == 11 || type == 12 || type == 17) "enterUri=bilibili://following/detail/$oid" else ""
    return "bilibili://comment/detail/$type/$oid/$rootId/?$anchor$enter"
}

/** A comment's picture. [oid] and [type] are the comment area's, as ReplyList(oid, type) takes them. */
internal fun replySaveCard(reply: Reply, oid: Long, type: Int, sourceTitle: String = "", sourceCover: String = "",
                           uploader: String = "") = SaveCard(
    itemType = "评论", viewType = "查看", author = reply.author, face = reply.avatar,
    time = listOf(reply.time, reply.location).filter { it.isNotBlank() }.joinToString(" · "),
    text = reply.message, pictures = reply.pictures, sourceTitle = sourceTitle, sourceCover = sourceCover,
    uploader = uploader, uri = replySaveUri(reply, oid, type),
)

/** A dynamic's picture; labels and QR address follow upstream SavePanel.parseDyn. */
internal fun dynamicSaveCard(post: DynamicPost): SaveCard {
    val route = post.target?.route.orEmpty()
    val following = "bilibili://following/detail/${post.id}"
    val (view, item, uri) = when (post.type) {
        "DYNAMIC_TYPE_AV" -> Triple("观看", "视频",
            if (post.commentType == 1 && post.commentId > 0) "bilibili://video/${post.commentId}" else following)
        "DYNAMIC_TYPE_ARTICLE" -> Triple("查看", "专栏", following)
        "DYNAMIC_TYPE_LIVE_RCMD" -> Triple("观看", "直播",
            if (route.startsWith("live:")) "bilibili://live/${route.substringAfter(':')}" else following)
        "DYNAMIC_TYPE_UGC_SEASON" -> Triple("观看", "合集",
            if (videoId(route.substringBefore('#')) != null) "https://www.bilibili.com/video/${route.substringBefore('#')}" else following)
        "DYNAMIC_TYPE_PGC", "DYNAMIC_TYPE_PGC_UNION" -> Triple("观看", "番剧",
            if (route.startsWith("ep:")) "bilibili://pgc/season/ep/${route.substringAfter(':')}" else following)
        "DYNAMIC_TYPE_MEDIALIST" -> Triple("查看", "收藏夹", following)
        else -> Triple("查看", "动态", following)
    }
    val original = post.original
    val source = when {
        original != null -> "@${original.author.name}：" + listOf(original.title, original.text)
            .filter { it.isNotBlank() }.joinToString("\n").ifBlank { original.target?.title.orEmpty() }
        else -> post.target?.title.orEmpty()
    }
    val cover = if (original != null) original.pictures.firstOrNull()?.url ?: original.target?.cover.orEmpty()
        else post.target?.cover.orEmpty()
    return SaveCard(item, view, post.author.name, post.author.face, post.time,
        listOf(post.title, post.text).filter { it.isNotBlank() }.joinToString("\n"),
        post.pictures.map { it.url }, source, cover, "", if (validDynamicId(post.id)) uri else "")
}

/** Upstream names saved pictures "<app>_<item>_<yyyyMMddHHmmss>". */
internal fun saveFileName(card: SaveCard, now: Date = Date()): String =
    "PiliPlus_${card.itemType}_" + SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(now)

/** The name of a shared copy: ASCII only, so the share provider can check it strictly. */
internal fun shareFileName(now: Date = Date()): String =
    "PiliPlus_" + SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(now) + ".png"

/** Only Bilibili's own image hosts are fetched for the picture. */
internal fun saveImageUrls(card: SaveCard): List<String> =
    (listOf(card.face, card.sourceCover) + card.pictures.take(9)).mapNotNull { articleImage(it) }.distinct()

private val imageClient by lazy { OkHttpClient.Builder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build() }

private fun fetchImage(url: String): ByteArray {
    val request = Request.Builder().url(url).header("Referer", REFERER).header("User-Agent", AGENT).build()
    imageClient.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("图片 HTTP ${it.code}")
        return it.body?.bytes() ?: throw IOException("图片为空")
    }
}

/** Downloads and decodes the card's pictures, at most about [maxSide] pixels a side; failures are left out. */
internal fun loadSaveImages(urls: List<String>, maxSide: Int = 1080, get: (String) -> ByteArray = ::fetchImage): Map<String, Bitmap> =
    urls.mapNotNull { url ->
        try {
            val bytes = get(url)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide * 3) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.let { url to it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }.toMap()

internal const val SAVE_WIDTH = 1080
private const val U = 3f // pixels per dp: the picture is 360dp wide at 3x, like upstream's pixelRatio 3.

private fun textPaint(size: Float, color: Int, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = size * U
    this.color = color
    if (bold) typeface = Typeface.DEFAULT_BOLD
}

private fun layout(text: CharSequence, paint: TextPaint, width: Int, maxLines: Int = Int.MAX_VALUE): StaticLayout =
    StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.15f)
        .setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END).build()

/** Draws [bitmap] into [dst], cropped to fill it. */
private fun Canvas.drawCropped(bitmap: Bitmap, dst: RectF, radius: Float, paint: Paint) {
    val scale = maxOf(dst.width() / bitmap.width, dst.height() / bitmap.height)
    val w = (dst.width() / scale).toInt().coerceIn(1, bitmap.width)
    val h = (dst.height() / scale).toInt().coerceIn(1, bitmap.height)
    val left = (bitmap.width - w) / 2
    val top = (bitmap.height - h) / 2
    save()
    clipPath(Path().apply { addRoundRect(dst, radius, radius, Path.Direction.CW) })
    drawBitmap(bitmap, Rect(left, top, left + w, top + h), dst, paint)
    restore()
}

/**
 * Draws [card] as a [SAVE_WIDTH]-pixel-wide picture. [images] holds decoded pictures by address; missing ones
 * are drawn as placeholders. [footer] adds the logo text, "@uploader", the date and the QR code.
 */
internal fun renderSaveCard(card: SaveCard, images: Map<String, Bitmap>, footer: Boolean, now: Date = Date(),
                            qr: (String) -> Bitmap? = { runCatching { qrBitmap(it) }.getOrNull() }): Bitmap {
    val ink = 0xff18191c.toInt()
    val muted = 0xff61666d.toInt()
    val faint = 0xffe3e5e7.toInt()
    val accent = 0xff006d40.toInt()
    fun image(url: String) = images[articleImage(url) ?: url]
    val pad = 16 * U
    val inner = (SAVE_WIDTH - 2 * pad).toInt()
    val avatar = 40 * U
    val gap = 10 * U
    val name = layout(card.author.ifBlank { "用户" }, textPaint(15f, accent, bold = true), (inner - avatar - gap).toInt(), 1)
    val time = card.time.takeIf { it.isNotBlank() }?.let { layout(it, textPaint(12f, muted), (inner - avatar - gap).toInt(), 1) }
    val body = card.text.takeIf { it.isNotBlank() }?.let { layout(it, textPaint(15f, ink), inner) }
    val pictures = card.pictures.take(9)
    val cell: Float
    val pictureHeight: Float
    val columns = if (pictures.size == 1) 1 else 3
    if (pictures.size == 1) {
        val bitmap = image(pictures[0])
        val ratio = if (bitmap != null && bitmap.width > 0) (bitmap.height.toFloat() / bitmap.width).coerceIn(.5f, 1.33f) else .5625f
        cell = inner.toFloat()
        pictureHeight = inner * ratio
    } else {
        cell = (inner - 2 * 4 * U) / 3
        val rows = (pictures.size + 2) / 3
        pictureHeight = if (rows == 0) 0f else rows * cell + (rows - 1) * 4 * U
    }
    val coverWidth = if (card.sourceCover.isNotEmpty()) 96 * U else 0f
    val source = card.sourceTitle.takeIf { it.isNotBlank() }?.let {
        layout(it, textPaint(14f, ink), (inner - 16 * U - (if (coverWidth > 0) coverWidth + gap else 0f)).toInt(), 3)
    }
    val sourceHeight = source?.let { maxOf(if (coverWidth > 0) 54 * U else 0f, it.height.toFloat()) + 16 * U } ?: 0f
    val qrSize = 88 * U
    val showQr = footer && card.uri.isNotEmpty()
    val footerHeight = if (footer) maxOf(qrSize, 60 * U) + 24 * U else 0f

    var height = pad + avatar + gap
    if (body != null) height += body.height + gap
    if (pictures.isNotEmpty()) height += pictureHeight + gap
    if (source != null) height += sourceHeight + gap
    height += footerHeight + pad - gap
    val bitmap = Bitmap.createBitmap(SAVE_WIDTH, height.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(-1)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    // Author row.
    val face = image(card.face)
    val faceRect = RectF(pad, pad, pad + avatar, pad + avatar)
    if (face != null) canvas.drawCropped(face, faceRect, avatar / 2, paint)
    else {
        fill.color = faint
        canvas.drawOval(faceRect, fill)
    }
    val textLeft = pad + avatar + gap
    val nameTop = if (time == null) pad + (avatar - name.height) / 2 else pad
    canvas.save(); canvas.translate(textLeft, nameTop); name.draw(canvas); canvas.restore()
    if (time != null) {
        canvas.save(); canvas.translate(textLeft, pad + avatar - time.height); time.draw(canvas); canvas.restore()
    }
    var y = pad + avatar + gap

    if (body != null) {
        canvas.save(); canvas.translate(pad, y); body.draw(canvas); canvas.restore()
        y += body.height + gap
    }

    if (pictures.isNotEmpty()) {
        pictures.forEachIndexed { i, url ->
            val column = i % columns
            val row = i / columns
            val left = pad + column * (cell + 4 * U)
            val top = y + row * (cell + 4 * U)
            val rect = if (columns == 1) RectF(pad, y, pad + inner, y + pictureHeight)
                else RectF(left, top, left + cell, top + cell)
            val picture = image(url)
            if (picture != null) canvas.drawCropped(picture, rect, 6 * U, paint)
            else {
                fill.color = faint
                canvas.drawRoundRect(rect, 6 * U, 6 * U, fill)
            }
        }
        y += pictureHeight + gap
    }

    if (source != null) {
        val box = RectF(pad, y, pad + inner, y + sourceHeight)
        fill.color = 0xfff1f2f3.toInt()
        canvas.drawRoundRect(box, 8 * U, 8 * U, fill)
        var left = pad + 8 * U
        if (coverWidth > 0) {
            val coverRect = RectF(left, y + 8 * U, left + coverWidth, y + 8 * U + 54 * U)
            val cover = image(card.sourceCover)
            if (cover != null) canvas.drawCropped(cover, coverRect, 6 * U, paint)
            else {
                fill.color = faint
                canvas.drawRoundRect(coverRect, 6 * U, 6 * U, fill)
            }
            left += coverWidth + gap
        }
        canvas.save(); canvas.translate(left, y + 8 * U); source.draw(canvas); canvas.restore()
        y += sourceHeight + gap
    }

    if (footer) {
        fill.color = faint
        canvas.drawRect(pad, y, pad + inner, y + U, fill)
        val top = y + 12 * U
        val logo = layout("PiliPlus", textPaint(22f, muted, bold = true), (inner / 2))
        canvas.save(); canvas.translate(pad, top + (footerHeight - 24 * U - logo.height) / 2); logo.draw(canvas); canvas.restore()
        val qrLeft = pad + inner - qrSize
        if (showQr) qr(card.uri)?.let { code ->
            canvas.drawBitmap(code, null, RectF(qrLeft, top, qrLeft + qrSize, top + qrSize), paint)
        }
        val lines = listOfNotNull(card.uploader.takeIf { it.isNotBlank() }?.let { "@$it" },
            if (showQr) "识别二维码，${card.viewType}${card.itemType}" else null,
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(now))
        val right = if (showQr) qrLeft - 12 * U else pad + inner
        val info = layout(lines.joinToString("\n"), textPaint(12f, muted), (inner / 2).coerceAtLeast(1))
        val infoLeft = right - info.width
        val infoWidth = (0 until info.lineCount).maxOfOrNull { info.getLineWidth(it) } ?: 0f
        canvas.save(); canvas.translate(maxOf(infoLeft, right - infoWidth), top + (qrSize - info.height) / 2)
        info.draw(canvas); canvas.restore()
    }
    return bitmap
}

/** Writes [bitmap] as a PNG into Pictures/PiliPlus through MediaStore. No permission is needed on Android 10+. */
@RequiresApi(Build.VERSION_CODES.Q)
internal fun saveToGallery(context: Context, bitmap: Bitmap, name: String): Uri {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PiliPlus")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: throw IOException("无法写入相册")
    try {
        val stream = resolver.openOutputStream(uri) ?: throw IOException("无法写入相册")
        stream.use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("图片编码失败") }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
    return uri
}

/** Saving needs no permission from Android 10 on; earlier versions fall back to sharing. */
internal fun gallerySaveAllowed(sdk: Int = Build.VERSION.SDK_INT) = sdk >= Build.VERSION_CODES.Q

internal const val SAVED_IMAGE_DIR = "shared_images"
internal fun savedImageAuthority(context: Context) = context.packageName + ".savedimages"
private val sharedName = Regex("""PiliPlus_\d{14}\.png""")

/** Writes a temporary copy for sharing and returns its content address, or null when sharing is not set up. */
internal fun shareCopy(context: Context, bitmap: Bitmap, name: String = shareFileName()): Uri? {
    val authority = savedImageAuthority(context)
    if (context.packageManager.resolveContentProvider(authority, 0) == null) return null
    val dir = File(context.cacheDir, SAVED_IMAGE_DIR).apply { mkdirs() }
    // Older copies are no longer needed once a new one is shared.
    dir.listFiles()?.filter { it.name != name }?.forEach { it.delete() }
    File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return Uri.Builder().scheme("content").authority(authority).appendPath(name).build()
}

/**
 * Read-only access to the shared picture copies in the cache. The integrator registers it in the manifest:
 * `<provider android:name=".SavedImageProvider" android:authorities="${applicationId}.savedimages"
 * android:exported="false" android:grantUriPermissions="true"/>`.
 */
class SavedImageProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File {
        val context = context ?: throw FileNotFoundException()
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        if (uri.pathSegments.size != 1 || !sharedName.matches(name)) throw FileNotFoundException()
        val file = File(File(context.cacheDir, SAVED_IMAGE_DIR), name)
        if (!file.isFile) throw FileNotFoundException()
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("只读")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/png"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                       sortOrder: String?): Cursor {
        val file = file(uri)
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply { addRow(arrayOf<Any>(file.name, file.length())) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

/** Opens the system share sheet for [uri]. */
internal fun sharePicture(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "分享图片")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
}

/** The save panel as a full-screen dialog, for a comment row. */
@Composable
internal fun SavePanelDialog(card: SaveCard, dismiss: () -> Unit) {
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { SavePanelContent(card, dismiss) }
    }
}

/** "save:dynamic:<id>": the save panel for a dynamic, as its own page. */
@Composable
fun SavePanelPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val id = route.removePrefix("save:dynamic:").takeIf { route.startsWith("save:dynamic:") && validDynamicId(it) }
    if (id == null) {
        Column(Modifier.fillMaxSize()) {
            Heading("保存为图片", back)
            Text("无效的动态编号", Modifier.padding(20.dp))
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Heading("保存为图片", back)
        Load(id, { app.api.guest { dynamic(id) } }) { post ->
            SavePanelContent(remember(post) { dynamicSaveCard(post) }, back, heading = false)
        }
    }
}

/** Preview of the picture and 关闭 / 隐藏二维码 / 分享 / 保存. */
@Composable
internal fun SavePanelContent(card: SaveCard, close: () -> Unit, heading: Boolean = true) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var footer by remember(card) { mutableStateOf(true) }
    var images by remember(card) { mutableStateOf<Map<String, Bitmap>?>(null) }
    var picture by remember(card) { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember(card) { mutableStateOf<String?>(null) }
    LaunchedEffect(card) {
        images = withContext(Dispatchers.IO) { loadSaveImages(saveImageUrls(card)) }
    }
    LaunchedEffect(card, footer, images) {
        val loaded = images ?: return@LaunchedEffect
        picture = withContext(Dispatchers.Default) { runCatching { renderSaveCard(card, loaded, footer) }.getOrNull() }
        if (picture == null) status = "图片生成失败"
    }
    fun share(bitmap: Bitmap, prefix: String = "") {
        busy = true
        scope.launch {
            val uri = withContext(Dispatchers.IO) { runCatching { shareCopy(app, bitmap) }.getOrNull() }
            busy = false
            if (uri == null) status = prefix + "当前版本无法分享图片"
            else {
                status = prefix.ifEmpty { null }
                runCatching { sharePicture(app, uri) }.onFailure { status = "未找到可分享的应用" }
            }
        }
    }
    fun save(bitmap: Bitmap) {
        if (!gallerySaveAllowed()) {
            // API 24–28: the gallery needs WRITE_EXTERNAL_STORAGE, which the app does not request.
            share(bitmap, "Android 10 以下保存到相册需要存储权限，已改为分享。")
            return
        }
        busy = true
        scope.launch {
            val name = saveFileName(card)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToGallery(app, bitmap, name)
                    else throw IOException("无法写入相册")
                }
            }
            busy = false
            result.onSuccess { status = "已保存到相册 Pictures/PiliPlus"; app.note("已保存到相册") }
                .onFailure { status = "保存失败：" + (it.message?.takeIf { m -> m.isNotBlank() } ?: "无法写入相册") }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (heading) Heading("保存为图片", close)
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
            contentAlignment = Alignment.TopCenter) {
            val shown = picture
            if (shown == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Image(shown.asImageBitmap(), "${card.itemType}图片预览",
                Modifier.widthIn(max = 480.dp).fillMaxWidth(), contentScale = ContentScale.FillWidth)
        }
        status?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            OutlinedButton(close) { Text("关闭") }
            OutlinedButton({ footer = !footer }, enabled = !busy) { Text(if (footer) "隐藏二维码" else "显示二维码") }
            val ready = picture
            OutlinedButton({ ready?.let { share(it) } }, enabled = ready != null && !busy) { Text("分享") }
            Button({ ready?.let { save(it) } }, enabled = ready != null && !busy) { Text("保存") }
        }
    }
}
