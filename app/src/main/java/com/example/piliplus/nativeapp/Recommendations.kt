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
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

internal const val KEEP_RECOMMENDATIONS = "enableSaveLastData"
internal const val MARK_RECOMMENDATIONS = "savedRcmdTip"

@Composable
internal fun SourceSetting() {
    val prefs = LocalApp.current.prefs
    val owner = LocalApp.current.accounts.state.collectAsState().value.forUse(Purpose.RECOMMEND)
    val personalized = owner?.recommendations?.value == true
    var current by remember { mutableStateOf(RecommendSource.read(prefs)) }
    var editing by remember { mutableStateOf(false) }
    ListItem({ Text("首页推荐来源") }, Modifier.clickable { editing = true },
        supportingContent = { Text(current.label + if (personalized) " · 个性化推荐" else " · 游客请求") })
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

private data class HiddenCard(val entry: Entry, val index: Int, val reason: String?, val remote: FeedReason?)

@Composable
internal fun Recommendations(open: Open, cell: Dp) {
    val app = LocalApp.current
    val identity by app.accounts.state.collectAsState()
    if (identity === Identity.Checking) return
    val owner = identity.forUse(Purpose.RECOMMEND)
    val personalized = owner?.recommendations?.value == true && !app.prefs.getBoolean("private", false)
    key(identity, personalized) { RecommendationList(open, cell, owner, personalized) }
}

@Composable
private fun RecommendationList(open: Open, cell: Dp, owner: Active?, personalized: Boolean) {
    val app = LocalApp.current
    val local = app.feedbackPrefs(owner)
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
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
    fun submit(choice: FeedReason, undo: Boolean, done: () -> Unit) {
        if (sending || owner == null || !personalized) return
        sending = true
        failure = ""
        scope.launch {
            try {
                app.accounts.feedback(owner, choice, undo)
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.readable()
            } finally {
                sending = false
            }
        }
    }
    fun hide(entry: Entry, reason: String?, remote: FeedReason? = null) {
        val index = state.entries.indexOf(entry)
        if (index < 0) return
        if (remote == null) RcmdRules.dislike(local, entry.id)
        state.entries = state.entries.filterNot { it.id == entry.id }
        last = HiddenCard(entry, index, reason, remote)
        target = null
    }
    val actions = listOf(
        CoverAction({ "不感兴趣" }) { entry ->
            if (source == RecommendSource.APP) target = entry else hide(entry, null)
            val unchanged: (Entry) -> Boolean = { false }
            unchanged
        },
        blockUploaderAction(app, owner)
    )
    if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failure.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        Text(failure, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton({ failure = "" }) { Text("关闭") }
    }
    val hidden = last
    if (hidden != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((if (hidden.remote == null) "仅本机隐藏" else "已提交平台") + (hidden.reason?.let { " · $it" } ?: ""), Modifier.weight(1f), maxLines = 2)
            fun restore() {
                val entry = hidden.entry
                val rules = RcmdRules.read(app.prefs, local)
                if (hidden.remote == null) local.edit().putStringSet(PREF_RCMD_DISLIKED, rules.disliked - entry.id).apply()
                if (entry.mid.toLongOrNull()?.let { it in rules.blockedUps } != true && state.entries.none { it.id == entry.id })
                    state.entries = state.entries.toMutableList().apply { add(hidden.index.coerceAtMost(size), entry) }
                last = null
            }
            TextButton({
                if (hidden.remote == null) restore() else submit(hidden.remote, true, ::restore)
            }, enabled = !sending) { Text("撤销") }
            TextButton({ last = null }) { Text("关闭") }
        }
    }
    Feed(source, open, cell = cell, retained = state, actions = actions) { page ->
        filteredRecommend(app, page, source, reasons, owner, personalized)
    }
    target?.let { entry ->
        val options = reasons[entry.id].orEmpty()
        val remote = personalized && owner?.session?.canUseApp() == true && options.any { it.supported }
        AlertDialog(onDismissRequest = { target = null }, title = { Text("不感兴趣") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(if (remote) "点击“提交”将以 UID ${owner?.profile?.mid} 向哔哩哔哩发送对应原因。也可仅在本机隐藏。"
                        else "选择原因只会在本机隐藏此卡片，可撤销。")
                    for ((feedback, label) in listOf(false to "我不想看", true to "反馈")) {
                        val group = options.filter { it.feedback == feedback }
                        if (group.isNotEmpty()) Text(label, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                        group.forEach { choice ->
                            if (remote && choice.supported) {
                                TextButton({
                                    target = null
                                    submit(choice, false) { hide(entry, choice.label, choice) }
                                }, enabled = !sending) { Text("提交 · " + choice.label) }
                            } else TextButton({ hide(entry, choice.label) }) {
                                Text(if (remote) "仅本机 · " + choice.label else choice.label)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ hide(entry, null) }) { Text("仅本机隐藏") } },
            dismissButton = { TextButton({ target = null }) { Text("取消") } })
    }
}
