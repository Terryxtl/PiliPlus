package com.example.piliplus.nativeapp

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.execSQL
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

internal enum class BackupSlot { UNDO, FONT }

// Keep each blob well below the framework driver's CursorWindow limit. The bundled
// driver and the test driver both use the same connection as Library.backupTransaction.
internal fun Library.readSlot(slot: BackupSlot): ByteArray? = backupDatabase { db ->
    db.execSQL("CREATE TABLE IF NOT EXISTS restore_data(slot TEXT, seq INTEGER, bytes BLOB, PRIMARY KEY(slot,seq))")
    db.prepare("SELECT seq,bytes FROM restore_data WHERE slot=? ORDER BY seq").use { s ->
        s.bindText(1, slot.name)
        if (!s.step()) return@use null
        val output = ByteArrayOutputStream()
        var index = 0L
        do {
            requireBackup(s.getLong(0) == index++)
            output.write(s.getBlob(1))
        } while (s.step())
        output.toByteArray()
    }
}

/** Called only inside backupTransaction, after readSlot has initialized the table. */
internal fun Library.writeSlot(slot: BackupSlot, bytes: ByteArray?) = backupDatabase { db ->
    db.prepare("DELETE FROM restore_data WHERE slot=?").use {
        it.bindText(1, slot.name)
        it.step()
    }
    if (bytes != null) {
        val chunk = 256 * 1024
        for (offset in bytes.indices step chunk) {
            db.prepare("INSERT INTO restore_data VALUES(?,?,?)").use {
                it.bindText(1, slot.name)
                it.bindLong(2, (offset / chunk).toLong())
                it.bindBlob(3, bytes.copyOfRange(offset, minOf(offset + chunk, bytes.size)))
                it.step()
            }
        }
    }
    Unit
}

internal typealias PreferencePatch = Map<String, Map<String, Any?>>

internal fun PiliApp.preferencePatch(backup: Backup, before: Backup, owner: Long): PreferencePatch {
    val changes = linkedMapOf<String, MutableMap<String, Any?>>()
    fun put(file: String, key: String, value: Any?) {
        changes.getOrPut(file) { linkedMapOf() }[key] = value
    }
    for ((file, values) in backup.prefs) {
        val old = before.prefs[file].orEmpty()
        for (key in old.keys + values.keys) {
            if (backupKeyAllowed(key) && values[key] != old[key]) put(file, key, values[key])
        }
    }
    backup.extras.blocks?.let { rows ->
        put(feedbackFile(owner), PREF_RCMD_BLOCKED_UPS, rows.map { it.encode() }.toSet())
    }
    backup.extras.replies?.let { put(MyReplies.FILE, MyReplies.KEY, MyReplies.encode(it)) }
    return changes
}

private fun PiliApp.preimage(patch: PreferencePatch): ByteArray {
    val doc = JSONObject()
    for ((file, changes) in patch) {
        val prefs = getSharedPreferences(file, Context.MODE_PRIVATE).all
        val group = JSONObject()
        for (key in changes.keys) {
            val old = prefs[key]
            group.put(key, if (old == null) JSONObject.NULL else prefValue(old) ?: throw BackupError("无法保留旧设置"))
        }
        doc.put(file, group)
    }
    return doc.toString().toByteArray()
}

private fun decodePreimage(bytes: ByteArray): PreferencePatch {
    val doc = JSONObject(String(bytes, Charsets.UTF_8))
    return doc.keys().asSequence().associateWith { file ->
        val group = doc.getJSONObject(file)
        group.keys().asSequence().associateWith { key ->
            requireBackup(when (file) {
                MyReplies.FILE -> key == MyReplies.KEY
                in BACKUP_PREFS -> backupKeyAllowed(key) || file == "settings" && key == PREF_RCMD_BLOCKED_UPS
                else -> file.matches(Regex("feedback_[1-9][0-9]{0,18}")) && key == PREF_RCMD_BLOCKED_UPS
            })
            if (group.isNull(key)) null else readPrefValue(group.getJSONObject(key)) ?: throw BackupError("回滚数据损坏")
        }
    }
}

@Suppress("UNCHECKED_CAST")
internal fun PiliApp.writePreferences(changes: PreferencePatch) {
    for ((file, values) in changes) {
        val editor = getSharedPreferences(file, Context.MODE_PRIVATE).edit()
        for ((key, value) in values) when (value) {
            null -> editor.remove(key)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value as Set<String>)
            else -> throw BackupError("设置类型不受支持")
        }
        requireBackup(editor.commit(), "保存设置失败，请检查剩余空间")
    }
    // commit() syncs the XML itself. Also persist directory changes (including
    // SharedPreferences' .bak removal) before removing the SQLite undo record.
    val directory = dataDir.resolve("shared_prefs")
    if (changes.isNotEmpty() && directory.isDirectory) {
        // Some Java-backed Os implementations reject directory descriptors.
        // In that case use the NIO channel on API 26+, still requiring a successful sync.
        val fd = try {
            Os.open(directory.path, OsConstants.O_RDONLY, 0)
        } catch (error: android.system.ErrnoException) {
            if (Build.VERSION.SDK_INT < 26) throw error
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
            return
        }
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
}

internal fun PiliApp.prepareRestore(changes: PreferencePatch) {
    val undo = preimage(changes)
    library.backupTransaction { library.writeSlot(BackupSlot.UNDO, undo) }
}

/**
 * An UNDO row survives exactly when the shelf/font transaction did not commit.
 * Replaying absolute original values is idempotent even if recovery itself dies.
 */
internal fun PiliApp.recoverRestore(): Boolean = synchronized(library) {
    val undo = library.readSlot(BackupSlot.UNDO) ?: return@synchronized false
    writePreferences(decodePreimage(undo))
    library.backupTransaction { library.writeSlot(BackupSlot.UNDO, null) }
    true
}
