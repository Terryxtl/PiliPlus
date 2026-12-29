package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections
import kotlin.math.roundToInt

// 直播发言（live_room/send_danmaku）、直播表情（live_emote）与直播弹幕屏蔽（live_dm_block）.
// Every send and every rule change goes through ConfirmWrite; nothing is written on load.

private class LivePending(val message: String, val label: String, val sticker: Boolean, val reply: LiveMessage? = null)

/**
 * Input, 表情 and 发送 for one live room. [roomId] must be the real room id (not a short id).
 * Signed out it shows a login hint. [onSent] runs after the server accepted a message.
 */
@Composable
internal fun LiveSendBar(roomId: Long, open: Open, modifier: Modifier = Modifier, feed: LiveFeed? = null, onSent: () -> Unit = {}) {
    val active = signedIn()
    Column(modifier.fillMaxWidth()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        if (active == null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("请先登录", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ open("login") }) { Text("扫码登录") }
            }
            return@Column
        }
        key(active, roomId) { SendBarContent(active, roomId, open, feed, onSent) }
    }
}

@Composable
private fun SendBarContent(active: Active, roomId: Long, open: Open, feed: LiveFeed?, onSent: () -> Unit) {
    val app = LocalApp.current
    var text by rememberSaveable { mutableStateOf("") }
    var emotes by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf<LivePending?>(null) }
    if (emotes) LiveEmotePanel(active, roomId, insert = { text = (text + it).take(LIVE_DANMAKU_MAX) },
        sticker = { pending = LivePending(it.unique, it.label.ifBlank { "表情" }, true) },
        modifier = Modifier.fillMaxWidth().height(220.dp))
    feed?.reply?.let { target ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("回复 @${target.author}", Modifier.weight(1f).padding(start = 12.dp), maxLines = 1)
            TextButton({ feed.reply = null }) { Text("取消回复") }
        }
    }
    OutlinedTextField(text, { text = it.take(LIVE_DANMAKU_MAX) },
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 6.dp),
        placeholder = { Text("输入弹幕内容") }, maxLines = 2)
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ emotes = !emotes }) { Text(if (emotes) "收起表情" else "表情") }
        TextButton({ open("liveDmBlock:$roomId") }) { Text("屏蔽") }
        Spacer(Modifier.weight(1f))
        FilledTonalButton({
            val message = text.trim()
            if (message.isNotEmpty()) {
                val target = feed?.reply
                pending = LivePending(message, if (target == null) message else "回复 @${target.author} · $message", false, target)
            }
        }, Modifier.padding(end = 6.dp), enabled = text.isNotBlank()) { Text("发送") }
    }
    pending?.let { send ->
        ConfirmWrite(if (send.sticker) "发送表情？" else "发送弹幕？", send.label, "确认发送", { pending = null }, {
            app.accounts.scoped(active) {
                sendLiveMessage(it, roomId, send.message, active.profile.webKey, send.sticker,
                    send.reply?.uid ?: 0, send.reply?.id.orEmpty())
            }
        }) {
            pending = null
            // A failed send keeps the typed text so it can be sent again.
            if (!send.sticker) {
                if (feed?.reply === send.reply) feed?.reply = null
                if (text.trim() == send.message) text = ""
                emotes = false
            }
            app.note("发送成功")
            onSent()
        }
    }
}

/**
 * Emote packages of the room (upstream LiveEmotePanel). Package type 3 inserts its emoji text through
 * [insert]; other packages are stickers handed to [sticker], which the caller confirms before sending.
 */
@Composable
internal fun LiveEmotePanel(
    active: Active, roomId: Long, insert: (String) -> Unit, sticker: (LiveEmote) -> Unit,
    modifier: Modifier = Modifier
) {
    val app = LocalApp.current
    Box(modifier) {
        Load(active to roomId, { app.accounts.scoped(active) { liveEmotes(it, roomId) } }) { packs ->
            if (packs.isEmpty()) Text("没有数据", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                val pack = packs[tab.coerceIn(packs.indices)]
                Column(Modifier.fillMaxSize()) {
                    LazyVerticalGrid(GridCells.Adaptive(if (pack.inline) 44.dp else 64.dp),
                        Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
                        gridItems(pack.emotes, key = { it.name + "|" + it.unique }) { emote ->
                            AsyncImage(emote.url, emote.label.ifBlank { "表情" },
                                Modifier.padding(2.dp).aspectRatio(1f).clip(RoundedCornerShape(6.dp))
                                    .clickable { if (pack.inline) insert(emote.name) else sticker(emote) }
                                    .padding(4.dp), contentScale = ContentScale.Fit)
                        }
                    }
                    Choices(packs.map { it.name }, tab.coerceIn(packs.indices)) { tab = it }
                }
            }
        }
    }
}

/**
 * The signed-in account's live keyword and user rules for filtering a room's messages with
 * [liveDanmakuAllowed]. Starts from the copy kept on this device and refreshes it once from the
 * account (a read only). Signed out it returns no rules.
 */
@Composable
internal fun rememberLiveDmRules(roomId: Long): LiveDmRules {
    val app = LocalApp.current
    val active = liveViewer()
    val store = remember(app) { app.liveDmRules }
    val all by store.state.collectAsState()
    LaunchedEffect(active, roomId) {
        if (active == null || roomId <= 0) return@LaunchedEffect
        store.rules(active.profile.mid)
        withContext(Dispatchers.IO) {
            runCatching { app.accounts.scopedFor(active, Purpose.HISTORY) { liveShieldInfo(it, roomId, active.profile.webKey) } }
        }.onSuccess { store.save(active.profile.mid, it.rules()) }
    }
    val mid = active?.profile?.mid ?: return LiveDmRules()
    return all[mid] ?: LiveDmRules()
}

internal fun liveDmBlockRoom(screen: String): Long? =
    screen.substringAfter("liveDmBlock:", "").toLongOrNull()?.takeIf { it > 0 }

// ---- 直播弹幕屏蔽 ----

private sealed interface ShieldChange {
    class Silent(val changes: List<Pair<LiveSilent, Int>>, val title: String, val text: String) : ShieldChange
    class AddKeyword(val keyword: String) : ShieldChange
    class RemoveKeyword(val keyword: String) : ShieldChange
    class AddUser(val uid: Long) : ShieldChange
    class RemoveUser(val user: LiveShieldUser) : ShieldChange
}

/** What a confirmed change achieved, filled on the IO thread and applied on the UI thread. */
private class ShieldOutcome {
    val silent: MutableList<Pair<LiveSilent, Int>> = Collections.synchronizedList(mutableListOf())
    @Volatile var user: LiveShieldUser? = null
}

/** Route `liveDmBlock:<roomId>`: the account's live danmaku block rules (upstream LiveDmBlockPage). */
@Composable
internal fun LiveDmBlockPage(screen: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val roomId = liveDmBlockRoom(screen)
    Column(Modifier.fillMaxSize()) {
        Heading("弹幕屏蔽", back)
        when {
            active == null -> {
                Text("请先登录", Modifier.padding(16.dp))
                TextButton({ open("login") }, Modifier.padding(horizontal = 8.dp)) { Text("扫码登录") }
            }
            liveViewer() !== active -> Text("记录观看与主账号不一致或处于无痕模式，无法在此修改主账号屏蔽规则。", Modifier.padding(16.dp))
            roomId == null -> Text("直播间无效", Modifier.padding(16.dp))
            else -> Box(Modifier.weight(1f).fillMaxWidth()) {
                key(active, roomId) {
                    Load(active to roomId, { app.accounts.scopedFor(active, Purpose.HISTORY) { liveShieldInfo(it, roomId, active.profile.webKey) } }) { info ->
                        key(info) { LiveDmBlockContent(active, roomId, info) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveDmBlockContent(active: Active, roomId: Long, loaded: LiveShieldInfo) {
    val app = LocalApp.current
    val layout = rememberWindowLayout()
    var info by remember { mutableStateOf(loaded) }
    var level by remember { mutableFloatStateOf(loaded.level.toFloat()) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var input by rememberSaveable(tab) { mutableStateOf("") }
    var error by remember(tab) { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<ShieldChange?>(null) }
    LaunchedEffect(info) { app.liveDmRules.save(active.profile.mid, info.rules()) }

    val silent: (List<Pair<LiveSilent, Int>>, String, String) -> Unit = { changes, title, text ->
        val needed = changes.filter { (type, value) -> info.value(type) != value }
        if (needed.isNotEmpty()) pending = ShieldChange.Silent(needed, title, text)
    }
    val submit: () -> Unit = {
        if (tab == 0) {
            val keyword = checkLiveKeyword(input)
            error = when {
                keyword == null -> "请输入 1 到 $LIVE_KEYWORD_MAX 个字的关键词"
                keyword in info.keywords -> "规则已存在"
                else -> null
            }
            if (keyword != null && error == null) pending = ShieldChange.AddKeyword(keyword)
        } else {
            val uid = input.trim().toLongOrNull()?.takeIf { it > 0 }
            error = when {
                uid == null -> "请输入数字 UID"
                info.users.any { it.uid == uid } -> "规则已存在"
                else -> null
            }
            if (uid != null && error == null) pending = ShieldChange.AddUser(uid)
        }
    }

    val global: @Composable () -> Unit = {
        Text("全局屏蔽", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("屏蔽${if (info.enabled) "已" else "未"}开启", Modifier.weight(1f))
            Switch(info.enabled, { on ->
                if (on) silent(listOf(LiveSilent.RANK to 1, LiveSilent.VERIFY to 1), "开启弹幕屏蔽？",
                    "将屏蔽非正式会员和未绑定手机用户的弹幕")
                else silent(LiveSilent.entries.map { it to 0 }, "关闭弹幕屏蔽？",
                    "将清除用户等级、非正式会员和未绑定手机用户的屏蔽")
            })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("用户等级")
            Slider(level, { level = it.roundToInt().coerceIn(0, LIVE_LEVEL_MAX).toFloat() },
                Modifier.weight(1f).padding(horizontal = 8.dp), valueRange = 0f..LIVE_LEVEL_MAX.toFloat(),
                onValueChangeFinished = {
                    val value = level.roundToInt()
                    if (value != info.level) pending = ShieldChange.Silent(listOf(LiveSilent.LEVEL to value),
                        "修改用户等级屏蔽？", if (value == 0) "不再按用户等级屏蔽" else "将屏蔽用户等级 $value 以下的弹幕")
                })
            Text("${level.roundToInt()} 以下")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(info.rank == 1, {
                val on = info.rank != 1
                silent(listOf(LiveSilent.RANK to if (on) 1 else 0), if (on) "屏蔽非正式会员？" else "取消屏蔽非正式会员？",
                    "非正式会员的弹幕${if (on) "将被屏蔽" else "将正常显示"}")
            }, { Text("非正式会员") })
            FilterChip(info.verify == 1, {
                val on = info.verify != 1
                silent(listOf(LiveSilent.VERIFY to if (on) 1 else 0), if (on) "屏蔽未绑定手机用户？" else "取消屏蔽未绑定手机用户？",
                    "未绑定手机用户的弹幕${if (on) "将被屏蔽" else "将正常显示"}")
            }, { Text("未绑定手机用户") })
        }
        Text("规则保存在账号中，本机直播间按关键词和用户规则隐藏近期弹幕", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val rulesHeader: @Composable () -> Unit = {
        val message = error
        Text("关键词屏蔽", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
        Choices(listOf("关键词(${info.keywords.size})", "用户(${info.users.size})"), tab) { tab = it }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
            OutlinedTextField(input, {
                input = if (tab == 0) it.take(LIVE_KEYWORD_MAX) else it.filter(Char::isDigit).take(19)
                error = null
            }, Modifier.weight(1f), singleLine = true, isError = error != null,
                label = { Text(if (tab == 0) "添加关键词" else "添加用户 UID") },
                supportingText = if (message != null) { { Text(message) } } else null,
                keyboardOptions = if (tab == 0) KeyboardOptions.Default else KeyboardOptions(keyboardType = KeyboardType.Number))
            Button(submit, Modifier.padding(start = 8.dp, top = 8.dp), enabled = input.isNotBlank()) { Text("添加") }
        }
    }
    val rules: LazyListScope.() -> Unit = {
        val empty = if (tab == 0) info.keywords.isEmpty() else info.users.isEmpty()
        if (empty) item { Text(if (tab == 0) "暂无关键词规则" else "暂无用户规则", Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (tab == 0) items(info.keywords, key = { "k:$it" }) { keyword ->
            ListItem({ Text(keyword) }, trailingContent = {
                IconButton({ pending = ShieldChange.RemoveKeyword(keyword) }) { Icon(Icons.Default.Delete, "删除 $keyword") }
            })
        } else items(info.users, key = { "u:${it.uid}" }) { user ->
            ListItem({ Text(user.label) }, supportingContent = { Text("UID ${user.uid}") }, trailingContent = {
                IconButton({ pending = ShieldChange.RemoveUser(user) }) { Icon(Icons.Default.Delete, "删除 ${user.label}") }
            })
        }
    }

    if (layout.twoPane) TwoPane(layout, primaryWeight = .45f, primary = { pane ->
        Column(pane.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) { global() }
    }, secondary = { pane ->
        Column(pane) {
            rulesHeader()
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) { rules() }
        }
    })
    else ContentWidth {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { global() }
            }
            item { Column { rulesHeader() } }
            rules()
        }
    }

    pending?.let { change ->
        val outcome = remember(change) { ShieldOutcome() }
        val applySilent = {
            outcome.silent.toList().forEach { (type, value) -> info = info.with(type, value) }
            outcome.silent.clear()
            level = info.level.toFloat()
        }
        val (title, text, ok) = when (change) {
            is ShieldChange.Silent -> Triple(change.title, change.text, "确认")
            is ShieldChange.AddKeyword -> Triple("添加关键词屏蔽？", change.keyword, "确认添加")
            is ShieldChange.RemoveKeyword -> Triple("确定删除该规则？", change.keyword, "确认删除")
            is ShieldChange.AddUser -> Triple("添加用户屏蔽？", "UID ${change.uid}", "确认添加")
            is ShieldChange.RemoveUser -> Triple("确定删除该规则？", "${change.user.label}（UID ${change.user.uid}）", "确认删除")
        }
        ConfirmWrite(title, text, ok, {
            // Cancelled, or closed after a failure: keep what did succeed and reset the slider.
            applySilent()
            pending = null
        }, {
            app.accounts.scoped<Unit>(active) { session ->
                when (change) {
                    is ShieldChange.Silent -> change.changes.forEach { (type, value) ->
                        setLiveSilent(session, type, value)
                        outcome.silent += type to value
                    }
                    is ShieldChange.AddKeyword -> addLiveShieldKeyword(session, change.keyword)
                    is ShieldChange.RemoveKeyword -> removeLiveShieldKeyword(session, change.keyword)
                    is ShieldChange.AddUser -> { outcome.user = shieldLiveUser(session, change.uid, roomId, true) }
                    is ShieldChange.RemoveUser -> { shieldLiveUser(session, change.user.uid, roomId, false) }
                }
                Unit
            }
        }) {
            when (change) {
                is ShieldChange.Silent -> applySilent()
                is ShieldChange.AddKeyword -> { info = info.copy(keywords = listOf(change.keyword) + info.keywords); input = "" }
                is ShieldChange.RemoveKeyword -> info = info.copy(keywords = info.keywords - change.keyword)
                is ShieldChange.AddUser -> {
                    val user = outcome.user ?: LiveShieldUser(change.uid, "")
                    info = info.copy(users = listOf(user) + info.users.filter { it.uid != user.uid })
                    input = ""
                }
                is ShieldChange.RemoveUser -> info = info.copy(users = info.users.filter { it.uid != change.user.uid })
            }
            pending = null
        }
    }
}
