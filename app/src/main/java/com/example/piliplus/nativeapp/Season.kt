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
    Column {
        Heading("剧集详情", back) {
            TextButton({ open("shelf:SERIES") }) { Text("我的追番追剧") }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Load(refresh, { app.api.guest { season(route) } }) { season ->
                val entry = season.entry
                Row {
                    if (entry.image.isNotEmpty()) AsyncImage(entry.image, null,
                        Modifier.size(92.dp, 126.dp).padding(end = 10.dp))
                    Column {
                        Text(entry.title, style = MaterialTheme.typography.titleLarge)
                        if (entry.by.isNotBlank()) Text(entry.by, style = MaterialTheme.typography.bodySmall)
                        Toggle(Shelf.SERIES, entry, "本机追番追剧")
                    }
                }
                if (season.siblings.size > 1) {
                    Choices(season.siblings.map { it.title }, season.siblings.indexOfFirst { it.id == entry.id }) {
                        open(season.siblings[it].id)
                    }
                }
                if (season.chapters.isEmpty()) Failure("暂无分集") { refresh++ }
                else EpisodePanel(season, route)
                if (season.summary.isNotBlank()) {
                    Text("简介", style = MaterialTheme.typography.titleMedium)
                    Text(season.summary, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun EpisodePanel(season: Season, route: String) {
    val app = LocalApp.current
    val groups = season.chapters
    var selected by rememberSaveable {
        mutableLongStateOf(if (route.startsWith("ep:")) route.substringAfter(':').toLong() else groups.first().episodes.first().id)
    }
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
                GuestPlayer(url, "mp4", playing, { playing = it }, { request++ })
            }
        }
    }
}
