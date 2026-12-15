package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException

// Port of upstream lib/pages/search_panel/all: the 综合 tab. The first page shows the
// bangumi, film, user and live groups above the video results; later pages add videos only.

/**
 * 综合 search results for [keyword]. [showType] receives the index of a type in
 * [SEARCH_TYPE_ORDER] (0 视频, 1 番剧, 2 影视, 3 直播间, 4 用户, 5 专栏) when the user asks for more.
 */
@Composable
fun SearchAllResults(keyword: String, open: Open, showType: (Int) -> Unit) {
    val app = LocalApp.current
    val cell = feedCell(rememberWindowLayout())
    var refresh by remember { mutableIntStateOf(0) }
    key(keyword, refresh) {
        var first by remember { mutableStateOf<SearchAllPage?>(null) }
        var videos by remember { mutableStateOf(emptyList<Entry>()) }
        var page by remember { mutableIntStateOf(1) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var end by remember { mutableStateOf(false) }
        LaunchedEffect(page, attempt) {
            loading = true
            error = null
            val requested = page
            try {
                val data = app.api.guest { searchAll(keyword, requested) }
                if (requested == 1) first = data
                val merged = (videos + data.videos).distinctBy { it.id }
                end = merged.size == videos.size || (data.pages in 1..requested)
                videos = merged
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            }
            loading = false
        }
        val head = first
        val shown = videos
        LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxSize().testTag("searchAll"), contentPadding = PaddingValues(7.dp)) {
            head?.groups?.forEach { group ->
                item(key = "group:" + group.type, span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth()) {
                        SearchAllHeader(group.title, head?.counts?.get(group.type)) {
                            showType(SEARCH_TYPE_ORDER.indexOf(group.type))
                        }
                        SearchAllGroup(group, cell, open)
                    }
                }
            }
            if (shown.isNotEmpty()) {
                item(key = "videos", span = { GridItemSpan(maxLineSpan) }) {
                    SearchAllHeader("相关视频", head?.counts?.get("video")) { showType(0) }
                }
                items(shown, key = { it.id }) { Cover(it, open) }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    error != null -> Failure(error!!) { attempt++ }
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    shown.isEmpty() && head?.groups.isNullOrEmpty() -> Failure("没有找到相关结果") { refresh++ }
                    !end -> TextButton({ page++ }) { Text("加载更多") }
                    else -> TextButton({ refresh++ }) { Text("刷新") }
                }
            }
        }
    }
}

@Composable
private fun SearchAllHeader(title: String, count: Int?, more: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(more) { Text(if (count != null && count > 0) "查看全部 $count 个" else "查看更多") }
    }
}

@Composable
private fun SearchAllGroup(group: SearchGroup, cell: androidx.compose.ui.unit.Dp, open: Open) {
    when (group.type) {
        "bili_user" -> group.entries.forEach { SearchAllUser(it, open) }
        "live_room" -> LazyRow(Modifier.fillMaxWidth()) {
            items(group.entries.size, key = { group.entries[it].id }) { i ->
                Box(Modifier.width(cell + 30.dp)) { Cover(group.entries[i], open) }
            }
        }
        else -> if (group.entries.size == 1) {
            val entry = group.entries.first()
            ListItem({ Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                Modifier.clickable { open(entry.id) },
                supportingContent = { if (entry.by.isNotEmpty()) Text(entry.by) },
                leadingContent = { SearchAllPoster(entry, Modifier.width(80.dp)) })
        } else LazyRow(Modifier.fillMaxWidth()) {
            items(group.entries.size, key = { group.entries[it].id }) { i ->
                val entry = group.entries[i]
                Column(Modifier.width(112.dp).clickable { open(entry.id) }.padding(5.dp)) {
                    SearchAllPoster(entry, Modifier.fillMaxWidth())
                    Text(entry.title, Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall)
                    if (entry.by.isNotEmpty()) Text(entry.by, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SearchAllPoster(entry: Entry, modifier: Modifier) {
    AsyncImage(entry.image, null, modifier.aspectRatio(.75f).clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)
}

@Composable
private fun SearchAllUser(entry: Entry, open: Open) {
    ListItem({ Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { open(entry.id) },
        supportingContent = {
            Text(listOf(entry.info, entry.by).filter { it.isNotEmpty() }.joinToString("\n"),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            AsyncImage(entry.image, null, Modifier.size(48.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)
        })
}
