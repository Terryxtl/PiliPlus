package com.example.piliplus.nativeapp

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

// Batch 6 · shared pieces for the online library pages: a row that can be long-pressed into
// multi-select (upstream MultiSelectController), the bar shown while selecting, and the folder
// chooser used by 复制/移动 (upstream RequestUtils.onCopyOrMove).

/**
 * A list row. A long press starts multi-select when [longClick] is given; while [selecting], a tap
 * toggles [checked]. [remove] draws a trailing delete button labelled [removeLabel].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ManageRow(
    entry: Entry, selecting: Boolean, checked: Boolean, click: () -> Unit,
    longClick: (() -> Unit)? = null, remove: (() -> Unit)? = null, removeLabel: String = "移除",
    dimmed: Boolean = false,
) {
    ListItem({
        Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (dimmed) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
    }, Modifier.combinedClickable(onLongClickLabel = if (longClick != null) "多选" else null,
        onLongClick = longClick, onClick = click),
        supportingContent = {
            val line = listOf(entry.by, entry.info).filter { it.isNotEmpty() }.joinToString(" · ")
            if (line.isNotEmpty()) Text(line, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            if (entry.image.isNotEmpty()) AsyncImage(entry.image, null,
                Modifier.size(106.dp, 66.dp).clip(RoundedCornerShape(9.dp)), contentScale = ContentScale.Crop)
        },
        trailingContent = {
            when {
                selecting -> Checkbox(checked, null)
                remove != null -> IconButton(remove) { Icon(Icons.Default.Delete, removeLabel) }
            }
        },
        colors = if (selecting && checked) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        else ListItemDefaults.colors())
}

/** Top bar while selecting: close, "已选: N", 全选 and the page's [actions]. */
@Composable
internal fun SelectionBar(count: Int, close: () -> Unit, selectAll: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(close) { Icon(Icons.Default.Close, "退出多选") }
        Text("已选: $count", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(selectAll) { Text("全选") }
        actions()
    }
}

/**
 * Picks one of the user's own folders for 复制/移动 ([copy] picks the title). [exclude] is left out
 * (the source folder). The choice only selects; the write is confirmed by the caller.
 */
@Composable
internal fun FolderPickDialog(active: Active, copy: Boolean, exclude: Long?, dismiss: () -> Unit, pick: (FavFolder) -> Unit) {
    val app = LocalApp.current
    var chosen by remember { mutableStateOf<FavFolder?>(null) }
    AlertDialog(dismiss, title = { Text(if (copy) "复制到" else "移动到") },
        text = {
            Load(active, { app.accounts.scoped(active) { favFolderAll(it) } }) { folders ->
                val shown = folders.filter { it.id != exclude }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (shown.isEmpty()) item { Text("暂无其他收藏夹") }
                    items(shown, key = { it.id }) { folder ->
                        val on = chosen?.id == folder.id
                        ListItem({ Text(folder.title) },
                            Modifier.selectable(on, role = Role.RadioButton) { chosen = folder },
                            supportingContent = { Text(listOf("${folder.count}个内容", folder.privacy).filter(String::isNotEmpty).joinToString(" · ")) },
                            leadingContent = { RadioButton(on, null) })
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ chosen?.let(pick) }, enabled = chosen != null) { Text("下一步") } })
}

/** Toggles [item] in [set]. */
internal fun <T> Set<T>.toggle(item: T): Set<T> = if (item in this) this - item else this + item
