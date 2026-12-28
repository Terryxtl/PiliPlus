package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import kotlinx.coroutines.async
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
    var full by rememberSaveable(route) { mutableStateOf(false) }
    val pip = (LocalActivity.current as? MainActivity)?.inPip == true
    val identity by app.accounts.state.collectAsState()
    val owner = (identity as? Identity.Signed)?.account
    val immersive = full || pip
    BackHandler(full) { full = false }
    Column {
        if (!immersive) Heading("剧集详情", back) {
            TextButton({ open("shelf:SERIES") }) { Text("我的追番追剧") }
        }
        // Load sits outside both layouts, and the episode panel is movable, so rotating between
        // them keeps the season, the selected episode and its player.
        if (identity === Identity.Checking) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        Box(Modifier.padding(horizontal = if (immersive) 0.dp else 14.dp)) {
            Load(Triple(refresh, route, owner), {
                val season = app.api.guest { season(route.substringBefore('?')) }
                val ids = season.chapters.flatMap { it.episodes }.associateBy { "ep:${it.id}" }
                val initial = if (route.startsWith("ep:")) ids[route.substringBefore('?')]?.id
                else if (owner == null && app.prefs.getBoolean("resume", true) && !app.prefs.getBoolean("private", false))
                    app.writes.async {
                        app.library.list(Shelf.HISTORY).firstNotNullOfOrNull { ids[it.id]?.id }
                    }.await()
                else null
                season to initial
            }) { (season, initial) ->
                val episodes = remember {
                    movableContentOf { current: Season, expanded: Boolean, small: Boolean ->
                        if (current.chapters.isEmpty()) Failure("暂无分集") { refresh++ }
                        else EpisodePanel(current, route, initial, owner, expanded, small) { full = !full }
                    }
                }
                val spacing = Arrangement.spacedBy(8.dp)
                if (immersive) episodes(season, full, pip)
                else if (wide) Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(.4f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(end = 14.dp),
                        verticalArrangement = spacing) {
                        SeasonOverview(season, open)
                        SeasonSummary(season)
                        Spacer(Modifier.height(16.dp))
                    }
                    VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Column(Modifier.weight(.6f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 14.dp),
                        verticalArrangement = spacing) {
                        episodes(season, false, false)
                        Spacer(Modifier.height(16.dp))
                    }
                } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = spacing) {
                    SeasonOverview(season, open)
                    episodes(season, false, false)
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
            signedIn()?.let { account ->
                key(account, entry.id) { SeasonFollow(account, entry.id.substringAfter(':').toLong()) }
            }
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
private fun EpisodePanel(season: Season, route: String, restored: Long?, owner: Active?,
                         full: Boolean, pip: Boolean, fullscreen: () -> Unit) {
    val app = LocalApp.current
    val groups = season.chapters
    val initial = restored ?: groups.first().episodes.first().id
    var selected by rememberSaveable { mutableLongStateOf(initial) }
    var reversed by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var audioOnly by rememberSaveable { mutableStateOf(false) }
    val index = groups.indexOfFirst { group -> group.episodes.any { it.id == selected } }.coerceAtLeast(0)
    val group = groups[index]
    val episodes = if (reversed) group.episodes.asReversed() else group.episodes
    val current = episodes.firstOrNull { it.id == selected } ?: episodes.first()
    fun select(episode: Episode) {
        if (episode.id == current.id) return
        requested = false
        selected = episode.id
    }
    if (!full && !pip) {
        if (groups.size > 1) Choices(groups.map { it.title }, index) { select(groups[it].episodes.first()) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("选集 · 共 ${episodes.size} 集", Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
            TextButton({ reversed = !reversed }) { Text(if (reversed) "正序" else "倒序") }
        }
        key(group.title, reversed) {
            Choices(episodes.map { it.title }, episodes.indexOf(current)) { select(episodes[it]) }
        }
        Text(listOf("当前 · ${current.title}", current.badge).filter(String::isNotBlank).joinToString(" · "),
            style = MaterialTheme.typography.titleMedium)
    }
    key(current.id) {
        if (!current.available) Text("本集未明确允许游客播放")
        else if (!requested) Button({ requested = true }) { Text("播放本集") }
        else {
            val item = season.entry.copy(id = "ep:${current.id}", title = "${season.entry.title} · ${current.title}")
            var attempt by remember { mutableIntStateOf(0) }
            Load(attempt, {
                val media = app.api.guest {
                    episodeMedia(current, app.prefs.getInt("quality", 32), app.prefs.getBoolean("separateTracks", false))
                }
                val explicit = route.option("seek")?.takeIf { current.id == initial && attempt == 0 }
                media to (explicit ?: if (owner == null) app.resumePosition(Shelf.HISTORY, item.id) else 0L)
            }) { (media, position) ->
                // The navigation order follows the visible list. Never jump over a locked episode.
                fun adjacent(delta: Int): (() -> Unit)? {
                    val target = episodes.getOrNull(episodes.indexOf(current) + delta)?.takeIf { it.available }
                        ?: return null
                    return { selected = target.id }
                }
                Playback(media.stream, current.cid, position, item, full, fullscreen,
                    previous = adjacent(-1), next = adjacent(1), owner = owner, audioOnly = audioOnly,
                    cycleStart = if (episodes.size > 1 && current == episodes.last() && episodes.first().available)
                        ({ selected = episodes.first().id }) else null,
                    toggleAudioOnly = { audioOnly = !audioOnly }, episode = media, refreshEpisode = { attempt++ })
            }
        }
    }
}
