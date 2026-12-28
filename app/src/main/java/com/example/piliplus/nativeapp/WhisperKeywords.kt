package com.example.piliplus.nativeapp

import android.content.Context
import android.icu.text.BreakIterator
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.util.Locale

internal data class WhisperRules(val words: List<String>, val limit: Int, val chars: Int) {
    fun problem(word: String): String? = when {
        word.isBlank() -> "请输入屏蔽词"
        word in words -> "已存在相同屏蔽词"
        words.size >= limit -> "已达到屏蔽词数量上限"
        keywordLength(word) > chars || word.toByteArray().size > 4096 -> "屏蔽词过长"
        else -> null
    }
}

// Upstream's length formatter counts grapheme clusters, including joined emoji.
internal fun keywordLength(word: String): Int {
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(word)
    var size = 0
    while (iterator.next() != BreakIterator.DONE) size++
    return size
}

internal fun AccountApi.whisperRules(session: Session): WhisperRules {
    val fields = inboxAudio(session, InboxAudioRpc.LIST, byteArrayOf())
    val words = fields.all(1).map { ImFields(it).string(1).also { word -> require(word.isNotBlank()) } }
    val limit = fields.number(2)
    val chars = fields.number(3)
    if (limit !in 1..Int.MAX_VALUE.toLong() || chars <= 0) throw AccountFailure("未读取到屏蔽词限制")
    return WhisperRules(words.distinct(), limit.toInt(), minOf(chars, 20L).toInt())
}

internal fun AccountApi.changeWhisperRule(session: Session, rules: WhisperRules, word: String, add: Boolean): WhisperRules {
    if (add) require(rules.problem(word) == null) else require(word in rules.words)
    val reply = inboxAudio(session, if (add) InboxAudioRpc.ADD else InboxAudioRpc.DELETE,
        ImProto().string(1, word).bytes())
    val saved = if (add) reply.all(2).lastOrNull()?.let { ImFields(it).string(1) }
        ?.takeIf { it.isNotBlank() } ?: word else word
    return rules.copy(words = if (add) (rules.words + saved).distinct() else rules.words - word)
}

// Web logins can independently hide incoming messages locally. Do not copy these words to the
// server, include them in the general settings export, or auto-switch to local mode on RPC error.
private fun Context.rulePrefs() = getSharedPreferences("whisper.local.rules", Context.MODE_PRIVATE)
internal fun Context.localWhisperRules(mid: Long) =
    WhisperRules(rulePrefs().getStringSet(mid.toString(), null).orEmpty().sorted(), 100, 20)

private fun Context.saveWhisperRules(mid: Long, rules: WhisperRules, word: String, add: Boolean): WhisperRules {
    if (add) require(rules.problem(word) == null) else require(word in rules.words)
    val words = if (add) rules.words + word else rules.words - word
    if (!rulePrefs().edit().putStringSet(mid.toString(), words.toSet()).commit())
        throw AccountFailure("无法保存本机屏蔽词")
    return rules.copy(words = words)
}

internal fun List<String>.blocksWhisper(text: String) = any { text.contains(it, ignoreCase = true) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WhisperKeywords(active: Active, back: () -> Unit) {
    WhisperSecureWindow()
    BackHandler(onBack = back)
    val app = LocalApp.current
    var remote by remember { mutableStateOf(active.session.canUseApp()) }
    var reload by remember { mutableIntStateOf(0) }
    Column {
        Heading("消息屏蔽词", back) {
            TextButton({ reload++ }) { Text("刷新") }
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(remote, { remote = true }, { Text("账号同步") }, enabled = active.session.canUseApp())
            FilterChip(!remote, { remote = false }, { Text("仅本机") })
        }
        Text(when {
            remote -> "添加后，将不再接收包含屏蔽词的消息"
            else -> "仅隐藏该账号在本机收到的私信及预览，未读数以服务端为准。同步需客户端登录。"
        }, Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        key(remote, reload) {
            val synced = remote
            Load(Unit, {
                app.accounts.inboxRequest(active) { if (synced) whisperRules(it) else app.localWhisperRules(it.mid) }
            }) { loaded ->
                var rules by remember { mutableStateOf(loaded) }
                var dialog by remember { mutableStateOf<String?>(null) }
                val full = rules.words.size >= rules.limit
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (rules.words.isEmpty()) "还未添加屏蔽词" else "点击屏蔽词即可删除")
                    Text("${rules.words.size}/${rules.limit}")
                }
                FlowRow(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    rules.words.forEach { word -> AssistChip({ dialog = word }, { Text(word) }) }
                }
                FilledTonalButton({ dialog = "" }, Modifier.fillMaxWidth().padding(16.dp), enabled = !full) {
                    Text(if (full) "已达到屏蔽词数量上限" else "添加消息屏蔽词")
                }
                dialog?.let { target ->
                    val sync = remote
                    KeywordDialog(target, rules, { dialog = null }, { word, add ->
                        app.accounts.inboxRequest(active) {
                            if (sync) changeWhisperRule(it, rules, word, add)
                            else app.saveWhisperRules(it.mid, rules, word, add)
                        }
                    }) {
                        rules = it
                        dialog = null
                        app.note(if (target.isEmpty()) "添加成功" else "删除成功")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KeywordDialog(target: String, rules: WhisperRules, dismiss: () -> Unit,
                          submit: suspend (String, Boolean) -> WhisperRules, done: (WhisperRules) -> Unit) {
    val add = target.isEmpty()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf(target) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val problem = if (add) rules.problem(input) else null
    val confirm: @Composable () -> Unit = {
        TextButton({
            if (!busy) {
                busy = true
                val word = input
                scope.launch {
                    try {
                        done(withContext(Dispatchers.IO) { submit(word, add) })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.readable() + "，请刷新确认结果"
                    } finally {
                        busy = false
                    }
                }
            }
        }, enabled = !busy && problem == null && error == null) { Text(if (add) "添加" else "删除") }
    }
    val cancel: @Composable () -> Unit = { TextButton(dismiss, enabled = !busy) { Text("取消") } }
    if (add) {
        ModalBottomSheet(onDismissRequest = { if (!busy) dismiss() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
                confirmValueChange = { !busy || it != SheetValue.Hidden })) {
            Column(Modifier.fillMaxWidth().padding(16.dp).imePadding()) {
                Text("添加消息屏蔽词", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(input, { if (it.length <= 4096) input = it },
                    Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    placeholder = { Text("请输入") })
                Text("${keywordLength(input)}/${rules.chars}", style = MaterialTheme.typography.bodySmall)
                (error ?: problem?.takeIf { input.isNotEmpty() })?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    cancel()
                    confirm()
                }
            }
        }
    } else AlertDialog({ if (!busy) dismiss() }, title = { Text("删除屏蔽词？") },
        text = { Text(error ?: "“$target” 将不再生效") }, dismissButton = cancel, confirmButton = confirm)
}

internal fun List<WhisperThread>.maskPreviews(words: List<String>) = map {
    if (!it.mine && words.blocksWhisper(it.preview)) it.copy(preview = "［已屏蔽］") else it
}
