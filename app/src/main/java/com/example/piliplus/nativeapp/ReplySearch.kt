package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Upstream lib/pages/video/reply_search_item (ReplySearchPage) and its child list. Upstream opens it
// from the comment composer's 插入内容 and returns the tapped item; [ReplySearchDialog] does the same
// here. The `replySearch:<oid>:<type>` route shows the same search on its own, where a tap opens the item.

private const val KEYWORD_LIMIT = 100

/** Route `replySearch:<oid>:<type>`. The web search does not use the comment area, so oid and type only name the entry. */
@Composable
fun ReplySearchPage(route: String, open: Open, back: () -> Unit) {
    ContentWidth(Modifier.fillMaxSize()) {
        ReplySearchPanel({ open(it.route) }, back, Modifier.fillMaxSize())
    }
}

/** Full-screen picker for the composer's 插入内容. [onPick] gets the tapped result; [close] dismisses. */
@Composable
fun ReplySearchDialog(onPick: (ReplySearchItem) -> Unit, close: () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            ContentWidth(Modifier.fillMaxSize()) {
                ReplySearchPanel(onPick, close, Modifier.fillMaxSize())
            }
        }
    }
}

/** Search field with 清空 and 搜索, then the 视频 / 专栏 tabs, each paging on its own. */
@Composable
fun ReplySearchPanel(onPick: (ReplySearchItem) -> Unit, close: () -> Unit, modifier: Modifier = Modifier) {
    var input by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf("") }
    var round by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val submit: () -> Unit = {
        keyword = input.trim()
        round++
        keyboard?.hide()
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            OutlinedTextField(input, { input = it.take(KEYWORD_LIMIT) }, Modifier.weight(1f).focusRequester(focus),
                placeholder = { Text("搜索") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = {
                    // Upstream: clears the text, or goes back when it is already empty.
                    IconButton({
                        if (input.isNotEmpty()) {
                            input = ""
                            runCatching { focus.requestFocus() }
                        } else close()
                    }) { Icon(Icons.Default.Close, "清空") }
                })
            IconButton(submit) { Icon(Icons.Default.Search, "搜索") }
        }
        TabRow(tab) {
            ReplySearchKind.entries.forEachIndexed { i, kind ->
                Tab(tab == i, { tab = i }, text = { Text(kind.label) })
            }
        }
        // One pager per tab and search, so switching tabs keeps what was loaded.
        val pagers = remember(keyword, round) { ReplySearchKind.entries.associateWith { ReplySearchPager() } }
        val kind = ReplySearchKind.entries[tab]
        key(keyword, round, kind) {
            ReplySearchResults(keyword, kind, pagers.getValue(kind), onPick, Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Stable
private class ReplySearchPager {
    val items = mutableStateListOf<ReplySearchItem>()
    var next by mutableStateOf<Int?>(1)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var loaded by mutableStateOf(false)

    suspend fun more(api: Bili, keyword: String, kind: ReplySearchKind) {
        val page = next ?: return
        if (loading) return
        loading = true
        error = null
        try {
            val result = api.guest { replySearchItems(keyword, kind, page) }
            val seen = items.mapTo(HashSet()) { it.url }
            items.addAll(result.items.filter { seen.add(it.url) })
            next = result.next
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.readable()
        } finally {
            loading = false
        }
    }
}

@Composable
private fun ReplySearchResults(keyword: String, kind: ReplySearchKind, pager: ReplySearchPager,
                               onPick: (ReplySearchItem) -> Unit, modifier: Modifier) {
    if (keyword.isEmpty()) {
        Text("输入关键词搜索视频或专栏", modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val api = LocalApp.current.api
    val scope = rememberCoroutineScope()
    val more = { scope.launch { pager.more(api, keyword, kind) }; Unit }
    LaunchedEffect(pager) { if (!pager.loaded) pager.more(api, keyword, kind) }
    val grid = rememberSaveable(keyword, kind, saver = LazyGridState.Saver) { LazyGridState() }
    val error = pager.error
    Box(modifier) {
        when {
            !pager.loaded && error != null -> Failure(error, more)
            !pager.loaded -> LinearProgressIndicator(Modifier.fillMaxWidth())
            pager.items.isEmpty() -> Text("没有找到相关内容", Modifier.padding(16.dp))
            else -> LazyVerticalGrid(GridCells.Adaptive(340.dp), Modifier.fillMaxSize(), grid,
                contentPadding = PaddingValues(vertical = 6.dp)) {
                items(pager.items, key = { it.url }) { ReplySearchRow(it) { onPick(it) } }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        when {
                            pager.loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            error != null -> Failure(error, more)
                            pager.next != null -> TextButton(more) { Text("加载更多") }
                            else -> Text("没有更多了", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplySearchRow(item: ReplySearchItem, pick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = pick).padding(horizontal = 12.dp, vertical = 5.dp)) {
        Box(Modifier.width(128.dp).aspectRatio(16f / 10f).clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant)) {
            if (item.cover.isNotEmpty()) AsyncImage(item.cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            if (item.duration.isNotEmpty()) Text(item.duration, Modifier.align(Alignment.BottomEnd).padding(4.dp)
                .background(Color.Black.copy(alpha = .6f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
        Column(Modifier.padding(start = 10.dp).weight(1f)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            if (item.up.isNotEmpty()) Text("UP: ${item.up}", Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
