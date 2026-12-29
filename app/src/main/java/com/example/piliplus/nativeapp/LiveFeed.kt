package com.example.piliplus.nativeapp

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    var recentSuper by mutableStateOf<LiveSuper?>(null)
    private var superUntil = 0L
    private val removed = linkedSetOf<Long>()
    var bullets by mutableStateOf(emptyList<Bullet>())
    var showOverlay by mutableStateOf(true)
    var persistSuper = false
    var showSuper by mutableStateOf(true)
    var medalUpdate by mutableStateOf<RoomBadge?>(null)
    var reply by mutableStateOf<LiveMessage?>(null)
    var selected by mutableStateOf<LiveMessage?>(null)
    private var sequence = 0L
    private val sources = linkedMapOf<Long, LiveMessage>()
    fun select(bullet: Bullet) { selected = sources[bullet.id] }
    var refresh by mutableIntStateOf(0)

    fun update(events: List<LiveEvent>, rules: LiveDmRules, now: Long = System.currentTimeMillis() / 1000, historyOnly: Boolean = false) {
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
                if (showSuper && item.id !in removed && (persistSuper || item.end > now) && cards.none { it.id == item.id } &&
                    liveDanmakuAllowed(item.message, item.uid, rules, item.author)) {
                    cards.add(item)
                    if (!historyOnly && item.end > now) {
                        recentSuper = item
                        superUntil = minOf(now + 10, item.end)
                    }
                }
            }
            is LiveEvent.Remove -> {
                removed.addAll(event.ids)
                while (removed.size > 500) removed.remove(removed.first())
                cards.removeAll { it.id in event.ids }
            }
            is LiveEvent.Medal -> medalUpdate = event.badge
            is LiveEvent.Online -> online = event.count
            is LiveEvent.Title -> title = event.text
            is LiveEvent.Watched -> watched = event.text
            LiveEvent.Ended -> ended = true
            LiveEvent.Heartbeat -> Unit
        }
        paid = cards.filter { persistSuper || it.end > now }.takeLast(50)
        if (now >= superUntil || recentSuper !in paid) recentSuper = null
        if (batch.isNotEmpty()) {
            messages = (messages + batch).takeLast(50)
            val time = SystemClock.elapsedRealtime()
            bullets = (bullets.filter { it.ms >= time - DM_WINDOW } + batch.takeLast(40).map {
                sources[++sequence] = it
                Bullet(time, it.mode.takeIf { mode -> mode in 1..6 } ?: 1, it.color or 0xff000000.toInt(), it.text.take(120), id = sequence)
            }).takeLast(80)
            while (sources.size > 80) sources.remove(sources.keys.first())
        }
    }
}

@Composable
internal fun rememberLiveFeed(room: Long?, enabled: Boolean): LiveFeed {
    val app = LocalApp.current
    val active = liveViewer()
    val reader = purposeReader(Purpose.HISTORY)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val feed = remember(room, enabled, active, reader) {
        LiveFeed().apply {
            showOverlay = AppSettings.liveOverlay.read(app.prefs)
            val superMode = LivePrefs.superChat.read(app.prefs)
            persistSuper = superMode == 1
            showSuper = superMode != 2
        }
    }
    if (room == null || !enabled) return feed
    val rules by rememberUpdatedState(rememberLiveDmRules(room))
    SideEffect { feed.rules = rules }
    LaunchedEffect(feed, rules) {
        feed.messages = feed.messages.filter { liveDanmakuAllowed(it.text, it.uid, rules, it.author) }
        feed.paid = feed.paid.filter { liveDanmakuAllowed(it.message, it.uid, rules, it.author) }
        if (feed.recentSuper !in feed.paid) feed.recentSuper = null
        feed.bullets = emptyList()
        feed.reply = feed.reply?.takeIf { liveDanmakuAllowed(it.text, it.uid, rules, it.author) }
        feed.selected = feed.selected?.takeIf { liveDanmakuAllowed(it.text, it.uid, rules, it.author) }
    }
    if (feed.showSuper) LaunchedEffect(feed, lifecycle, feed.refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                try {
                    val cards = reader.read { currentSuperChats(room) }
                    feed.update(cards.map(LiveEvent::Super), rules, historyOnly = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The realtime stream remains usable without history.
                }
            }
            while (isActive) {
                delay(1000)
                if (feed.paid.isNotEmpty()) feed.update(emptyList(), rules)
            }
        }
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
            while (isActive) {
                if (feed.history == null || !feed.connected) {
                    try {
                        feed.history = reader.read { recentMessages(room) }
                        feed.failure = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        feed.failure = e.readable()
                        if (!e.liveTransportLoss()) break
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
                if (now - feed.bullets.last().ms > DM_WINDOW) feed.bullets = emptyList()
                delay(40)
            }
        }
        val app = LocalApp.current
        val values = rememberSettings(app.prefs)
        val block by app.danmakuBlock.state.collectAsState()
        val options = block.options.copy(minimum = 0, merge = block.options.merge || AppSettings.mergeDm.read(values))
        val shown = remember(options, feed.bullets) { options.applyTo(feed.bullets, null, null) }
        BulletLayer(shown, { now }, if (AppSettings.tapDm.read(values)) feed::select else null)
    }
}

@Composable
internal fun LiveMessages(feed: LiveFeed, room: Long, open: Open) {
    val all = (feed.history.orEmpty() + feed.messages).asReversed()
        .filter { liveDanmakuAllowed(it.text, it.uid, feed.rules, it.author) }
        .distinctBy { if (it.id.isBlank()) it else it.id }.take(50)
    var paused by remember(feed) { mutableStateOf<List<LiveMessage>?>(null) }
    val app = LocalApp.current
    val showMedal = AppSettings.liveMedal.read(rememberSettings(app.prefs))
    Text(if (feed.connected) "实时弹幕已连接" else "近期弹幕 · 每 15 秒刷新", style = MaterialTheme.typography.titleSmall)
    if (!feed.connected) Text(feed.status, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(feed.showOverlay, {
            feed.showOverlay = !feed.showOverlay
            app.prefs.edit().putBoolean(AppSettings.liveOverlay.key, feed.showOverlay).apply()
        }, { Text("屏幕弹幕") })
        FilterChip(feed.showSuper, {
            feed.showSuper = !feed.showSuper
            if (!feed.showSuper) {
                feed.paid = emptyList()
                feed.recentSuper = null
            }
            val mode = if (!feed.showSuper) 2 else if (feed.persistSuper) 1 else 0
            app.prefs.edit().putInt(LivePrefs.superChat.key, mode).apply()
        }, { Text("醒目留言") })
        TextButton({ paused = if (paused == null) all else null }) { Text(if (paused == null) "暂停滚动" else "继续滚动") }
        if (!feed.connected && feed.status != "正在连接实时弹幕" && !feed.status.contains("正在重连"))
            TextButton({ feed.refresh++ }) { Text("重连弹幕") }
    }
    if (feed.showSuper) feed.paid.asReversed().forEach { card ->
        Card(Modifier.fillMaxWidth().clickable { open("user:${card.uid}") }) {
            if (showMedal && card.badge != null) RoomBadgeLabel(card.badge)
            Text("${card.author}  ¥${card.price}", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            Text(card.message, Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
            SuperReport(room, card)
        }
    }
    val visible = paused?.filter { liveDanmakuAllowed(it.text, it.uid, feed.rules, it.author) } ?: all
    when {
        visible.isNotEmpty() -> visible.forEach { msg ->
            RichLiveMessage(msg, showMedal) { feed.selected = msg }
        }
        feed.failure != null && !feed.connected -> Failure(feed.failure!!) { feed.refresh++ }
        feed.history == null && !feed.connected -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Text("暂无弹幕")
    }
}

@Composable
internal fun LiveSelection(feed: LiveFeed, room: Long, open: Open, exitFull: () -> Unit) {
    feed.selected?.let { msg -> key(msg) {
        LiveActions(room, msg, open, { exitFull(); feed.reply = msg }) { feed.selected = null }
    } }
}

internal val liveReasons = mapOf(1 to "违法违规", 2 to "低俗色情", 3 to "垃圾广告",
    4 to "辱骂引战", 5 to "政治敏感", 6 to "青少年不良信息", 0 to "其他")

internal fun AccountApi.reportLiveMessage(session: Session, room: Long, msg: LiveMessage, reason: Int) {
    require(room > 0 && msg.uid > 0 && msg.ts > 0 && msg.sign.isNotBlank() && msg.id.isNotBlank())
    signed("/xlive/web-ucenter/v1/dMReport/Report", session, host = LIVE_CHAT_HOST, form = mapOf(
        "id" to 0, "roomid" to room, "tuid" to msg.uid, "msg" to msg.text, "reason" to liveReasons.getValue(reason),
        "ts" to msg.ts, "sign" to msg.sign, "reason_id" to reason, "token" to "", "dm_type" to msg.dmType,
        "id_str" to msg.id, "csrf_token" to session.csrf, "visit_id" to ""))
}

@Composable
private fun LiveActions(room: Long, msg: LiveMessage, open: Open, reply: () -> Unit, close: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    var block by remember { mutableStateOf(false) }
    var reason by remember { mutableIntStateOf(-1) }
    val report = active != null && liveViewer() === active && msg.ts > 0 && msg.sign.isNotBlank() && msg.id.isNotBlank()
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
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(msg.text)
            TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(msg.text)); close() }) { Text("复制弹幕") }
            if (msg.replyUid > 0) TextButton({ close(); open("user:${msg.replyUid}") }) { Text("查看被回复用户") }
            if (msg.uid > 0) {
                TextButton({ close(); open("user:${msg.uid}") }) { Text("用户主页") }
                if (active != null) {
                    if (msg.id.isNotBlank()) TextButton({ close(); reply() }) { Text("回复此弹幕") }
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
