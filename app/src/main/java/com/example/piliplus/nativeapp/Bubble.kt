package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Module J2. 小站 page for "bubble:<tribee id>" (upstream lib/pages/bubble at the PARITY baseline). Read-only:
// posts by category and sort; a post opens the native dynamic page.

/** 小站 for "bubble:<tribee id>": its posts, by category and sort when the service offers them. */
@Composable
fun BubblePage(route: String, open: Open, back: () -> Unit) {
    val tribe = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
    if (tribe == null) {
        Column(Modifier.fillMaxSize()) {
            Heading("小站", back)
            Text("无效的小站编号", Modifier.padding(20.dp))
        }
        return
    }
    BubbleFeedPage(tribe, open, back)
}

@Composable
private fun BubbleFeedPage(tribe: Long, open: Open, back: () -> Unit) {
    val api = LocalApp.current.api
    var name by rememberSaveable(tribe) { mutableStateOf("") }
    var categories by remember(tribe) { mutableStateOf(emptyList<BubbleCategory>()) }
    var category by rememberSaveable(tribe) { mutableIntStateOf(0) }
    var sorts by remember(tribe) { mutableStateOf(emptyList<BubbleSort>()) }
    // The user's pick; until then the server's current sort is shown and none is sent.
    var sort by rememberSaveable(tribe) { mutableStateOf<Int?>(null) }
    var serverSort by remember(tribe) { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxSize()) {
        Heading(if (name.isBlank()) "小站" else "${name}小站", back)
        // Upstream's first tab is the whole 小站; the others filter by category id.
        if (categories.size > 1) Choices(categories.map { it.name }, category) { category = it }
        if (sorts.isNotEmpty()) Choices(sorts.map { it.text },
            sorts.indexOfFirst { it.type == (sort ?: serverSort) }.coerceAtLeast(0)) { sort = sorts[it].type }
        val categoryId = if (category == 0) null else categories.getOrNull(category)?.id
        ContentWidth(Modifier.weight(1f)) {
            key(tribe, categoryId, sort) {
                val scope = rememberCoroutineScope()
                var posts by remember { mutableStateOf(emptyList<BubblePost>()) }
                var page by remember { mutableIntStateOf(1) }
                var more by remember { mutableStateOf(true) }
                var loading by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                var loaded by remember { mutableStateOf(false) }
                fun load() {
                    if (loading || !more) return
                    loading = true
                    error = null
                    val requested = page
                    scope.launch {
                        try {
                            val feed = api.guest { bubble(tribe, categoryId, sort, requested) }
                            if (requested == 1 && categoryId == null) {
                                if (feed.name.isNotBlank()) name = feed.name
                                if (categories.isEmpty()) categories = feed.categories
                            }
                            if (requested == 1) {
                                sorts = feed.sorts
                                serverSort = feed.sort
                            }
                            val merged = (posts + feed.posts).distinctBy { it.id }
                            // Stop when a page brings nothing new, so a server ignoring page_num cannot loop.
                            more = merged.size > posts.size
                            posts = merged
                            page = requested + 1
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.readable()
                        } finally {
                            loading = false
                            loaded = true
                        }
                    }
                }
                LaunchedEffect(Unit) { load() }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(posts, key = { it.id }) { post ->
                        ListItem({ Text(post.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            Modifier.clickable { open("dynamic:${post.id}") },
                            supportingContent = {
                                val line = listOf(post.author, post.info).filter { it.isNotBlank() }.joinToString(" · ")
                                if (line.isNotEmpty()) Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                if (post.time.isNotBlank()) Text(post.time, style = MaterialTheme.typography.bodySmall)
                            })
                        HorizontalDivider()
                    }
                    item {
                        val failure = error
                        when {
                            loading || !loaded -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            failure != null -> Failure(failure) { load() }
                            posts.isEmpty() -> Text("暂无内容", Modifier.padding(20.dp))
                            more -> TextButton({ load() }, Modifier.fillMaxWidth()) { Text("加载更多") }
                            else -> Text("没有更多了", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
