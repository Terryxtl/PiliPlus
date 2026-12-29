package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// The current video's download permission does not carry over to neighbouring uploads.
internal fun Bili.collectionDetail(row: UgcEpisode): Detail {
    if (row.charging) throw OfflineError("服务未授权充电专属内容离线缓存")
    val detail = detail(row.bvid)
    if (!detail.offlineAllowed || detail.video.id != row.bvid ||
        row.aid > 0 && detail.aid != row.aid || detail.parts.count { it.cid == row.cid } != 1)
        throw OfflineError("服务未明确授权缓存此合集分集")
    return detail
}

@Composable
internal fun CollectionCacheButton(season: UgcSeason, id: String, open: Open) {
    val app = LocalApp.current
    val queue = app.offline
    var visible by remember(id, queue) { mutableStateOf(false) }
    FilterChip(false, { visible = true }, { Text("缓存合集") })
    if (!visible) return
    val snapshot by queue.snapshot.collectAsState()
    val episodes = remember(season) { season.episodes.distinctBy { it.bvid } }
    val saved = snapshot.items.associateBy { it.key }
    var pending by remember { mutableStateOf<UgcEpisode?>(null) }
    var prepared by remember { mutableStateOf<Detail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pending) {
        val row = pending ?: return@LaunchedEffect
        try {
            prepared = app.api.guest { collectionDetail(row) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.readable()
            pending = null
        }
    }
    val detail = prepared
    if (detail != null) {
        CacheDialog(detail, detail.parts.indexOfFirst { it.cid == pending?.cid }, open, null) { visible = false }
        return
    }
    val dismiss = { visible = false }
    AlertDialog(dismiss, title = { Text(season.title) }, text = {
        Column {
            Text("选择投稿，核对授权后可选择分 P 和画质。")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (pending != null) LinearProgressIndicator()
            LazyColumn(Modifier.heightIn(max = 360.dp),
                state = rememberLazyListState(episodes.indexOfFirst { it.bvid == id }.coerceAtLeast(0))) {
                itemsIndexed(episodes, key = { _, row -> row.bvid }) { i, row ->
                    val existing = saved["${row.bvid}-${row.cid}"]
                    val status = when {
                        row.charging -> "充电专属，无法缓存"
                        existing?.state == OfflineState.READY -> "已缓存"
                        existing != null -> "已加入队列"
                        else -> "选择分 P"
                    }
                    ListItem({ Text("${i + 1}. ${row.title}") }, supportingContent = { Text(status) },
                        modifier = Modifier.clickable(enabled = pending == null && !row.charging) {
                            error = null
                            pending = row
                        })
                }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("关闭") } })
}
