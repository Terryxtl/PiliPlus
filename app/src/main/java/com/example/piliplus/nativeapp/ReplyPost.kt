package com.example.piliplus.nativeapp

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Upstream: lib/pages/video/reply_new (ReplyPage, the comment composer with 表情 and @) and the send in
// VideoHttp.replyAdd. Pictures are uploaded only once the sender confirms.

/** [value] with [piece] replacing the selection, the cursor after it; unchanged when it would pass [limit]. */
internal fun insertAt(value: TextFieldValue, piece: String, limit: Int = REPLY_LIMIT): TextFieldValue {
    val start = minOf(value.selection.start, value.selection.end).coerceIn(0, value.text.length)
    val end = maxOf(value.selection.start, value.selection.end).coerceIn(0, value.text.length)
    val text = value.text.replaceRange(start, end, piece)
    if (text.length > limit) return value
    return TextFieldValue(text, TextRange(start + piece.length))
}

/**
 * Comment composer: one row with 表情 ([EmotePanel]), the text field and 发送.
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
    key(oid, type, parent, active.profile.mid) {
        SignedReplyComposer(active, oid, type, parent, onSent, modifier, onCancel, autoFocus)
    }
}

@Composable
private fun SignedReplyComposer(active: Active, oid: Long, type: Int, parent: ReplyTarget?, onSent: (Reply?) -> Unit,
                                modifier: Modifier, onCancel: (() -> Unit)?, autoFocus: Boolean) {
    val app = LocalApp.current
    val colors = MaterialTheme.colorScheme
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var images by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    // Frames stay in memory. Never put them in a Bundle, the gallery or a cache file.
    var frames by remember { mutableStateOf(listOf<ByteArray>()) }
    val source = LocalReplyFrames.current.takeIf { type == 1 }
    val capture = source?.capture.takeIf { parent == null }
    val position = source?.position
    var capturing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var formulas by rememberSaveable(stateSaver = FormulaSaver) { mutableStateOf(emptyList<FormulaSpan>()) }
    fun edit(next: TextFieldValue) {
        if (next.text.length > REPLY_LIMIT) return
        formulas = formulas.afterEdit(value.text, next.text)
        value = next
    }
    fun toggleFormula() {
        val result = if (formulas.isEmpty()) replyFormula(value.text)
            else ReplyFormula(formulas.restoreFormulas(value.text), emptyList(), emptyList())
        if (result.text.length > REPLY_LIMIT) {
            app.note("评论不能超过 $REPLY_LIMIT 字")
            return
        }
        if (result.warnings.isNotEmpty()) app.note("公式未能识别，已保留原文：" + result.warnings.joinToString("、").take(80))
        else if (result.spans.isEmpty() && formulas.isEmpty()) app.note("未发现用 $ 括起的公式")
        value = TextFieldValue(result.text, TextRange(result.text.length))
        formulas = result.spans
    }
    var sync by rememberSaveable { mutableStateOf(false) }
    var mentioning by remember { mutableStateOf(false) }
    var handles by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(DYN_PIC_LIMIT)) { selected ->
        val merged = (images + selected).distinct()
        if (merged.size + frames.size > DYN_PIC_LIMIT) app.note("最多选择$DYN_PIC_LIMIT 张图片")
        images = ArrayList(merged.take(DYN_PIC_LIMIT - frames.size))
    }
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
            if (images.isNotEmpty() || frames.isNotEmpty()) DynImageStrip(images + frames, { i ->
                if (i < images.size) images = ArrayList(images.filterIndexed { n, _ -> n != i })
                else frames = frames.filterIndexed { n, _ -> n + images.size != i }
            }) {}
            if (sync && !panel) Text("将同步到动态", Modifier.padding(start = 12.dp), color = colors.primary)
            // One row, so the composer stays short under a list on phones.
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton({
                    panel = !panel
                    if (panel) keyboard?.hide()
                }) { Icon(Icons.Default.Face, if (panel) "收起表情" else "表情") }
                OutlinedTextField(value, ::edit,
                    Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text(parent?.hint ?: "输入回复内容", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    minLines = 1, maxLines = if (panel) 3 else 5, interactionSource = typing)
                FilledTonalButton({ pending = value.text.trim() }, Modifier.padding(start = 8.dp),
                    enabled = (length in 1..REPLY_LIMIT || images.isNotEmpty() || frames.isNotEmpty()) &&
                        !capturing && pending == null) { Text("发送") }
            }
            if (length > REPLY_LIMIT - 100) Text("$length/$REPLY_LIMIT", Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (panel) {
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ picking = true }) { Text("插入内容") }
                    if (parent == null) TextButton({
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, enabled = images.size + frames.size < DYN_PIC_LIMIT && !capturing) { Text("图片") }
                    TextButton({ mentioning = true }) { Text("@用户") }
                    FilterChip(sync, { sync = !sync }, { Text("转到动态") })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(::toggleFormula) { Text(if (formulas.isEmpty()) "公式" else "还原公式") }
                    if (capture != null) TextButton({
                        if (!capturing) {
                            capturing = true
                            scope.launch {
                                try {
                                    val bytes = capture()
                                    if (frames.sumOf { it.size.toLong() } + bytes.size > DYN_PIC_MAX_BYTES)
                                        app.note("截图总大小超过 20 MB，请移除部分截图")
                                    else if (images.size + frames.size < DYN_PIC_LIMIT) frames = frames + listOf(bytes)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    app.note(e.readable())
                                } finally {
                                    capturing = false
                                }
                            }
                        }
                    }, enabled = images.size + frames.size < DYN_PIC_LIMIT && !capturing) {
                        Text(if (capturing) "截图中…" else "视频截图")
                    }
                    if (position != null) TextButton({
                        val ms = position()
                        if (ms == null) app.note("播放器尚未就绪")
                        else edit(insertAt(value, " " + clock(ms / 1000) + " "))
                    }) { Text("视频进度") }
                }
                EmotePanel({ edit(insertAt(value, it)) })
            }
        }
    }
    if (picking) ReplySearchDialog({ item -> edit(insertAt(value, item.insertText)); picking = false }, { picking = false })

    if (mentioning) Dialog({ mentioning = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            ContentWidth(Modifier.fillMaxSize()) {
                DynMentionPicker(active, { mentioning = false }, Modifier.fillMaxSize()) { users ->
                    val inserted = insertAt(value, users.joinToString("") { "@${it.name} " })
                    if (inserted == value) app.note("评论不能超过 $REPLY_LIMIT 字")
                    else {
                        edit(inserted)
                        handles = ArrayList((handles + users.map { "${it.uid}:${it.name}" }).distinct())
                    }
                    mentioning = false
                }
            }
        }
    }
    val text = pending
    if (text != null) {
        val preview = replyMessage(text, parent).trim().let { if (it.length > 200) it.take(200) + "…" else it }
        val picked = images.toList()
        val screenshots = frames
        val count = picked.size + screenshots.size
        val extras = ReplyExtras(replyMentions(text, handles.map {
            DynMentionUser(it.substringBefore(':'), it.substringAfter(':'))
        }), sync = sync)
        val summary = preview + (if (count == 0) "" else "\n确认后上传 $count 张图片") +
            (if (sync) "\n同时转到动态" else "")
        ConfirmWrite(if (parent == null) "发表评论？" else "回复 @${parent.name}？", summary, "发送",
            { pending = null }, {
                val pictures = picked.map { uri ->
                    val (bytes, mime) = readPickedImage(app, uri)
                    app.accounts.scoped(active) { uploadDynamicPicture(app.mediaClient, it, bytes, mime) }
                } + screenshots.map { bytes ->
                    app.accounts.scoped(active) { uploadDynamicPicture(app.mediaClient, it, bytes, replyFrameMime(bytes)) }
                }
                val result = app.accounts.scoped(active) { addReply(it, oid, type, text, parent, extras.copy(pictures = pictures)) }
                if (AppSettings.record.read(app.prefs)) result.saved?.let { saved ->
                    MyReplies.record(app, if (saved.root == 0L && parent != null) saved.copy(root = parent.root) else saved)
                }
                sent.set(result)
            }, {
                val result = sent.getAndSet(null)
                pending = null
                panel = false
                value = TextFieldValue()
                images = arrayListOf()
                frames = emptyList()
                formulas = emptyList()
                handles = arrayListOf()
                sync = false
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
