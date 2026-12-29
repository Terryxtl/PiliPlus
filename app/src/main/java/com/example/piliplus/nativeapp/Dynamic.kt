package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 动态 detail for "dynamic:<id>", 话题 for "topic:<id>" and 推荐话题 for "topics", plus the feed cards and
 * lists shared with the 动态 tab and the user space. Ported from upstream lib/pages/dynamics_detail,
 * lib/pages/dynamics_topic, lib/pages/dynamics_topic_rcmd and lib/pages/dynamics/widgets. 点赞 and 置顶
 * are sent only after a confirmation; 转发 opens the repost editor.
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
    val id = route.substringAfter(':').substringBefore('?').takeIf(::validDynamicId)
    val active = signedIn()
    var post by remember(route, active) { mutableStateOf<DynamicPost?>(null) }
    val url = "https://t.bilibili.com/${id.orEmpty()}"
    Column(Modifier.fillMaxSize()) {
        Heading("动态", back) {
            if (id != null) {
                if (signedIn() != null) TextButton({ open("dynamicRepost:$id") }) { Text("转发动态") }
                val current = post
                DynamicShare(current?.shareTitle.orEmpty(), url, "分享动态")
                if (active != null && current != null) {
                    key(active, id) {
                        DynamicManagement(active, current, open, { post = it }, back) { close ->
                            DropdownMenuItem({ Text("在浏览器打开") }, { close(); app.external(url) })
                            DropdownMenuItem({ Text("分享给联系人") }, { close(); open("share:dynamic:$id") })
                            DropdownMenuItem({ Text("保存为图片") }, { close(); open("save:dynamic:$id") })
                        }
                    }
                } else {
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
        }
        if (id == null) Text("无效的动态编号", Modifier.padding(20.dp))
        else Load(id to active, { loadDynamic(app, active, id) }) { loaded ->
            LaunchedEffect(loaded) { post = loaded }
            val current = post ?: loaded
            DynamicContent(current, open, route) {
                if (active != null) DynamicLikeButton(active, current) { post = it }
            }
        }
    }
}

// Signed in, the detail is read with the account so the 点赞 state is right; a failure falls back to the guest read.
private suspend fun loadDynamic(app: PiliApp, active: Active?, id: String): DynamicPost {
    if (active != null) try {
        return app.socialRead(active) { dynamicDetail(it, id) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
    return app.api.guest { dynamic(id) }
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
private fun DynamicContent(post: DynamicPost, open: Open, route: String, actions: @Composable () -> Unit = {}) {
    val layout = rememberWindowLayout()
    val labels = listOf("评论" to post.comments, "转发" to post.forwards, "点赞" to post.likes)
        .map { (name, count) -> if (count > 0) "$name ${countText(count)}" else name }
    // 0 is 正文, 1..3 are the lists; kept across rotation, where 正文 maps to 评论 beside the body.
    var tab by rememberSaveable(post.id) { mutableIntStateOf(if (route.option("root") == null) 0 else 1) }
    if (layout.twoPane) TwoPane(layout, Modifier.fillMaxSize(), primaryWeight = .58f,
        primary = { DynamicBody(post, open, it, actions) }) { pane ->
        Column(pane) {
            val side = (tab - 1).coerceAtLeast(0)
            Choices(labels, side) { tab = it + 1 }
            DynamicTab(post, side, open, Modifier.weight(1f), route)
        }
    }
    else Column(Modifier.fillMaxSize()) {
        Choices(listOf("正文") + labels, tab) { tab = it }
        if (tab == 0) DynamicBody(post, open, Modifier.weight(1f), actions)
        else DynamicTab(post, tab - 1, open, Modifier.weight(1f), route)
    }
}

@Composable
private fun DynamicTab(post: DynamicPost, tab: Int, open: Open, modifier: Modifier, route: String) {
    when (tab) {
        0 -> if (post.commentId > 0 && post.commentType > 0) {
            ReplyList(post.commentId, post.commentType, open, modifier, route.option("root"), route.option("reply"),
                ownerMid = post.author.mid.toLongOrNull() ?: 0L)
        } else {
            Box(modifier.fillMaxWidth()) { Text("评论区不可用", Modifier.padding(16.dp)) }
        }
        1 -> DynamicPeopleList("repost:${post.id}", "暂无转发", open, modifier) { repostList(post.id, it) }
        else -> DynamicPeopleList("like:${post.id}", "暂无点赞", open, modifier) { likeList(post.id, it) }
    }
}

@Composable
private fun DynamicBody(post: DynamicPost, open: Open, modifier: Modifier = Modifier, actions: @Composable () -> Unit = {}) {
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
            item(key = "actions") { actions() }
        }
    }
    viewing?.let { (pictures, index) -> DynamicPictureViewer(pictures, index) { viewing = null } }
}

@Composable
private fun DynamicAvatar(face: String, size: Dp) {
    val shape = Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
    if (face.isNotEmpty()) ContentImage(face, null, shape, contentScale = ContentScale.Crop) else Box(shape)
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
private fun DynamicMain(post: DynamicPost, open: Open, nested: Boolean, view: (List<DynamicPicture>, Int) -> Unit,
                        selectable: Boolean = !nested) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val colors = MaterialTheme.colorScheme
        if (post.onlyMe) Text("仅自己可见", color = colors.primary, style = MaterialTheme.typography.labelMedium)
        if (post.notice.isNotBlank()) Text(post.notice, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (post.title.isNotBlank()) {
            val title: @Composable () -> Unit = {
                Text(post.title, style = if (nested) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium)
            }
            if (selectable) SelectionContainer { title() } else title()
        }
        if (post.text.isNotBlank()) {
            val app = LocalApp.current
            val active = signedIn()
            var picturesId by remember(post.id, active) { mutableStateOf<String?>(null) }
            val cache = remember(post.id, active) { mutableMapOf<String, List<DynamicPicture>>() }
            DynamicRichTextView(post.text, if (post.notice.isBlank()) post.links else emptyList(), { route ->
                if (route.startsWith("dynamicPictures:")) picturesId = route.substringAfter(':')
                else open(route)
            }, selectable, if (nested) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge)
            picturesId?.let { id ->
                var error by remember(id) { mutableStateOf<String?>(null) }
                LaunchedEffect(id) {
                    try {
                        val pictures = cache[id] ?: app.dynamicPictures(active, id).also { cache[id] = it }
                        view(pictures, 0)
                        picturesId = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.readable()
                    }
                }
                AlertDialog({ picturesId = null }, text = { Text(error ?: "正在加载图片…") },
                    confirmButton = { TextButton({ picturesId = null }) { Text(if (error == null) "取消" else "关闭") } })
            }
        }
        if (post.pictures.isNotEmpty()) DynamicPictureGrid(post.pictures, nested) { view(post.pictures, it) }
        post.target?.let { DynamicTargetCard(it, open) }
        post.extra?.takeUnless { it.kind == "投票" && post.voteId != null }?.let { DynamicTargetCard(it, open) }
        post.attachments.forEach { AttachmentCard(it, open) }
        if (post.notice.isBlank()) {
            post.voteId?.let { PollCard(post, it, open) }
            if (post.unknownAttachment && post.attachments.isEmpty() && post.extra == null && post.id.isNotEmpty()) {
                Text("暂不支持此附卡", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (post.notice.isBlank() && post.title.isBlank() && post.text.isBlank() && post.pictures.isEmpty() &&
            post.target == null && post.extra == null && !post.unknownAttachment && post.original == null)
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
        ContentImage(picture.url, "动态图片", bound.fillMaxWidth().aspectRatio(ratio).clip(shape).background(background)
            .pictureTap(pictures, 0, view), contentScale = ContentScale.Crop)
        return
    }
    val columns = if (pictures.size == 2 || pictures.size == 4) 2 else 3
    Column(bound.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        pictures.chunked(columns).forEachIndexed { row, chunk ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                chunk.forEachIndexed { column, picture ->
                    val index = row * columns + column
                    ContentImage(picture.url, "动态图片 ${index + 1}", Modifier.weight(1f).aspectRatio(1f).clip(shape)
                        .background(background).pictureTap(pictures, index, view), contentScale = ContentScale.Crop)
                }
                repeat(columns - chunk.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun DynamicPictureViewer(pictures: List<DynamicPicture>, start: Int, dismiss: () -> Unit) {
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialPage = start.coerceIn(0, pictures.lastIndex.coerceAtLeast(0))) { pictures.size }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                Box(Modifier.fillMaxSize().clickable(onClick = dismiss)) {
                    ContentImage(pictures[page].url, "动态图片 ${page + 1}", Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit, preview = true)
                    MotionPreview(pictures[page], pager.settledPage == page)
                }
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("${pager.currentPage + 1} / ${pictures.size}", Modifier.weight(1f).padding(start = 12.dp), color = Color.White)
                TextButton(pictureMenu(pictures, pager.currentPage)) { Text("图片操作", color = Color.White) }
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
            if (target.cover.isNotEmpty()) ContentImage(target.cover, null,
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

/**
 * A dynamic in a feed, as upstream DynamicPanel: author (with 置顶), text, pictures, cards and the whole
 * forwarded original, then 转发 / 评论 / 点赞. The card opens the detail page. [changed] receives the post
 * after a confirmed 点赞; [menu] adds actions beside the author (the space owner's 置顶).
 */
@Composable
internal fun DynamicCard(
    post: DynamicPost, open: Open, active: Active?, changed: (DynamicPost) -> Unit = {},
    menu: (@Composable () -> Unit)? = null, removed: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    var viewing by remember(post.id) { mutableStateOf<Pair<List<DynamicPicture>, Int>?>(null) }
    val view: (List<DynamicPicture>, Int) -> Unit = { pictures, index -> viewing = pictures to index }
    Column(Modifier.fillMaxWidth().clickable { open("dynamic:${post.id}") }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { DynamicAuthor(post.author, post.time, open, 32.dp) }
            if (post.pinned) Text("置顶", Modifier.padding(horizontal = 6.dp)
                .background(colors.primaryContainer, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                color = colors.onPrimaryContainer, style = MaterialTheme.typography.labelSmall)
            menu?.invoke()
            if (active != null && removed != null && (post.ownedBy(active.profile.mid) || post.author.route != null))
                key(active, post.id) { DynamicManagement(active, post, open, changed, removed) }
        }
        DynamicMain(post, open, false, view, selectable = false)
        post.original?.let { DynamicOriginal(it, open, view) }
        post.topic?.let { topic ->
            AssistChip({ open("topic:${topic.id}") }, { Text("# ${topic.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ open(if (active != null) "dynamicRepost:${post.id}" else "dynamic:${post.id}") },
                Modifier.semantics { contentDescription = "转发" }) {
                Text(if (post.forwards > 0) "转发 ${countText(post.forwards)}" else "转发", style = MaterialTheme.typography.labelLarge)
            }
            TextButton({ open("dynamic:${post.id}") }, Modifier.semantics { contentDescription = "评论" }) {
                Text(if (post.comments > 0) "评论 ${countText(post.comments)}" else "评论", style = MaterialTheme.typography.labelLarge)
            }
            if (active != null) DynamicLikeButton(active, post, changed)
            else Text(if (post.likes > 0) "点赞 ${countText(post.likes)}" else "点赞", Modifier.padding(horizontal = 12.dp),
                style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        }
    }
    viewing?.let { (pictures, index) -> DynamicPictureViewer(pictures, index) { viewing = null } }
}

/** 点赞 / 取消点赞 behind a confirmation; [changed] gets the updated post once the service accepts it. */
@Composable
internal fun DynamicLikeButton(active: Active, post: DynamicPost, changed: (DynamicPost) -> Unit) {
    val app = LocalApp.current
    val colors = MaterialTheme.colorScheme
    var ask by remember(post.id) { mutableStateOf(false) }
    TextButton({ ask = true }, Modifier.semantics { contentDescription = if (post.liked) "取消点赞" else "点赞" }) {
        Icon(Icons.Default.ThumbUp, null, Modifier.size(18.dp), tint = if (post.liked) colors.primary else colors.onSurfaceVariant)
        Text(if (post.likes > 0) countText(post.likes) else "赞", Modifier.padding(start = 4.dp),
            color = if (post.liked) colors.primary else colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
    }
    if (ask) {
        val like = !post.liked
        ConfirmWrite(if (like) "点赞这条动态？" else "取消点赞？", post.shareTitle, "确定", { ask = false },
            { app.accounts.scoped(active) { likeDynamic(it, post.id, like) } },
            { ask = false; changed(post.withLike(like)) })
    }
}

/**
 * An appending feed of [DynamicCard]s with 加载更多, retry and an empty state. [fetch] gets the page after an
 * offset ("" for the first). [header] adds rows above the cards; [menu] adds per-card actions and may call
 * reload to read the feed again.
 */
@Composable
internal fun DynamicFeedList(
    id: Any, empty: String, open: Open, active: Active?, modifier: Modifier = Modifier,
    header: LazyListScope.() -> Unit = {},
    menu: (@Composable (post: DynamicPost, reload: () -> Unit) -> Unit)? = null,
    fetch: suspend (String) -> DynamicFeedPage,
) {
    var refresh by remember { mutableIntStateOf(0) }
    val reload: () -> Unit = { refresh++ }
    ContentWidth(modifier.fillMaxSize()) {
        key(id, refresh) {
            var posts by remember { mutableStateOf(emptyList<DynamicPost>()) }
            var offset by remember { mutableStateOf<String?>("") }
            var error by remember { mutableStateOf<String?>(null) }
            var loading by remember { mutableStateOf(true) }
            var count by remember { mutableIntStateOf(0) }
            LaunchedEffect(count) {
                val next = offset ?: return@LaunchedEffect
                try {
                    val page = withContext(Dispatchers.IO) { fetch(next) }
                    val merged = (posts + page.posts).distinctBy { it.id }
                    // A page that adds nothing new ends the feed instead of looping on the same offset.
                    offset = page.next?.takeIf { merged.size > posts.size || posts.isEmpty() }
                    posts = merged
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.readable()
                }
                loading = false
            }
            LazyColumn(Modifier.fillMaxSize()) {
                header()
                items(posts, key = { it.id }) { post ->
                    val cardMenu: (@Composable () -> Unit)? = menu?.let { actions -> @Composable { actions(post, reload) } }
                    DynamicCard(post, open, active, { updated -> posts = posts.map { if (it.id == updated.id) updated else it } },
                        cardMenu, removed = { posts = posts.filterNot { it.id == post.id } })
                    HorizontalDivider()
                }
                item(key = "footer") {
                    when {
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != null -> Failure(error!!) { loading = true; error = null; count++ }
                        offset != null -> TextButton({ loading = true; count++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                        posts.isEmpty() -> Failure(empty) { refresh++ }
                        else -> TextButton({ refresh++ }, Modifier.fillMaxWidth()) { Text("刷新") }
                    }
                }
            }
        }
    }
}

/**
 * The signed-in 动态 timeline with full cards, 点赞 and 转发, for the 动态 tab. [type] is one of
 * [DYNAMIC_FEED_TYPES]; changing [refresh] reads it again.
 */
@Composable
internal fun DynamicTimeline(active: Active, type: String, refresh: Int, open: Open) {
    val app = LocalApp.current
    DynamicFeedList(listOf("timeline", active.profile.mid, type, refresh), "暂无动态", open, active,
        menu = { post, reload -> DynamicAuthorMenu(post.author.mid, post.author.name, reload) },
    ) { offset ->
        // Read per page so a 临时屏蔽 applies on the reload it triggers.
        val rules = DynamicFilterRules.read(app.prefs)
        app.socialRead(active) { dynamicTimeline(it, type, offset) { item -> rules.blocks(item) } }
    }
}

@Composable
private fun DynamicTopicPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val id = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
    var header by remember(route) { mutableStateOf<DynamicTopic?>(null) }
    var sort by rememberSaveable(id) { mutableIntStateOf(0) }
    val list = key(id, sort) { rememberLazyListState() }
    val currentList by rememberUpdatedState(list)
    val url = "https://m.bilibili.com/topic-detail?topic_id=${id ?: 0}"
    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        // Optional: a failure only leaves out the name and description.
        // The independent header and feed loads must both publish on Android's main
        // looper, even when an unconfined frame clock resumes guest calls inline.
        withContext(Dispatchers.Main.immediate) {
            val details = try { app.api.guest { topicHeader(id) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            // A late header must be visible at the top, without moving a reader already scrolling.
            if (details != null && !currentList.canScrollBackward) currentList.requestScrollToItem(0)
            header = details
        }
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
                    withContext(Dispatchers.Main.immediate) {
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
                }
                // The sort chips stay above the list so they never scroll away or wait on item composition.
                Column(Modifier.fillMaxSize()) {
                    if (sorts.size > 1) Choices(sorts.map { it.name }, sorts.indexOfFirst { it.value == shown }) { index ->
                        sorts.getOrNull(index)?.let { sort = it.value }
                    }
                    // Observe both independent loads during composition. The list provider and
                    // its footer must describe the same snapshot when the sort chips appear.
                    val about = header
                    val visiblePosts = posts
                    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list) {
                        if (about != null && (about.description.isNotBlank() || about.views > 0 || about.discussions > 0))
                            item(key = "header") { DynamicTopicHeader(about) }
                        items(visiblePosts, key = { it.id }) { post ->
                            DynamicCard(post, open, active, { updated ->
                                posts = posts.map { if (it.id == updated.id) updated else it }
                            })
                            HorizontalDivider()
                        }
                        // An initially visible keyed spinner would remain anchored *after*
                        // all newly inserted posts, skipping the beginning of the topic.
                        item {
                            when {
                                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                error != null -> Failure(error!!) { loading = true; error = null; count++ }
                                offset != null -> TextButton({ loading = true; count++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                                visiblePosts.isEmpty() -> Text("暂无动态", Modifier.padding(18.dp))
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
