package com.example.piliplus.nativeapp

import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How often an open message centre reads the unread counts again (upstream "推送": in-app only). */
internal const val UNREAD_POLL_MS = 60_000L

// Owned by one Active instance. Returning to Home does not poll the server again immediately.
internal class Unread {
    private val lock = Mutex()
    private var updated: Long? = null
    var counts by mutableStateOf<Map<Inbox, Int>>(emptyMap())
        private set
    var failed by mutableStateOf(false)
        private set

    // Serialize with the poll so an older unread response cannot undo a successful ack.
    suspend fun acknowledge(box: Inbox, amount: Int, write: suspend () -> Unit) = lock.withLock {
        withContext(Dispatchers.IO) { write() }
        val before = counts[box] ?: 0
        counts = counts + (box to (before - amount.coerceAtLeast(0)).coerceAtLeast(0))
    }

    suspend fun refresh(accounts: Accounts, owner: Active, force: Boolean = false) = lock.withLock {
        val last = updated
        if (!force && last != null && SystemClock.elapsedRealtime() - last < 60_000) return@withLock
        val fresh = mutableMapOf<Inbox, Int>()
        for (privateMail in listOf(false, true)) {
            try {
                fresh += withContext(Dispatchers.IO) { accounts.unread(owner, privateMail) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Expired) {
                return@withLock
            } catch (_: Exception) {
                // One counter may be unavailable while the other categories still work.
            }
        }
        failed = fresh.size != Inbox.entries.size
        counts = counts + fresh
        updated = SystemClock.elapsedRealtime()
    }
}

@Composable
internal fun MailButton(open: Open) {
    val accounts = LocalApp.current.accounts
    val owner = signedIn()
    LaunchedEffect(owner) { owner?.unread?.refresh(accounts, owner) }
    val count = owner?.unread?.counts?.values?.sumOf { it.toLong() } ?: 0L
    IconButton({ open("messages") }) {
        BadgedBox(badge = { if (count > 0) Badge { Text(if (count > 99) "99+" else "$count") } }) {
            Icon(Icons.Default.Email, "消息中心")
        }
    }
}

@Composable
internal fun Messages(open: Open, back: () -> Unit) {
    val owner = signedIn()
    if (owner == null) {
        Column {
            Heading("消息中心", back)
            Text("登录后查看账号消息", Modifier.padding(16.dp))
            TextButton({ open("profile") }) { Text("前往个人中心") }
        }
        return
    }
    val window = requireNotNull(LocalActivity.current).window
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val added = window.attributes.flags and secure == 0
        window.addFlags(secure)
        onDispose { if (added) window.clearFlags(secure) }
    }
    key(owner) { InboxPage(owner, open, back) }
}

@Composable
private fun InboxPage(owner: Active, open: Open, back: () -> Unit) {
    val accounts = LocalApp.current.accounts
    val layout = rememberWindowLayout()
    val scope = rememberCoroutineScope()
    var selectedBox by remember { mutableStateOf(Inbox.REPLIES) }
    val counts = owner.unread
    LaunchedEffect(Unit) { counts.refresh(accounts, owner) }
    // While the message centre is on screen the counts are read again every minute; a new private
    // message also reloads the conversation list. No background service: nothing runs once it is closed.
    var newPrivate by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(UNREAD_POLL_MS)
                val before = counts.counts[Inbox.PRIVATE] ?: 0
                counts.refresh(accounts, owner)
                if ((counts.counts[Inbox.PRIVATE] ?: 0) > before) newPrivate++
            }
        }
    }
    val viewed = remember { mutableStateMapOf<Pair<Inbox, Long>, Notice>() }
    val box = selectedBox
    val choose: (Inbox) -> Unit = { selectedBox = it }
    if (box == Inbox.PRIVATE) {
        key(box) {
            PrivateInbox(owner, open, back, { scope.launch { counts.refresh(accounts, owner, force = true) } },
                newPrivate) { InboxTabs(owner, box, choose) }
        }
        return
    }
    key(box) {
        // Held above the layout branch so a rotation or resize keeps the open item.
        val list = remember { MailList() }
        var detail by remember { mutableStateOf<Notice?>(null) }
        val selected = detail
        val opened = if (selected == null) null else remember(selected) { MailList() }
        val split = layout.twoPane
        // Side by side, the list stays visible, so back leaves the message centre directly.
        val leave: () -> Unit = { if (selected != null && !split) detail = null else back() }
        BackHandler(selected != null && !split, leave)
        val pick: (Notice) -> Unit = { detail = it }
        // A deleted notice also closes its detail.
        val removed: (Long) -> Unit = { id -> if (detail?.id == id) detail = null }
        if (!split) MailPane(owner, box, selected, opened ?: list, viewed, leave, choose, pick, open = open,
            removed = removed)
        else TwoPane(layout, primaryWeight = .42f, primary = { pane ->
            MailPane(owner, box, null, list, viewed, back, choose, pick, pane, current = selected, open = open,
                removed = removed)
        }, secondary = { pane ->
            if (selected == null || opened == null) Box(pane, contentAlignment = Alignment.Center) {
                Text("选择一项查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else MailPane(owner, box, selected, opened, viewed, null, choose, null, pane, open = open)
        })
    }
}

/** The category chips and the account line under the message centre's heading. */
@Composable
private fun InboxTabs(owner: Active, box: Inbox, choose: (Inbox) -> Unit) {
    val counts = owner.unread
    val hideLikes = AppSettings.hideLikes.read(LocalAppearance.current)
    val categories = Inbox.entries.filterNot { hideLikes && it == Inbox.LIKES }
    Choices(categories.map { category ->
        val number = counts.counts[category] ?: 0
        category.title + if (number > 0) " · $number" else ""
    }, categories.indexOf(box)) { choose(categories[it]) }
    Text("UID ${owner.profile.mid} · 未读数以服务端为准，每分钟刷新",
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
    if (counts.failed) Text("部分未读数获取失败，可刷新重试", Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

/** Writes on one notice, each confirmed first (upstream delMsgfeed and msgSetNotice). */
internal enum class FeedAction { DELETE, MUTE, UNMUTE }

private fun FeedAction.question(box: Inbox): Pair<String, String> = when (this) {
    FeedAction.DELETE -> if (box == Inbox.LIKES) "删除" to "该条通知删除后，当有新点赞时会重新出现在列表，是否继续？"
        else "确定删除该通知?" to "删除后该通知不再显示在列表中"
    FeedAction.MUTE -> "不再通知" to "这条内容的点赞将不再通知，但仍可在列表内查看，是否继续？"
    FeedAction.UNMUTE -> "接收通知" to "这条内容的新点赞将重新通知，是否继续？"
}

/**
 * One message list: the inbox of [box] when [selected] is null, otherwise the detail of [selected].
 * [leave] is the heading's back action; detail panes beside the list have none.
 */
@Composable
private fun MailPane(
    owner: Active, box: Inbox, selected: Notice?, page: MailList, viewed: MutableMap<Pair<Inbox, Long>, Notice>,
    leave: (() -> Unit)?, choose: (Inbox) -> Unit, pick: ((Notice) -> Unit)?,
    modifier: Modifier = Modifier, current: Notice? = null, open: Open? = null, removed: (Long) -> Unit = {},
) {
    val accounts = LocalApp.current.accounts
    val counts = owner.unread
    val remote = selected == null || box == Inbox.LIKES
    val scope = key(page) { rememberCoroutineScope() }
    var asking by remember { mutableStateOf<Pair<Notice, FeedAction>?>(null) }
    fun fetch(reset: Boolean) {
        if (page.busy) return
        page.busy = true
        page.error = null
        page.reset = reset
        val cursor = if (reset) null else page.next
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { accounts.messages(owner, box, selected?.id, cursor) }
                page.accept(result, reset)
                if (reset && box == Inbox.SYSTEM && selected == null) {
                    page.ackError = null
                    val newest = result.newest
                    if (newest != null) try {
                        counts.acknowledge(Inbox.SYSTEM, Int.MAX_VALUE) {
                            accounts.inboxRequest(owner) { ackSystem(it, newest) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        page.ackError = "标记已读失败，刷新重试 · " + e.readable()
                    }
                }
                if (selected != null) viewed[box to selected.id] = selected
                if (reset && page.scroll.canScrollBackward) page.scroll.requestScrollToItem(0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                page.error = e.readable()
            } finally {
                page.busy = false
            }
        }
    }
    // Also keyed on busy: a fetch cancelled by leaving its pane clears busy late, then loads again.
    LaunchedEffect(page, page.busy) {
        if (remote && !page.loaded && page.error == null && !page.busy) fetch(true)
    }
    Column(modifier) {
        Heading(when {
            selected == null -> "消息中心"
            box == Inbox.LIKES -> "点赞详情"
            else -> box.title
        }, leave) {
            if (remote) TextButton({
                if (!page.busy) {
                    fetch(true)
                    if (selected == null && box != Inbox.SYSTEM) scope.launch { counts.refresh(accounts, owner, force = true) }
                }
            }, enabled = !page.busy) { Text("刷新") }
            if (open != null && selected == null) WhisperSettingsButton(open)
        }
        if (selected == null) InboxTabs(owner, box, choose)
        page.ackError?.let {
            Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        }
        LazyColumn(state = page.scroll) {
            if (selected != null) item {
                MessageRow(selected, false, false, null, open = open, system = box == Inbox.SYSTEM)
                val route = feedRoute(selected.link)
                if (route != null && open != null) TextButton({ open(route) }, Modifier.padding(horizontal = 8.dp)) {
                    Text("查看原文")
                }
                HorizontalDivider()
            }
            val reply = selected?.reply
            if (box == Inbox.REPLIES && reply != null && open != null) item(key = "locate") { ReplyLocate(reply, open) }
            if (remote) {
                items(page.rows, key = { it.id }) { row ->
                    val seen = viewed[box to row.id]
                    val read = seen != null && seen.time == row.time && seen.body == row.body
                    val click = when {
                        // 点赞详情: a liker opens their space (upstream like_detail).
                        selected != null -> if (row.user > 0 && open != null) ({ open("user:${row.user}") }) else null
                        pick == null || page.busy -> null
                        else -> ({
                            if (box != Inbox.LIKES) viewed[box to row.id] = row
                            pick(row)
                        })
                    }
                    val actions = if (selected != null || page.busy || (box != Inbox.SYSTEM && box.feedTp() == null)) emptyList()
                        else listOfNotNull(FeedAction.DELETE, when (row.muted) {
                            true -> FeedAction.UNMUTE
                            false -> FeedAction.MUTE
                            null -> null
                        })
                    MessageRow(row, selected == null, read, click, current = current?.id == row.id,
                        open = if (selected == null) open else null, system = box == Inbox.SYSTEM, actions = actions) { asking = row to it }
                    HorizontalDivider()
                }
                item {
                    val error = page.error
                    when {
                        page.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != null -> Failure(error) { fetch(page.reset) }
                        page.next != null -> TextButton({ fetch(false) }, Modifier.fillMaxWidth()) { Text("加载更多") }
                        page.loaded && page.rows.isEmpty() -> Text("暂无消息", Modifier.padding(20.dp))
                        page.loaded -> Text("已显示全部", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    val request = asking
    if (request != null) {
        val (row, action) = request
        val (title, text) = action.question(box)
        ConfirmWrite(title, text, "确定", { asking = null }, {
            accounts.scoped(owner) {
                when (action) {
                    FeedAction.DELETE -> if (box == Inbox.SYSTEM) deleteSystem(it, row.id) else deleteFeedNotice(it, box, row.id)
                    FeedAction.MUTE -> setLikeNotice(it, row.id, true)
                    FeedAction.UNMUTE -> setLikeNotice(it, row.id, false)
                }
            }
        }, {
            page.rows = when (action) {
                FeedAction.DELETE -> page.rows.filterNot { it.id == row.id }
                FeedAction.MUTE -> page.rows.map { if (it.id == row.id) it.withMuted(true) else it }
                FeedAction.UNMUTE -> page.rows.map { if (it.id == row.id) it.withMuted(false) else it }
            }
            if (action == FeedAction.DELETE) removed(row.id)
            asking = null
        })
    }
}

internal class MailList {
    var ackError by mutableStateOf<String?>(null)
    val scroll = LazyListState()
    var rows by mutableStateOf(emptyList<Notice>())
    var next by mutableStateOf<MailCursor?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    var reset = true
    private val cursors = mutableSetOf<MailCursor>()

    fun accept(page: MailPage, reset: Boolean) {
        val old = if (reset) emptyList() else rows
        if (reset) cursors.clear()
        rows = (old + page.rows).distinctBy { it.id }
        next = page.next?.takeIf { rows.size > old.size && cursors.add(it) }
        loaded = true
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(
    row: Notice, preview: Boolean, read: Boolean, click: (() -> Unit)?, current: Boolean = false,
    open: Open? = null, system: Boolean = false, actions: List<FeedAction> = emptyList(), act: (FeedAction) -> Unit = {},
) {
    val modifier = when {
        click == null -> Modifier
        system && FeedAction.DELETE in actions -> Modifier.combinedClickable(onClick = click,
            onLongClickLabel = "删除通知", onLongClick = { act(FeedAction.DELETE) })
        else -> Modifier.clickable(onClick = click)
    }
    val shade = if (current) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier
    Row(modifier.fillMaxWidth().then(shade).padding(start = 16.dp, top = 16.dp, bottom = 16.dp,
        end = if (actions.isEmpty()) 16.dp else 0.dp)) {
        if (row.face.isNotEmpty() || row.user > 0) {
            val avatar = Modifier.padding(end = 12.dp).size(40.dp).clip(CircleShape)
            // Upstream: the avatar opens the sender's space.
            val target = if (open != null && row.user > 0) avatar.clickable(onClickLabel = "查看空间") {
                open("user:${row.user}")
            }.semantics { contentDescription = "查看空间" } else avatar
            if (row.face.isNotEmpty()) AsyncImage(row.face, null, target.background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Crop)
            else Box(target.background(MaterialTheme.colorScheme.surfaceVariant))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (system && open != null) SystemNoticeBody(row.body, open)
            else Text(row.body, maxLines = if (preview) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            val status = listOfNotNull(row.time.takeIf { it.isNotBlank() },
                if (row.unread > 0) "未读 ${row.unread}" else null, if (read) "本次已查看" else null,
                if (row.muted == true) "不再通知" else null)
            if (status.isNotEmpty()) Text(status.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
        if (actions.isNotEmpty()) Box {
            var menu by remember { mutableStateOf(false) }
            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "通知操作") }
            DropdownMenu(menu, { menu = false }) {
                actions.forEach { action ->
                    DropdownMenuItem({ Text(when (action) {
                        FeedAction.DELETE -> "删除"
                        FeedAction.MUTE -> "不再通知"
                        FeedAction.UNMUTE -> "接收通知"
                    }) }, { menu = false; act(action) })
                }
            }
        }
    }
}

// ---- reply_me: 评论定位和回复 ----

/**
 * Where a 回复我的 comment sits (upstream opens its 楼中楼 at the anchor): the thread read as a guest, the
 * reply highlighted, and 回复 through the shared [ReplySheet], which confirms before sending.
 */
@Composable
private fun ReplyLocate(reply: FeedReply, open: Open) {
    val api = LocalApp.current.api
    val scope = rememberCoroutineScope()
    var head by remember(reply) { mutableStateOf<Reply?>(null) }
    var rows by remember(reply) { mutableStateOf(emptyList<Reply>()) }
    var next by remember(reply) { mutableStateOf<Int?>(1) }
    var busy by remember(reply) { mutableStateOf(false) }
    var error by remember(reply) { mutableStateOf<String?>(null) }
    var replying by remember(reply) { mutableStateOf(false) }
    fun load() {
        val number = next ?: return
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val thread = api.guest { replyThread(reply.oid, reply.type, reply.thread, number) }
                if (head == null) head = thread.root
                rows = (rows + thread.replies).distinctBy { it.id }
                next = thread.next?.takeIf { it > number }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(reply) { load() }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("评论定位", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (reply.canReply) FilledTonalButton({ replying = true }) { Text("回复") }
        }
        val shown = listOfNotNull(head) + rows.filter { it.id != head?.id }
        shown.forEach { LocatedReply(it, it.id == reply.source, open) }
        val failure = error
        when {
            busy -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            failure != null -> Failure(failure) { load() }
            next != null -> TextButton({ load() }, Modifier.fillMaxWidth()) { Text("加载更多") }
            shown.none { it.id == reply.source } -> Text("未找到这条评论，可能已被删除", Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (replying) ReplySheet(reply.oid, reply.type, reply.target, { sent ->
        if (sent != null) rows = (rows + sent).distinctBy { it.id }
    }, { replying = false }, open)
}

@Composable
private fun LocatedReply(reply: Reply, target: Boolean, open: Open) {
    val colors = MaterialTheme.colorScheme
    val shade = if (target) Modifier.background(colors.secondaryContainer) else Modifier
    Column(Modifier.fillMaxWidth().then(shade).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val mid = reply.mid
        Text(reply.author.ifBlank { "用户" } + if (target) " · 回复我的评论" else "",
            if (mid.isNotEmpty()) Modifier.clickable(onClickLabel = "查看空间") { open("user:$mid") } else Modifier,
            style = MaterialTheme.typography.labelLarge, color = colors.primary)
        Text(reply.message)
        if (reply.time.isNotBlank()) Text(reply.time, style = MaterialTheme.typography.bodySmall, color = colors.outline)
    }
}
