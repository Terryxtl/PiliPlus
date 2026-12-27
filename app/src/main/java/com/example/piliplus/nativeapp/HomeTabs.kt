package com.example.piliplus.nativeapp

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal const val HOME_TABS = "tabBarSort"

internal enum class HomeTab(val label: String) {
    LIVE("直播"), RECOMMEND("推荐"), HOT("热门"), RANK("分区"), ANIME("番剧"), CINEMA("影视")
}

internal fun readHomeTabs(prefs: SharedPreferences): List<HomeTab> {
    val saved = prefs.all[HOME_TABS] as? String
    return saved?.split(',')?.mapNotNull { name -> HomeTab.entries.find { it.name == name } }
        ?.distinct().orEmpty().ifEmpty { HomeTab.entries.toList() }
}

@Composable
internal fun HomeTabsEditor(back: () -> Unit) {
    val app = LocalApp.current
    val prefs = app.prefs
    var enabled by rememberSaveable { mutableStateOf(readHomeTabs(prefs).map { it.name }) }
    var order by rememberSaveable { mutableStateOf(enabled + (HomeTab.entries.map { it.name } - enabled.toSet())) }
    fun move(from: Any, to: Any) {
        reorderByKey(order, from, to) { it }?.let { order = it }
    }
    val reorder = rememberReorderState(canMove = { _, _ -> true }, move = ::move)
    Column(Modifier.fillMaxSize()) {
        Heading("首页标签页编辑", back) {
            TextButton({
                prefs.edit().remove(HOME_TABS).apply()
                app.note("重置成功，下次启动时生效")
                back()
            }) { Text("重置") }
            TextButton({
                prefs.edit().putString(HOME_TABS, order.filter { it in enabled }.joinToString(",")).apply()
                app.note("保存成功，下次启动时生效")
            }, enabled = enabled.isNotEmpty()) { Text("保存") }
        }
        ContentWidth {
            Column {
                Text(if (enabled.isEmpty()) "至少保留一个标签页" else "长按拖动排序，保存后下次启动生效",
                    Modifier.padding(16.dp), color = if (enabled.isEmpty()) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(state = reorder.list) {
                    itemsIndexed(order, key = { _, id -> id }) { index, id ->
                        val label = HomeTab.valueOf(id).label
                        val checked = id in enabled
                        ListItem({ Text(label) }, Modifier.reorderRow(reorder, id)
                            .toggleable(checked, role = Role.Checkbox) {
                                enabled = if (it) enabled + id else enabled - id
                            },
                            leadingContent = { Checkbox(checked, null) },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    MoveButtons(label, index > 0, index < order.lastIndex,
                                        { move(id, order[index - 1]) }, { move(id, order[index + 1]) })
                                    DragHandle(reorder, id, "拖动排序 $label")
                                }
                            })
                    }
                }
            }
        }
    }
}
