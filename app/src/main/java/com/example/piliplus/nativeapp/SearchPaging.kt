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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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

// A grid's title, rows and footer must see the same result, even when Compose
// subcomposes a lazy item after the next network response has arrived.
internal data class SearchPageState<T>(
    val items: List<T> = emptyList(),
    val header: SearchAllPage? = null,
    val page: Int = 1,
    val pages: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
    val end: Boolean = false,
    val grid: LazyGridState = LazyGridState(),
    val refreshing: Boolean = false,
)

internal class SearchPager<T>(val filter: Any? = null) {
    var state by mutableStateOf(SearchPageState<T>())
        private set

    fun reload() {
        state = SearchPageState(refreshing = true)
    }

    fun request(previous: SearchPageState<T>) {
        if (state !== previous || previous.loading) return
        val next = if (previous.error == null) previous.page + 1 else previous.page
        state = previous.copy(page = next, error = null, loading = true)
    }

    suspend fun load(
        request: SearchPageState<T>, itemKey: (T) -> String, fetch: suspend (Int) -> SearchBatch<T>,
        firstAid: (Long) -> Unit,
    ) = withContext(Dispatchers.Main.immediate) {
        // Each fetch delegates blocking calls to Bili.guest on IO. Publish the whole
        // result on the UI thread, never from a network continuation during layout.
        if (state !== request || !request.loading) return@withContext
        val batch = try {
            fetch(request.page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            if (state === request) state = request.copy(error = e.readable(), loading = false, refreshing = false)
            return@withContext
        }
        ensureActive()
        if (state !== request) return@withContext
        val pages = batch.pages.takeIf { it > 0 } ?: request.pages
        val merged = (request.items + batch.items).distinctBy(itemKey)
        state = request.copy(
            items = merged,
            header = if (request.page == 1) batch.header else request.header,
            pages = pages,
            end = merged.size == request.items.size || pages in 1..request.page,
            loading = false,
            refreshing = false,
        )
        if (request.page == 1) firstAid(batch.firstAid)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SearchGrid(
    pager: SearchPager<T>, cell: Dp, itemKey: (T) -> String,
    fetch: suspend (Int) -> SearchBatch<T>, modifier: Modifier = Modifier,
    firstAid: (Long) -> Unit = {}, skeleton: Boolean = false,
    prefix: LazyGridScope.(SearchAllPage?, Boolean) -> Unit = { _, _ -> },
    content: @Composable (T) -> Unit,
) {
    val state = pager.state
    key(pager, state.grid) {
        // Leaving the tab cancels a pending request. Resume only that request on return.
        LaunchedEffect(state.page, state.loading) {
            if (state.loading) pager.load(state, itemKey, fetch, firstAid)
        }
        val empty = state.items.isEmpty() && state.header?.groups.isNullOrEmpty()
        PullToRefreshBox(state.refreshing, pager::reload, Modifier.fillMaxSize()) {
            LazyVerticalGrid(GridCells.Adaptive(cell), modifier.fillMaxSize(), state = state.grid,
                contentPadding = PaddingValues(7.dp)) {
                prefix(state.header, state.items.isNotEmpty())
                items(state.items, key = itemKey) { content(it) }
                val placeholders = skeleton && state.loading && empty
                if (placeholders) items(10, key = { "skeleton:$it" }) { SkeletonCover() }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        state.error != null -> Failure(state.error) { pager.request(state) }
                        placeholders -> Spacer(Modifier.height(1.dp))
                        state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        empty -> Failure("没有找到相关结果", pager::reload)
                        !state.end -> TextButton({ pager.request(state) }) { Text("加载更多") }
                        else -> TextButton(pager::reload) { Text("刷新") }
                    }
                }
            }
        }
    }
}
