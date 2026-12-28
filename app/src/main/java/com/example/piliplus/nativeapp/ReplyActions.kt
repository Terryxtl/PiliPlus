package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ReplyActions(
    val oid: Long, val type: Int, val owner: Long, val active: Active?,
    val locate: (Reply) -> Unit, val completed: (Reply, ReplyOperation) -> Unit,
)

internal val LocalReplyActions = staticCompositionLocalOf<ReplyActions> { error("Missing comment area") }

@Composable
internal fun ReplyMenu(reply: Reply, main: Boolean, translated: String?, show: (String?) -> Unit) {
    val area = LocalReplyActions.current
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val active = area.active
    val account = active?.profile?.mid
    val owner = account == area.owner && area.owner > 0
    val mine = account != null && reply.mid.toLongOrNull() == account
    var expanded by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ReplyOperation?>(null) }
    var cached by remember { mutableStateOf<String?>(null) }
    var translating by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun translate() {
        if (translating) return
        failure = null
        translating = true
        scope.launch {
            try {
                cached = withContext(Dispatchers.IO) { translateReply(app.mediaClient, area.oid, area.type, reply.id) }
                show(cached)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.readable()
            } finally {
                translating = false
            }
        }
    }

    Box {
        IconButton({ expanded = true }) { Icon(Icons.Default.MoreVert, "评论操作 ${reply.id}") }
        DropdownMenu(expanded, { expanded = false }) {
            if (reply.message.isNotBlank()) DropdownMenuItem({
                Text(if (translated != null) "原文" else if (translating) "翻译中…" else "翻译")
            }, {
                expanded = false
                when {
                    translated != null -> show(null)
                    cached != null -> show(cached)
                    else -> translate()
                }
            }, enabled = !translating)
            if (!main) DropdownMenuItem({ Text("定位主评论") }, { expanded = false; area.locate(reply) })
            if (active != null) {
                val operations = buildList {
                    if (owner && main && reply.root == 0L)
                        add(if (reply.pinned) ReplyOperation.UNPIN else ReplyOperation.PIN)
                    if (mine || owner) add(ReplyOperation.REMOVE)
                    if (!mine) add(ReplyOperation.REPORT)
                }
                operations.forEach { op ->
                    DropdownMenuItem({ Text(op.label) }, { expanded = false; pending = op })
                }
            }
        }
    }
    failure?.let { error ->
        AlertDialog({ failure = null }, title = { Text("翻译失败") }, text = { Text(error) },
            confirmButton = { TextButton({ translate() }) { Text("重试") } },
            dismissButton = { TextButton({ failure = null }) { Text("取消") } })
    }
    val op = pending
    if (active != null && op != null) {
        val done = {
            pending = null
            area.completed(reply, op)
            app.note("${op.label}成功")
        }
        if (op == ReplyOperation.REPORT) ReportDialog(true, reply.author, { pending = null }, { report ->
            app.accounts.scoped(active) { manageReply(it, area.oid, area.type, reply, op, report) }
        }, done)
        else ConfirmWrite("${op.label}？", reply.author + "\n" + reply.message.take(140), "确定", { pending = null }, {
            app.accounts.scoped(active) { manageReply(it, area.oid, area.type, reply, op) }
            if (op == ReplyOperation.REMOVE) MyReplies.remove(app, reply.id)
        }, done)
    }
}
