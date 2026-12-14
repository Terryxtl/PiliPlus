package com.example.piliplus.nativeapp

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun CacheButton(detail: Detail, index: Int, open: Open) {
    val app = LocalApp.current
    var visible by rememberSaveable { mutableStateOf(false) }
    FilterChip(false, { visible = true }, { Text("缓存") })
    if (!visible) return
    val snapshot by app.offline.snapshot.collectAsState()
    val existing = snapshot.items.filter { it.bvid == detail.video.id }.associateBy { it.cid }
    val levels = listOf(16, 32, 64, 80)
    var level by remember { mutableIntStateOf(levels.indexOf(app.prefs.getInt("quality", 32)).coerceAtLeast(0)) }
    var selected by remember { mutableStateOf(setOf(detail.parts[index].cid)) }
    val additions = selected - existing.keys
    AlertDialog({ visible = false }, title = { Text("离线缓存") }, text = {
        if (!detail.offlineAllowed) {
            Text("服务未明确允许离线保存此视频。可在“我的 → 离线缓存”导入已获授权的本地文件。")
        } else Column {
            Text("期望画质 · 仅支持获准的单文件 MP4，实际可用性由服务确认。")
            Choices(levels.map(::qualityLabel), level) { level = it }
            TextButton({
                selected = if (additions.isEmpty()) detail.parts.map { it.cid }.toSet() else emptySet()
            }) { Text(if (additions.isEmpty()) "全选" else "取消选择") }
            LazyColumn(Modifier.heightIn(max = 260.dp)) {
                itemsIndexed(detail.parts) { i, part ->
                    val prior = existing[part.cid]
                    val checked = part.cid in selected
                    Row(Modifier.fillMaxWidth().clickable(enabled = prior == null) {
                        selected = if (checked) selected - part.cid else selected + part.cid
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked || prior != null, null, enabled = prior == null)
                        Text("P${i + 1} ${part.name}", Modifier.padding(start = 8.dp).weight(1f))
                        if (prior != null) Text(if (prior.state == OfflineState.READY) "已缓存" else "已添加")
                    }
                }
            }
        }
    }, confirmButton = {
        TextButton({
            visible = false
            if (detail.offlineAllowed && additions.isNotEmpty()) {
                app.offline.enqueue(detail, additions, levels[level])
                open("downloads")
            } else open("shelf:LOCAL")
        }) { Text(if (detail.offlineAllowed && additions.isNotEmpty()) "加入队列 (${additions.size})" else "查看缓存") }
    }, dismissButton = { TextButton({ visible = false }) { Text("关闭") } })
}

@Composable
internal fun OfflineShelf(startQueue: Boolean, filter: String, imports: List<Entry>, open: Open, remove: (String) -> Unit) {
    val app = LocalApp.current
    val queue = app.offline
    val snapshot by queue.snapshot.collectAsState()
    var running by rememberSaveable { mutableStateOf(startQueue) }
    var deleting by remember { mutableStateOf<OfflineItem?>(null) }
    LaunchedEffect(queue) { queue.changed() }
    val (ready, pending) = snapshot.items.partition { it.state == OfflineState.READY }
    val results = (if (running) pending else ready).filter {
        it.title.contains(filter, true) || it.part.contains(filter, true) || it.bvid.contains(filter, true)
    }
    fun size(n: Long) = Formatter.formatShortFileSize(app, n)
    Choices(listOf("已缓存 (${ready.size})", "正在缓存 (${pending.size})"), if (running) 1 else 0) { running = it == 1 }
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("可用 ${size(snapshot.free)}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text("仅 Wi-Fi", Modifier.padding(end = 8.dp))
                Switch(snapshot.wifiOnly, queue::wifi)
            }
            if (snapshot.warning.isNotEmpty()) Text(snapshot.warning, color = MaterialTheme.colorScheme.error)
            if (running) Text("仅在应用进程运行时缓存。网络允许后自动继续，无断点支持时从头下载。",
                style = MaterialTheme.typography.bodySmall)
            if (results.isEmpty() && (running || imports.isEmpty())) Text("暂无内容", Modifier.padding(16.dp))
        }
        results.groupBy { it.bvid }.forEach { (id, group) ->
            item(key = id) {
                Text(group.first().title, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.titleMedium)
            }
            items(group, key = { it.key }) { item ->
                val active = snapshot.active == item.key
                val label = when (item.state) {
                    OfflineState.READY -> size(item.size)
                    OfflineState.PAUSED -> "已暂停"
                    OfflineState.FAILED -> "失败 · ${item.error}"
                    OfflineState.QUEUED -> when {
                        active && snapshot.total > 0 -> "${size(snapshot.bytes)} / ${size(snapshot.total)}"
                        active -> "正在检查授权和空间"
                        snapshot.active != null -> "排队中"
                        snapshot.wifiOnly -> "等待 Wi-Fi"
                        else -> "等待网络"
                    }
                }
                Column {
                    Text("${item.part} · ${qualityLabel(item.quality)}")
                    Text(label, style = MaterialTheme.typography.bodySmall, color =
                        if (item.state == OfflineState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (active && snapshot.total > 0)
                        LinearProgressIndicator({ snapshot.bytes.toFloat() / snapshot.total.coerceAtLeast(1) }, Modifier.fillMaxWidth())
                    Row {
                        when (item.state) {
                            OfflineState.READY -> TextButton({ open("cache:${item.key}") }) { Text("播放") }
                            OfflineState.PAUSED -> TextButton({ queue.resume(item.key) }) { Text("继续") }
                            OfflineState.FAILED -> TextButton({ queue.resume(item.key) }) { Text("重试") }
                            OfflineState.QUEUED -> TextButton({ queue.pause(item.key) }) { Text("暂停") }
                        }
                        TextButton({ deleting = item }) { Text(if (running) "取消缓存" else "删除") }
                    }
                    HorizontalDivider()
                }
            }
        }
        if (!running && imports.isNotEmpty()) {
            item { Text("本地导入 · 移除不会删除原文件", Modifier.padding(vertical = 8.dp)) }
            items(imports, key = { it.id }) { entry -> EntryLine(entry, open) { remove(entry.id) } }
        }
    }
    deleting?.let { target ->
        AlertDialog({ deleting = null }, title = { Text("删除此任务和缓存文件？") },
            text = { Text("${target.title} · ${target.part}") },
            confirmButton = { TextButton({ deleting = null; queue.remove(target.key) }) { Text("确定删除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("保留") } })
    }
}
