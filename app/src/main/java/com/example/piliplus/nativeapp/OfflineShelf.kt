package com.example.piliplus.nativeapp

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
    val owner = signedIn()
    var visible by rememberSaveable(owner) { mutableStateOf(false) }
    FilterChip(false, { visible = true }, { Text("缓存") })
    if (visible) CacheDialog(detail, index, open, null) { visible = false }
}

@Composable
internal fun CacheDialog(detail: Detail, index: Int, open: Open, catalog: CacheCatalog?, dismiss: () -> Unit) {
    val app = LocalApp.current
    val queue = app.offline
    val snapshot by queue.snapshot.collectAsState()
    val existing = snapshot.items.filter { it.group == detail.video.id }.associateBy { it.cid }
    val levels = offlineLevels
    var level by remember { mutableIntStateOf(levels.indexOf(app.prefs.getInt("quality", 32)).coerceAtLeast(0)) }
    var selected by remember { mutableStateOf(setOfNotNull(detail.parts.getOrNull(index)?.cid)) }
    val available = detail.parts.map { it.cid }.toSet() - existing.keys
    val additions = selected intersect available
    var format by rememberSaveable { mutableStateOf(OfflineFormat.MP4) }
    val owner = signedIn()?.profile?.mid ?: 0L
    val defaults = remember(owner) {
        app.getSharedPreferences("offline-options-$owner", android.content.Context.MODE_PRIVATE)
    }
    var audio by rememberSaveable {
        mutableIntStateOf(app.prefs.getInt("preferredAudioQuality", 0).takeIf { it in audioQualities } ?: 0)
    }
    val hasBv = catalog == null || catalog.episodes.none { it.cid in additions && it.bvid.isEmpty() }
    var subtitles by rememberSaveable { mutableStateOf(defaults.getBoolean("captions", false)) }
    var chapters by rememberSaveable { mutableStateOf(defaults.getBoolean("chapters", false)) }
    var codec by rememberSaveable { mutableStateOf(VideoCodec.AVC) }
    var dm by rememberSaveable { mutableStateOf(defaults.getBoolean("danmaku", false)) }
    AlertDialog(dismiss, title = { Text("离线缓存") }, text = {
        if (!detail.offlineAllowed) {
            Text("服务未明确允许离线保存此视频。可在“我的 → 离线缓存”导入已获授权的本地文件。")
        } else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item {
                    Text("仅保存明确授权的非加密内容，高级格式需要设备支持。")
                    Choices(OfflineFormat.entries.map { it.label }, format.ordinal) { format = OfflineFormat.entries[it] }
                    Choices(levels.map(::qualityLabel), level) { level = it }
                    if (format == OfflineFormat.DASH) {
                        Choices(VideoCodec.entries.map { it.name }, codec.ordinal) { codec = VideoCodec.entries[it] }
                    }
                    if (format != OfflineFormat.MP4) {
                        TrackMenu("音质 · ${audioQualities[audio]}", audioQualities.values.toList()) {
                            audio = audioQualities.keys.elementAt(it)
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(hasBv && subtitles, { subtitles = !subtitles }, { Text("缓存字幕") }, enabled = hasBv)
                        FilterChip(chapters, { chapters = !chapters }, { Text(if (catalog == null) "缓存章节" else "缓存片头片尾") })
                        FilterChip(dm, { dm = !dm }, { Text("缓存弹幕") })
                    }
                    if (!hasBv) Text("服务缺少 BV 号，无法缓存字幕。")
                    Text("记住字幕、分段和弹幕选项。缓存归当前主账号所有。", style = MaterialTheme.typography.bodySmall)
                    Row {
                        val all = additions == available
                        TextButton({ selected = if (all) emptySet() else available }, enabled = available.isNotEmpty()) {
                            Text(if (all) "取消选择" else "全选")
                        }
                        TextButton({ selected = available - selected }) { Text("反选") }
                    }
                }
                itemsIndexed(detail.parts) { i, part ->
                    val prior = existing[part.cid]
                    val checked = part.cid in selected
                    Row(Modifier.fillMaxWidth().clickable(enabled = prior == null) {
                        selected = if (checked) selected - part.cid else selected + part.cid
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked || prior != null, null, enabled = prior == null)
                        Text("P${catalog?.episodes?.get(i)?.number ?: (i + 1)} ${part.name}", Modifier.padding(start = 8.dp).weight(1f))
                        if (prior != null) Text(if (prior.state == OfflineState.READY) "已缓存" else "已添加")
                    }
                }
        }
    }, confirmButton = {
        TextButton({
            dismiss()
            if (queue !== app.offline) return@TextButton
            if (detail.offlineAllowed && additions.isNotEmpty()) {
                defaults.edit().apply {
                    if (hasBv) putBoolean("captions", subtitles)
                    putBoolean("chapters", chapters)
                    putBoolean("danmaku", dm)
                }.apply()
                queue.enqueue(detail, additions, levels[level], OfflineOptions(format, audio, hasBv && subtitles,
                    if (format == OfflineFormat.DASH) codec else VideoCodec.AVC, dm, chapters), catalog)
                open("downloads")
            } else open("shelf:LOCAL")
        }) { Text(if (detail.offlineAllowed && additions.isNotEmpty()) "加入队列 (${additions.size})" else "查看缓存") }
    }, dismissButton = { TextButton(dismiss) { Text("关闭") } })
}

@Composable
internal fun OfflineShelf(startQueue: Boolean, filter: String, imports: List<Entry>, open: Open, remove: (String) -> Unit) {
    val app = LocalApp.current
    val queue = app.offline
    val snapshot by queue.snapshot.collectAsState()
    var running by rememberSaveable { mutableStateOf(startQueue) }
    var deleting by remember(queue) { mutableStateOf<List<OfflineItem>>(emptyList()) }
    var restarting by remember(queue) { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember(queue, running, filter) { mutableStateOf(false) }
    var selection by remember(queue, running, filter) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(queue) { queue.changed() }
    val (ready, pending) = snapshot.items.partition { it.state == OfflineState.READY }
    val results = (if (running) pending else ready).filter {
        it.title.contains(filter, true) || it.part.contains(filter, true) || it.bvid.contains(filter, true)
    }
    val keys = results.map { it.key }.toSet()
    val checked = selection intersect keys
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
            if (results.size > 1 || selecting) Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({ selecting = !selecting; selection = emptySet() }) { Text(if (selecting) "完成" else "多选") }
                if (selecting) {
                    TextButton({ selection = if (keys == checked) emptySet() else keys }) {
                        Text(if (keys == checked) "取消全选" else "全选")
                    }
                    TextButton({ selection = keys - checked }) { Text("反选") }
                    if (running) {
                        TextButton({ queue.pause(checked) }, enabled = checked.isNotEmpty()) { Text("暂停选中") }
                        TextButton({ queue.resume(checked) }, enabled = checked.isNotEmpty()) { Text("继续选中") }
                        TextButton({ restarting = checked }, enabled = checked.isNotEmpty()) { Text("重新缓存") }
                    }
                    TextButton({ deleting = results.filter { it.key in checked } }, enabled = checked.isNotEmpty()) {
                        Text("删除选中 (${checked.size})")
                    }
                } else if (running) {
                    TextButton({ queue.pause(keys) }) { Text("全部暂停") }
                    TextButton({ queue.resume(keys) }) { Text("全部继续") }
                } else if (filter.isBlank()) TextButton({ open("cache:${results.first().key}?all=1") }) { Text("播放全部") }
            }
            if (results.isEmpty() && (running || imports.isEmpty())) Text("暂无内容", Modifier.padding(16.dp))
        }
        results.groupBy { it.group }.forEach { (id, group) ->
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
                        item.retryAt > System.currentTimeMillis() -> "网络异常，等待第 ${item.retries} 次自动重试"
                        snapshot.active != null -> "排队中"
                        snapshot.wifiOnly -> "等待 Wi-Fi"
                        else -> "等待网络"
                    }
                }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selecting) Checkbox(item.key in checked, {
                            selection = if (it) checked + item.key else checked - item.key
                        })
                        Text("${item.part} · ${item.mediaLabel()}")
                    }
                    if (item.state == OfflineState.READY && item.options.subtitles)
                        Text(if (item.captionSize > 0) "含字幕" else "暂无公开字幕", style = MaterialTheme.typography.bodySmall)
                    if (item.state == OfflineState.READY && item.options.danmaku)
                        Text(if (item.dmSize > 0) "含弹幕" else "暂无弹幕", style = MaterialTheme.typography.bodySmall)
                    Text(label, style = MaterialTheme.typography.bodySmall, color =
                        if (item.state == OfflineState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    val total = if (active) snapshot.total else item.expected
                    val bytes = if (active) snapshot.bytes else item.downloaded
                    if (total > 0 && (active || bytes > 0)) {
                        if (!active) Text("${size(bytes)} / ${size(total)}", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator({ (bytes.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    }
                    if (!selecting) Row(Modifier.horizontalScroll(rememberScrollState())) {
                        when (item.state) {
                            OfflineState.READY -> TextButton({ open("cache:${item.key}") }) { Text("播放") }
                            OfflineState.PAUSED -> TextButton({ queue.resume(item.key) }) { Text("继续") }
                            OfflineState.FAILED -> TextButton({ queue.resume(item.key) }) { Text("重试") }
                            OfflineState.QUEUED -> TextButton({ queue.pause(item.key) }) { Text("暂停") }
                        }
                        if (item.state == OfflineState.READY) {
                            TextButton({ app.onlineFromCache(item, 0, open) }) { Text("在线播放") }
                        } else if (item.downloaded > 0) {
                            TextButton({ restarting = setOf(item.key) }) { Text("重新缓存") }
                        }
                        if (item.state == OfflineState.QUEUED && !active &&
                            pending.firstOrNull { it.state == OfflineState.QUEUED && it.key != snapshot.active } != item)
                            TextButton({ queue.prioritize(item.key) }) { Text("优先缓存") }
                        TextButton({ deleting = listOf(item) }) { Text(if (running) "取消缓存" else "删除") }
                    }
                    HorizontalDivider()
                }
            }
        }
        if (running) item {
            OfflineNotificationPermission()
            Text("网络允许后自动继续，无断点支持时从头下载。系统停止后台任务后，可回到这里继续。",
                Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        }
        if (!running && imports.isNotEmpty()) {
            item { Text("本地导入 · 移除不会删除原文件", Modifier.padding(vertical = 8.dp)) }
            items(imports, key = { it.id }) { entry -> EntryLine(entry, open) { remove(entry.id) } }
        }
    }
    if (deleting.isNotEmpty()) {
        AlertDialog({ deleting = emptyList() }, title = { Text("删除此任务和缓存文件？") },
            text = { Text(deleting.singleOrNull()?.let { "${it.title} · ${it.part}" } ?: "共 ${deleting.size} 项") },
            confirmButton = { TextButton({
                queue.remove(deleting.map { it.key }.toSet())
                deleting = emptyList()
                selection = emptySet()
            }) { Text("确定删除") } },
            dismissButton = { TextButton({ deleting = emptyList() }) { Text("保留") } })
    }
    if (restarting.isNotEmpty()) AlertDialog({ restarting = emptySet() },
        title = { Text("清除 ${restarting.size} 项断点并重新缓存？") },
        confirmButton = { TextButton({ queue.restart(restarting); restarting = emptySet() }) { Text("从头下载") } },
        dismissButton = { TextButton({ restarting = emptySet() }) { Text("取消") } })
}

internal fun PiliApp.shareOfflineLink(item: OfflineItem) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
        .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, item.link)
    startActivity(android.content.Intent.createChooser(send, "分享视频")
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
private fun OfflineNotificationPermission() {
    if (android.os.Build.VERSION.SDK_INT < 33) return
    val app = LocalApp.current
    val permission = android.Manifest.permission.POST_NOTIFICATIONS
    var granted by remember {
        mutableStateOf(app.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    val request = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted = it }
    if (!granted) TextButton({ request.launch(permission) }) { Text("允许显示缓存进度通知") }
}
