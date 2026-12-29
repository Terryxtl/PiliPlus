package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 专栏 reading for "article:<cvid>" and, for 文集, "readlist:<id>" routes.
 * Ported from upstream lib/pages/article and lib/pages/article_list, without a WebView.
 */
@Composable
internal fun ArticlePage(route: String, open: Open, back: () -> Unit) {
    if (route.startsWith("readlist:")) {
        ArticleListPage(route, open, back)
        return
    }
    val app = LocalApp.current
    val cvid = route.substringAfter(':').substringBefore('?').toLongOrNull()?.takeIf { it > 0 }
    var title by remember(route) { mutableStateOf("") }
    val url = "https://www.bilibili.com/read/cv${cvid ?: 0}"
    Column(Modifier.fillMaxSize()) {
        Heading("专栏", back) {
            if (cvid != null) {
                ShareButton(title, url, "分享专栏")
                if (signedIn() != null) TextButton({ open("share:article:$cvid") }) { Text("分享给联系人") }
                TextButton({ app.external(url) }) { Text("在浏览器打开") }
            }
        }
        if (cvid == null) Text("无效的专栏编号", Modifier.padding(20.dp))
        else Load(cvid, { app.api.guest { article(cvid) } }) { article ->
            LaunchedEffect(article) { title = article.title }
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) { ArticleContent(article, open, route) }
                ArticleActions(article, open)
            }
        }
    }
}

/**
 * Upstream's bottom bar: 收藏 and 点赞 with their counts. Signed in, the account's state is read when
 * the article opens; a tap on 点赞 sends at once (it can be taken back), 收藏 asks first. Signed out
 * both say 请先登录. Upstream has no 投币 for articles.
 */
@Composable
private fun ArticleActions(article: Article, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    if (active == null) {
        var login by remember(article.id) { mutableStateOf<String?>(null) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            LikeChip(articleCount("收藏", article.favorites), false, true, { login = "收藏" })
            LikeChip(articleCount("点赞", article.likes), false, true, { login = "点赞" })
        }
        login?.let { LoginNeeded(it, { login = null }, open) }
        return
    }
    key(active, article.id) {
        val scope = rememberCoroutineScope()
        var state by remember { mutableStateOf<ArticleState?>(null) }
        var busy by remember { mutableStateOf(false) }
        var confirmFav by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            state = try {
                withContext(Dispatchers.IO) { app.accounts.scoped(active) { articleState(it, article.id, active.profile.webKey) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ArticleState(liked = false, favorite = false, likes = article.likes, favorites = article.favorites)
            }
        }
        val now = state
        val likes = now?.likes?.takeIf { it >= 0 } ?: article.likes
        val favorites = now?.favorites?.takeIf { it >= 0 } ?: article.favorites
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            LikeChip(articleCount(if (now?.favorite == true) "已收藏" else "收藏", favorites), now?.favorite == true,
                now != null && !busy, { confirmFav = true })
            LikeChip(articleCount(if (now?.liked == true) "已点赞" else "点赞", likes), now?.liked == true, now != null && !busy, {
                val current = state ?: return@LikeChip
                val target = !current.liked
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { app.accounts.scoped(active) { likeArticle(it, article.id, article.dynId, target) } }
                    }
                    busy = false
                    result.onSuccess {
                        state = state?.let { s -> s.copy(liked = target, likes = (likes + if (target) 1 else -1).coerceAtLeast(0)) }
                        app.note(if (target) "点赞成功" else "取消赞")
                    }.onFailure { app.note(it.readable()) }
                }
            })
        }
        val fav = now?.favorite == true
        if (confirmFav && now != null) ConfirmWrite(if (fav) "取消收藏这篇专栏？" else "收藏这篇专栏？", article.title,
            "确定", { confirmFav = false }, {
                app.accounts.scoped(active) { favArticle(it, article.id, !fav) }
            }, {
                confirmFav = false
                state = state?.let { s -> s.copy(favorite = !fav, favorites = (favorites + if (fav) -1 else 1).coerceAtLeast(0)) }
                app.note(if (fav) "取消收藏成功" else "收藏成功")
            })
    }
}

private fun articleCount(label: String, count: Long) = if (count > 0) "$label ${countText(count)}" else label

@Composable
internal fun ArticleListPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val id = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
    var name by remember(route) { mutableStateOf("") }
    val url = "https://www.bilibili.com/read/readlist/rl${id ?: 0}"
    Column(Modifier.fillMaxSize()) {
        Heading(name.ifBlank { "文集" }, back) {
            if (id != null) {
                ShareButton(name, url, "分享文集")
                TextButton({ app.external(url) }) { Text("在浏览器打开") }
            }
        }
        if (id == null) Text("无效的文集编号", Modifier.padding(20.dp))
        else Load(id, { app.api.guest { articleList(id) } }) { list ->
            LaunchedEffect(list) { name = list.name }
            ContentWidth(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item(key = "about") {
                        if (list.author.isNotBlank()) ListItem({ Text(list.author, color = MaterialTheme.colorScheme.primary) },
                            Modifier.clickable(enabled = list.mid > 0) { open("user:${list.mid}") })
                        if (list.summary.isNotBlank()) Text(list.summary, Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodyMedium)
                        Text("共 ${list.articles.size} 篇", Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelLarge)
                    }
                    if (list.articles.isEmpty()) item(key = "empty") { Text("暂无文章", Modifier.padding(16.dp)) }
                    itemsIndexed(list.articles, key = { _, item -> item.id }) { index, item ->
                        ListItem({ Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            Modifier.clickable { open("article:${item.id}") },
                            supportingContent = { Text(dateText(item.published).orEmpty()) },
                            leadingContent = { Text("${index + 1}", color = MaterialTheme.colorScheme.primary) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareButton(title: String, url: String, label: String) {
    val app = LocalApp.current
    IconButton({
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, if (title.isBlank()) url else "$title $url")
        }
        app.startActivity(Intent.createChooser(send, label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }) { Icon(Icons.Default.Share, label) }
}

private fun dateText(seconds: Long): String? = if (seconds <= 0) null
    else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(seconds * 1000))

// 正文 and 评论 sit side by side on two-pane windows; compact windows switch between them with chips.
@Composable
private fun ArticleContent(article: Article, open: Open, route: String) {
    val layout = rememberWindowLayout()
    if (layout.twoPane) TwoPane(layout, Modifier.fillMaxSize(), primaryWeight = .6f,
        primary = { ArticleBody(article, open, it) }) { ReplyList(article.id, 12, open, it, route.option("root"), route.option("reply")) }
    else {
        var tab by rememberSaveable(article.id) { mutableIntStateOf(if (route.option("root") == null) 0 else 1) }
        Column(Modifier.fillMaxSize()) {
            Choices(listOf("正文", "评论"), tab) { tab = it }
            if (tab == 0) ArticleBody(article, open, Modifier.weight(1f))
            else ReplyList(article.id, 12, open, Modifier.weight(1f), route.option("root"), route.option("reply"))
        }
    }
}

@Composable
private fun ArticleBody(article: Article, open: Open, modifier: Modifier = Modifier) {
    var viewing by remember(article.id) { mutableStateOf<Int?>(null) }
    val images = remember(article) { article.blocks.filterIsInstance<Block.Image>() }
    viewing?.let { index ->
        DynamicPictureViewer(images.map { DynamicPicture(it.url, it.width, it.height) }, index) { viewing = null }
    }
    ContentWidth(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "header") { ArticleHeader(article, open) }
            if (article.listId > 0) item(key = "series") { ArticleSeries(article, open) }
            if (article.blocks.isEmpty()) item(key = "empty") {
                Text("暂无可显示的正文，可在浏览器中查看", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(article.blocks) { block ->
                ArticleBlock(block, open, article.dynId) { image -> viewing = images.indexOfFirst { it === image } }
            }
        }
    }
}

@Composable
private fun ArticleHeader(article: Article, open: Open) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SelectionContainer { Text(article.title, style = MaterialTheme.typography.headlineSmall) }
        if (article.author.isNotBlank()) Row(Modifier.clip(CircleShape)
            .clickable(enabled = article.mid > 0) { open("user:${article.mid}") }.padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (article.face.isNotEmpty()) ContentImage(article.face, null, Modifier.size(32.dp).clip(CircleShape))
            Text(article.author, Modifier.padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        }
        val info = listOfNotNull(dateText(article.published), "${countText(article.views)}阅读",
            "${countText(article.likes)}点赞", "${countText(article.replies)}评论",
            if (article.words > 0) "${article.words}字" else null).joinToString(" · ")
        Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The 文集 chip plus previous / next article, when the article belongs to one. */
@Composable
private fun ArticleSeries(article: Article, open: Open) {
    val app = LocalApp.current
    var list by remember(article.listId) { mutableStateOf<ArticleList?>(null) }
    LaunchedEffect(article.listId) {
        // Optional extra: a failure only hides the previous / next buttons.
        list = try { app.api.guest { articleList(article.listId) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    val (previous, next) = list?.neighbors(article.id) ?: (null to null)
    Column {
        AssistChip({ open("readlist:${article.listId}") }, {
            Text("文集 · " + article.listName.ifBlank { list?.name ?: "查看全部" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        })
        if (previous != null || next != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ previous?.let { open("article:${it.id}") } }, Modifier.weight(1f), enabled = previous != null) {
                Text(previous?.let { "上一篇 · ${it.title}" } ?: "已是第一篇", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton({ next?.let { open("article:${it.id}") } }, Modifier.weight(1f), enabled = next != null) {
                Text(next?.let { "下一篇 · ${it.title}" } ?: "已是最后一篇", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ArticleBlock(block: Block, open: Open, dynId: String, view: (Block.Image) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    when (block) {
        is Block.Heading -> SelectionContainer {
            ArticleLine(block.text, block.format, open, type.titleMedium, Modifier.padding(top = 6.dp))
        }
        is Block.Paragraph -> SelectionContainer { ArticleLine(block.text, block.format, open, type.bodyLarge) }
        is Block.Quote -> {
            val bar = colors.outlineVariant
            SelectionContainer {
                ArticleLine(block.text, block.format, open, type.bodyMedium.copy(color = colors.onSurfaceVariant), Modifier.drawBehind {
                    drawRect(bar, size = Size(3.dp.toPx(), size.height))
                }.padding(start = 12.dp))
            }
        }
        is Block.Code -> Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp), color = colors.surfaceVariant) {
            SelectionContainer {
                Text(block.text, Modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
                    fontFamily = FontFamily.Monospace, style = type.bodySmall)
            }
        }
        is Block.Image -> Box(Modifier.clickable(onClickLabel = "查看专栏图片") { view(block) }) { ArticleImage(block) }
        is Block.Product -> AttachmentCard(block.card, open)
        is Block.Poll -> PollCard(dynId, block.id, open, DynamicTarget("投票", block.title, info = block.info))
        is Block.Card -> Surface(onClick = { if (block.target.isNotEmpty()) open(block.target) }, modifier = Modifier.fillMaxWidth(),
            enabled = block.target.isNotEmpty(), shape = RoundedCornerShape(10.dp), color = colors.surfaceContainer) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (block.image.isNotEmpty()) ContentImage(block.image, null,
                    Modifier.size(96.dp, 60.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                Text(block.title, Modifier.weight(1f).padding(start = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Block.Divider -> HorizontalDivider(Modifier.padding(vertical = 6.dp), color = colors.outlineVariant)
    }
}

@Composable
private fun ArticleImage(block: Block.Image) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val description = block.caption.ifBlank { null }
        if (block.width > 0 && block.height > 0) {
            // Source pixels cap the width so small pictures are not blown up; large ones fill the column.
            ContentImage(block.url, description, Modifier.widthIn(max = block.width.dp).fillMaxWidth()
                .aspectRatio((block.width.toFloat() / block.height).coerceIn(.05f, 20f))
                .clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Fit)
        } else ContentImage(block.url, description, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.FillWidth)
        if (description != null) Text(description, Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
