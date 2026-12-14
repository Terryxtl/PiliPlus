package com.example.piliplus.nativeapp

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.*

// Private-message extras (H4). Routes: whisperSettings, whisperLinkSettings:<mid>, whisperFolded:<kind>.

/** Settings icon for the message centre's top bar. */
@Composable
internal fun WhisperSettingsButton(open: Open) {
    IconButton({ open("whisperSettings") }) { Icon(Icons.Default.Settings, "消息设置") }
}

/** Settings icon for one private conversation's top bar. */
@Composable
internal fun WhisperChatSettingsButton(talker: Long, open: Open) {
    IconButton({ open("whisperLinkSettings:$talker") }) { Icon(Icons.Default.Settings, "聊天设置") }
}

/** Chips that open the folded conversation groups, for the top of the private-message list. */
@Composable
internal fun WhisperFoldedEntries(open: Open) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WhisperFoldedKind.entries.forEach { kind ->
            AssistChip({ open(kind.route) }, { Text(kind.title) })
        }
    }
}

@Composable
private fun WhisperSignIn(open: Open) {
    Column(Modifier.padding(16.dp)) {
        Text("请先登录")
        TextButton({ open("login") }) { Text("扫码登录") }
    }
}

/** Keeps private messages out of screenshots and the recents preview, as the message centre does. */
@Composable
private fun WhisperSecureWindow() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val added = window.attributes.flags and secure == 0
        window.addFlags(secure)
        onDispose { if (added) window.clearFlags(secure) }
    }
}

@Composable
private fun WhisperSwitch(title: String, checked: Boolean?, subtitle: String? = null, toggle: () -> Unit) {
    val modifier = Modifier.clickable(enabled = checked != null, onClick = toggle)
    val trailing: @Composable () -> Unit = {
        if (checked == null) Text("未读取", style = MaterialTheme.typography.bodySmall)
        else Switch(checked, { toggle() })
    }
    if (subtitle == null) ListItem({ Text(title) }, modifier, trailingContent = trailing)
    else ListItem({ Text(title) }, modifier, supportingContent = { Text(subtitle) }, trailingContent = trailing)
}

@Composable
private fun WhisperLink(title: String, subtitle: String, click: (() -> Unit)?) {
    ListItem({ Text(title) }, if (click == null) Modifier else Modifier.clickable(onClick = click),
        supportingContent = { Text(subtitle) },
        trailingContent = { if (click != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
}

@Composable
private fun WhisperAvatar(url: String) {
    if (url.isNotEmpty()) AsyncImage(url, null, Modifier.size(42.dp).clip(CircleShape), contentScale = ContentScale.Crop)
    else Icon(Icons.Default.Person, null, Modifier.size(42.dp))
}

// ---- whisper_settings: 消息设置 ----

@Composable
internal fun WhisperSettingsPage(open: Open, back: () -> Unit) {
    val accounts = LocalApp.current.accounts
    val active = signedIn()
    var refresh by remember { mutableIntStateOf(0) }
    Column {
        Heading("消息设置", back) {
            if (active != null) IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新") }
        }
        if (active == null) {
            WhisperSignIn(open)
            return@Column
        }
        ContentWidth { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            key(active) {
                Load(refresh, { accounts.scoped(active) { whisperPrefs(it) } }) { loaded ->
                    var prefs by remember(loaded) { mutableStateOf(loaded) }
                    var ask by remember { mutableStateOf<Boolean?>(null) }
                    val show = prefs.showUnfollowed
                    WhisperSwitch("显示未关注人消息", show,
                        if (show == null) "服务端未返回此项" else "网页版私信设置中的未关注人消息开关") {
                        if (show != null) ask = !show
                    }
                    val target = ask
                    if (target != null) ConfirmWrite("修改消息设置？",
                        "将“显示未关注人消息”改为" + if (target) "开启" else "关闭", "确定", { ask = null },
                        { accounts.scoped(active) { setWhisperShowUnfollowed(it, target) } },
                        { prefs = prefs.copy(showUnfollowed = target); ask = null })
                }
            }
            HorizontalDivider()
            WhisperFoldedKind.entries.forEach { kind ->
                WhisperLink(kind.title, "查看被折叠的会话") { open(kind.route) }
            }
            WhisperLink("黑名单管理", "拉黑的用户无法给你发私信") { open("blacklist") }
            WhisperLink("消息屏蔽词", "需要客户端登录才能读取和修改，暂不支持", null)
            WhisperLink("回复、@ 与点赞提醒", "在网页版消息设置中修改") { open("https://message.bilibili.com/#/config") }
        } }
    }
}

// ---- whisper_link_setting: 聊天设置 ----

@Composable
internal fun WhisperLinkSettingsPage(route: String, open: Open, back: () -> Unit) {
    val mid = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
    val active = signedIn()
    var refresh by remember { mutableIntStateOf(0) }
    Column {
        Heading("聊天设置", back) {
            if (active != null && mid != null) IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新") }
        }
        when {
            mid == null -> Text("无效的用户", Modifier.padding(16.dp))
            active == null -> WhisperSignIn(open)
            mid == active.profile.mid -> Text("不能对自己的账号进行聊天设置", Modifier.padding(16.dp))
            else -> key(active, mid) { WhisperLinkSettings(active, mid, refresh, open) }
        }
    }
}

private fun WhisperLinkChange.question(): Pair<String, String> = when (this) {
    is WhisperLinkChange.Push -> if (on) "开启消息推送？" to "将重新接收该账号的图文消息与稿件推送"
        else "确认关闭内容推送吗？" to "若关闭此开关，你将不再收到该账号的图文消息与稿件推送，但通知类消息不受影响"
    is WhisperLinkChange.Pin -> if (on) "置顶聊天？" to "该会话将在私信列表中置顶显示"
        else "取消置顶聊天？" to "该会话将不再置顶显示"
    is WhisperLinkChange.Mute -> if (on) "开启消息免打扰？" to "开启后，该会话的新消息不再提醒"
        else "关闭消息免打扰？" to "关闭后，该会话的新消息会正常提醒"
    is WhisperLinkChange.Block -> if (on) "确认拉黑该用户" to "加入黑名单后，将自动解除关注关系和对该用户的合集订阅关系，禁止该用户与我互动或查看我的空间"
        else "移出黑名单？" to "移出后，该用户可以再次与你互动"
}

@Composable
private fun WhisperLinkSettings(active: Active, mid: Long, refresh: Int, open: Open) {
    val accounts = LocalApp.current.accounts
    ContentWidth { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Load(refresh, { accounts.scoped(active) { whisperLinkState(it, active.profile.webKey, mid) } }) { loaded ->
            var state by remember(loaded) { mutableStateOf(loaded) }
            var pending by remember { mutableStateOf<WhisperLinkChange?>(null) }
            val user = state.user
            ListItem({ Text(user?.name?.ifBlank { null } ?: "UID $mid") }, Modifier.clickable { open("user:$mid") },
                leadingContent = { WhisperAvatar(user?.face.orEmpty()) },
                supportingContent = {
                    Text("UID: $mid" + (user?.sign?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: ""),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
            HorizontalDivider()
            val ss = state.ss
            if (ss != null && ss.showPush) WhisperSwitch("接收消息推送", ss.pushOn,
                "若关闭此开关，你将不再收到该账号的图文消息与稿件推送，但通知类消息不受影响") {
                pending = WhisperLinkChange.Push(!ss.pushOn)
            }
            state.pinned.let { pinned -> WhisperSwitch("置顶聊天", pinned) { if (pinned != null) pending = WhisperLinkChange.Pin(!pinned) } }
            state.muted.let { muted -> WhisperSwitch("消息免打扰", muted) { if (muted != null) pending = WhisperLinkChange.Mute(!muted) } }
            WhisperSwitch("加入黑名单", ss?.blocked) { if (ss != null) pending = WhisperLinkChange.Block(!ss.blocked) }
            if (state.failed > 0) Text("部分设置读取失败，可点右上角刷新重试", Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            val change = pending
            if (change != null) {
                val (title, text) = change.question()
                ConfirmWrite(title, text, "确定", { pending = null },
                    { accounts.scoped(active) { whisperApply(it, active.profile.webKey, mid, change) } },
                    { state = state.after(change); pending = null })
            }
        }
    } }
}

// ---- whisper_secondary: 折叠的会话 ----

private class WhisperPage<T, C> {
    val scroll = LazyListState()
    var rows by mutableStateOf(emptyList<T>())
    var next by mutableStateOf<C?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    var reset = true
}

/** Loads [page] through [load]; rows are de-duplicated by [id] and a repeated cursor ends paging. */
private fun <T, C> CoroutineScope.whisperFetch(
    page: WhisperPage<T, C>, reset: Boolean, id: (T) -> Any, load: (C?) -> Pair<List<T>, C?>,
) {
    if (page.busy) return
    page.busy = true
    page.error = null
    page.reset = reset
    val cursor = if (reset) null else page.next
    launch {
        try {
            val (rows, next) = withContext(Dispatchers.IO) { load(cursor) }
            val old = if (reset) emptyList() else page.rows
            page.rows = (old + rows).distinctBy(id)
            page.next = next?.takeIf { page.rows.size > old.size && it != cursor }
            page.loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            page.error = e.readable()
        } finally {
            page.busy = false
        }
    }
}

@Composable
private fun <T, C> WhisperFooter(page: WhisperPage<T, C>, empty: String, fetch: (Boolean) -> Unit) {
    val error = page.error
    when {
        page.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
        error != null -> Failure(error) { fetch(page.reset) }
        page.next != null -> TextButton({ fetch(false) }, Modifier.fillMaxWidth()) { Text("加载更多") }
        page.loaded && page.rows.isEmpty() -> Text(empty, Modifier.padding(20.dp))
        page.loaded -> Text("已显示全部", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun WhisperFoldedPage(route: String, open: Open, back: () -> Unit) {
    val kind = WhisperFoldedKind.of(route.substringAfter(':'))
    val active = signedIn()
    if (kind == null || active == null) {
        Column {
            Heading(kind?.title ?: "折叠消息", back)
            if (kind == null) Text("不支持的会话分组", Modifier.padding(16.dp)) else WhisperSignIn(open)
        }
        return
    }
    WhisperSecureWindow()
    key(active, kind) { WhisperFolded(active, kind, open, back) }
}

@Composable
private fun WhisperFolded(active: Active, kind: WhisperFoldedKind, open: Open, back: () -> Unit) {
    val accounts = LocalApp.current.accounts
    val layout = rememberWindowLayout()
    val scope = rememberCoroutineScope()
    val page = remember { WhisperPage<WhisperThread, Long>() }
    var chosen by remember { mutableStateOf<WhisperThread?>(null) }
    val current = chosen
    val split = layout.twoPane
    // Side by side, the list stays visible, so back leaves the page directly.
    val leave: () -> Unit = { if (current != null && !split) chosen = null else back() }
    BackHandler(current != null && !split, leave)
    fun fetch(reset: Boolean) = scope.whisperFetch(page, reset, { it.group to it.talker }) { cursor ->
        val result = accounts.scoped(active) { whisperFolded(it, active.profile.webKey, kind, cursor) }
        result.rows to result.next
    }
    LaunchedEffect(page) { if (!page.loaded && !page.busy) fetch(true) }
    val pick: (WhisperThread) -> Unit = { chosen = it }
    if (!split) {
        if (current == null) ContentWidth { WhisperThreadList(kind, page, ::fetch, pick, null, back) }
        else key(current.talker) { WhisperChat(active, current, open, leave) }
    } else TwoPane(layout, primaryWeight = .42f, primary = { pane ->
        WhisperThreadList(kind, page, ::fetch, pick, current?.talker, back, pane)
    }, secondary = { pane ->
        if (current == null) Box(pane, contentAlignment = Alignment.Center) {
            Text("选择一个会话查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else key(current.talker) { WhisperChat(active, current, open, null, pane) }
    })
}

@Composable
private fun WhisperThreadList(
    kind: WhisperFoldedKind, page: WhisperPage<WhisperThread, Long>, fetch: (Boolean) -> Unit,
    pick: (WhisperThread) -> Unit, current: Long?, back: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Heading(kind.title, back) {
            TextButton({ fetch(true) }, enabled = !page.busy) { Text("刷新") }
        }
        LazyColumn(state = page.scroll) {
            items(page.rows, key = { "${it.group}:${it.talker}" }) { row ->
                val click = if (row.group) null else ({ pick(row) })
                val shade = if (current == row.talker && !row.group)
                    ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                else ListItemDefaults.colors()
                ListItem({ Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    if (click == null) Modifier else Modifier.clickable(onClick = click),
                    leadingContent = { WhisperAvatar(row.face) },
                    supportingContent = {
                        Column {
                            Text(row.preview, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val status = listOfNotNull(row.time.takeIf { it.isNotBlank() },
                                if (row.pinned) "置顶" else null, if (row.unread > 0) "未读 ${row.unread}" else null,
                                if (row.group) "应援团会话暂不支持查看" else null)
                            if (status.isNotEmpty()) Text(status.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                    }, colors = shade)
                HorizontalDivider()
            }
            item { WhisperFooter(page, "暂无会话", fetch) }
        }
    }
}

/** Read-only conversation through the message centre's own private-message loader. */
@Composable
private fun WhisperChat(active: Active, thread: WhisperThread, open: Open, leave: (() -> Unit)?, modifier: Modifier = Modifier) {
    val accounts = LocalApp.current.accounts
    val scope = rememberCoroutineScope()
    val page = remember { WhisperPage<Notice, MailCursor>() }
    fun fetch(reset: Boolean) = scope.whisperFetch(page, reset, { it.id }) { cursor ->
        val result = accounts.messages(active, Inbox.PRIVATE, thread.talker, cursor)
        result.rows to result.next
    }
    LaunchedEffect(page) { if (!page.loaded && !page.busy) fetch(true) }
    Column(modifier.fillMaxWidth()) {
        Heading(thread.name, leave) {
            TextButton({ fetch(true) }, enabled = !page.busy) { Text("刷新") }
            WhisperChatSettingsButton(thread.talker, open)
        }
        Text("最新消息在前 · 只读，不发送已读回执", Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall)
        LazyColumn(state = page.scroll) {
            items(page.rows, key = { it.id }) { row ->
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(if (row.title == "我") "我" else thread.name, style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                    Text(row.body)
                    if (row.time.isNotBlank()) Text(row.time, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
            item { WhisperFooter(page, "暂无消息", ::fetch) }
        }
    }
}
