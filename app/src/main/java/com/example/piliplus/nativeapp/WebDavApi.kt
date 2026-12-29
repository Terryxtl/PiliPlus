package com.example.piliplus.nativeapp

import android.content.Context
import android.content.SharedPreferences
import android.util.Xml
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit

// WebDAV backup (upstream lib/pages/webdav): one JSON file per device type in <目录>/PiliPlus/.
// Native and upstream files have separate names. Restore previews default to merging.

internal const val WEBDAV_APP_FOLDER = "PiliPlus"
internal const val BACKUP_FORMAT = "piliplus-native-backup"
private const val MAX_BACKUP_BYTES = 16L * 1024 * 1024

data class WebDavConfig(val uri: String = "", val user: String = "", val password: String = "", val directory: String = "/")

/** Kept in its own private prefs file, never in a backup, never logged. */
internal class WebDavStore(private val prefs: SharedPreferences) {
    fun load() = WebDavConfig(prefs.getString(URI, "").orEmpty(), prefs.getString(USER, "").orEmpty(),
        prefs.getString(PASSWORD, "").orEmpty(), prefs.getString(DIRECTORY, "/").orEmpty().ifEmpty { "/" })

    fun save(config: WebDavConfig) {
        prefs.edit().putString(URI, config.uri.trim()).putString(USER, config.user)
            .putString(PASSWORD, config.password).putString(DIRECTORY, config.directory.trim()).apply()
    }

    private companion object {
        const val URI = "uri"
        const val USER = "user"
        const val PASSWORD = "password"
        const val DIRECTORY = "directory"
    }
}

private val webDavStores = WeakHashMap<Context, WebDavStore>()

internal val PiliApp.webDavStore: WebDavStore
    get() = synchronized(webDavStores) {
        webDavStores.getOrPut(this) { WebDavStore(getSharedPreferences("webdav", Context.MODE_PRIVATE)) }
    }

// ---- client ----

/** Upstream uses piliplus_settings_<type>.json; this app writes its own format, so it uses its own name. */
internal fun backupFileName(tablet: Boolean) = "piliplus_native_${if (tablet) "pad" else "phone"}.json"

data class DavFile(val href: String, val modified: Long?, val size: Long?, val etag: String? = null)

internal val webDavHttp: OkHttpClient by lazy {
    OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).writeTimeout(12, TimeUnit.SECONDS)
        .build()
}

/** Splits the user's 路径 into folder names; rejects `.` and `..`. */
internal fun webDavFolders(directory: String): List<String> {
    val parts = directory.split('/', '\\').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.any { it == "." || it == ".." }) throw IOException("服务路径不能包含 . 或 ..")
    return parts
}

/** The server root the user typed. Only https, and no user name or password inside the address. */
internal fun webDavRoot(uri: String): HttpUrl {
    val url = uri.trim().toHttpUrlOrNull() ?: throw IOException("服务地址无效，请填写完整的 https:// 地址")
    if (!url.isHttps) throw IOException("服务地址需以 https:// 开头，以免密码明文传输")
    if (url.username.isNotEmpty() || url.password.isNotEmpty())
        throw IOException("服务地址里不要带用户名或密码，请填在下面的输入框")
    if (url.query != null || url.fragment != null) throw IOException("服务地址不能包含查询参数或片段")
    return url
}

internal class DavPutRejected(code: Int) : IOException(davError(code).message)

internal fun strongTag(tag: String?) = tag != null && tag.length in 2..1024 &&
    tag.first() == '"' && tag.last() == '"' && tag.drop(1).dropLast(1).all { it.code in 33..126 && it != '"' }

internal class WebDavClient(private val config: WebDavConfig, private val http: OkHttpClient = webDavHttp) {
    private val root = webDavRoot(config.uri)
    private val rootFolders = root.pathSegments.filter { it.isNotEmpty() }
    /** Folders below the root: the user's 路径, then PiliPlus. */
    private val folders = webDavFolders(config.directory) + WEBDAV_APP_FOLDER

    private fun url(segments: List<String>, folder: Boolean): HttpUrl = root.newBuilder().query(null).fragment(null)
        .encodedPath("/").apply {
            (rootFolders + segments).forEach { addPathSegment(it) }
            if (folder) addPathSegment("")
        }.build()

    fun fileUrl(name: String) = url(folders + name, false)

    /** Readable location without credentials, for the confirmation text. */
    fun target(owner: Long, name: String) = davTarget(owner, config.user, describe(name))

    fun describe(name: String) = fileUrl(name).toString()

    private fun execute(method: String, url: HttpUrl, body: RequestBody? = null, depth: String? = null,
                        condition: Pair<String, String>? = null, offset: Int? = null): Response {
        val builder = Request.Builder().url(url).method(method, body).header("Accept-Charset", "utf-8")
        if (config.user.isNotEmpty() || config.password.isNotEmpty())
            builder.header("Authorization", Credentials.basic(config.user, config.password, Charsets.UTF_8))
        if (condition != null) builder.header(condition.first, condition.second)
        if (method == "GET") builder.header("Accept-Encoding", "identity").header("Cache-Control", "no-cache")
        if (offset != null) builder.header("Range", "bytes=$offset-")
        if (depth != null) builder.header("Depth", depth)
        return http.newCall(builder.build()).execute()
    }

    /** Creates the folders below the root that are missing, as upstream mkdirAll. */
    fun prepare() {
        for (i in 1..folders.size) {
            execute("MKCOL", url(folders.take(i), true)).use { response ->
                when (response.code) {
                    200, 201, 204, 405 -> Unit // 405: already there
                    else -> throw davError(response.code, folder = true)
                }
            }
        }
    }

    /** The remote file's details, or null when there is none yet. */
    fun stat(name: String): DavFile? {
        val body = PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())
        execute("PROPFIND", fileUrl(name), body, depth = "0").use { response ->
            if (response.code == 404) return null
            if (response.code != 207 && response.code !in 200..299) throw davError(response.code)
            val text = response.body?.byteStream()?.backupBytes(512 * 1024)?.toString(Charsets.UTF_8).orEmpty()
            val target = fileUrl(name)
            val item = davResponses(text).singleOrNull { target.resolve(it.file.href) == target }
                ?: throw IOException("服务未返回目标文件的有效属性，已取消操作")
            if (item.status == 404) return null
            if (item.status !in 200..299) throw davError(item.status)
            return item.file
        }
    }

    /** Reject a race with another writer where DAV exposes a strong ETag. */
    fun uploadChecked(name: String, bytes: ByteArray, existing: DavFile?, beforePut: () -> Unit = {}) {
        val tag = existing?.etag
        val condition = when {
            existing == null -> "If-None-Match" to "*"
            strongTag(tag) -> "If-Match" to requireNotNull(tag)
            else -> {
                if (stat(name) != existing) throw davError(412)
                existing.modified?.let {
                    val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
                    format.timeZone = java.util.TimeZone.getTimeZone("GMT")
                    "If-Unmodified-Since" to format.format(java.util.Date(it))
                } ?: throw BackupError("服务未提供强 ETag 或修改时间，无法安全覆盖，请换用新路径")
            }
        }
        beforePut()
        upload(name, bytes, condition)
        if (!download(name).contentEquals(bytes)) throw IOException("服务端回读校验失败，请检查远程文件")
    }

    /** Overwrites the remote file. */
    fun upload(name: String, bytes: ByteArray, condition: Pair<String, String>? = null) {
        val body = object : RequestBody() {
            override fun contentType() = "application/json; charset=utf-8".toMediaType()
            override fun contentLength() = bytes.size.toLong()
            override fun writeTo(sink: okio.BufferedSink) { sink.write(bytes) }
            override fun isOneShot() = true
        }
        execute("PUT", fileUrl(name), body, condition = condition).use {
            if (it.code in listOf(401, 403, 404, 405, 409, 412, 413, 423, 428, 507)) throw DavPutRejected(it.code)
            if (it.code !in listOf(200, 201, 204)) throw davError(it.code)
        }
    }

    /** One bounded resume per GET. Never combine different versions or persist partial user data. */
    fun download(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val url = fileUrl(name)
        val (tag, length) = execute("GET", url).use { response ->
            if (response.code != 200) throw davError(response.code)
            val body = response.body ?: throw IOException("服务返回的备份为空")
            val length = body.contentLength()
            val tag = response.header("ETag")
            if (length > MAX_BACKUP_BYTES) throw IOException("服务上的备份文件过大")
            try {
                body.byteStream().copyBackup(out)
                if (length < 0 || out.size().toLong() == length) return out.toByteArray()
            } catch (error: IOException) {
                if (error is BackupError) throw error
            }
            if (!strongTag(tag) || out.size() <= 0 || out.size() >= length ||
                !response.header("Content-Encoding", "identity").equals("identity", true))
                throw BackupError("服务下载中断，无法安全续传，请重新下载")
            requireNotNull(tag) to length
        }
        val offset = out.size()
        execute("GET", url, condition = "If-Match" to tag, offset = offset).use { response ->
            if (response.code !in 200..299) throw davError(response.code)
            requireBackup(response.code == 206 && response.header("ETag") == tag &&
                response.header("Content-Encoding", "identity").equals("identity", true) &&
                response.header("Content-Range") == "bytes $offset-${length - 1}/$length",
                "服务续传版本或范围不一致，请重新下载")
            val body = response.body ?: throw IOException("服务返回的备份为空")
            body.byteStream().copyBackup(out)
            requireBackup(out.size().toLong() == length, "服务续传不完整，请重新下载")
        }
        return out.toByteArray()
    }

    private fun java.io.InputStream.copyBackup(out: java.io.ByteArrayOutputStream) {
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) return
            requireBackup(count > 0 && out.size() + count <= MAX_BACKUP_BYTES, "服务上的备份文件过大或读取异常")
            out.write(buffer, 0, count)
        }
    }

    private companion object {
        const val PROPFIND_BODY = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop>" +
            "<d:getlastmodified/><d:getcontentlength/><d:getetag/></d:prop></d:propfind>"
    }
}

internal fun davError(code: Int, folder: Boolean = false) = IOException(when (code) {
    401 -> "服务拒绝登录（401），请检查用户名和密码"
    403 -> "服务拒绝访问（403），请检查账号权限和路径"
    404 -> if (folder) "服务上找不到该路径（404）" else "服务上没有找到备份文件"
    409 -> "服务提示路径冲突（409），请检查上级目录是否存在"
    412 -> "服务上的备份已变化，请重新预览"
    413 -> "服务拒绝过大的备份（413），请减少备份内容"
    428 -> "服务要求更强的写入条件（428），请换用新路径"
    423 -> "服务上的文件被锁定（423），请稍后重试"
    507 -> "服务空间不足（507）"
    in 300..399 -> "服务要求跳转（$code），请填写最终的 WebDAV 地址"
    else -> "服务返回 HTTP $code"
})

private fun httpDate(value: String): Long? =
    runCatching {
        val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        format.isLenient = false
        format.timeZone = java.util.TimeZone.getTimeZone("GMT")
        format.parse(value)?.takeIf { format.format(it) == value }?.time
    }.getOrNull()

private data class DavResponse(val file: DavFile, val status: Int)

// A PROPFIND 207 can contain both a successful propstat and a 404 for missing
// properties. Never use a failed property's ETag or another resource's status.
private fun davResponses(xml: String): List<DavResponse> = runCatching {
    if (xml.contains("<!DOCTYPE", ignoreCase = true)) return emptyList()
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setInput(StringReader(xml))
    val files = mutableListOf<DavResponse>()
    var file: DavFile? = null
    var props: DavFile? = null
    var status = 200
    var propertyStatus = 200
    while (true) {
        val event = parser.next()
        if (event == XmlPullParser.END_DOCUMENT) break
        if (parser.namespace != "DAV:") continue
        if (event == XmlPullParser.START_TAG) when (parser.name) {
            "response" -> {
                require(file == null)
                file = DavFile("", null, null)
                status = 200
            }
            "href" -> if (file != null && props == null) file = file.copy(href = parser.nextText().trim())
            "propstat" -> {
                require(props == null && file != null)
                props = DavFile("", null, null)
                propertyStatus = 200
            }
            "status" -> {
                val code = parser.nextText().trim().split(' ').getOrNull(1)?.toIntOrNull() ?: error("status")
                if (props != null) propertyStatus = code else status = code
            }
            "getlastmodified" -> props = props?.copy(modified = httpDate(parser.nextText().trim()))
            "getcontentlength" -> props = props?.copy(size = parser.nextText().trim().toLongOrNull()?.takeIf { it >= 0 })
            "getetag" -> props = props?.copy(etag = parser.nextText().trim().takeIf { tag ->
                tag.length in 2..1024 && tag.all { it.code in 33..126 } && '"' !in tag.removePrefix("W/").drop(1).dropLast(1)
            })
        }
        if (event == XmlPullParser.END_TAG) when (parser.name) {
            "propstat" -> {
                if (propertyStatus in 200..299) {
                    val valid = requireNotNull(props)
                    val item = requireNotNull(file)
                    file = item.copy(modified = valid.modified ?: item.modified, size = valid.size ?: item.size,
                        etag = valid.etag ?: item.etag)
                }
                props = null
            }
            "response" -> {
                val item = requireNotNull(file)
                if (item.href.isNotEmpty()) files += DavResponse(item, status)
                file = null
            }
        }
    }
    files
}.getOrDefault(emptyList())

internal fun parsePropfind(xml: String): List<DavFile> =
    davResponses(xml).filter { it.status in 200..299 }.map { it.file }

// ---- backup content ----

/** Local settings files that go into a backup. Account rules, sent replies and the WebDAV login stay out. */
internal val BACKUP_PREFS = linkedMapOf(
    "settings" to "通用与播放设置",
    "danmaku_block" to "弹幕屏蔽",
    "sponsor_block" to "空降助手"
)

/** The local library minus 离线缓存 (imported file permissions don't move between devices). */
internal val BACKUP_SHELVES = Shelf.entries.filter { it != Shelf.LOCAL }

// "userid" keeps the SponsorBlock submitter id (sponsor_block/userID) on this device. Upstream's
// settings box also carries it and the WebDAV login; this app leaves both out of the backup.
private val sensitiveKey = Regex("cookie|token|session|csrf|access|password|passwd|secret|webdav|sessdata|mid|userid|credential|authorization|account|bilijct|refresh|authkey|apikey|privatekey|pwd",
    RegexOption.IGNORE_CASE)

internal fun knownSponsorAction(key: String) = key.startsWith("action.") &&
    SegmentCategory.entries.any { key == "action." + it.key }

/** Device proxy and credential-like keys stay out of both the legacy codec and restore journals. */
internal fun backupKeyAllowed(key: String) = key != GUEST_PROXY &&
    key != PREF_RCMD_DISLIKED && key != PREF_RCMD_BLOCKED_UPS &&
    key.isNotBlank() && key.length <= 200 &&
    (knownSponsorAction(key) || !sensitiveKey.containsMatchIn(key.filter(Char::isLetterOrDigit)))

data class BackupItem(val entry: Entry, val progress: Long)

internal data class Backup(val created: Long, val device: String, val prefs: Map<String, Map<String, Any>>,
                  val library: Map<Shelf, List<BackupItem>>, val extras: ArchiveExtras = ArchiveExtras(),
                  // Only the local preview and its undo hold this. Never read or written by archive codecs.
                  val localPaths: LocalPaths? = null) {
    val settingCount get() = prefs.values.sumOf { it.size }
}

internal fun prefValue(value: Any?): JSONObject? = when (value) {
    is Boolean -> JSONObject().put("t", "b").put("v", value)
    is Int -> JSONObject().put("t", "i").put("v", value)
    is Long -> JSONObject().put("t", "l").put("v", value)
    is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
    is String -> JSONObject().put("t", "s").put("v", value)
    is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(value.filterIsInstance<String>()))
    else -> null
}

internal fun readPrefValue(json: JSONObject): Any? {
    val v = json.opt("v") ?: return null
    return when (json.optString("t")) {
        "b" -> v as? Boolean
        "i" -> (v as? Number)?.toInt()
        "l" -> (v as? Number)?.toLong()
        "f" -> (v as? Number)?.toFloat()
        "s" -> v as? String
        "ss" -> (v as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String }.toSet() }
        else -> null
    }
}

internal fun encodeBackup(backup: Backup): String {
    val prefs = JSONObject()
    for ((file, values) in backup.prefs) {
        if (file !in BACKUP_PREFS) continue
        val json = JSONObject()
        values.forEach { (key, value) -> if (backupKeyAllowed(key)) prefValue(value)?.let { json.put(key, it) } }
        prefs.put(file, json)
    }
    val library = JSONObject()
    for ((shelf, items) in backup.library) {
        if (shelf !in BACKUP_SHELVES) continue
        library.put(shelf.name, JSONArray(items.map { (e, progress) ->
            JSONObject().put("id", e.id).put("title", e.title).put("image", e.image).put("by", e.by)
                .put("mid", e.mid).put("info", e.info).put("progress", progress)
        }))
    }
    return JSONObject().put("format", BACKUP_FORMAT).put("version", 1).put("created", backup.created)
        .put("device", backup.device).put("prefs", prefs).put("library", library).also(backup.extras::addNativeFields).toString()
}

/** Reads a backup defensively: unknown files, keys, shelves and items without an id are dropped. */
internal fun decodeBackup(text: String): Backup {
    val root = runCatching { JSONObject(text) }.getOrNull()
    if (root == null || root.optString("format") != BACKUP_FORMAT)
        throw IOException("服务上的文件不是本应用的备份，无法恢复")
    if (root.opt("version") != 1) throw IOException("服务上的备份来自更新的版本，请先升级应用")
    val prefsJson = root.obj("prefs")
    val prefs = BACKUP_PREFS.keys.filter { prefsJson.has(it) }.associateWith { file ->
        val json = prefsJson.obj(file)
        json.keys().asSequence().filter(::backupKeyAllowed).mapNotNull { key ->
            json.optJSONObject(key)?.let(::readPrefValue)?.let { key to it }
        }.toMap()
    }
    val libraryJson = root.obj("library")
    val library = BACKUP_SHELVES.filter { libraryJson.has(it.name) }.associateWith { shelf ->
        libraryJson.optJSONArray(shelf.name).objects().mapNotNull {
            val id = it.str("id").takeIf { id -> id.isNotBlank() && id.length <= 400 } ?: return@mapNotNull null
            BackupItem(Entry(id, it.str("title"), it.str("image"), it.str("by"), it.str("mid"), it.str("info")),
                it.optLong("progress").coerceAtLeast(0))
        }.distinctBy { it.entry.id }
    }
    return Backup(root.optLong("created"), root.str("device"), prefs, library)
}

/** Text for the restore confirmation: what the file holds and what it replaces. */
internal fun backupSummary(backup: Backup): String {
    val time = if (backup.created > 0)
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(java.util.Date(backup.created)) else "未知"
    val device = when (backup.device) { "pad" -> "平板"; "phone" -> "手机"; else -> "未知设备" }
    val settings = backup.prefs.entries.joinToString("、") { (file, values) -> "${BACKUP_PREFS[file]} ${values.size} 项" }
    val shelves = backup.library.entries.joinToString("、") { (shelf, items) -> "${shelf.label} ${items.size} 条" }
    return buildString {
        append("备份时间：$time（$device）\n")
        append("设置：").append(settings.ifEmpty { "无" }).append('\n')
        append("本机资料库：").append(shelves.ifEmpty { "无" }).append("\n\n")
        append("请在预览中选择合并或覆盖。登录账号、离线缓存和 WebDAV 配置不受影响。")
    }
}

// ---- reading and writing this device ----

internal fun PiliApp.isTablet() = resources.configuration.smallestScreenWidthDp >= 600

/** Collects settings and library on the calling (IO) thread. */
internal fun PiliApp.collectBackup(now: Long = System.currentTimeMillis(), owner: Long = 0): Backup = synchronized(library) {
    val prefs = BACKUP_PREFS.keys.associateWith { file ->
        getSharedPreferences(file, Context.MODE_PRIVATE).all
            .filterKeys(::backupKeyAllowed).mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    }
    val shelves = BACKUP_SHELVES.associateWith { shelf ->
        library.list(shelf, owner).map { BackupItem(it, library.progress(shelf, it.id, owner) ?: 0L) }
    }
    Backup(now, if (isTablet()) "pad" else "phone", prefs, shelves)
}

/** Backwards-compatible direct replacement entry. UI restores always provide a preview snapshot. */
internal fun PiliApp.applyBackup(backup: Backup) = applyBackup(backup, expected = null)
internal fun PiliApp.applyBackup(backup: Backup, owner: Long) = applyBackup(backup, expected = null, owner = owner)
