package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import java.util.concurrent.atomic.AtomicReference

@Composable
internal fun ReportDialog(reply: Boolean, author: String, close: () -> Unit,
                          submit: (SocialReport) -> Unit, done: (SocialReport) -> Unit) {
    val reasons = if (reply) replyReasons else postReasons
    var selected by remember { mutableStateOf<Int?>(null) }
    var desc by remember { mutableStateOf("") }
    var block by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<SocialReport?>(null) }
    val report = selected?.let { SocialReport(it, if (reply || it == 0) desc else "", block) }
    val title = if (reply) "举报评论" else "举报动态"
    val request = pending
    if (request != null) {
        ConfirmWrite("$title？", "$author · ${reasons[request.reason]}" +
            (if (request.block) "\n同时拉黑该用户" else "") + "\n" + request.detail.take(120),
            "确认举报", { pending = null }, { submit(request) }, { done(request) })
        return
    }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            ContentWidth(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().imePadding()) {
                    Heading(title, close) {
                        TextButton({ pending = report }, enabled = report?.valid(reply) == true) { Text("提交举报") }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                        Text("请选择举报的理由")
                        reasons.forEach { (id, reason) ->
                            Row(Modifier.fillMaxWidth().clickable { selected = id }.heightIn(min = 44.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected == id, null)
                                Text(reason + if (id == 0 || id == 22) " *" else "", Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                    if (reply || selected == 0) {
                        val required = selected == 0 || selected == 22
                        OutlinedTextField(desc, { desc = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            label = { Text(if (required) "补充说明（必填）" else "补充说明") }, maxLines = 3)
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.clickable { block = !block }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(block, { block = it })
                            Text("拉黑该用户")
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(close) { Text("取消") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DynamicManagement(active: Active, post: DynamicPost, open: Open, change: (DynamicPost) -> Unit,
                               remove: () -> Unit, extras: (@Composable (close: () -> Unit) -> Unit)? = null) {
    val app = LocalApp.current
    var menu by remember { mutableStateOf(false) }
    var privacy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    val own = post.ownedBy(active.profile.mid)
    val visibility = if (post.onlyMe) "所有用户可见" else "仅自己可见"
    Box {
        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, if (extras == null) "动态操作" else "更多") }
        DropdownMenu(menu, { menu = false }) {
            extras?.invoke { menu = false }
            if (own) {
                DropdownMenuItem({ Text("可见范围") }, { menu = false; privacy = true })
                if (post.editable) DropdownMenuItem({ Text("编辑动态") }, {
                    menu = false
                    open("dynamicCreate:edit:${post.id}")
                })
                DropdownMenuItem({ Text("删除动态") }, { menu = false; deleting = true })
            } else if (post.author.route != null) {
                DropdownMenuItem({ Text("举报动态") }, { menu = false; reporting = true })
            }
        }
    }
    if (privacy) ConfirmWrite("改为$visibility？", post.shareTitle, visibility, { privacy = false }, {
        app.accounts.scoped(active) { setPostPrivacy(it, post, !post.onlyMe) }
    }, {
        privacy = false
        change(post.copy(onlyMe = !post.onlyMe))
        app.note("已设为$visibility")
    })
    if (deleting) ConfirmWrite("确定删除该动态？", post.shareTitle, "确认删除", { deleting = false }, {
        app.accounts.scoped(active) { removePost(it, post) }
    }, {
        deleting = false
        app.note("动态已删除")
        remove()
    })
    val result = remember(post.id, active) { AtomicReference<PostReportResult>() }
    if (reporting) ReportDialog(false, post.author.name, { reporting = false }, { report ->
        result.set(app.accounts.scoped(active) { reportPost(it, post, report) })
    }, { reporting = false; app.note(result.get().message) })
}

@Composable
internal fun PollCard(post: DynamicPost, id: Long, open: Open) =
    PollCard(post.id, id, open, post.extra?.takeIf { it.kind == "投票" })

@Composable
internal fun PollCard(postId: String, id: Long, open: Open, extra: DynamicTarget?) {
    val active = signedIn()
    val app = LocalApp.current
    var showing by remember(postId, id, active) { mutableStateOf(false) }
    OutlinedButton({ showing = true }, Modifier.fillMaxWidth()) {
        Text(listOf("查看投票", extra?.title, extra?.info).filterNot { it.isNullOrBlank() }.joinToString(" · "))
    }
    if (showing) Dialog({ showing = false }) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(16.dp)) {
                Load(id to active, {
                    val data = if (active == null) app.api.guest { api(POLL_INFO, "vote_id" to id).obj("data") }
                    else app.socialRead(active) { signed(POLL_INFO, it, mapOf("vote_id" to id)) }
                    parsePoll(data, id)
                }) { poll ->
                    PollSheet(poll, postId, active) { showing = false; open(it) }
                }
                TextButton({ showing = false }, Modifier.align(Alignment.End)) { Text("关闭") }
            }
        }
    }
}

@Composable
private fun ColumnScope.PollSheet(initial: DynamicPoll, postId: String, active: Active?, open: Open) {
    val app = LocalApp.current
    var poll by remember { mutableStateOf(initial) }
    var choices by remember { mutableStateOf(initial.voted) }
    var anonymous by remember { mutableStateOf(false) }
    var ratio by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val result = remember { AtomicReference<DynamicPoll>() }
    val available = (postId.toLongOrNull() ?: 0) > 0
    val enabled = available && poll.open(System.currentTimeMillis() / 1000)
    val total = poll.options.sumOf { it.count }.coerceAtLeast(1)
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        Text(poll.title, style = MaterialTheme.typography.titleLarge)
        if (poll.description.isNotBlank()) Text(poll.description)
        Text("${poll.joined}人参与 · 最多选${poll.limit}项\n截止 ${dynTimeText(poll.deadline * 1000)}")
        if (active != null) FolloweeVotes(active, poll, open)
        poll.options.forEach { option ->
            val selected = option.index in choices
            Row(Modifier.fillMaxWidth().clickable(enabled = enabled) {
                choices = if (selected) choices - option.index
                    else (choices.toList() + option.index).takeLast(poll.limit).toSet()
            }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(selected, null, enabled = enabled)
                if (option.image.isNotEmpty()) AsyncImage(option.image, "选项图片", Modifier.size(64.dp))
                Text(option.text, Modifier.weight(1f).padding(8.dp))
                if (ratio || !enabled) Text("${option.count} 票 · ${option.count * 100 / total}%")
            }
        }
        if (enabled) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(ratio, { ratio = it })
                Text("显示比例")
                Checkbox(anonymous, { anonymous = it })
                Text("匿名")
            }
            if (active == null) TextButton({ open("login") }) { Text("登录后投票") }
            else Button({ confirm = true }, enabled = choices.isNotEmpty()) { Text("投票") }
        } else Text(when {
            poll.voted.isNotEmpty() -> "已投票"
            !available -> "仅展示投票结果，缺少关联动态"
            else -> "投票已截止"
        })
    }
    if (confirm && active != null) {
        val selected = choices
        ConfirmWrite(if (anonymous) "确认匿名投票？" else "确认投票？",
            poll.options.filter { it.index in selected }.joinToString("、") { it.text }.take(180),
            "确认投票", { confirm = false }, {
                result.set(app.accounts.scoped(active) { castVote(it, postId, poll, selected, anonymous) })
            }, {
                confirm = false
                poll = result.get()
                choices = poll.voted
            })
    }
}

@Composable
private fun FolloweeVotes(active: Active, poll: DynamicPoll, open: Open) {
    val app = LocalApp.current
    var show by remember(active, poll.id) { mutableStateOf(false) }
    TextButton({ show = true }) { Text("关注的人的投票") }
    if (show) AlertDialog({ show = false }, title = { Text("关注的人的投票") }, text = {
        Load(active to poll.id, { app.socialRead(active) { followeeVotes(it, poll) } }) { rows ->
            if (rows.isEmpty()) Text("暂无公开的投票记录")
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                rows.forEach { row ->
                    ListItem({ Text(row.user.name) }, supportingContent = { Text("投给了 " + row.choices) },
                        leadingContent = {
                            if (row.user.face.isNotBlank()) AsyncImage(row.user.face, null, Modifier.size(40.dp))
                        }, trailingContent = { Text(replyTime(row.time)) },
                        modifier = Modifier.clickable { row.user.route?.let { show = false; open(it) } })
                }
            }
        }
    }, confirmButton = { TextButton({ show = false }) { Text("返回投票") } })
}
