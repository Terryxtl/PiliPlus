package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// lib/models/common/search/{article,user}_search_type.dart at cc14046.
private data class SortChoice(val label: String, val order: String, val direction: Int = 0)

private val articleSorts = listOf(
    SortChoice("综合排序", ""), SortChoice("最新发布", "pubdate"), SortChoice("最多点击", "click"),
    SortChoice("最多喜欢", "attention"), SortChoice("最多评论", "scores"),
)
private val userSorts = listOf(
    SortChoice("默认排序", ""), SortChoice("粉丝数由高到低", "fans"), SortChoice("粉丝数由低到高", "fans", 1),
    SortChoice("Lv等级由高到低", "level"), SortChoice("Lv等级由低到高", "level", 1),
)
private val articleZones = listOf("全部分区" to 0, "动画" to 2, "游戏" to 1, "影视" to 28, "生活" to 3,
    "兴趣" to 29, "轻小说" to 16, "科技" to 17, "笔记" to 41)
private val userTypes = listOf("全部用户" to 0, "UP主" to 1, "普通用户" to 2, "认证用户" to 3)

internal data class SearchTypeFilter(val order: String, val direction: Int, val category: Int)

@Stable
internal class SearchTypeFilters {
    var sort by mutableIntStateOf(0)
    var category by mutableIntStateOf(0)
}

@Composable
internal fun rememberTypeFilters(term: String): SearchTypeFilters = rememberSaveable(term,
    saver = androidx.compose.runtime.saveable.listSaver<SearchTypeFilters, Int>(
        save = { listOf(it.sort, it.category) },
        restore = { values -> SearchTypeFilters().apply { sort = values[0]; category = values[1] } })
) { SearchTypeFilters() }

@Composable
internal fun SearchTypeFilterBar(state: SearchTypeFilters, users: Boolean, onFilter: () -> Unit): SearchTypeFilter {
    val sorts = if (users) userSorts else articleSorts
    val categories = if (users) userTypes else articleZones
    val sort = sorts[state.sort]
    val category = categories[state.category]
    val label = if (users) "用户类型" else "分区"
    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("排序：${sort.label}", Modifier.weight(1.2f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("$label：${category.first}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton(onFilter) { Text("筛选") }
    }
    return SearchTypeFilter(sort.order, sort.direction, category.second)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchTypeFilterSheet(state: SearchTypeFilters, users: Boolean, dismiss: () -> Unit) {
    val sorts = if (users) userSorts else articleSorts
    val categories = if (users) userTypes else articleZones
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(if (users) "用户粉丝数及等级排序顺序" else "排序", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sorts.forEachIndexed { index, choice ->
                FilterChip(state.sort == index, { state.sort = index; dismiss() }, { Text(choice.label) })
            }
        }
        Text(if (users) "用户分类" else "分区", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            categories.forEachIndexed { index, choice ->
                FilterChip(state.category == index, { state.category = index; dismiss() }, { Text(choice.first) })
            }
        }
    }
}
