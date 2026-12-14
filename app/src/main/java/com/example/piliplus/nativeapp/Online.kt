package com.example.piliplus.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
fun signedIn(): Active? {
    val identity by LocalApp.current.accounts.state.collectAsState()
    return (identity as? Identity.Signed)?.account
}

@Composable
fun OnlineLibrary(open: Open, active: Active) {
    val enabled by active.reportHistory.collectAsState()
    val app = LocalApp.current
    val private = app.prefs.getBoolean("private", false)
    Text("哔哩哔哩账号", Modifier.padding(start = 16.dp, top = 8.dp), color = MaterialTheme.colorScheme.primary)
    Action("在线关注", Icons.Default.Person) { open("following") }
    Action("关注分组", Icons.Default.Person) { open("followGroups") }
    Action("我的粉丝", Icons.Default.Favorite) { open("fans") }
    Action("黑名单管理", Icons.Default.Lock) { open("blacklist") }
    Action("在线收藏", Icons.Default.Star) { open("account:FAVORITE") }
    Action("在线历史", Icons.Default.DateRange) { open("account:HISTORY") }
    Action("在线稍后再看", Icons.Default.CheckCircle) { open("account:LATER") }
    Action("我的订阅", Icons.Default.Favorite) { open("subscriptions") }
    Action("粉丝勋章", Icons.Default.Star) { open("fansMedals") }
    Action("账号记录", Icons.Default.DateRange) { open("accountLogs") }
    Action("登录设备", Icons.Default.Lock) { open("loginDevices") }
    Action("空间隐私", Icons.Default.Settings) { open("spaceSettings") }
    ListItem({ Text("同步播放进度") }, supportingContent = {
        Text(if (private) "无痕模式下不上传" else "仅本次登录有效，只上传开始播放后产生的新进度")
    }, trailingContent = { Switch(enabled && !private, { active.reportHistory.value = it }, enabled = !private) })
    HorizontalDivider(Modifier.padding(12.dp))
    Text("本机资料", Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.primary)
}

@Composable
fun OnlineShelf(shelf: Shelf, open: Open, back: () -> Unit) {
    val active = signedIn()
    if (active == null) {
        Column {
            Heading("在线资料", back)
            Text("请先验证登录状态", Modifier.padding(16.dp))
            TextButton({ open("login") }) { Text("扫码登录") }
        }
        return
    }
    key(active, shelf) {
        val layout = rememberWindowLayout()
        var create by remember { mutableStateOf(false) }
        var folder by remember { mutableStateOf<Folder?>(null) }
        var refresh by remember { mutableIntStateOf(0) }
        // Wide windows keep the folders beside the videos, so back leaves the page directly.
        val split = shelf == Shelf.FAVORITE && layout.twoPane
        val returnToList: () -> Unit = { if (folder == null || split) back() else { folder = null; refresh++ } }
        androidx.activity.compose.BackHandler(folder != null && !split, returnToList)
        Column {
            val title = when (shelf) {
                Shelf.FAVORITE -> if (split) "在线收藏" else folder?.title ?: "在线收藏"
                Shelf.HISTORY -> "在线历史"
                else -> "在线稍后再看"
            }
            Heading(title, returnToList) {
                if (shelf == Shelf.FAVORITE && (folder == null || split)) {
                    IconButton({ create = true }) { Icon(Icons.Default.Add, "新建收藏夹") }
                }
                if (shelf == Shelf.FAVORITE) folder?.let { f -> TextButton({ open("favSort:${f.id}") }) { Text("排序") } }
                IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新在线列表") }
            }
            if (create) CreateFolder(active, { create = false }, { create = false; refresh++ })
            val current = folder
            if (shelf == Shelf.FAVORITE && (current == null || split)) FavExtrasRow(open)
            if (split) TwoPane(layout, primaryWeight = .36f, primary = { pane ->
                Box(pane) { Folders(active, refresh, current?.id) { folder = it } }
            }, secondary = { pane ->
                if (current == null) Box(pane, contentAlignment = Alignment.Center) {
                    Text("选择收藏夹查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else Column(pane) {
                    Text(current.title, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                    key(current.id, refresh) { OnlineVideos(active, shelf, current.id, open) }
                }
            })
            else ContentWidth { Column(Modifier.fillMaxWidth()) {
                if (shelf == Shelf.FAVORITE && current == null) Folders(active, refresh, null) { folder = it }
                else key(current?.id, refresh) { OnlineVideos(active, shelf, current?.id, open) }
            } }
        }
    }
}

@Composable
private fun Folders(active: Active, refresh: Int, current: Long?, pick: (Folder) -> Unit) {
    val app = LocalApp.current
    Load(refresh, { app.accounts.scoped(active) { folders(it) } }) { folders ->
        LazyColumn {
            if (folders.isEmpty()) item { Text("暂无收藏夹", Modifier.padding(18.dp)) }
            items(folders, key = { it.id }) { entry ->
                ListItem({ Text(entry.title) }, Modifier.clickable { pick(entry) },
                    leadingContent = { Icon(Icons.Default.Star, null) },
                    supportingContent = { Text("${entry.count} 个内容") },
                    colors = if (entry.id == current) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                    else ListItemDefaults.colors())
            }
        }
    }
}

@Composable
private fun OnlineVideos(active: Active, shelf: Shelf, folder: Long?, open: Open) {
    val app = LocalApp.current
    var input by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var order by remember { mutableIntStateOf(0) }
    val history = shelf == Shelf.HISTORY
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
        OutlinedTextField(input, { input = it.take(90) }, Modifier.weight(1f), singleLine = true,
            placeholder = { Text(if (history) "搜索在线历史" else "搜索视频") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { query = input.trim() }))
        TextButton({ query = input.trim() }) { Text("搜索") }
    }
    if (folder != null) Choices(listOf("最近收藏", "最多播放", "最新投稿"), order) { order = it }
    key(query, order) {
        var videos by remember { mutableStateOf<List<RemoteVideo>>(emptyList()) }
        var next by remember { mutableStateOf<Cursor?>(Cursor()) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var revision by remember { mutableIntStateOf(0) }
        var remove by remember { mutableStateOf<RemoteVideo?>(null) }
        LaunchedEffect(revision) {
            val cursor = next ?: return@LaunchedEffect
            val page = cursor.max.toInt().coerceAtLeast(1)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    app.accounts.scoped(active) { session ->
                        when {
                            folder != null -> favorites(session, folder, page, query, listOf("mtime", "view", "pubtime")[order])
                            history -> history(session, cursor, query)
                            else -> later(session, page, query)
                        }
                    }
                }
            }
            result.onSuccess { batch ->
                videos = (videos + batch.videos).distinctBy { it.historyKey ?: it.aid }
                next = batch.next
            }.onFailure { error = it.readable() }
            loading = false
        }
        val filtered = videos
        LazyColumn {
            items(filtered, key = { it.historyKey ?: it.aid }) { video ->
                EntryLine(video.entry, open) { remove = video }
            }
            item {
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    error != null -> Failure(error!!) { error = null; loading = true; revision++ }
                    next != null -> TextButton({ loading = true; revision++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                    filtered.isEmpty() -> Text("暂无视频", Modifier.padding(18.dp))
                }
            }
        }
        remove?.let { target ->
            ConfirmWrite("确认从账号移除？", target.entry.title, "确认移除", { remove = null }, {
                app.accounts.scoped(active) { session ->
                    when {
                        history -> deleteHistory(session, requireNotNull(target.historyKey))
                        folder != null -> changeFolders(session, target.aid, emptySet(), setOf(folder))
                        else -> setLater(session, target.aid, false)
                    }
                }
            }, {
                remove = null
                videos = videos - target
            })
        }
    }
}

@Composable
internal fun ConfirmWrite(title: String, text: String, ok: String, dismiss: () -> Unit,
                         submit: () -> Unit, done: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog({ if (!busy) dismiss() }, title = { Text(title) },
        text = { Text(error ?: text) },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
        confirmButton = { TextButton({
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching(submit) }
                busy = false
                result.onSuccess { done() }.onFailure { error = it.readable() + "，请刷新确认结果" }
            }
        }, enabled = !busy && error == null) { Text(ok) } })
}

@Composable
fun RemoteActions(active: Active, detail: Detail) {
    val accounts = LocalApp.current.accounts
    var chooser by remember { mutableStateOf(false) }
    var later by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected, { chooser = true }, { Text("在线收藏") })
        FilterChip(added, { later = true }, { Text("在线稍后再看") })
    }
    if (later) ConfirmWrite(if (added) "从在线稍后再看移除？" else "加入在线稍后再看？",
        detail.video.title, "确定", { later = false }, {
            accounts.scoped(active) { setLater(it, detail.aid, !added) }
        }, { later = false; added = !added })
    if (chooser) {
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var original by remember { mutableStateOf<Set<Long>?>(null) }
        var checked by remember { mutableStateOf(emptySet<Long>()) }
        val scope = rememberCoroutineScope()
        AlertDialog({ if (!busy) chooser = false }, title = { Text("选择在线收藏夹") },
            text = {
                Column {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Load(detail.aid, { accounts.scoped(active) { folders(it, detail.aid) } }) { folders ->
                        LaunchedEffect(folders) {
                            val ids = folders.filter { it.selected }.map { it.id }.toSet()
                            original = ids
                            checked = ids
                            selected = ids.isNotEmpty()
                        }
                        LazyColumn(Modifier.heightIn(max = 360.dp)) {
                            if (folders.isEmpty()) item { Text("暂无可用收藏夹") }
                            items(folders, key = { it.id }) { folder ->
                                val on = folder.id in checked
                                ListItem({ Text(folder.title) }, Modifier.clickable(!busy && original != null) {
                                    checked = if (on) checked - folder.id else checked + folder.id
                                }, leadingContent = { Checkbox(on, null) })
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton({ chooser = false }, enabled = !busy) { Text("取消") } },
            confirmButton = { TextButton({
                busy = true
                val before = original.orEmpty()
                val after = checked
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { accounts.scoped(active) { changeFolders(it, detail.aid, after - before, before - after) } }
                    }
                    busy = false
                    result.onSuccess { selected = after.isNotEmpty(); chooser = false }
                        .onFailure { error = it.readable() + "，请重新打开确认状态" }
                }
            }, enabled = original != null && checked != original && !busy && error == null) { Text("保存") } })
    }
}

@Composable
private fun CreateFolder(active: Active, dismiss: () -> Unit, done: () -> Unit) {
    val accounts = LocalApp.current.accounts
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var intro by remember { mutableStateOf("") }
    var public by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    AlertDialog({ if (!busy) dismiss() }, title = { Text("新建在线收藏夹") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it.take(20) }, label = { Text("名称") }, singleLine = true, enabled = !busy)
                OutlinedTextField(intro, { intro = it.take(100) }, label = { Text("简介（可选）") }, enabled = !busy)
                ListItem({ Text("公开收藏夹") }, trailingContent = {
                    Switch(public, { public = it }, enabled = !busy)
                })
                Text(if (public) "其他人可以看到此收藏夹" else "仅自己可见")
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            TextButton({
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { accounts.scoped(active) { createFolder(it, name.trim(), intro.trim(), public) } }
                    }
                    busy = false
                    result.onSuccess { done() }.onFailure { failure = it.readable() + "，请刷新检查结果" }
                }
            }, enabled = !busy && failure == null && name.isNotBlank()) { Text("创建") }
        })
}
