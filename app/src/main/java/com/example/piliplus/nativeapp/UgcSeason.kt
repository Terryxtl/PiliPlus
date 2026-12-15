package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Batch 6 · 合集 (upstream lib/pages/video/introduction/ugc/widgets/season.dart) and the full
// episode panel (lib/pages/episode_panel): season title with the playing position, a panel with one
// tab per section, jump to top / bottom / current, local reverse order, and 订阅合集 for signed-in
// accounts. The view detail's ugc_season is read with a second public request, since the shared
// Detail model does not carry it.

internal data class UgcEpisode(
    val aid: Long, val bvid: String, val cid: Long, val title: String, val cover: String = "",
    /** Seconds; 0 when unknown. */
    val duration: Long = 0, val published: Long = 0, val views: Long = -1, val danmaku: Long = -1,
    /** Parts of the episode's own video; more than 1 shows 共 N P. */
    val pages: Int = 1,
    /** 充电专属 (upstream: attribute 8). */
    val charging: Boolean = false,
)

internal data class UgcSection(val id: Long, val title: String, val episodes: List<UgcEpisode>)

internal data class UgcSeason(val id: Long, val title: String, val cover: String, val sections: List<UgcSection>) {
    /** All episodes in order, sections joined, as upstream's next / previous play walks them. */
    val episodes: List<UgcEpisode> get() = sections.flatMap { it.episodes }

    fun contains(bvid: String) = sections.any { s -> s.episodes.any { it.bvid == bvid } }

    /** The section holding [bvid], or -1. */
    fun sectionOf(bvid: String) = sections.indexOfFirst { s -> s.episodes.any { it.bvid == bvid } }

    /** The episode [step] places from [bvid] across all sections; null at either end or when not found. */
    fun neighbor(bvid: String, step: Int): UgcEpisode? {
        val all = episodes
        val index = all.indexOfFirst { it.bvid == bvid }
        if (index < 0) return null
        return all.getOrNull(index + step)?.takeIf { it.bvid != bvid }
    }
}

/** What the 简介 needs beyond the shared Detail: copyright for 投币, the like count and the 合集. */
internal data class VideoMeta(val aid: Long, val copyright: Int, val likes: Long, val season: UgcSeason?)

private fun JSONObject.amount(key: String): Long = if (has(key) && !isNull(key)) optLong(key, -1) else -1

internal fun JSONObject.ugcEpisode(): UgcEpisode? {
    val arc = obj("arc")
    val page = obj("page")
    val bvid = videoId(str("bvid")) ?: videoId(arc.str("bvid")) ?: return null
    val cid = optLong("cid").takeIf { it > 0 } ?: page.optLong("cid").takeIf { it > 0 } ?: return null
    val stat = arc.obj("stat")
    return UgcEpisode(
        aid = optLong("aid").takeIf { it > 0 } ?: arc.optLong("aid").coerceAtLeast(0),
        bvid = bvid, cid = cid,
        title = str("title").clean().ifBlank { arc.str("title").clean() }.ifBlank { bvid },
        cover = arc.str("pic").https(),
        duration = (arc.optLong("duration").takeIf { it > 0 } ?: page.optLong("duration")).coerceAtLeast(0),
        published = arc.optLong("pubdate").coerceAtLeast(0),
        views = stat.amount("view"), danmaku = stat.amount("danmaku"),
        pages = list("pages").size.coerceAtLeast(1),
        charging = optInt("attribute") == 8,
    )
}

/** `ugc_season` of the view detail; null when it has no playable episode. */
internal fun parseUgcSeason(season: JSONObject?): UgcSeason? {
    if (season == null) return null
    val sections = season.list("sections").mapNotNull { section ->
        val episodes = section.list("episodes").mapNotNull { it.ugcEpisode() }.distinctBy { it.bvid }
        if (episodes.isEmpty()) null else UgcSection(section.optLong("id"), section.str("title").trim(), episodes)
    }
    if (sections.isEmpty()) return null
    return UgcSeason(season.optLong("id").coerceAtLeast(0), season.str("title").trim().ifBlank { "合集" },
        season.str("cover").https(), sections)
}

/** `data` of the view detail. */
internal fun parseVideoMeta(data: JSONObject): VideoMeta = VideoMeta(
    aid = data.optLong("aid").coerceAtLeast(0),
    copyright = data.optInt("copyright", 1).takeIf { it in 1..2 } ?: 1,
    likes = data.obj("stat").amount("like"),
    season = parseUgcSeason(data.optJSONObject("ugc_season")),
)

/** Public read of the view detail for the 合集, like count and copyright. */
internal fun Bili.videoMeta(bvid: String): VideoMeta {
    require(videoId(bvid) == bvid)
    return parseVideoMeta(api("/x/web-interface/wbi/view", "bvid" to bvid).obj("data"))
}

/** 订阅 or 取消订阅 a 合集, as upstream FavHttp.seasonFav. */
internal fun AccountApi.subscribeSeason(session: Session, seasonId: Long, subscribe: Boolean) {
    require(seasonId > 0)
    signedRoot(if (subscribe) "/x/v3/fav/season/fav" else "/x/v3/fav/season/unfav", session,
        form = mapOf("platform" to "web", "season_id" to seasonId))
}

// ---- 面板 ----

/** One row of [VideoEpisodePanel]: a 合集 episode or a part. [key] names the playing row. */
internal data class PanelItem(
    val key: String, val title: String, val cover: String = "", val duration: Long = 0,
    val published: Long = 0, val views: Long = -1, val danmaku: Long = -1, val pages: Int = 1,
    val charging: Boolean = false,
)

internal data class PanelTab(val title: String, val items: List<PanelItem>)

internal fun UgcSeason.panelTabs(): List<PanelTab> = sections.map { section ->
    PanelTab(section.title.ifBlank { title }, section.episodes.map {
        PanelItem(it.bvid, it.title, it.cover, it.duration, it.published, it.views, it.danmaku, it.pages, it.charging)
    })
}

internal fun partPanelTabs(parts: List<Part>): List<PanelTab> =
    listOf(PanelTab("选集", parts.mapIndexed { i, p -> PanelItem(p.cid.toString(), "P${i + 1} ${p.name}") }))

/** `m:ss` or `h:mm:ss`. */
internal fun panelClock(seconds: Long): String = audioClock(seconds)

private fun panelDate(seconds: Long): String =
    if (seconds <= 0) "" else SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(seconds * 1000))

/**
 * Upstream's SeasonPanel: `合集：<title>` with the playing position in its section. Tapping opens the
 * full panel; picking an episode calls [pick] with its bvid.
 */
@Composable
internal fun SeasonBar(season: UgcSeason, bvid: String, pick: (String) -> Unit) {
    var panel by remember(season.id) { mutableStateOf(false) }
    val section = season.sectionOf(bvid)
    val episodes = season.sections.getOrNull(section)?.episodes.orEmpty()
    val position = episodes.indexOfFirst { it.bvid == bvid }
    Surface(onClick = { panel = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("合集：${season.title}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge)
            if (position >= 0) Text("${position + 1}/${episodes.size}", Modifier.padding(start = 12.dp),
                style = MaterialTheme.typography.labelLarge)
            Text("  ›", style = MaterialTheme.typography.labelLarge)
        }
    }
    if (panel) {
        val active = signedIn()
        VideoEpisodePanel("合集", season.panelTabs(), bvid, section.coerceAtLeast(0), { panel = false }, toolbar = {
            if (active != null && season.id > 0) key(active, season.id) { SeasonSubscribe(active, season, bvid) }
        }) { item -> pick(item.key) }
    }
}

/** 订阅 / 取消订阅 for the panel's toolbar. The state is read when the panel opens; the change needs 确定. */
@Composable
private fun SeasonSubscribe(active: Active, season: UgcSeason, bvid: String) {
    val app = LocalApp.current
    var subscribed by remember { mutableStateOf<Boolean?>(null) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val aid = season.episodes.firstOrNull { it.bvid == bvid }?.aid ?: 0L
        if (aid <= 0) return@LaunchedEffect
        subscribed = try {
            withContext(Dispatchers.IO) { app.accounts.scoped(active) { videoRelation(it, aid) } }.seasonFav
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    val now = subscribed ?: return
    TextButton({ confirm = true }) { Text(if (now) "取消订阅" else "订阅") }
    if (confirm) ConfirmWrite(if (now) "取消订阅合集？" else "订阅合集？", season.title, "确定", { confirm = false }, {
        app.accounts.scoped(active) { subscribeSeason(it, season.id, !now) }
    }, {
        confirm = false
        subscribed = !now
        app.note(if (now) "取消订阅成功" else "订阅成功")
    })
}

/**
 * Upstream's EpisodePanel as a dialog: [title] and tools on top ([toolbar], 跳至顶部 / 跳至底部 / 跳至当前,
 * 倒序 / 顺序 for the list as shown), one tab per [tabs] entry when there are several,
 * then the rows. [current] is the playing row's key and [currentTab] its tab. Picking a row closes
 * the panel and calls [pick]; the playing row only closes it.
 */
@Composable
internal fun VideoEpisodePanel(
    title: String, tabs: List<PanelTab>, current: String, currentTab: Int, dismiss: () -> Unit,
    toolbar: @Composable () -> Unit = {}, pick: (PanelItem) -> Unit,
) {
    if (tabs.isEmpty()) return
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val home = currentTab.coerceIn(tabs.indices)
    var tab by remember { mutableIntStateOf(home) }
    val reversed = remember { mutableStateListOf(*Array(tabs.size) { false }) }
    val states = remember(tabs.size) {
        List(tabs.size) { i ->
            val start = if (i == home) tabs[i].items.indexOfFirst { it.key == current }.coerceAtLeast(0) else 0
            LazyListState(start)
        }
    }
    fun rows(i: Int) = tabs[i].items.let { if (reversed[i]) it.asReversed() else it }
    fun jumpTo(i: Int, position: Int) {
        scope.launch { states[i].animateScrollToItem(position.coerceAtLeast(0)) }
    }
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 640.dp).fillMaxWidth(.94f).fillMaxHeight(.86f),
            shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
            Column {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    toolbar()
                    IconButton({ jumpTo(tab, 0) }) { Icon(Icons.Default.KeyboardArrowUp, "跳至顶部") }
                    IconButton({ jumpTo(tab, tabs[tab].items.lastIndex) }) { Icon(Icons.Default.KeyboardArrowDown, "跳至底部") }
                    IconButton({
                        tab = home
                        jumpTo(home, rows(home).indexOfFirst { it.key == current })
                    }) { Icon(Icons.Default.LocationOn, "跳至当前") }
                    Spacer(Modifier.weight(1f))
                    TextButton({ reversed[tab] = !reversed[tab] }) { Text(if (reversed[tab]) "顺序" else "倒序") }
                    IconButton(dismiss) { Icon(Icons.Default.Close, "关闭") }
                }
                if (tabs.size > 1) ScrollableTabRow(tab, edgePadding = 8.dp) {
                    tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t.title.ifBlank { "第${i + 1}节" }) }) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                val shown = tab
                LazyColumn(Modifier.fillMaxSize(), states[shown], contentPadding = PaddingValues(vertical = 6.dp)) {
                    itemsIndexed(rows(shown)) { _, item ->
                        PanelRow(item, shown == home && item.key == current) {
                            dismiss()
                            if (item.key != current) {
                                app.note("切换到：${item.title}")
                                pick(item)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelRow(item: PanelItem, playing: Boolean, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = click).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (item.cover.isNotEmpty()) Box(Modifier.size(128.dp, 80.dp).clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant)) {
            AsyncImage(item.cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            if (item.duration > 0) Text(panelClock(item.duration), Modifier.align(Alignment.BottomEnd).padding(5.dp)
                .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall)
            if (item.charging) Text("充电专属", Modifier.align(Alignment.TopEnd).padding(5.dp)
                .background(colors.error, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                color = colors.onError, style = MaterialTheme.typography.labelSmall)
        } else if (playing) Text("▶", Modifier.padding(end = 4.dp), color = colors.primary)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (playing) colors.primary else Color.Unspecified,
                fontWeight = if (playing) FontWeight.Bold else null, style = MaterialTheme.typography.bodyMedium)
            val meta = listOf(
                if (playing) "正在播放" else "",
                panelDate(item.published),
                if (item.cover.isEmpty() && item.duration > 0) panelClock(item.duration) else "",
                if (item.pages > 1) "共 ${item.pages} P" else "",
            ).filter { it.isNotEmpty() }.joinToString(" · ")
            if (meta.isNotEmpty()) Text(meta, color = colors.outline, style = MaterialTheme.typography.bodySmall)
            val stat = listOfNotNull(
                item.views.takeIf { it >= 0 }?.let { "${countText(it)}播放" },
                item.danmaku.takeIf { it >= 0 }?.let { "${countText(it)}弹幕" },
            ).joinToString("  ")
            if (stat.isNotEmpty()) Text(stat, color = colors.outline, style = MaterialTheme.typography.bodySmall)
        }
    }
}
