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

internal data class GroupProfile(val owner: Long, val notice: String, val room: Long, val medal: String)

private fun AccountApi.joinedGroups(session: Session) =
    signed("/link_group/v1/member/my_groups", session, host = "https://api.vc.bilibili.com").list("list")

internal fun AccountApi.myGroup(session: Session, id: Long): GroupProfile {
    require(id > 0)
    val group = joinedGroups(session).singleOrNull { it.str("group_id").toLongOrNull() == id }
        ?: throw AccountFailure("未在已加入的应援团中找到此群")
    val owner = group.str("owner_uid").toLongOrNull()?.takeIf { it > 0 }
        ?: throw AccountFailure("未返回有效的群主信息")
    return GroupProfile(owner, group.str("group_notice"), group.optLong("room_id"), group.str("fans_medal_name"))
}

@Composable
internal fun GroupAuthors(active: Active, group: Long, chat: WhisperPage<WhisperMessage, Long>, open: Open,
                          fetch: (Boolean) -> Unit) {
    val accounts = LocalApp.current.accounts
    var show by remember { mutableStateOf(false) }
    IconButton({ show = true }) { Icon(Icons.Default.Person, "查看群聊发言人") }
    if (!show) return
    // Only observed participants. Earlier pages reuse the chat's filtered history without an extra ack.
    val ids = remember(chat.rows) { chat.rows.filter { !it.recalled && !it.notice }.map { it.sender }
        .filter { it > 0 }.distinct() }
    var profile by remember { mutableStateOf<GroupProfile?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var limit by remember { mutableIntStateOf(20) }
    val people = remember { mutableStateMapOf<Long, WhisperUser>() }
    val visible = remember(ids, limit) { ids.take(limit) }
    var nameError by remember { mutableStateOf(false) }
    LaunchedEffect(group, attempt) {
        problem = null
        profile = null
        try {
            profile = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                accounts.inboxRequest(active) { myGroup(it, group) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { problem = e.readable() }
    }
    LaunchedEffect(visible, attempt) {
        nameError = false
        try {
            for (batch in visible.filterNot(people::containsKey).chunked(20)) {
                people.putAll(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    accounts.inboxRequest(active) { whisperUsers(it, batch) }.filterKeys { it in batch }
                })
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { nameError = true }
    }
    fun go(route: String) { show = false; open(route) }
    AlertDialog({ show = false }, title = { Text("群资料 · $group") }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            item {
                profile?.let { info ->
                    TextButton({ go("user:${info.owner}") }) {
                        Text(if (info.owner == active.profile.mid) "我是群主" else "群主 · UID ${info.owner}")
                    }
                    if (info.medal.isNotBlank()) Text("粉丝勋章 · ${info.medal}")
                    if (info.room > 0) TextButton({ go("live:${info.room}") }) { Text("进入直播间") }
                    Text("群公告", style = MaterialTheme.typography.titleSmall)
                    Text(info.notice.ifBlank { "暂无公告" })
                }
                problem?.let { TextButton({ attempt++ }) { Text("$it · 重试") } }
                HorizontalDivider()
                Text("最近发言人 · 已找到 ${ids.size} 人", style = MaterialTheme.typography.titleSmall)
                Text("仅统计已加载的群聊记录", style = MaterialTheme.typography.bodySmall)
                if (nameError) TextButton({ attempt++ }) { Text("昵称加载失败 · 重试") }
            }
            items(visible, key = { it }) { mid ->
                val user = people[mid]
                ListItem({ Text(user?.name?.ifBlank { null } ?: "UID $mid") },
                    Modifier.clickable { go("user:$mid") },
                    supportingContent = {
                        Text(listOfNotNull(if (mid == profile?.owner) "群主" else null,
                            if (mid == active.profile.mid) "我" else null, "UID $mid").joinToString(" · "))
                    }, leadingContent = { WhisperAvatar(user?.face?.whisperCdn().orEmpty()) })
            }
            item {
                when {
                    limit < ids.size -> TextButton({ limit += 20 }) { Text("更多发言人") }
                    chat.busy -> LinearProgressIndicator()
                    chat.error != null -> Failure(chat.error!!) { fetch(chat.reset) }
                    chat.next != null -> TextButton({ fetch(false) }) { Text("从更早的记录查找") }
                    ids.isEmpty() -> Text("暂无发言记录")
                }
            }
        }
    }, confirmButton = { TextButton({ show = false }) { Text("关闭") } })
}

// Group management events describe history, not current membership or permission to perform an action.
// Keep them distinct from participants' messages, even when sender_uid is present.
internal fun groupEvent(type: Int): String? = when (type) {
    101 -> "群成员有变动"
    102 -> "群状态已变更"
    103 -> "群动态已更新"
    104 -> "群列表已更新"
    106, 116 -> "群资料已更新"
    107, 117 -> "群成员角色已变更"
    201, 304 -> "群已解散"
    202, 301 -> "有成员加入群聊"
    203, 302 -> "有成员退出群聊"
    204 -> "群管理员已被解除职务"
    205, 206 -> "有成员被移出群聊"
    207 -> "已任命群管理员"
    208, 305 -> "群聊已创建"
    212 -> "收到入群申请"
    213 -> "管理员已同意入群申请"
    303 -> "群已冻结"
    else -> null
}

private data class GroupNotice(val seq: Long, val label: String, val time: String, val group: Long?)
private data class OwnedGroup(val id: Long, val name: String, val notice: String, val room: Long)

private fun AccountApi.groupFeed(session: Session, cursor: Long?): Pair<List<GroupNotice>, Long?> {
    val request = ImProto().number(1, cursor ?: 0L).number(2, 20)
    val result = inboxAudio(session, InboxAudioRpc.GROUP_FEED, request.bytes())
    val rows = result.all(1).mapNotNull { raw ->
        val message = ImFields(raw)
        val seq = message.number(7)
        if (seq <= 0L || message.number(13) != 0L) return@mapNotNull null
        val label = groupEvent(message.number(5).toInt()) ?: "应援团通知"
        val group = message.number(3).takeIf { it > 0 && message.number(2) == 2L }
        GroupNotice(seq, label, whisperStamp(message.number(8)), group)
    }
    return rows to result.number(3).takeIf { it > 0 && result.number(2) == 1L }
}

@Composable
internal fun GroupAssistant(active: Active, open: Open, leave: () -> Unit) {
    val accounts = LocalApp.current.accounts
    var owned by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    WhisperSecureWindow()
    androidx.activity.compose.BackHandler(onBack = leave)
    Column {
        Heading("应援团助手", leave) { TextButton({ refresh++ }) { Text("刷新") } }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            FilterChip(!owned, { owned = false }, { Text("管理通知") })
            FilterChip(owned, { owned = true }, { Text("我是群主") })
        }
        if (owned) {
            Load(refresh, {
                accounts.inboxRequest(active) { session ->
                    joinedGroups(session).groupBy { it.str("group_id").toLongOrNull() }.mapNotNull { (id, rows) ->
                        val group = rows.singleOrNull() ?: return@mapNotNull null
                        if (id == null || id <= 0 || group.str("owner_uid").toLongOrNull() != active.profile.mid)
                            return@mapNotNull null
                        OwnedGroup(id, group.str("group_name"), group.str("group_notice"), group.optLong("room_id"))
                    }
                }
            }) { groups ->
                LazyColumn {
                    if (groups.isEmpty()) item { Text("已加入列表中没有你担任群主的应援团", Modifier.padding(16.dp)) }
                    items(groups, key = { it.id }) { group ->
                        ListItem({ Text(group.name.ifBlank { "应援团" }) },
                            overlineContent = { Text("群号 ${group.id}") },
                            supportingContent = { Text(group.notice.ifBlank { "暂无公告" }) },
                            trailingContent = {
                                if (group.room > 0) TextButton({ open("live:${group.room}") }) { Text("直播间") }
                            })
                    }
                }
            }
        } else key(refresh) {
            val page = remember { WhisperPage<GroupNotice, Long>() }
            val scope = rememberCoroutineScope()
            fun fetch(reset: Boolean) = scope.whisperFetch(page, reset, { it.seq }) { cursor ->
                accounts.inboxRequest(active) { groupFeed(it, cursor) }
            }
            LaunchedEffect(Unit) { fetch(true) }
            Load(refresh, {
                accounts.inboxRequest(active) { inboxAudio(it, InboxAudioRpc.GROUP_UNREAD, byteArrayOf()).number(1) }
            }) { Text("群消息未读 · $it", Modifier.padding(16.dp)) }
            LazyColumn {
                items(page.rows, key = { it.seq }) { row ->
                    ListItem({ Text(row.label) }, supportingContent = {
                        Text(listOfNotNull(row.group?.let { "群号 $it" }, row.time.ifBlank { null }).joinToString(" · "))
                    })
                }
                item { WhisperFooter(page, "暂无管理通知", ::fetch) }
            }
        }
    }
}
