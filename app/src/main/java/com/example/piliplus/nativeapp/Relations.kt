package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Relations (H1): upstream lib/pages/fan, blacklist, follow_type (follow_same, followed),
// group_panel and follow_tag_sort, plus the group tabs of lib/pages/follow.

enum class RelationKind { FANS, FOLLOWINGS, SAME, FOLLOWED }

/** Parses `fans`, `fans:<mid>`, `followings:<mid>`, `followSame:<mid>` and `followed:<mid>`. mid null means "me". */
internal fun relationRoute(screen: String): Pair<RelationKind, Long?>? {
    val kind = when (screen.substringBefore(':')) {
        "fans" -> RelationKind.FANS
        "followings" -> RelationKind.FOLLOWINGS
        "followSame" -> RelationKind.SAME
        "followed" -> RelationKind.FOLLOWED
        else -> return null
    }
    if (':' !in screen) return if (kind == RelationKind.FANS || kind == RelationKind.FOLLOWINGS) kind to null else null
    val mid = screen.substringAfter(':').toLongOrNull()?.takeIf { it > 0 } ?: return null
    return kind to mid
}

@Composable
private fun SignInNeeded(open: Open) {
    Column(Modifier.padding(16.dp)) {
        Text("请先登录")
        TextButton({ open("login") }) { Text("扫码登录") }
    }
}

@Composable
internal fun RelationRow(user: RelationUser, open: Open, trailing: @Composable () -> Unit = {}) {
    ListItem({ Text(user.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        Modifier.clickable { open(user.route) },
        supportingContent = {
            val line = listOf(user.sign, user.info).filter { it.isNotBlank() }.joinToString(" · ")
            if (line.isNotEmpty()) Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                if (user.face.isNotEmpty()) AsyncImage(user.face, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                else Icon(Icons.Default.Person, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        trailingContent = trailing)
}

/**
 * A paged user list with "加载更多". [action] draws a trailing control for a row; its second
 * argument drops that row after a confirmed write succeeded.
 */
@Composable
private fun PagedUsers(
    id: Any,
    fetch: suspend (Int) -> RelationPage,
    empty: String,
    open: Open,
    modifier: Modifier = Modifier,
    onTotal: (Int) -> Unit = {},
    header: LazyListScope.() -> Unit = {},
    action: (@Composable (RelationUser, () -> Unit) -> Unit)? = null,
) {
    key(id) {
        var users by remember { mutableStateOf(emptyList<RelationUser>()) }
        var page by remember { mutableIntStateOf(1) }
        var more by remember { mutableStateOf(true) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var count by remember { mutableIntStateOf(0) }
        LaunchedEffect(count) {
            if (!more) return@LaunchedEffect
            // Keep the page and loading flag on the same Android looper as the lazy list.
            withContext(Dispatchers.Main.immediate) {
                val result: Result<RelationPage> = withContext(Dispatchers.IO) {
                    try { Result.success(fetch(page)) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
                }
                result.onSuccess {
                    users = (users + it.users).distinctBy(RelationUser::mid)
                    more = it.more
                    page++
                    if (it.total >= 0) onTotal(it.total)
                }.onFailure { error = it.readable() }
                loading = false
            }
        }
        val visibleUsers = users
        LazyColumn(modifier) {
            header()
            items(visibleUsers, key = { it.mid }) { user ->
                RelationRow(user, open) { action?.invoke(user) { users = users.filter { it.mid != user.mid } } }
            }
            item {
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    error != null -> Failure(error!!) { loading = true; error = null; count++ }
                    visibleUsers.isEmpty() -> Text(empty, Modifier.padding(16.dp))
                    more -> TextButton({ loading = true; count++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                }
            }
        }
    }
}

/** Fans, followings, 共同关注 and "我关注的人也关注了TA" lists. */
@Composable
fun RelationListPage(screen: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val route = relationRoute(screen)
    if (route == null) {
        Column { Heading("用户关系", back); Text("无效的用户", Modifier.padding(16.dp)) }
        return
    }
    val (kind, given) = route
    val mid = given ?: active?.profile?.mid
    val owner = active != null && mid == active.profile.mid
    val needsAccount = given == null || kind == RelationKind.SAME || kind == RelationKind.FOLLOWED
    val name by produceState<String?>(null, mid, owner) {
        value = if (owner || mid == null) null else try {
            app.api.guest { spaceCard(mid.toString()) }.name
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    var total by remember(screen) { mutableIntStateOf(-1) }
    val who = name ?: "TA"
    val title = when (kind) {
        RelationKind.FANS -> if (owner) "我的粉丝" else "${who}的粉丝"
        RelationKind.FOLLOWINGS -> if (owner) "我的关注" else "${who}的关注"
        RelationKind.SAME -> "我与${who}的共同关注"
        RelationKind.FOLLOWED -> if (total >= 0) "我关注的${total}人也关注了$who" else "我关注的人也关注了$who"
    }
    Column {
        Heading(title, back) {
            if (owner && kind == RelationKind.FOLLOWINGS) {
                IconButton({ open("followSearch") }) { Icon(Icons.Default.Search, "搜索关注") }
                TextButton({ open("followGroups") }) { Text("关注分组") }
            }
        }
        if (mid == null || (needsAccount && active == null)) {
            SignInNeeded(open)
            return@Column
        }
        var frequent by rememberSaveable { mutableStateOf(false) }
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            if (owner && kind == RelationKind.FOLLOWINGS)
                Choices(listOf("最近关注", "最常访问"), if (frequent) 1 else 0) { frequent = it == 1 }
            val fetch: suspend (Int) -> RelationPage = { page ->
                when {
                    active == null -> app.api.guest {
                        if (kind == RelationKind.FANS) relationFans(mid, page) else relationFollowings(mid, page)
                    }
                    else -> app.accounts.scoped(active) {
                        when (kind) {
                            RelationKind.FANS -> relationFans(it, mid, page)
                            RelationKind.FOLLOWINGS -> relationFollowings(it, mid, page, frequent && owner)
                            RelationKind.SAME -> followSame(it, mid, page)
                            RelationKind.FOLLOWED -> followedUpper(it, mid, page)
                        }
                    }
                }
            }
            val empty = when (kind) {
                RelationKind.FANS -> "暂无粉丝"
                RelationKind.FOLLOWINGS -> "暂无关注"
                RelationKind.SAME -> "暂无共同关注"
                RelationKind.FOLLOWED -> "暂无数据"
            }
            val removable = owner && kind == RelationKind.FANS
            PagedUsers(listOf(active, kind, mid, frequent), fetch, empty, open, onTotal = { total = it },
                action = { user, drop ->
                    if (removable && active != null) {
                        var ask by remember { mutableStateOf(false) }
                        TextButton({ ask = true }) { Text("移除") }
                        if (ask) ConfirmWrite("确定移除粉丝 ${user.name}？", "移除后对方将不再关注你", "确认移除",
                            { ask = false }, { app.accounts.scoped(active) { removeFan(it, user.mid) } },
                            { ask = false; drop(); app.note("移除成功") })
                    }
                })
        } }
    }
}

/** 黑名单管理: signed-in blacklist with removal. */
@Composable
fun BlacklistPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    var total by remember { mutableIntStateOf(-1) }
    Column {
        Heading(if (total >= 0) "黑名单管理：$total" else "黑名单管理", back)
        if (active == null) {
            SignInNeeded(open)
            return@Column
        }
        ContentWidth {
            PagedUsers(active, { page -> app.accounts.scoped(active) { relationBlacklist(it, page) } }, "黑名单为空", open,
                Modifier.fillMaxWidth(), onTotal = { total = it }) { user, drop ->
                var ask by remember { mutableStateOf(false) }
                TextButton({ ask = true }) { Text("移除") }
                if (ask) ConfirmWrite("确定将 ${user.name} 移出黑名单？", "UID ${user.mid}", "确认移除",
                    { ask = false }, { app.accounts.scoped(active) { unblock(it, user.mid) } },
                    { ask = false; drop(); if (total > 0) total--; app.note("操作成功") })
            }
        }
    }
}

/** Collects a group name; the write itself is confirmed in a second step. */
@Composable
private fun TagNameDialog(title: String, initial: String, dismiss: () -> Unit, next: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val value = name.trim()
    AlertDialog(dismiss, title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it.take(FOLLOW_TAG_NAME_LIMIT) }, Modifier.fillMaxWidth(),
                label = { Text("分组名称") }, singleLine = true,
                supportingText = { Text("${name.length}/$FOLLOW_TAG_NAME_LIMIT") })
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ next(value) }, enabled = value.isNotEmpty() && value != initial.trim()) { Text("下一步") } })
}

/** 设置关注分组 for one followed user (upstream group_panel). */
@Composable
fun FollowGroupPanel(active: Active, user: RelationUser, dismiss: () -> Unit, saved: () -> Unit) {
    key(active, user.mid) { FollowGroupEditor(active, user, dismiss, saved) }
}

@Composable
private fun FollowGroupEditor(active: Active, user: RelationUser, dismiss: () -> Unit, saved: () -> Unit) {
    val app = LocalApp.current
    var attempt by remember { mutableIntStateOf(0) }
    val loaded by produceState<Result<Pair<List<FollowTag>, RelationState>>?>(null, user.mid, attempt) {
        value = null
        value = withContext(Dispatchers.IO) {
            try {
                Result.success(app.accounts.scoped(active) {
                    val state = relationState(it, user.mid)
                    if (!state.following) throw AccountFailure("当前没有关注该用户")
                    val tags = followTags(it).filter { tag -> tag.id == -10L || tag.id > 0 }
                    if (state.tags.any { id -> id != 0L && tags.none { tag -> tag.id == id } })
                        throw AccountFailure("分组信息不完整，请刷新后重试")
                    tags to state
                })
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
        }
    }
    var checked by remember { mutableStateOf<Set<Long>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val data = loaded?.getOrNull()
    LaunchedEffect(data) { if (data != null && checked == null) checked = data.second.tags.filter { it != 0L }.toSet() }
    val selected = checked
    if (confirm && data != null && selected != null) {
        val names = data.first.filter { it.id in selected }.joinToString("、") { it.name }.ifEmpty { "默认分组" }
        ConfirmWrite("设置 ${user.name} 的分组？", "移入：$names", "确认保存", { confirm = false },
            { app.accounts.scoped(active) {
                if (relationState(it, user.mid) != data.second) throw AccountFailure("关注分组已变化，请重新打开")
                setUserTags(it, user.mid, selected)
            } },
            { confirm = false; app.note("操作成功"); saved() })
        return
    }
    AlertDialog(dismiss, title = { Text("设置关注分组") },
        text = {
            val result = loaded
            when {
                result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                result.isFailure -> Failure(result.exceptionOrNull()!!.readable()) { attempt++ }
                data != null && selected != null -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (data.first.isEmpty()) item { Text("暂无可用分组，请先新建分组") }
                    items(data.first, key = { it.id }) { tag ->
                        val on = tag.id in selected
                        val shown = (tag.count + (if (on) 1 else 0) - (if (tag.id in data.second.tags) 1 else 0)).coerceAtLeast(0)
                        ListItem({ Text("${tag.name} ($shown)") },
                            Modifier.clickable { checked = if (on) selected - tag.id else selected + tag.id },
                            supportingContent = if (tag.tip.isBlank()) null else { { Text(tag.tip) } },
                            trailingContent = { Checkbox(on, null) })
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = {
            TextButton({ confirm = true }, enabled = data != null && selected != null) {
                Text(if (selected.isNullOrEmpty()) "保存至默认分组" else "保存")
            }
        })
}

/** 我的关注 with group tabs: create, rename, delete groups and move users between them (upstream follow). */
@Composable
fun FollowGroupsPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    var menu by remember { mutableStateOf(false) }
    var create by remember { mutableStateOf(false) }
    var createName by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    Column {
        Heading("关注分组", back) {
            if (active != null) {
                IconButton({ create = true }) { Icon(Icons.Default.Add, "新建分组") }
                IconButton({ open("followSearch") }) { Icon(Icons.Default.Search, "搜索关注") }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "更多操作") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("分组排序") }, { menu = false; open("followTagSort") })
                        DropdownMenuItem({ Text("黑名单管理") }, { menu = false; open("blacklist") })
                        DropdownMenuItem({ Text("我的粉丝") }, { menu = false; open("fans") })
                    }
                }
            }
        }
        if (active == null) {
            SignInNeeded(open)
            return@Column
        }
        if (create) TagNameDialog("新建分组", "", { create = false }) { create = false; createName = it }
        createName?.let { name ->
            ConfirmWrite("新建分组？", "分组名称：$name", "确认新建", { createName = null },
                { app.accounts.scoped(active) { createFollowTag(it, name) } },
                { createName = null; revision++; app.note("新建成功") })
        }
        Load(active to revision, { app.accounts.scoped(active) { followTags(it) } }) { tags ->
            FollowGroups(active, tags, open) { revision++ }
        }
    }
}

@Composable
private fun FollowGroups(active: Active, tags: List<FollowTag>, open: Open, changed: () -> Unit) {
    val app = LocalApp.current
    val layout = rememberWindowLayout()
    // null is 全部关注 (/x/relation/followings); otherwise /x/relation/tag.
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selected = tags.firstOrNull { it.id == selectedId }
    var frequent by rememberSaveable { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var renameTo by remember { mutableStateOf<String?>(null) }
    var delete by remember { mutableStateOf(false) }
    var grouping by remember { mutableStateOf<RelationUser?>(null) }
    var members by remember { mutableIntStateOf(0) }
    val labels = listOf("全部关注") + tags.map { "${it.name}(${it.count})" }
    val index = if (selected == null) 0 else tags.indexOf(selected) + 1

    if (selected != null && rename) TagNameDialog("修改分组名称", selected.name, { rename = false }) { rename = false; renameTo = it }
    if (selected != null) renameTo?.let { name ->
        ConfirmWrite("修改分组名称？", "${selected.name} → $name", "确认修改", { renameTo = null },
            { app.accounts.scoped(active) { renameFollowTag(it, selected.id, name) } },
            { renameTo = null; changed(); app.note("修改成功") })
    }
    if (selected != null && delete) ConfirmWrite("删除分组「${selected.name}」？", "删除后，该分组下的用户依旧保留在关注列表中",
        "确认删除", { delete = false }, { app.accounts.scoped(active) { deleteFollowTag(it, selected.id) } },
        { delete = false; selectedId = null; changed(); app.note("删除成功") })
    grouping?.let { user ->
        FollowGroupPanel(active, user, { grouping = null }) { grouping = null; members++; changed() }
    }

    val detail: @Composable (Modifier) -> Unit = { pane ->
        Column(pane) {
            if (selected?.custom == true) Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton({ rename = true }) { Text("修改名称") }
                TextButton({ delete = true }) { Text("删除分组") }
            }
            Choices(listOf("最近关注", "最常访问"), if (frequent) 1 else 0) { frequent = it == 1 }
            PagedUsers(listOf(active, selected?.id, frequent, members), { page ->
                app.accounts.scoped(active) {
                    if (selected == null) relationFollowings(it, active.profile.mid, page, frequent)
                    else tagMembers(it, selected.id, page, frequent)
                }
            }, if (selected == null) "暂无关注" else "该分组暂无用户", open, Modifier.fillMaxWidth()) { user, _ ->
                TextButton({ grouping = user }) { Text("设置分组") }
            }
        }
    }
    if (layout.twoPane) {
        TwoPane(layout, primaryWeight = .32f, primary = { pane ->
            LazyColumn(pane) {
                itemsIndexed(labels) { i, label ->
                    val on = i == index
                    ListItem({ Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        Modifier.clickable { selectedId = if (i == 0) null else tags[i - 1].id },
                        leadingContent = {
                            Icon(if (i > 0 && !tags[i - 1].custom) Icons.Default.Lock else Icons.Default.Person, null)
                        },
                        colors = if (on) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                        else ListItemDefaults.colors())
                }
            }
        }, secondary = detail)
    } else {
        Column(Modifier.fillMaxSize()) {
            Choices(labels, index) { selectedId = if (it == 0) null else tags[it - 1].id }
            detail(Modifier.fillMaxWidth().weight(1f))
        }
    }
}

/** 关注分组排序 (upstream follow_tag_sort): built-in groups stay on top, custom groups move. */
@Composable
fun FollowTagSortPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    if (active == null) {
        Column { Heading("分组排序", back); SignInNeeded(open) }
        return
    }
    var attempt by remember { mutableIntStateOf(0) }
    val loaded by produceState<Result<List<FollowTag>>?>(null, active, attempt) {
        value = null
        value = withContext(Dispatchers.IO) {
            try { Result.success(app.accounts.scoped(active) { followTags(it) }) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
        }
    }
    val tags = loaded?.getOrNull()
    var order by remember(tags) { mutableStateOf(tags.orEmpty().filter { it.custom }) }
    var confirm by remember { mutableStateOf(false) }
    val original = tags.orEmpty().filter { it.custom }
    val changed = order.map { it.id } != original.map { it.id }
    Column {
        Heading("分组排序", back) {
            TextButton({ confirm = true }, enabled = changed) { Text("完成") }
        }
        if (confirm) ConfirmWrite("保存分组排序？", order.joinToString("、") { it.name }, "确认保存", { confirm = false },
            { app.accounts.scoped(active) { sortFollowTags(it, order.map(FollowTag::id)) } },
            { confirm = false; app.note("排序完成"); back() })
        val result = loaded
        // Long-press a handle to drag a custom group; built-in groups are not drop targets.
        val reorder = rememberReorderState(
            canMove = { from, to -> from is Long && to is Long && order.any { it.id == to } },
            move = { from, to -> reorderByKey(order, from, to) { it.id }?.let { order = it } })
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            when {
                result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                result.isFailure -> Failure(result.exceptionOrNull()!!.readable()) { attempt++ }
                else -> LazyColumn(state = reorder.list) {
                    items(tags.orEmpty().filter { !it.custom }, key = { "fixed${it.id}" }) { tag ->
                        ListItem({ Text("${tag.name} (${tag.count})") },
                            leadingContent = { Icon(Icons.Default.Lock, null) },
                            supportingContent = if (tag.tip.isBlank()) null else { { Text(tag.tip) } },
                            colors = ListItemDefaults.colors(headlineColor = MaterialTheme.colorScheme.outline))
                    }
                    if (order.isEmpty()) item { Text("暂无自定义分组", Modifier.padding(16.dp)) }
                    itemsIndexed(order, key = { _, tag -> tag.id }) { i, tag ->
                        ListItem({ Text("${tag.name} (${tag.count})") }, Modifier.reorderRow(reorder, tag.id),
                            leadingContent = { DragHandle(reorder, tag.id, "拖动排序 ${tag.name}") },
                            trailingContent = {
                                Row {
                                    IconButton({ order = order.toMutableList().apply { add(i - 1, removeAt(i)) } }, enabled = i > 0) {
                                        Icon(Icons.Default.KeyboardArrowUp, "上移 ${tag.name}")
                                    }
                                    IconButton({ order = order.toMutableList().apply { add(i + 1, removeAt(i)) } }, enabled = i < order.lastIndex) {
                                        Icon(Icons.Default.KeyboardArrowDown, "下移 ${tag.name}")
                                    }
                                }
                            })
                    }
                }
            }
        } }
    }
}

/** Entry buttons for a user space: followings, fans and, when signed in, shared relations. */
@Composable
fun RelationLinks(mid: String, open: Open) {
    val uid = mid.toLongOrNull()?.takeIf { it > 0 } ?: return
    val active = signedIn()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        TextButton({ open("followings:$uid") }) { Text("关注列表") }
        TextButton({ open("fans:$uid") }) { Text("粉丝列表") }
        if (active != null && active.profile.mid != uid) {
            TextButton({ open("followSame:$uid") }) { Text("共同关注") }
            TextButton({ open("followed:$uid") }) { Text("我关注的人也关注了TA") }
        }
        if (active != null && active.profile.mid == uid) TextButton({ open("followGroups") }) { Text("关注分组") }
    }
}

/**
 * Route `followSearch` or `followSearch:<mid>` (upstream follow_search): searches the followings of
 * [mid], the signed-in user by default, by name on the server.
 */
@Composable
fun FollowSearchPage(screen: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    Column {
        Heading("搜索关注", back)
        if (active == null) {
            SignInNeeded(open)
            return@Column
        }
        val given = if (':' in screen) screen.substringAfter(':').toLongOrNull()?.takeIf { it > 0 } else null
        if (':' in screen && given == null) {
            Text("无效的用户", Modifier.padding(16.dp))
            return@Column
        }
        val mid = given ?: active.profile.mid
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it.take(40) }, Modifier.weight(1f), singleLine = true,
                    placeholder = { Text("搜索我的关注") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { query = input.trim() }))
                TextButton({ query = input.trim() }, enabled = input.isNotBlank()) { Text("搜索") }
            }
            if (query.isEmpty()) Text("输入用户名搜索关注列表", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else PagedUsers(listOf(active, mid, query), { page ->
                app.accounts.scoped(active) { followSearch(it, mid, query, page, active.profile.webKey) }
            }, "未找到相关关注", open, Modifier.fillMaxWidth())
        } }
    }
}
