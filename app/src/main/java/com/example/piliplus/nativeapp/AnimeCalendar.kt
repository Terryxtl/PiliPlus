package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.IOException

internal data class AirDay(val timestamp: Long, val label: String, val today: Boolean, val episodes: List<Entry>)

internal fun Bili.airDays(type: Int): List<AirDay> =
    api("/pgc/web/timeline", "types" to type, "before" to 6, "after" to 6).list("result").mapNotNull { day ->
        val timestamp = day.optLong("date_ts")
        val date = day.str("date")
        if (timestamp <= 0 || date.isBlank()) return@mapNotNull null
        val today = day.optInt("is_today") == 1
        val week = "一二三四五六日".getOrNull(day.optInt("day_of_week") - 1)
        val label = when {
            today -> "$date 今天"
            week != null -> "$date 周$week"
            else -> date
        }
        val entries = day.list("episodes").mapNotNull episode@{ ep ->
            val route = ep.str("episode_id").positiveId()?.let { "ep:$it" }
                ?: ep.str("season_id").positiveId()?.let { "ss:$it" } ?: return@episode null
            val title = ep.str("title").trim().ifEmpty { return@episode null }
            val info = listOfNotNull(ep.str("pub_time"), ep.str("pub_index"),
                "已追番".takeIf { ep.optInt("follow") == 1 }).filter(String::isNotBlank).joinToString(" · ")
            Entry(route, title, ep.str("cover").https(), info = info)
        }
        AirDay(timestamp, label, today, entries)
    }

internal suspend fun Bili.animeCalendar(): List<AirDay> = coroutineScope {
    // Match by date rather than array position. A partial response can omit whole days.
    val lists = listOf(1, 4).map { type ->
        async {
            try {
                guest { airDays(type) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }.mapNotNull { it.await() }
    if (lists.isEmpty()) throw IOException("服务暂时无法提供追番时间表")
    lists.flatten().groupBy { it.timestamp }.toSortedMap().values.map { days ->
        val date = days.find { it.today } ?: days.first()
        date.copy(episodes = days.flatMap { it.episodes }.distinctBy { it.id })
    }
}

@Composable
internal fun AnimeCalendar(open: Open) {
    val app = LocalApp.current
    var revision by remember { mutableIntStateOf(0) }
    var compact by rememberSaveable { mutableStateOf(false) }
    val result by produceState<Result<List<AirDay>>?>(null, revision) {
        value = null
        try {
            value = Result.success(app.api.animeCalendar())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            value = Result.failure(e)
        }
    }
    val days = result?.getOrNull()
    if (days.isNullOrEmpty()) {
        if (result == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else TextButton({ revision++ }) { Text("追番时间表暂不可用，点击刷新") }
        return
    }
    val today = days.indexOfFirst { it.today }.coerceAtLeast(0)
    var selected by rememberSaveable { mutableLongStateOf(days[today].timestamp) }
    val day = days.find { it.timestamp == selected } ?: days[today]
    val state = rememberLazyListState(initialFirstVisibleItemIndex = days.indexOf(day))
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ compact = !compact }) { Text(if (compact) "展开时间表" else "追番时间表") }
        LazyRow(Modifier.weight(1f), state = state, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(days, key = { it.timestamp }) { date ->
                FilterChip(day == date, { selected = date.timestamp; compact = false }, { Text(date.label) })
            }
        }
        TextButton({ revision++ }) { Text("更新") }
    }
    if (compact) return
    if (day.episodes.isEmpty()) Text("当日暂无更新", Modifier.padding(horizontal = 16.dp))
    else key(day.timestamp) {
        LazyRow(contentPadding = PaddingValues(10.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(day.episodes, key = { it.id }) { entry ->
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.width(208.dp).clickable { open(entry.id) }, verticalAlignment = Alignment.CenterVertically) {
                        if (entry.image.isNotBlank()) ContentImage(entry.image, null, Modifier.size(54.dp, 72.dp), ContentScale.Crop)
                        Column(Modifier.padding(8.dp)) {
                            Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(entry.info, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
