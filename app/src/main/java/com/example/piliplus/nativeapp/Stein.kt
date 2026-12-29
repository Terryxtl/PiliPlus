package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class SteinChoice(val id: Long, val cid: Long, val option: String)
internal data class SteinEdge(val version: Long, val choices: List<SteinChoice>, val window: LongRange? = null)

// cc14046 only consumes the first question on completion. A bounded, absolute
// millisecond window can additionally offer its choices during playback. No implicit
// action, default submission, script, or remote state change happens on timeout.
private fun JSONObject.choiceWindow(): LongRange? {
    val question = obj("edges").list("questions").firstOrNull() ?: return null
    if (question.has("start_time_r") || question.has("condition")) return null
    val start = question.str("start_time").toLongOrNull()?.takeIf { it in 0..MAX_POSITION } ?: return null
    val length = question.str("duration").toLongOrNull()?.takeIf { it in 250..120000 } ?: return null
    return start until start + length
}

// Upstream cc14046, pages/video/view.dart: the first question at completion.
// Never interpret arbitrary node actions, expressions, URLs or malformed options.
internal fun parseChoices(data: JSONObject): List<SteinChoice> {
    data.requirePlayable()
    if (data.isNull("edges")) {
        require(data.has("edges") || data.str("edge_id").positiveId() != null ||
            data.optBoolean("is_leaf") || data.optInt("is_leaf") == 1)
        return emptyList()
    }
    val edges = data.getJSONObject("edges")
    if (edges.isNull("questions")) return emptyList()
    val questions = edges.getJSONArray("questions")
    if (questions.length() == 0) return emptyList()
    edges.requirePlayable()
    val question = questions.getJSONObject(0)
    question.requirePlayable()
    val choices = question.getJSONArray("choices")
    return choices.objects().mapNotNull {
        if (!it.playbackAllowed() || it.str("condition").isNotBlank()) return@mapNotNull null
        val id = it.str("id").positiveId() ?: return@mapNotNull null
        val cid = it.str("cid").positiveId() ?: return@mapNotNull null
        val option = (it.opt("option") as? String)?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        SteinChoice(id, cid, option)
    }.distinctBy { it.id }.also { require(choices.length() == 0 || it.isNotEmpty()) }
}

internal data class SteinNode(val cid: Long, val edgeId: Long? = null, val version: Long? = null)

internal fun Bili.readEdge(bvid: String, node: SteinNode): SteinEdge {
    require(videoId(bvid) == bvid && node.cid > 0)
    val version = node.version ?: requireNotNull(api("/x/player/wbi/v2", "bvid" to bvid, "cid" to node.cid)
        .obj("data").obj("interaction").str("graph_version").positiveId())
    val params = buildList<Pair<String, Any>> {
        add("bvid" to bvid)
        add("graph_version" to version)
        node.edgeId?.let { add("edge_id" to it) }
    }
    val data = api("/x/stein/edgeinfo_v2", *params.toTypedArray()).getJSONObject("data")
    if (data.has("cid")) require(data.str("cid").positiveId() == node.cid)
    if (node.edgeId != null && !data.isNull("edge_id")) require(data.str("edge_id").positiveId() == node.edgeId)
    return SteinEdge(version, parseChoices(data), data.choiceWindow())
}

// Each traversal owns its own request and player, even for loops sharing a CID.
internal class SteinVisit(val node: SteinNode, val initial: Boolean = false, val offset: Long = 0L,
                          restored: SteinEdge? = null) {
    var result by mutableStateOf(restored?.let { Result.success(it) })
        private set
    var attempt by mutableIntStateOf(0)
        private set

    fun retry() {
        result = null
        attempt++
    }

    suspend fun load(api: Bili, bvid: String) = withContext(Dispatchers.Main.immediate) {
        if (result != null) return@withContext
        result = try {
            Result.success(api.guest { readEdge(bvid, node) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

internal class SteinPath(private val root: SteinNode, private val persist: (String?) -> Unit = {}) {
    private val trail = ArrayDeque<SteinNode>()
    var current by mutableStateOf(SteinVisit(root, initial = true))
        private set

    fun checkpoint(visit: SteinVisit, offset: Long) {
        if (visit !== current || visit.node.edgeId == null) return
        val nodes = (trail + visit.node).joinToString(",") { "${it.cid}:${it.edgeId ?: 0}" }
        persist("${root.cid}|${visit.node.version}|${offset.coerceIn(0, MAX_POSITION)}|$nodes")
    }

    // Store only numeric IDs and an offset. Recheck the current graph and edge before
    // loading any branch media. A graph edit invalidates the saved trail.
    suspend fun restore(api: Bili, id: String, raw: String) {
        try {
            require(raw.length <= 6000)
            val fields = raw.split('|')
            require(fields.size == 4 && fields[0].toLong() == root.cid)
            val version = requireNotNull(fields[1].positiveId())
            val offset = fields[2].toLong().also { require(it in 0..MAX_POSITION) }
            val nodes = fields[3].split(',').mapIndexed { i, pair ->
                val cid = requireNotNull(pair.substringBefore(':').positiveId())
                val edge = pair.substringAfter(':', "").toLong()
                require(edge > 0 || (edge == 0L && i == 0 && cid == root.cid))
                SteinNode(cid, edge.takeIf { it > 0 }, version)
            }
            require(nodes.size in 2..129)
            val result = api.guest {
                val graph = api("/x/player/wbi/v2", "bvid" to id, "cid" to root.cid)
                    .obj("data").obj("interaction").str("graph_version").positiveId()
                if (graph != version) return@guest null
                readEdge(id, nodes.last())
            }
            if (result == null) {
                persist(null)
                return
            }
            trail.addAll(nodes.dropLast(1))
            current = SteinVisit(nodes.last(), offset = offset, restored = result)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A temporary graph read failure must not authorize the saved CID.
        }
    }

    fun select(from: SteinVisit, choice: SteinChoice) {
        if (current !== from) return
        val edge = from.result?.getOrNull() ?: return
        if (choice !in edge.choices) return
        if (trail.size == 128) trail.removeFirst()
        trail.addLast(from.node.copy(version = edge.version))
        current = SteinVisit(SteinNode(choice.cid, choice.id, edge.version))
        checkpoint(current, 0)
    }

    fun previous() {
        current = SteinVisit(trail.removeLastOrNull() ?: root)
        if (current.node.edgeId == null) persist(null) else checkpoint(current, 0)
    }

    fun restart() {
        persist(null)
        trail.clear()
        current = SteinVisit(root)
    }
}

internal suspend fun PiliApp.storyPath(detail: Detail, index: Int, route: String, owner: Active?): SteinPath {
    val mid = owner?.profile?.mid ?: 0L
    val id = detail.video.id
    val key = if (detail.parts.size == 1) id else "$id#$index"
    fun active() = prefs.getBoolean("resume", true) && !prefs.getBoolean("private", false) &&
        (if (owner == null) accounts.state.value is Identity.Guest
         else (accounts.state.value as? Identity.Signed)?.account === owner)
    val path = SteinPath(SteinNode(detail.parts[index].cid)) { encoded ->
        if (active()) writes.launch { if (active()) library.saveInteractive(mid, key, encoded) }
    }
    if (active() && '@' !in route && route.option("seek") == null) {
        val encoded = writes.async { library.interactive(mid, key) }.await()
        if (encoded != null && active()) path.restore(api, id, encoded)
    }
    return path
}

@Composable
internal fun BoxScope.SteinPrompt(path: SteinPath, visit: SteinVisit, player: Player) {
    val edge = visit.result?.getOrNull() ?: return
    val window = edge.window ?: return
    if (edge.choices.isEmpty()) return
    var seconds by remember(visit) { mutableIntStateOf(0) }
    LaunchedEffect(player, visit, window) {
        while (true) {
            val time = player.currentPosition
            seconds = if (player.playbackState == Player.STATE_READY && time in window)
                ((minOf(window.last + 1, player.duration) - time + 999) / 1000).coerceAtLeast(0).toInt() else 0
            kotlinx.coroutines.delay(100)
        }
    }
    if (seconds > 0) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .background(Color.Black.copy(alpha = .8f)).verticalScroll(rememberScrollState()).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("选择剧情 · $seconds 秒", color = Color.White)
        edge.choices.forEach { choice ->
            FilledTonalButton({
                if (player.playbackState == Player.STATE_READY && player.currentPosition in window)
                    path.select(visit, choice)
            }) { Text(choice.option) }
        }
    }
}

@Composable
internal fun BoxScope.SteinEnd(path: SteinPath, visit: SteinVisit, player: Player, pip: Boolean,
                               repeat: Boolean, advance: (() -> Unit)?) {
    val result = visit.result
    val edge = result?.getOrNull()
    fun replay() {
        player.seekTo(0)
        player.play()
    }
    if (edge != null && edge.choices.isEmpty() && (repeat || advance != null)) {
        LaunchedEffect(visit) {
            if (path.current === visit && player.playbackState == Player.STATE_ENDED) {
                if (repeat) replay() else advance?.invoke()
            }
        }
        return
    }
    if (pip) return
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .8f))
        .verticalScroll(rememberScrollState()).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            result == null -> Text("正在加载互动选项…", color = Color.White)
            edge == null -> {
                Text("互动选项加载失败", color = Color.White)
                FilledTonalButton(visit::retry) { Text("重试互动选项") }
            }
            edge.choices.isEmpty() -> Text("本分支已结束", color = Color.White)
            else -> edge.choices.forEach { choice ->
                FilledTonalButton({ path.select(visit, choice) }) { Text(choice.option) }
            }
        }
        Row {
            TextButton(::replay) { Text("重播本段", color = Color.White) }
            if (visit.node.edgeId != null) TextButton(path::restart) { Text("从头开始", color = Color.White) }
        }
    }
}
