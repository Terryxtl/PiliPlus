package com.example.piliplus.nativeapp

internal class BackupError(message: String) : java.io.IOException(message)

internal fun requireBackup(valid: Boolean, message: String = "备份数据损坏或不完整") {
    if (!valid) throw BackupError(message)
}

internal data class BackupSelection(
    val settings: Boolean = true,
    val shelves: Set<Shelf> = BACKUP_SHELVES.toSet(),
    val extras: Set<Extra> = emptySet()
) {
    fun filter(data: Backup) = data.copy(
        prefs = if (settings) data.prefs else emptyMap(),
        library = data.library.filterKeys { it in shelves && it in BACKUP_SHELVES },
        extras = data.extras.only(extras),
        localPaths = null
    )

    fun toggle(extra: Extra) = copy(extras = if (extra in extras) extras - extra else extras + extra)
    fun toggle(shelf: Shelf) = copy(shelves = if (shelf in shelves) shelves - shelf else shelves + shelf)
}

internal data class LocalPaths(val owner: Long, val paths: Map<String, String>)

internal fun PiliApp.restorePreview(owner: Long, incoming: Backup): Backup = synchronized(library) {
    val snapshot = collectTransfer(owner, incoming.extras.kinds())
    if (Shelf.HISTORY !in incoming.library) snapshot
    else snapshot.copy(localPaths = LocalPaths(owner, library.interactivePaths(owner)))
}

internal enum class RestoreMode { MERGE, REPLACE }

internal data class Migration(
    val data: Backup,
    val source: String,
    val upstream: Boolean = false,
    val notices: List<String> = emptyList(),
    val preservedSettings: Set<String> = emptySet()
)

/** Merge updates matching keys and IDs. Imported rows are newest first, just like Library.list. */
internal fun Migration.plan(before: Backup, selection: BackupSelection, mode: RestoreMode): Backup {
    val incoming = selection.filter(data)
    val histories = incoming.library[Shelf.HISTORY]
    val local = if (histories == null) null else before.localPaths?.let { snapshot ->
        // An imported row cannot identify an interactive branch. Keep untouched local branches only.
        val replaced = histories.mapTo(HashSet()) { it.entry.id }
        snapshot.copy(paths = if (mode == RestoreMode.REPLACE) emptyMap() else snapshot.paths - replaced)
    }
    return incoming.copy(
        localPaths = local,
        extras = if (mode == RestoreMode.MERGE) incoming.extras.mergedWith(before.extras) else incoming.extras,
        prefs = incoming.prefs.mapValues { (file, values) ->
            var old = before.prefs[file].orEmpty()
            if (file == "settings") {
                // Old exports lack the newer keys which take priority in the readers.
                if ("appRcmd" in values && SOURCE_PREF !in values) old = old - SOURCE_PREF
                if ("videoPlayOrder" !in values && ("autoNext" in values || values["videoListCycle"] == true))
                    old = old - "videoPlayOrder" - "videoListCycle"
            }
            when {
                mode == RestoreMode.MERGE -> old + values
                upstream -> old.filterKeys { it !in migratedKeys(file) ||
                    file == "settings" && it in preservedSettings } + values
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

internal fun Backup.hasContent() = prefs.isNotEmpty() || library.isNotEmpty() || extras.kinds().isNotEmpty()

internal fun Backup.scopeOf(target: Backup) = copy(
    prefs = prefs.filterKeys { it in target.prefs },
    library = library.filterKeys { it in target.library },
    extras = extras.only(target.extras.kinds()),
    localPaths = localPaths.takeIf { Shelf.HISTORY in target.library }
)

internal fun PiliApp.applyBackup(
    backup: Backup,
    expected: Backup?,
    owner: Long = 0,
    afterSettings: () -> Unit = {}
) = synchronized(library) {
    synchronized(MyReplies) {
        requireBackup(owner >= 0 && backup.prefs.keys.all { it in BACKUP_PREFS } &&
            backup.library.keys.all { it in BACKUP_SHELVES })
        recoverRestore()
        val before = collectTransfer(owner, backup.extras.kinds())
        if (backup.localPaths != null) {
            requireBackup(Shelf.HISTORY in backup.library && backup.localPaths.owner == owner)
            requireBackup(expected?.localPaths == LocalPaths(owner, library.interactivePaths(owner)),
                "预览后互动视频进度已变化，请重新导入")
        }
        if (expected != null) {
            requireBackup(backup.prefs.keys.all { before.prefs[it] == expected.prefs[it] } &&
                backup.library.keys.all { before.library[it] == expected.library[it] } &&
                before.extras == expected.extras.only(backup.extras.kinds()),
                "预览后本机数据已变化，请重新导入")
        }
        val font = backup.extras.font?.bytes?.let { loadBackupFont(it) }
        val changes = preferencePatch(backup, before, owner)
        prepareRestore(changes)
        try {
            library.backupTransaction {
                for ((shelf, items) in backup.library) {
                    library.remove(shelf, owner = owner)
                    for (item in items.asReversed()) library.put(shelf, item.entry, item.progress, owner)
                }
                backup.localPaths?.paths?.forEach { (id, path) -> library.saveInteractive(owner, id, path) }
                backup.extras.font?.let { library.writeSlot(BackupSlot.FONT, it.bytes) }
                writePreferences(changes)
                afterSettings()
                library.writeSlot(BackupSlot.UNDO, null)
            }
        } catch (failure: Throwable) {
            val rolledBack = runCatching { recoverRestore() }.getOrDefault(false)
            throw BackupError(if (rolledBack) "恢复失败，已回滚本次更改"
                else "未能确认恢复结果，请检查存储空间并重启应用以重试回滚")
        }
        if ("danmaku_block" in changes) danmakuBlock.reloadAfterRestore()
        if (backup.extras.font != null) backupTypeface.value = font
    }
}
