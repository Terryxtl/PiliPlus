package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// Course ss and ep identifiers must never be passed to the bangumi player.
@Composable
internal fun CourseDownloads(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val identity by app.accounts.state.collectAsState()
    val owner = (identity as? Identity.Signed)?.account
    val ref = route.substringAfter(':')
    val episode = ref.startsWith("ep")
    val id = ref.drop(2).positiveId() ?: return
    Column {
        Heading("课程详情", back) {
            TextButton({ app.external("${REFERER}cheese/play/$ref") }) { Text("官网播放") }
        }
        if (identity == Identity.Checking) {
            LinearProgressIndicator()
            return@Column
        }
        Load(route to owner?.session, {
            val param = (if (episode) "ep_id" else "season_id") to id
            val kind = OfflineKind.COURSE
            val result = if (owner == null) app.api.guest { api(kind.view, param) }
                else app.accounts.scoped(owner) { signedRoot(kind.view, it, mapOf(param)) }
            val season = if (episode) result.obj("data").optLong("season_id") else id
            if (season <= 0) throw OfflineError("服务未提供可验证的课程编号")
            val catalog = result.cacheCatalog(kind, season)
            if (episode && catalog.episodes.none { it.target.id == id })
                throw OfflineError("服务未明确授权此课时离线缓存")
            catalog
        }) { catalog ->
            val queue = app.offline
            val snapshot by queue.snapshot.collectAsState()
            val group = catalog.episodes.firstOrNull()?.target?.group
            val saved = snapshot.items.filter { it.group == group }.associateBy { it.cid }
            var index by remember { mutableStateOf<Int?>(null) }
            LazyColumn(contentPadding = PaddingValues(16.dp)) {
                item {
                    Text(catalog.name, style = MaterialTheme.typography.titleLarge)
                    Text("仅显示服务明确允许离线的课时。付费、试看和受保护内容请前往官网。")
                    if (catalog.episodes.isEmpty()) Text("没有明确授权的可缓存分集")
                    else TextButton({ index = if (episode) catalog.episodes.indexOfFirst { it.target.id == id } else 0 }) {
                        Text("缓存课程")
                    }
                }
                itemsIndexed(catalog.episodes, key = { _, row -> row.target.id }) { i, row ->
                    val item = saved[row.cid]?.takeIf { it.episode == row.target }
                    ListItem({
                        Text((if (episode && row.target.id == id) "当前 · " else "") + "P${row.number} ${row.title}")
                    }, supportingContent = { if (row.duration > 0) Text(clock(row.duration / 1000)) },
                        trailingContent = {
                            when {
                                item == null -> TextButton({ index = i }) { Text("缓存此课") }
                                item.state == OfflineState.READY -> TextButton({ open("cache:${item.key}") }) { Text("离线播放") }
                                else -> TextButton({ open("downloads") }) { Text("查看队列") }
                            }
                        })
                }
            }
            index?.let {
                val detail = Detail(Entry(checkNotNull(group), catalog.name), 0, "",
                    catalog.episodes.map { row -> Part(row.cid, row.title) }, offlineAllowed = true)
                CacheDialog(detail, it, open, catalog) { index = null }
            }
        }
    }
}
