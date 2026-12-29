package com.example.piliplus.nativeapp

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.*

// Upstream lib/pages/whisper (会话列表: 置顶、免打扰、删除、用户卡片) and lib/pages/whisper_detail
// (图片展示、发送文字和图片、撤回、已读回执). The message centre's 私信 tab and the
// folded conversation pages both open [WhisperConversation].

internal enum class WhisperAction { PIN, UNPIN, MUTE, UNMUTE, DELETE }

private fun WhisperAction.change(): WhisperLinkChange? = when (this) {
    WhisperAction.PIN -> WhisperLinkChange.Pin(true)
    WhisperAction.UNPIN -> WhisperLinkChange.Pin(false)
    WhisperAction.MUTE -> WhisperLinkChange.Mute(true)
    WhisperAction.UNMUTE -> WhisperLinkChange.Mute(false)
    WhisperAction.DELETE -> null
}

/** The local list after a confirmed [action] on [talker]; a deleted conversation leaves the list. */
internal fun List<WhisperThread>.after(talker: Long, action: WhisperAction): List<WhisperThread> = when (action) {
    WhisperAction.PIN -> afterPin(talker, true)
    WhisperAction.UNPIN -> afterPin(talker, false)
    WhisperAction.MUTE -> map { if (it.talker == talker && !it.group) it.copy(muted = true) else it }
    WhisperAction.UNMUTE -> map { if (it.talker == talker && !it.group) it.copy(muted = false) else it }
    WhisperAction.DELETE -> filterNot { it.talker == talker && !it.group }
}

/**
 * The message centre's 私信 tab: the conversation list beside (wide) or in place of (narrow) the open chat.
 * [tabs] draws the message centre's category chips under the heading; [refreshCounts] reloads the unread counts.
 * [reload] changes when the list should load again (a new private message counted by the unread poll).
 */
@Composable
internal fun PrivateInbox(owner: Active, open: Open, back: () -> Unit, refreshCounts: () -> Unit,
                          reload: Int = 0, tabs: @Composable () -> Unit) {
    val app = LocalApp.current
    val accounts = app.accounts
    val layout = rememberWindowLayout()
    val scope = rememberCoroutineScope()
    val page = remember { WhisperPage<WhisperThread, Long>() }
    var chosen by remember { mutableStateOf<WhisperThread?>(null) }
    var asked by remember { mutableStateOf<Pair<WhisperThread, WhisperAction>?>(null) }
    val current = chosen
    val split = layout.twoPane
    // Side by side, the list stays visible, so back leaves the message centre directly.
    val leave: () -> Unit = { if (current != null && !split) chosen = null else back() }
    BackHandler(current != null && !split, leave)
    fun fetch(reset: Boolean) = scope.whisperFetch(page, reset, { it.talker }) { cursor ->
        val result = accounts.inboxRequest(owner) { whisperHome(it, owner.profile.webKey, cursor) }
        result.rows.maskPreviews(app.localWhisperRules(owner.profile.mid).words) to result.next
    }
    LaunchedEffect(page) { if (!page.loaded && !page.busy) fetch(true) }
    LaunchedEffect(reload) { if (reload > 0 && page.loaded && !page.busy) fetch(true) }
    val pick: (WhisperThread) -> Unit = { chosen = it }
    val read: () -> Unit = {
        page.rows = page.rows.map { if (it.talker == current?.talker) it.copy(unread = 0) else it }
    }
    val ask: (WhisperThread, WhisperAction) -> Unit = { thread, action -> asked = thread to action }
    val refresh: () -> Unit = { if (!page.busy) { fetch(true); refreshCounts() } }
    if (!split) {
        if (current == null) WhisperHomeList(page, ::fetch, refresh, pick, ask, null, open, leave, tabs)
        else key(current.talker) { WhisperConversation(owner, current.talker, current.name, open, leave, unread = current.unread, read = read) }
    } else TwoPane(layout, primaryWeight = .42f, primary = { pane ->
        WhisperHomeList(page, ::fetch, refresh, pick, ask, current?.talker, open, back, tabs, pane)
    }, secondary = { pane ->
        if (current == null) Box(pane, contentAlignment = Alignment.Center) {
            Text("选择一个会话查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else key(current.talker) { WhisperConversation(owner, current.talker, current.name, open, null, pane, unread = current.unread, read = read) }
    })
    val request = asked
    if (request != null) {
        val (thread, action) = request
        val change = action.change()
        val (title, text) = change?.question() ?: ("确定删除该对话？" to "与 ${thread.name} 的会话将从私信列表中删除")
        ConfirmWrite(title, text, "确定", { asked = null }, {
            accounts.scoped(owner) {
                if (change == null) removeWhisper(it, owner.profile.webKey, thread.talker)
                else whisperApply(it, owner.profile.webKey, thread.talker, change)
            }
        }, {
            page.rows = page.rows.after(thread.talker, action)
            if (action == WhisperAction.DELETE && chosen?.talker == thread.talker) chosen = null
            asked = null
        })
    }
}

@Composable
private fun WhisperHomeList(
    page: WhisperPage<WhisperThread, Long>, fetch: (Boolean) -> Unit, refresh: () -> Unit,
    pick: (WhisperThread) -> Unit, ask: (WhisperThread, WhisperAction) -> Unit, current: Long?,
    open: Open, leave: () -> Unit, tabs: @Composable () -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Heading("消息中心", leave) {
            TextButton(refresh, enabled = !page.busy) { Text("刷新") }
            WhisperSettingsButton(open)
        }
        tabs()
        // The first response and later mutations must invalidate the item provider,
        // even if the heading and the footer are already composed.
        val threads = page.rows
        LazyColumn(state = page.scroll) {
            item { WhisperFoldedEntries(open) }
            items(threads, key = { it.talker }) { row ->
                WhisperThreadRow(row, current == row.talker, open, { pick(row) }) { ask(row, it) }
                HorizontalDivider()
            }
            item { WhisperFooter(page, "暂无会话", fetch) }
        }
    }
}

@Composable
private fun WhisperThreadRow(row: WhisperThread, selected: Boolean, open: Open, click: () -> Unit,
                             act: (WhisperAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val colors = when {
        selected -> ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        row.pinned -> ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
        else -> ListItemDefaults.colors()
    }
    ListItem({ Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable(onClick = click),
        leadingContent = {
            // Upstream: the avatar opens the user's space (用户卡片).
            Box(Modifier.clip(CircleShape).clickable(onClickLabel = "查看空间") { open("user:${row.talker}") }
                .semantics { contentDescription = "查看空间" }) {
                WhisperAvatar(row.face)
            }
        },
        supportingContent = {
            Column {
                Text(row.preview, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val status = listOfNotNull(row.time.takeIf { it.isNotBlank() }, if (row.pinned) "置顶" else null,
                    if (row.muted == true) "免打扰" else null, if (row.unread > 0) "未读 ${row.unread}" else null)
                if (status.isNotEmpty()) Text(status.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
        },
        trailingContent = {
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "会话操作") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(if (row.pinned) "移除置顶" else "置顶") }, {
                        menu = false
                        act(if (row.pinned) WhisperAction.UNPIN else WhisperAction.PIN)
                    })
                    row.muted?.let { muted ->
                        DropdownMenuItem({ Text(if (muted) "关闭免打扰" else "开启免打扰") }, {
                            menu = false
                            act(if (muted) WhisperAction.UNMUTE else WhisperAction.MUTE)
                        })
                    }
                    DropdownMenuItem({ Text("删除") }, { menu = false; act(WhisperAction.DELETE) })
                }
            }
        }, colors = colors)
}

private class PickedImage(val bytes: ByteArray, val mime: String)

/**
 * One conversation: newest message at the bottom, older pages above. Opening it sends the read ack for
 * the newest page (upstream ackSessionMsg). Text goes out with the 发送 button; a picture and a recall
 * each ask for confirmation first. [leave] is the heading's back action; a pane beside the list has none.
 */
@Composable
internal fun WhisperConversation(active: Active, talker: Long, name: String, open: Open, leave: (() -> Unit)?,
                                 modifier: Modifier = Modifier, group: Boolean = false,
                                 unread: Int = 0, read: () -> Unit = {}) {
    val app = LocalApp.current
    val accounts = app.accounts
    val key = active.profile.webKey
    val scope = rememberCoroutineScope()
    val page = remember { WhisperPage<WhisperMessage, Long>() }
    val devId = remember { newPmDeviceId() }
    var text by remember { mutableStateOf(TextFieldValue()) }
    var sending by remember { mutableStateOf(false) }
    var sendError by remember { mutableStateOf<String?>(null) }
    var emotes by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<PickedImage?>(null) }
    var recalling by remember { mutableStateOf<WhisperMessage?>(null) }
    var viewing by remember { mutableStateOf<WhisperImage?>(null) }
    val self = !group && talker == active.profile.mid
    var remaining by remember { mutableIntStateOf(unread) }
    var ackError by remember { mutableStateOf<String?>(null) }
    fun fetch(reset: Boolean) = scope.whisperFetch(page, reset, { it.seq }) { cursor ->
        val result = accounts.inboxRequest(active) { whisperChat(it, key, talker, cursor, group) }
        val ack = result.ack
        if (cursor == null && ack != null) withContext(Dispatchers.Main.immediate) {
            try {
                active.unread.acknowledge(Inbox.PRIVATE, remaining) {
                    accounts.inboxRequest(active) { ackWhisper(it, key, talker, ack, group) }
                }
                remaining = 0
                read()
                ackError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Expired) {
                throw e
            } catch (e: Exception) {
                ackError = "标记已读失败，刷新重试 · " + e.readable()
            }
        }
        val words = app.localWhisperRules(active.profile.mid).words
        result.rows.map { row ->
            if (row.mine || row.recalled || (!words.blocksWhisper(row.text) &&
                    !words.blocksWhisper(row.card?.subtitle.orEmpty()) && row.card?.links.orEmpty().none {
                        words.blocksWhisper(it.label) || words.blocksWhisper(it.detail)
                    })) row
            else row.copy(text = "［已屏蔽］", image = null, card = null, emotes = emptyMap())
        } to result.next
    }
    LaunchedEffect(page) { if (!self && !page.loaded && !page.busy) fetch(true) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = app.contentResolver
                    val bytes = resolver.openInputStream(uri)?.use { input ->
                        val buffer = input.readNBytesCompat(WHISPER_IMAGE_LIMIT + 1)
                        buffer
                    } ?: throw AccountFailure("无法读取图片")
                    if (bytes.size > WHISPER_IMAGE_LIMIT) throw AccountFailure("图片过大")
                    if (bytes.isEmpty()) throw AccountFailure("无法读取图片")
                    PickedImage(bytes, resolver.getType(uri) ?: "image/jpeg")
                }
            }
            result.onSuccess { picked = it }.onFailure { sendError = it.readable() }
        }
    }
    fun send() {
        val message = text.text
        if (message.isBlank() || sending) return
        sending = true
        sendError = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    accounts.scoped(active) { sendWhisperText(it, key, talker, message, devId, group) }
                }
                if (text.text == message) text = TextFieldValue()
                emotes = false
                app.note("发送成功")
                fetch(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendError = e.readable()
            } finally {
                sending = false
            }
        }
    }
    Column(modifier.fillMaxWidth()) {
        Heading(name, leave) {
            if (!group) IconButton({ open("user:$talker") }) { Icon(Icons.Default.Person, "查看空间") }
            TextButton({ fetch(true) }, enabled = !page.busy && !self) { Text("刷新") }
            if (!group) WhisperChatSettingsButton(talker, open) else GroupAuthors(active, talker, page, open, ::fetch)
        }
        if (self) {
            Text("不能给自己发私信", Modifier.padding(16.dp))
            return@Column
        }
        Text("进入会话会发送已读回执 · 长按自己的消息可撤回", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ackError?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
        val messages = page.rows
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = page.scroll, reverseLayout = true,
            contentPadding = PaddingValues(vertical = 8.dp)) {
            items(messages, key = { it.seq }) { row ->
                WhisperBubble(active, open, row, if (group) "UID ${row.sender}" else name, { if (row.canRecall) recalling = row }, { viewing = it })
            }
            item { WhisperFooter(page, "暂无消息", ::fetch) }
        }
        sendError?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ emotes = !emotes }) { Icon(Icons.Default.Face, if (emotes) "收起表情" else "表情") }
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f),
                        placeholder = { Text("发个消息聊聊呗~") }, minLines = 1, maxLines = 4)
                    if (text.text.isBlank()) TextButton({
                        sendError = null
                        launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, enabled = !sending && picked == null) { Text("图片") }
                    else FilledTonalButton(::send, Modifier.padding(start = 8.dp), enabled = !sending) { Text("发送") }
                }
                if (emotes) EmotePanel({ text = insertAt(text, it, Int.MAX_VALUE) })
            }
        }
    }
    val image = picked
    if (image != null) ConfirmWrite("发送图片？", "将上传这张图片并发送给 $name", "发送", { picked = null }, {
        accounts.scoped(active) {
            val uploaded = uploadWhisperImage(it, image.bytes, image.mime)
            sendWhisperImage(it, key, talker, uploaded, devId, group)
        }
    }, {
        picked = null
        app.note("发送成功")
        fetch(true)
    })
    val message = recalling
    if (message != null) ConfirmWrite("撤回这条消息？", message.text.take(200), "撤回", { recalling = null }, {
        accounts.scoped(active) { recallWhisper(it, key, talker, message, devId, group) }
    }, {
        page.rows = page.rows.map { if (it.seq == message.seq) it.copy(recalled = true) else it }
        recalling = null
        app.note("撤回成功")
    })
    viewing?.let { WhisperImageViewer(it) { viewing = null } }
}

/** Reads at most [limit] bytes, so an oversized picture is detected without loading all of it. */
internal fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

@Composable
private fun WhisperBubble(active: Active, open: Open, row: WhisperMessage, peer: String, recall: () -> Unit, view: (WhisperImage) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tip = row.notice
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = when {
            tip -> Alignment.CenterHorizontally
            row.mine -> Alignment.End
            else -> Alignment.Start
        }) {
        if (!tip) Text(if (row.mine) "我" else peer,
            if (!row.mine && row.sender > 0) Modifier.clickable { open("user:${row.sender}") } else Modifier, style = MaterialTheme.typography.labelSmall, color = colors.primary)
        val shape = RoundedCornerShape(12.dp)
        val press = Modifier.clip(shape).combinedClickable(
            onClickLabel = if (row.image != null && !row.recalled) "查看图片" else null,
            onLongClickLabel = if (row.canRecall) "撤回" else null,
            onLongClick = if (row.canRecall) recall else null,
            onClick = { if (!row.recalled) row.image?.let(view) })
        val image = row.image
        when {
            row.recalled -> Text(if (row.mine) "你撤回了一条消息" else "对方撤回了一条消息",
                Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = colors.outline)
            image != null -> AsyncImage(whisperMedia(image.url), "图片消息",
                press.then(whisperImageSize(image)).background(colors.surfaceVariant),
                contentScale = ContentScale.Fit)
            tip -> Text(row.text, Modifier.padding(4.dp), style = MaterialTheme.typography.bodySmall, color = colors.outline)
            else -> WhisperText(row, press.widthIn(max = 520.dp)
                .background(if (row.mine) colors.primaryContainer else colors.surfaceContainerHigh)
                .padding(horizontal = 12.dp, vertical = 8.dp),
                color = if (row.mine) colors.onPrimaryContainer else colors.onSurface, open = open)
        }
        if (!row.recalled) row.card?.let { WhisperCardLinks(it, active, open) }
        if (row.time.isNotBlank()) Text(row.time, style = MaterialTheme.typography.labelSmall, color = colors.outline)
    }
}

/**
 * The bubble size of a picture message from the size the message states, capped at 220 × 300. Without
 * it the picture fills the whole cap while it loads (or when it fails to), pushing older messages away.
 */
private fun whisperImageSize(image: WhisperImage): Modifier {
    if (image.width <= 0 || image.height <= 0) return Modifier.widthIn(max = 220.dp).heightIn(max = 300.dp)
    val scale = minOf(1f, 220f / image.width, 300f / image.height)
    return Modifier.size((image.width * scale).dp, (image.height * scale).dp)
}

/** A picture message at full size; a tap anywhere closes it. */
@Composable
private fun WhisperImageViewer(image: WhisperImage, dismiss: () -> Unit) {
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).clickable(onClick = dismiss),
            contentAlignment = Alignment.Center) {
            AsyncImage(whisperMedia(image.url), "图片", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}
