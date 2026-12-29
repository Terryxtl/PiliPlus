package com.example.piliplus.nativeapp

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal enum class VideoOrder(val label: String) {
    PAUSE("播完暂停"), ORDER("顺序播放"), SINGLE("单个循环"), CYCLE("列表循环"), RELATED("自动连播");

    val advances get() = this == ORDER || this == CYCLE || this == RELATED
}

@Composable
internal fun rememberVideoOrder(local: Boolean, playAll: Boolean): MutableState<VideoOrder> {
    val prefs = LocalApp.current.prefs
    val key = if (local) "cachePlayOrder" else "videoPlayOrder"
    val mode = rememberSaveable(key) {
        val saved = VideoOrder.entries.find { it.name == prefs.getString(key, null) }
        val fallback = if (prefs.getBoolean("autoNext", false)) VideoOrder.ORDER else VideoOrder.PAUSE
        val initial = saved?.takeUnless { local && it == VideoOrder.RELATED }
            ?: if (!local && prefs.getBoolean("videoListCycle", false)) VideoOrder.CYCLE else fallback
        mutableStateOf(if (playAll && !initial.advances) VideoOrder.ORDER else initial)
    }
    return mode
}

internal fun PiliApp.saveVideoOrder(order: VideoOrder, local: Boolean) {
    val edit = prefs.edit().putString(if (local) "cachePlayOrder" else "videoPlayOrder", order.name)
    if (!local) edit.putBoolean("autoNext", order == VideoOrder.RELATED)
        .remove("videoListCycle")
    edit.apply()
}

@Composable
internal fun VideoOrderMenu(mode: VideoOrder, local: Boolean, allowRelated: Boolean, choose: (VideoOrder) -> Unit) {
    val choices = VideoOrder.entries.filterNot { (local || !allowRelated) && it == VideoOrder.RELATED }
    val label = if (mode == VideoOrder.RELATED && !allowRelated) VideoOrder.ORDER.label else mode.label
    TrackMenu("播放模式 · $label", choices.map { it.label }) { choose(choices[it]) }
}

internal fun <T> List<T>.adjacent(index: Int, step: Int, order: VideoOrder): T? {
    if (size < 2 || index !in indices) return null
    return getOrNull(index + step) ?: if (order == VideoOrder.CYCLE) {
        if (step > 0) first() else last()
    } else null
}

// Parts always take priority. A play-all list supersedes the video's season.
internal fun videoStep(
    detail: Detail, index: Int, outer: List<String>, step: Int, order: VideoOrder,
    choosePart: (Int) -> Unit, chooseVideo: (String) -> Unit, allowed: (String) -> Boolean = { true }
): (() -> Unit)? {
    val target = index + step
    if (target in detail.parts.indices) return { choosePart(target) }
    val current = outer.indexOf(detail.video.id)
    if (current >= 0 && outer.size > 1) {
        val video = outer.adjacent(current, step, order) ?: return null
        if (!allowed(video)) return null
        return { chooseVideo(video) }
    }
    val part = detail.parts.indices.toList().adjacent(index, step, order) ?: return null
    return { choosePart(part) }
}

// Store explicit additions only, scoped to the current account. Guest history, signed
// playback offsets, signed media URLs and content:// grants do not belong in this list.
internal class VideoPlaylist(private val app: PiliApp, private val owner: Long) {
    private val prefs = app.getSharedPreferences("video-playlist-$owner", Context.MODE_PRIVATE)
    private val canResume get() = !app.prefs.getBoolean("private", false) && app.prefs.getBoolean("resume", true)
    var videos by mutableStateOf(runCatching {
        JSONArray(prefs.getString("items", "[]") ?: "[]").objects().mapNotNull {
            val id = it.str("id")
            if (videoId(id) == id) Entry(id, it.str("title")) else null
        }.distinctBy { it.id }
    }.getOrDefault(emptyList()))
        private set

    fun replace(items: List<Entry>) {
        videos = items.filter { videoId(it.id) == it.id }.distinctBy { it.id }.map { Entry(it.id, it.title) }
        val changes = prefs.edit().putString("items", JSONArray(videos.map {
            JSONObject().put("id", it.id).put("title", it.title)
        }).toString())
        if (videos.none { it.id == prefs.getString("current", null) }) changes.remove("current").remove("cid")
        changes.apply()
    }

    fun move(id: String, to: Int) {
        val index = videos.indexOfFirst { it.id == id }
        if (index < 0 || to !in videos.indices || index == to) return
        val order = videos.toMutableList()
        val moved = order.removeAt(index)
        order.add(to, moved)
        replace(order)
    }

    fun mark(id: String, cid: Long) {
        if (canResume && videos.any { it.id == id } && cid > 0)
            prefs.edit().putString("current", id).putLong("cid", cid).apply()
    }

    fun route(id: String? = null): String? {
        val saved = if (canResume) prefs.getString("current", null) else null
        val start = videos.firstOrNull { it.id == (id ?: saved) } ?: videos.firstOrNull() ?: return null
        val cid = if (id == null && start.id == saved) prefs.getLong("cid", 0L) else 0L
        return "${start.id}?playlist=1&playlistOwner=$owner" + if (cid > 0) "&cid=$cid" else ""
    }

    fun share() {
        val text = videos.joinToString("\n") { "${it.title} ${REFERER}video/${it.id}/" }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        app.startActivity(Intent.createChooser(send, "分享播放列表").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
internal fun PlaylistPanel(list: VideoPlaylist, current: String?, open: Open, dismiss: () -> Unit) {
    val videos = list.videos
    var editing by remember(list) { mutableStateOf(false) }
    if (editing) {
        PlaylistEditor(list, current) { editing = false }
        return
    }
    AlertDialog(dismiss, title = { Text("播放列表 (${videos.size})") }, text = {
        Column {
            if (videos.isEmpty()) Text("可从视频简介加入播放列表")
            else {
                Row {
                    TextButton({ list.replace(videos.reversed()) }) { Text("倒序") }
                    TextButton(list::share) { Text("分享列表") }
                    TextButton({ editing = true }) { Text("编辑") }
                }
                val index = videos.indexOfFirst { it.id == current }.coerceAtLeast(0)
                LazyColumn(Modifier.heightIn(max = 340.dp), state = rememberLazyListState(index)) {
                    itemsIndexed(videos, key = { _, item -> item.id }) { i, video ->
                        ListItem({
                            Text((if (video.id == current) "▶ " else "${i + 1}. ") + video.title, maxLines = 2)
                        }, Modifier.clickable {
                            dismiss()
                            list.route(video.id)?.let(open)
                        }, trailingContent = {
                            TextButton({ list.replace(videos - video) }, enabled = video.id != current) { Text("移出") }
                        })
                    }
                }
            }
        }
    }, confirmButton = {
        if (videos.isNotEmpty()) TextButton({
            dismiss()
            list.route()?.let(open)
        }) { Text("继续列表") }
    }, dismissButton = { TextButton(dismiss) { Text("关闭") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistEditor(list: VideoPlaylist, current: String?, close: () -> Unit) {
    val videos = list.videos
    var query by remember { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    if (clear) {
        AlertDialog({ clear = false }, title = { Text("清空本机播放列表？") },
            text = { Text("当前播放项会保留，不影响云端。") },
            confirmButton = { TextButton({
                list.replace(videos.filter { it.id == current })
                close()
            }) { Text("确认清空") } },
            dismissButton = { TextButton({ clear = false }) { Text("取消") } })
        return
    }
    val found = remember(videos, query) {
        videos.withIndex().filter { it.value.title.contains(query, true) || it.value.id.contains(query, true) }
    }
    ModalBottomSheet(onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).imePadding()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ clear = true }, enabled = videos.any { it.id != current }) { Text("清空列表") }
                TextButton(close) { Text("完成") }
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                label = { Text("搜索标题或 BV 号") }, singleLine = true)
            if (found.isEmpty()) Text("暂无匹配结果")
            val state = key(query) { rememberLazyListState() }
            LazyColumn(Modifier.heightIn(max = 360.dp), state = state) {
                items(found, key = { it.value.id }) { (i, video) ->
                    Text("${i + 1}. ${video.title}", maxLines = 2)
                    Row(Modifier.fillMaxWidth()) {
                        TextButton({ list.move(video.id, 0) }, Modifier.weight(1f), enabled = i > 0) { Text("置顶") }
                        TextButton({ list.move(video.id, i - 1) }, Modifier.weight(1f), enabled = i > 0) { Text("上移") }
                        TextButton({ list.move(video.id, i + 1) }, Modifier.weight(1f), enabled = i < videos.lastIndex) { Text("下移") }
                        TextButton({ list.replace(videos - video) }, Modifier.weight(1f), enabled = video.id != current) { Text("移出") }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
internal fun PlaylistButtons(list: VideoPlaylist, item: Entry, open: Open) {
    var visible by rememberSaveable { mutableStateOf(false) }
    val added = list.videos.any { it.id == item.id }
    TextButton({ list.replace(list.videos + item) }, enabled = !added) {
        Text(if (added) "已在播放列表" else "加入播放列表")
    }
    TextButton({ visible = true }) { Text("播放列表") }
    if (visible) PlaylistPanel(list, item.id, open) { visible = false }
}

@Composable
internal fun ShelfPlaylist(entries: List<Entry>, open: Open) {
    val app = LocalApp.current
    val owner = signedIn()?.profile?.mid ?: 0L
    val list = remember(owner) { VideoPlaylist(app, owner) }
    var visible by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf(false) }
    val videos = entries.filter { videoId(it.id) == it.id }
    fun start() {
        list.replace(videos)
        list.route(videos.first().id)?.let(open)
    }
    Row {
        if (videos.isNotEmpty()) TextButton({
            if (list.videos.isNotEmpty()) replacing = true else start()
        }) { Text("播放全部") }
        TextButton({ visible = true }) { Text("播放列表") }
    }
    if (visible) PlaylistPanel(list, null, open) { visible = false }
    if (replacing) AlertDialog({ replacing = false }, title = { Text("替换当前播放列表？") },
        text = { Text("将播放当前筛选出的 ${videos.size} 个视频。") },
        confirmButton = { TextButton({ replacing = false; start() }, enabled = videos.isNotEmpty()) { Text("替换并播放") } },
        dismissButton = { TextButton({ replacing = false }) { Text("取消") } })
}

@Composable
internal fun rememberRelated(id: String, seen: Set<String>, enabled: Boolean, switch: (String) -> Unit): () -> Unit {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val owner = signedIn()
    val reader = purposeReader()
    var fetching by remember(id) { mutableStateOf(false) }
    val stillEnabled by rememberUpdatedState(enabled)
    val nextVideo by rememberUpdatedState(switch)
    return {
        if (!fetching) {
            fetching = true
            scope.launch {
                try {
                    val next = reader.read { relatedFor(id, app.relatedRules(owner)) }.firstOrNull { it.id != id && it.id !in seen && videoId(it.id) == it.id }
                    if (!stillEnabled) return@launch
                    if (next != null) nextVideo(next.id) else app.note("暂无可连播的相关推荐")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    app.note(e.readable())
                } finally {
                    fetching = false
                }
            }
        }
    }
}
