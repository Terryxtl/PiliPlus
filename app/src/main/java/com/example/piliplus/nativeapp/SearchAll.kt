package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException

// Port of upstream lib/pages/search_panel/all: the 综合 tab. The first page shows the
// bangumi, film, user and live groups above the video results; later pages add videos only.

/**
 * 综合 search results for [keyword]. [showType] receives the index of a type in
 * [SEARCH_TYPE_ORDER] (0 视频, 1 番剧, 2 影视, 3 直播间, 4 用户, 5 专栏) when the user asks for more.
 * [firstAid] receives the first video's aid after the first page loads (upstream onPushDetail).
 */
@Composable
internal fun SearchAllResults(keyword: String, open: Open, filter: SearchVideoFilter = SearchVideoFilter(),
                              firstAid: (Long) -> Unit = {}, showType: (Int) -> Unit) {
    val app = LocalApp.current
    val cell = feedCell(rememberWindowLayout())
    var refresh by remember { mutableIntStateOf(0) }
    key(keyword, filter, refresh) {
        var first by remember { mutableStateOf<SearchAllPage?>(null) }
        var videos by remember { mutableStateOf(emptyList<Entry>()) }
        var page by remember { mutableIntStateOf(1) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var end by remember { mutableStateOf(false) }
        LaunchedEffect(page, attempt) {
            loading = true
            error = null
            val requested = page
            try {
                val data = app.api.guest { searchAll(keyword, requested, filter) }
                if (requested == 1) {
                    first = data
                    firstAid(data.firstAid)
                }
                val merged = (videos + data.videos).distinctBy { it.id }
                end = merged.size == videos.size || (data.pages in 1..requested)
                videos = merged
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            }
            loading = false
        }
        val head = first
        val shown = videos
        LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxSize().testTag("searchAll"), contentPadding = PaddingValues(7.dp)) {
            head?.groups?.forEach { group ->
                item(key = "group:" + group.type, span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth()) {
                        SearchAllHeader(group.title, head?.counts?.get(group.type)) {
                            showType(SEARCH_TYPE_ORDER.indexOf(group.type))
                        }
                        SearchAllGroup(group, cell, open)
                    }
                }
            }
            if (shown.isNotEmpty()) {
                item(key = "videos", span = { GridItemSpan(maxLineSpan) }) {
                    SearchAllHeader("相关视频", head?.counts?.get("video")) { showType(0) }
                }
                items(shown, key = { it.id }) { Cover(it, open) }
            }
            // Upstream shows card skeletons until the first page arrives.
            if (loading && head == null && shown.isEmpty() && error == null) {
                items(SKELETON_COUNT, key = { "skeleton:$it" }) { SkeletonCover() }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    error != null -> Failure(error!!) { attempt++ }
                    loading && head == null && shown.isEmpty() -> Spacer(Modifier.height(1.dp))
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    shown.isEmpty() && head?.groups.isNullOrEmpty() -> Failure("没有找到相关结果") { refresh++ }
                    !end -> TextButton({ page++ }) { Text("加载更多") }
                    else -> TextButton({ refresh++ }) { Text("刷新") }
                }
            }
        }
    }
}

@Composable
private fun SearchAllHeader(title: String, count: Int?, more: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(more) { Text(if (count != null && count > 0) "查看全部 $count 个" else "查看更多") }
    }
}

@Composable
private fun SearchAllGroup(group: SearchGroup, cell: androidx.compose.ui.unit.Dp, open: Open) {
    when (group.type) {
        "bili_user" -> group.entries.forEach { SearchAllUser(it, open) }
        "live_room" -> LazyRow(Modifier.fillMaxWidth()) {
            items(group.entries.size, key = { group.entries[it].id }) { i ->
                Box(Modifier.width(cell + 30.dp)) { Cover(group.entries[i], open) }
            }
        }
        else -> if (group.entries.size == 1) {
            val entry = group.entries.first()
            ListItem({ Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                Modifier.clickable { open(entry.id) },
                supportingContent = { if (entry.by.isNotEmpty()) Text(entry.by) },
                leadingContent = { SearchAllPoster(entry, Modifier.width(80.dp)) })
        } else LazyRow(Modifier.fillMaxWidth()) {
            items(group.entries.size, key = { group.entries[it].id }) { i ->
                val entry = group.entries[i]
                Column(Modifier.width(112.dp).clickable { open(entry.id) }.padding(5.dp)) {
                    SearchAllPoster(entry, Modifier.fillMaxWidth())
                    Text(entry.title, Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall)
                    if (entry.by.isNotEmpty()) Text(entry.by, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SearchAllPoster(entry: Entry, modifier: Modifier) {
    AsyncImage(entry.image, null, modifier.aspectRatio(.75f).clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)
}

@Composable
private fun SearchAllUser(entry: Entry, open: Open) {
    ListItem({ Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { open(entry.id) },
        supportingContent = {
            Text(listOf(entry.info, entry.by).filter { it.isNotEmpty() }.joinToString("\n"),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            AsyncImage(entry.image, null, Modifier.size(48.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)
        })
}

private const val SKELETON_COUNT = 10

/** Grey placeholder in the shape of [Cover], shown while the first results load. */
@Composable
internal fun SkeletonCover() {
    val shade = MaterialTheme.colorScheme.surfaceVariant
    Column(Modifier.padding(5.dp).testTag("skeleton")) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.65f).clip(RoundedCornerShape(10.dp)).background(shade))
        Box(Modifier.padding(top = 7.dp).fillMaxWidth(.9f).height(13.dp).clip(RoundedCornerShape(4.dp)).background(shade))
        Box(Modifier.padding(top = 6.dp).fillMaxWidth(.5f).height(11.dp).clip(RoundedCornerShape(4.dp)).background(shade))
    }
}

// ---- 视频筛选 ----

/** Filter choices kept across rotation. [pubTime] is an index of [SEARCH_PUB_TIMES], or -1 for custom dates. */
@Stable
internal class SearchFilterState(order: Int = 0, duration: Int = 0, zone: Int = 0, pubTime: Int = 0,
                                 begin: Long = 0, end: Long = 0) {
    var order by mutableIntStateOf(order)
    var duration by mutableIntStateOf(duration)
    var zone by mutableIntStateOf(zone)
    var pubTime by mutableIntStateOf(pubTime)
    var begin by mutableLongStateOf(begin)
    var end by mutableLongStateOf(end)

    val filter get() = SearchVideoFilter(
        if (order == 0) "" else SEARCH_ORDERS.getOrNull(order)?.first.orEmpty(),
        duration.coerceIn(0, SEARCH_DURATIONS.lastIndex),
        SEARCH_ZONES.getOrNull(zone)?.second ?: 0,
        if (pubTime == 0) 0 else begin, if (pubTime == 0) 0 else end)

    companion object {
        val Saver = listSaver<SearchFilterState, Long>(
            save = { listOf(it.order.toLong(), it.duration.toLong(), it.zone.toLong(), it.pubTime.toLong(), it.begin, it.end) },
            restore = { SearchFilterState(it[0].toInt(), it[1].toInt(), it[2].toInt(), it[3].toInt(), it[4], it[5]) })
    }
}

@Composable
internal fun rememberSearchFilter(): SearchFilterState = rememberSaveable(saver = SearchFilterState.Saver) { SearchFilterState() }

/** Sort chips with the 筛选 button, as upstream SearchVideoPanel's header. */
@Composable
internal fun SearchFilterBar(state: SearchFilterState, withDuration: Boolean) {
    var sheet by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Choices(SEARCH_ORDERS.map { it.second }, state.order) { state.order = it }
        }
        TextButton({ sheet = true }) { Text("筛选") }
    }
    if (sheet) SearchFilterSheet(state, withDuration) { sheet = false }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SearchFilterSheet(state: SearchFilterState, withDuration: Boolean, dismiss: () -> Unit) {
    val app = LocalApp.current
    // 0 none, 1 begin, 2 end
    var picking by remember { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
            .padding(bottom = 32.dp)) {
            Text("发布时间", style = MaterialTheme.typography.titleMedium)
            FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SEARCH_PUB_TIMES.forEachIndexed { i, label ->
                    FilterChip(state.pubTime == i, {
                        val (begin, end) = pubTimeRange(i)
                        state.pubTime = i
                        state.begin = begin
                        state.end = end
                        dismiss()
                    }, { Text(label) })
                }
            }
            // Default custom range, as upstream: the first day of this month to today.
            val today = java.util.Calendar.getInstance()
            val monthStart = (today.clone() as java.util.Calendar).apply { set(java.util.Calendar.DAY_OF_MONTH, 1) }
            val shownBegin = if (state.pubTime == -1) state.begin else dayStart(monthStart)
            val shownEnd = if (state.pubTime == -1) state.end else dayEnd(today)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ picking = 1 }, Modifier.weight(1f)) { Text(dateText(shownBegin)) }
                Text("至", style = MaterialTheme.typography.bodySmall)
                OutlinedButton({ picking = 2 }, Modifier.weight(1f)) { Text(dateText(shownEnd)) }
            }
            if (withDuration) {
                Text("内容时长", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium)
                FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SEARCH_DURATIONS.forEachIndexed { i, label ->
                        FilterChip(state.duration == i, {
                            state.duration = i
                            app.note("「$label」的筛选结果")
                            dismiss()
                        }, { Text(label) })
                    }
                }
            }
            Text("内容分区", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium)
            FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SEARCH_ZONES.forEachIndexed { i, (label, _) ->
                    FilterChip(state.zone == i, {
                        state.zone = i
                        app.note("「$label」的筛选结果")
                        dismiss()
                    }, { Text(label) })
                }
            }
        }
    }
    if (picking != 0) {
        val begin = picking == 1
        val today = java.util.Calendar.getInstance()
        val monthStart = (today.clone() as java.util.Calendar).apply { set(java.util.Calendar.DAY_OF_MONTH, 1) }
        val currentBegin = if (state.pubTime == -1) state.begin else dayStart(monthStart)
        val currentEnd = if (state.pubTime == -1) state.end else dayEnd(today)
        SearchDatePicker(if (begin) currentBegin else currentEnd,
            min = if (begin) FIRST_VIDEO_DAY else currentBegin, max = if (begin) currentEnd else dayEnd(today),
            dismiss = { picking = 0 }) { day ->
            state.begin = if (begin) dayStart(day) else currentBegin
            state.end = if (begin) currentEnd else dayEnd(day)
            state.pubTime = -1
            picking = 0
        }
    }
}

/** 2009-06-26, the first day upstream's date picker allows. */
private val FIRST_VIDEO_DAY: Long = java.util.Calendar.getInstance().run {
    clear(); set(2009, java.util.Calendar.JUNE, 26); timeInMillis / 1000
}

private fun dateText(seconds: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).format(java.util.Date(seconds * 1000))

/** Picks a local day between [min] and [max] (Unix seconds); the picker itself works in UTC days. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchDatePicker(initial: Long, min: Long, max: Long, dismiss: () -> Unit, pick: (java.util.Calendar) -> Unit) {
    fun utcDay(seconds: Long): Long {
        val local = java.util.Calendar.getInstance().apply { timeInMillis = seconds * 1000 }
        return java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).run {
            clear()
            set(local.get(java.util.Calendar.YEAR), local.get(java.util.Calendar.MONTH), local.get(java.util.Calendar.DAY_OF_MONTH))
            timeInMillis
        }
    }
    val low = utcDay(min)
    val high = utcDay(max)
    val picker = rememberDatePickerState(initialSelectedDateMillis = utcDay(initial).coerceIn(low, high),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis in low..high
        })
    DatePickerDialog(onDismissRequest = dismiss, confirmButton = {
        TextButton({
            val chosen = picker.selectedDateMillis
            if (chosen == null) dismiss() else {
                val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = chosen }
                pick(java.util.Calendar.getInstance().apply {
                    clear()
                    set(utc.get(java.util.Calendar.YEAR), utc.get(java.util.Calendar.MONTH), utc.get(java.util.Calendar.DAY_OF_MONTH))
                })
            }
        }) { Text("确定") }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } }) {
        DatePicker(picker)
    }
}
