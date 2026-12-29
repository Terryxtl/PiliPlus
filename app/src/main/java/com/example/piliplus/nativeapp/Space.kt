package com.example.piliplus.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// 主页 comes first as upstream; the original tabs follow in their order, then the G5 tabs (the chip row scrolls).
private val SpaceTabs = memberTabs

private const val TAB_VIDEOS = 1
private const val TAB_FOLDERS = 4
private const val TAB_OPUS = 7
private const val TAB_SEASONS = 8
private const val TAB_COINS = 9
private const val TAB_LIKES = 10

@Composable
fun Member(mid: String, open: Open, back: () -> Unit) {
    val uid = mid.toLongOrNull()?.takeIf { it > 0 && it.toString() == mid }
    if (uid == null) {
        Column {
            Heading("用户空间", back)
            Text("无效的用户", Modifier.padding(20.dp))
        }
        return
    }
    val app = LocalApp.current
    val layout = rememberWindowLayout()
    val active = signedIn()
    val own = uid == active?.profile?.mid
    var tab by rememberSaveable(mid) { mutableIntStateOf(AppSettings.member.read(app.prefs)) }
    var searching by rememberSaveable(mid) { mutableStateOf(false) }
    var folder by rememberSaveable(mid) { mutableLongStateOf(0) }
    var folderName by rememberSaveable(mid) { mutableStateOf("") }
    var season by rememberSaveable(mid) { mutableStateOf(false) }
    var compact by rememberSaveable(mid) { mutableStateOf(false) }
    var chat by remember(mid, active) { mutableStateOf(false) }
    val tabs = rememberSaveableStateHolder()
    var retry by remember(mid) { mutableIntStateOf(0) }
    val result by produceState<Result<SpaceCard>?>(null, mid, retry) {
        value = null
        try {
            value = Result.success(app.api.guest { spaceCard(mid) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            value = Result.failure(e)
        }
    }
    val card = result?.getOrNull()
    val leave: () -> Unit = {
        when {
            chat -> chat = false
            searching -> searching = false
            tab == TAB_FOLDERS && folder > 0 -> folder = 0
            else -> back()
        }
    }
    BackHandler(chat || searching || (tab == TAB_FOLDERS && folder > 0), leave)
    if (chat && active != null && !own) {
        key(active, uid) { WhisperConversation(active, uid, card?.name ?: "UID $mid", open, leave) }
        return
    }
    val header: @Composable (Boolean) -> Unit = { wide ->
        val failure = result?.exceptionOrNull()
        if (failure == null) SpaceHeader(mid, card, wide, open)
        else Failure(failure.spaceMessage()) { retry++ }
        RelationLinks(mid, open)
        if (own) TextButton({ open("spaceSettings") }, Modifier.padding(start = 8.dp)) { Text("空间隐私") }
        else if (active != null) key(active, uid) {
            SpaceRelationActions(active, uid, card?.name ?: "UID $mid") { chat = true }
        }
    }
    val content: @Composable () -> Unit = {
        if (searching) SpaceSearch(mid, card, open, leave)
        else {
            Choices(SpaceTabs, tab) { tab = it }
            tabs.SaveableStateProvider(tab) {
                if (tab == TAB_FOLDERS) SpaceFoldersTab(mid, open, folder, folderName, season, leave) {
                    folderName = it.title
                    season = it.season
                    folder = it.id
                } else SpaceTab(tab, mid, card, open) { tab = it }
            }
        }
    }
    Column {
        Heading(if (compact && !layout.twoPane) card?.name ?: "UID $mid" else "UID $mid", leave) {
            if (!layout.twoPane && !searching) IconButton({ compact = !compact }) {
                Icon(if (compact) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                    if (compact) "展开资料" else "收起资料")
            }
            if (own) TextButton({ open("editProfile") }) { Text("编辑资料") }
            if (!searching) IconButton({ searching = true }) { Icon(Icons.Default.Search, "搜索空间") }
            IconButton({ app.external("https://space.bilibili.com/$mid") }) { Icon(Icons.Default.Person, "网页空间") }
            SpaceExtrasMenu(uid, open)
        }
        if (layout.twoPane) {
            TwoPane(layout, primaryWeight = .34f, primary = { pane ->
                Column(pane.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) { header(true) }
            }) { pane -> Column(pane) { content() } }
        } else BoxWithConstraints(Modifier.fillMaxSize()) {
            val limit = maxHeight * .45f
            Column {
                if (!compact && !searching) ContentWidth {
                    Column(Modifier.fillMaxWidth().heightIn(max = limit).verticalScroll(rememberScrollState())) {
                        header(false)
                    }
                }
                content()
            }
        }
    }
}

@Composable
private fun SpaceHeader(mid: String, card: SpaceCard?, wide: Boolean, open: Open) {
    if (card == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val size = if (wide) 72.dp else 56.dp
        Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            if (card.face.isNotEmpty()) ContentImage(card.face, "头像", Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Default.Person, null, tint = muted)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(card.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val badges = listOfNotNull(card.level.takeIf { it >= 0 }?.let { "LV$it" }, card.vip.ifBlank { null })
            if (badges.isNotEmpty()) Text(badges.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
        }
    }
    if (card.official.isNotBlank()) Text("认证：${card.official}", Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (card.sign.isNotBlank()) Text(card.sign, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodyMedium, maxLines = if (wide) 10 else 2, overflow = TextOverflow.Ellipsis)
    val counts = listOf("关注" to card.following, "粉丝" to card.fans, "获赞" to card.likes).filter { it.second >= 0 }
    if (counts.isNotEmpty()) Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        counts.forEach { (label, value) ->
            val destination = when (label) {
                "关注" -> "followings:$mid"
                "粉丝" -> "fans:$mid"
                else -> null
            }
            Column(if (destination == null) Modifier else Modifier.clickable { open(destination) }) {
                Text(spaceCount(value), style = MaterialTheme.typography.titleSmall)
                Text(label, style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }
    }
    Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        Toggle(Shelf.FOLLOW, Entry("user:$mid", card.name, card.face, "UID $mid", mid), "本机关注")
    }
}

@Composable
private fun SpaceTab(tab: Int, mid: String, card: SpaceCard?, open: Open, select: (Int) -> Unit) {
    when (tab) {
        0 -> SpaceHomeTab(mid, open, select)
        TAB_VIDEOS -> SpaceVideos(mid, open)
        2 -> SpaceDynamicsTab(mid, card, open)
        3 -> SpaceCollectionsTab(mid, open)
        5 -> SpaceProfile(mid, card)
        6 -> SpaceArticlesTab(mid, open)
        TAB_OPUS -> SpaceOpusTab(mid, card, open)
        TAB_SEASONS -> SpaceSeasonsTab(mid, open)
        TAB_COINS -> SpaceArcsTab(mid, open, coins = true)
        else -> SpaceArcsTab(mid, open, coins = false)
    }
}

/**
 * 主页 (upstream member_home): a preview of each list the user has, with 查看更多 switching to its tab
 * (or opening the 音频 / 漫画 page).
 */
@Composable
private fun SpaceHomeTab(mid: String, open: Open, select: (Int) -> Unit) {
    val app = LocalApp.current
    val wide = rememberWindowLayout().width != WidthClass.COMPACT
    Load(mid, { app.api.guest { spaceHome(mid) } }) { home ->
        ContentWidth {
            LazyColumn(Modifier.fillMaxSize()) {
                if (home.sections.isEmpty()) item(key = "empty") { Text("主页暂无内容", Modifier.padding(20.dp)) }
                home.sections.forEach { section ->
                    item(key = "head:${section.key}") {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(section.title, style = MaterialTheme.typography.titleSmall)
                            Text(" ${section.count}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton({
                                when (section.key) {
                                    "videos" -> select(TAB_VIDEOS)
                                    "favorites" -> select(TAB_FOLDERS)
                                    "coins" -> select(TAB_COINS)
                                    "likes" -> select(TAB_LIKES)
                                    "opus" -> select(TAB_OPUS)
                                    "seasons" -> select(TAB_SEASONS)
                                    "audio" -> open("spaceExtra:audio:$mid")
                                    else -> open("spaceExtra:comic:$mid")
                                }
                            }, Modifier.semantics { contentDescription = "查看更多${section.title}" }) { Text("查看更多") }
                        }
                    }
                    when (section.key) {
                        "videos", "coins", "likes", "seasons" -> {
                            val columns = if (section.key == "seasons") 3 else 2
                            val shown = when (section.key) {
                                "videos" -> if (wide) 8 else 4
                                "seasons" -> if (wide) 6 else 3
                                else -> if (wide) 4 else 2
                            }
                            section.items.take(shown).chunked(if (wide) columns * 2 else columns).forEachIndexed { row, chunk ->
                                item(key = "row:${section.key}:$row") {
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 7.dp)) {
                                        chunk.forEach { entry -> Box(Modifier.weight(1f)) { Cover(entry, open) } }
                                        repeat((if (wide) columns * 2 else columns) - chunk.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                        "favorites" -> item(key = "row:favorites") {
                            val folder = section.items.first()
                            CoverLine(folder.title, folder.image, folder.info) { select(TAB_FOLDERS) }
                        }
                        // Upstream shows one 图文, and one 音频 or 漫画 (three on wide windows).
                        else -> items(section.items.take(if (wide && section.key != "opus") 3 else 1),
                            key = { "item:${section.key}:${it.id}" }) { EntryLine(it, open) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpaceVideos(mid: String, open: Open) {
    SpaceWebVideosTab(mid.toLong(), open, includeZones = true)
}

/**
 * 动态 (upstream member_dynamics): every page of the user's dynamics as full cards with 点赞, the pinned one
 * marked 置顶, and a search box for 空间动态搜索. On the user's own space each card can be pinned or unpinned.
 */
@Composable
private fun SpaceDynamicsTab(mid: String, card: SpaceCard?, open: Open) {
    val reader = purposeReader()
    val app = LocalApp.current
    val active = signedIn()
    val uid = mid.toLongOrNull() ?: return
    val keyboard = LocalSoftwareKeyboardController.current
    var input by rememberSaveable(mid) { mutableStateOf("") }
    var term by rememberSaveable(mid) { mutableStateOf("") }
    fun submit() {
        val text = input.trim()
        keyboard?.hide()
        input = text
        term = text
    }
    Column {
        ContentWidth {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val who = card?.name?.takeUnless { it.startsWith("UID ") }
                OutlinedTextField(input, { input = it.take(100) }, Modifier.weight(1f).semantics { contentDescription = "搜索空间动态" },
                    placeholder = { Text(if (who != null) "搜索 $who 的动态" else "搜索动态", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true, shape = RoundedCornerShape(28.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    trailingIcon = { if (input.isNotEmpty()) IconButton({ input = ""; term = "" }) {
                        Icon(Icons.Default.Clear, "清空动态搜索")
                    } })
                TextButton({ submit() }) { Text("搜索") }
            }
        }
        val query = term
        if (query.isNotEmpty()) {
            BackHandler { input = ""; term = "" }
            SpacePaged(listOf("dynSearch", reader, mid, query), open, rows = true, empty = "没有找到相关动态") { page, offset ->
                reader.read { spaceSearchDynamics(mid, query, page, offset) }
            }
        } else {
            val pinMenu: (@Composable (DynamicPost, () -> Unit) -> Unit)? = active?.takeIf { it.profile.mid == uid }?.let { owner ->
                @Composable { post: DynamicPost, reload: () -> Unit -> if (post.author.mid.toLongOrNull() == uid) SpacePinAction(owner, post, reload) }
            }
            if (active?.profile?.mid == uid) {
                TextButton({ open("dynamicCreate") }, Modifier.padding(start = 12.dp)) { Text("发动态") }
            }
            var hidden by remember(mid, active) { mutableStateOf(false) }
            if (hidden) Failure("该用户未公开这一栏") { hidden = false }
            else DynamicFeedList(listOf("spaceDynamics", mid, active), "暂无公开动态", open, active, menu = pinMenu) { offset ->
                try {
                    if (active != null) app.accounts.scoped(active) { spaceDynamics(it, uid, offset) }
                    else app.api.guest { spaceDynamics(uid, offset) }
                } catch (e: java.io.IOException) {
                    if (!e.isSpacePrivate()) throw e
                    withContext(Dispatchers.Main.immediate) { hidden = true }
                    DynamicFeedPage(emptyList(), null)
                }
            }
        }
    }
}

/** The owner's 置顶 / 取消置顶 for one card, behind a confirmation; [reload] reads the feed again afterwards. */
@Composable
private fun SpacePinAction(active: Active, post: DynamicPost, reload: () -> Unit) {
    val app = LocalApp.current
    var shown by remember(post.id) { mutableStateOf(false) }
    var ask by remember(post.id) { mutableStateOf(false) }
    Box {
        IconButton({ shown = true }) { Icon(Icons.Default.MoreVert, "动态操作") }
        DropdownMenu(shown, { shown = false }) {
            DropdownMenuItem({ Text(if (post.pinned) "取消置顶" else "置顶") }, { shown = false; ask = true })
        }
    }
    if (ask) {
        val pin = !post.pinned
        ConfirmWrite(if (pin) "置顶这条动态？" else "取消置顶？", post.shareTitle, "确定", { ask = false },
            { app.accounts.scoped(active) { pinDynamic(it, post.id, pin) } }, { ask = false; reload() })
    }
}

// 合集 / 系列 open their own page, as upstream pushes a page with the collection's videos.
@Composable
private fun SpaceCollectionsTab(mid: String, open: Open) {
    val api = LocalApp.current.api
    val uid = mid.toLongOrNull() ?: return
    ContentWidth {
        PagedList<SpaceCollection>("collections:$mid", { page -> api.guest { spaceCollections(mid, page) }.let { it.items to it.more } },
            { it.key }, "暂无公开合集或系列") { item ->
            CoverLine(item.name, item.cover,
                listOf((if (item.series) "系列" else "合集") + " · ${item.total} 个视频", item.description)
                    .filter { it.isNotBlank() }.joinToString("\n")) {
                open(spaceCollectionRoute(uid, item, withName = true))
            }
        }
    }
}

@Composable
private fun SpaceFoldersTab(
    mid: String, open: Open, folder: Long, title: String, season: Boolean,
    leave: () -> Unit, pick: (SpaceFolder) -> Unit,
) {
    val api = LocalApp.current.api
    val cell = feedCell(rememberWindowLayout())
    val scroll = rememberLazyListState()
    val created = remember(mid) { FolderSection() }
    val collected = remember(mid) { FolderSection() }
    if (folder > 0) {
        Column {
            SubHeading(title, "返回收藏夹列表", leave)
            var order by rememberSaveable(folder, season) { mutableIntStateOf(0) }
            if (!season) Choices(listOf("最近收藏", "最多播放", "最新发布"), order) { order = it }
            val sort = listOf("mtime", "view", "pubtime")[order]
            SpacePaged(listOf("folder", folder, season, sort), open, cell = cell, empty = "暂无可播放的视频") { page, _ ->
                api.guest { spaceMedia(folder, season, page, sort) }
            }
        }
        return
    }
    val sections = listOf("创建的收藏夹" to created, "订阅的合集和收藏夹" to collected)
    for ((_, section) in sections) key(section) {
        LaunchedEffect(section.page, section.attempt) {
            if (!section.loading) return@LaunchedEffect
            try {
                val batch = api.guest {
                    if (section === created) spaceFolders(mid, section.page) else spaceSubscriptions(mid, section.page)
                }
                val merged = (section.folders + batch.items).distinctBy { it.id to it.season }
                section.more = batch.more && (batch.items.isEmpty() || merged.size > section.folders.size)
                section.folders = merged
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isSpacePrivate()) section.folders = emptyList()
                section.error = e.spaceMessage()
            }
            section.loading = false
        }
    }
    ContentWidth {
        LazyColumn(Modifier.fillMaxSize(), state = scroll) {
            sections.forEach { (label, section) ->
                item(key = label) {
                    ListItem({ Text(label, style = MaterialTheme.typography.titleSmall) },
                        Modifier.clickable { section.expanded = !section.expanded },
                        trailingContent = { Text(if (section.expanded) "收起" else "展开") })
                }
                if (section.expanded) {
                    items(section.folders, key = { "$label:${it.season}:${it.id}" }) {
                        val kind = if (it.season) "合集" else "收藏夹"
                        CoverLine(it.title, it.cover,
                            listOf("$kind · ${it.count} 个内容", it.intro).filter(String::isNotBlank).joinToString("\n")) {
                            pick(it)
                        }
                    }
                    item(key = "$label:footer") {
                        val error = section.error
                        when {
                            section.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            error != null -> Failure(error) { section.load() }
                            section.more -> TextButton({ section.load(section.page + 1) }, Modifier.fillMaxWidth()) { Text("加载更多") }
                            section.folders.isEmpty() -> Text("暂无公开内容", Modifier.padding(16.dp))
                            else -> TextButton({ section.load(1) }, Modifier.fillMaxWidth()) { Text("刷新") }
                        }
                    }
                }
            }
        }
    }
}

private class FolderSection {
    var folders by mutableStateOf(emptyList<SpaceFolder>())
    var expanded by mutableStateOf(true)
    var page by mutableIntStateOf(1)
    var more by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)

    fun load(target: Int = page) {
        if (loading) return
        if (target == 1) folders = emptyList()
        loading = true
        error = null
        page = target
        attempt++
    }
}

@Composable
private fun SpaceArticlesTab(mid: String, open: Open) {
    val api = LocalApp.current.api
    SpacePaged("articles:$mid", open, rows = true, empty = "暂无公开专栏") { page, _ ->
        api.guest { spaceArticles(mid, page) }
    }
}

@Composable
private fun SpaceOpusTab(mid: String, card: SpaceCard?, open: Open) {
    val api = LocalApp.current.api
    val name = card?.name.orEmpty().takeUnless { it.startsWith("UID ") }.orEmpty()
    SpacePaged("opus:$mid", open, rows = true, empty = "暂无公开图文") { page, offset ->
        api.guest { spaceOpus(mid, page, offset, name) }
    }
}

@Composable
private fun SpaceSeasonsTab(mid: String, open: Open) {
    val api = LocalApp.current.api
    val cell = feedCell(rememberWindowLayout())
    var kind by rememberSaveable { mutableIntStateOf(0) }
    Column {
        Choices(listOf("追番", "追剧"), kind) { kind = it }
        val cinema = kind == 1
        SpacePaged(listOf("seasons", mid, cinema), open, cell = cell,
            empty = if (cinema) "暂无公开追剧" else "暂无公开追番") { page, _ ->
            api.guest { spaceSeasons(mid, cinema, page) }
        }
    }
}

@Composable
private fun SpaceArcsTab(mid: String, open: Open, coins: Boolean) {
    val api = LocalApp.current.api
    val cell = feedCell(rememberWindowLayout())
    SpacePaged(listOf(if (coins) "coins" else "likes", mid), open, cell = cell,
        empty = if (coins) "最近没有投币的视频" else "最近没有点赞的视频") { _, _ ->
        api.guest { if (coins) spaceCoinVideos(mid) else spaceLikedVideos(mid) }
    }
}

/** In-page 空间搜索: the user's videos or dynamics by keyword (upstream member_search). */
@Composable
private fun SpaceSearch(mid: String, card: SpaceCard?, open: Open, close: () -> Unit) {
    val reader = purposeReader()
    val keyboard = LocalSoftwareKeyboardController.current
    val cell = feedCell(rememberWindowLayout())
    var input by rememberSaveable { mutableStateOf("") }
    var term by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableIntStateOf(0) }
    fun submit() {
        val text = input.trim()
        if (text.isEmpty()) return
        keyboard?.hide()
        input = text
        term = text
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "关闭搜索") }
            val who = card?.name?.takeUnless { it.startsWith("UID ") }
            OutlinedTextField(input, { input = it.take(100) }, Modifier.weight(1f),
                placeholder = { Text(if (who != null) "搜索 $who 的视频或动态" else "搜索空间内容", maxLines = 1,
                    overflow = TextOverflow.Ellipsis) },
                singleLine = true, shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = { if (input.isNotEmpty()) IconButton({ input = ""; term = "" }) {
                    Icon(Icons.Default.Clear, "清空输入")
                } })
            TextButton({ submit() }) { Text("搜索") }
        }
        Choices(listOf("视频", "动态"), kind) { kind = it }
        val query = term
        if (query.isEmpty()) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("输入关键词搜索 TA 的视频或动态", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (kind == 0) SpacePaged(listOf("search", reader, mid, query, 0), open, cell = cell, empty = "没有找到相关视频") { page, _ ->
            reader.read { spaceSearchVideos(mid, query, page) }
        } else SpacePaged(listOf("search", reader, mid, query, 1), open, rows = true, empty = "没有找到相关动态") { page, offset ->
            reader.read { spaceSearchDynamics(mid, query, page, offset) }
        }
    }
}

/**
 * Paged space list with the same load-more and retry behaviour as [Feed], plus a cursor for
 * offset-paged endpoints and the "未公开" state. [rows] shows text rows instead of a cover grid.
 */
@Composable
private fun SpacePaged(
    id: Any, open: Open, rows: Boolean = false, cell: Dp = 150.dp, empty: String = "暂无内容",
    fetch: suspend (page: Int, cursor: String) -> SpacePage,
) {
    var refresh by remember { mutableIntStateOf(0) }
    key(id, refresh) {
        var entries by remember { mutableStateOf(emptyList<Entry>()) }
        var page by remember { mutableIntStateOf(1) }
        var cursor by remember { mutableStateOf("") }
        val seen = remember { mutableSetOf<String>() }
        var more by remember { mutableStateOf(true) }
        var hidden by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(page, attempt) {
            loading = true
            error = null
            val from = cursor
            val result = withContext(Dispatchers.IO) { runCatching { fetch(page, from) } }
            result.onSuccess { batch ->
                val merged = (entries + batch.items).distinctBy { it.id }
                seen.add(from)
                hidden = batch.hidden
                more = !hidden && batch.more && (merged.size > entries.size || batch.items.isEmpty()) &&
                    (batch.next.isEmpty() || batch.next !in seen)
                cursor = batch.next
                entries = if (hidden) emptyList() else merged
            }.onFailure {
                if (it is CancellationException) throw it
                if (it.isSpacePrivate()) {
                    entries = emptyList()
                    hidden = true
                    more = false
                } else error = it.readable()
            }
            loading = false
        }
        val snapshot = entries
        val footer: @Composable () -> Unit = {
            val failure = error
            when {
                failure != null -> Failure(failure) { attempt++ }
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                hidden -> Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("未公开", style = MaterialTheme.typography.bodyMedium)
                    Text("该用户未公开这一栏", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                more -> TextButton({ if (!loading) { loading = true; page++ } }, Modifier.fillMaxWidth()) { Text("加载更多") }
                snapshot.isEmpty() -> Failure(empty) { refresh++ }
                else -> TextButton({ refresh++ }, Modifier.fillMaxWidth()) { Text("刷新") }
            }
        }
        if (rows) ContentWidth {
            LazyColumn(Modifier.fillMaxSize()) {
                items(snapshot, key = { it.id }) { EntryLine(it, open) }
                item { footer() }
            }
        } else LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxSize(), contentPadding = PaddingValues(7.dp)) {
            gridItems(snapshot, key = { it.id }) { Cover(it, open) }
            item(span = { GridItemSpan(maxLineSpan) }) { footer() }
        }
    }
}

@Composable
private fun SpaceProfile(mid: String, card: SpaceCard?) {
    val app = LocalApp.current
    ContentWidth { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        ListItem({ Text("UID") }, supportingContent = { Text(mid) }, trailingContent = {
            TextButton({
                app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("UID", mid))
                app.note("已复制 UID")
            }) { Text("复制") }
        })
        if (card != null) ProfileField("昵称", card.name)
        Load(mid, {
            val result = runCatching { app.api.guest { spaceDetails(mid) } }
            (result.getOrNull() ?: SpaceDetails()) to result.isSuccess
        }) { (details, complete) ->
            ProfileField("签名", details.sign.ifBlank { card?.sign.orEmpty() })
            val level = details.level.takeIf { it >= 0 } ?: card?.level ?: -1
            if (level >= 0) ProfileField("等级", "LV$level")
            ProfileField("性别", details.sex.ifBlank { card?.sex.orEmpty() })
            ProfileField("生日", details.birthday)
            ProfileField("学校", details.school)
            ProfileField("职业", details.profession)
            ProfileField("认证", details.official.ifBlank { card?.official.orEmpty() })
            ProfileField("会员", details.vip.ifBlank { card?.vip.orEmpty() })
            ProfileField("直播", details.live)
            if (card != null && card.videos >= 0) ProfileField("投稿", "${card.videos} 个视频")
            if (!complete) Text("部分资料暂时无法读取或未公开", Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } }
}

@Composable
private fun ProfileField(label: String, value: String) {
    if (value.isBlank()) return
    ListItem({ Text(label) }, supportingContent = { Text(value) })
}

@Composable
private fun SubHeading(title: String, backLabel: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel) }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CoverLine(title: String, image: String, info: String, pick: () -> Unit) {
    ListItem({ Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) }, Modifier.clickable(onClick = pick),
        supportingContent = { if (info.isNotBlank()) Text(info, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        leadingContent = {
            Box(Modifier.size(106.dp, 66.dp).clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                if (image.isNotEmpty()) ContentImage(image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                else Icon(Icons.Default.Star, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        })
}

/** A paged text list with the same load-more and retry behaviour as [Feed]. */
@Composable
private fun <T> PagedList(
    id: Any, fetch: suspend (Int) -> Pair<List<T>, Boolean>, itemKey: (T) -> Any, empty: String,
    row: @Composable (T) -> Unit,
) {
    var refresh by remember { mutableIntStateOf(0) }
    key(id, refresh) {
        var entries by remember { mutableStateOf(emptyList<T>()) }
        var page by remember { mutableIntStateOf(1) }
        var more by remember { mutableStateOf(true) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(page, attempt) {
            loading = true
            error = null
            val result = withContext(Dispatchers.IO) { runCatching { fetch(page) } }
            result.onSuccess { (batch, next) ->
                val merged = (entries + batch).distinctBy(itemKey)
                more = next && merged.size > entries.size
                entries = merged
            }.onFailure {
                if (it is CancellationException) throw it
                if (it.isSpacePrivate()) entries = emptyList()
                error = it.spaceMessage()
            }
            loading = false
        }
        val snapshot = entries
        LazyColumn(Modifier.fillMaxSize()) {
            items(snapshot, key = itemKey) { row(it) }
            item {
                val failure = error
                when {
                    failure != null -> Failure(failure) { attempt++ }
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    snapshot.isEmpty() -> Failure(empty) { refresh++ }
                    more -> TextButton({ if (!loading) { loading = true; page++ } }, Modifier.fillMaxWidth()) { Text("加载更多") }
                    else -> TextButton({ refresh++ }, Modifier.fillMaxWidth()) { Text("刷新") }
                }
            }
        }
    }
}
