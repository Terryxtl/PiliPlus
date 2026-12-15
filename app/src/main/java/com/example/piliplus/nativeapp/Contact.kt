package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

// Module J2. Upstream lib/pages/contact (通讯录: 我的关注, 我的粉丝, search) and lib/pages/share (SharePanel:
// recent conversations, a note of up to 100 characters, 发送). Here both are one page for
// "share:<kind>:<id>". Sending is a write: it happens only after 发送 and a confirmation dialog, once.

private val contactTabs = listOf("最近私信", "我的关注", "我的粉丝")

private class ContactPager {
    var users by mutableStateOf(emptyList<ContactUser>())
    var page = 1
    var more by mutableStateOf(true)
    var loading by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

/** The outcome of one confirmed send: how many recipients got the share, and who did not. */
internal class ShareReport(val sent: List<ContactUser>, val failed: List<ContactUser>)

/**
 * Sends [content] to every user in [to], one after another, never retrying. An expired login stops at once.
 * When every send failed, the last error is thrown so the confirmation dialog shows it.
 */
internal fun AccountApi.shareToAll(session: Session, key: String, to: List<ContactUser>, content: ShareContent,
                                   message: String): ShareReport {
    val devId = newPmDeviceId()
    val sent = mutableListOf<ContactUser>()
    val failed = mutableListOf<ContactUser>()
    var last: Exception? = null
    for (user in to) {
        try {
            shareToContact(session, key, user.mid, content, message, devId)
            sent += user
        } catch (e: Expired) {
            throw e
        } catch (e: Exception) {
            failed += user
            last = e
        }
    }
    if (sent.isEmpty() && last != null) throw last
    return ShareReport(sent, failed)
}

/** "share:<kind>:<id>": pick contacts and share a video, dynamic or 专栏 to them as a private message. */
@Composable
fun ContactPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val target = parseShareRoute(route)
    Column(Modifier.fillMaxSize()) {
        Heading("分享给联系人", back)
        when {
            active == null -> Text("请先登录", Modifier.padding(16.dp))
            target == null -> Text("无效的分享内容", Modifier.padding(16.dp))
            else -> key(active, target) {
                Load(target, { app.api.guest { shareContent(target) } }) { content ->
                    ContactShare(active, target, content, open, back)
                }
            }
        }
    }
}

@Composable
private fun ContactShare(active: Active, target: ShareTarget, content: ShareContent, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val layout = rememberWindowLayout()
    val selected = remember { mutableStateMapOf<Long, ContactUser>() }
    // Selection order, so the chips and the confirmation list keep the order the user picked in.
    val order = remember { mutableStateListOf<Long>() }
    var message by rememberSaveable { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val report = remember { AtomicReference<ShareReport?>(null) }
    val toggle: (ContactUser) -> Unit = { user ->
        if (selected.remove(user.mid) != null) order.remove(user.mid)
        else { selected[user.mid] = user; order.add(user.mid) }
    }
    val chosen = order.mapNotNull { selected[it] }
    val summary = @Composable {
        Text("分享${target.kind.label}：${content.display}", maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall)
        if (content.author.isNotBlank()) Text("UP：${content.author}", maxLines = 1,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val composer = @Composable {
        if (chosen.isEmpty()) Text("选择要分享的联系人，可多选", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            chosen.forEach { user ->
                InputChip(true, { toggle(user) }, { Text(user.name, maxLines = 1) },
                    trailingIcon = { Icon(Icons.Default.Close, "取消选择${user.name}", Modifier.size(16.dp)) })
            }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(message, { message = it.take(SHARE_MESSAGE_LIMIT) }, Modifier.weight(1f),
                placeholder = { Text("说说你的想法吧...") }, maxLines = 2,
                supportingText = { Text("${message.length}/$SHARE_MESSAGE_LIMIT") })
            Button({
                if (chosen.isEmpty()) status = "请选择分享的用户" else { status = null; confirming = true }
            }) { Text("发送") }
        }
    }
    if (layout.twoPane) Row(Modifier.fillMaxSize()) {
        ContactPicker(active, selected.keys, toggle, Modifier.weight(.58f).fillMaxHeight())
        VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        Column(Modifier.weight(.42f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            summary()
            composer()
        }
    } else Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { summary() }
        ContactPicker(active, selected.keys, toggle, Modifier.weight(1f).fillMaxWidth())
        HorizontalDivider()
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            composer()
        }
    }
    if (confirming) {
        val names = chosen.joinToString("、") { it.name }
        val note = message.take(SHARE_MESSAGE_LIMIT)
        ConfirmWrite("分享给 ${chosen.size} 位联系人？",
            "将以私信发送「${content.display}」给：$names" + (if (note.isNotBlank()) "\n附言：$note" else ""),
            "确认发送", { confirming = false }, {
                report.set(null)
                report.set(app.accounts.scoped(active) {
                    shareToAll(it, active.profile.webKey, chosen, content, note)
                })
            }, {
                confirming = false
                val result = report.getAndSet(null)
                if (result == null || result.failed.isEmpty()) {
                    app.note("分享成功")
                    back()
                } else {
                    // Keep the failed recipients selected and the note, so the user can try them again.
                    result.sent.forEach { user -> selected.remove(user.mid); order.remove(user.mid) }
                    status = shareOutcome(result.sent.size, result.failed.size) + "：" +
                        result.failed.joinToString("、") { it.name }
                }
            })
    }
}

@Composable
private fun ContactPicker(active: Active, selected: Set<Long>, toggle: (ContactUser) -> Unit, modifier: Modifier) {
    val app = LocalApp.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf<String?>(null) }
    Column(modifier) {
        HorizontalDivider()
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it.take(32) }, Modifier.weight(1f), singleLine = true,
                placeholder = { Text("搜索我的关注") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { searching = query.trim().ifEmpty { null } }))
            IconButton({ searching = query.trim().ifEmpty { null } }) { Icon(Icons.Default.Search, "搜索联系人") }
            if (searching != null) IconButton({ searching = null; query = "" }) { Icon(Icons.Default.Close, "清除搜索") }
        }
        if (searching == null) Choices(contactTabs, tab) { tab = it }
        else Text("“$searching”的搜索结果", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall)
        val mode = searching
        key(active, tab, mode) {
            val pager = remember { ContactPager() }
            val scope = rememberCoroutineScope()
            fun load() {
                if (pager.loading || !pager.more) return
                pager.loading = true
                pager.error = null
                val page = pager.page
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            app.accounts.scoped(active) {
                                when {
                                    mode != null -> searchContacts(it, mode, page)
                                    tab == 0 -> ContactList(recentContacts(it, active.profile.webKey), false)
                                    tab == 1 -> contactFollowings(it, page)
                                    else -> contactFans(it, page)
                                }
                            }
                        }
                        val merged = (pager.users + result.users).distinctBy { it.mid }
                        pager.more = result.more && merged.size > pager.users.size
                        pager.users = merged
                        pager.page = page + 1
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        pager.error = e.readable()
                    } finally {
                        pager.loading = false
                        pager.loaded = true
                    }
                }
            }
            LaunchedEffect(Unit) { load() }
            LazyColumn(Modifier.fillMaxSize()) {
                items(pager.users, key = { it.mid }) { user ->
                    val checked = user.mid in selected
                    ListItem({ Text(user.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        Modifier.clickable { toggle(user) },
                        supportingContent = { Text("UID ${user.mid}") },
                        leadingContent = {
                            val avatar = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
                            if (user.face.isNotEmpty()) AsyncImage(user.face, null, avatar, contentScale = ContentScale.Crop)
                            else Box(avatar)
                        },
                        trailingContent = { Checkbox(checked, null) })
                }
                item {
                    val error = pager.error
                    when {
                        pager.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != null -> Failure(error) { load() }
                        pager.loaded && pager.users.isEmpty() -> Text(if (mode != null) "没有找到匹配的关注" else "暂无联系人",
                            Modifier.padding(16.dp))
                        pager.more && pager.loaded -> TextButton({ load() }, Modifier.fillMaxWidth()) { Text("加载更多") }
                    }
                }
            }
        }
    }
}
