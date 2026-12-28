package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Batch 6 · 在线收藏. Upstream lib/pages/fav (tabs by content type), fav/video (folders),
// fav_detail (header, sort, multi-select 复制/移动/删除, 清除失效内容, 删除收藏夹), fav_create
// (新建与编辑), fav_search (夹内或全部收藏夹检索) and fav_panel (any resource type).
// Routes: account:FAVORITE (via OnlineShelf), favDetail:<id>, favSearch:<id>.
// Every write goes through ConfirmWrite, except fav_panel's own 保存 button, as before.

private val FAV_TABS = listOf("视频", "追番", "追剧", "专栏", "笔记", "话题", "课堂")
private val FAV_ORDERS = listOf("mtime" to "最近收藏", "view" to "最多播放", "pubtime" to "最近投稿")

/** The 在线收藏 page: content-type tabs; the 视频 tab lists folders and opens one in place. */
@Composable
internal fun FavHome(active: Active, open: Open, back: () -> Unit) {
    val layout = rememberWindowLayout()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // The open folder; its id survives opening a video and coming back, the full row does not.
    var folderId by rememberSaveable { mutableLongStateOf(0L) }
    var picked by remember { mutableStateOf<FavFolder?>(null) }
    val folder = picked?.takeIf { it.id == folderId } ?: folderId.takeIf { it > 0 }?.let { FavFolder(it, "收藏夹", 0) }
    val choose: (FavFolder?) -> Unit = { picked = it; folderId = it?.id ?: 0L }
    var refresh by remember { mutableIntStateOf(0) }
    var create by remember { mutableStateOf(false) }
    var first by remember { mutableStateOf<FavFolder?>(null) }
    // Wide windows keep the folders beside the items, so back leaves the page directly.
    val split = tab == 0 && layout.twoPane
    val inFolder = tab == 0 && folder != null && !split
    val leave: () -> Unit = { if (inFolder) { choose(null); refresh++ } else back() }
    BackHandler(inFolder, leave)
    Column(Modifier.fillMaxSize()) {
        val current = folder
        Heading(if (inFolder && current != null) current.title else "在线收藏", leave) {
            if (tab == 0 && !inFolder) {
                IconButton({ create = true }) { Icon(Icons.Default.Add, "新建收藏夹") }
                first?.let { f -> IconButton({ open("favSearch:${f.id}") }) { Icon(Icons.Default.Search, "搜索收藏") } }
                TextButton({ open("favFolderSort") }) { Text("排序") }
            }
            if (!inFolder) IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新在线列表") }
        }
        if (create) FavFolderEditor(active, null, { create = false }) { create = false; refresh++ }
        if (!inFolder) Choices(FAV_TABS, tab) { tab = it }
        val body = Modifier.fillMaxWidth().weight(1f)
        when (tab) {
            0 -> if (split) TwoPane(layout, body, primaryWeight = .36f, primary = { pane ->
                Box(pane) { FavFolders(active, refresh, current?.id, { first = it.firstOrNull() }) { choose(it) } }
            }, secondary = { pane ->
                if (current == null) Box(pane, contentAlignment = Alignment.Center) {
                    Text("选择收藏夹查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else key(current.id, refresh) {
                    FavFolderContent(active, current.id, current, open, pane,
                        edited = { choose(it); refresh++ }, deleted = { choose(null); refresh++ })
                }
            })
            else ContentWidth(body) {
                if (current == null) FavFolders(active, refresh, null, { first = it.firstOrNull() }) { choose(it) }
                else key(current.id) {
                    FavFolderContent(active, current.id, current, open, Modifier.fillMaxSize(),
                        edited = { choose(it) }, deleted = { choose(null); refresh++ })
                }
            }
            1, 2 -> key(tab, refresh) { FavPgcTab(active, tab, refresh, open, body) }
            3 -> FavArticlesBody(active, refresh, open, body)
            4 -> FavNotesBody(active, refresh, open, body)
            5 -> FavTopicsBody(active, refresh, open, body)
            else -> FavCoursesBody(active, refresh, open, body)
        }
    }
}

/** Own folders, paged as upstream fav/video, with cover, intro, count and privacy. */
@Composable
private fun FavFolders(active: Active, refresh: Int, current: Long?, loaded: (List<FavFolder>) -> Unit, pick: (FavFolder) -> Unit) {
    val feed = rememberFavFeed(active, refresh, FavFolder::id) { session, page -> favFolderPage(session, page) }
    LaunchedEffect(feed.items) { loaded(feed.items) }
    LazyColumn(Modifier.fillMaxSize()) {
        items(feed.items, key = { it.id }) { entry -> FolderRow(entry, entry.id == current) { pick(entry) } }
        favFooter(feed, "暂无收藏夹")
    }
}

@Composable
private fun FolderRow(folder: FavFolder, chosen: Boolean, click: () -> Unit) {
    ListItem({ Text(folder.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }, Modifier.clickable(onClick = click),
        leadingContent = {
            if (folder.cover.isNotEmpty()) AsyncImage(folder.cover, null,
                Modifier.size(96.dp, 60.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
            else Icon(if (folder.isPublic) Icons.Default.Star else Icons.Default.Lock, null)
        },
        supportingContent = {
            Column {
                if (folder.intro.isNotBlank()) Text(folder.intro, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf("${folder.count}个内容", folder.privacy).filter(String::isNotEmpty).joinToString(" · "))
            }
        },
        colors = if (chosen) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        else ListItemDefaults.colors())
}

/** Pending write of the detail page, shown as one ConfirmWrite at a time. */
private sealed interface FavWrite {
    data class Remove(val items: List<FavMedia>) : FavWrite
    data class Copy(val copy: Boolean, val target: FavFolder, val items: List<FavMedia>) : FavWrite
    data object Clean : FavWrite
    data object Delete : FavWrite
    data class Follow(val add: Boolean) : FavWrite
}

/**
 * One folder: header, sort, search (this folder or all folders), items with multi-select.
 * [fallback] fills the header until the first page brings the folder's own info. [startScope] 1
 * starts in 全部收藏夹 search mode (upstream fav_search type 1).
 */
@Composable
internal fun FavFolderContent(
    active: Active, folderId: Long, fallback: FavFolder?, open: Open, modifier: Modifier,
    edited: (FavFolder) -> Unit = {}, deleted: () -> Unit = {}, startScope: Int = 0,
) {
    val app = LocalApp.current
    var order by rememberSaveable(folderId) { mutableIntStateOf(0) }
    var input by rememberSaveable(folderId) { mutableStateOf("") }
    var query by rememberSaveable(folderId) { mutableStateOf("") }
    var scope by rememberSaveable(folderId) { mutableIntStateOf(startScope) }
    var revision by remember { mutableIntStateOf(0) }
    var info by remember { mutableStateOf(fallback) }
    var editing by remember { mutableStateOf(false) }
    val searchScope = if (query.isEmpty()) 0 else scope
    Column(modifier) {
        key(order, query, searchScope, revision) {
            var items by remember { mutableStateOf(emptyList<FavMedia>()) }
            var page by remember { mutableIntStateOf(1) }
            var more by remember { mutableStateOf(true) }
            var loading by remember { mutableStateOf(true) }
            var error by remember { mutableStateOf<String?>(null) }
            var attempt by remember { mutableIntStateOf(0) }
            var removed by remember { mutableIntStateOf(0) }
            var selecting by remember { mutableStateOf(false) }
            var checked by remember { mutableStateOf(emptySet<String>()) }
            var picking by remember { mutableStateOf<Boolean?>(null) }
            var write by remember { mutableStateOf<FavWrite?>(null) }
            var menu by remember { mutableStateOf(false) }
            LaunchedEffect(attempt) {
                if (!more) return@LaunchedEffect
                val wanted = page
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        app.accounts.scoped(active) {
                            favDetail(it, folderId, wanted, FAV_ORDERS[order].first, query, searchScope)
                        }
                    }
                }
                result.onSuccess { batch ->
                    if (wanted == 1) batch.info?.let { info = it }
                    items = (items + batch.items).distinctBy { it.token }
                    more = batch.more
                    page = wanted + 1
                }.onFailure { error = it.readable() }
                loading = false
            }
            val folder = info
            val owner = folder == null || folder.mid <= 0 || folder.mid == active.profile.mid
            // Upstream fav_search across all folders offers 复制/移动 only.
            val removable = owner && searchScope == 0
            val count = ((folder?.count ?: 0) - removed).coerceAtLeast(0)
            BackHandler(selecting) { selecting = false; checked = emptySet() }
            fun chosen() = items.filter { it.token in checked }

            if (selecting) SelectionBar(checked.size, { selecting = false; checked = emptySet() },
                { checked = items.map { it.token }.toSet() }) {
                TextButton({ picking = true }, enabled = checked.isNotEmpty()) { Text("复制") }
                TextButton({ picking = false }, enabled = checked.isNotEmpty()) { Text("移动") }
                if (removable) TextButton({ write = FavWrite.Remove(chosen()) }, enabled = checked.isNotEmpty()) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            } else FolderHeader(folder, count, open) {
                if (owner) {
                    TextButton({ selecting = true }, enabled = items.isNotEmpty()) { Text("多选") }
                    TextButton({
                        if (count > 1000) app.note("内容太多啦！超过1000不支持排序") else open("favSort:$folderId")
                    }, enabled = items.isNotEmpty()) { Text("排序") }
                    TextButton({ editing = true }, enabled = folder != null) { Text("编辑信息") }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "收藏夹操作") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("清除失效内容") }, { menu = false; write = FavWrite.Clean })
                            if (folder?.isDefault != true) DropdownMenuItem({
                                Text("删除收藏夹", color = MaterialTheme.colorScheme.error)
                            }, { menu = false; write = FavWrite.Delete })
                        }
                    }
                } else if (folder != null) {
                    val faved = folder.favState == 1
                    TextButton({ write = FavWrite.Follow(!faved) }) { Text(if (faved) "取消收藏" else "收藏") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                OutlinedTextField(input, { input = it.take(90) }, Modifier.weight(1f), singleLine = true,
                    placeholder = { Text("搜索视频") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { query = input.trim() }))
                TextButton({ query = input.trim() }) { Text("搜索") }
                if (!selecting) CloudPlaylistButton(active, CloudSource.Folder(folderId, FAV_ORDERS[order].first, query, searchScope), open)
            }
            if (query.isNotEmpty() && owner) Choices(listOf("本收藏夹", "全部收藏夹"), scope) { scope = it }
            Choices(FAV_ORDERS.map { it.second }, order) { order = it }
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(items, key = { it.token }) { item ->
                    val entry = item.entry()
                    ManageRow(entry, selecting, item.token in checked,
                        click = {
                            when {
                                selecting -> checked = checked.toggle(item.token)
                                entry.id.isNotEmpty() -> open(entry.id)
                                else -> app.note("该内容已失效")
                            }
                        },
                        longClick = if (owner && !selecting) ({ selecting = true; checked = setOf(item.token) }) else null,
                        remove = if (removable && !selecting) ({ write = FavWrite.Remove(listOf(item)) }) else null,
                        dimmed = item.invalid)
                }
                item {
                    val failure = error
                    when {
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        failure != null -> Failure(failure) { error = null; loading = true; attempt++ }
                        more -> TextButton({ loading = true; attempt++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                        items.isEmpty() -> Text(if (query.isEmpty()) "暂无视频" else "未找到相关内容", Modifier.padding(18.dp))
                    }
                }
            }

            picking?.let { copy ->
                FolderPickDialog(active, copy, folderId, { picking = null }) { target ->
                    picking = null
                    write = FavWrite.Copy(copy, target, chosen())
                }
            }
            when (val pending = write) {
                null -> Unit
                is FavWrite.Remove -> ConfirmWrite(
                    if (pending.items.size == 1) "要取消收藏吗？" else "确认删除所选收藏吗？",
                    if (pending.items.size == 1) pending.items.single().title else "共 ${pending.items.size} 个内容",
                    if (pending.items.size == 1) "确定取消" else "确认删除", { write = null },
                    { app.accounts.scoped(active) { dealFavResources(it, pending.items.map(FavMedia::token), emptySet(), setOf(folderId)) } },
                    {
                        write = null
                        val gone = pending.items.map { it.token }.toSet()
                        items = items.filterNot { it.token in gone }
                        removed += gone.size
                        checked = emptySet(); selecting = false
                        app.note("取消收藏")
                    })
                is FavWrite.Copy -> ConfirmWrite(
                    "${if (pending.copy) "复制" else "移动"}到「${pending.target.title}」？", "共 ${pending.items.size} 个内容",
                    if (pending.copy) "确认复制" else "确认移动", { write = null },
                    { app.accounts.scoped(active) { copyOrMoveFav(it, pending.copy, folderId, pending.target.id, pending.items.map(FavMedia::token)) } },
                    {
                        write = null
                        if (!pending.copy) {
                            val gone = pending.items.map { it.token }.toSet()
                            items = items.filterNot { it.token in gone }
                            removed += gone.size
                        }
                        checked = emptySet(); selecting = false
                        app.note(if (pending.copy) "复制成功" else "移动成功")
                    })
                FavWrite.Clean -> ConfirmWrite("清除失效内容？", "将从「${folder?.title ?: "收藏夹"}」中移除所有已失效的内容",
                    "确认清除", { write = null }, { app.accounts.scoped(active) { cleanFavFolder(it, folderId) } },
                    { write = null; app.note("清除成功"); revision++ })
                FavWrite.Delete -> ConfirmWrite("确定删除该收藏夹？", folder?.title ?: "", "确认删除", { write = null },
                    { app.accounts.scoped(active) { deleteFavFolder(it, folderId) } },
                    { write = null; app.note("删除成功"); deleted() })
                is FavWrite.Follow -> ConfirmWrite(if (pending.add) "收藏该收藏夹？" else "取消收藏该收藏夹？",
                    folder?.title ?: "", "确定", { write = null },
                    { app.accounts.scoped(active) { favFolderFollow(it, folderId, pending.add) } },
                    {
                        write = null
                        info = info?.copy(favState = if (pending.add) 1 else 0)
                        app.note(if (pending.add) "收藏成功" else "已取消收藏")
                    })
            }
        }
        val target = info
        if (editing && target != null) {
            FavFolderEditor(active, target, { editing = false }) { saved ->
                editing = false
                info = saved
                edited(saved)
                revision++
            }
        }
    }
}

@Composable
private fun FolderHeader(folder: FavFolder?, count: Int, open: Open, actions: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        if (folder != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (folder.cover.isNotEmpty()) AsyncImage(folder.cover, null,
                Modifier.size(128.dp, 80.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
            Column(Modifier.weight(1f)) {
                Text(folder.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                if (folder.upper.isNotBlank()) Text(folder.upper, Modifier.clickable(folder.mid > 0) { open("user:${folder.mid}") },
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                if (folder.intro.isNotBlank()) Text(folder.intro, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(listOf("共${count}条视频", folder.privacy).filter(String::isNotEmpty).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/**
 * New ([folder] null) or edit folder (upstream fav_create): name up to 20, intro up to 200, privacy,
 * and removing the current cover. The default folder keeps its name and has no intro or cover.
 * Uploading a new cover needs a multipart upload the shared gateway does not offer yet.
 */
@Composable
internal fun FavFolderEditor(active: Active, folder: FavFolder?, dismiss: () -> Unit, saved: (FavFolder) -> Unit) {
    val app = LocalApp.current
    val isDefault = folder?.isDefault == true
    var name by remember { mutableStateOf(folder?.title.orEmpty()) }
    var intro by remember { mutableStateOf(folder?.intro.orEmpty()) }
    var public by remember { mutableStateOf(folder?.isPublic ?: true) }
    var cover by remember { mutableStateOf(folder?.cover.orEmpty()) }
    var confirm by remember { mutableStateOf(false) }
    // The folder the confirmed save returned, handed from ConfirmWrite's submit (IO) to done.
    val result = remember { java.util.concurrent.atomic.AtomicReference<FavFolder?>(null) }
    val title = name.trim()
    if (confirm) {
        ConfirmWrite(if (folder == null) "新建收藏夹？" else "保存收藏夹？",
            listOf("名称：$title", if (public) "公开" else "私密", if (cover.isEmpty() && folder?.cover?.isNotEmpty() == true) "移除封面" else "")
                .filter(String::isNotEmpty).joinToString(" · "),
            if (folder == null) "确认新建" else "确认保存", { confirm = false },
            {
                val returned = app.accounts.scoped(active) { saveFavFolder(it, folder?.id, title, intro.trim(), public, cover) }
                val base = folder?.attr?.takeIf { it >= 0 } ?: 2
                result.set(returned ?: (folder ?: FavFolder(0, title, 0)).copy(title = title, intro = intro.trim(),
                    attr = (base and 1.inv()) or (if (public) 0 else 1), cover = cover))
            },
            {
                confirm = false
                app.note(if (folder == null) "创建成功" else "编辑成功")
                saved(result.get() ?: folder ?: FavFolder(0, title, 0))
            })
        return
    }
    AlertDialog(dismiss, title = { Text(if (folder == null) "新建在线收藏夹" else "编辑收藏夹") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!isDefault && cover.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(cover, "封面", Modifier.size(88.dp, 55.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                    TextButton({ cover = "" }) { Text("移除封面") }
                }
                OutlinedTextField(name, { if (!isDefault) name = it.take(FAV_FOLDER_TITLE_LIMIT) }, label = { Text("名称") },
                    singleLine = true, readOnly = isDefault,
                    supportingText = { Text("${name.length}/$FAV_FOLDER_TITLE_LIMIT") })
                if (!isDefault) OutlinedTextField(intro, { intro = it.take(FAV_FOLDER_INTRO_LIMIT) },
                    label = { Text("简介（可选）") }, minLines = 3,
                    supportingText = { Text("${intro.length}/$FAV_FOLDER_INTRO_LIMIT") })
                ListItem({ Text("公开收藏夹") }, trailingContent = { Switch(public, { public = it }) })
                Text(if (public) "其他人可以看到此收藏夹" else "仅自己可见", style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = {
            TextButton({ if (title.isEmpty()) app.note("名称不能为空") else confirm = true }, enabled = title.isNotEmpty()) {
                Text(if (folder == null) "创建" else "完成")
            }
        })
}

/**
 * 选择在线收藏夹 for any resource (upstream fav_panel): [type] 2 video, 12 audio, 24 番剧/影视 (rid is
 * the ep id). [state] reports whether the item is in any folder, on load and after 保存.
 */
@Composable
internal fun FavFolderPanel(active: Active, rid: Long, type: Int, dismiss: () -> Unit, state: (Boolean) -> Unit = {}) {
    val accounts = LocalApp.current.accounts
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var original by remember { mutableStateOf<Set<Long>?>(null) }
    var checked by remember { mutableStateOf(emptySet<Long>()) }
    var reload by remember { mutableIntStateOf(0) }
    var create by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (create) {
        FavFolderEditor(active, null, { create = false }) { create = false; reload++ }
        return
    }
    AlertDialog({ if (!busy) dismiss() }, title = { Text("选择在线收藏夹") },
        text = {
            Column {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton({ create = true }, enabled = !busy) { Text("新建收藏夹") }
                Load(rid to reload, { accounts.scoped(active) { favFolderAll(it, rid, type) } }) { folders ->
                    LaunchedEffect(folders) {
                        val ids = folders.filter { it.favState == 1 }.map { it.id }.toSet()
                        // Keep the user's ticks across a reload after 新建收藏夹.
                        if (original == null) checked = ids
                        original = ids
                        state(ids.isNotEmpty())
                    }
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        if (folders.isEmpty()) item { Text("暂无可用收藏夹") }
                        items(folders, key = { it.id }) { folder ->
                            val on = folder.id in checked
                            val shown = folder.count + (if (on) 1 else 0) - (if (folder.favState == 1) 1 else 0)
                            ListItem({ Text(folder.title) }, Modifier.clickable(!busy && original != null) {
                                checked = checked.toggle(folder.id)
                            }, leadingContent = { Checkbox(on, null) },
                                supportingContent = {
                                    Text(listOf("${shown}个内容", folder.privacy).filter(String::isNotEmpty).joinToString(" · "))
                                })
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            TextButton({
                busy = true
                val before = original.orEmpty()
                val after = checked
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            accounts.scoped(active) { dealFavResources(it, listOf("$rid:$type"), after - before, before - after) }
                        }
                    }
                    busy = false
                    result.onSuccess { state(after.isNotEmpty()); dismiss() }
                        .onFailure { error = it.readable() + "，请重新打开确认状态" }
                }
            }, enabled = original != null && checked != original && !busy && error == null) { Text("保存") }
        })
}

/** 追番 ([tab] 1) or 追剧 (2) from the account, by follow status 想看/在看/看过 (upstream fav/pgc, read only). */
@Composable
private fun FavPgcTab(active: Active, tab: Int, refresh: Int, open: Open, modifier: Modifier) {
    var status by rememberSaveable(tab) { mutableIntStateOf(2) }
    Column(modifier) {
        Choices(listOf("想看", "在看", "看过"), status - 1) { status = it + 1 }
        key(status) {
            val feed = rememberFavFeed(active, refresh, FavPgc::seasonId) { session, page -> favPgc(session, tab, status, page) }
            ContentWidth(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(feed.items, key = { it.seasonId }) { item -> EntryLine(item.entry, open) }
                    favFooter(feed, if (tab == 1) "暂无追番" else "暂无追剧")
                }
            }
        }
    }
}

/** Routes `favDetail:<id>` (a folder, own or someone's public one) and `favSearch:<id>` (search all own folders). */
@Composable
fun FavFolderPage(screen: String, open: Open, back: () -> Unit) {
    val active = signedIn()
    val search = screen.startsWith("favSearch:")
    val id = screen.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
    var title by remember { mutableStateOf(if (search) "搜索收藏" else "收藏夹") }
    Column(Modifier.fillMaxSize()) {
        Heading(title, back)
        when {
            id == null -> Text("无效的收藏夹编号", Modifier.padding(20.dp))
            active == null -> {
                Text("请先登录", Modifier.padding(16.dp))
                TextButton({ open("login") }, Modifier.padding(horizontal = 8.dp)) { Text("扫码登录") }
            }
            else -> key(active, id) {
                ContentWidth(Modifier.fillMaxWidth().weight(1f)) {
                    FavFolderContent(active, id, null, open, Modifier.fillMaxSize(),
                        edited = { if (!search) title = it.title }, deleted = back, startScope = if (search) 1 else 0)
                }
            }
        }
    }
}
