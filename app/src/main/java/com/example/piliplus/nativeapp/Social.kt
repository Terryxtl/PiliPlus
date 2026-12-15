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
    DynamicTimeline(active, types.values.elementAt(category), refresh, open)
}
