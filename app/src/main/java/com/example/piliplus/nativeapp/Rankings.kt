package com.example.piliplus.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

// One finite response per category. Only positions and selection go in the Bundle.
internal class RankPage(val rules: RcmdRules) {
    var rows by mutableStateOf(emptyList<RankRow>())
    var loading by mutableStateOf(true)
    var revision by mutableIntStateOf(0)
    var error by mutableStateOf<String?>(null)
    fun reload() {
        revision++
        loading = true
        error = null
        rows = emptyList()
    }
}

internal class RankSession {
    var reselect: (() -> Unit)? = null
    private val pages = mutableMapOf<Rank, RankPage>()
    fun page(rank: Rank, rules: RcmdRules): RankPage {
        // Only rules that actually apply to ranked posts invalidate the cached list.
        val applicable = if (rank.rid == null) RcmdRules()
            else rules.copy(minDuration = 0, exemptFollowed = false, disliked = emptySet())
        return pages[rank]?.takeIf { it.rules == applicable } ?: RankPage(applicable).also { pages[rank] = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun Rankings(open: Open, session: RankSession) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val holder = rememberSaveableStateHolder()
    var selected by rememberSaveable { mutableStateOf(Rank.ALL) }
    val rank = selected
    val owner = LocalApp.current.accounts.state.collectAsState().value.forUse(Purpose.RECOMMEND)
    val reader = purposeReader()
    val page = remember(rank, session, owner) { session.page(rank, RcmdRules.read(app.prefs, app.feedbackPrefs(owner))) }
    val actions = remember(app, owner) {
        listOf(CoverAction({ "移除" }) { entry -> { it.id == entry.id } }, blockUploaderAction(app, owner))
    }
    val revision = page.revision
    LaunchedEffect(page, revision) {
        if (!page.loading) return@LaunchedEffect
        withContext(Dispatchers.Main.immediate) {
            // A card menu can block an uploader while this category stays mounted.
            val result = runCatching { reader.read { rankRows(rank, RcmdRules.read(app.prefs, app.feedbackPrefs(owner))) } }
            ensureActive()
            if (revision != page.revision) return@withContext
            result.onSuccess { page.rows = it }.onFailure { page.error = it.readable() }
            page.loading = false
        }
    }
    val rail = rememberScrollState()
    // The restored pixel offset can put the selected category behind the re-expanded home bars.
    // Reconcile it once per selection or re-entry. Don't follow later user scrolls.
    val selectedTab = remember(rank) { BringIntoViewRequester() }
    LaunchedEffect(selectedTab, rail.viewportSize > 0) {
        if (rail.viewportSize > 0) selectedTab.bringIntoView()
    }
    holder.SaveableStateProvider(rank.name) {
        val grid = rememberLazyGridState()
        fun refresh() {
            if (!page.loading) {
                grid.requestScrollToItem(0)
                page.reload()
            }
        }
        fun topOrRefresh() {
            if (grid.canScrollBackward) scope.launch { grid.animateScrollToItem(0) } else refresh()
        }
        DisposableEffect(session, grid, page) {
            session.reselect = ::topOrRefresh
            onDispose { session.reselect = null }
        }
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(72.dp).fillMaxHeight().verticalScroll(rail)) {
                Rank.entries.forEach { item ->
                    val active = rank == item
                    val colors = MaterialTheme.colorScheme
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .then(if (active) Modifier.background(colors.secondaryContainer).bringIntoViewRequester(selectedTab) else Modifier)
                        .testTag("rank-" + item.name)
                        .selectable(active, role = Role.Tab) {
                            if (active) topOrRefresh() else selected = item
                        }, contentAlignment = Alignment.Center) {
                        Text(item.label, color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
                    }
                }
            }
            Refreshable(page.loading && revision > 0, ::refresh, Modifier.weight(1f).fillMaxHeight()) {
                val rows = page.rows
                when {
                    page.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    page.error != null || rows.isEmpty() -> Failure(page.error ?: "暂无内容", ::refresh)
                    else -> LazyVerticalGrid(GridCells.Adaptive(320.dp), Modifier.fillMaxSize().testTag("rank-grid"),
                        state = grid, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(6.dp)) {
                        items(rows, key = { it.entry.id }) { row ->
                            RankCard(row, rank.season != null, open, actions) { hidden ->
                                page.rows = page.rows.filterNot { hidden(it.entry) }
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            TextButton(::refresh) { Text("刷新") }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RankCard(row: RankRow, series: Boolean, open: Open, actions: List<CoverAction>,
                     hide: ((Entry) -> Boolean) -> Unit) {
    val entry = row.entry
    var preview by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = { open(row.route) },
        onLongClick = if (entry.image.isBlank()) null else ({ preview = true })).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth(if (series) .30f else .43f)) {
            val width = maxWidth.coerceAtMost(if (series) 78.dp else 160.dp)
            Box(Modifier.width(width).aspectRatio(if (series) .75f else 1.6f)
                .clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                ContentImage(entry.image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                if (row.badge.isNotBlank()) {
                    val colors = MaterialTheme.colorScheme
                    Surface(Modifier.align(Alignment.TopEnd).padding(4.dp),
                        color = if (row.badge == "充电专属") colors.error else colors.primary,
                        shape = RoundedCornerShape(4.dp)) {
                        Text(row.badge, Modifier.padding(horizontal = 4.dp), maxLines = 1,
                            style = MaterialTheme.typography.labelSmall, overflow = TextOverflow.Ellipsis)
                    }
                }
                row.time?.let {
                    Text(it, Modifier.align(Alignment.BottomEnd).padding(4.dp)
                        .background(Color.Black.copy(alpha = .65f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, color = Color.White)
                }
                row.progress?.let {
                    LinearProgressIndicator(progress = { it }, modifier = Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth().height(3.dp))
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(listOf(row.published, entry.by).filter { it.isNotBlank() }.joinToString("  "),
                    Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!series) CoverMenu(entry, actions, hide)
            }
            if (entry.info.isNotEmpty()) Text(entry.info, style = MaterialTheme.typography.labelSmall)
        }
    }
    if (preview) RankPreview(entry) { preview = false }
}

@Composable
private fun RankPreview(entry: Entry, close: () -> Unit) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun export(save: Boolean) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                val shareUri = withContext(Dispatchers.IO) {
                    val url = requireNotNull(articleImage(entry.image))
                    val bitmap = loadSaveImages(listOf(url))[url] ?: error("封面加载失败")
                    ensureActive()
                    if (save && android.os.Build.VERSION.SDK_INT >= 29) {
                        saveToGallery(app, bitmap, "PiliPlus_${entry.id.replace(':', '_')}")
                        null
                    } else shareCopy(app, bitmap) ?: error("无法分享图片")
                }
                if (shareUri == null) status = "已保存到相册 Pictures/PiliPlus"
                else sharePicture(app, shareUri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.readable()
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(entry.title, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ContentImage(entry.image, entry.title, Modifier.fillMaxWidth().heightIn(max = 420.dp), preview = true)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                status?.let { Text(it) }
                Row {
                    if (gallerySaveAllowed()) TextButton({ export(true) }, enabled = !busy) { Text("保存封面") }
                    TextButton({ export(false) }, enabled = !busy) { Text("分享封面") }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("关闭") } })
}
