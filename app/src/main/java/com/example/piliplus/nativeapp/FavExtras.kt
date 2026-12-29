package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Module H2 · 收藏扩展. Ported from upstream lib/pages/fav/article, fav/cheese, fav/note, fav/topic,
// fav_folder_sort and fav_sort. Routes: favArticles, favCheese, favNotes, favTopics, favFolderSort,
// favSort:<folderId>. Every removal and every saved order goes through ConfirmWrite.

/** Shortcuts to the other kinds of online favorites, for the 在线收藏 page. */
@Composable
fun FavExtrasRow(open: Open) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("收藏的专栏" to "favArticles", "收藏的课程" to "favCheese", "我的笔记" to "favNotes",
            "收藏的话题" to "favTopics", "收藏夹排序" to "favFolderSort").forEach { (label, route) ->
            AssistChip({ open(route) }, { Text(label) })
        }
    }
}

// ---- shared paging ----

internal class FavFeed<T>(private val key: (T) -> Any) {
    var items by mutableStateOf(emptyList<T>())
    var more by mutableStateOf(true)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
    var page = 1

    fun next() {
        if (loading) return
        error = null
        loading = true
        revision++
    }

    fun accept(batch: FavPage<T>) {
        items = (items + batch.items).distinctBy(key)
        more = batch.more
        page++
    }

    fun drop(item: T) {
        val gone = key(item)
        items = items.filterNot { key(it) == gone }
    }
}

@Composable
internal fun <T> rememberFavFeed(
    active: Active, refresh: Int, key: (T) -> Any,
    fetch: AccountApi.(Session, Int) -> FavPage<T>,
): FavFeed<T> {
    val accounts = LocalApp.current.accounts
    val feed = remember(active, refresh) { FavFeed(key) }
    LaunchedEffect(feed, feed.revision) {
        val page = feed.page
        val result = withContext(Dispatchers.IO) {
            runCatching { accounts.scoped(active) { session -> fetch(this, session, page) } }
        }
        withContext(Dispatchers.Main.immediate) {
            result.onSuccess { feed.accept(it) }.onFailure { feed.error = it.readable() }
            feed.loading = false
        }
    }
    return feed
}

internal fun <T> LazyListScope.favFooter(feed: FavFeed<T>, empty: String) {
    item(key = "fav-footer") {
        val error = feed.error
        when {
            feed.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
            error != null -> Failure(error) { feed.next() }
            feed.more -> TextButton({ feed.next() }, Modifier.fillMaxWidth()) { Text("加载更多") }
            feed.items.isEmpty() -> Text(empty, Modifier.padding(18.dp))
        }
    }
}

/** Page frame: heading, the signed-out notice, and a refresh counter for [content]. */
@Composable
private fun FavSigned(
    title: String, open: Open, back: () -> Unit, refreshable: Boolean = true,
    content: @Composable ColumnScope.(Active, Int) -> Unit,
) {
    val active = signedIn()
    var refresh by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Heading(title, back) {
            if (refreshable && active != null) IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新") }
        }
        if (active == null) {
            Text("请先登录", Modifier.padding(16.dp))
            TextButton({ open("login") }, Modifier.padding(horizontal = 8.dp)) { Text("扫码登录") }
            return@Column
        }
        key(active) { content(this@Column, active, refresh) }
    }
}

// ---- fav/article ----

@Composable
internal fun FavArticlesPage(open: Open, back: () -> Unit) = FavSigned("收藏的专栏", open, back) { active, refresh ->
    FavArticlesBody(active, refresh, open, Modifier.weight(1f))
}

/** The 专栏 list without a page frame, for FavArticlesPage and the 专栏 tab of 在线收藏. */
@Composable
internal fun FavArticlesBody(active: Active, refresh: Int, open: Open, modifier: Modifier) {
    val app = LocalApp.current
    val feed = rememberFavFeed(active, refresh, FavArticle::opusId) { session, page -> favArticles(session, page) }
    var remove by remember { mutableStateOf<FavArticle?>(null) }
    ContentWidth(modifier) {
        LazyColumn(Modifier.fillMaxSize()) {
            items(feed.items, key = { it.opusId }) { item -> EntryLine(item.entry, open) { remove = item } }
            favFooter(feed, "暂无收藏的专栏")
        }
    }
    remove?.let { target ->
        ConfirmWrite("确定取消收藏？", target.entry.title, "取消收藏", { remove = null },
            { app.accounts.scoped(active) { unfavOpus(it, target.opusId) } },
            { remove = null; feed.drop(target); app.note("已取消收藏") })
    }
}

// ---- fav/cheese ----

@Composable
internal fun FavCoursesPage(open: Open, back: () -> Unit) = FavSigned("收藏的课程", open, back) { active, refresh ->
    FavCoursesBody(active, refresh, open, Modifier.weight(1f))
}

/** The 课程 list without a page frame, also the 课堂 tab of 在线收藏. */
@Composable
internal fun FavCoursesBody(active: Active, refresh: Int, open: Open, modifier: Modifier) {
    val app = LocalApp.current
    val feed = rememberFavFeed(active, refresh, FavCourse::seasonId) { session, page -> favCourses(session, page) }
    var remove by remember { mutableStateOf<FavCourse?>(null) }
    ContentWidth(modifier) {
        LazyColumn(Modifier.fillMaxSize()) {
            item(key = "fav-course-hint") {
                Text("选择课程查看分集与播放权限", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(feed.items, key = { it.seasonId }) { item ->
                EntryLine(item.entry, open) { remove = item }
                EpisodeCacheButton(OfflineKind.COURSE, item.seasonId, null, open)
            }
            favFooter(feed, "暂无收藏的课程")
        }
    }
    remove?.let { target ->
        ConfirmWrite("确定取消收藏该课堂？", target.entry.title, "取消收藏", { remove = null },
            { app.accounts.scoped(active) { unfavCourse(it, target.seasonId) } },
            { remove = null; feed.drop(target); app.note("已取消收藏") })
    }
}

// ---- fav/topic ----

@Composable
internal fun FavTopicsPage(open: Open, back: () -> Unit) = FavSigned("收藏的话题", open, back) { active, refresh ->
    FavTopicsBody(active, refresh, open, Modifier.weight(1f))
}

/** The 话题 list without a page frame, also the 话题 tab of 在线收藏. */
@Composable
internal fun FavTopicsBody(active: Active, refresh: Int, open: Open, modifier: Modifier) {
    val app = LocalApp.current
    val feed = rememberFavFeed(active, refresh, FavTopic::id) { session, page -> favTopics(session, page) }
    var remove by remember { mutableStateOf<FavTopic?>(null) }
    ContentWidth(modifier) {
        LazyColumn(Modifier.fillMaxSize()) {
            items(feed.items, key = { it.id }) { topic ->
                EntryLine(Entry("topic:${topic.id}", "# ${topic.name}"), open) { remove = topic }
            }
            favFooter(feed, "暂无收藏的话题")
        }
    }
    remove?.let { target ->
        ConfirmWrite("确定取消收藏？", "# ${target.name}", "取消收藏", { remove = null },
            { app.accounts.scoped(active) { unfavTopic(it, target.id) } },
            { remove = null; feed.drop(target); app.note("已取消收藏") })
    }
}

// ---- fav/note ----

@Composable
internal fun FavNotesPage(open: Open, back: () -> Unit) = FavSigned("我的笔记", open, back) { active, refresh ->
    FavNotesBody(active, refresh, open, Modifier.weight(1f))
}

/** 未发布/公开笔记 with the reader, without a page frame; also the 笔记 tab of 在线收藏. */
@Composable
internal fun FavNotesBody(active: Active, refresh: Int, open: Open, modifier: Modifier) = Column(modifier) {
    val layout = rememberWindowLayout()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val drafts = rememberFavFeed(active, refresh, FavNote::key) { session, page -> favNotes(session, page, false) }
    val published = rememberFavFeed(active, refresh, FavNote::key) { session, page -> favNotes(session, page, true) }
    var selected by remember(refresh) { mutableStateOf<FavNote?>(null) }
    val feed = if (tab == 0) drafts else published
    val list: @Composable (Modifier) -> Unit = { box ->
        Column(box) {
            Choices(listOf("未发布笔记", "公开笔记"), tab) { tab = it; selected = null }
            LazyColumn(Modifier.fillMaxSize()) {
                items(feed.items, key = { it.key }) { note -> NoteLine(note, note.key == selected?.key) { selected = note } }
                favFooter(feed, "暂无笔记")
            }
        }
    }
    val current = selected
    if (layout.twoPane) TwoPane(layout, Modifier.weight(1f), primaryWeight = .45f, primary = list, secondary = { pane ->
        if (current == null) Box(pane, contentAlignment = Alignment.Center) {
            Text("选择笔记查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else NoteReader(current, open, pane, null)
    })
    else if (current == null) ContentWidth(Modifier.weight(1f)) { list(Modifier.fillMaxSize()) }
    else {
        BackHandler { selected = null }
        ContentWidth(Modifier.weight(1f)) { NoteReader(current, open, Modifier.fillMaxSize()) { selected = null } }
    }
}

@Composable
private fun NoteLine(note: FavNote, chosen: Boolean, pick: () -> Unit) {
    ListItem({ Text(note.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }, Modifier.clickable(onClick = pick),
        supportingContent = {
            Text(listOf(note.summary, note.message).filter(String::isNotBlank).joinToString("\n"),
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            if (note.cover.isNotEmpty()) AsyncImage(note.cover, null,
                Modifier.size(106.dp, 66.dp).clip(RoundedCornerShape(9.dp)), contentScale = ContentScale.Crop)
        },
        colors = if (chosen) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        else ListItemDefaults.colors())
}

/** Upstream opens notes in a web view; here a published note reads natively as a 专栏, the rest open in the browser. */
@Composable
private fun NoteReader(note: FavNote, open: Open, modifier: Modifier, close: (() -> Unit)?) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (close != null) TextButton(close) { Text("返回笔记列表") }
        if (note.cover.isNotEmpty()) AsyncImage(note.cover, null,
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
        SelectionContainer { Text(note.title, style = MaterialTheme.typography.titleLarge) }
        if (note.message.isNotBlank()) Text(note.message, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (note.summary.isNotBlank()) SelectionContainer { Text(note.summary, style = MaterialTheme.typography.bodyLarge) }
        Text(if (note.route != null) "公开笔记可以在应用内阅读全文，编辑请在浏览器中进行"
            else "未发布的笔记只能在浏览器中查看全文和编辑",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            note.route?.let { route -> Button({ open(route) }) { Text("阅读全文") } }
            if (note.webUrl.isNotEmpty()) OutlinedButton({ open(note.webUrl) }) { Text("在浏览器打开") }
        }
    }
}

// ---- fav_folder_sort ----

@Composable
internal fun FavFolderSortPage(open: Open, back: () -> Unit) =
    FavSigned("收藏夹排序", open, back, refreshable = false) { active, refresh ->
        val app = LocalApp.current
        Load(active to refresh, { app.accounts.scoped(active) { folders(it) } }) { loaded ->
            var order by remember(loaded) { mutableStateOf(loaded) }
            var ask by remember { mutableStateOf(false) }
            val changed = order.map { it.id } != loaded.map { it.id }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("默认收藏夹固定在最前", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ ask = true }, enabled = changed) { Text("保存排序") }
            }
            // Long-press a handle to drag; the default folder (first) neither moves nor is passed.
            val reorder = rememberReorderState(
                canMove = { from, to -> order.firstOrNull()?.id.let { first -> from != first && to != first } },
                move = { from, to -> reorderByKey(order, from, to) { it.id }?.let { order = it } })
            ContentWidth {
                LazyColumn(Modifier.fillMaxSize(), state = reorder.list) {
                    if (order.isEmpty()) item { Text("暂无收藏夹", Modifier.padding(18.dp)) }
                    itemsIndexed(order, key = { _, folder -> folder.id }) { index, folder ->
                        ListItem({ Text(folder.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            Modifier.reorderRow(reorder, folder.id),
                            supportingContent = {
                                Text(if (index == 0) "默认收藏夹 · ${folder.count} 个内容" else "${folder.count} 个内容")
                            },
                            trailingContent = {
                                if (index > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                                    MoveButtons(folder.title, index > 1, index < order.lastIndex,
                                        { moveFolder(order, index, index - 1)?.let { order = it } },
                                        { moveFolder(order, index, index + 1)?.let { order = it } })
                                    DragHandle(reorder, folder.id, "拖动排序 ${folder.title}")
                                }
                            })
                    }
                }
            }
            if (ask) ConfirmWrite("保存收藏夹排序？", "将按当前顺序保存 ${order.size} 个收藏夹", "保存", { ask = false },
                { app.accounts.scoped(active) { sortFolders(it, order.map(Folder::id)) } },
                { ask = false; app.note("排序完成"); back() })
        }
    }

@Composable
internal fun MoveButtons(title: String, up: Boolean, down: Boolean, moveUp: () -> Unit, moveDown: () -> Unit) {
    Row {
        IconButton(moveUp, enabled = up) { Icon(Icons.Default.KeyboardArrowUp, "上移 $title") }
        IconButton(moveDown, enabled = down) { Icon(Icons.Default.KeyboardArrowDown, "下移 $title") }
    }
}

// ---- fav_sort ----

/** "favSort:<folderId>": reorder a folder's items with up and down buttons, then save the moves. */
@Composable
internal fun FavSortPage(route: String, open: Open, back: () -> Unit) =
    FavSigned("收藏内容排序", open, back, refreshable = false) { active, refresh ->
        val folder = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
        if (folder == null) Text("无效的收藏夹编号", Modifier.padding(20.dp))
        else FavSortList(active, refresh, folder, back, Modifier.weight(1f))
    }

@Composable
private fun FavSortList(active: Active, refresh: Int, folder: Long, back: () -> Unit, modifier: Modifier) {
    val app = LocalApp.current
    Column(modifier) {
        val feed = rememberFavFeed(active, refresh, FavSortItem::token) { session, page -> favSortItems(session, folder, page) }
        var order by remember { mutableStateOf(emptyList<FavSortItem>()) }
        var moves by remember { mutableStateOf(emptyList<String>()) }
        var ask by remember { mutableStateOf(false) }
        // The order after the last finished move, to tell whether a drag changed anything.
        var settled by remember { mutableStateOf(emptyList<FavSortItem>()) }
        LaunchedEffect(feed.items) {
            val known = order.map { it.token }.toSet()
            order = order + feed.items.filter { it.token !in known }
            settled = order
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (moves.isEmpty()) "长按拖动或用上移、下移调整顺序" else "已调整 ${moves.size} 次",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ ask = true }, enabled = moves.isNotEmpty()) { Text("保存排序") }
        }
        fun move(from: Int, to: Int) {
            moveFavItem(order, from, to)?.let { (next, token) -> order = next; settled = next; moves = moves + token }
        }
        // A drag moves the row locally and records one upstream move token when it is dropped.
        val reorder = rememberReorderState(
            canMove = { _, _ -> true },
            move = { from, to -> reorderByKey(order, from, to) { it.token }?.let { order = it } },
            finished = { key ->
                val index = order.indexOfFirst { it.token == key }
                if (index >= 0 && settled.indexOfFirst { it.token == key } != index) {
                    favMoveToken(order, index)?.let { moves = moves + it }
                }
                settled = order
            })
        ContentWidth(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), state = reorder.list) {
                itemsIndexed(order, key = { _, item -> item.token }) { index, item ->
                    ListItem({ Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        Modifier.reorderRow(reorder, item.token),
                        supportingContent = { if (item.by.isNotEmpty()) Text(item.by, maxLines = 1) },
                        leadingContent = {
                            if (item.cover.isNotEmpty()) AsyncImage(item.cover, null,
                                Modifier.size(96.dp, 60.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MoveButtons(item.title, index > 0, index < order.lastIndex,
                                    { move(index, index - 1) }, { move(index, index + 1) })
                                DragHandle(reorder, item.token, "拖动排序 ${item.title}")
                            }
                        })
                }
                favFooter(feed, "收藏夹为空")
            }
        }
        if (ask) ConfirmWrite("保存排序？", "共调整 ${moves.size} 次，保存后按新顺序显示", "保存", { ask = false },
            { app.accounts.scoped(active) { sortFavorites(it, folder, moves) } },
            { ask = false; app.note("排序完成"); back() })
    }
}
