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
import kotlinx.coroutines.*

@Composable
internal fun Action(label: String, icon: ImageVector, action: () -> Unit) {
    ListItem({ Text(label) }, Modifier.clickable(onClick = action),
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) })
}

@Composable
fun Mine(open: Open) {
    ContentWidth(Modifier.verticalScroll(rememberScrollState())) { Column(Modifier.fillMaxWidth()) {
        Heading("我的") {
            TextButton({ open("accounts") }) { Text("账号管理") }
            TextButton({ open("messages") }) { Text("消息中心") }
            IconButton({ open("settings") }) { Icon(Icons.Default.Settings, "打开设置") }
        }
        AccountCard(open)
        val identity by LocalApp.current.accounts.state.collectAsState()
        val active = (identity as? Identity.Signed)?.account
        if (active != null) OnlineLibrary(open, active)
        else identity.forUse(Purpose.HISTORY)?.let { PlaybackConsent(it, null) }
        HorizontalDivider(Modifier.padding(16.dp))
        val icons = listOf(Icons.Default.PlayArrow, Icons.AutoMirrored.Filled.List, Icons.Default.Star,
            Icons.Default.CheckCircle, Icons.Default.Favorite, Icons.Default.Person, Icons.Default.Email)
        val routes = listOf("shelf:LOCAL", "shelf:HISTORY", "shelf:FAVORITE", "shelf:LATER",
            "shelf:SERIES", "shelf:FOLLOW", "myReplies")
        MineOrder.indices(LocalAppearance.current).forEach { i ->
            Action(MineOrder.names[i], icons[i]) { open(routes[i]) }
        }
        HorizontalDivider(Modifier.padding(16.dp))
        Action("设置", Icons.Default.Settings) { open("settings") }
    } }
}

@Composable
fun Toggle(shelf: Shelf, entry: Entry, label: String) {
    val app = LocalApp.current
    val owner = signedIn()?.profile?.mid ?: 0L
    var active by remember(entry.id, shelf, owner) { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(entry.id, shelf, owner) {
        active = withContext(Dispatchers.IO) { app.library.progress(shelf, entry.id, owner) != null }
    }
    FilterChip(active == true, {
        val enable = active == false
        active = null
        scope.launch {
            withContext(Dispatchers.IO) {
                if (enable) app.library.put(shelf, entry, owner = owner) else app.library.remove(shelf, entry.id, owner)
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
            if (entry.image.isNotEmpty()) ContentImage(entry.image, null,
                Modifier.size(106.dp, 66.dp).clip(RoundedCornerShape(9.dp)), contentScale = ContentScale.Crop)
        },
        trailingContent = {
            if (remove != null) IconButton(remove) { Icon(Icons.Default.Delete, "移除") }
        })
}

@Composable
fun ShelfPage(shelf: Shelf, open: Open, back: () -> Unit, startQueue: Boolean = false) {
    val app = LocalApp.current
    val owner = signedIn()?.profile?.mid ?: 0L
    var filter by rememberSaveable(owner) { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var clear by remember(owner) { mutableStateOf(false) }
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
            app.library.remove(shelf, id, owner)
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
            Load(revision to owner, { app.library.list(shelf, owner) }) { entries ->
                val result = entries.filter { it.title.contains(filter, true) || it.by.contains(filter, true) }
                if (local) {
                    OfflineShelf(startQueue, filter, result, open) { remove(it) }
                    return@Load
                }
                if (shelf == Shelf.FAVORITE || shelf == Shelf.LATER) ShelfPlaylist(result, open)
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
