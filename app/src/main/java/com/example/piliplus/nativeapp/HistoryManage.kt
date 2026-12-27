package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Batch 6 · 在线观看记录. Upstream lib/pages/history: tabs by business type from the server (视频、
// 直播、专栏…), every type shown and routed, multi-select delete, 删除已看记录, 清空观看记录 and
// 暂停/恢复观看记录; history_search through the search field. Route account:HISTORY via
// OnlineShelf. Every write goes through ConfirmWrite.

private sealed interface HistoryWrite {
    data class Remove(val records: List<HistoryRecord>, val viewed: Boolean = false) : HistoryWrite
    data object Clear : HistoryWrite
    data class Pause(val pause: Boolean) : HistoryWrite
}

@Composable
internal fun HistoryHome(active: Active, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var tabs by remember { mutableStateOf(emptyList<HistoryTab>()) }
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    val paused by produceState<Boolean?>(null, active, revision) {
        value = withContext(Dispatchers.IO) {
            try { app.accounts.scoped(active) { historyPaused(it) } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }
    var pausedNow by remember { mutableStateOf<Boolean?>(null) }
    val pause = pausedNow ?: paused
    val type = if (tab == 0) "all" else tabs.getOrNull(tab - 1)?.type ?: "all"
    Column(Modifier.fillMaxSize()) {
        key(type, query, revision) {
            var records by remember { mutableStateOf(emptyList<HistoryRecord>()) }
            var cursor by remember { mutableStateOf<HistoryCursor?>(HistoryCursor()) }
            var page by remember { mutableIntStateOf(1) }
            var loading by remember { mutableStateOf(true) }
            var error by remember { mutableStateOf<String?>(null) }
            var attempt by remember { mutableIntStateOf(0) }
            var selecting by remember { mutableStateOf(false) }
            var checked by remember { mutableStateOf(emptySet<String>()) }
            var write by remember { mutableStateOf<HistoryWrite?>(null) }
            var menu by remember { mutableStateOf(false) }
            LaunchedEffect(attempt) {
                val current = cursor ?: return@LaunchedEffect
                val wanted = page
                withContext(Dispatchers.Main.immediate) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            app.accounts.scoped(active) {
                                if (query.isEmpty()) historyPage(it, type, current).let { p -> Triple(p.records, p.tabs, p.next) }
                                else historySearch(it, query, wanted).let { (found, more) ->
                                    Triple(found, emptyList<HistoryTab>(), if (more) HistoryCursor(wanted + 1L) else null)
                                }
                            }
                        }
                    }
                    result.onSuccess { (found, foundTabs, next) ->
                        records = (records + found).distinctBy { it.kid }
                        cursor = next
                        page = wanted + 1
                        if (tabs.isEmpty() && foundTabs.isNotEmpty()) tabs = foundTabs
                    }.onFailure { error = it.readable() }
                    loading = false
                }
            }
            BackHandler(selecting) { selecting = false; checked = emptySet() }
            fun drop(gone: Set<String>) {
                records = records.filterNot { it.kid in gone }
                checked = emptySet()
                selecting = false
            }

            if (selecting) SelectionBar(checked.size, { selecting = false; checked = emptySet() },
                { checked = records.map { it.kid }.toSet() }) {
                TextButton({ write = HistoryWrite.Remove(records.filter { it.kid in checked }) }, enabled = checked.isNotEmpty()) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            } else Heading("在线历史", back) {
                TextButton({ selecting = true }, enabled = records.isNotEmpty()) { Text("多选") }
                IconButton({ revision++ }) { Icon(Icons.Default.Refresh, "刷新在线列表") }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "更多操作") }
                    DropdownMenu(menu, { menu = false }) {
                        if (pause != null) DropdownMenuItem({ Text(if (pause) "恢复观看记录" else "暂停观看记录") },
                            { menu = false; write = HistoryWrite.Pause(!pause) })
                        DropdownMenuItem({ Text("清空观看记录") }, { menu = false; write = HistoryWrite.Clear })
                        DropdownMenuItem({ Text("删除已看记录") }, {
                            menu = false
                            val viewed = records.filter { it.finished }
                            if (viewed.isEmpty()) app.note("无已看记录") else write = HistoryWrite.Remove(viewed, viewed = true)
                        })
                    }
                }
            }
            ContentWidth(Modifier.fillMaxWidth().weight(1f)) { Column(Modifier.fillMaxSize()) {
                if (pause == true) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("历史记录功能已关闭", Modifier.weight(1f), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium)
                    TextButton({ write = HistoryWrite.Pause(false) }) { Text("点击开启") }
                }
                if (tabs.isNotEmpty() && query.isEmpty()) Choices(listOf("全部") + tabs.map { it.name }, tab) {
                    if (it != tab) { tab = it; selecting = false }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                    OutlinedTextField(input, { input = it.take(90) }, Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("搜索在线历史") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { query = input.trim() }))
                    TextButton({ query = input.trim() }) { Text("搜索") }
                }
                val visibleRecords = records
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(visibleRecords, key = { it.kid }) { record ->
                        ManageRow(record.entry, selecting, record.kid in checked,
                            click = {
                                val route = record.route
                                when {
                                    selecting -> checked = checked.toggle(record.kid)
                                    // A saved back stack can outlive the account that supplied this offset.
                                    record.business == "archive" && route != null -> {
                                        val separator = if ('?' in route) '&' else '?'
                                        open("$route${separator}historyMid=${active.profile.mid}")
                                    }
                                    route != null -> open(route)
                                    else -> app.note(record.notice ?: "暂不支持打开该记录")
                                }
                            },
                            longClick = if (!selecting) ({ selecting = true; checked = setOf(record.kid) }) else null,
                            remove = if (!selecting) ({ write = HistoryWrite.Remove(listOf(record)) }) else null)
                    }
                    item {
                        val failure = error
                        when {
                            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            failure != null -> Failure(failure) { error = null; loading = true; attempt++ }
                            cursor != null -> TextButton({ loading = true; attempt++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                            visibleRecords.isEmpty() -> Text(if (query.isEmpty()) "暂无观看记录" else "未找到相关记录", Modifier.padding(18.dp))
                        }
                    }
                }
            } }

            when (val pending = write) {
                null -> Unit
                is HistoryWrite.Remove -> ConfirmWrite(
                    when {
                        pending.viewed -> "删除已看记录？"
                        pending.records.size == 1 -> "确认从账号移除？"
                        else -> "确认删除所选历史记录吗？"
                    },
                    if (pending.records.size == 1 && !pending.viewed) pending.records.single().entry.title
                    else "共 ${pending.records.size} 条记录",
                    if (pending.records.size == 1 && !pending.viewed) "确认移除" else "确认删除", { write = null },
                    { app.accounts.scoped(active) { deleteHistories(it, pending.records.map(HistoryRecord::kid)) } },
                    { write = null; drop(pending.records.map { it.kid }.toSet()); app.note("已删除") })
                HistoryWrite.Clear -> ConfirmWrite("清空观看记录？", "将清空账号的全部观看记录", "确认清空", { write = null },
                    { app.accounts.scoped(active) { clearHistory(it) } },
                    { write = null; records = emptyList(); cursor = null; app.note("已清空观看记录") })
                is HistoryWrite.Pause -> ConfirmWrite(if (pending.pause) "暂停观看记录？" else "恢复观看记录？",
                    if (pending.pause) "暂停后，账号不再记录新的观看历史" else "恢复后，账号继续记录观看历史",
                    if (pending.pause) "确认暂停" else "确认恢复", { write = null },
                    { app.accounts.scoped(active) { pauseHistory(it, pending.pause) } },
                    {
                        write = null
                        pausedNow = pending.pause
                        if (pending.pause) active.setReporting(false)
                        app.note(if (pending.pause) "已暂停观看记录" else "已恢复观看记录")
                    })
            }
        }
    }
}
