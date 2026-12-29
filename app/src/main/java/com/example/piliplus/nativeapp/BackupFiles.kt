package com.example.piliplus.nativeapp

import android.content.ContentResolver
import android.net.Uri
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.ZipInputStream

private const val ARCHIVE_LIMIT = 64 * 1024 * 1024
private const val FILE_LIMIT = 16 * 1024 * 1024

internal fun InputStream.backupBytes(limit: Int = FILE_LIMIT): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count == -1) return output.toByteArray()
        requireBackup(count > 0 && output.size() + count <= limit, "备份文件过大或读取异常")
        output.write(buffer, 0, count)
    }
}

internal fun ContentResolver.readBackup(uri: Uri): Migration {
    requireBackup(uri.scheme == "content", "请通过系统文件选择器打开备份")
    return readMigration(openInputStream(uri)?.use { it.backupBytes(ARCHIVE_LIMIT) }
        ?: throw BackupError("无法打开文件，请重新选择"))
}

internal enum class DocumentResult { VERIFIED, UNVERIFIED }

internal fun ContentResolver.writeBackup(uri: Uri, bytes: ByteArray): DocumentResult {
    requireBackup(uri.scheme == "content", "请通过系统文件选择器创建文件")
    openOutputStream(uri, "wt")?.use { it.write(bytes) }
        ?: throw BackupError("无法写入，请重新选择保存位置")

    // A provider can accept close() and still truncate, append or defer the write.
    // Reopen only this document under the transient grant. Never remove a failed destination.
    val same = try {
        openInputStream(uri)?.use { it.matchesBackup(bytes) }
    } catch (_: Exception) {
        null
    }
    if (same == null) return DocumentResult.UNVERIFIED
    requireBackup(same, "导出校验失败，文件内容不一致。请保留原备份并改用新文件")
    return DocumentResult.VERIFIED
}

private fun InputStream.matchesBackup(expected: ByteArray): Boolean {
    val buffer = ByteArray(8192)
    var offset = 0
    while (offset < expected.size) {
        val count = read(buffer, 0, minOf(buffer.size, expected.size - offset))
        if (count <= 0) return false
        for (i in 0 until count) if (buffer[i] != expected[offset++]) return false
    }
    return read() == -1
}

// Android JSONObject accepts comments, trailing junk and duplicate keys. Check the document
// before decoding and limit nesting before an untrusted input can exhaust the stack.
private fun JsonReader.checkValue(depth: Int) {
    requireBackup(depth < 32)
    when (peek()) {
        JsonToken.BEGIN_OBJECT -> {
            beginObject()
            val keys = hashSetOf<String>()
            while (hasNext()) {
                requireBackup(keys.add(nextName()) && keys.size <= 10000)
                checkValue(depth + 1)
            }
            endObject()
        }
        JsonToken.BEGIN_ARRAY -> {
            beginArray()
            var count = 0
            while (hasNext()) {
                requireBackup(++count <= 50000)
                checkValue(depth + 1)
            }
            endArray()
        }
        else -> skipValue()
    }
}

private fun ByteArray.checkedJson(): String {
    requireBackup(size <= FILE_LIMIT, "JSON 备份超过 16 MiB")
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this)).toString().removePrefix("\uFEFF")
    JsonReader(StringReader(text)).use {
        it.checkValue(0)
        requireBackup(it.peek() == JsonToken.END_DOCUMENT)
    }
    return text
}

private fun readArchive(bytes: ByteArray): Migration {
    // ConfigArchive writes a single disk zip without a comment. Check the end directory
    // as ZipInputStream alone accepts archives truncated after the last entry.
    val end = bytes.size - 22
    fun u16(i: Int) = (bytes[i].toInt() and 255) or ((bytes[i + 1].toInt() and 255) shl 8)
    requireBackup(end > 0 && u16(end) == 0x4b50 && u16(end + 2) == 0x0605)
    val seen = hashSetOf<String>()
    val parts = mutableMapOf<String, ByteArray>()
    var total = 0
    ZipInputStream(bytes.inputStream()).use { zip ->
        val buffer = ByteArray(8192)
        while (true) {
            val name = zip.nextEntry?.name ?: break
            requireBackup(seen.add(name) && seen.size <= 32 && '/' !in name && '\\' !in name)
            // Account data and unknown entries are counted, never retained or deserialized.
            val part = if (name in listOf("meta.json", "setting.json", "search.json", "blacklist.json", "reply.json", FONT_ENTRY)) ByteArrayOutputStream() else null
            while (true) {
                val count = zip.read(buffer)
                if (count < 0) break
                total += count
                requireBackup(total <= ARCHIVE_LIMIT && (part?.size() ?: 0) + count <= FILE_LIMIT, "解压后数据过大")
                part?.write(buffer, 0, count)
            }
            if (part != null) parts[name] = part.toByteArray()
            zip.closeEntry()
        }
    }
    requireBackup(u16(end + 10) == seen.size)
    val meta = JSONObject(parts["meta.json"]?.checkedJson() ?: throw BackupError("数据包缺少 meta.json"))
    val version = meta.opt("formatVersion") as? Int ?: throw BackupError("数据包版本无效")
    requireBackup(meta.opt("type") == "data_archive" && version ushr 16 == 1, "不支持此数据包格式或版本")
    val files = meta.optJSONArray("files")
    if (files != null) requireBackup((0 until files.length()).all { files.opt(it) in seen })
    val notes = buildList {
        if (version != 65536) add("归档次版本较新，仅迁移已识别的数据")
        if (meta.opt("appName") != "PiliPlus") add("应用名称不一致，请核对来源")
        if (parts.size != seen.size) add("已忽略账号或其他不支持的文件")
    }
    val messages = notes.toMutableList()
    fun array(name: String) = parts[name]?.let { JSONArray(it.checkedJson()) }
    val extras = readExtras(array("blacklist.json"), array("reply.json"), parts[FONT_ENTRY], messages)
    return migrateUpstream(parts["setting.json"]?.let { JSONObject(it.checkedJson()) },
        array("search.json"), messages, extras)
}

private fun checksum(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { "%02x".format(it) }

internal enum class BackupFormat { NATIVE, SETTINGS, ARCHIVE }

internal fun Backup.portableSettings() = copy(prefs = prefs.mapValues { (file, values) ->
    values.filterKeys { backupKeyAllowed(it) && nativePreferenceType(file, it) != null }
})

internal fun exportBackup(backup: Backup, format: BackupFormat): ByteArray {
    val data = backup.portableSettings()
    val bytes = when (format) {
        BackupFormat.NATIVE -> {
            val payload = encodeBackup(data)
            JSONObject().put("format", BACKUP_FORMAT).put("version", 2).put("payload", payload)
                .put("sha256", checksum(payload)).toString().toByteArray()
        }
        BackupFormat.SETTINGS -> upstreamSettings(data)
        BackupFormat.ARCHIVE -> upstreamArchive(data)
    }
    // Never overwrite a working remote backup with something we cannot import.
    readMigration(bytes)
    return bytes
}

internal fun readMigration(bytes: ByteArray): Migration {
    try {
        requireBackup(bytes.size in 1..ARCHIVE_LIMIT)
        if (bytes[0] == 0x50.toByte()) return readArchive(bytes)
        val root = JSONObject(bytes.checkedJson())
        if (!root.has("format") && !root.has("version")) return migrateUpstream(root)
        requireBackup(root.opt("format") == BACKUP_FORMAT)
        val version = root.opt("version")
        val doc = when (version) {
            1 -> root
            2 -> {
                val payload = root.opt("payload") as? String ?: throw BackupError("缺少备份内容")
                requireBackup(checksum(payload) == root.opt("sha256"), "文件校验失败，请重新选择备份")
                JSONObject(payload.toByteArray().checkedJson())
            }
            else -> throw BackupError("备份版本不受支持，请检查应用版本")
        }
        return checkedNative(doc, version == 1)
    } catch (e: BackupError) {
        throw e
    } catch (_: Exception) {
        throw BackupError("备份数据损坏或不完整")
    }
}

private fun checkedNative(doc: JSONObject, legacy: Boolean): Migration {
    val prefs = doc.getJSONObject("prefs")
    val library = doc.getJSONObject("library")
    val notes = mutableListOf<String>()
    if (legacy) notes += "旧版备份不含校验和，请核对来源"
    for (file in BACKUP_PREFS.keys) {
        if (!prefs.has(file)) continue
        val group = prefs.getJSONObject(file)
        val keys = group.keys().asSequence().toList()
        for (key in keys) {
            val type = nativePreferenceType(file, key)
            if (type == null || !backupKeyAllowed(key)) {
                group.remove(key)
                continue
            }
            val pref = group.getJSONObject(key)
            val value = pref.get("v")
            requireBackup(pref.opt("t") == type)
            // JSON may encode a whole-number float as an integer. Check the stored
            // type tag before converting, then reuse the same constraints as the editor.
            if (file == "settings") AppSettings.byKey[key]?.let { field ->
                val decoded = if (type == "f") (value as? Number)?.toFloat() else value
                requireBackup(field.valid(decoded), "设置值无效，请检查备份")
            }
            if (file == "settings" && (key == "videoPlayOrder" || key == "cachePlayOrder")) {
                requireBackup(VideoOrder.entries.any { it.name == value && (key != "cachePlayOrder" || it != VideoOrder.RELATED) })
            }
            if (file == "sponsor_block" && knownSponsorAction(key)) {
                requireBackup(SkipAction.entries.any { it.name == value }, "空降助手操作无效")
            }
            when (type) {
                "b" -> requireBackup(value is Boolean)
                "f" -> requireBackup(value is Number && value.toFloat().isFinite())
                "i" -> validateNumber(key, value as Int)
                "s" -> requireBackup(value is String)
                "ss" -> requireBackup(value is JSONArray && (0 until value.length()).all { value.opt(it) is String })
            }
        }
        if (keys.size != group.length()) {
            if (group.length() == 0) prefs.remove(file)
            notes += "已跳过敏感或不支持的设置"
        }
    }
    for (shelf in BACKUP_SHELVES) {
        if (!library.has(shelf.name)) continue
        val rows = library.getJSONArray(shelf.name)
        val ids = hashSetOf<String>()
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val id = row.get("id") as String
            requireBackup(id.isNotBlank() && id.length <= 400 && ids.add(id))
            val progress = row.opt("progress") ?: 0
            requireBackup((progress is Long && progress >= 0) || (progress is Int && progress >= 0))
            for (field in listOf("title", "image", "by", "mid", "info")) {
                requireBackup(!row.has(field) || row.opt(field) is String)
            }
        }
    }
    val extras = readExtras(
        if (doc.has("blacklist")) doc.getJSONArray("blacklist") else null,
        if (doc.has("replies")) doc.getJSONArray("replies") else null,
        if (doc.has("font")) Base64.decode(doc.get("font") as String, Base64.NO_WRAP) else null, notes)
    doc.remove("font")
    val data = decodeBackup(doc.toString()).copy(extras = extras)
    requireBackup(data.hasContent(), "未选择可恢复的内容")
    return Migration(data, if (legacy) "原生 v1" else "原生 v2 · 校验通过", notices = notes.distinct())
}
