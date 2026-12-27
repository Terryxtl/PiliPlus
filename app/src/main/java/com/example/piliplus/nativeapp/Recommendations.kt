package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

internal const val KEEP_RECOMMENDATIONS = "enableSaveLastData"
internal const val MARK_RECOMMENDATIONS = "savedRcmdTip"

@Composable
internal fun SourceSetting() {
    val prefs = LocalApp.current.prefs
    var current by remember { mutableStateOf(RecommendSource.read(prefs)) }
    var editing by remember { mutableStateOf(false) }
    ListItem({ Text("首页推荐来源") }, Modifier.clickable { editing = true },
        supportingContent = { Text(current.label + " · 游客请求") })
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("首页推荐来源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecommendSource.entries.forEach { source ->
                    ListItem({ Text(source.label) }, Modifier.clickable {
                        prefs.edit().putInt(SOURCE_PREF, source.ordinal)
                            .putBoolean("appRcmd", source == RecommendSource.APP).apply()
                        current = source
                        editing = false
                    }, leadingContent = { RadioButton(source == current, null) })
                }
                Text("桌面端使用网页接口，每页请求 30 条。App 端可能限制游客访问，失败时可手动切换来源。")
            }
        }, confirmButton = { TextButton({ editing = false }) { Text("取消") } })
}

private class ReasonCache {
    private var latest = ConcurrentHashMap<String, List<FeedReason>>()
    fun begin(visible: List<Entry>): ConcurrentHashMap<String, List<FeedReason>> {
        val next = ConcurrentHashMap<String, List<FeedReason>>()
        for (entry in visible) latest[entry.id]?.let { next[entry.id] = it }
        latest = next
        return next
    }
}

private data class HiddenCard(val entry: Entry, val index: Int, val reason: String?)

@Composable
internal fun Recommendations(open: Open, cell: Dp) {
    val app = LocalApp.current
    val source = remember(app) { RecommendSource.read(app.prefs) }
    val state = remember(source) {
        FeedState(source, app.prefs.getBoolean(KEEP_RECOMMENDATIONS, true),
            app.prefs.getBoolean(MARK_RECOMMENDATIONS, true))
    }
    // New loads get their own map. Keep only the metadata for cards still on screen.
    val cache = remember(state) { ReasonCache() }
    val reasons = remember(state, state.revision) { cache.begin(state.entries) }
    var target by remember(state, state.revision) { mutableStateOf<Entry?>(null) }
    var last by remember(state, state.revision) { mutableStateOf<HiddenCard?>(null) }
    fun hide(entry: Entry, reason: String?) {
        val index = state.entries.indexOf(entry)
        if (index < 0) return
        RcmdRules.dislike(app.prefs, entry.id)
        state.entries = state.entries.filterNot { it.id == entry.id }
        last = HiddenCard(entry, index, reason)
        target = null
    }
    val actions = listOf(
        CoverAction({ "不感兴趣" }) { entry ->
            if (source == RecommendSource.APP) target = entry else hide(entry, null)
            val unchanged: (Entry) -> Boolean = { false }
            unchanged
        },
        blockUploaderAction(app)
    )
    val hidden = last
    if (hidden != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("仅本机隐藏" + (hidden.reason?.let { " · $it" } ?: ""), Modifier.weight(1f), maxLines = 2)
            TextButton({
                val entry = hidden.entry
                val rules = RcmdRules.read(app.prefs)
                app.prefs.edit().putStringSet(PREF_RCMD_DISLIKED, rules.disliked - entry.id).apply()
                if (entry.mid.toLongOrNull()?.let { it in rules.blockedUps } != true && state.entries.none { it.id == entry.id })
                    state.entries = state.entries.toMutableList().apply { add(hidden.index.coerceAtMost(size), entry) }
                last = null
            }) { Text("撤销") }
            TextButton({ last = null }) { Text("关闭") }
        }
    }
    Feed(source, open, cell = cell, retained = state, actions = actions) { page ->
        filteredRecommend(app, page, source, reasons)
    }
    target?.let { entry ->
        val options = reasons[entry.id].orEmpty()
        AlertDialog(onDismissRequest = { target = null }, title = { Text("不感兴趣") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("当前登录方式不支持向平台提交反馈。选择原因只会在本机隐藏此卡片，可撤销。")
                    for ((feedback, label) in listOf(false to "我不想看", true to "反馈")) {
                        val group = options.filter { it.feedback == feedback }
                        if (group.isNotEmpty()) Text(label, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                        group.forEach { choice ->
                            TextButton({ hide(entry, choice.label) }) { Text(choice.label) }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ hide(entry, null) }) { Text("仅本机隐藏") } },
            dismissButton = { TextButton({ target = null }) { Text("取消") } })
    }
}
