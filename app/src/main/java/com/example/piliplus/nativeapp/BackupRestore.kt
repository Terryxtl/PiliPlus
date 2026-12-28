package com.example.piliplus.nativeapp

import android.content.Context
import android.content.SharedPreferences

internal class BackupError(message: String) : java.io.IOException(message)

internal fun requireBackup(valid: Boolean, message: String = "备份数据损坏或不完整") {
    if (!valid) throw BackupError(message)
}

internal data class BackupSelection(
    val settings: Boolean = true,
    val shelves: Set<Shelf> = BACKUP_SHELVES.toSet()
) {
    fun filter(data: Backup) = data.copy(
        prefs = if (settings) data.prefs else emptyMap(),
        library = data.library.filterKeys { it in shelves && it in BACKUP_SHELVES }
    )

    fun toggle(shelf: Shelf) = copy(shelves = if (shelf in shelves) shelves - shelf else shelves + shelf)
}

internal enum class RestoreMode { MERGE, REPLACE }

internal data class Migration(
    val data: Backup,
    val source: String,
    val upstream: Boolean = false,
    val notices: List<String> = emptyList()
)

/** Merge updates matching keys and IDs. Imported rows are newest first, just like Library.list. */
internal fun Migration.plan(before: Backup, selection: BackupSelection, mode: RestoreMode): Backup {
    val incoming = selection.filter(data)
    return incoming.copy(
        prefs = incoming.prefs.mapValues { (file, values) ->
            val previous = before.prefs[file].orEmpty()
            val old = if (file == "settings" && "autoNext" in values && "videoPlayOrder" !in values)
                previous - "videoPlayOrder" - "videoListCycle" else previous
            when {
                mode == RestoreMode.MERGE -> old + values
                upstream -> old.filterKeys { it !in migratedKeys(file) } + values
                else -> old.filterKeys { nativePreferenceType(file, it) == null } + values
            }
        },
        library = incoming.library.mapValues { (shelf, items) ->
            val rows = if (mode == RestoreMode.REPLACE) items
                else (items + before.library[shelf].orEmpty()).distinctBy { it.entry.id }
            if (shelf == Shelf.QUERY) rows.take(30) else rows
        }
    )
}

@Suppress("UNCHECKED_CAST")
private fun SharedPreferences.replaceBackupValues(values: Map<String, Any>) {
    val editor = edit()
    all.keys.filter(::backupKeyAllowed).forEach { editor.remove(it) }
    for ((key, value) in values) {
        if (!backupKeyAllowed(key)) continue
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value as Set<String>)
            else -> throw BackupError("设置类型不受支持")
        }
    }
    requireBackup(editor.commit(), "保存设置失败，请检查剩余空间")
}

/** Hold the Library monitor across preview validation, SQLite changes and compensating commits.
 * SharedPreferences can change its in-memory map even when commit() returns false.
 */
internal fun PiliApp.applyBackup(
    backup: Backup,
    expected: Backup?,
    owner: Long = 0,
    afterSettings: () -> Unit = {}
) = synchronized(library) {
    requireBackup(backup.prefs.keys.all { it in BACKUP_PREFS } && backup.library.keys.all { it in BACKUP_SHELVES })
    val before = collectBackup(owner = owner)
    if (expected != null) {
        requireBackup(backup.prefs.keys.all { before.prefs[it] == expected.prefs[it] } &&
            backup.library.keys.all { before.library[it] == expected.library[it] },
            "预览后本机数据已变化，请重新导入")
    }
    val touched = mutableListOf<String>()
    try {
        library.backupTransaction {
            for ((shelf, items) in backup.library) {
                library.remove(shelf, owner = owner)
                for (item in items.asReversed()) library.put(shelf, item.entry, item.progress, owner)
            }
            for ((file, values) in backup.prefs) {
                touched += file
                getSharedPreferences(file, Context.MODE_PRIVATE).replaceBackupValues(values)
            }
            afterSettings()
        }
    } catch (failure: Throwable) {
        var incomplete = failure.suppressed.isNotEmpty()
        for (file in touched.asReversed()) {
            try {
                getSharedPreferences(file, Context.MODE_PRIVATE).replaceBackupValues(before.prefs.getValue(file))
            } catch (_: Exception) {
                incomplete = true
            }
        }
        throw BackupError(if (incomplete) "恢复失败，部分数据未能回滚，请检查存储空间和本机数据"
            else "恢复失败，已回滚本次更改")
    }
}
