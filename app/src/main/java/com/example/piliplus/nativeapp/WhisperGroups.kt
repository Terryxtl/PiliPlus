package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// SessionPageType.GROUP is 5 in app/im/v1, distinct from both web get_sessions (3)
// and the receiver_type of a group message (2). Never target the same-numbered private user.
internal enum class GroupAction(val title: String, val rpc: InboxAudioRpc, val wholeList: Boolean = false) {
    PIN("置顶群聊", InboxAudioRpc.PIN),
    UNPIN("取消群聊置顶", InboxAudioRpc.UNPIN),
    READ("标记群聊已读", InboxAudioRpc.CLEAR),
    READ_ALL("全部群聊标为已读", InboxAudioRpc.CLEAR, true),
    DELETE_ALL("清空群聊列表", InboxAudioRpc.DELETE_LIST, true)
}

internal fun AccountApi.manageGroup(session: Session, action: GroupAction, row: WhisperThread?) {
    require(action.wholeList == (row == null))
    val request = ImProto()
    if (action.wholeList) request.number(1, 5)
    else {
        require(row != null && row.group && row.talker > 0)
        val id = ImProto().data(2, ImProto().number(1, row.talker).bytes()).bytes()
        if (action == GroupAction.READ) request.number(1, 5).data(2, id)
        else request.data(1, id)
    }
    val result = inboxAudio(session, action.rpc, request.bytes())
    if (action == GroupAction.PIN && result.number(2) != 0L) throw AccountFailure("服务未能置顶该群聊")
}

internal fun List<WhisperThread>.groupResult(action: GroupAction, id: Long?): List<WhisperThread> {
    if (action == GroupAction.DELETE_ALL) return filterNot { it.group }
    val rows = map { row ->
        if (!row.group || (!action.wholeList && row.talker != id)) row
        else when (action) {
            GroupAction.PIN, GroupAction.UNPIN -> row.copy(pinned = action == GroupAction.PIN)
            else -> row.copy(unread = 0)
        }
    }
    return if (action == GroupAction.PIN) rows.sortedByDescending { it.group && it.talker == id } else rows
}

@Composable
internal fun GroupActions(active: Active, page: WhisperPage<WhisperThread, Long>, row: WhisperThread?,
                          open: Open, deleted: () -> Unit) {
    val app = LocalApp.current
    var menu by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<GroupAction?>(null) }
    Box {
        IconButton({ menu = true }, enabled = !page.busy) {
            Icon(Icons.Default.MoreVert, if (row == null) "管理群聊列表" else "管理群聊 ${row.name}")
        }
        DropdownMenu(menu, { menu = false }) {
            if (!active.session.canUseApp()) DropdownMenuItem({ Text("客户端登录后管理群聊") },
                { menu = false; open("login") })
            else {
                val actions = if (row == null) listOf(GroupAction.READ_ALL, GroupAction.DELETE_ALL)
                    else listOfNotNull(if (row.pinned) GroupAction.UNPIN else GroupAction.PIN,
                        GroupAction.READ.takeIf { row.unread > 0 })
                actions.forEach { action ->
                    DropdownMenuItem({ Text(action.title) }, { menu = false; ask = action })
                }
            }
        }
    }
    ask?.let { action ->
        val detail = when (action) {
            GroupAction.DELETE_ALL -> "将删除账号下的全部应援团会话列表，包括未加载的会话。此操作无法撤销。"
            GroupAction.READ_ALL -> "包括未加载的应援团会话"
            else -> "${row?.name} · 群号 ${row?.talker}"
        }
        ConfirmWrite("${action.title}？", detail, "确定", { ask = null }, {
            app.accounts.scoped(active) { manageGroup(it, action, row) }
        }) {
            ask = null
            page.rows = page.rows.groupResult(action, row?.talker)
            if (action == GroupAction.DELETE_ALL) {
                page.next = null
                deleted()
            }
            app.note("${action.title}成功")
        }
    }
}

@Composable
internal fun GroupAuthors(active: Active, messages: List<WhisperMessage>, open: Open) {
    val accounts = LocalApp.current.accounts
    var show by remember { mutableStateOf(false) }
    IconButton({ show = true }) { Icon(Icons.Default.Person, "查看群聊发言人") }
    if (!show) return
    val ids = remember(messages) { messages.filter { !it.recalled && it.type != 18 }.map { it.sender }
        .filter { it > 0 }.distinct().take(50) }
    AlertDialog({ show = false }, title = { Text("最近发言人") }, text = {
        if (ids.isEmpty()) Text("暂无发言记录")
        else Load(ids, { accounts.scoped(active) { whisperUsers(it, ids) } }) { users ->
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(ids, key = { it }) { mid ->
                    val user = users[mid]
                    ListItem({ Text(user?.name?.ifBlank { null } ?: "UID $mid") },
                        Modifier.clickable { show = false; open("user:$mid") },
                        supportingContent = { if (user != null) Text("UID $mid") },
                        leadingContent = { WhisperAvatar(user?.face?.whisperCdn().orEmpty()) })
                }
            }
        }
    }, confirmButton = { TextButton({ show = false }) { Text("关闭") } })
}
