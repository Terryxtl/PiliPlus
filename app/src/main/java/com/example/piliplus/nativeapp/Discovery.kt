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
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/**
 * An extra item in a cover's 更多操作 menu. [label] returns null to leave the item out for that entry;
 * [apply] runs the action and returns which entries the list should hide afterwards.
 */
class CoverAction(val label: (Entry) -> String?, val apply: (Entry) -> ((Entry) -> Boolean))

@Composable
fun Cover(entry: Entry, open: Open, actions: List<CoverAction> = emptyList(), hide: ((Entry) -> Boolean) -> Unit = {}) {
    Column(Modifier.clickable { open(entry.id) }.padding(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.65f).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)) {
            ContentImage(entry.image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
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
            if (videoId(entry.id) != null || actions.isNotEmpty()) CoverMenu(entry, actions, hide)
        }
    }
}

@Composable
internal fun CoverMenu(entry: Entry, actions: List<CoverAction>, hide: ((Entry) -> Boolean) -> Unit) {
    val app = LocalApp.current
    val owner = signedIn()?.profile?.mid ?: 0L
    var menu by remember(entry.id, owner) { mutableStateOf(false) }
    Box {
        IconButton({ menu = true }, Modifier.size(32.dp)) { Icon(Icons.Default.MoreVert, "更多操作", Modifier.size(18.dp)) }
        DropdownMenu(menu, { menu = false }) {
            if (videoId(entry.id) != null) for (shelf in listOf(Shelf.LATER, Shelf.FAVORITE)) {
                DropdownMenuItem({ Text(shelf.label) }, {
                    menu = false
                    app.writes.launch { app.library.put(shelf, entry, owner = owner) }
                    app.note("已加入本机${shelf.label}")
                })
            }
            actions.forEach { action ->
                val label = action.label(entry)
                if (label != null) DropdownMenuItem({ Text(label) }, {
                    menu = false
                    hide(action.apply(entry))
                })
            }
        }
    }
}

/** Minimum cover width for feed grids: a little larger on expanded windows, unchanged elsewhere. */
fun feedCell(layout: WindowLayout): Dp = when {
    layout.cardWidth > 0 -> layout.cardWidth.dp
    layout.width == WidthClass.EXPANDED -> 180.dp
    else -> 150.dp
}

internal class FeedState(val id: Any, private val retainRefresh: Boolean = false,
                         private val markRefresh: Boolean = false) {
    var previous by mutableStateOf(emptySet<String>())
        private set
    var entries by mutableStateOf(emptyList<Entry>())
    var end by mutableStateOf(false)
    var page by mutableIntStateOf(1)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)

    fun accept(batch: List<Entry>, paginate: Boolean) {
        val refresh = retainRefresh && page == 1 && revision > 0
        if (refresh) {
            val fresh = batch.distinctBy { it.id }
            val freshIds = fresh.mapTo(hashSetOf()) { it.id }
            val old = if (entries.size > 200) entries.take(50) else entries
            val kept = old.filterNot { it.id in freshIds }
            previous = if (markRefresh && fresh.isNotEmpty()) kept.mapTo(hashSetOf()) { it.id } else emptySet()
            entries = fresh + kept
            end = !paginate || fresh.isEmpty()
        } else {
            val merged = (entries + batch).distinctBy { it.id }
            end = !paginate || merged.size == entries.size
            entries = merged
        }
    }

    fun reload() {
        revision++
        previous = emptySet()
        if (!retainRefresh) entries = emptyList()
        end = false
        page = 1
        error = null
        loading = true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Feed(id: Any, open: Open, paginate: Boolean = true, cell: Dp = 150.dp,
                  retained: FeedState? = null, actions: List<CoverAction> = emptyList(),
                  fetch: suspend (Int) -> List<Entry>) {
    val state = retained ?: remember(id) { FeedState(id) }
    val revision = state.revision
    key(id, revision) {
        val page = state.page
        val grid = rememberLazyGridState()
        LaunchedEffect(page, state.loading) {
            // On back the retained list may already contain this page.
            if (!state.loading) return@LaunchedEffect
            // As in Load, deliver the response on Android's main looper. A test frame
            // clock may otherwise resume the composition inline on the IO worker.
            withContext(Dispatchers.Main.immediate) {
                val result = withContext(Dispatchers.IO) { runCatching { fetch(page) } }
                if (revision != state.revision || page != state.page) return@withContext
                // Retained cards have stable keys. Do not let an existing first card
                // anchor the viewport below the new recommendations or retry prompt.
                if (page == 1 && revision > 0 && !grid.canScrollBackward) grid.requestScrollToItem(0)
                result.onSuccess { batch -> state.accept(batch, paginate) }
                    .onFailure { state.error = it.readable() }
                state.loading = false
            }
        }
        // Capture the same immutable list for both the grid count and cell lookup.
        val visibleEntries = state.entries
        val previous = state.previous
        val boundary = if (previous.isEmpty()) -1 else visibleEntries.indexOfFirst { it.id in previous }
        val error = state.error
        val refreshError = error != null && page == 1 && visibleEntries.isNotEmpty()
        fun retry() { state.error = null; state.loading = true }
        Refreshable(state.loading && page == 1 && revision > 0, { state.reload() }, Modifier.fillMaxSize()) {
            LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxSize().testTag("feed-grid"), state = grid,
                contentPadding = PaddingValues(7.dp)) {
                if (refreshError) item(span = { GridItemSpan(maxLineSpan) }) {
                    Failure(requireNotNull(error), ::retry)
                }
                fun LazyGridScope.cards(rows: List<Entry>) {
                    items(rows, key = { it.id }) {
                        Cover(it, open, actions) { hidden -> state.entries = state.entries.filterNot(hidden) }
                    }
                }
                if (boundary > 0) {
                    cards(visibleEntries.subList(0, boundary))
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        TextButton({ state.reload() }, Modifier.fillMaxWidth()) { Text("上次看到这里 · 点击刷新") }
                    }
                    cards(visibleEntries.subList(boundary, visibleEntries.size))
                } else cards(visibleEntries)
                if (!refreshError) item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        error != null -> Failure(error, ::retry)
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

/**
 * Search page. [hint] is the 搜索默认词 shown as the placeholder; searching with an empty box uses it,
 * as upstream SSearchController.submit.
 */
@Composable
internal fun Search(open: Open, back: () -> Unit, keyword: String = "", hint: String = SearchDefaultWord.value,
                    session: SearchSession = remember { SearchSession() }) {
    val app = LocalApp.current
    val owner = signedIn()?.profile?.mid ?: 0L
    val preferences = rememberSettings(app.prefs)
    val private = AppSettings.incognito.read(preferences)
    val searchHint = if (private) "" else hint
    val keyboard = LocalSoftwareKeyboardController.current
    val layout = rememberWindowLayout()
    var input by rememberSaveable { mutableStateOf(keyword) }
    var term by rememberSaveable { mutableStateOf(keyword) }
    var category by rememberSaveable { mutableIntStateOf(0) }
    var liveTab by rememberSaveable(term) { mutableIntStateOf(0) }
    // The keyword whose video was already opened automatically (upstream hasJump2Video).
    var jumped by rememberSaveable { mutableStateOf("") }
    val allFilters = rememberSearchFilter(term)
    val videoFilters = rememberSearchFilter(term)
    val userFilters = rememberTypeFilters(term)
    val articleFilters = rememberTypeFilters(term)
    session.select(term)
    var revision by remember { mutableIntStateOf(0) }
    val types = mapOf("综合" to "all", "视频" to "video", "番剧" to "media_bangumi", "影视" to "media_ft",
        "直播间" to "live_room", "用户" to "bili_user", "专栏" to "article")
    fun submit(value: String) {
        val text = value.trim().ifEmpty { searchHint.trim() }
        if (text.isEmpty()) return
        keyboard?.hide()
        input = text
        if (term != text) jumped = ""
        // The wide layout keeps the history visible beside the results, so reload it after the write.
        val reload = layout.twoPane
        if (AppSettings.history.read(app.prefs) && !AppSettings.incognito.read(app.prefs)) app.writes.launch {
            app.library.put(Shelf.QUERY, Entry(text, text), owner = owner)
            if (reload) withContext(Dispatchers.Main) { revision++ }
        }
        // An exact av or BV number opens the video and keeps its results below, as upstream.
        val video = searchJumpRoute(text)
        if (video != null) {
            term = text
            jumped = text
            open(video)
            return
        }
        val id = incomingRoute(text) ?: contentRoute(text)
        if (id != null) open(id) else term = text
    }
    // Upstream onPushDetail: digits equal to the first result's aid open that video once per keyword.
    val firstAid: (Long) -> Unit = { aid ->
        val current = term
        val route = searchAidRoute(current, aid)
        if (route != null && jumped != current) {
            jumped = current
            open(route)
        }
    }
    var showFilters by remember(term, category) { mutableStateOf(false) }
    val dismiss = { showFilters = false }
    val onFilter = { keyboard?.hide(); showFilters = true }
    SearchLayout(showFilters, dismiss, filters = {
        when (types.values.elementAt(category)) {
            "all" -> SearchFilterSheet(allFilters, dismiss)
            "video" -> SearchFilterSheet(videoFilters, dismiss)
            "article" -> SearchTypeFilterSheet(articleFilters, users = false, dismiss)
            "bili_user" -> SearchTypeFilterSheet(userFilters, users = true, dismiss)
        }
    }) {
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            OutlinedTextField(input, { input = it.take(200); if (input.isEmpty()) term = "" },
                Modifier.weight(1f), placeholder = {
                    Text(searchHint.ifBlank { "关键词或 BV 号" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }, singleLine = true,
                shape = RoundedCornerShape(28.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit(input) }),
                trailingIcon = { if (input.isNotEmpty()) IconButton({ input = ""; term = ""; revision++ }) {
                    Icon(Icons.Default.Clear, "清空输入")
                } })
            TextButton({ submit(input) }) { Text("搜索") }
        }
        var hints by remember { mutableStateOf(emptyList<String>()) }
        LaunchedEffect(input, term, private, AppSettings.suggest.read(preferences)) {
            hints = emptyList()
            if (input.isBlank() || input == term || input.contains("://") || videoId(input) != null ||
                AppSettings.incognito.read(app.prefs) || !AppSettings.suggest.read(app.prefs)) return@LaunchedEffect
            delay(350)
            val text = input.trim()
            hints = withContext(Dispatchers.IO) { runCatching { app.api.suggestions(text) }.getOrDefault(emptyList()) }
        }
        val suggestions: @Composable (Modifier) -> Unit = { modifier ->
            LazyColumn(modifier) {
                items(hints) { word ->
                    ListItem({ Text(word) }, Modifier.clickable { submit(word) }, leadingContent = { Icon(Icons.Default.Search, null) })
                }
            }
        }
        val showTrending = AppSettings.hot.read(preferences)
        val showDiscovery = AppSettings.discovery.read(preferences) && !private
        val discover: @Composable (Modifier) -> Unit = { modifier ->
            LazyColumn(modifier.padding(horizontal = 16.dp)) {
                if (private) item { Text("无痕模式 · 已隐藏搜索历史", Modifier.padding(vertical = 12.dp)) }
                else item {
                    Heading("搜索历史") {
                        TextButton({ app.writes.launch {
                            app.library.remove(Shelf.QUERY, owner = owner)
                            withContext(Dispatchers.Main) { revision++ }
                        } }) { Text("清空") }
                    }
                    Load(revision to owner, { app.library.list(Shelf.QUERY, owner) }) { list ->
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            list.forEach { SuggestionChip({ submit(it.title) }, { Text(it.title) }) }
                        }
                    }
                }
                if (showDiscovery) item { DiscoveryWords(::submit) }
                if (showTrending) item {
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
            val current = term
            val type = types.values.elementAt(category)
            when (type) {
                "all" -> SearchFilterBar(allFilters, onFilter)
                "video" -> SearchFilterBar(videoFilters, onFilter)
            }
            if (type == "live_room") Choices(LiveSearchType.entries.map { it.label }, liveTab) { liveTab = it }
            when {
                type == "all" -> {
                    val filter = allFilters.filter
                    SearchAllResults(current, open, filter, firstAid, session.tab(type, filter)) { category = it + 1 }
                }
                type == "live_room" && liveTab == 1 -> AnchorResults(current, open, session.anchors) {}
                else -> {
                    val typed = when (type) {
                        "article" -> SearchTypeFilterBar(articleFilters, users = false, onFilter)
                        "bili_user" -> SearchTypeFilterBar(userFilters, users = true, onFilter)
                        else -> null
                    }
                    val video = if (type == "video") videoFilters.filter else null
                    val cell = if (type == "bili_user") 300.dp else feedCell(layout)
                    SearchGrid(session.tab(type, video ?: typed), cell, Entry::id, fetch = { page ->
                        app.api.guest {
                            when {
                                video != null -> searchVideos(current, page, video).batch()
                                type == "live_room" -> liveSearch(current, LiveSearchType.ROOM, page).let {
                                    SearchBatch(it.rooms, it.pages)
                                }
                                else -> searchPage(current, type, page, filter = typed)
                            }
                        }
                    }, firstAid = firstAid, skeleton = type == "article" || type == "video") {
                        if (type == "bili_user") SearchAllUser(it, open) else Cover(it, open)
                    }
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
