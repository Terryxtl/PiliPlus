package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Batch 6 · 在线稍后再看. Upstream lib/pages/later (tabs 全部/未看完 with counts, 最近/最早添加,
// 清空失效/看完/全部, multi-select 复制/移动/删除) and later_search (keyword within the current tab).
// Route account:LATER via OnlineShelf. Every write goes through ConfirmWrite.

private sealed interface LaterWrite {
    data class Remove(val items: List<LaterItem>) : LaterWrite
    data class Clear(val type: Int?) : LaterWrite
    data class Copy(val copy: Boolean, val target: FavFolder, val items: List<LaterItem>) : LaterWrite
}

@Composable
internal fun LaterHome(active: Active, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    var view by rememberSaveable { mutableIntStateOf(0) }
    var asc by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var counts by remember { mutableStateOf(mapOf<LaterView, Int>()) }
    val views = LaterView.entries
    val current = views[view.coerceIn(views.indices)]
    Column(Modifier.fillMaxSize()) {
        key(current, asc, query, revision) {
            var items by remember { mutableStateOf(emptyList<LaterItem>()) }
            var page by remember { mutableIntStateOf(1) }
            var more by remember { mutableStateOf(true) }
            var loading by remember { mutableStateOf(true) }
            var error by remember { mutableStateOf<String?>(null) }
            var attempt by remember { mutableIntStateOf(0) }
            var selecting by remember { mutableStateOf(false) }
            var checked by remember { mutableStateOf(emptySet<Long>()) }
            var picking by remember { mutableStateOf<Boolean?>(null) }
            var write by remember { mutableStateOf<LaterWrite?>(null) }
            var sortMenu by remember { mutableStateOf(false) }
            var clearMenu by remember { mutableStateOf(false) }
            LaunchedEffect(attempt) {
                if (!more) return@LaunchedEffect
                val wanted = page
                withContext(Dispatchers.Main.immediate) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            app.accounts.scoped(active) {
                                laterPage(it, wanted, current, asc, query, active.profile.webKey)
                            }
                        }
                    }
                    result.onSuccess { batch ->
                        items = (items + batch.items).distinctBy { it.aid }
                        more = batch.more
                        page = wanted + 1
                        if (query.isEmpty() && batch.count >= 0) counts = counts + (current to batch.count)
                    }.onFailure { error = it.readable() }
                    loading = false
                }
            }
            BackHandler(selecting) { selecting = false; checked = emptySet() }
            fun chosen() = items.filter { it.aid in checked }
            fun drop(gone: Collection<Long>) {
                items = items.filterNot { it.aid in gone }
                counts[current]?.let { counts = counts + (current to (it - gone.size).coerceAtLeast(0)) }
                checked = emptySet()
                selecting = false
            }

            if (selecting) SelectionBar(checked.size, { selecting = false; checked = emptySet() },
                { checked = items.map { it.aid }.toSet() }) {
                TextButton({ picking = true }, enabled = checked.isNotEmpty()) { Text("复制") }
                TextButton({ picking = false }, enabled = checked.isNotEmpty()) { Text("移动") }
                TextButton({ write = LaterWrite.Remove(chosen()) }, enabled = checked.isNotEmpty()) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            } else Heading("在线稍后再看", back) {
                TextButton({ selecting = true }, enabled = items.isNotEmpty()) { Text("多选") }
                Box {
                    TextButton({ sortMenu = true }) { Text(if (asc) "最早添加" else "最近添加") }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        DropdownMenuItem({ Text("最近添加") }, { sortMenu = false; asc = false })
                        DropdownMenuItem({ Text("最早添加") }, { sortMenu = false; asc = true })
                    }
                }
                Box {
                    TextButton({ clearMenu = true }) { Text("清空") }
                    DropdownMenu(clearMenu, { clearMenu = false }) {
                        DropdownMenuItem({ Text("清空失效") }, { clearMenu = false; write = LaterWrite.Clear(1) })
                        DropdownMenuItem({ Text("清空看完") }, { clearMenu = false; write = LaterWrite.Clear(2) })
                        DropdownMenuItem({ Text("清空全部") }, { clearMenu = false; write = LaterWrite.Clear(null) })
                    }
                }
                IconButton({ revision++ }) { Icon(Icons.Default.Refresh, "刷新在线列表") }
            }
            ContentWidth(Modifier.fillMaxWidth().weight(1f)) { Column(Modifier.fillMaxSize()) {
                Choices(views.map { v -> v.label + (counts[v]?.let { "($it)" } ?: "") }, view) {
                    if (it != view) { view = it; selecting = false }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                    OutlinedTextField(input, { input = it.take(90) }, Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("搜索视频") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { query = input.trim() }))
                    TextButton({ query = input.trim() }) { Text("搜索") }
                    if (!selecting) CloudPlaylistButton(active, CloudSource.Later(current, asc, query), open)
                }
                val visibleItems = items
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(visibleItems, key = { it.aid }) { item ->
                        ManageRow(item.entry, selecting, item.aid in checked,
                            click = {
                                when {
                                    selecting -> checked = checked.toggle(item.aid)
                                    item.entry.id.isNotEmpty() -> open(item.entry.id)
                                    else -> app.note("该视频暂时无法打开")
                                }
                            },
                            longClick = if (!selecting) ({ selecting = true; checked = setOf(item.aid) }) else null,
                            remove = if (!selecting) ({ write = LaterWrite.Remove(listOf(item)) }) else null)
                    }
                    item {
                        val failure = error
                        when {
                            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            failure != null -> Failure(failure) { error = null; loading = true; attempt++ }
                            more -> TextButton({ loading = true; attempt++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                            visibleItems.isEmpty() -> Text(if (query.isEmpty()) "暂无视频" else "未找到相关视频", Modifier.padding(18.dp))
                        }
                    }
                }
            } }

            picking?.let { copy ->
                FolderPickDialog(active, copy, null, { picking = null }) { target ->
                    picking = null
                    write = LaterWrite.Copy(copy, target, chosen())
                }
            }
            when (val pending = write) {
                null -> Unit
                is LaterWrite.Remove -> ConfirmWrite(
                    if (pending.items.size == 1) "即将移除该视频，确定是否移除" else "确认删除所选稍后再看吗？",
                    if (pending.items.size == 1) pending.items.single().entry.title else "共 ${pending.items.size} 个视频",
                    if (pending.items.size == 1) "确认移除" else "确认删除", { write = null },
                    { app.accounts.scoped(active) { removeLater(it, pending.items.map(LaterItem::aid)) } },
                    { write = null; drop(pending.items.map { it.aid }); app.note("成功移除") })
                is LaterWrite.Clear -> ConfirmWrite("确认清空？", when (pending.type) {
                    1 -> "确定清空已失效视频吗？"
                    2 -> "确定清空已看完视频吗？"
                    else -> "确定清空稍后再看列表吗？"
                }, "确认清空", { write = null },
                    { app.accounts.scoped(active) { clearLater(it, pending.type) } },
                    { write = null; counts = emptyMap(); app.note("操作成功"); revision++ })
                is LaterWrite.Copy -> ConfirmWrite(
                    "${if (pending.copy) "复制" else "移动"}到「${pending.target.title}」？", "共 ${pending.items.size} 个视频",
                    if (pending.copy) "确认复制" else "确认移动", { write = null },
                    { app.accounts.scoped(active) { copyOrMoveLater(it, pending.copy, pending.target.id, pending.items.map(LaterItem::aid)) } },
                    {
                        write = null
                        if (pending.copy) { checked = emptySet(); selecting = false } else drop(pending.items.map { it.aid })
                        app.note(if (pending.copy) "复制成功" else "移动成功")
                    })
            }
        }
    }
}
