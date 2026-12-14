package com.example.piliplus.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun FollowAction(active: Active, mid: Long) {
    val app = LocalApp.current
    if (mid == active.profile.mid) return
    var ask by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    Load(mid to revision, { app.accounts.scoped(active) { following(it, mid) } }) { following ->
        Row(Modifier.padding(horizontal = 14.dp)) {
            FilterChip(following, { ask = true }, { Text(if (following) "已关注 · 在线" else "在线关注") })
        }
        if (ask) ConfirmWrite(if (following) "取消关注？" else "关注这个用户？", "UID $mid", "确认",
            { ask = false }, { app.accounts.scoped(active) { follow(it, mid, !following) } },
            { ask = false; revision++ })
    }
}

@Composable
fun Following(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    Column {
        Heading("在线关注", back)
        if (active == null) {
            Text("请先登录", Modifier.padding(16.dp))
            return@Column
        }
        var sort by remember { mutableIntStateOf(0) }
        var page by remember { mutableIntStateOf(1) }
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            Choices(listOf("最近关注", "最常访问"), sort) { sort = it; page = 1 }
            Load(Triple(active, sort, page), { app.accounts.scoped(active) { follows(it, page, sort == 1) } }) { result ->
                LazyColumn {
                    if (result.users.isEmpty()) item { Text("暂无关注", Modifier.padding(16.dp)) }
                    items(result.users) { EntryLine(it, open) }
                    item {
                        Row {
                            TextButton({ page-- }, enabled = page > 1) { Text("上一页") }
                            TextButton({ page++ }, enabled = page * 20 < result.total) { Text("下一页") }
                        }
                    }
                }
            }
        } }
    }
}

@Composable
fun AccountUpdates(active: Active, open: Open) {
    val accounts = LocalApp.current.accounts
    var category by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    val types = mapOf("全部" to "all", "投稿" to "video", "番剧" to "pgc", "专栏" to "article")
    Heading("动态") {
        IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新动态") }
        TextButton({ open("dynamicCreate") }) { Text("发动态") }
        TextButton({ open("topics") }) { Text("话题") }
        TextButton({ open("following") }) { Text("在线关注") }
    }
    Choices(types.keys.toList(), category) { category = it }
    key(active, category, refresh) {
        val type = types.values.elementAt(category)
        var entries by remember { mutableStateOf(emptyList<Post>()) }
        var offset by remember { mutableStateOf<String?>("") }
        var error by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }
        var count by remember { mutableIntStateOf(0) }
        LaunchedEffect(count) {
            val next = offset ?: return@LaunchedEffect
            val result = withContext(Dispatchers.IO) {
                runCatching { accounts.scoped(active) { timeline(it, type, next) } }
            }
            result.onSuccess {
                entries = (entries + it.posts).distinctBy(Post::id)
                offset = it.next
            }.onFailure { error = it.readable() }
            loading = false
        }
        val snapshot = entries
        LazyColumn {
            items(snapshot, key = { it.id }) { post ->
                val entry = post.entry
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    TextButton({ open("user:" + entry.mid) }, enabled = entry.mid.toLongOrNull() != null) { Text(entry.by) }
                    Text(entry.info, Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.bodySmall)
                }
                Column(Modifier.fillMaxWidth().clickable { open(entry.id) }.padding(horizontal = 16.dp)) {
                    Text(entry.title)
                    if (entry.image.isNotEmpty())
                        coil.compose.AsyncImage(entry.image, null, Modifier.fillMaxWidth().heightIn(max = 240.dp))
                    Text(when { entry.id.startsWith("BV") -> "播放视频"; entry.id.startsWith("article:") -> "阅读专栏"; entry.id.startsWith("dynamic:") -> "查看动态"; else -> "浏览器查看原文" },
                        Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.primary)
                }
                HorizontalDivider()
            }
            item {
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    error != null -> Failure(error!!) { loading = true; error = null; count++ }
                    offset != null -> TextButton({ loading = true; count++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                    entries.isEmpty() -> Text("暂无动态", Modifier.padding(18.dp))
                }
            }
        }
    }
}
