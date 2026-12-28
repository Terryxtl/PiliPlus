package com.example.piliplus.nativeapp

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

internal class LiveFeed {
    var rules by mutableStateOf(LiveDmRules())
    var status by mutableStateOf("正在连接实时弹幕")
    var connected by mutableStateOf(false)
    var title by mutableStateOf("")
    var watched by mutableStateOf("")
    var online by mutableStateOf<Long?>(null)
    var ended by mutableStateOf(false)
    var history by mutableStateOf<List<LiveMessage>?>(null)
    var failure by mutableStateOf<String?>(null)
    var messages by mutableStateOf(emptyList<LiveMessage>())
    var paid by mutableStateOf(emptyList<LiveSuper>())
    private val removed = linkedSetOf<Long>()
    var bullets by mutableStateOf(emptyList<Bullet>())
    var showOverlay by mutableStateOf(true)
    var showSuper by mutableStateOf(true)
    var refresh by mutableIntStateOf(0)

    fun update(events: List<LiveEvent>, rules: LiveDmRules, now: Long = System.currentTimeMillis() / 1000) {
        val batch = ArrayList<LiveMessage>()
        val seen = messages.mapTo(HashSet()) { it.id }
        val cards = paid.toMutableList()
        for (event in events) when (event) {
            is LiveEvent.Auth -> connected = event.accepted
            is LiveEvent.Message -> {
                val chat = event.chat
                if (chat.id.isNotBlank() && !seen.add(chat.id)) continue
                if (liveDanmakuAllowed(chat.text, chat.uid, rules, chat.author)) batch.add(chat)
            }
            is LiveEvent.Super -> {
                val item = event.item
                if (item.id !in removed && item.end > now && cards.none { it.id == item.id } &&
                    liveDanmakuAllowed(item.message, item.uid, rules, item.author)) cards.add(item)
            }
            is LiveEvent.Remove -> {
                removed.addAll(event.ids)
                while (removed.size > 500) removed.remove(removed.first())
                cards.removeAll { it.id in event.ids }
            }
            is LiveEvent.Online -> online = event.count
            is LiveEvent.Title -> title = event.text
            is LiveEvent.Watched -> watched = event.text
            LiveEvent.Ended -> ended = true
            LiveEvent.Heartbeat -> Unit
        }
        paid = cards.filter { it.end > now }.takeLast(50)
        if (batch.isNotEmpty()) {
            messages = (messages + batch).takeLast(50)
            val time = SystemClock.elapsedRealtime()
            bullets = (bullets.filter { it.ms >= time - 6000 } + batch.takeLast(40).map {
                Bullet(time, it.mode.coerceIn(1, 5), it.color or 0xff000000.toInt(), it.text.take(120))
            }).takeLast(80)
        }
    }
}

@Composable
internal fun rememberLiveFeed(room: Long?, enabled: Boolean): LiveFeed {
    val app = LocalApp.current
    val active = signedIn()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val feed = remember(room, enabled, active) { LiveFeed() }
    if (room == null || !enabled) return feed
    val rules by rememberUpdatedState(rememberLiveDmRules(room))
    SideEffect { feed.rules = rules }
    LaunchedEffect(feed, rules) {
        feed.messages = feed.messages.filter { liveDanmakuAllowed(it.text, it.uid, rules, it.author) }
        feed.paid = feed.paid.filter { liveDanmakuAllowed(it.message, it.uid, rules, it.author) }
        feed.bullets = emptyList()
    }
    LaunchedEffect(feed, lifecycle, feed.refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            feed.connected = false
            feed.status = "正在连接实时弹幕"
            feed.failure = null
            launch(Dispatchers.IO) {
                val publish: suspend (List<LiveEvent>) -> Unit = { batch ->
                    withContext(Dispatchers.Main.immediate) { feed.update(batch, rules) }
                }
                val state: suspend (String) -> Unit = { text ->
                    withContext(Dispatchers.Main.immediate) {
                        feed.status = text
                        feed.connected = text == "实时弹幕已连接"
                    }
                }
                val ticket: suspend () -> LiveTicket = { app.roomTicket(room, active) }
                val factory = (app as? LiveSocketProvider)?.liveSockets
                if (factory == null) streamLive(room, ticket, status = state, receive = publish)
                else streamLive(room, ticket, factory, state, publish)
            }
            launch {
                try {
                    val cards = app.api.guest { currentSuperChats(room) }
                    feed.update(cards.map(LiveEvent::Super), rules)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A missing history response must not stop live delivery.
                }
                while (isActive) {
                    delay(1000)
                    if (feed.paid.isNotEmpty()) feed.update(emptyList(), rules)
                }
            }
            while (isActive) {
                if (feed.history == null || !feed.connected) {
                    try {
                        feed.history = app.api.guest { recentMessages(room) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        feed.failure = e.readable()
                        break
                    }
                }
                delay(15_000)
            }
        }
    }

    return feed
}

@Composable
internal fun LiveOverlay(feed: LiveFeed) {
    if (feed.showOverlay && feed.bullets.isNotEmpty()) {
        var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        LaunchedEffect(feed.bullets) {
            while (isActive && feed.bullets.isNotEmpty()) {
                now = SystemClock.elapsedRealtime()
                if (now - feed.bullets.last().ms > 6000) feed.bullets = emptyList()
                delay(40)
            }
        }
        BulletLayer(feed.bullets, { now })
    }
}

@Composable
internal fun LiveMessages(feed: LiveFeed, room: Long, open: Open) {
    val all = (feed.history.orEmpty() + feed.messages).asReversed()
        .filter { liveDanmakuAllowed(it.text, it.uid, feed.rules, it.author) }
        .distinctBy { if (it.id.isBlank()) it else it.id }.take(50)
    var paused by remember(feed) { mutableStateOf<List<LiveMessage>?>(null) }
    var selected by remember(feed) { mutableStateOf<LiveMessage?>(null) }
    Text(if (feed.connected) "实时弹幕已连接" else "近期弹幕 · 每 15 秒刷新", style = MaterialTheme.typography.titleSmall)
    if (!feed.connected) Text(feed.status, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(feed.showOverlay, { feed.showOverlay = !feed.showOverlay }, { Text("屏幕弹幕") })
        FilterChip(feed.showSuper, { feed.showSuper = !feed.showSuper }, { Text("醒目留言") })
        TextButton({ paused = if (paused == null) all else null }) { Text(if (paused == null) "暂停滚动" else "继续滚动") }
        if (!feed.connected && feed.status != "正在连接实时弹幕" && !feed.status.contains("正在重连"))
            TextButton({ feed.refresh++ }) { Text("重连弹幕") }
    }
    if (feed.showSuper) feed.paid.asReversed().forEach { card ->
        Card(Modifier.fillMaxWidth().clickable { open("user:${card.uid}") }) {
            Text("${card.author}  ¥${card.price}", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            Text(card.message, Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
        }
    }
    val visible = paused?.filter { liveDanmakuAllowed(it.text, it.uid, feed.rules, it.author) } ?: all
    when {
        visible.isNotEmpty() -> visible.forEach { msg ->
            val reply = msg.reply.takeIf { it.isNotBlank() }?.let { "回复 @$it " }.orEmpty()
            Text(listOf(msg.author, reply + msg.text).filter(String::isNotBlank).joinToString("  "),
                Modifier.fillMaxWidth().clickable { selected = msg }, style = MaterialTheme.typography.bodyMedium)
        }
        feed.failure != null && !feed.connected -> Failure(feed.failure!!) { feed.refresh++ }
        feed.history == null && !feed.connected -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Text("暂无弹幕")
    }
    selected?.let { msg -> LiveActions(room, msg, open) { selected = null } }
}

private val liveReasons = mapOf(1 to "违法违规", 2 to "低俗色情", 3 to "垃圾广告",
    4 to "辱骂引战", 5 to "政治敏感", 6 to "青少年不良信息", 0 to "其他")

internal fun AccountApi.reportLiveMessage(session: Session, room: Long, msg: LiveMessage, reason: Int) {
    require(room > 0 && msg.uid > 0 && msg.ts > 0 && msg.sign.isNotBlank() && msg.id.isNotBlank())
    signed("/xlive/web-ucenter/v1/dMReport/Report", session, host = LIVE_CHAT_HOST, form = mapOf(
        "id" to 0, "roomid" to room, "tuid" to msg.uid, "msg" to msg.text, "reason" to liveReasons.getValue(reason),
        "ts" to msg.ts, "sign" to msg.sign, "reason_id" to reason, "token" to "", "dm_type" to msg.dmType,
        "id_str" to msg.id, "csrf_token" to session.csrf, "visit_id" to ""))
}

@Composable
private fun LiveActions(room: Long, msg: LiveMessage, open: Open, close: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    var block by remember { mutableStateOf(false) }
    var reason by remember { mutableIntStateOf(-1) }
    val report = msg.ts > 0 && msg.sign.isNotBlank() && msg.id.isNotBlank()
    if (active != null && block) {
        ConfirmWrite("屏蔽直播用户？", msg.author, "确认屏蔽", { block = false }, {
            app.accounts.scoped(active) { shieldLiveUser(it, msg.uid, room, true) }
        }) {
            val mid = active.profile.mid
            val rules = app.liveDmRules.rules(mid)
            app.liveDmRules.save(mid, rules.copy(uids = rules.uids + msg.uid))
            close()
        }
    } else if (active != null && reason >= 0) {
        ConfirmWrite("举报直播弹幕？", "${liveReasons[reason]} · ${msg.text}", "确认举报", { reason = -1 }, {
            app.accounts.scoped(active) { reportLiveMessage(it, room, msg, reason) }
        }) { app.note("举报已提交"); close() }
    } else AlertDialog(close, title = { Text(msg.author) }, text = {
        Column {
            Text(msg.text)
            if (msg.uid > 0) {
                TextButton({ close(); open("user:${msg.uid}") }) { Text("用户主页") }
                if (active != null) {
                    TextButton({ block = true }) { Text("屏蔽此用户") }
                    if (report) {
                        Text("举报原因")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            liveReasons.forEach { (id, label) -> TextButton({ reason = id }) { Text(label) } }
                        }
                    }
                } else Text("登录后可屏蔽和举报")
            }
        }
    }, confirmButton = { TextButton(close) { Text("关闭") } })
}
