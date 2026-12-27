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
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class SteinChoice(val id: Long, val cid: Long, val option: String)
internal data class SteinEdge(val version: Long, val choices: List<SteinChoice>)

// Upstream cc14046, pages/video/view.dart: the first question at completion.
// Never interpret arbitrary node actions, expressions, URLs or malformed options.
internal fun parseChoices(data: JSONObject): List<SteinChoice> {
    data.requirePublic()
    if (data.isNull("edges")) {
        require(data.has("edges") || data.str("edge_id").positiveId() != null ||
            data.optBoolean("is_leaf") || data.optInt("is_leaf") == 1)
        return emptyList()
    }
    val edges = data.getJSONObject("edges")
    if (edges.isNull("questions")) return emptyList()
    val questions = edges.getJSONArray("questions")
    if (questions.length() == 0) return emptyList()
    val choices = questions.getJSONObject(0).getJSONArray("choices")
    return choices.objects().mapNotNull {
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
    if (node.edgeId != null && !data.isNull("edge_id")) require(data.str("edge_id").positiveId() == node.edgeId)
    return SteinEdge(version, parseChoices(data))
}

// Each traversal owns its own request and player, even for loops sharing a CID.
internal class SteinVisit(val node: SteinNode, val initial: Boolean = false) {
    var result by mutableStateOf<Result<SteinEdge>?>(null)
        private set
    var attempt by mutableIntStateOf(0)
        private set

    fun retry() {
        result = null
        attempt++
    }

    suspend fun load(api: Bili, bvid: String) = withContext(Dispatchers.Main.immediate) {
        result = try {
            Result.success(api.guest { readEdge(bvid, node) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

internal class SteinPath(private val root: SteinNode) {
    private val trail = ArrayDeque<SteinNode>()
    var current by mutableStateOf(SteinVisit(root, initial = true))
        private set

    fun select(from: SteinVisit, choice: SteinChoice) {
        if (current !== from) return
        val edge = from.result?.getOrNull() ?: return
        if (choice !in edge.choices) return
        if (trail.size == 128) trail.removeFirst()
        trail.addLast(from.node.copy(version = edge.version))
        current = SteinVisit(SteinNode(choice.cid, choice.id, edge.version))
    }

    fun previous() {
        current = SteinVisit(trail.removeLastOrNull() ?: root)
    }

    fun restart() {
        trail.clear()
        current = SteinVisit(root)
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
