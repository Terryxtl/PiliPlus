package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException

// Upstream: lib/pages/live_search, lib/pages/live_room/contribution_rank, lib/pages/live_follow.

/** 直播搜索: rooms as a cover grid, anchors as a list. Digits alone open that room, as upstream. */
@Composable
internal fun LiveSearchPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val keyboard = LocalSoftwareKeyboardController.current
    val layout = rememberWindowLayout()
    var input by rememberSaveable { mutableStateOf("") }
    var term by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableIntStateOf(0) }
    // Result counts per category for the current term; -1 until that category has loaded.
    val counts = remember(term) { mutableStateListOf(-1, -1) }
    fun submit() {
        val text = input.trim()
        if (text.isEmpty()) return
        keyboard?.hide()
        val room = if (text.all { it in '0'..'9' }) text.toLongOrNull() else null
        if (room != null && room > 0) open("live:$room") else term = text
    }
    Column {
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            OutlinedTextField(input, { input = it.take(100); if (input.isEmpty()) term = "" },
                Modifier.weight(1f), placeholder = { Text("搜索房间或主播") }, singleLine = true,
                shape = RoundedCornerShape(28.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = { if (input.isNotEmpty()) IconButton({ input = ""; term = "" }) {
                    Icon(Icons.Default.Clear, "清空输入")
                } })
            TextButton({ submit() }) { Text("搜索") }
        }
        if (term.isEmpty()) return@Column
        val types = LiveSearchType.entries
        Choices(types.mapIndexed { i, type ->
            if (counts[i] >= 0) "${type.label} ${counts[i]}" else type.label
        }, category) { category = it }
        val current = term
        when (types[category]) {
            LiveSearchType.ROOM -> Feed(listOf("liveSearch", current), open, cell = feedCell(layout)) { page ->
                val hits = app.api.guest { liveSearch(current, LiveSearchType.ROOM, page) }
                counts[0] = hits.total
                // Past the last page the service repeats results; an empty batch ends the feed.
                if (hits.pages in 1 until page) emptyList() else hits.rooms
            }
            LiveSearchType.USER -> AnchorResults(current, open) { counts[1] = it }
        }
    }
}

@Composable
internal fun AnchorResults(term: String, open: Open, found: (Int) -> Unit) {
    val app = LocalApp.current
    var refresh by remember { mutableIntStateOf(0) }
    key(term, refresh) {
        var anchors by remember { mutableStateOf(emptyList<LiveAnchor>()) }
        var page by remember { mutableIntStateOf(1) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var end by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(page, attempt) {
            loading = true
            error = null
            try {
                val hits = app.api.guest { liveSearch(term, LiveSearchType.USER, page) }
                val merged = (anchors + hits.anchors).distinctBy { it.route }
                end = merged.size == anchors.size || (hits.pages > 0 && page >= hits.pages)
                anchors = merged
                found(hits.total)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            }
            loading = false
        }
        val visible = anchors
        LazyVerticalGrid(GridCells.Adaptive(300.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
            items(visible, key = { it.route }) { AnchorRow(it, open) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    error != null -> Failure(error!!) { attempt++ }
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 14.dp))
                    visible.isEmpty() -> Failure("暂无内容") { refresh++ }
                    !end -> TextButton({ page++ }) { Text("加载更多") }
                    else -> TextButton({ refresh++ }) { Text("刷新") }
                }
            }
        }
    }
}

@Composable
private fun LiveAvatar(url: String) {
    AsyncImage(url, null, Modifier.size(42.dp).clip(CircleShape)
        .background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)
}

@Composable
private fun AnchorRow(anchor: LiveAnchor, open: Open) {
    ListItem({
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(anchor.name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (anchor.live) Surface(Modifier.padding(start = 8.dp), shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.secondaryContainer) {
                Text("直播中", Modifier.padding(5.dp, 1.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }, Modifier.clickable { open(anchor.route) },
        supportingContent = {
            Text(listOfNotNull(anchor.area.takeIf(String::isNotBlank)?.let { "分区: $it" },
                "关注数: ${countText(anchor.fans)}").joinToString("    "), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = { LiveAvatar(anchor.face) },
        trailingContent = {
            // The row opens the anchor's space; the room keeps its own button.
            if (anchor.mid > 0 && anchor.roomId > 0) TextButton({ open("live:${anchor.roomId}") }) { Text("进入直播间") }
        })
}

/** 贡献榜: 在线榜/日榜/周榜/月榜 of one room, opened from the live room without a route. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveContributionSheet(roomId: Long, ruid: Long, open: Open, dismiss: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Text("贡献榜", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium)
        Choices(LiveRankType.entries.map { it.label }, tab) { tab = it }
        val type = LiveRankType.entries[tab]
        key(type) {
            RankList(roomId, ruid, type) { uid ->
                dismiss()
                open("user:$uid")
            }
        }
    }
}

@Composable
private fun RankList(roomId: Long, ruid: Long, type: LiveRankType, pick: (Long) -> Unit) {
    val app = LocalApp.current
    var refresh by remember { mutableIntStateOf(0) }
    key(refresh) {
        var people by remember { mutableStateOf(emptyList<LiveContributor>()) }
        var page by remember { mutableIntStateOf(1) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var end by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(page, attempt) {
            loading = true
            error = null
            try {
                val batch = app.api.guest { liveContribution(roomId, ruid, type, page) }
                val merged = (people + batch).distinctBy { it.uid to it.name }
                end = batch.size < LIVE_RANK_PAGE_SIZE || merged.size == people.size
                people = merged
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            }
            loading = false
        }
        val visible = people
        val colors = MaterialTheme.colorScheme
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
            itemsIndexed(visible, key = { i, item -> "$i:${item.uid}" }) { i, person ->
                ListItem({ Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    Modifier.clickable(enabled = person.uid > 0) { pick(person.uid) },
                    supportingContent = if (person.medal.isBlank()) null else {
                        { Text(person.medal, style = MaterialTheme.typography.bodySmall) }
                    },
                    leadingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("${i + 1}", Modifier.width(32.dp), textAlign = TextAlign.Center,
                                fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (i < 3) colors.primary else colors.outline)
                            LiveAvatar(person.face)
                        }
                    },
                    trailingContent = if (type == LiveRankType.ONLINE) {
                        { Text(person.score.toString(), color = colors.outline) }
                    } else null)
            }
            item {
                when {
                    error != null -> Failure(error!!) { attempt++ }
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 14.dp))
                    visible.isEmpty() -> Failure("暂无数据") { refresh++ }
                    !end -> TextButton({ page++ }) { Text("加载更多") }
                }
            }
        }
    }
}

/** 关注的直播: followed rooms with their live status; shown on the live home only when signed in. */
@Composable
internal fun LiveFollowList(active: Active, open: Open) {
    val app = LocalApp.current
    var live by remember(active) { mutableIntStateOf(-1) }
    Text(if (live >= 0) "${live}人正在直播" else "关注直播", Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        style = MaterialTheme.typography.titleSmall)
    Feed("liveFollow" to active.profile.mid, open, cell = feedCell(rememberWindowLayout())) { page ->
        val known = live
        // Upstream stops once the loaded rooms cover everyone who is live.
        if (page > 1 && known >= 0 && (page - 1) * LIVE_FOLLOW_PAGE_SIZE >= known) return@Feed emptyList()
        val result = app.accounts.scoped(active) { session -> liveFollowing(session, page) }
        live = result.liveCount
        if (result.pages in 1 until page) emptyList() else result.rooms
    }
}
