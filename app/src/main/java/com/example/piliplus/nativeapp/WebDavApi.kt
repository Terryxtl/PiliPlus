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
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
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
    return url
}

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
    fun describe(name: String) = fileUrl(name).toString()

    private fun execute(method: String, url: HttpUrl, body: RequestBody? = null, depth: String? = null,
                        condition: Pair<String, String>? = null): Response {
        val builder = Request.Builder().url(url).method(method, body).header("Accept-Charset", "utf-8")
        if (config.user.isNotEmpty() || config.password.isNotEmpty())
            builder.header("Authorization", Credentials.basic(config.user, config.password, Charsets.UTF_8))
        if (condition != null) builder.header(condition.first, condition.second)
        if (depth != null) builder.header("Depth", depth)
        return http.newCall(builder.build()).execute()
    }

    /** Creates the folders below the root that are missing, as upstream mkdirAll. */
    fun prepare() {
        for (i in 1..folders.size) {
            execute("MKCOL", url(folders.take(i), true)).use { response ->
                when (response.code) {
                    in 200..299, 301, 405 -> Unit // 405: already there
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
            return parsePropfind(text).firstOrNull() ?: DavFile(name, null, null)
        }
    }

    /** Reject a race with another writer where DAV exposes a strong ETag. */
    fun uploadChecked(name: String, bytes: ByteArray, existing: DavFile?) {
        val tag = existing?.etag
        val condition = when {
            existing == null -> "If-None-Match" to "*"
            tag != null && tag.startsWith('"') && tag.endsWith('"') -> "If-Match" to tag
            else -> {
                if (stat(name) != existing) throw davError(412)
                null
            }
        }
        upload(name, bytes, condition)
        if (!download(name).contentEquals(bytes)) throw IOException("服务端回读校验失败，请检查远程文件")
    }

    /** Overwrites the remote file. */
    fun upload(name: String, bytes: ByteArray, condition: Pair<String, String>? = null) {
        execute("PUT", fileUrl(name), bytes.toRequestBody("application/json; charset=utf-8".toMediaType()), condition = condition).use {
            if (!it.isSuccessful) throw davError(it.code)
        }
    }

    fun download(name: String): ByteArray {
        execute("GET", fileUrl(name)).use { response ->
            if (!response.isSuccessful) throw davError(response.code)
            val body = response.body ?: throw IOException("服务返回的备份为空")
            if (body.contentLength() > MAX_BACKUP_BYTES) throw IOException("服务上的备份文件过大")
            val bytes = body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_BACKUP_BYTES) throw IOException("服务上的备份文件过大")
                }
                out.toByteArray()
            }
            return bytes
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
    423 -> "服务上的文件被锁定（423），请稍后重试"
    507 -> "服务空间不足（507）"
    in 300..399 -> "服务要求跳转（$code），请填写最终的 WebDAV 地址"
    else -> "服务返回 HTTP $code"
})

private fun httpDate(value: String): Long? =
    runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(value)?.time }.getOrNull()

/** Entries of a PROPFIND multistatus. Entries without an href are dropped. */
internal fun parsePropfind(xml: String): List<DavFile> {
    val files = mutableListOf<DavFile>()
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setInput(StringReader(xml))
    var href = ""
    var modified: Long? = null
    var size: Long? = null
    var etag: String? = null
    val text = StringBuilder()
    runCatching {
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    text.setLength(0)
                    if (parser.name == "response") { href = ""; modified = null; size = null; etag = null }
                }
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.END_TAG -> {
                    val value = text.toString().trim()
                    when (parser.name) {
                        "href" -> href = value
                        "getlastmodified" -> modified = httpDate(value)
                        "getetag" -> etag = value.takeIf { it.all { c -> c.code in 32..126 } }
                        "getcontentlength" -> size = value.toLongOrNull()
                        "response" -> if (href.isNotEmpty()) files += DavFile(href, modified, size, etag)
                    }
                    text.setLength(0)
                }
                XmlPullParser.END_DOCUMENT -> break
            }
        }
    }
    return files
}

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

/** Keys that look like account or credential data never leave or enter the device through a backup. */
internal fun backupKeyAllowed(key: String) = key != PREF_RCMD_DISLIKED && key != PREF_RCMD_BLOCKED_UPS &&
    key.isNotBlank() && key.length <= 200 && !sensitiveKey.containsMatchIn(key.filter(Char::isLetterOrDigit))

data class BackupItem(val entry: Entry, val progress: Long)

data class Backup(val created: Long, val device: String, val prefs: Map<String, Map<String, Any>>,
                  val library: Map<Shelf, List<BackupItem>>) {
    val settingCount get() = prefs.values.sumOf { it.size }
}

private fun prefValue(value: Any?): JSONObject? = when (value) {
    is Boolean -> JSONObject().put("t", "b").put("v", value)
    is Int -> JSONObject().put("t", "i").put("v", value)
    is Long -> JSONObject().put("t", "l").put("v", value)
    is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
    is String -> JSONObject().put("t", "s").put("v", value)
    is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(value.filterIsInstance<String>()))
    else -> null
}

private fun readPrefValue(json: JSONObject): Any? {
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
        .put("device", backup.device).put("prefs", prefs).put("library", library).toString()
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
