package com.example.piliplus.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class TrendingWord(val keyword: String, val label: String, val reason: String, val pinned: Boolean)

internal fun Bili.trendingWords(full: Boolean): List<TrendingWord> {
    val limit = if (full) 30 else 10
    val data = api("/x/v2/search/trending/ranking", "limit" to limit).obj("data")
    fun read(key: String) = data.list(key).take(limit).mapNotNull { item ->
        val word = (item.opt("keyword") as? String)?.trim()?.takeIf { it.length in 1..200 } ?: return@mapNotNull null
        val label = (item.opt("show_name") as? String)?.trim()?.takeIf { it.length in 1..200 }
        TrendingWord(word, label ?: word, item.str("recommend_reason").replaceFirst("·", " ").take(120), key == "top_list")
    }
    return ((if (full) read("top_list") else emptyList()) + read("list")).distinctBy { it.keyword }
}

@Composable
private fun TrendingRow(item: TrendingWord, position: Int, submit: (String) -> Unit) {
    ListItem({ Text(item.label) }, Modifier.clickable { submit(item.keyword) },
        leadingContent = { Text(if (item.pinned) "置顶" else "$position") },
        supportingContent = if (item.reason.isBlank()) null else ({ Text(item.reason) }))
}

@Composable
internal fun SearchTrending(reader: PurposeReader, submit: (String) -> Unit) {
    var show by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    Heading("热搜") {
        TextButton({ show = true }) { Text("完整榜单") }
        IconButton({ revision++ }) { Icon(Icons.Default.Refresh, "刷新热搜") }
    }
    Load(reader to revision, { reader.read { trendingWords(false) } }) { list ->
        list.forEachIndexed { i, item -> TrendingRow(item, i + 1, submit) }
    }
    if (show) {
        var reload by remember { mutableIntStateOf(0) }
        AlertDialog({ show = false }, title = { Text("大家都在搜") }, text = {
            Load(reader to reload, { reader.read { trendingWords(true) } }) { list ->
                val pinned = list.count { it.pinned }
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    if (list.isEmpty()) item { Text("暂无热搜") }
                    itemsIndexed(list, key = { _, item -> item.keyword }) { i, item ->
                        TrendingRow(item, i + 1 - pinned) { show = false; submit(it) }
                    }
                }
            }
        }, confirmButton = { TextButton({ show = false }) { Text("关闭") } },
            dismissButton = { TextButton({ reload++ }) { Text("刷新榜单") } })
    }
}

@Composable
internal fun SearchHistory(owner: Long, revision: Int, recording: Boolean, reload: () -> Unit, submit: (String) -> Unit) {
    val app = LocalApp.current
    val feedback = rememberFeedback()
    var ask by remember(owner) { mutableStateOf(false) }
    var busy by remember(owner) { mutableStateOf(false) }
    fun write(change: suspend () -> Unit) {
        if (busy) return
        busy = true
        app.writes.launch {
            val ok = runCatching { change() }.isSuccess
            withContext(Dispatchers.Main) {
                busy = false
                if (ok) { feedback(); reload() } else app.note("操作失败，请重试")
            }
        }
    }
    Heading("搜索历史") {
        IconButton({ write { check(SettingsStore(app.prefs).save(AppSettings.history, !recording)) } }, enabled = !busy) {
            Icon(Icons.Default.Settings, if (recording) "暂停记录搜索" else "开启记录搜索",
                tint = if (recording) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
        }
        SearchHistoryFiles(owner, reload)
        TextButton({ ask = true }, enabled = !busy) { Text("清空") }
    }
    if (ask) AlertDialog({ ask = false }, title = { Text("确定清空搜索历史？") },
        text = { Text("仅删除当前账号在本机的搜索记录") },
        confirmButton = { TextButton({ ask = false; write { app.library.remove(Shelf.QUERY, owner = owner) } }) {
            Text("确认清空")
        } }, dismissButton = { TextButton({ ask = false }) { Text("取消") } })
    Load(revision to owner, { app.library.list(Shelf.QUERY, owner) }) { list ->
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            list.forEach { item ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Text(item.title, Modifier.combinedClickable(enabled = !busy, onClick = { submit(item.title) },
                        onLongClickLabel = "删除此条历史", onLongClick = {
                            write { app.library.remove(Shelf.QUERY, item.id, owner) }
                        }).padding(12.dp, 9.dp))
                }
            }
        }
    }
}
