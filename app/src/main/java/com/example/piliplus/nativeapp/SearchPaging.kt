package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

// One session per search destination, including searches opened from a video's tags.
// Keep at most the active keyword and one set of pages per tab, outside the Bundle.
internal class SearchSession {
    private var keyword = ""
    private val tabs = mutableMapOf<String, SearchPager<Entry>>()
    var anchors = SearchPager<LiveAnchor>()
        private set

    fun select(term: String) {
        if (keyword == term) return
        keyword = term
        tabs.clear()
        anchors = SearchPager()
    }

    fun tab(type: String, filter: Any? = null): SearchPager<Entry> =
        tabs[type]?.takeIf { it.filter == filter } ?: SearchPager<Entry>(filter).also { tabs[type] = it }
}

internal class SearchPager<T>(val filter: Any? = null) {
    var grid = LazyGridState()
    var items by mutableStateOf(emptyList<T>())
    var header by mutableStateOf<SearchAllPage?>(null)
    var page by mutableIntStateOf(1)
    var revision by mutableIntStateOf(0)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var end by mutableStateOf(false)
    var pages = 0

    fun reload() {
        grid = LazyGridState()
        revision++
        items = emptyList()
        header = null
        page = 1
        pages = 0
        error = null
        loading = true
        end = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SearchGrid(
    pager: SearchPager<T>, cell: Dp, itemKey: (T) -> String,
    fetch: suspend (Int) -> SearchBatch<T>, modifier: Modifier = Modifier,
    firstAid: (Long) -> Unit = {}, skeleton: Boolean = false,
    prefix: LazyGridScope.(SearchAllPage?) -> Unit = {},
    content: @Composable (T) -> Unit,
) {
    val revision = pager.revision
    key(pager, revision) {
        val page = pager.page
        LaunchedEffect(page, pager.loading) {
            // Leaving the tab cancels a pending request. Resume only that request on return.
            if (!pager.loading) return@LaunchedEffect
            val batch = try {
                fetch(page)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (pager.revision == revision) {
                    pager.error = e.readable()
                    pager.loading = false
                }
                return@LaunchedEffect
            }
            ensureActive()
            if (pager.revision != revision) return@LaunchedEffect
            if (page == 1) pager.header = batch.header
            if (batch.pages > 0) pager.pages = batch.pages
            val merged = (pager.items + batch.items).distinctBy(itemKey)
            pager.end = merged.size == pager.items.size || pager.pages in 1..page
            pager.items = merged
            pager.loading = false
            if (page == 1) firstAid(batch.firstAid)
        }
        val visible = pager.items
        val header = pager.header
        val empty = visible.isEmpty() && header?.groups.isNullOrEmpty()
        PullToRefreshBox(pager.loading && page == 1 && revision > 0, pager::reload, Modifier.fillMaxSize()) {
            LazyVerticalGrid(GridCells.Adaptive(cell), modifier.fillMaxSize(), state = pager.grid,
                contentPadding = PaddingValues(7.dp)) {
                prefix(header)
                items(visible, key = itemKey) { content(it) }
                val placeholders = skeleton && pager.loading && empty
                if (placeholders) items(10, key = { "skeleton:$it" }) { SkeletonCover() }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val error = pager.error
                    when {
                        error != null -> Failure(error) { pager.error = null; pager.loading = true }
                        placeholders -> Spacer(Modifier.height(1.dp))
                        pager.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        empty -> Failure("没有找到相关结果", pager::reload)
                        !pager.end -> TextButton({ pager.page = page + 1; pager.loading = true }) { Text("加载更多") }
                        else -> TextButton(pager::reload) { Text("刷新") }
                    }
                }
            }
        }
    }
}
