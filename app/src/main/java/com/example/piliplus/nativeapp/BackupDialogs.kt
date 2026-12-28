package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
private fun BackupCheck(label: String, checked: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) { toggle() }
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null)
        Spacer(Modifier.width(10.dp))
        Text(label)
    }
}

@Composable
internal fun ExportOptions(
    selection: BackupSelection,
    dismiss: () -> Unit,
    save: (BackupSelection) -> Unit
) {
    var choice by remember { mutableStateOf(selection) }
    AlertDialog(dismiss, title = { Text("选择备份内容") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            BackupCheck("本机设置", choice.settings) { choice = choice.copy(settings = !choice.settings) }
            BACKUP_SHELVES.forEach { shelf ->
                BackupCheck(shelf.label, shelf in choice.shelves) { choice = choice.toggle(shelf) }
            }
            Text("本地文件和 WebDAV 共用这组选项。备份为明文，请妥善保管。")
        }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ save(choice) }, enabled = choice.settings || choice.shelves.isNotEmpty()) { Text("确定") } })
}

@Composable
internal fun RestorePreview(
    migration: Migration,
    before: Backup,
    title: String,
    busy: Boolean,
    dismiss: () -> Unit,
    apply: (Backup) -> Unit
) {
    val data = migration.data
    var selection by remember { mutableStateOf(BackupSelection(data.prefs.isNotEmpty(), data.library.keys)) }
    var mode by remember { mutableStateOf(RestoreMode.MERGE) }
    val planned = remember(selection, mode) { migration.plan(before, selection, mode) }
    AlertDialog({ if (!busy) dismiss() }, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(migration.source, style = MaterialTheme.typography.titleSmall)
            if (data.created > 0) Text(backupSummary(data).substringBefore('\n'))
            migration.notices.forEach { Text(it, color = MaterialTheme.colorScheme.tertiary) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterChip(mode == RestoreMode.MERGE, { mode = RestoreMode.MERGE }, enabled = !busy, label = { Text("合并") })
                FilterChip(mode == RestoreMode.REPLACE, { mode = RestoreMode.REPLACE }, enabled = !busy, label = { Text("覆盖") })
            }
            Text(when {
                mode == RestoreMode.MERGE -> "保留本机独有内容，同名设置和相同编号以备份为准。"
                migration.upstream -> "覆盖所选分类。仅重置可迁移的设置项，保留原生独有设置。"
                else -> "覆盖所选分类，未在备份中的旧内容将被删除。"
            })
            if (data.prefs.isNotEmpty()) {
                val old = data.prefs.keys.sumOf { before.prefs[it].orEmpty().size }
                BackupCheck("设置 ${data.settingCount} 项 · 本机 $old → ${if (selection.settings) planned.settingCount else old}",
                    selection.settings) { if (!busy) selection = selection.copy(settings = !selection.settings) }
            }
            for ((shelf, items) in data.library) {
                val old = before.library[shelf].orEmpty().size
                val total = planned.library[shelf]?.size ?: old
                BackupCheck("${shelf.label} ${items.size} 条 · 本机 $old → $total", shelf in selection.shelves) {
                    if (!busy) selection = selection.toggle(shelf)
                }
            }
            if (Shelf.QUERY in data.library) Text("搜索历史最多保留 30 条。")
            Text("登录账号、离线缓存和 WebDAV 配置不受影响。")
        }
    }, dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            TextButton({ apply(planned) }, enabled = !busy && (planned.prefs.isNotEmpty() || planned.library.isNotEmpty())) {
                Text(if (busy) "恢复中…" else "恢复")
            }
        })
}

@Composable
internal fun ImportText(dismiss: () -> Unit, preview: (ByteArray) -> Unit) {
    var json by remember { mutableStateOf("") }
    AlertDialog(dismiss, title = { Text("输入设置") }, text = {
        OutlinedTextField(json, { json = it }, label = { Text("输入或粘贴 JSON") }, minLines = 3, maxLines = 8)
    }, dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ preview(json.toByteArray()) }, enabled = json.isNotBlank()) { Text("预览") } })
}
