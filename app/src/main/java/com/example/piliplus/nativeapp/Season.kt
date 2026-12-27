package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable
internal fun SeasonPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    var refresh by remember { mutableIntStateOf(0) }
    val wide = rememberWindowLayout().twoPane
    Column {
        Heading("剧集详情", back) {
            TextButton({ open("shelf:SERIES") }) { Text("我的追番追剧") }
        }
        // Load sits outside both layouts, and the episode panel is movable, so rotating between
        // them keeps the season, the selected episode and its player.
        Box(Modifier.padding(horizontal = 14.dp)) {
            Load(refresh, { app.api.guest { season(route.substringBefore('?')) } }) { season ->
                val episodes = remember {
                    movableContentOf { current: Season ->
                        if (current.chapters.isEmpty()) Failure("暂无分集") { refresh++ }
                        else EpisodePanel(current, route)
                    }
                }
                val spacing = Arrangement.spacedBy(8.dp)
                if (wide) Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(.4f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(end = 14.dp),
                        verticalArrangement = spacing) {
                        SeasonOverview(season, open)
                        SeasonSummary(season)
                        Spacer(Modifier.height(16.dp))
                    }
                    VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Column(Modifier.weight(.6f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 14.dp),
                        verticalArrangement = spacing) {
                        episodes(season)
                        Spacer(Modifier.height(16.dp))
                    }
                } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = spacing) {
                    SeasonOverview(season, open)
                    episodes(season)
                    SeasonSummary(season)
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SeasonOverview(season: Season, open: Open) {
    val entry = season.entry
    Row {
        if (entry.image.isNotEmpty()) AsyncImage(entry.image, null,
            Modifier.size(92.dp, 126.dp).padding(end = 10.dp))
        Column {
            Text(entry.title, style = MaterialTheme.typography.titleLarge)
            if (entry.by.isNotBlank()) Text(entry.by, style = MaterialTheme.typography.bodySmall)
            Toggle(Shelf.SERIES, entry, "本机追番追剧")
            PgcReviewEntry(entry.id, open)
        }
    }
    if (season.siblings.size > 1) {
        Choices(season.siblings.map { it.title }, season.siblings.indexOfFirst { it.id == entry.id }) {
            open(season.siblings[it].id)
        }
    }
}

@Composable
private fun SeasonSummary(season: Season) {
    if (season.summary.isNotBlank()) {
        Text("简介", style = MaterialTheme.typography.titleMedium)
        Text(season.summary, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun EpisodePanel(season: Season, route: String) {
    val app = LocalApp.current
    val groups = season.chapters
    val initial = if (route.startsWith("ep:")) route.substringAfter(':').substringBefore('?').toLong() else groups.first().episodes.first().id
    var selected by rememberSaveable { mutableLongStateOf(initial) }
    var reversed by rememberSaveable { mutableStateOf(false) }
    val index = groups.indexOfFirst { group -> group.episodes.any { it.id == selected } }.coerceAtLeast(0)
    val group = groups[index]
    val episodes = if (reversed) group.episodes.asReversed() else group.episodes
    val current = episodes.firstOrNull { it.id == selected } ?: episodes.first()
    if (groups.size > 1) Choices(groups.map { it.title }, index) {
        selected = groups[it].episodes.first().id
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("选集 · 共 ${episodes.size} 集", Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
        TextButton({ reversed = !reversed }) { Text(if (reversed) "正序" else "倒序") }
    }
    key(group.title, reversed) {
        Choices(episodes.map { it.title }, episodes.indexOf(current)) { selected = episodes[it].id }
    }
    Text(listOf("当前 · ${current.title}", current.badge).filter(String::isNotBlank).joinToString(" · "),
        style = MaterialTheme.typography.titleMedium)
    key(current.id) {
        if (!current.available) Text("本集未明确允许游客播放")
        else {
            var request by rememberSaveable { mutableIntStateOf(0) }
            var playing by rememberSaveable { mutableStateOf(true) }
            if (request == 0) Button({ request++ }) { Text("播放本集") }
            else Load(request, { app.api.guest { episodeUrl(current) } }) { url ->
                GuestPlayer(url, "mp4", playing, { playing = it }, { request++ },
                    startMs = if (current.id == initial) route.option("seek") ?: 0L else 0L)
                CastTarget.pgc(current.id, current.cid, current.title)?.let { DlnaButton(it) }
            }
        }
    }
}
