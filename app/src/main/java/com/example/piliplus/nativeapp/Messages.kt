package com.example.piliplus.nativeapp

import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Owned by one Active instance. Returning to Home does not poll the server again immediately.
internal class Unread {
    private val lock = Mutex()
    private var updated: Long? = null
    var counts by mutableStateOf<Map<Inbox, Int>>(emptyMap())
        private set
    var failed by mutableStateOf(false)
        private set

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
        counts = fresh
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
    var selectedBox by remember { mutableStateOf(Inbox.REPLIES) }
    val counts = owner.unread
    LaunchedEffect(Unit) { counts.refresh(accounts, owner) }
    val viewed = remember { mutableStateMapOf<Pair<Inbox, Long>, Notice>() }
    val box = selectedBox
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
        val choose: (Inbox) -> Unit = { selectedBox = it }
        if (!split) MailPane(owner, box, selected, opened ?: list, viewed, leave, choose, pick, open = open)
        else TwoPane(layout, primaryWeight = .42f, primary = { pane ->
            MailPane(owner, box, null, list, viewed, back, choose, pick, pane, current = selected, open = open)
        }, secondary = { pane ->
            if (selected == null || opened == null) Box(pane, contentAlignment = Alignment.Center) {
                Text("选择一项查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else MailPane(owner, box, selected, opened, viewed, null, choose, null, pane, open = open)
        })
    }
}

/**
 * One message list: the inbox of [box] when [selected] is null, otherwise the detail of [selected].
 * [leave] is the heading's back action; detail panes beside the list have none.
 */
@Composable
private fun MailPane(
    owner: Active, box: Inbox, selected: Notice?, page: MailList, viewed: MutableMap<Pair<Inbox, Long>, Notice>,
    leave: (() -> Unit)?, choose: (Inbox) -> Unit, pick: ((Notice) -> Unit)?,
    modifier: Modifier = Modifier, current: Notice? = null, open: Open? = null,
) {
    val accounts = LocalApp.current.accounts
    val counts = owner.unread
    val remote = selected == null || box == Inbox.PRIVATE || box == Inbox.LIKES
    val scope = key(page) { rememberCoroutineScope() }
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
            box == Inbox.PRIVATE -> selected.title
            box == Inbox.LIKES -> "点赞详情"
            else -> box.title
        }, leave) {
            if (remote) TextButton({
                if (!page.busy) {
                    fetch(true)
                    if (selected == null) scope.launch { counts.refresh(accounts, owner, force = true) }
                }
            }, enabled = !page.busy) { Text("刷新") }
            if (open != null) {
                if (selected == null) WhisperSettingsButton(open)
                else if (box == Inbox.PRIVATE) WhisperChatSettingsButton(selected.id, open)
            }
        }
        if (selected == null) {
            Choices(Inbox.entries.map { category ->
                val number = counts.counts[category] ?: 0
                category.title + if (number > 0) " · $number" else ""
            }, box.ordinal) { choose(Inbox.entries[it]) }
            Text("UID ${owner.profile.mid} · 仅查看，未读数以服务端为准",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
            if (counts.failed) Text("部分未读数获取失败，可刷新重试", Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        LazyColumn(state = page.scroll) {
            if (selected == null && box == Inbox.PRIVATE && open != null) item { WhisperFoldedEntries(open) }
            if (selected != null && box != Inbox.PRIVATE) item {
                MessageRow(selected, false, false, null)
                HorizontalDivider()
            }
            if (selected != null && box == Inbox.PRIVATE) item {
                Text("最新消息在前 · 不发送已读回执", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (remote) {
                items(page.rows, key = { it.id }) { row ->
                    val seen = viewed[box to row.id]
                    val read = seen != null && seen.time == row.time && seen.body == row.body
                    MessageRow(row, selected == null, read, if (selected != null || pick == null || page.busy) null else ({
                        if (box != Inbox.PRIVATE && box != Inbox.LIKES) viewed[box to row.id] = row
                        pick(row)
                    }), current = current?.id == row.id)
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
}

internal class MailList {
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

@Composable
private fun MessageRow(row: Notice, preview: Boolean, read: Boolean, click: (() -> Unit)?, current: Boolean = false) {
    val modifier = if (click == null) Modifier else Modifier.clickable(onClick = click)
    val shade = if (current) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier
    Column(modifier.fillMaxWidth().then(shade).padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(row.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(row.body, maxLines = if (preview) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        val status = listOfNotNull(row.time.takeIf { it.isNotBlank() },
            if (row.unread > 0) "未读 ${row.unread}" else null, if (read) "本次已查看" else null)
        if (status.isNotEmpty()) Text(status.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    }
}
