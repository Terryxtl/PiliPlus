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
internal fun WhisperSignIn(open: Open) {
    Column(Modifier.padding(16.dp)) {
        Text("请先登录")
        TextButton({ open("login") }) { Text("扫码登录") }
    }
}

/** Keeps private messages out of screenshots and the recents preview, as the message centre does. */
@Composable
internal fun WhisperSecureWindow() {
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
internal fun WhisperAvatar(url: String) {
    if (url.isNotEmpty()) AsyncImage(url, null, Modifier.size(42.dp).clip(CircleShape), contentScale = ContentScale.Crop)
    else Icon(Icons.Default.Person, null, Modifier.size(42.dp))
}

// ---- whisper_settings: 消息设置 ----

@Composable
internal fun WhisperSettingsPage(open: Open, back: () -> Unit) {
    val accounts = LocalApp.current.accounts
    val active = signedIn()
    var refresh by remember { mutableIntStateOf(0) }
    var keywords by remember(active) { mutableStateOf(false) }
    var fans by remember(active) { mutableStateOf(false) }
    var assistant by remember(active) { mutableStateOf(false) }
    if (active != null && assistant) {
        key(active) { GroupAssistant(active, open) { assistant = false } }
        return
    }
    if (active != null && fans) {
        key(active) { GroupSettings(active) { fans = false } }
        return
    }
    if (active != null && keywords) {
        key(active) { WhisperKeywords(active) { keywords = false } }
        return
    }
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
            WhisperLink("应援团助手", "查看管理通知与我担任群主的应援团") {
                if (active.session.canUseApp()) assistant = true else open("login")
            }
            WhisperLink("群消息设置", "应援团消息接收、折叠与入群提示") {
                if (active.session.canUseApp()) fans = true else open("login")
            }
            WhisperLink("黑名单管理", "拉黑的用户无法给你发私信") { open("blacklist") }
            WhisperLink("消息屏蔽词", "管理账号屏蔽词和本机过滤规则") { keywords = true }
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

internal fun WhisperLinkChange.question(): Pair<String, String> = when (this) {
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
            var reporting by remember { mutableStateOf(false) }
            WhisperLink("举报", "举报该用户的头像、昵称或签名") { reporting = true }
            if (reporting) WhisperReportDialog(active, mid, user?.name?.ifBlank { null } ?: "UID $mid") { reporting = false }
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

internal class WhisperPage<T, C> {
    val scroll = LazyListState()
    var rows by mutableStateOf(emptyList<T>())
    var next by mutableStateOf<C?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    var reset = true
}

/** Loads [page] through [load]; rows are de-duplicated by [id] and a repeated cursor ends paging. */
internal fun <T, C> CoroutineScope.whisperFetch(
    page: WhisperPage<T, C>, reset: Boolean, id: (T) -> Any, load: suspend (C?) -> Pair<List<T>, C?>,
) {
    if (page.busy) return
    page.busy = true
    page.error = null
    page.reset = reset
    val cursor = if (reset) null else page.next
    // A read ack, confirmed delete, pin, mute or recall can replace the immutable
    // rows during IO. Never restore the older list or advance its cursor in that case.
    val initialRows = page.rows
    launch(Dispatchers.Main.immediate) {
        try {
            val (rows, next) = withContext(Dispatchers.IO) { load(cursor) }
            if (page.rows !== initialRows) return@launch
            val old = if (reset) emptyList() else initialRows
            page.rows = (old + rows).distinctBy(id)
            page.next = next?.takeIf { page.rows.size > old.size && it != cursor }
            page.loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (page.rows === initialRows) page.error = e.readable()
        } finally {
            page.busy = false
        }
    }
}

@Composable
internal fun <T, C> WhisperFooter(page: WhisperPage<T, C>, empty: String, fetch: (Boolean) -> Unit) {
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
    val app = LocalApp.current
    val accounts = app.accounts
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
        val result = accounts.inboxRequest(active) { whisperFolded(it, active.profile.webKey, kind, cursor) }
        result.rows.maskPreviews(app.localWhisperRules(active.profile.mid).words) to result.next
    }
    LaunchedEffect(page) { if (!page.loaded && !page.busy) fetch(true) }
    val pick: (WhisperThread) -> Unit = { chosen = it }
    val read: () -> Unit = {
        page.rows = page.rows.map { if (it.talker == current?.talker && it.group == current.group) it.copy(unread = 0) else it }
    }
    val clearSelection: () -> Unit = { if (chosen?.group == true) chosen = null }
    if (!split) {
        if (current == null) ContentWidth { WhisperThreadList(active, open, clearSelection, kind, page, ::fetch, pick, null, back) }
        else key(current.talker, current.group) { WhisperConversation(active, current.talker, current.name, open, leave, group = current.group, read = read) }
    } else TwoPane(layout, primaryWeight = .42f, primary = { pane ->
        WhisperThreadList(active, open, clearSelection, kind, page, ::fetch, pick, current, back, pane)
    }, secondary = { pane ->
        if (current == null) Box(pane, contentAlignment = Alignment.Center) {
            Text("选择一个会话查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else key(current.talker, current.group) { WhisperConversation(active, current.talker, current.name, open, null, pane, current.group, read = read) }
    })
}

@Composable
private fun WhisperThreadList(
    active: Active, open: Open, clearSelection: () -> Unit,
    kind: WhisperFoldedKind, page: WhisperPage<WhisperThread, Long>, fetch: (Boolean) -> Unit,
    pick: (WhisperThread) -> Unit, current: WhisperThread?, back: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Heading(kind.title, back) {
            if (kind == WhisperFoldedKind.GROUP) GroupActions(active, page, null, open, clearSelection)
            TextButton({ fetch(true) }, enabled = !page.busy) { Text("刷新") }
        }
        val threads = page.rows
        LazyColumn(state = page.scroll) {
            items(threads, key = { "${it.group}:${it.talker}" }) { row ->
                val shade = if (current?.talker == row.talker && current.group == row.group)
                    ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                else ListItemDefaults.colors()
                ListItem({ Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    Modifier.clickable { pick(row) },
                    leadingContent = { WhisperAvatar(row.face.whisperCdn().orEmpty()) },
                    trailingContent = { if (row.group) GroupActions(active, page, row, open, clearSelection) },
                    supportingContent = {
                        Column {
                            Text(row.preview, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val status = listOfNotNull(row.time.takeIf { it.isNotBlank() },
                                if (row.pinned) "置顶" else null, if (row.unread > 0) "未读 ${row.unread}" else null,
                                if (row.group) "应援团" else null, if (row.group && row.muted == true) "免打扰" else null)
                            if (status.isNotEmpty()) Text(status.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                    }, colors = shade)
                HorizontalDivider()
            }
            item { WhisperFooter(page, "暂无会话", fetch) }
        }
    }
}


// ---- whisper_link_setting: 举报 (upstream showMemberReportDialog) ----

/** Upstream's member report: 举报内容 (at least one) and an optional 举报理由, then a confirmation before sending. */
@Composable
internal fun WhisperReportDialog(active: Active, mid: Long, name: String, dismiss: () -> Unit) {
    val app = LocalApp.current
    var reasons by remember { mutableStateOf(emptySet<Int>()) }
    var reasonV2 by remember { mutableStateOf<Int?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    if (!confirming) AlertDialog(dismiss, title = {
        Column {
            Text("举报: $name")
            Text("uid: $mid", style = MaterialTheme.typography.bodySmall)
        }
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("举报内容（必选，可多选）", style = MaterialTheme.typography.labelLarge)
            WHISPER_REPORT_REASONS.forEachIndexed { index, label ->
                val value = index + 1
                Row(Modifier.fillMaxWidth().clickable {
                    reasons = if (value in reasons) reasons - value else reasons + value
                    hint = null
                }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(value in reasons, { reasons = if (it) reasons + value else reasons - value; hint = null })
                    Text(label)
                }
            }
            Text("举报理由（单选，非必选）", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
            WHISPER_REPORT_REASONS_V2.forEachIndexed { index, label ->
                val value = index + 1
                Row(Modifier.fillMaxWidth().clickable { reasonV2 = if (reasonV2 == value) null else value },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(reasonV2 == value, { reasonV2 = if (reasonV2 == value) null else value })
                    Text(label)
                }
            }
            hint?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } }, confirmButton = {
        TextButton({ if (reasons.isEmpty()) hint = "至少选择一项作为举报内容" else confirming = true }) { Text("确定") }
    })
    else {
        val summary = reasons.sorted().joinToString("、") { WHISPER_REPORT_REASONS[it - 1] } +
            (reasonV2?.let { "；理由：" + WHISPER_REPORT_REASONS_V2[it - 1] } ?: "")
        ConfirmWrite("确认举报 $name？", summary, "举报", { confirming = false }, {
            app.accounts.scoped(active) { reportWhisperUser(it, mid, reasons, reasonV2) }
        }, {
            app.note("举报成功")
            dismiss()
        })
    }
}
