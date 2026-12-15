package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException

/**
 * 动态 detail for "dynamic:<id>", 话题 for "topic:<id>" and 推荐话题 for "topics".
 * Ported from upstream lib/pages/dynamics_detail, lib/pages/dynamics_topic and lib/pages/dynamics_topic_rcmd,
 * read-only: no like, repost or follow.
 */
@Composable
internal fun DynamicPage(route: String, open: Open, back: () -> Unit) {
    if (route.startsWith("topic:")) {
        DynamicTopicPage(route, open, back)
        return
    }
    if (route == "topics") {
        DynamicTopicRecommendPage(open, back)
        return
    }
    val app = LocalApp.current
    val id = route.substringAfter(':').takeIf(::validDynamicId)
    var title by remember(route) { mutableStateOf("") }
    val url = "https://t.bilibili.com/${id.orEmpty()}"
    Column(Modifier.fillMaxSize()) {
        Heading("动态", back) {
            if (id != null) {
                if (signedIn() != null) TextButton({ open("dynamicRepost:$id") }) { Text("转发动态") }
                DynamicShare(title, url, "分享动态")
                var more by remember { mutableStateOf(false) }
                Box {
                    IconButton({ more = true }) { Icon(Icons.Default.MoreVert, "更多") }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem({ Text("在浏览器打开") }, { more = false; app.external(url) })
                        if (signedIn() != null) DropdownMenuItem({ Text("分享给联系人") }, { more = false; open("share:dynamic:$id") })
                        DropdownMenuItem({ Text("保存为图片") }, { more = false; open("save:dynamic:$id") })
                    }
                }
            }
        }
        if (id == null) Text("无效的动态编号", Modifier.padding(20.dp))
        else Load(id, { app.api.guest { dynamic(id) } }) { post ->
            LaunchedEffect(post) { title = post.shareTitle }
            DynamicContent(post, open)
        }
    }
}

@Composable
private fun DynamicShare(title: String, url: String, label: String) {
    val app = LocalApp.current
    IconButton({
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, if (title.isBlank()) url else "$title $url")
        }
        app.startActivity(Intent.createChooser(send, label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }) { Icon(Icons.Default.Share, label) }
}

private fun statsText(post: DynamicPost) =
    "转发 ${countText(post.forwards)} · 评论 ${countText(post.comments)} · 点赞 ${countText(post.likes)}"

// Body and 评论/转发/点赞 sit side by side on two-pane windows; compact windows switch with chips.
@Composable
private fun DynamicContent(post: DynamicPost, open: Open) {
    val layout = rememberWindowLayout()
    val labels = listOf("评论" to post.comments, "转发" to post.forwards, "点赞" to post.likes)
        .map { (name, count) -> if (count > 0) "$name ${countText(count)}" else name }
    // 0 is 正文, 1..3 are the lists; kept across rotation, where 正文 maps to 评论 beside the body.
    var tab by rememberSaveable(post.id) { mutableIntStateOf(0) }
    if (layout.twoPane) TwoPane(layout, Modifier.fillMaxSize(), primaryWeight = .58f,
        primary = { DynamicBody(post, open, it) }) { pane ->
        Column(pane) {
            val side = (tab - 1).coerceAtLeast(0)
            Choices(labels, side) { tab = it + 1 }
            DynamicTab(post, side, open, Modifier.weight(1f))
        }
    }
    else Column(Modifier.fillMaxSize()) {
        Choices(listOf("正文") + labels, tab) { tab = it }
        if (tab == 0) DynamicBody(post, open, Modifier.weight(1f))
        else DynamicTab(post, tab - 1, open, Modifier.weight(1f))
    }
}

@Composable
private fun DynamicTab(post: DynamicPost, tab: Int, open: Open, modifier: Modifier) {
    when (tab) {
        0 -> if (post.commentId > 0 && post.commentType > 0) {
            ReplyList(post.commentId, post.commentType, open, modifier)
        } else {
            Box(modifier.fillMaxWidth()) { Text("评论区不可用", Modifier.padding(16.dp)) }
        }
        1 -> DynamicPeopleList("repost:${post.id}", "暂无转发", open, modifier) { repostList(post.id, it) }
        else -> DynamicPeopleList("like:${post.id}", "暂无点赞", open, modifier) { likeList(post.id, it) }
    }
}

@Composable
private fun DynamicBody(post: DynamicPost, open: Open, modifier: Modifier = Modifier) {
    var viewing by remember(post.id) { mutableStateOf<Pair<List<DynamicPicture>, Int>?>(null) }
    val view: (List<DynamicPicture>, Int) -> Unit = { pictures, index -> viewing = pictures to index }
    ContentWidth(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "author") { DynamicAuthor(post.author, post.time, open) }
            item(key = "main") { DynamicMain(post, open, false, view) }
            val original = post.original
            if (original != null) item(key = "original") { DynamicOriginal(original, open, view) }
            val topic = post.topic
            if (topic != null) item(key = "topic") {
                AssistChip({ open("topic:${topic.id}") }, { Text("# ${topic.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
            item(key = "stats") {
                Text(statsText(post), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    viewing?.let { (pictures, index) -> DynamicPictureViewer(pictures, index) { viewing = null } }
}

@Composable
private fun DynamicAvatar(face: String, size: Dp) {
    val shape = Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
    if (face.isNotEmpty()) AsyncImage(face, null, shape, contentScale = ContentScale.Crop) else Box(shape)
}

@Composable
private fun DynamicAuthor(user: DynamicUser, time: String, open: Open, size: Dp = 40.dp) {
    val route = user.route
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
        .clickable(enabled = route != null) { route?.let(open) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DynamicAvatar(user.face, size)
        Column(Modifier.padding(start = 10.dp).weight(1f)) {
            Text(user.name.ifBlank { "未知用户" }, color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (time.isNotBlank()) Text(time, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Title, text, pictures and cards of a dynamic. [nested] is the forwarded original inside another card. */
@Composable
private fun DynamicMain(post: DynamicPost, open: Open, nested: Boolean, view: (List<DynamicPicture>, Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val colors = MaterialTheme.colorScheme
        if (post.notice.isNotBlank()) Text(post.notice, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (post.title.isNotBlank()) {
            val title: @Composable () -> Unit = {
                Text(post.title, style = if (nested) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium)
            }
            if (nested) title() else SelectionContainer { title() }
        }
        if (post.text.isNotBlank()) DynamicRichTextView(post.text, post.links, open, !nested,
            if (nested) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge)
        if (post.pictures.isNotEmpty()) DynamicPictureGrid(post.pictures, nested) { view(post.pictures, it) }
        post.target?.let { DynamicTargetCard(it, open) }
        post.extra?.let { DynamicTargetCard(it, open) }
        if (post.notice.isBlank() && post.title.isBlank() && post.text.isBlank() && post.pictures.isEmpty() &&
            post.target == null && post.extra == null && post.original == null)
            Text("暂无可显示的内容，可在浏览器中查看", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DynamicRichTextView(text: String, links: List<DynamicLink>, open: Open, selectable: Boolean, style: TextStyle) {
    val color = MaterialTheme.colorScheme.primary
    val current by rememberUpdatedState(open)
    val annotated = remember(text, links, color) {
        buildAnnotatedString {
            append(text)
            links.forEach { link ->
                if (link.start >= 0 && link.start < link.end && link.end <= text.length && link.route.isNotEmpty())
                    addLink(LinkAnnotation.Clickable(link.route, TextLinkStyles(SpanStyle(color = color))) {
                        current(link.route)
                    }, link.start, link.end)
            }
        }
    }
    if (selectable) SelectionContainer { Text(annotated, style = style) } else Text(annotated, style = style)
}

@Composable
private fun DynamicPictureGrid(pictures: List<DynamicPicture>, nested: Boolean, view: (Int) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    val background = MaterialTheme.colorScheme.surfaceVariant
    val bound = Modifier.widthIn(max = if (nested) 360.dp else 480.dp)
    if (pictures.size == 1) {
        val picture = pictures.single()
        // Very tall or wide pictures are cropped here; the viewer shows them whole.
        val ratio = if (picture.width > 0 && picture.height > 0)
            (picture.width.toFloat() / picture.height).coerceIn(.6f, 2.4f) else 1.5f
        AsyncImage(picture.url, "动态图片", bound.fillMaxWidth().aspectRatio(ratio).clip(shape).background(background)
            .clickable { view(0) }, contentScale = ContentScale.Crop)
        return
    }
    val columns = if (pictures.size == 2 || pictures.size == 4) 2 else 3
    Column(bound.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        pictures.chunked(columns).forEachIndexed { row, chunk ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                chunk.forEachIndexed { column, picture ->
                    val index = row * columns + column
                    AsyncImage(picture.url, "动态图片 ${index + 1}", Modifier.weight(1f).aspectRatio(1f).clip(shape)
                        .background(background).clickable { view(index) }, contentScale = ContentScale.Crop)
                }
                repeat(columns - chunk.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun DynamicPictureViewer(pictures: List<DynamicPicture>, start: Int, dismiss: () -> Unit) {
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialPage = start.coerceIn(0, pictures.lastIndex.coerceAtLeast(0))) { pictures.size }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                AsyncImage(pictures[page].url, "动态图片 ${page + 1}", Modifier.fillMaxSize().clickable(onClick = dismiss),
                    contentScale = ContentScale.Fit)
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("${pager.currentPage + 1} / ${pictures.size}", Modifier.weight(1f).padding(start = 12.dp), color = Color.White)
                IconButton(dismiss) { Icon(Icons.Default.Close, "关闭", tint = Color.White) }
            }
        }
    }
}

@Composable
private fun DynamicTargetCard(target: DynamicTarget, open: Open) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = { if (target.route.isNotEmpty()) open(target.route) }, modifier = Modifier.fillMaxWidth(),
        enabled = target.route.isNotEmpty(), shape = RoundedCornerShape(10.dp), color = colors.surfaceContainer) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (target.cover.isNotEmpty()) AsyncImage(target.cover, null,
                Modifier.size(112.dp, 70.dp).clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant),
                contentScale = ContentScale.Crop)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(target.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                val meta = listOf(target.kind, target.info).filter(String::isNotBlank).joinToString(" · ")
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DynamicOriginal(original: DynamicPost, open: Open, view: (List<DynamicPicture>, Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val canOpen = original.id.isNotEmpty() && original.notice.isBlank()
    Surface(onClick = { if (canOpen) open("dynamic:${original.id}") }, modifier = Modifier.fillMaxWidth(), enabled = canOpen,
        shape = RoundedCornerShape(10.dp), color = colors.surfaceContainer.copy(alpha = .6f)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (original.author.name.isNotBlank()) DynamicAuthor(original.author, original.time, open, 28.dp)
            DynamicMain(original, open, true, view)
        }
    }
}

/** Appending 转发 or 点赞 list. [fetch] gets the page after an offset cursor ("" for the first). */
@Composable
private fun DynamicPeopleList(id: String, empty: String, open: Open, modifier: Modifier, fetch: Bili.(String) -> DynamicPeople) {
    val api = LocalApp.current.api
    key(id) {
        var people by remember { mutableStateOf(emptyList<DynamicPerson>()) }
        var offset by remember { mutableStateOf<String?>("") }
        var total by remember { mutableStateOf(0L) }
        var error by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }
        var count by remember { mutableIntStateOf(0) }
        LaunchedEffect(count) {
            val next = offset ?: return@LaunchedEffect
            try {
                val page = api.guest { fetch(next) }
                people = people + page.people
                offset = page.next
                if (page.total > 0) total = page.total
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            }
            loading = false
        }
        LazyColumn(modifier.fillMaxSize()) {
            if (total > 0) item { Text("共 ${countText(total)} 条", Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge) }
            items(people) { DynamicPersonRow(it, open) }
            item {
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    error != null -> Failure(error!!) { loading = true; error = null; count++ }
                    offset != null -> TextButton({ loading = true; count++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                    people.isEmpty() -> Text(empty, Modifier.padding(16.dp))
                }
            }
        }
    }
}

@Composable
private fun DynamicPersonRow(person: DynamicPerson, open: Open) {
    ListItem({
        Text(person.user.name.ifBlank { "未知用户" }, color = MaterialTheme.colorScheme.primary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }, Modifier.clickable(enabled = person.route.isNotEmpty()) { open(person.route) },
        supportingContent = if (person.text.isBlank() && person.time.isBlank()) null else {
            {
                Column {
                    if (person.text.isNotBlank()) Text(person.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    if (person.time.isNotBlank()) Text(person.time, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        leadingContent = { DynamicAvatar(person.user.face, 40.dp) })
}

/** A dynamic in a feed: author, a few lines and thumbnails; the whole card opens the detail page. */
@Composable
private fun DynamicFeedCard(post: DynamicPost, open: Open) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clickable { open("dynamic:${post.id}") }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DynamicAuthor(post.author, post.time, open, 32.dp)
        if (post.title.isNotBlank()) Text(post.title, style = MaterialTheme.typography.titleSmall, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
        if (post.text.isNotBlank()) Text(post.text, style = MaterialTheme.typography.bodyMedium, maxLines = 6,
            overflow = TextOverflow.Ellipsis)
        if (post.pictures.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            post.pictures.take(3).forEach {
                AsyncImage(it.url, null, Modifier.size(88.dp).clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant),
                    contentScale = ContentScale.Crop)
            }
            if (post.pictures.size > 3) Text("+${post.pictures.size - 3}", Modifier.align(Alignment.CenterVertically),
                color = colors.onSurfaceVariant)
        }
        post.target?.let {
            Text("${it.kind} · ${it.title}", color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        post.original?.let { original ->
            val text = original.notice.ifBlank { listOf(original.title, original.text, original.target?.title.orEmpty())
                .firstOrNull(String::isNotBlank).orEmpty() }
            Text(buildString {
                if (original.author.name.isNotBlank()) append("@").append(original.author.name).append("：")
                append(text)
            }, Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(6.dp)).padding(8.dp),
                style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Text(statsText(post), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun DynamicTopicPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val id = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
    var header by remember(route) { mutableStateOf<DynamicTopic?>(null) }
    val url = "https://m.bilibili.com/topic-detail?topic_id=${id ?: 0}"
    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        // Optional: a failure only leaves out the name and description.
        header = try { app.api.guest { topicHeader(id) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    Column(Modifier.fillMaxSize()) {
        Heading(header?.name?.let { "#$it" } ?: "话题", back) {
            if (id != null) {
                if (signedIn() != null) TextButton({ open("dynamicCreate:topic:$id" + header?.name?.let { ":$it" }.orEmpty()) }) { Text("参与话题") }
                DynamicShare(header?.name.orEmpty(), url, "分享话题")
                TextButton({ app.external(url) }) { Text("在浏览器打开") }
            }
        }
        if (id == null) {
            Text("无效的话题编号", Modifier.padding(20.dp))
            return@Column
        }
        var sort by rememberSaveable(id) { mutableIntStateOf(0) }
        var sorts by remember(id) { mutableStateOf(emptyList<DynamicTopicSort>()) }
        var shown by remember(id) { mutableIntStateOf(0) }
        ContentWidth(Modifier.fillMaxSize()) {
            key(id, sort) {
                var posts by remember { mutableStateOf(emptyList<DynamicPost>()) }
                var offset by remember { mutableStateOf<String?>("") }
                var error by remember { mutableStateOf<String?>(null) }
                var loading by remember { mutableStateOf(true) }
                var count by remember { mutableIntStateOf(0) }
                LaunchedEffect(count) {
                    val next = offset ?: return@LaunchedEffect
                    try {
                        val page = app.api.guest { topic(id, sort, next) }
                        posts = (posts + page.posts).distinctBy { it.id }
                        offset = page.next
                        if (page.sorts.isNotEmpty()) sorts = page.sorts
                        shown = page.sort
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.readable()
                    }
                    loading = false
                }
                // The sort chips stay above the list so they never scroll away or wait on item composition.
                Column(Modifier.fillMaxSize()) {
                    if (sorts.size > 1) Choices(sorts.map { it.name }, sorts.indexOfFirst { it.value == shown }) { index ->
                        sorts.getOrNull(index)?.let { sort = it.value }
                    }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        val about = header
                        if (about != null && (about.description.isNotBlank() || about.views > 0 || about.discussions > 0))
                            item(key = "header") { DynamicTopicHeader(about) }
                        items(posts, key = { it.id }) { post ->
                            DynamicFeedCard(post, open)
                            HorizontalDivider()
                        }
                        item(key = "footer") {
                            when {
                                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                error != null -> Failure(error!!) { loading = true; error = null; count++ }
                                offset != null -> TextButton({ loading = true; count++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                                posts.isEmpty() -> Text("暂无动态", Modifier.padding(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DynamicTopicHeader(topic: DynamicTopic) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (topic.description.isNotBlank()) SelectionContainer {
            Text(topic.description, style = MaterialTheme.typography.bodyMedium)
        }
        val numbers = listOfNotNull(
            if (topic.views > 0) "${countText(topic.views)}浏览" else null,
            if (topic.discussions > 0) "${countText(topic.discussions)}讨论" else null).joinToString(" · ")
        if (numbers.isNotEmpty()) Text(numbers, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DynamicTopicRecommendPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    Column(Modifier.fillMaxSize()) {
        Heading("推荐话题", back)
        Load("topics", { app.api.guest { topicRecommend() } }) { topics ->
            ContentWidth(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (topics.isEmpty()) item(key = "empty") { Text("暂无推荐话题", Modifier.padding(16.dp)) }
                    items(topics, key = { it.id }) { topic ->
                        val numbers = listOfNotNull(
                            if (topic.views > 0) "${countText(topic.views)}浏览" else null,
                            if (topic.discussions > 0) "${countText(topic.discussions)}讨论" else null).joinToString(" · ")
                        ListItem({ Text("# ${topic.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            Modifier.clickable { open("topic:${topic.id}") },
                            supportingContent = if (numbers.isEmpty()) null else { { Text(numbers) } })
                    }
                }
            }
        }
    }
}
