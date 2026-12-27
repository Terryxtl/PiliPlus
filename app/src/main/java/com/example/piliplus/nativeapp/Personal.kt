package com.example.piliplus.nativeapp

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.*

@Composable
internal fun Action(label: String, icon: ImageVector, action: () -> Unit) {
    ListItem({ Text(label) }, Modifier.clickable(onClick = action),
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) })
}

@Composable
fun Mine(open: Open) {
    val roster by LocalApp.current.accounts.roster.collectAsState()
    ContentWidth(Modifier.verticalScroll(rememberScrollState())) { Column(Modifier.fillMaxWidth()) {
        Heading("我的") {
            if (roster.ids.isNotEmpty()) TextButton({ open("accounts") }) { Text("账号管理") }
            TextButton({ open("messages") }) { Text("消息中心") }
            IconButton({ open("settings") }) { Icon(Icons.Default.Settings, "打开设置") }
        }
        AccountCard(open)
        signedIn()?.let { OnlineLibrary(open, it) }
        HorizontalDivider(Modifier.padding(16.dp))
        Action("离线缓存", Icons.Default.PlayArrow) { open("shelf:LOCAL") }
        Action("观看记录", Icons.AutoMirrored.Filled.List) { open("shelf:HISTORY") }
        Action("我的收藏", Icons.Default.Star) { open("shelf:FAVORITE") }
        Action("稍后再看", Icons.Default.CheckCircle) { open("shelf:LATER") }
        Action("追番追剧", Icons.Default.Favorite) { open("shelf:SERIES") }
        Action("我的关注", Icons.Default.Person) { open("shelf:FOLLOW") }
        Action("评论记录", Icons.Default.Email) { open("myReplies") }
        HorizontalDivider(Modifier.padding(16.dp))
        Action("设置", Icons.Default.Settings) { open("settings") }
    } }
}

@Composable
fun Toggle(shelf: Shelf, entry: Entry, label: String) {
    val app = LocalApp.current
    var active by remember(entry.id, shelf) { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(entry.id, shelf) {
        active = withContext(Dispatchers.IO) { app.library.progress(shelf, entry.id) != null }
    }
    FilterChip(active == true, {
        val enable = active == false
        active = null
        scope.launch {
            withContext(Dispatchers.IO) {
                if (enable) app.library.put(shelf, entry) else app.library.remove(shelf, entry.id)
            }
            active = enable
            app.note(if (enable) "已加入本机${shelf.label}" else "已移除")
        }
    }, { Text(if (active == true) "✓ $label" else label) }, enabled = active != null)
}

@Composable
fun EntryLine(entry: Entry, open: Open, remove: (() -> Unit)? = null) {
    ListItem({
        Text(entry.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }, Modifier.clickable { open(entry.id) },
        supportingContent = { Text(listOf(entry.by, entry.info).filter { it.isNotEmpty() }.joinToString(" · ")) },
        leadingContent = {
            if (entry.image.isNotEmpty()) AsyncImage(entry.image, null,
                Modifier.size(106.dp, 66.dp).clip(RoundedCornerShape(9.dp)), contentScale = ContentScale.Crop)
        },
        trailingContent = {
            if (remove != null) IconButton(remove) { Icon(Icons.Default.Delete, "移除") }
        })
}

@Composable
fun ShelfPage(shelf: Shelf, open: Open, back: () -> Unit, startQueue: Boolean = false) {
    val app = LocalApp.current
    var filter by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var clear by remember { mutableStateOf(false) }
    val local = shelf == Shelf.LOCAL
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.writes.launch {
            val result = runCatching {
                val resolver = app.contentResolver
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                app.library.put(shelf, Entry(uri.toString(), name ?: "本地视频"))
            }
            withContext(Dispatchers.Main) {
                if (result.isSuccess) revision++ else app.note("无法读取视频，请检查文件授权")
            }
        }
    }
    fun remove(id: String?) {
        app.writes.launch {
            if (local) app.library.list(shelf).filter { id == null || id == it.id }.forEach {
                runCatching { app.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(it.id), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            app.library.remove(shelf, id)
            withContext(Dispatchers.Main) { revision++ }
        }
    }
    Column {
        Heading(shelf.label, back) {
            if (local) TextButton({ launcher.launch(arrayOf("video/*")) }) { Text("导入视频") }
            TextButton({ clear = true }) { Text(if (local) "清空导入" else "清空") }
        }
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(12.dp),
                placeholder = { Text("搜索${shelf.label}") }, singleLine = true)
            Load(revision, { app.library.list(shelf) }) { entries ->
                val result = entries.filter { it.title.contains(filter, true) || it.by.contains(filter, true) }
                if (local) {
                    OfflineShelf(startQueue, filter, result, open) { remove(it) }
                    return@Load
                }
                LazyColumn {
                    if (result.isEmpty()) item { Text("暂无内容", Modifier.padding(22.dp)) }
                    items(result, key = { it.id }) { entry -> EntryLine(entry, open) { remove(entry.id) } }
                }
            }
        } }
    }
    if (clear) AlertDialog({ clear = false }, title = { Text(if (local) "清空导入记录？原文件和下载的缓存会保留。" else "清空本机${shelf.label}？") },
        confirmButton = { TextButton({ clear = false; remove(null) }) { Text("确定") } },
        dismissButton = { TextButton({ clear = false }) { Text("取消") } })
}

@Composable
fun Updates(open: Open) {
    val app = LocalApp.current
    // Also caps the signed-in timeline (AccountUpdates), which emits into this column.
    ContentWidth { Column(Modifier.fillMaxWidth()) {
        val active = signedIn()
        if (active != null) {
            key(active) { AccountUpdates(active, open) }
            return@Column
        }
        Heading("动态") { TextButton({ open("shelf:FOLLOW") }) { Text("我的关注") } }
        Load("following", { app.library.list(Shelf.FOLLOW) }) { people ->
            var who by rememberSaveable { mutableIntStateOf(0) }
            if (people.isEmpty()) {
                Text("还没有本机关注。搜索用户并关注后，可在这里查看公开动态。", Modifier.padding(20.dp))
                FilledTonalButton({ open("search") }, Modifier.padding(start = 20.dp)) { Text("搜索用户") }
            } else {
                val index = who.coerceIn(people.indices)
                Choices(people.map { it.title }, index) { who = it }
                Posts(people[index].mid, open)
            }
        }
    } }
}

@Composable
private fun Posts(mid: String, open: Open) {
    val api = LocalApp.current.api
    var revision by remember { mutableIntStateOf(0) }
    Load(mid to revision, { api.posts(mid) }) {
        ContentWidth {
            LazyColumn {
                item { TextButton({ revision++ }) { Text("刷新") } }
                if (it.isEmpty()) item { Text("暂无公开动态", Modifier.padding(16.dp)) }
                items(it) { entry -> EntryLine(entry, open) }
            }
        }
    }
}

@Composable
fun Settings(mode: Int, theme: (Int) -> Unit, back: () -> Unit, blockRules: (() -> Unit)? = null,
    sponsorBlock: (() -> Unit)? = null, webDav: (() -> Unit)? = null, focus: String? = null,
    search: (() -> Unit)? = null, feedFilters: (() -> Unit)? = null, homeTabs: (() -> Unit)? = null) {
    val app = LocalApp.current
    val layout = rememberWindowLayout()
    val general = @Composable {
        Text("主题模式", Modifier.padding(16.dp).settingFocus("theme", focus))
        Choices(listOf("跟随系统", "亮色", "暗色"), mode, theme)
        for ((key, title) in listOf("auto" to "自动播放", "dm" to "显示弹幕", "resume" to "记忆播放",
            "continuePlayingPart" to "续播上次分P", "private" to "无痕模式（不新增观看和搜索记录）")) {
            var checked by remember(key) { mutableStateOf(app.prefs.getBoolean(key, key != "private")) }
            ListItem({ Text(title) }, Modifier.settingFocus(key, focus), trailingContent = {
                Switch(checked, {
                    checked = it
                    app.prefs.edit().putBoolean(key, it).apply()
                })
            })
        }
        if (blockRules != null) ListItem({ Text("弹幕屏蔽") }, Modifier.clickable(onClick = blockRules),
            supportingContent = { Text("按关键词、正则或用户隐藏弹幕，仅保存在本机") })
        if (sponsorBlock != null) ListItem({ Text("空降助手") }, Modifier.clickable(onClick = sponsorBlock),
            supportingContent = { Text("跳过赞助、片头片尾等片段（第三方服务，默认关闭）") })
        if (homeTabs != null) ListItem({ Text("首页标签页") }, Modifier.clickable(onClick = homeTabs),
            supportingContent = { Text("删除或调换首页标签页") })
        if (feedFilters != null) ListItem({ Text("推荐与动态过滤") }, Modifier.clickable(onClick = feedFilters).settingFocus("feedFilters", focus),
            supportingContent = { Text("首页推荐与动态的本机屏蔽规则、搜索默认词、消息未读标记") })
        if (webDav != null) ListItem({ Text("WebDAV 备份") }, Modifier.clickable(onClick = webDav),
            supportingContent = { Text("把本机设置与资料库备份到自己的 WebDAV 服务，或从中恢复") })
    }
    val playback = @Composable {
        var separate by remember { mutableStateOf(app.prefs.getBoolean("separateTracks", false)) }
        ListItem({ Text("请求分离音视频轨道（DASH）") }, Modifier.settingFocus("separateTracks", focus), supportingContent = {
            Text("下次打开视频时生效。仅显示公开返回的画质和音轨，部分来源可能无法播放。")
        }, trailingContent = {
            Switch(separate, {
                separate = it
                app.prefs.edit().putBoolean("separateTracks", it).apply()
            })
        })
        Text("默认清晰度", Modifier.padding(16.dp).settingFocus("quality", focus))
        var quality by remember { mutableIntStateOf(app.prefs.getInt("quality", 32)) }
        val levels = listOf(16, 32, 64, 80)
        Choices(levels.map(::qualityLabel), levels.indexOf(quality)) {
            quality = levels[it]
            app.prefs.edit().putInt("quality", quality).apply()
        }
        HorizontalDivider(Modifier.padding(16.dp))
        ListItem({ Text("PiliPlus · 原生 Android 0.5.0") }, Modifier.settingFocus("about", focus), supportingContent = {
            Text("GPLv3 · bggRGjQaUbCoE/PiliPlus\n基于 guozhigq/pilipala、orz12/PiliPalaX。仅用于学习与测试。")
        })
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Heading("设置", back) { if (search != null) IconButton(search) { Icon(Icons.Default.Search, "搜索设置") } }
        // Wide windows put the two setting groups side by side; values live in prefs, so switching keeps them.
        if (layout.twoPane) ContentWidth(maxWidth = ReadingWidth * 2) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) { general() }
                Column(Modifier.weight(1f)) { playback() }
            }
        } else ContentWidth { Column(Modifier.fillMaxWidth()) { general(); playback() } }
    }
}
