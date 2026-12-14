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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The original five tabs keep their positions; G5 tabs follow (the chip row scrolls).
private val SpaceTabs = listOf("投稿", "动态", "合集", "收藏", "资料", "专栏", "图文", "追番", "投币", "点赞")

// Falls back to the name on the first public post, as the space page did before the card existed.
private suspend fun loadSpaceCard(app: PiliApp, mid: String): SpaceCard = try {
    app.api.guest { spaceCard(mid) }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    val posts = withContext(Dispatchers.IO) { runCatching { app.api.posts(mid) }.getOrDefault(emptyList()) }
    SpaceCard(mid, posts.firstOrNull()?.by?.ifBlank { null } ?: "UID $mid")
}

@Composable
fun Member(mid: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val layout = rememberWindowLayout()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val card by produceState<SpaceCard?>(null, mid) { value = loadSpaceCard(app, mid) }
    val active = signedIn()
    val uid = mid.toLongOrNull()
    val header: @Composable (Boolean) -> Unit = { wide ->
        SpaceHeader(mid, card, wide)
        RelationLinks(mid, open)
        if (active != null && uid != null) key(active, uid) { FollowAction(active, uid) }
    }
    Column {
        Heading("UID $mid", back) {
            if (!searching) IconButton({ searching = true }) { Icon(Icons.Default.Search, "搜索空间") }
            IconButton({ app.external("https://space.bilibili.com/$mid") }) { Icon(Icons.Default.Person, "网页空间") }
            if (uid != null) SpaceExtrasMenu(uid, open)
        }
        if (searching && !layout.twoPane) {
            // Compact windows give the whole page below the heading to the search.
            SpaceSearch(mid, card, open) { searching = false }
        } else if (layout.twoPane) {
            // Wide windows keep the profile column on the left and the selected tab on the right.
            TwoPane(layout, primaryWeight = .34f, primary = { pane ->
                Column(pane.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) { header(true) }
            }) { pane ->
                Column(pane) {
                    if (searching) SpaceSearch(mid, card, open) { searching = false }
                    else {
                        Choices(SpaceTabs, tab) { tab = it }
                        SpaceTab(tab, mid, card, open)
                    }
                }
            }
        } else {
            ContentWidth { Column(Modifier.fillMaxWidth()) {
                header(false)
                Choices(SpaceTabs, tab) { tab = it }
            } }
            SpaceTab(tab, mid, card, open)
        }
    }
}

@Composable
private fun SpaceHeader(mid: String, card: SpaceCard?, wide: Boolean) {
    if (card == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val size = if (wide) 72.dp else 56.dp
        Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            if (card.face.isNotEmpty()) AsyncImage(card.face, "头像", Modifier.matchParentSize(), contentScale = ContentScale.Crop)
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
            Column {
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
private fun SpaceTab(tab: Int, mid: String, card: SpaceCard?, open: Open) {
    when (tab) {
        0 -> SpaceVideos(mid, open)
        1 -> SpacePosts(mid, open)
        2 -> SpaceCollectionsTab(mid, open)
        3 -> SpaceFoldersTab(mid, open)
        4 -> SpaceProfile(mid, card)
        5 -> SpaceArticlesTab(mid, open)
        6 -> SpaceOpusTab(mid, card, open)
        7 -> SpaceSeasonsTab(mid, open)
        8 -> SpaceArcsTab(mid, open, coins = true)
        else -> SpaceArcsTab(mid, open, coins = false)
    }
}

@Composable
private fun SpaceVideos(mid: String, open: Open) {
    val api = LocalApp.current.api
    val cell = feedCell(rememberWindowLayout())
    var order by rememberSaveable { mutableIntStateOf(0) }
    Column {
        Choices(listOf("最新发布", "最多播放"), order) { order = it }
        val sort = if (order == 1) "click" else "pubdate"
        Feed(listOf("space", mid, sort), open, cell = cell) { page -> api.guest { spaceVideos(mid, page, sort) } }
    }
}

// Same behaviour as the 动态 tab's Posts in Personal.kt: the first page of public posts with a refresh button.
@Composable
private fun SpacePosts(mid: String, open: Open) {
    val api = LocalApp.current.api
    var revision by remember { mutableIntStateOf(0) }
    Load(mid to revision, { api.posts(mid) }) {
        ContentWidth {
            LazyColumn {
                item { TextButton({ revision++ }) { Text("刷新") } }
                if (it.isEmpty()) item { Text("暂无公开动态", Modifier.padding(16.dp)) }
                items(it) { entry -> EntryLine(entry, open) }
            }
        }
    }
}

@Composable
private fun SpaceCollectionsTab(mid: String, open: Open) {
    val api = LocalApp.current.api
    val cell = feedCell(rememberWindowLayout())
    var chosen by rememberSaveable { mutableStateOf("") }
    var chosenName by rememberSaveable { mutableStateOf("") }
    val current = chosen.substringAfter(':').toLongOrNull()?.let {
        SpaceCollection(it, chosen.startsWith("series:"), chosenName)
    }
    BackHandler(current != null) { chosen = "" }
    if (current == null) ContentWidth {
        PagedList<SpaceCollection>("collections:$mid", { page -> api.guest { spaceCollections(mid, page) }.let { it.items to it.more } },
            { it.key }, "暂无公开合集或系列") { item ->
            CoverLine(item.name, item.cover,
                listOf((if (item.series) "系列" else "合集") + " · ${item.total} 个视频", item.description)
                    .filter { it.isNotBlank() }.joinToString("\n")) {
                chosenName = item.name
                chosen = item.key
            }
        }
    } else Column {
        SubHeading(current.name, "返回合集列表") { chosen = "" }
        Feed(current.key, open, cell = cell) { page -> api.guest { spaceCollectionVideos(mid, current, page) } }
    }
}

@Composable
private fun SpaceFoldersTab(mid: String, open: Open) {
    val api = LocalApp.current.api
    val cell = feedCell(rememberWindowLayout())
    var chosen by rememberSaveable { mutableLongStateOf(0L) }
    var chosenName by rememberSaveable { mutableStateOf("") }
    BackHandler(chosen > 0) { chosen = 0L }
    if (chosen <= 0) ContentWidth {
        PagedList<SpaceFolder>("folders:$mid", { page -> api.guest { spaceFolders(mid, page) }.let { it.items to it.more } },
            { it.id }, "暂无公开收藏夹") { folder ->
            CoverLine(folder.title, folder.cover,
                listOf("${folder.count} 个内容", folder.intro).filter { it.isNotBlank() }.joinToString("\n")) {
                chosenName = folder.title
                chosen = folder.id
            }
        }
    } else Column {
        val folder = chosen
        SubHeading(chosenName, "返回收藏夹列表") { chosen = 0L }
        Feed("folder:$folder", open, cell = cell) { page -> api.guest { spaceFolderVideos(folder, page) } }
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
    val api = LocalApp.current.api
    val keyboard = LocalSoftwareKeyboardController.current
    val cell = feedCell(rememberWindowLayout())
    var input by rememberSaveable { mutableStateOf("") }
    var term by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(onBack = close)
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
        } else if (kind == 0) SpacePaged(listOf("search", mid, query, 0), open, cell = cell, empty = "没有找到相关视频") { page, _ ->
            api.guest { spaceSearchVideos(mid, query, page) }
        } else SpacePaged(listOf("search", mid, query, 1), open, rows = true, empty = "没有找到相关动态") { page, offset ->
            api.guest { spaceSearchDynamics(mid, query, page, offset) }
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
                more = batch.more && merged.size > entries.size
                hidden = batch.hidden && merged.isEmpty()
                cursor = batch.next
                entries = merged
            }.onFailure { error = it.readable() }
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
                snapshot.isEmpty() -> Failure(empty) { refresh++ }
                more -> TextButton({ page++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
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
                if (image.isNotEmpty()) AsyncImage(image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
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
            }.onFailure { error = it.readable() }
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
                    more -> TextButton({ page++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                    else -> TextButton({ refresh++ }, Modifier.fillMaxWidth()) { Text("刷新") }
                }
            }
        }
    }
}
