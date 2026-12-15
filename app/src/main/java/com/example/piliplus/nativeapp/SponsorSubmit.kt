package com.example.piliplus.nativeapp

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

// Upstream lib/pages/video/post_panel (PostPanel, 提交片段) and SponsorBlock.postSkipSegments in
// lib/http/sponsor_block.dart: mark segments at the playback position, pick a category and an action,
// and send them to the BilibiliSponsorBlock server the app already reads ([SPONSOR_BLOCK_SERVER]).
// Only while 空降助手 is on, and only after 提交 and the confirmation. Upstream also merges the
// server's answer into the running skip list; here new segments apply the next time the video opens.

// ---- data ----

/** Upstream ActionType: API key and Chinese name. */
internal enum class SegmentActionType(val key: String, val title: String) {
    SKIP("skip", "跳过"), MUTE("mute", "静音"), FULL("full", "整个视频"), POI("poi", "精彩时刻")
}

/** Upstream SegmentType.toActionType: the actions each category allows, the first being the default. */
internal val SegmentCategory.actionTypes: List<SegmentActionType>
    get() = when (this) {
        SegmentCategory.SPONSOR, SegmentCategory.SELF_PROMO ->
            listOf(SegmentActionType.SKIP, SegmentActionType.MUTE, SegmentActionType.FULL)
        SegmentCategory.EXCLUSIVE_ACCESS -> listOf(SegmentActionType.FULL)
        SegmentCategory.POI_HIGHLIGHT -> listOf(SegmentActionType.POI)
        SegmentCategory.PADDING, SegmentCategory.MUSIC_OFFTOPIC -> listOf(SegmentActionType.SKIP)
        SegmentCategory.INTERACTION, SegmentCategory.INTRO, SegmentCategory.OUTRO, SegmentCategory.PREVIEW,
        SegmentCategory.FILLER -> listOf(SegmentActionType.SKIP, SegmentActionType.MUTE)
    }

/** One segment being written, upstream PostSegmentModel. [start] and [end] are milliseconds. */
internal data class SegmentDraft(
    val start: Long, val end: Long,
    val category: SegmentCategory = SegmentCategory.SPONSOR,
    val action: SegmentActionType = SegmentActionType.SKIP,
) {
    /** Highlights are a point and full-video labels have no range: upstream shows no bounds for the latter. */
    val showsEnd get() = category != SegmentCategory.POI_HIGHLIGHT && action != SegmentActionType.FULL
    val showsBounds get() = action != SegmentActionType.FULL

    /** Upstream PostPanel.updateSegment: a point (highlight) or a full-video label keeps end equal to the value. */
    fun withBound(first: Boolean, value: Long): SegmentDraft {
        val v = value.coerceAtLeast(0)
        var next = if (first) copy(start = v) else copy(end = v)
        if (category == SegmentCategory.POI_HIGHLIGHT || action == SegmentActionType.FULL) next = next.copy(end = v)
        return next
    }

    /** Upstream's 分类 change: fall back to the category's first allowed action and reshape the bounds. */
    fun withCategory(next: SegmentCategory): SegmentDraft {
        var d = copy(category = next)
        if (d.action !in next.actionTypes) d = d.copy(action = next.actionTypes.first())
        return when (next) {
            SegmentCategory.POI_HIGHLIGHT -> d.withBound(false, d.start)
            SegmentCategory.EXCLUSIVE_ACCESS -> d.withBound(true, 0)
            else -> d
        }
    }

    /** Upstream's 行为类别 change; an action the category does not allow is ignored. */
    fun withAction(next: SegmentActionType): SegmentDraft {
        if (next !in category.actionTypes) return this
        val d = copy(action = next)
        return if (next == SegmentActionType.FULL) d.withBound(true, 0) else d
    }
}

/** Why the list cannot be sent yet, or null. [durationMs] 0 means the length is not known. */
internal fun segmentProblem(segments: List<SegmentDraft>, durationMs: Long): String? {
    if (segments.isEmpty()) return "请先添加片段"
    if (durationMs <= 0) return "视频时长未知，请等视频加载后再提交"
    segments.forEachIndexed { i, s ->
        val name = "第 ${i + 1} 个片段"
        when {
            s.start < 0 || s.end > durationMs || s.start > durationMs -> return "${name}超出了视频时长"
            s.showsEnd && s.end <= s.start -> return "${name}的结束时间需晚于开始时间"
        }
    }
    return null
}

/** m:ss or h:mm:ss, with milliseconds when there are any (upstream DurationUtils.formatDuration). */
internal fun segmentClock(ms: Long): String {
    val base = clock(ms / 1000)
    val rest = ms.coerceAtLeast(0) % 1000
    return if (rest == 0L) base else base + ".%03d".format(rest)
}

/** Upstream's edit dialog: parts split by ':' from seconds upwards, each may have decimals. Null when unreadable. */
internal fun parseSegmentClock(text: String): Long? {
    val t = text.trim()
    if (t.isEmpty() || !Regex("""[\d:.]+""").matches(t)) return null
    val parts = t.split(':').reversed()
    if (parts.size > 3) return null
    var seconds = 0.0
    parts.forEachIndexed { i, part ->
        val n = part.toDoubleOrNull() ?: return null
        seconds += n * Math.pow(60.0, i.toDouble())
    }
    return Math.round(seconds * 1000).takeIf { it >= 0 }
}

private const val USER_ID_KEY = "userID"

/**
 * Upstream Pref.blockUserID: 16 random bytes as hex, made once and kept on this device. It is the
 * pseudonymous id the SponsorBlock server files submissions under; it goes out only with a submission.
 */
internal fun PiliApp.sponsorUserId(): String = synchronized(USER_ID_KEY) {
    val prefs = getSharedPreferences("sponsor_block", Context.MODE_PRIVATE)
    prefs.getString(USER_ID_KEY, null)?.takeIf { it.isNotBlank() }?.let { return it }
    val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val id = bytes.joinToString("") { "%02x".format(it) }
    prefs.edit().putString(USER_ID_KEY, id).apply()
    id
}

private fun PiliApp.versionLabel(): String =
    runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()?.takeIf { it.isNotBlank() } ?: "0"

/** The JSON body upstream posts to /api/skipSegments; bounds and duration in seconds. */
internal fun sponsorSubmitBody(bvid: String, cid: Long, userId: String, durationMs: Long,
                               segments: List<SegmentDraft>, version: String): JSONObject =
    JSONObject()
        .put("videoID", bvid)
        .put("cid", cid.toString())
        .put("userID", userId)
        .put("userAgent", "PiliPlus/$version")
        .put("videoDuration", durationMs / 1000.0)
        .put("segments", JSONArray(segments.map {
            JSONObject().put("segment", JSONArray().put(it.start / 1000.0).put(it.end / 1000.0))
                .put("category", it.category.key).put("actionType", it.action.key)
        }))

/** Upstream SponsorBlock.getErrMsg, as a message [readable] shows. */
internal fun sponsorSubmitError(code: Int, body: String): String {
    val reason = when (code) {
        400 -> "参数错误"
        403 -> "被自动审核机制拒绝"
        404 -> "未找到数据"
        409 -> "重复提交"
        429 -> "提交太快（触发速率控制）"
        500 -> "服务器无法获取信息"
        else -> "请求失败"
    }
    val detail = body.trim().takeIf { it.isNotEmpty() && it.length < 200 && !it.startsWith("<") }
    return "服务返回 $code：$reason" + (detail?.let { "（$it）" } ?: "")
}

/**
 * Sends [segments] for one part. Blocking; call off the main thread. Refuses while 空降助手 is off.
 * Returns the segments the server now holds for the part, as it answers them.
 */
internal fun PiliApp.submitSegments(bvid: String, cid: Long, durationMs: Long, segments: List<SegmentDraft>): List<SkipSegment> {
    if (!sponsorBlock.enabled) throw IOException("服务未开启：空降助手已关闭")
    require(videoId(bvid) == bvid && cid > 0) { "无效的视频" }
    segmentProblem(segments, durationMs)?.let { throw IOException("服务未提交：$it") }
    val version = versionLabel()
    val body = sponsorSubmitBody(bvid, cid, sponsorUserId(), durationMs, segments, version).toString()
        .toRequestBody("application/json; charset=utf-8".toMediaType())
    val request = Request.Builder().url("$SPONSOR_BLOCK_SERVER/api/skipSegments").post(body)
        // Upstream identifies its requests by app name and version, as the server's API notes ask.
        .header("origin", "PiliPlus").header("x-ext-version", version).header("User-Agent", AGENT).build()
    val client = mediaClient.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    client.newCall(request).execute().use { response ->
        val text = response.body?.string().orEmpty()
        if (response.code != 200) throw IOException(sponsorSubmitError(response.code, text))
        return try {
            parseSkipSegments(text)
        } catch (_: org.json.JSONException) {
            throw IOException("服务返回意料之外的响应")
        }
    }
}

// ---- UI ----

/** 提交片段 for the player controls. Shows nothing while 空降助手 is off (read once per player, like PlaybackExtras). */
@Composable
fun SponsorSubmitButton(bvid: String, cid: Long, player: Player) {
    val scope = rememberCoroutineScope()
    SponsorSubmitEntry(bvid, cid,
        position = { player.currentPosition.coerceAtLeast(0) },
        duration = { player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L },
        pause = { player.isPlaying.also { if (it) player.pause() } },
        resume = { player.play() },
        preview = { draft -> scope.launch { previewSegment(player, draft) } })
}

/** Upstream 预览: play from two seconds before the start, then jump to the end when the start is reached. */
private suspend fun previewSegment(player: Player, draft: SegmentDraft) {
    val from = (draft.start - 2000).coerceAtLeast(0)
    player.seekTo(from)
    if (!player.isPlaying) player.play()
    if (draft.start > from) {
        withTimeoutOrNull(10_000) { while (player.currentPosition < draft.start) delay(100) } ?: return
    }
    player.seekTo(draft.end)
}

/**
 * The button and its panel, with the player reached only through the lambdas. The list stays for the
 * part while the page is open, as upstream keeps it on the video page; the panel opens with one
 * 赞助 segment from 0 to the current position when the list is empty.
 */
@Composable
internal fun SponsorSubmitEntry(bvid: String, cid: Long, position: () -> Long, duration: () -> Long,
                                pause: () -> Boolean, resume: () -> Unit, preview: (SegmentDraft) -> Unit) {
    val app = LocalApp.current
    val enabled = remember(cid) { app.sponsorBlock.enabled }
    if (!enabled) return
    val drafts = remember(bvid, cid) { mutableStateListOf<SegmentDraft>() }
    var open by remember { mutableStateOf(false) }
    var resumeAfter by remember { mutableStateOf(false) }
    TextButton({
        if (drafts.isEmpty()) drafts.add(SegmentDraft(0, position()))
        resumeAfter = pause()
        open = true
    }) { Text("提交片段") }
    if (open) SponsorSubmitSheet(bvid, cid, drafts, position, duration, preview) {
        open = false
        if (resumeAfter) resume()
        resumeAfter = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SponsorSubmitSheet(bvid: String, cid: Long, drafts: SnapshotStateList<SegmentDraft>, position: () -> Long,
                                duration: () -> Long, preview: (SegmentDraft) -> Unit, dismiss: () -> Unit) {
    val app = LocalApp.current
    var problem by remember { mutableStateOf<String?>(null) }
    // The list and length being confirmed; the dialog is up while it is non-null.
    var pending by remember { mutableStateOf<Pair<List<SegmentDraft>, Long>?>(null) }
    val server = SPONSOR_BLOCK_SERVER.removePrefix("https://")
    ModalBottomSheet(onDismissRequest = { if (pending == null) dismiss() }) {
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("提交片段", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton({
                    problem = null
                    drafts.add(0, SegmentDraft(0, position()))
                }) { Icon(Icons.Default.Add, "添加片段") }
                IconButton(dismiss) { Icon(Icons.Default.Close, "关闭") }
            }
            Text("片段将提交到第三方服务 $server（空降助手），审核通过后对所有用户生效。",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 6.dp)) {
                if (drafts.isEmpty()) Text("暂无片段，点 + 添加", Modifier.padding(16.dp))
                drafts.forEachIndexed { index, draft ->
                    key(index) {
                        SegmentCard(index, draft, position, duration, { drafts[index] = it; problem = null },
                            { drafts.removeAt(index); problem = null }, { preview(draft) })
                    }
                }
            }
            problem?.let {
                Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
            Button({
                val list = drafts.toList()
                val length = duration()
                problem = segmentProblem(list, length)
                if (problem == null) pending = list to length
            }, Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 4.dp),
                enabled = drafts.isNotEmpty() && pending == null) { Text("提交") }
        }
    }
    pending?.let { (list, length) ->
        val lines = list.joinToString("\n") { s ->
            val range = when {
                s.action == SegmentActionType.FULL -> "整个视频"
                !s.showsEnd -> segmentClock(s.start)
                else -> segmentClock(s.start) + " – " + segmentClock(s.end)
            }
            "· ${s.category.title} · ${s.action.title} · $range"
        }
        ConfirmWrite("确定无误再提交", "将发送到第三方服务 $server：\n$lines\n\n同时发送视频 BV 号、分P编号（cid）、视频时长和本机随机生成的空降助手用户 ID。",
            "确定提交", { pending = null }, {
                app.submitSegments(bvid, cid, length, list)
            }, {
                pending = null
                drafts.clear()
                app.note("提交成功")
                dismiss()
            })
    }
}

@Composable
private fun SegmentCard(index: Int, draft: SegmentDraft, position: () -> Long, duration: () -> Long,
                        change: (SegmentDraft) -> Unit, remove: () -> Unit, preview: () -> Unit) {
    var editing by remember { mutableStateOf<Boolean?>(null) }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("片段 ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                TextButton(preview) { Text("预览") }
                TextButton(remove) { Text("移除") }
            }
            if (draft.showsBounds) {
                BoundRow(true, draft, { change(draft.withBound(true, position())) },
                    { change(draft.withBound(true, 0)) }, { editing = true })
                if (draft.showsEnd) BoundRow(false, draft, { change(draft.withBound(false, position())) },
                    { duration().takeIf { it > 0 }?.let { change(draft.withBound(false, it)) } }, { editing = false })
            }
            Column(Modifier.padding(top = 4.dp)) {
                Picker("分类", draft.category.title, SegmentCategory.entries.map { it.title to true }) {
                    change(draft.withCategory(SegmentCategory.entries[it]))
                }
                Picker("行为类别", draft.action.title,
                    SegmentActionType.entries.map { it.title to (it in draft.category.actionTypes) }) {
                    change(draft.withAction(SegmentActionType.entries[it]))
                }
            }
        }
    }
    editing?.let { first ->
        EditBound(if (first) draft.start else draft.end, duration(), { editing = null }) {
            change(draft.withBound(first, it))
            editing = null
        }
    }
}

@Composable
private fun BoundRow(first: Boolean, draft: SegmentDraft, current: () -> Unit, edge: () -> Unit, edit: () -> Unit) {
    val label = if (first) "开始" else "结束"
    Column {
        Text("$label：" + segmentClock(if (first) draft.start else draft.end), Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(current) { Text(label + "设为当前") }
            TextButton(edge) { Text(if (first) "视频开头" else "视频结尾") }
            TextButton(edit) { Text("编辑$label") }
        }
    }
}

@Composable
private fun Picker(title: String, value: String, options: List<Pair<String, Boolean>>, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$title：", style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton({ expanded = true }) { Text(value) }
            DropdownMenu(expanded, { expanded = false }) {
                options.forEachIndexed { i, (label, allowed) ->
                    DropdownMenuItem({ Text(label) }, {
                        expanded = false
                        select(i)
                    }, enabled = allowed)
                }
            }
        }
    }
}

@Composable
private fun EditBound(value: Long, durationMs: Long, dismiss: () -> Unit, save: (Long) -> Unit) {
    var text by remember { mutableStateOf(segmentClock(value)) }
    val parsed = parseSegmentClock(text)
    val fits = parsed != null && (durationMs <= 0 || parsed <= durationMs)
    AlertDialog(dismiss, title = { Text("编辑时间") },
        text = {
            OutlinedTextField(text, { input -> text = input.filter { it.isDigit() || it == ':' || it == '.' }.take(16) },
                singleLine = true, isError = !fits,
                supportingText = { Text(if (fits) "格式：分:秒 或 时:分:秒" else "时间无效或超出视频时长") })
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ if (fits) save(parsed!!) }, enabled = fits) { Text("确定") } })
}
