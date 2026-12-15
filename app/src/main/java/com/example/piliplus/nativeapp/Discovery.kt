package com.example.piliplus.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.*

@Composable
fun Cover(entry: Entry, open: Open) {
    val app = LocalApp.current
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.clickable { open(entry.id) }.padding(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.65f).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)) {
            AsyncImage(entry.image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            if (entry.id.startsWith("live:") && entry.info.isNotBlank()) {
                Surface(Modifier.align(Alignment.BottomStart).padding(5.dp), shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = .88f)) {
                    Text(entry.info, Modifier.padding(5.dp, 2.dp), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Text(entry.title, Modifier.padding(top = 5.dp, start = 2.dp), minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.by, Modifier.weight(1f).padding(start = 2.dp), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (videoId(entry.id) != null) Box {
                IconButton({ menu = true }, Modifier.size(32.dp)) { Icon(Icons.Default.MoreVert, "更多操作", Modifier.size(18.dp)) }
                DropdownMenu(menu, { menu = false }) {
                    for (shelf in listOf(Shelf.LATER, Shelf.FAVORITE)) {
                        DropdownMenuItem({ Text(shelf.label) }, {
                            menu = false
                            app.writes.launch { app.library.put(shelf, entry) }
                            app.note("已加入本机${shelf.label}")
                        })
                    }
                }
            }
        }
    }
}

/** Minimum cover width for feed grids: a little larger on expanded windows, unchanged elsewhere. */
fun feedCell(layout: WindowLayout): Dp = if (layout.width == WidthClass.EXPANDED) 180.dp else 150.dp

internal class FeedState(val id: Any) {
    var entries by mutableStateOf(emptyList<Entry>())
    var end by mutableStateOf(false)
    var page by mutableIntStateOf(1)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)

    fun reload() {
        revision++
        entries = emptyList()
        end = false
        page = 1
        error = null
        loading = true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Feed(id: Any, open: Open, paginate: Boolean = true, cell: Dp = 150.dp,
                  retained: FeedState? = null, fetch: suspend (Int) -> List<Entry>) {
    val state = retained ?: remember(id) { FeedState(id) }
    val revision = state.revision
    key(id, revision) {
        val page = state.page
        LaunchedEffect(page, state.loading) {
            // On back the retained list may already contain this page.
            if (!state.loading) return@LaunchedEffect
            val result = withContext(Dispatchers.IO) { runCatching { fetch(page) } }
            if (revision != state.revision || page != state.page) return@LaunchedEffect
            result.onSuccess { batch ->
                val merged = (state.entries + batch).distinctBy { it.id }
                state.end = !paginate || merged.size == state.entries.size
                state.entries = merged
            }.onFailure { state.error = it.readable() }
            state.loading = false
        }
        // Capture the same immutable list for both the grid count and cell lookup.
        val visibleEntries = state.entries
        PullToRefreshBox(state.loading && page == 1 && revision > 0, { state.reload() }, Modifier.fillMaxSize()) {
            LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxSize(), contentPadding = PaddingValues(7.dp)) {
                items(visibleEntries, key = { it.id }) { Cover(it, open) }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val error = state.error
                    when {
                        error != null -> Failure(error) { state.error = null; state.loading = true }
                        state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        visibleEntries.isEmpty() -> Failure("暂无内容") { state.reload() }
                        !state.end -> TextButton({ state.page = page + 1; state.loading = true }) { Text("加载更多") }
                        else -> TextButton({ state.reload() }) { Text("刷新") }
                    }
                }
            }
        }
    }
}

@Composable
fun Search(open: Open, back: () -> Unit, keyword: String = "") {
    val app = LocalApp.current
    val keyboard = LocalSoftwareKeyboardController.current
    val layout = rememberWindowLayout()
    var input by rememberSaveable { mutableStateOf(keyword) }
    var term by rememberSaveable { mutableStateOf(keyword) }
    var category by rememberSaveable { mutableIntStateOf(0) }
    var order by rememberSaveable { mutableIntStateOf(0) }
    var duration by rememberSaveable { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    val types = mapOf("综合" to "all", "视频" to "video", "番剧" to "media_bangumi", "影视" to "media_ft",
        "直播间" to "live_room", "用户" to "bili_user", "专栏" to "article")
    fun submit(value: String) {
        val text = value.trim()
        if (text.isEmpty()) return
        keyboard?.hide()
        input = text
        // The wide layout keeps the history visible beside the results, so reload it after the write.
        val reload = layout.twoPane
        if (!app.prefs.getBoolean("private", false)) app.writes.launch {
            app.library.put(Shelf.QUERY, Entry(text, text))
            if (reload) withContext(Dispatchers.Main) { revision++ }
        }
        val id = contentRoute(text)
        if (id != null) open(id) else term = text
    }
    Column {
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            OutlinedTextField(input, { input = it.take(200); if (input.isEmpty()) term = "" },
                Modifier.weight(1f), placeholder = { Text("关键词或 BV 号") }, singleLine = true,
                shape = RoundedCornerShape(28.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit(input) }),
                trailingIcon = { if (input.isNotEmpty()) IconButton({ input = ""; term = ""; revision++ }) {
                    Icon(Icons.Default.Clear, "清空输入")
                } })
            TextButton({ submit(input) }) { Text("搜索") }
        }
        var hints by remember { mutableStateOf(emptyList<String>()) }
        LaunchedEffect(input, term) {
            hints = emptyList()
            if (input.isBlank() || input == term || input.contains("://") || videoId(input) != null ||
                app.prefs.getBoolean("private", false)) return@LaunchedEffect
            delay(350)
            val text = input.trim()
            hints = withContext(Dispatchers.IO) { runCatching { app.api.suggestions(text) }.getOrDefault(emptyList()) }
        }
        val suggestions: @Composable (Modifier) -> Unit = { modifier ->
            LazyColumn(modifier) {
                items(hints) { hint ->
                    ListItem({ Text(hint) }, Modifier.clickable { submit(hint) }, leadingContent = { Icon(Icons.Default.Search, null) })
                }
            }
        }
        val discover: @Composable (Modifier) -> Unit = { modifier ->
            LazyColumn(modifier.padding(horizontal = 16.dp)) {
                item {
                    Heading("搜索历史") {
                        TextButton({ app.writes.launch {
                            app.library.remove(Shelf.QUERY)
                            withContext(Dispatchers.Main) { revision++ }
                        } }) { Text("清空") }
                    }
                    Load(revision, { app.library.list(Shelf.QUERY) }) { list ->
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            list.forEach { SuggestionChip({ submit(it.title) }, { Text(it.title) }) }
                        }
                    }
                }
                item {
                    Heading("热搜")
                    Load(Unit, { app.api.trending() }) { list ->
                        list.forEachIndexed { i, keyword ->
                            ListItem({ Text(keyword) }, Modifier.clickable { submit(keyword) },
                                leadingContent = { Text("${i + 1}", color = MaterialTheme.colorScheme.primary) })
                        }
                    }
                }
            }
        }
        val results: @Composable () -> Unit = {
            Choices(types.keys.toList(), category) { category = it }
            if (category == 0) SearchAllResults(term, open) { category = it + 1 }
            else {
                if (category == 1) {
                    Choices(listOf("综合排序", "最多播放", "最新发布", "最多收藏"), order) { order = it }
                    Choices(listOf("全部时长", "10分钟内", "10–30分钟", "30–60分钟", "60分钟以上"), duration) { duration = it }
                }
                val type = types.values.elementAt(category)
                val sort = if (category == 1) listOf("", "click", "pubdate", "stow")[order] else ""
                Feed(listOf(term, category, order, duration), open, cell = feedCell(layout)) {
                    val page = it
                    app.api.guest { search(term, type, page, sort, if (category == 1) duration else 0) }
                }
            }
        }
        if (layout.twoPane) {
            // History and trending stay on the left (suggestions take their place while typing); results fill the right.
            TwoPane(layout, primaryWeight = .36f, primary = { modifier ->
                if (hints.isNotEmpty()) suggestions(modifier) else discover(modifier)
            }) { modifier ->
                Column(modifier) {
                    if (term.isEmpty()) Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("输入关键词或从左侧选择开始搜索", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else results()
                }
            }
        } else if (hints.isNotEmpty()) suggestions(Modifier)
        else if (term.isEmpty()) discover(Modifier)
        else results()
    }
}
