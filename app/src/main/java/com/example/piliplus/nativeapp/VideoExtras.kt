package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Formats seconds as m:ss or h:mm:ss. */
internal fun clock(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val r = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
}

/**
 * Shared between the player and the 简介 tab of one video page: the player registers how to
 * seek, and both read the chapters loaded once per part.
 */
@Stable
internal class VideoExtrasState {
    private var seeker: ((Long) -> Unit)? = null
    private val points = mutableStateMapOf<Long, Result<List<ViewPoint>>>()
    private val loading = mutableSetOf<Long>()

    fun points(cid: Long): List<ViewPoint>? = points[cid]?.getOrNull()

    /** Seeks the current player; false when no player is showing. */
    fun seek(ms: Long): Boolean {
        val target = seeker ?: return false
        target(ms.coerceAtLeast(0))
        return true
    }

    internal fun attach(seek: (Long) -> Unit) { seeker = seek }
    internal fun detach(seek: (Long) -> Unit) { if (seeker === seek) seeker = null }

    /** Main thread only. Failures are kept quietly; chapters are optional. */
    suspend fun load(api: Bili, bvid: String, cid: Long) {
        if (points[cid] != null || !loading.add(cid)) return
        try {
            points[cid] = try {
                Result.success(api.guest { viewPoints(bvid, cid) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        } finally {
            loading.remove(cid)
        }
    }
}

/** 章节 and AI 摘要 entries for the 简介 tab. Chapters load with the page; the summary on demand. */
@Composable
internal fun VideoExtrasPanel(bvid: String, cid: Long, upMid: String, extras: VideoExtrasState) {
    val app = LocalApp.current
    val showChapters = AppSettings.chapters.read(LocalAppearance.current)
    LaunchedEffect(bvid, cid, showChapters) { if (showChapters) extras.load(app.api, bvid, cid) }
    val chapters = extras.points(cid).takeIf { showChapters }.orEmpty()
    val ai = AppSettings.ai.read(LocalAppearance.current)
    var shown by remember(cid, ai, showChapters) { mutableIntStateOf(-1) }
    val seek: (Long) -> Unit = { seconds ->
        if (!extras.seek(seconds * 1000)) app.note("播放器尚未就绪")
    }
    Column(Modifier.padding(top = 6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chapters.isNotEmpty()) {
                FilterChip(shown == 0, { shown = if (shown == 0) -1 else 0 }, { Text("章节 · ${chapters.size}") })
            }
            if (ai) FilterChip(shown == 1, { shown = if (shown == 1) -1 else 1 }, { Text("AI 摘要") })
        }
        when (shown) {
            0 -> Column(Modifier.testTag("viewPoints")) {
                chapters.forEach { point ->
                    Row(Modifier.fillMaxWidth().clickable { seek(point.from) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(clock(point.from), Modifier.widthIn(min = 56.dp), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium)
                        Text(point.title.ifBlank { "未命名章节" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            1 -> Load(Triple("ai", bvid, cid), { app.api.guest { aiSummary(bvid, cid, upMid) } }) { summary ->
                AiSummaryView(summary, seek)
            }
        }
    }
}

@Composable
private fun AiSummaryView(summary: AiSummary, seek: (Long) -> Unit) {
    when (summary) {
        AiSummary.None -> Text("暂无 AI 摘要", Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
        AiSummary.Pending -> Text("AI 摘要生成中，请稍后再试", Modifier.padding(vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium)
        is AiSummary.Ready -> Column(Modifier.padding(vertical = 6.dp).testTag("aiSummary")) {
            if (summary.summary.isNotEmpty()) Text(summary.summary, style = MaterialTheme.typography.bodyMedium)
            summary.outline.forEach { section ->
                Row(Modifier.fillMaxWidth().clickable { seek(section.seconds) }.padding(top = 10.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(clock(section.seconds), Modifier.widthIn(min = 56.dp), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleSmall)
                    Text(section.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                }
                section.parts.forEach { part ->
                    Row(Modifier.fillMaxWidth().clickable { seek(part.seconds) }.padding(vertical = 4.dp)) {
                        Text(clock(part.seconds), Modifier.widthIn(min = 56.dp), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall)
                        Text(part.text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Text("内容由 AI 生成，仅供参考", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outline,
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

/**
 * Hooks bound to one online-video player: seeking from the 简介 tab, chapter ticks on the
 * seek bar, and SponsorBlock skipping (only when its switch is on).
 */
@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun BoxScope.PlaybackExtras(player: Player, view: PlayerView, extras: VideoExtrasState, bvid: String,
                                     cid: Long, showPrompt: Boolean) {
    val app = LocalApp.current
    DisposableEffect(player, extras) {
        val seek: (Long) -> Unit = { player.seekTo(it) }
        extras.attach(seek)
        onDispose { extras.detach(seek) }
    }
    val showChapters = AppSettings.chapters.read(LocalAppearance.current)
    LaunchedEffect(bvid, cid, showChapters) { if (showChapters) extras.load(app.api, bvid, cid) }
    val chapters = extras.points(cid).takeIf { showChapters }
    LaunchedEffect(view, chapters) {
        val marks = chapters.orEmpty().map { it.from * 1000 }.filter { it > 0 }.distinct()
        runCatching { view.setExtraAdGroupMarkers(marks.toLongArray(), BooleanArray(marks.size)) }
    }

    // Read once per player: a change in settings applies from the next video.
    val enabled = remember(player) { app.sponsorBlock.enabled }
    if (!enabled) return
    val actions = remember(player) { app.sponsorBlock.actions() }
    val action: (SegmentCategory) -> SkipAction = { actions[it] ?: SkipAction.SKIP }
    var segments by remember(player, cid) { mutableStateOf<List<SkipSegment>>(emptyList()) }
    LaunchedEffect(player, bvid, cid) {
        segments = try {
            app.sponsorSegments(bvid, cid)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Like upstream: a failed lookup leaves playback as it is.
            emptyList()
        }
    }
    var prompt by remember(player, cid) { mutableStateOf<SkipSegment?>(null) }
    var skipped by remember(player, cid) { mutableStateOf<SkipSegment?>(null) }
    LaunchedEffect(skipped) {
        if (skipped != null) {
            delay(6000)
            skipped = null
        }
    }
    LaunchedEffect(player, segments) {
        if (segments.isEmpty() || actions.values.all { it == SkipAction.OFF }) return@LaunchedEffect
        val handled = mutableSetOf<String>()
        var first = true
        while (true) {
            val position = player.currentPosition
            if (player.isPlaying) {
                val due = dueSkip(segments, action, position, handled, anywhere = first)
                first = false
                if (due != null) {
                    handled += due.id
                    skipped = due
                    player.seekTo(due.end)
                    app.note("已跳过：${due.category.short}")
                }
            }
            prompt = promptAt(segments, action, player.currentPosition)
            delay(250)
        }
    }
    val current = prompt ?: skipped
    if (showPrompt && current != null) {
        Surface(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp), shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surface.copy(alpha = .85f)) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(current.category.short, style = MaterialTheme.typography.labelMedium)
                key(current.id) { SkipVote(current) }
                if (prompt != null) TextButton({
                    skipped = current
                    player.seekTo(current.end)
                    prompt = null
                }) { Text("跳过") }
                else TextButton({
                    skipped = null
                    player.seekTo(current.start)
                }) { Text("撤销跳过") }
            }
        }
    }
}

/** 空降助手 settings. Route: `screen == "sponsorBlock" -> SponsorBlockSettings(back)`. */
@Composable
internal fun SponsorBlockSettings(back: () -> Unit) {
    val app = LocalApp.current
    val store = remember(app) { app.sponsorBlock }
    var enabled by remember { mutableStateOf(store.enabled) }
    val actions = remember { mutableStateMapOf<SegmentCategory, SkipAction>().apply { putAll(store.actions()) } }
    ContentWidth {
        Column(Modifier.fillMaxSize()) {
            Heading("空降助手", back)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                ListItem({ Text("启用空降助手") }, supportingContent = {
                    Text("开启后，每次播放投稿视频会把视频 BV 号和分P编号发送到第三方服务 " +
                        SPONSOR_BLOCK_SERVER.removePrefix("https://") + " 以获取可跳过的片段。关闭时不发送任何请求。下次打开视频时生效。")
                }, trailingContent = {
                    Switch(enabled, {
                        enabled = it
                        store.setEnabled(it)
                    })
                })
                HorizontalDivider()
                Text("片段类别", Modifier.padding(16.dp), style = MaterialTheme.typography.titleSmall)
                SegmentCategory.entries.forEach { category ->
                    ListItem({ Text(category.title) }, supportingContent = {
                        val chosen = actions[category] ?: SkipAction.SKIP
                        Choices(SkipAction.entries.map { it.label }, chosen.ordinal) { index ->
                            val next = SkipAction.entries[index]
                            actions[category] = next
                            store.setAction(category, next)
                        }
                    })
                }
                Text("跳过：播放到片段开头时自动跳到结尾，每个片段只跳一次。提示：在画面上显示“跳过”按钮。关闭：不处理该类片段。",
                    Modifier.padding(16.dp), color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
