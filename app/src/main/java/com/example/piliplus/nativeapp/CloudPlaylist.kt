package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
            if (page > 1 && batch.items.isEmpty() && batch.count > 0)
                throw IOException("服务返回不完整的稍后再看分页，原列表已保留")
            PlaylistPage(batch.items.map { it.entry }, batch.items.map { it.aid.toString() }, batch.more)
        }
        is CloudSource.Folder -> {
            val batch = favDetail(session, source.id, page, source.order, source.query, source.scope)
            if (batch.info != null && batch.info.id != source.id)
                throw IOException("服务返回了其他收藏夹，原列表已保留")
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
        if (batch.tokens.isNotEmpty() && !pages.add(batch.tokens.sorted()) || batch.more && batch.tokens.isEmpty())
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
    key(active, active.session, source) { CloudPlaylistControls(active, source, open) }
}

@Composable
private fun CloudPlaylistControls(active: Active, source: CloudSource, open: Open) {
    val app = LocalApp.current
    var visible by remember { mutableStateOf(false) }
    TextButton({ visible = true }) { Text("同步播放列表") }
    if (!visible) return
    val grant = remember { active.session }
    var excluded by remember { mutableStateOf(emptySet<String>()) }
    var preview by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<List<Entry>?>(null) }
    var message by remember { mutableStateOf("正在读取第 1 页") }
    var retry by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf(false) }
    LaunchedEffect(retry) {
        failure = false
        try {
            result = readCloudPlaylist({ page, count -> message = "已读取 $page 页 · $count 个视频" }) {
                if (active.session !== grant) throw Expired()
                app.accounts.playlistPage(active, source, it)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = true
            message = if (e is IOException && e.message?.startsWith("服务") == true) e.message.orEmpty() else e.readable()
        }
    }
    val videos = result?.filterNot { it.id in excluded }
    fun apply(play: Boolean, append: Boolean = false) {
        val list = VideoPlaylist(app, active.profile.mid)
        synchronized(app.accounts) {
            if ((app.accounts.state.value as? Identity.Signed)?.account !== active || active.session !== grant || videos.isNullOrEmpty()) return
            list.replace(if (append) list.videos + videos else videos)
        }
        visible = false
        if (play) list.route(list.videos.first().id)?.let(open)
        else app.note("已同步到本机播放列表")
    }
    AlertDialog({ visible = false }, title = { Text("同步播放列表") }, text = {
        Column {
            Text(message)
            val fetched = result
            if (!fetched.isNullOrEmpty()) {
                Row {
                    TextButton({ preview = !preview }) { Text(if (preview) "收起" else "选择视频") }
                    if (preview) TextButton({ excluded = fetched.map { it.id }.toSet() - excluded }) { Text("反选") }
                    TextButton({ apply(false, append = true) }, enabled = !videos.isNullOrEmpty()) { Text("追加去重") }
                }
                if (preview) LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(fetched, key = { it.id }) { entry ->
                        Row(Modifier.fillMaxWidth().clickable {
                            excluded = if (entry.id in excluded) excluded - entry.id else excluded + entry.id
                        }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(entry.id !in excluded, null)
                            Text(entry.title, maxLines = 2)
                        }
                    }
                }
            }
            when {
                failure -> Unit
                videos == null -> LinearProgressIndicator()
                videos.isEmpty() -> Text("没有可加入的投稿，已保留原列表")
                else -> Text("已选 ${videos.size} 项，按当前顺序追加或替换本账号的本机播放列表，不修改云端。")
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
