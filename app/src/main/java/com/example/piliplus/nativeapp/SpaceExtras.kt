package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

// H5 · 用户空间扩展 (upstream member_audio, member_cheese, member_comic, member_guard, member_shop,
// member_upower_rank, member_video_web). Each list is a composable that Space.kt can show as a
// tab, and every one is also a standalone page through SpaceExtraPage.

/** "更多" button for the space heading: opens the standalone extras pages. */
@Composable
internal fun SpaceExtrasMenu(mid: Long, open: Open) {
    val active = signedIn()
    val app = LocalApp.current
    var report by remember(mid, active) { mutableStateOf(false) }
    if (report && active != null && mid != active.profile.mid)
        WhisperReportDialog(active, mid, "UID $mid") { report = false }
    var shown by remember { mutableStateOf(false) }
    Box {
        IconButton({ shown = true }) { Icon(Icons.Default.MoreVert, "更多空间内容") }
        DropdownMenu(shown, { shown = false }) {
            val share = if (active?.profile?.mid == mid) "分享我的主页" else "分享UP主"
            DropdownMenuItem({ Text(share) }, {
                shown = false
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, "https://space.bilibili.com/$mid")
                }
                app.startActivity(android.content.Intent.createChooser(send, share)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            })
            if (active != null && mid != active.profile.mid) DropdownMenuItem({ Text("举报") }, {
                shown = false
                report = true
            })
            SPACE_EXTRA_KINDS.forEach { (kind, label) ->
                DropdownMenuItem({ Text(label) }, {
                    shown = false
                    open("spaceExtra:$kind:$mid")
                })
            }
        }
    }
}

/** Route page for `spaceExtra:<kind>:<mid>`, `spaceSeason:<mid>:<id>` and `spaceSeries:<mid>:<id>`. */
@Composable
fun SpaceExtraPage(screen: String, open: Open, back: () -> Unit) {
    val route = remember(screen) { parseSpaceExtraRoute(screen) }
    when (route) {
        null -> Column {
            Heading("用户空间", back)
            Text("无效的空间链接", Modifier.padding(20.dp))
        }
        is SpaceExtraRoute.Extra -> Column {
            val name = rememberSpaceName(route.mid)
            val label = SPACE_EXTRA_KINDS.first { it.first == route.kind }.second
            Heading(if (name != null) "$name 的$label" else label, back) {
                if (route.kind == "upower") TextButton({ open(upowerPayRoute(route.mid)) }) { Text("充电") }
                IconButton({ open("user:${route.mid}") }) { Icon(Icons.Default.Person, "进入空间") }
            }
            SpaceExtraContent(route.kind, route.mid, open)
        }
        is SpaceExtraRoute.Collection -> Column {
            var title by rememberSaveable(screen) {
                mutableStateOf(route.name.ifBlank { if (route.series) "系列" else "合集" })
            }
            Heading(title, back) {
                IconButton({ open("user:${route.mid}") }) { Icon(Icons.Default.Person, "进入空间") }
            }
            SpaceSeriesDetail(route.mid, route.id, route.series, open) { if (it.isNotBlank()) title = it }
        }
    }
}

/** The list for one `spaceExtra` kind, for a tab or the standalone page. */
@Composable
internal fun SpaceExtraContent(kind: String, mid: Long, open: Open) {
    when (kind) {
        "videos" -> SpaceWebVideosTab(mid, open)
        "audio" -> SpaceAudioTab(mid, open)
        "cheese" -> SpaceCoursesTab(mid, open)
        "comic" -> SpaceComicsTab(mid, open)
        "guard" -> SpaceGuardTab(mid, open)
        "upower" -> SpaceUpowerTab(mid, open)
        else -> SpaceShopTab(mid, open)
    }
}

@Composable
private fun rememberSpaceName(mid: Long): String? {
    val app = LocalApp.current
    val name by produceState<String?>(null, mid) {
        value = try {
            app.api.guest { spaceCard(mid.toString()) }.name.takeUnless { it.startsWith("UID ") }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    return name
}

/** 音频: rows that open the native audio page. */
@Composable
internal fun SpaceAudioTab(mid: Long, open: Open) {
    val online = signedIn()?.session?.canUseApp() == true && !LocalApp.current.prefs.getBoolean("private", false)
    val api = LocalApp.current.api
    ExtrasPaged<Entry>("audio:$mid", "暂无公开音频", { page -> api.guest { spaceAudio(mid, page) } }, { it.id }) { list ->
        list.firstOrNull()?.id?.let(::audioId)?.let { first ->
            item {
                TextButton({
                    open(if (online) ListenTo(1, mid, first, first).route else "audio:$first")
                }, Modifier.fillMaxWidth()) { Text("播放全部") }
            }
        }
        items(list, key = { it.id }) { EntryLine(it, open) }
    }
}

/** 课程: canonical links open the native course panel. */
@Composable
internal fun SpaceCoursesTab(mid: Long, open: Open) {
    val api = LocalApp.current.api
    ExtrasPaged<Entry>("cheese:$mid", "暂无课程", { page -> api.guest { spaceCourses(mid, page) } }, { it.id }) { list ->
        items(list, key = { it.id }) { EntryLine(it, open) }
    }
}

/** 漫画: rows that open the comic on manga.bilibili.com. */
@Composable
internal fun SpaceComicsTab(mid: Long, open: Open) {
    val api = LocalApp.current.api
    ExtrasPaged<Entry>("comic:$mid", "暂无漫画", { page -> api.guest { spaceComics(mid, page) } }, { it.id }) { list ->
        items(list, key = { it.id }) { EntryLine(it, open) }
    }
}

/** 舰队: the first three on a podium as upstream, then the rest; each opens the member's space. */
@Composable
internal fun SpaceGuardTab(mid: Long, open: Open) {
    val api = LocalApp.current.api
    ExtrasPaged<SpacePerson>("guard:$mid", "暂无舰队成员", { page -> api.guest { spaceGuard(mid, page) } }, { it.mid }) { list ->
        val tops = list.take(3)
        if (tops.isNotEmpty()) item(key = "tops") { GuardPodium(tops, open) }
        items(list.drop(3), key = { it.mid }) { PersonRow(it, null, open) }
    }
}

@Composable
private fun GuardPodium(tops: List<SpacePerson>, open: Open) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
        // Second, first, third, as upstream lays out the podium.
        listOf(1, 0, 2).forEach { index ->
            Box(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) {
                val person = tops.getOrNull(index)
                if (person != null) Column(Modifier.clickable { open(person.route) }.padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(person.face, if (index == 0) 64.dp else 52.dp)
                    Text(person.name, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    if (person.badge.isNotEmpty()) Text(person.badge, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** 充电排行: one list of up to 100, with a chip per privilege tier when the up has several. */
@Composable
internal fun SpaceUpowerTab(mid: Long, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    var tier by rememberSaveable(mid) { mutableIntStateOf(0) }
    var levels by remember(mid) { mutableStateOf(emptyList<UpowerLevel>()) }
    Column {
        if (levels.size > 1) Choices(listOf("全部") + levels.map { "${it.name}(${it.total})" }, tier) { tier = it }
        val type = levels.getOrNull(tier - 1)?.type
        Load(listOf(mid, type, active), { loadUpower(app, active, mid, type) }) { rank ->
            if (type == null && rank.levels.size > 1) LaunchedEffect(rank) { levels = rank.levels }
            ContentWidth {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (rank.people.isEmpty()) item { Text("暂无充电记录", Modifier.padding(20.dp)) }
                    itemsIndexed(rank.people, key = { _, person -> person.mid }) { index, person ->
                        PersonRow(person, index + 1, open)
                    }
                }
            }
        }
    }
}

private suspend fun loadUpower(app: PiliApp, active: Active?, mid: Long, type: Int?): UpowerRank = try {
    app.api.guest { spaceUpowerRank(mid, type) }
} catch (e: IOException) {
    // Read-only: only when the service asks for login and an account is signed in.
    if (active == null || e.message?.startsWith("接口 -101") != true) throw e
    withContext(Dispatchers.IO) { app.accounts.scoped(active) { spaceUpowerRank(it, mid, type) } }
}

/**
 * 商品橱窗, as upstream member_shop: the up's shop items from mall.bilibili.com (an App-signed JSON POST that
 * needs an account here). Read-only; an item opens its card page (bilibili hosts in the system browser,
 * others in the in-app browser).
 */
@Composable
internal fun SpaceShopTab(mid: Long, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    if (active == null) {
        ContentWidth {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("请先登录", style = MaterialTheme.typography.bodyLarge)
                Text("商品橱窗需要登录后查看，也可以在浏览器中查看空间。", Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center)
                TextButton({ app.external("https://space.bilibili.com/$mid") }, Modifier.padding(top = 8.dp)) { Text("在浏览器打开空间") }
            }
        }
        return
    }
    var refresh by remember { mutableIntStateOf(0) }
    key(mid, active, refresh) {
        var items by remember { mutableStateOf(emptyList<ShopItem>()) }
        var cursor by remember { mutableLongStateOf(0L) }
        val visited = remember { mutableSetOf<Long>() }
        var next by remember { mutableStateOf<Long?>(null) }
        var more by remember { mutableStateOf("" to "") }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(cursor, attempt) {
            loading = true
            error = null
            try {
                val page = withContext(Dispatchers.IO) { app.accounts.scoped(active) { spaceShop(it, mid, cursor) } }
                val merged = (items + page.items).distinctBy { it.id }
                visited.add(cursor)
                next = page.next?.takeIf { it !in visited && merged.size > items.size }
                items = merged
                if (page.moreText.isNotEmpty()) more = page.moreText to page.moreRoute
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isSpacePrivate()) {
                    items = emptyList()
                    more = "" to ""
                    next = null
                }
                error = e.spaceMessage()
            }
            loading = false
        }
        val snapshot = items
        ContentWidth {
            LazyColumn(Modifier.fillMaxSize()) {
                items(snapshot, key = { it.id }) { item -> ShopRow(item, open) }
                item(key = "footer") {
                    val failure = error
                    val following = next
                    when {
                        failure != null -> Failure(failure) { attempt++ }
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        following != null -> TextButton({ cursor = following }, Modifier.fillMaxWidth()) { Text("加载更多") }
                        more.first.isNotEmpty() -> FilledTonalButton({ open(more.second) },
                            Modifier.fillMaxWidth().padding(16.dp)) { Text(more.first) }
                        snapshot.isEmpty() -> Failure("暂无商品") { refresh++ }
                        else -> TextButton({ refresh++ }, Modifier.fillMaxWidth()) { Text("刷新") }
                    }
                    if (!loading && (failure != null || snapshot.isEmpty())) {
                        TextButton({ app.external("https://space.bilibili.com/$mid") }, Modifier.fillMaxWidth()) {
                            Text("在浏览器打开空间")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShopRow(item: ShopItem, open: Open) {
    val tap = if (item.route.isEmpty()) Modifier else Modifier.clickable { open(item.route) }
    Row(tap.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(88.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (item.cover.isNotEmpty()) AsyncImage(item.cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            if (item.labels.isNotEmpty()) Text(item.labels, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.price.isNotEmpty()) Text(item.price, style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary)
                if (item.benefit.isNotEmpty()) Text(item.benefit, Modifier.padding(start = 8.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error)
            }
            if (item.source.isNotEmpty()) Text(item.source, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 网页投稿: order, type filters (slist and 课程) and numbered pages, as upstream member_video_web. */
@Composable
internal fun SpaceWebVideosTab(mid: Long, open: Open, includeZones: Boolean = false) {
    val reader = purposeReader()
    var order by rememberSaveable(mid) { mutableIntStateOf(0) }
    // Save the selected filter by its API identity. A reordered tlist must not change the query.
    var tid by rememberSaveable(mid) { mutableIntStateOf(0) }
    var special by rememberSaveable(mid) { mutableStateOf("") }
    var selectedName by rememberSaveable(mid) { mutableStateOf("") }
    var selectedCount by rememberSaveable(mid) { mutableIntStateOf(-1) }
    var tags by remember(mid) { mutableStateOf(emptyList<ArchiveTag>()) }
    var allCount by remember(mid) { mutableIntStateOf(-1) }
    Column {
        Choices(ARCHIVE_ORDERS.map { it.second }, order) { order = it }
        val tag = if (tid == 0 && special.isEmpty()) null else ArchiveTag(tid, special, selectedName, selectedCount)
        val filters = if (tag != null && tags.none { it.tid == tid && it.special == special }) tags + tag else tags
        if (filters.isNotEmpty()) {
            val index = filters.indexOfFirst { it.tid == tid && it.special == special } + 1
            Choices(listOf(if (allCount < 0) "全部类型" else "全部类型 $allCount") + filters.map { it.label }, index) {
                val picked = filters.getOrNull(it - 1)
                tid = picked?.tid ?: 0
                special = picked?.special.orEmpty()
                selectedName = picked?.name.orEmpty()
                selectedCount = picked?.count ?: -1
            }
        }
        val sort = ARCHIVE_ORDERS[order].first
        PagedGrid(listOf("webVideos", reader, mid, sort, tid, special), open, "暂无公开投稿") { page ->
            val result = reader.read { spaceArchive(mid, page, sort, tag, includeZones) }
            if (tag == null) {
                if (result.tags.isNotEmpty() || page == 1) tags = result.tags
                if (result.total >= 0) allCount = result.total
            }
            GridPage(result.items, result.total)
        }
    }
}

/** 合集 / 系列 detail with 默认/倒序 and numbered pages; [named] receives the name when returned. */
@Composable
internal fun SpaceSeriesDetail(mid: Long, id: Long, series: Boolean, open: Open, named: (String) -> Unit = {}) {
    val api = LocalApp.current.api
    var reverse by rememberSaveable(mid, id) { mutableIntStateOf(0) }
    Column {
        Choices(listOf("默认", "倒序"), reverse) { reverse = it }
        val backwards = reverse == 1
        PagedGrid(listOf(if (series) "series" else "season", mid, id, backwards), open,
            if (series) "系列暂无视频" else "合集暂无视频") { page ->
            val result = api.guest { spaceSeriesPage(mid, id, series, page, backwards) }
            named(result.name)
            GridPage(result.items, result.total)
        }
    }
}

private data class GridPage(val items: List<Entry>, val total: Int)

/**
 * A cover grid shown one numbered page at a time, with 上一页/下一页 and a page jump, as upstream
 * BaseVideoWebState. [fetch] runs on the main dispatcher and must switch threads itself
 * (Bili.guest does), so it may update Compose state.
 */
@Composable
private fun PagedGrid(id: Any, open: Open, empty: String, fetch: suspend (Int) -> GridPage) {
    val cell: Dp = feedCell(rememberWindowLayout())
    var refresh by remember { mutableIntStateOf(0) }
    key(id, refresh) {
        var page by rememberSaveable { mutableIntStateOf(1) }
        var attempt by remember { mutableIntStateOf(0) }
        var result by remember { mutableStateOf<GridPage?>(null) }
        var total by rememberSaveable { mutableIntStateOf(-1) }
        var error by remember { mutableStateOf<String?>(null) }
        var jump by remember { mutableStateOf(false) }
        LaunchedEffect(page, attempt) {
            result = null
            error = null
            try {
                val loaded = fetch(page)
                if (loaded.total >= 0) total = loaded.total
                result = loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.spaceMessage()
            }
        }
        val current = result
        val pages = if (total >= 0) extrasPages(total) else page
        val canNext = if (total >= 0) page < pages else (current?.items?.size ?: 0) >= EXTRAS_PAGE_SIZE
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (total >= 0) "共 $total 视频" else "", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ if (page > 1) page-- }, enabled = page > 1) { Text("上一页") }
                TextButton({ jump = true }, enabled = total > EXTRAS_PAGE_SIZE) {
                    Text(if (total >= 0) "$page / $pages" else "第 $page 页")
                }
                TextButton({ page++ }, enabled = current != null && canNext) { Text("下一页") }
            }
            val failure = error
            when {
                failure != null -> Failure(failure) { attempt++ }
                current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                current.items.isEmpty() -> Failure(empty) { refresh++ }
                else -> LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(7.dp)) {
                    gridItems(current.items, key = { it.id }) { Cover(it, open) }
                }
            }
        }
        if (jump) PageJump(page, pages, { jump = false }) { page = it; jump = false }
    }
}

@Composable
private fun PageJump(current: Int, pages: Int, dismiss: () -> Unit, go: (Int) -> Unit) {
    var input by remember { mutableStateOf(current.toString()) }
    val target = input.toIntOrNull()?.takeIf { it in 1..pages }
    AlertDialog(dismiss, title = { Text("跳至") },
        text = {
            OutlinedTextField(input, { value -> input = value.filter(Char::isDigit).take(6) },
                label = { Text("页数（1–$pages）") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ if (target != null) go(target) }, enabled = target != null) { Text("确定") } })
}

/**
 * A text list with load-more paging, retry and an empty state; [content] adds the rows for the
 * merged items (deduplicated by [itemKey]).
 */
@Composable
private fun <T> ExtrasPaged(
    id: Any, empty: String, fetch: suspend (Int) -> ExtrasPage<T>, itemKey: (T) -> Any,
    content: LazyListScope.(List<T>) -> Unit,
) {
    var refresh by remember { mutableIntStateOf(0) }
    key(id, refresh) {
        var entries by remember { mutableStateOf(emptyList<T>()) }
        var page by remember { mutableIntStateOf(1) }
        var more by remember { mutableStateOf(true) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(page, attempt) {
            loading = true
            error = null
            try {
                val batch = fetch(page)
                val merged = (entries + batch.items).distinctBy(itemKey)
                more = batch.more && merged.size > entries.size
                entries = merged
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.spaceMessage()
            }
            loading = false
        }
        val snapshot = entries
        ContentWidth {
            LazyColumn(Modifier.fillMaxSize()) {
                this.content(snapshot)
                item(key = "footer") {
                    val failure = error
                    when {
                        failure != null -> Failure(failure) { attempt++ }
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        snapshot.isEmpty() -> Failure(empty) { refresh++ }
                        more -> TextButton({ page++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                        else -> TextButton({ refresh++ }, Modifier.fillMaxWidth()) { Text("刷新") }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonRow(person: SpacePerson, rank: Int?, open: Open) {
    ListItem({ Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        Modifier.clickable { open(person.route) },
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (rank != null) Text(rank.toString(), Modifier.width(32.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (rank <= 3) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Avatar(person.face, 40.dp)
            }
        },
        trailingContent = { if (person.badge.isNotEmpty()) Text(person.badge, style = MaterialTheme.typography.labelLarge) })
}

@Composable
private fun Avatar(face: String, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        if (face.isNotEmpty()) AsyncImage(face, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Default.Person, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
