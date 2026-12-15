package com.example.piliplus.nativeapp

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Face
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicReference

// Upstream: lib/pages/video/reply_new (ReplyPage, the comment composer with 表情 and @) and the send in
// VideoHttp.replyAdd. Pictures, 转到动态 and the @ user picker are not ported (插入内容 is the ReplySearch picker); @ is typed as plain text.

/** [value] with [piece] replacing the selection, the cursor after it; unchanged when it would pass [limit]. */
internal fun insertAt(value: TextFieldValue, piece: String, limit: Int = REPLY_LIMIT): TextFieldValue {
    val start = minOf(value.selection.start, value.selection.end).coerceIn(0, value.text.length)
    val end = maxOf(value.selection.start, value.selection.end).coerceIn(0, value.text.length)
    val text = value.text.replaceRange(start, end, piece)
    if (text.length > limit) return value
    return TextFieldValue(text, TextRange(start + piece.length))
}

/**
 * Comment composer: one row with 表情 ([EmotePanel]), the text field (@ mentions as plain text) and 发送.
 *
 * [parent] null posts a top-level comment in the area ([oid], [type] as for [ReplyList]); otherwise it
 * replies to that comment (see [asTarget]). Nothing is sent until the user presses 发送 and confirms.
 * On success the text is cleared, the reply is kept in 评论记录, and [onSent] gets the new comment
 * as the list shows it (null when the service did not return it). On failure the dialog shows the
 * service's reason and the typed text stays. Signed out it shows 请先登录 ([open] adds a 去登录 button).
 * It fills the width it is given, so it matches the list it sits under; [onCancel] adds a close button.
 */
@Composable
fun ReplyComposer(
    oid: Long, type: Int, parent: ReplyTarget?, onSent: (Reply?) -> Unit,
    modifier: Modifier = Modifier, open: Open? = null, onCancel: (() -> Unit)? = null,
    autoFocus: Boolean = false,
) {
    val app = LocalApp.current
    val active = signedIn()
    val colors = MaterialTheme.colorScheme
    if (active == null) {
        Surface(modifier.fillMaxWidth(), color = colors.surfaceContainer) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp).heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("请先登录", Modifier.weight(1f), color = colors.onSurfaceVariant)
                if (open != null) TextButton({ open("login") }) { Text("去登录") }
                if (onCancel != null) IconButton(onCancel) { Icon(Icons.Default.Close, "取消") }
            }
        }
        return
    }
    var value by rememberSaveable(oid, type, parent, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var panel by rememberSaveable(oid, type, parent) { mutableStateOf(false) }
    var picking by remember(oid, type, parent) { mutableStateOf(false) }
    // The text being confirmed; the dialog is up while it is non-null.
    var pending by remember(oid, type, parent) { mutableStateOf<String?>(null) }
    val sent = remember { AtomicReference<SentReply?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val typing = remember { MutableInteractionSource() }
    val pressed by typing.collectIsPressedAsState()
    LaunchedEffect(pressed) { if (pressed) panel = false }
    if (autoFocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val length = value.text.trim().length

    Surface(modifier.fillMaxWidth(), color = colors.surfaceContainer) {
        Column {
            if (parent != null || onCancel != null) {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(parent?.hint ?: "发表评论", Modifier.weight(1f).padding(vertical = 8.dp),
                        style = MaterialTheme.typography.labelLarge, color = colors.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (onCancel != null) IconButton(onCancel) { Icon(Icons.Default.Close, "取消回复") }
                }
            }
            // One row, so the composer stays short under a list on phones.
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton({
                    panel = !panel
                    if (panel) keyboard?.hide()
                }) { Icon(Icons.Default.Face, if (panel) "收起表情" else "表情") }
                OutlinedTextField(value, { if (it.text.length <= REPLY_LIMIT) value = it },
                    Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text(parent?.hint ?: "输入回复内容", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    minLines = 1, maxLines = if (panel) 3 else 5, interactionSource = typing)
                FilledTonalButton({ pending = value.text.trim() }, Modifier.padding(start = 8.dp),
                    enabled = length in 1..REPLY_LIMIT && pending == null) { Text("发送") }
            }
            if (length > REPLY_LIMIT - 100) Text("$length/$REPLY_LIMIT", Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (panel) {
                TextButton({ picking = true }, Modifier.padding(start = 8.dp)) { Text("插入内容") }
                EmotePanel({ value = insertAt(value, it) })
            }
        }
    }
    if (picking) ReplySearchDialog({ item -> value = insertAt(value, item.insertText); picking = false }, { picking = false })

    val text = pending
    if (text != null) {
        val preview = replyMessage(text, parent).trim().let { if (it.length > 200) it.take(200) + "…" else it }
        ConfirmWrite(if (parent == null) "发表评论？" else "回复 @${parent.name}？", preview, "发送",
            { pending = null }, {
                val result = app.accounts.scoped(active) { addReply(it, oid, type, text, parent) }
                result.saved?.let { MyReplies.record(app, it) }
                sent.set(result)
            }, {
                val result = sent.getAndSet(null)
                pending = null
                panel = false
                value = TextFieldValue()
                app.note("发送成功")
                onSent(result?.reply)
            })
    }
}

/**
 * 回复评论 as a bottom sheet: the composer answering [target]. Closes after a successful send.
 * The sheet keeps upstream's 640dp maximum width on wide screens.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplySheet(oid: Long, type: Int, target: ReplyTarget, onSent: (Reply?) -> Unit, dismiss: () -> Unit,
               open: Open? = null) {
    ModalBottomSheet(onDismissRequest = dismiss) {
        ReplyComposer(oid, type, target, { onSent(it); dismiss() }, Modifier.padding(bottom = 8.dp), open,
            onCancel = dismiss, autoFocus = true)
    }
}
