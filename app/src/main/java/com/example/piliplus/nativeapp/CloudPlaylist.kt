package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.IOException

internal sealed interface CloudSource {
    data class Later(val view: LaterView, val asc: Boolean, val query: String) : CloudSource
    data class Folder(val id: Long, val order: String, val query: String, val scope: Int) : CloudSource
}

internal data class PlaylistPage(val videos: List<Entry>, val tokens: List<String>, val more: Boolean)

internal fun Accounts.playlistPage(active: Active, source: CloudSource, page: Int) = scoped(active) { session ->
    when (source) {
        is CloudSource.Later -> {
            val batch = laterPage(session, page, source.view, source.asc, source.query, active.profile.webKey)
            PlaylistPage(batch.items.map { it.entry }, batch.items.map { it.aid.toString() }, batch.more)
        }
        is CloudSource.Folder -> {
            val batch = favDetail(session, source.id, page, source.order, source.query, source.scope)
            PlaylistPage(batch.items.filter { it.type == FavType.VIDEO && !it.invalid }.map { it.entry() },
                batch.items.map { it.token }, batch.more)
        }
    }
}

// No partial replacement on API failure, account switch, cancellation or a server paging loop.
internal suspend fun readCloudPlaylist(progress: (Int, Int) -> Unit, fetch: (Int) -> PlaylistPage): List<Entry> {
    val videos = linkedMapOf<String, Entry>()
    val pages = mutableSetOf<List<String>>()
    for (page in 1..500) {
        val batch = withContext(Dispatchers.IO) { fetch(page) }
        if (batch.tokens.isNotEmpty() && !pages.add(batch.tokens) || batch.more && batch.tokens.isEmpty())
            throw IOException("服务返回重复或空白分页，原列表已保留")
        for (entry in batch.videos) {
            val id = entry.id.substringBefore('?')
            if (videoId(id) == id && id !in videos) videos[id] = Entry(id, entry.title.take(200))
        }
        progress(page, videos.size)
        if (!batch.more) return videos.values.toList()
    }
    throw IOException("服务返回超过 500 页，原列表已保留")
}

@Composable
internal fun CloudPlaylistButton(active: Active, source: CloudSource, open: Open) {
    key(active, source) { CloudPlaylistControls(active, source, open) }
}

@Composable
private fun CloudPlaylistControls(active: Active, source: CloudSource, open: Open) {
    val app = LocalApp.current
    var visible by remember { mutableStateOf(false) }
    TextButton({ visible = true }) { Text("同步播放列表") }
    if (!visible) return
    var result by remember { mutableStateOf<List<Entry>?>(null) }
    var message by remember { mutableStateOf("正在读取第 1 页") }
    var retry by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf(false) }
    LaunchedEffect(retry) {
        failure = false
        try {
            result = readCloudPlaylist({ page, count -> message = "已读取 $page 页 · $count 个视频" }) {
                app.accounts.playlistPage(active, source, it)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = true
            message = e.readable()
        }
    }
    val videos = result
    fun apply(play: Boolean) {
        val list = VideoPlaylist(app, active.profile.mid)
        synchronized(app.accounts) {
            if ((app.accounts.state.value as? Identity.Signed)?.account !== active || videos.isNullOrEmpty()) return
            list.replace(videos)
        }
        visible = false
        if (play) list.route(list.videos.first().id)?.let(open)
        else app.note("已同步到本机播放列表")
    }
    AlertDialog({ visible = false }, title = { Text("同步播放列表") }, text = {
        Column {
            Text(message)
            when {
                failure -> Unit
                videos == null -> LinearProgressIndicator()
                videos.isEmpty() -> Text("没有可加入的投稿，已保留原列表")
                else -> Text("按当前筛选和排序替换本账号的本机播放列表。跳过失效内容和非投稿，不修改云端。")
            }
        }
    }, confirmButton = {
        if (failure) TextButton({ retry++ }) { Text("重试") }
        else if (!videos.isNullOrEmpty()) {
            TextButton({ apply(false) }) { Text("仅替换") }
            TextButton({ apply(true) }) { Text("替换并播放") }
        }
    }, dismissButton = { TextButton({ visible = false }) { Text("取消") } })
}
