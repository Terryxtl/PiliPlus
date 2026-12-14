package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// Ported from upstream lib/pages/pgc_index: condition rows, sort orders and a results grid.

/** "pgcIndex:<type>", where type is one of [PGC_INDEX_KINDS] (1 番剧 by default). */
@Composable
internal fun PgcIndexPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val initial = pgcIndexKind(route.substringAfter(':', "").toIntOrNull() ?: 1).type
    var type by rememberSaveable { mutableIntStateOf(initial) }
    Column(Modifier.fillMaxSize()) {
        Heading("索引", back)
        Choices(PGC_INDEX_KINDS.map { it.label }, PGC_INDEX_KINDS.indexOfFirst { it.type == type }) {
            type = PGC_INDEX_KINDS[it].type
        }
        Spacer(Modifier.height(4.dp))
        key(type) {
            val current = type
            Load(current, { app.api.guest { pgcIndexFilters(current) } }) { conditions ->
                PgcIndexBody(current, conditions, open)
            }
        }
    }
}

@Composable
private fun PgcIndexBody(type: Int, conditions: PgcConditions, open: Open) {
    val api = LocalApp.current.api
    val layout = rememberWindowLayout()
    var picked by rememberSaveable(type) { mutableStateOf("") }
    var pickedOrder by rememberSaveable(type) { mutableStateOf("") }
    val filters = conditions.selection(decodePicks(picked))
    val order = conditions.order(pickedOrder)
    val choose: (String, String) -> Unit = { field, keyword -> picked = encodePicks(filters + (field to keyword)) }
    val results: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier) {
            // Feed only stops after an empty page; skip that request once the service says nothing follows.
            val last = remember(type, filters, order) { intArrayOf(Int.MAX_VALUE) }
            Feed(listOf(type, filters, order), open, cell = feedCell(layout)) { page ->
                if (page > last[0]) emptyList()
                else api.guest { pgcIndex(type, filters, order, page) }.also {
                    if (!it.more) last[0] = page
                }.entries
            }
        }
    }
    if (layout.twoPane) Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(.32f).fillMaxHeight().verticalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 10.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (conditions.orders.isNotEmpty()) ConditionGroup("排序", conditions.orders.map { it.field to it.name }, order) {
                pickedOrder = it
            }
            conditions.filters.forEach { filter ->
                ConditionGroup(filter.name, filter.values.map { it.keyword to it.name }, filters[filter.field].orEmpty()) {
                    choose(filter.field, it)
                }
            }
        }
        VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        results(Modifier.weight(.68f).fillMaxHeight())
    } else Column(Modifier.fillMaxSize()) {
        val rows = conditions.filters.size + if (conditions.orders.isNotEmpty()) 1 else 0
        var expanded by rememberSaveable(type) { mutableStateOf(false) }
        // Like upstream, more than five rows start half folded so the grid keeps room on a phone.
        val shown = if (rows > 5 && !expanded) rows / 2 else rows
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            var index = 0
            if (conditions.orders.isNotEmpty()) {
                Choices(conditions.orders.map { it.name }, conditions.orders.indexOfFirst { it.field == order }) {
                    pickedOrder = conditions.orders[it].field
                }
                index++
            }
            conditions.filters.forEach { filter ->
                if (index++ < shown) {
                    Choices(filter.values.map { it.name }, filter.values.indexOfFirst { it.keyword == filters[filter.field] }) {
                        choose(filter.field, filter.values[it].keyword)
                    }
                }
            }
        }
        if (rows > 5) TextButton({ expanded = !expanded }, Modifier.padding(start = 6.dp)) {
            Text(if (expanded) "收起筛选" else "展开筛选")
        }
        results(Modifier.weight(1f).fillMaxWidth())
    }
}

/** A labelled group of chips for the wide layout's filter column; every value stays visible. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionGroup(name: String, values: List<Pair<String, String>>, selected: String, select: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (name.isNotBlank()) Text(name, style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            values.forEach { (key, label) ->
                FilterChip(selected = key == selected, onClick = { select(key) }, label = { Text(label) },
                    shape = CircleShape)
            }
        }
    }
}
