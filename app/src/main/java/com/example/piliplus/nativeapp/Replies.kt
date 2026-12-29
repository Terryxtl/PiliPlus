package com.example.piliplus.nativeapp

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Comment area for a video (type 1, oid = aid), an article (type 12, oid = cvid) or a
 * dynamic (type 11 or 17). Hot/new sorting, a pinned comment first, paging, and the replies under
 * a comment (楼中楼) as a second level: in place on narrow panes, beside the list on wide ones.
 */
@Composable
fun ReplyList(oid: Long, type: Int, open: Open, modifier: Modifier = Modifier,
              initialRoot: Long? = null, initialReply: Long? = null, ownerMid: Long = 0, introduction: String = "") {
    val active = signedIn()
    key(oid, type, active?.profile?.mid, initialRoot, initialReply) {
        ReplyArea(oid, type, open, modifier, initialRoot, initialReply, ownerMid, introduction)
    }
}

@Composable
private fun ReplyArea(oid: Long, type: Int, open: Open, modifier: Modifier, initialRoot: Long?, initialReply: Long?,
                      ownerMid: Long, introduction: String) {
    val preferences = rememberSettings(LocalApp.current.prefs)
    if (type == 1 && !AppSettings.comments.read(preferences)) {
        Box(modifier, contentAlignment = Alignment.Center) { Text("已在评论设置中关闭视频评论") }
        return
    }
    var blocked by remember { mutableStateOf(emptySet<Long>()) }
    val filters = remember(preferences, introduction, blocked) {
        CommentPreferences(preferences, if (type == 1) introduction else "", blocked)
    }
    var sort by rememberSaveable(oid, type, AppSettings.sort.read(preferences)) { mutableIntStateOf(AppSettings.sort.read(preferences)) }
    var thread by rememberSaveable(oid, type, initialRoot) { mutableStateOf(initialRoot) }
    // The tapped comment, shown at the top of the thread until the thread itself has loaded.
    var tapped by remember(oid, type) { mutableStateOf<Reply?>(null) }
    BackHandler(thread != null) { thread = null }
    val layout = rememberWindowLayout()
    val show: (Reply) -> Unit = { tapped = it; thread = it.id }
    val order = ReplySort.entries[sort]
    val app = LocalApp.current
    val active = signedIn()
    // Signed in, lists are read with the account so each comment shows its own 赞 / 踩 state.
    val votes = remember(oid, type, active) { ReplyVotes() }
    // Kept here so the list and its scroll position survive opening a thread on narrow panes.
    val pager = remember(oid, type, order, active) { ReplyPager(ReplyCursor.START) }
    val scroll = rememberSaveable(oid, type, order, saver = LazyListState.Saver) { LazyListState() }
    val scope = rememberCoroutineScope()
    val sentInThreads = remember(oid, type) { mutableStateListOf<Reply>() }
    var replying by remember(oid, type) { mutableStateOf<ReplyTarget?>(null) }
    // Signed out, the list keeps its full height and rows offer no 回复 action.
    val signed = active != null
    val voting = remember(votes, active) {
        active?.let { account ->
            ReplyVoting(votes) { reply, like -> scope.launch { votes.send(app, account, oid, type, reply, like) } }
        }
    }
    val answer: ((Reply) -> Unit)? = if (signed) { r -> replying = r.asTarget() } else null
    // Long-pressing a comment saves it as a picture, as upstream's 保存评论 does.
    var saving by remember(oid, type) { mutableStateOf<Reply?>(null) }
    var locate by rememberSaveable { mutableStateOf<Long?>(null) }
    val hidden = remember { mutableStateMapOf<Long, Long>() }
    var word by rememberSaveable { mutableStateOf<String?>(null) }
    var undo by remember { mutableStateOf<Pair<String, String>?>(null) }
    var savingFilter by remember { mutableStateOf(false) }
    val savedWords = AppSettings.words.read(preferences)
    fun changeFilter(expected: String, replacement: String, adding: Boolean) {
        if (savingFilter || AppSettings.words.read(app.prefs) != expected) return
        savingFilter = true
        scope.launch {
            try {
                if (SettingsStore(app.prefs).save(AppSettings.words, replacement)) {
                    word = null
                    undo = if (adding) expected to replacement else null
                } else app.note("过滤规则保存失败")
            } finally {
                savingFilter = false
            }
        }
    }
    val actions = ReplyActions(oid, type, ownerMid.takeIf { it > 0 } ?: pager.owner, active,
        { word = it.lineSequence().firstOrNull(String::isNotBlank).orEmpty() }, { r ->
        locate = r.root.takeIf { it > 0 } ?: r.id
        thread = null
    }, { mid -> blocked = blocked + mid }) { r, op ->
        when (op) {
            ReplyOperation.PIN, ReplyOperation.UNPIN -> {
                val previous = pager.pinned.filterNot { it.id == r.id }.map { it.copy(pinned = false) }
                pager.items.removeAll { it.id == r.id }
                if (op == ReplyOperation.PIN) {
                    pager.items.addAll(0, previous)
                    pager.pinned = listOf(r.copy(pinned = true))
                } else {
                    pager.pinned = pager.pinned.filterNot { it.id == r.id }
                    pager.items.add(0, r.copy(pinned = false))
                }
                scope.launch { scroll.scrollToItem(0) }
            }
            ReplyOperation.REMOVE, ReplyOperation.REPORT -> {
                hidden[r.id] = r.root
                sentInThreads.removeAll { it.id == r.id }
                if (thread == r.id) thread = null
                if (locate == r.id) locate = null
                if (pager.total > 0) pager.total--
            }
        }
    }
    CompositionLocalProvider(LocalComments provides filters, LocalReplyActions provides actions, LocalHiddenReplies provides hidden,
        LocalReplySave provides { saving = it }, LocalReplyVoting provides voting) { Column(modifier) {
        // Keep the keyword field in the existing pane so it shares its IME and width constraints.
        word?.let { draft ->
            val keyword = draft.trim()
            val combined = listOf(savedWords, keyword).filter(String::isNotBlank).joinToString("\n")
            val valid = keyword.isNotBlank() && keyword.lines().size == 1 && AppSettings.words.valid(combined) &&
                savedWords.lines().none { it.trim().equals(keyword, ignoreCase = true) }
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    OutlinedTextField(draft, { word = it }, Modifier.fillMaxWidth(),
                        label = { Text("加入评论过滤") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (valid) "隐藏包含该词的评论" else "请输入未重复的单行关键词",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton({ word = null }, enabled = !savingFilter) { Text("取消") }
                        TextButton({ changeFilter(savedWords, combined, true) }, enabled = valid && !savingFilter) {
                            Text("确认过滤")
                        }
                    }
                }
            }
        }
        undo?.takeIf { it.second == savedWords }?.let { (old, current) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("已加入评论过滤", Modifier.weight(1f).padding(start = 14.dp))
                TextButton({ changeFilter(current, old, false) }, enabled = !savingFilter) { Text("撤销过滤") }
                IconButton({ undo = null }) { Icon(Icons.Default.Close, "关闭提示") }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val sideBySide = layout.twoPane && maxWidth >= 600.dp
            val root = thread
            val anchor = (initialReply ?: initialRoot).takeIf { root == initialRoot }
            val main = @Composable { pane: Modifier ->
                ReplyMainPane(oid, type, order, pager, scroll, { sort = it.ordinal }, open, show, root ?: locate, answer,
                    locate.takeIf { root == null }, { locate = null }, pane)
            }
            when {
                root == null -> main(Modifier.fillMaxSize())
                sideBySide -> Row(Modifier.fillMaxSize()) {
                    main(Modifier.weight(.55f).fillMaxHeight())
                    VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    ReplyThreadPane(oid, type, root, tapped?.takeIf { it.id == root }, open, true,
                        { thread = null }, answer, sentInThreads, anchor, Modifier.weight(.45f).fillMaxHeight())
                }
                else -> ReplyThreadPane(oid, type, root, tapped?.takeIf { it.id == root }, open, false,
                    { thread = null }, answer, sentInThreads, anchor, Modifier.fillMaxSize())
            }
        }
        if (signed) ReplyComposer(oid, type, null, { sent ->
            if (sent != null && pager.items.none { it.id == sent.id }) {
                pager.items.add(0, sent)
                if (pager.total >= 0) pager.total++
                thread = null
                scope.launch { scroll.scrollToItem(pager.pinned.size) }
            }
        }, open = open)
    } }
    saving?.let { r -> SavePanelDialog(replySaveCard(r, oid, type)) { saving = null } }
    replying?.let { target ->
        ReplySheet(oid, type, target, { sent -> if (sent != null) sentInThreads.add(0, sent) }, { replying = null }, open)
    }
}

private val LocalHiddenReplies = staticCompositionLocalOf<Map<Long, Long>> { emptyMap() }

private fun List<Reply>.visibleReplies(hidden: Map<Long, Long>): List<Reply> {
    if (hidden.isEmpty()) return this
    return filterNot { it.id in hidden }.map { reply ->
        val removed = hidden.values.count { it == reply.id }
        if (removed == 0) reply else reply.copy(count = (reply.count - removed).coerceAtLeast(0),
            preview = reply.preview.filterNot { it.id in hidden })
    }
}

private val LocalReplySave = staticCompositionLocalOf<((Reply) -> Unit)?> { null }

/** The account's 赞 / 踩 on each comment, by rpid, and the like counts changed here. */
@Stable
private class ReplyVotes {
    val actions = mutableStateMapOf<Long, Int>()
    val deltas = mutableStateMapOf<Long, Int>()
    private val sending = HashSet<Long>()

    fun action(id: Long) = actions[id] ?: 0
    fun likes(reply: Reply) = (reply.likes + (deltas[reply.id] ?: 0)).coerceAtLeast(0)

    fun record(loaded: Map<Long, Int>) {
        loaded.forEach { (id, action) -> if (id !in actions) actions[id] = action }
    }

    /**
     * 点赞 ([like]) or 点踩, each a toggle as upstream: sent once per tap, never retried, and the
     * state changes only after the service accepted it.
     */
    suspend fun send(app: PiliApp, active: Active, oid: Long, type: Int, reply: Reply, like: Boolean) {
        val id = reply.id
        if (id <= 0 || !sending.add(id)) return
        val now = action(id)
        try {
            if (like) {
                val target = now != 1
                withContext(Dispatchers.IO) { app.accounts.scoped(active) { likeReply(it, oid, type, id, target) } }
                actions[id] = if (target) 1 else 0
                deltas[id] = (deltas[id] ?: 0) + if (target) 1 else -1
                app.note(if (target) "点赞成功" else "取消赞")
            } else {
                val target = now != 2
                withContext(Dispatchers.IO) { app.accounts.scoped(active) { hateReply(it, oid, type, id, target) } }
                if (target && now == 1) deltas[id] = (deltas[id] ?: 0) - 1
                actions[id] = if (target) 2 else 0
                app.note(if (target) "点踩成功" else "取消踩")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            app.note(e.readable())
        } finally {
            sending.remove(id)
        }
    }
}

private class ReplyVoting(val votes: ReplyVotes, val vote: (Reply, Boolean) -> Unit)

private val LocalReplyVoting = staticCompositionLocalOf<ReplyVoting?> { null }

/** Signed in: the account's read with its votes, falling back to the public read; signed out: the public read. */
private suspend fun <T> votedRead(app: PiliApp, active: Active?, votes: ReplyVotes?,
                                  accountRead: AccountApi.(Session) -> Voted<T>, publicRead: Bili.() -> T): T {
    if (active != null && votes != null) {
        try {
            val voted = app.socialRead(active, accountRead)
            votes.record(voted.actions)
            return voted.value
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The public list still reads; it only lacks the account's votes.
        }
    }
    return app.api.guest(publicRead)
}

/** One loaded slice of a list; [head] is the thread's root comment. */
private class ReplyChunk<C>(
    val replies: List<Reply>, val next: C?, val total: Int,
    val pinned: List<Reply> = emptyList(), val head: Reply? = null, val owner: Long = 0,
)

/** Appending list state shared by the main list and a thread. */
@Stable
private class ReplyPager<C : Any>(start: C) {
    val items = mutableStateListOf<Reply>()
    var pinned by mutableStateOf(emptyList<Reply>())
    var head by mutableStateOf<Reply?>(null)
    var owner by mutableLongStateOf(0)
    var total by mutableIntStateOf(-1)
    var next by mutableStateOf<C?>(start)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var loaded by mutableStateOf(false)

    private val visited = hashSetOf<C>()
    private var lastPage: List<Long>? = null

    suspend fun more(fetch: suspend (C) -> ReplyChunk<C>) {
        // The reads switch to IO themselves. Resume on the Android main looper
        // before publishing votes, rows, pagination and loading state to Compose.
        withContext(Dispatchers.Main.immediate) { loadPage(fetch) }
    }

    private suspend fun loadPage(fetch: suspend (C) -> ReplyChunk<C>) {
        val cursor = next ?: return
        if (loading) return
        loading = true
        error = null
        try {
            val chunk = fetch(cursor)
            if (!loaded) {
                owner = chunk.owner
                pinned = chunk.pinned
                head = chunk.head
            }
            // Time-sorted pages can shift while reading; keep each comment once.
            val seen = (pinned + items).mapNotNullTo(HashSet()) { it.id.takeIf { id -> id != 0L } }
            items.addAll(chunk.replies.filter { it.id == 0L || seen.add(it.id) })
            if (chunk.total >= 0) total = chunk.total
            visited += cursor
            val ids = chunk.replies.map { it.id }
            val repeated = cursor is Int || cursor is ReplyCursor.Page
            next = chunk.next?.takeUnless { it in visited || (repeated && ids.isNotEmpty() && ids == lastPage) }
            lastPage = ids
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.readable()
        } finally {
            loading = false
        }
    }
}

private fun ReplyPager<*>.contains(id: Long) = pinned.any { it.id == id } || items.any { it.id == id }

// Search in bounded batches. Keep raw pages so changing filters never loses a cursor or re-fetches a page.
// Clearing the target cancels the in-flight call and retains all completed pages.
@Composable
private fun <C : Any> LocatePages(pager: ReplyPager<C>, target: Long?,
                                  fetch: suspend (C) -> ReplyChunk<C>): () -> Unit {
    var attempt by remember(pager, target) { mutableIntStateOf(0) }
    LaunchedEffect(pager, target, attempt) {
        if (target == null) {
            if (!pager.loaded) pager.more(fetch)
            return@LaunchedEffect
        }
        repeat(20) {
            if (pager.contains(target) || pager.next == null || pager.loading) return@LaunchedEffect
            pager.more(fetch)
            if (pager.error != null) return@LaunchedEffect
            kotlinx.coroutines.yield()
        }
    }
    return { attempt++ }
}

@Composable
private fun ReplyMainPane(oid: Long, type: Int, sort: ReplySort, pager: ReplyPager<ReplyCursor>, scroll: LazyListState,
                          select: (ReplySort) -> Unit, open: Open, show: (Reply) -> Unit, selected: Long?,
                          answer: ((Reply) -> Unit)?, locate: Long?, clear: () -> Unit, modifier: Modifier) {
    val app = LocalApp.current
    val active = signedIn()
    val votes = LocalReplyVoting.current?.votes
    val scope = rememberCoroutineScope()
    val filters = LocalComments.current
    val fetch: suspend (ReplyCursor) -> ReplyChunk<ReplyCursor> = { cursor ->
        val page = votedRead(app, active, votes, { signedReplies(it, oid, type, sort, cursor) }) {
            replies(oid, type, sort, cursor)
        }
        ReplyChunk(page.replies, page.next, page.total, page.pinned, owner = page.owner)
    }
    val more = { scope.launch { pager.more(fetch) }; Unit }
    val resume = LocatePages(pager, locate, fetch)
    val hidden = LocalHiddenReplies.current
    var reveal by remember(pager, locate, filters) { mutableStateOf(false) }
    val exception = locate.takeIf { reveal }
    val pinned = filters.filter(pager.pinned.visibleReplies(hidden), exception)
    val rows = filters.filter(pager.items.visibleReplies(hidden), exception)
    val index = if (locate == null) -1 else (pinned + rows).indexOfFirst { it.id == locate }
    LaunchedEffect(index, locate) { if (index >= 0) scroll.scrollToItem(index) }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Choices(ReplySort.entries.map { it.label }, sort.ordinal) { select(ReplySort.entries[it]) }
            }
            if (pager.total >= 0) Text("${pager.total} 条评论", Modifier.padding(end = 14.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val error = pager.error
        if (locate != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    index >= 0 -> "已定位主评论"
                    pager.contains(locate) -> "主评论已被过滤"
                    pager.loading -> "正在定位主评论…"
                    error != null -> "定位中断"
                    pager.next != null -> "暂未找到主评论，可继续加载"
                    else -> "未找到主评论"
                }, Modifier.weight(1f).padding(start = 14.dp))
                if (index < 0 && locate !in hidden && (pager.pinned + pager.items).any { it.id == locate && !filters.blocked(it) })
                    TextButton({ reveal = true }) { Text("仅查看此条") }
                if (!pager.contains(locate) && !pager.loading && pager.next != null) TextButton(resume) { Text("继续定位") }
                IconButton(clear) { Icon(Icons.Default.Close, "结束定位") }
            }
        }
        when {
            !pager.loaded && error != null -> Failure(error, more)
            !pager.loaded -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> LazyColumn(Modifier.fillMaxSize(), scroll) {
                items(pinned) { ReplyRow(it, open, show, it.id == selected, answer) }
                items(rows) { ReplyRow(it, open, show, it.id == selected, answer) }
                if (pinned.isEmpty() && rows.isEmpty() && pager.next == null) {
                    item { Text("暂无评论", Modifier.padding(16.dp)) }
                } else {
                    item { ReplyFooter(pager.loading, error, pager.next != null, more) }
                }
            }
        }
    }
}

@Composable
private fun ReplyThreadPane(oid: Long, type: Int, root: Long, tapped: Reply?, open: Open, beside: Boolean,
                            close: () -> Unit, answer: ((Reply) -> Unit)?, sent: List<Reply>, anchor: Long?, modifier: Modifier) {
    val app = LocalApp.current
    val active = signedIn()
    val votes = LocalReplyVoting.current?.votes
    val scope = rememberCoroutineScope()
    val filters = LocalComments.current
    var order by rememberSaveable(root, filters.threadOrder) { mutableStateOf(filters.threadOrder) }
    val pager = remember(oid, type, root, active, order) { ReplyPager(1) }
    val hidden = LocalHiddenReplies.current
    val fetch: suspend (Int) -> ReplyChunk<Int> = { page ->
        val thread = votedRead(app, active, votes, { signedReplyThread(it, oid, type, root, page, order) }) {
            replyThread(oid, type, root, page, order)
        }
        ReplyChunk(thread.replies, thread.next, thread.total, head = thread.root)
    }
    val more = { scope.launch { pager.more(fetch) }; Unit }
    val scroll = rememberSaveable(root, order, saver = LazyListState.Saver) { LazyListState() }
    var target by rememberSaveable(root, anchor) { mutableStateOf(anchor) }
    var reveal by remember(pager, target, filters) { mutableStateOf(false) }
    var expanded by remember(pager, filters.foldDepth) { mutableStateOf(emptySet<Long>()) }
    // The no-filter fast path can return the pager's live SnapshotStateList itself.
    // Freeze its contents before using it as a remember key so newly fetched pages
    // invalidate the flattened rows even when no local filters are enabled.
    val visible = filters.filter(pager.items.toList().visibleReplies(hidden), target.takeIf { reveal })
    val rows = remember(visible, filters.foldDepth, expanded, target) {
        threadRows(visible, root, filters.foldDepth, expanded, target)
    }
    val resume = LocatePages(pager, target?.takeIf { it != root }, fetch)
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) {
                if (beside) Icon(Icons.Default.Close, "关闭回复")
                else Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回评论列表")
            }
            val count = (pager.total - hidden.values.count { it == root }).coerceAtLeast(0)
            Text(if (pager.total >= 0) "$count 条回复" else "评论详情",
                Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
            TextButton({ order = if (order == ReplySort.NEW) ReplySort.HOT else ReplySort.NEW }) {
                Text(if (order == ReplySort.NEW) "按时间" else "按热度")
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        val head = (pager.head ?: tapped)?.takeUnless {
            it.id in hidden || filters.blocked(it) || (filters.hidden(it) && !(target == root && reveal))
        }
        val error = pager.error
        val mine = filters.filter(sent.filter { r -> r.root == root && pager.items.none { it.id == r.id } })
        val match = if (target == null) -1 else rows.indexOfFirst { it.reply.id == target }
        LaunchedEffect(pager, match, target, mine.size, head != null) {
            if (match >= 0) scroll.scrollToItem(match + mine.size + if (head != null) 2 else 0)
        }
        if (target != null && head == null && pager.loaded && error == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (pager.head == null) "未找到主评论" else "主评论已被过滤", Modifier.weight(1f).padding(start = 14.dp))
                if (target == root && root !in hidden && pager.head?.let { !filters.blocked(it) } == true)
                    TextButton({ reveal = true }) { Text("仅查看此条") }
            }
        }
        val lookingFor = target
        if (lookingFor != null && lookingFor != root && match < 0) {
            val present = pager.contains(lookingFor)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    present -> "这条回复已被过滤"
                    pager.loading -> "正在定位回复…"
                    error != null -> "定位中断"
                    pager.next == null -> "未找到这条回复"
                    else -> "尚未找到这条回复，可继续加载"
                }, Modifier.weight(1f).padding(start = 14.dp), style = MaterialTheme.typography.bodySmall)
                if (present && lookingFor !in hidden && pager.items.any { it.id == lookingFor && !filters.blocked(it) })
                    TextButton({ reveal = true }) { Text("仅查看此条") }
                if (!present && !pager.loading && pager.next != null) TextButton(resume) { Text("继续定位") }
                IconButton({ target = null }) { Icon(Icons.Default.Close, "结束定位") }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = scroll) {
            if (head != null) {
                item { ReplyRow(head, open, null, selected = target == root, answer = answer) }
                item { HorizontalDivider(thickness = 6.dp, color = MaterialTheme.colorScheme.surfaceVariant) }
            }
            items(mine) { ReplyRow(it, open, null, answer = answer) }
            when {
                !pager.loaded && error != null -> item { Failure(error, more) }
                !pager.loaded -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                rows.isEmpty() && pager.next == null -> if (mine.isEmpty()) item { Text("暂无回复", Modifier.padding(16.dp)) }
                else -> {
                    items(rows) { node ->
                        val row = node.reply
                        Column(Modifier.padding(start = (node.depth.coerceAtMost(5) * 12).dp)) {
                            ReplyRow(row, open, null, selected = row.id == target, answer = answer,
                                locateParent = if (row.parent > 0 && row.parent != root && row.parent != row.id)
                                    ({ target = row.parent }) else null)
                            if (node.descendants > 0) TextButton({
                                if (node.folded) expanded = expanded + row.id
                                else {
                                    expanded = expanded - row.id
                                    target = null
                                }
                            }, Modifier.padding(start = 44.dp)) {
                                Text(if (node.folded) "展开 ${node.descendants} 条下级回复" else "收起下级回复")
                            }
                        }
                    }
                    item { ReplyFooter(pager.loading, error, pager.next != null, more) }
                }
            }
        }
    }
}

@Composable
private fun ReplyFooter(loading: Boolean, error: String?, hasMore: Boolean, more: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            error != null -> Failure(error, more)
            hasMore -> TextButton(more) { Text("加载更多") }
            else -> Text("没有更多了", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One comment. [thread] opens its replies; null inside a thread, where previews are not shown. */
@Composable
private fun ReplyRow(reply: Reply, open: Open, thread: ((Reply) -> Unit)?, selected: Boolean = false,
                     answer: ((Reply) -> Unit)? = null, locateParent: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val save = LocalReplySave.current.takeIf { reply.id > 0 }
    val user: (() -> Unit)? = reply.mid.takeIf { it.isNotEmpty() }?.let { mid -> { open("user:$mid") } }
    var viewing by remember(reply.id) { mutableStateOf<String?>(null) }
    var translated by remember(reply.id, reply.message) { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth()
        .then(if (selected) Modifier.background(colors.secondaryContainer.copy(alpha = .45f)) else Modifier)
        .then(if (save != null) Modifier.pointerInput(reply.id) { detectTapGestures(onLongPress = { save(reply) }) }
            .semantics { customActions = listOf(CustomAccessibilityAction("保存为图片") { save(reply); true }) }
        else Modifier)
        .padding(horizontal = 14.dp, vertical = 10.dp)) {
        val avatar = Modifier.size(36.dp).clip(CircleShape).background(colors.surfaceVariant)
            .then(if (user != null) Modifier.clickable(onClick = user) else Modifier)
        if (reply.avatar.isNotEmpty()) ContentImage(reply.avatar, null, avatar, contentScale = ContentScale.Crop)
        else Box(avatar)
        Column(Modifier.padding(start = 10.dp).weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(reply.author, Modifier.weight(1f, fill = false)
                    .then(if (user != null) Modifier.clickable(onClick = user) else Modifier),
                    color = colors.primary, style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (reply.pinned) Text("置顶", Modifier.padding(start = 6.dp)
                    .background(colors.secondaryContainer, RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                    color = colors.onSecondaryContainer, style = MaterialTheme.typography.labelSmall)
                if (reply.id > 0) key(reply.id, reply.message) {
                    ReplyMenu(reply, thread != null, translated, locateParent) { translated = it }
                }
            }
            if (reply.message.isNotEmpty()) CommentMessage(reply.copy(message = translated ?: reply.message), Modifier.padding(top = 4.dp))
            if (reply.pictures.isNotEmpty()) Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                reply.pictures.forEach { url ->
                    ContentImage(url, "评论图片", Modifier.size(88.dp).clip(RoundedCornerShape(6.dp))
                        .background(colors.surfaceVariant).clickable { viewing = url }, contentScale = ContentScale.Crop)
                }
            }
            val voting = LocalReplyVoting.current?.takeIf { reply.id > 0 }
            val meta = listOf(if (voting == null && reply.likes > 0) "${reply.likes} 赞" else "", reply.time, reply.location)
                .filter { it.isNotBlank() }.joinToString("  ·  ")
            if (meta.isNotEmpty() || answer != null || voting != null) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (meta.isNotEmpty()) Text(meta, Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (voting != null) {
                    val action = voting.votes.action(reply.id)
                    val likes = voting.votes.likes(reply)
                    Text(replyLikeLabel(action == 1, likes), Modifier.padding(start = 12.dp)
                        .clickable { voting.vote(reply, true) }.padding(horizontal = 4.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.bodySmall, color = if (action == 1) colors.primary else colors.onSurfaceVariant)
                    Text(if (action == 2) "已踩" else "踩", Modifier.padding(start = 8.dp)
                        .clickable { voting.vote(reply, false) }.padding(horizontal = 4.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.bodySmall, color = if (action == 2) colors.primary else colors.onSurfaceVariant)
                }
                if (answer != null && reply.id > 0) Text("回复", Modifier.padding(start = 12.dp)
                    .clickable { answer(reply) }.padding(horizontal = 4.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.primary)
            }
            val canOpen = thread != null && reply.id != 0L && reply.count > 0
            if (thread != null && (reply.preview.isNotEmpty() || canOpen)) {
                Surface(onClick = { thread(reply) }, enabled = canOpen, modifier = Modifier.padding(top = 6.dp).fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp), color = colors.surfaceContainer) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        reply.preview.take(3).forEach { sub ->
                            Text(buildAnnotatedString {
                                withStyle(SpanStyle(color = colors.primary)) { append(sub.author) }
                                append("：" + sub.message)
                            }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (canOpen) Text("共 ${reply.count} 条回复 ›", Modifier.padding(top = 2.dp),
                            color = colors.primary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    viewing?.let { url ->
        Dialog({ viewing = null }) {
            ContentImage(url, "评论图片", Modifier.fillMaxWidth().clickable { viewing = null }, contentScale = ContentScale.Fit, preview = true)
        }
    }
}

/** 赞 / 已赞 with the count when there is one. */
internal fun replyLikeLabel(liked: Boolean, likes: Int): String =
    (if (liked) "已赞" else "赞") + if (likes > 0) " " + countText(likes.toLong()) else ""
