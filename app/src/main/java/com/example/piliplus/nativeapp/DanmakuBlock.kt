package com.example.piliplus.nativeapp

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap
import java.util.zip.CRC32

/** Local danmaku blocking (弹幕屏蔽). Rules stay on this device; nothing is synced to the account. */
enum class BlockKind(val label: String, val hint: String, val empty: String) {
    KEYWORD("关键词", "包含该文字的弹幕会被屏蔽，不区分大小写", "暂无关键词规则"),
    REGEX("正则", "正则表达式，可省略首尾的 /，不区分大小写", "暂无正则规则"),
    USER("用户", "用户 UID，或弹幕数据中的发送者哈希", "暂无用户规则"),
}

data class BlockRule(val kind: BlockKind, val value: String) {
    val label get() = if (kind == BlockKind.USER && value.all { it in '0'..'9' }) "UID $value" else value
}

/** Longest accepted rule. Long regexes are the usual source of runaway backtracking. */
const val BLOCK_RULE_MAX = 200
private const val BLOCK_RULES_LIMIT = 1000

/**
 * Checks and normalizes user input for a rule. Returns the value to store, or a message
 * that explains why it was rejected. Never throws.
 */
fun checkBlockRule(kind: BlockKind, input: String): Result<String> {
    val text = input.trim()
    if (text.isEmpty()) return Result.failure(IllegalArgumentException("请输入内容"))
    if (text.length > BLOCK_RULE_MAX) return Result.failure(IllegalArgumentException("规则不能超过 $BLOCK_RULE_MAX 个字符"))
    return when (kind) {
        BlockKind.KEYWORD -> Result.success(text)
        BlockKind.REGEX -> {
            val pattern = unwrapSlashes(text)
            if (pattern.isEmpty()) return Result.failure(IllegalArgumentException("请输入正则表达式"))
            val regex = compileBlockRegex(pattern)
                ?: return Result.failure(IllegalArgumentException("正则表达式无效"))
            // A pattern that matches empty text would hide every danmaku.
            if (GuardedRegex(regex).test("") != false) return Result.failure(IllegalArgumentException("该正则会屏蔽全部弹幕"))
            // Try a few long inputs that make nested quantifiers backtrack; reject patterns that stall.
            if (PROBES.any { GuardedRegex(regex).test(it) == null })
                return Result.failure(IllegalArgumentException("正则过于复杂，请简化后再试"))
            Result.success(pattern)
        }
        BlockKind.USER -> {
            val value = text.lowercase()
            when {
                value.length <= 20 && value.all { it in '0'..'9' } -> Result.success(value.trimStart('0').ifEmpty { "0" })
                value.length <= 8 && value.all { it in '0'..'9' || it in 'a'..'f' } -> Result.success(normalizeHash(value))
                else -> Result.failure(IllegalArgumentException("请输入数字 UID 或 8 位以内的十六进制哈希"))
            }
        }
    }
}

private val PROBES = listOf("a".repeat(120) + "!", "哈".repeat(120) + "?", "1".repeat(60) + " " + "x".repeat(59))

private fun unwrapSlashes(text: String) =
    if (text.length >= 2 && text.startsWith('/') && text.endsWith('/')) text.substring(1, text.length - 1) else text

private fun compileBlockRegex(pattern: String): Regex? =
    if (pattern.isEmpty() || pattern.length > BLOCK_RULE_MAX) null
    else try { Regex(pattern, RegexOption.IGNORE_CASE) } catch (_: Exception) { null } catch (_: StackOverflowError) { null }

private fun normalizeHash(hash: String) = hash.lowercase().trimStart('0').ifEmpty { "0" }

/** The sender hash Bilibili puts in danmaku XML: CRC32 of the decimal UID, in lowercase hex. */
fun senderHash(uid: String): String = CRC32().run {
    update(uid.toByteArray())
    normalizeHash(java.lang.Long.toHexString(value))
}

/** Text that gives up once its time budget is spent, so a backtracking regex cannot hang the player. */
private class Budgeted(private val text: CharSequence, private val until: Long) : CharSequence {
    private var reads = 0
    override val length get() = text.length
    override fun get(index: Int): Char {
        if ((++reads and 0x3ff) == 0 && System.nanoTime() > until) throw OutOfBudget()
        return text[index]
    }
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        Budgeted(text.subSequence(startIndex, endIndex), until)
    override fun toString() = text.toString()
}

private class OutOfBudget : RuntimeException()

/** A regex that is switched off for good once a single match runs past its budget. */
private class GuardedRegex(val regex: Regex) {
    @Volatile var broken = false
        private set

    /** true when it matches, false when it does not, null when it ran out of time or failed. */
    fun test(text: String): Boolean? {
        if (broken) return null
        return try {
            regex.containsMatchIn(Budgeted(text, System.nanoTime() + 5_000_000))
        } catch (_: RuntimeException) { broken = true; null } // OutOfBudget, or a failure inside the engine
        catch (_: StackOverflowError) { broken = true; null }
    }
}

/** Precompiled matcher. Build it once per rule change; [blocked] is cheap per bullet. */
class DanmakuFilter internal constructor(rules: List<BlockRule>) {
    private val keywords = rules.filter { it.kind == BlockKind.KEYWORD }.map { it.value }.toTypedArray()
    private val regexes = rules.filter { it.kind == BlockKind.REGEX }
        .mapNotNull { compileBlockRegex(it.value)?.let(::GuardedRegex) }.toTypedArray()
    private val users = rules.filter { it.kind == BlockKind.USER }.flatMapTo(HashSet()) {
        // A numeric entry is a UID; also keep it literally in case it was an all-digit hash.
        if (it.value.all { c -> c in '0'..'9' }) listOf(senderHash(it.value), normalizeHash(it.value)) else listOf(it.value)
    }
    val isEmpty get() = keywords.isEmpty() && regexes.isEmpty() && users.isEmpty()

    fun blocked(bullet: Bullet): Boolean {
        if (users.isNotEmpty() && bullet.user.isNotEmpty() && normalizeHash(bullet.user) in users) return true
        val message = bullet.message
        for (keyword in keywords) if (message.contains(keyword, ignoreCase = true)) return true
        for (regex in regexes) if (regex.test(message) == true) return true
        return false
    }
}

data class BulletOptions(val hideColor: Boolean = false, val hidePinned: Boolean = false,
                         val merge: Boolean = false, val minimum: Int = 0) {
    internal fun applyTo(items: List<Bullet>, local: DanmakuFilter?, cloud: DanmakuFilter?): List<Bullet> {
        val seen = hashMapOf<String, Int>()
        val output = ArrayList<Bullet>()
        val counts = hashMapOf<Int, Int>()
        for (item in items) {
            if ((hideColor && (item.color != -1 || item.vip)) || (hidePinned && item.mode in 4..5) ||
                item.weight < minimum || local?.blocked(item) == true || cloud?.blocked(item) == true) continue
            if (merge && item.motion == null) {
                val prior = seen.putIfAbsent(item.message, output.size)
                if (prior != null) {
                    counts[prior] = (counts[prior] ?: 1) + 1
                    continue
                }
            }
            output.add(item)
        }
        counts.forEach { (i, count) -> output[i] = output[i].copy(message = "${output[i].message} ×$count") }
        return output
    }
}

data class BlockState(val enabled: Boolean = true, val rules: List<BlockRule> = emptyList(),
                      val options: BulletOptions = BulletOptions()) {
    /** null when nothing should be filtered, so the overlay keeps its unfiltered path. */
    val filter: DanmakuFilter? by lazy {
        if (!enabled || rules.isEmpty()) null else DanmakuFilter(rules).takeUnless { it.isEmpty }
    }
    fun count(kind: BlockKind) = rules.count { it.kind == kind }
    fun list(kind: BlockKind) = rules.filter { it.kind == kind }
}

class DanmakuBlockStore(private val prefs: SharedPreferences) {
    private val current = MutableStateFlow(load())
    val state: StateFlow<BlockState> = current

    private fun load(): BlockState {
        val rules = runCatching {
            val array = JSONArray(prefs.getString(RULES, null) ?: "[]")
            (0 until minOf(array.length(), BLOCK_RULES_LIMIT)).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val kind = BlockKind.entries.firstOrNull { it.name == item.optString("kind") } ?: return@mapNotNull null
                // Re-check stored values so an edited or corrupted file cannot add a bad rule.
                checkBlockRule(kind, item.optString("value")).getOrNull()?.let { BlockRule(kind, it) }
            }.distinct()
        }.getOrDefault(emptyList())
        return BlockState(prefs.getBoolean(ENABLED, true), rules, BulletOptions(
            prefs.getBoolean("hideColor", false), prefs.getBoolean("hidePinned", false),
            prefs.getBoolean("merge", false), prefs.getInt("minimum", 0).coerceIn(0, 10)))
    }

    // A successful restore or undo replaces the persisted values outside this store.
    @Synchronized
    internal fun reloadAfterRestore() {
        current.value = load()
    }

    fun list(kind: BlockKind) = current.value.list(kind)

    /** Adds a rule. Returns null on success, or a message to show next to the input. */
    @Synchronized
    fun add(kind: BlockKind, input: String): String? {
        val value = checkBlockRule(kind, input).getOrElse { return it.message }
        val state = current.value
        val rule = BlockRule(kind, value)
        if (rule in state.rules) return "规则已存在"
        if (state.rules.size >= BLOCK_RULES_LIMIT) return "规则数量已达上限"
        save(state.copy(rules = state.rules + rule))
        return null
    }

    @Synchronized
    fun remove(rule: BlockRule) {
        val state = current.value
        if (rule in state.rules) save(state.copy(rules = state.rules - rule))
    }

    @Synchronized
    fun setEnabled(on: Boolean) {
        if (current.value.enabled != on) save(current.value.copy(enabled = on))
    }

    @Synchronized
    fun options(value: BulletOptions) {
        prefs.edit().putBoolean("hideColor", value.hideColor).putBoolean("hidePinned", value.hidePinned)
            .putBoolean("merge", value.merge).putInt("minimum", value.minimum).apply()
        current.value = current.value.copy(options = value)
    }

    private fun save(state: BlockState) {
        val array = JSONArray()
        state.rules.forEach { array.put(JSONObject().put("kind", it.kind.name).put("value", it.value)) }
        prefs.edit().putBoolean(ENABLED, state.enabled).putString(RULES, array.toString()).apply()
        current.value = state
    }

    private companion object {
        const val ENABLED = "enabled"
        const val RULES = "rules"
    }
}

private val blockStores = WeakHashMap<Context, DanmakuBlockStore>()

/** One store per application instance, shared by the settings page and every player overlay. */
internal val PiliApp.danmakuBlock: DanmakuBlockStore
    get() = synchronized(blockStores) {
        blockStores.getOrPut(this) { DanmakuBlockStore(getSharedPreferences("danmaku_block", Context.MODE_PRIVATE)) }
    }

@Composable
internal fun DanmakuBlockPage(back: () -> Unit) {
    val app = LocalApp.current
    val store = remember(app) { app.danmakuBlock }
    val state by store.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val kind = BlockKind.entries[tab]
    var input by rememberSaveable(tab) { mutableStateOf("") }
    var error by remember(tab) { mutableStateOf<String?>(null) }
    val submit: () -> Unit = {
        val message = store.add(kind, input)
        error = message
        if (message == null) input = ""
    }
    ContentWidth {
        Column(Modifier.fillMaxSize()) {
            val active = signedIn()
            var cloud by remember(active) { mutableStateOf(false) }
            var options by remember { mutableStateOf(false) }
            if (options) {
                val opt = state.options
                AlertDialog({ options = false }, title = { Text("弹幕过滤") }, text = {
                    Column {
                        FilterChip(opt.hideColor, { store.options(opt.copy(hideColor = !opt.hideColor)) }, { Text("屏蔽彩色") })
                        FilterChip(opt.hidePinned, { store.options(opt.copy(hidePinned = !opt.hidePinned)) }, { Text("屏蔽顶底") })
                        FilterChip(opt.merge, { store.options(opt.copy(merge = !opt.merge)) }, { Text("合并同段重复弹幕") })
                        Text("最低权重 ${opt.minimum}")
                        Slider(opt.minimum.toFloat(), { store.options(opt.copy(minimum = it.toInt())) },
                            valueRange = 0f..10f, steps = 9)
                    }
                }, confirmButton = { TextButton({ options = false }) { Text("完成") } })
            }
            Heading("弹幕屏蔽", back) {
                TextButton({ options = true }) { Text("过滤") }
                if (active != null) TextButton({ cloud = !cloud }) { Text(if (cloud) "本机规则" else "云端规则") }
            }
            if (cloud && active != null) {
                key(active) { CloudBlockPage(active) }
                return@Column
            }
            ListItem({ Text("启用屏蔽") }, supportingContent = { Text("规则仅保存在本机，作用于视频弹幕") },
                trailingContent = { Switch(state.enabled, store::setEnabled) })
            Choices(BlockKind.entries.map { "${it.label}(${state.count(it)})" }, tab) { tab = it }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                OutlinedTextField(input, { input = it.take(BLOCK_RULE_MAX + 2); error = null }, Modifier.weight(1f),
                    label = { Text("添加${kind.label}") }, singleLine = true, isError = error != null,
                    supportingText = { Text(error ?: kind.hint) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (input.isNotBlank()) submit() }))
                Button(submit, Modifier.padding(start = 8.dp, top = 8.dp), enabled = input.isNotBlank()) { Text("添加") }
            }
            val rules = state.list(kind)
            if (rules.isEmpty()) Text(kind.empty, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else LazyColumn(Modifier.weight(1f)) {
                items(rules, key = { it.kind.name + ":" + it.value }) { rule ->
                    ListItem({ Text(rule.label) }, trailingContent = {
                        IconButton({ store.remove(rule) }) { Icon(Icons.Default.Delete, "删除") }
                    })
                }
            }
        }
    }
}
