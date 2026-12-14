package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Ported from upstream lib/pages/pgc_review and pgc_review/child, read-only: no posting, scoring or likes.

private val STAR = Color(0xFFFFAD35)

/** "pgcReview:<mediaId>" */
@Composable
internal fun PgcReviewPage(route: String, open: Open, back: () -> Unit) {
    val mediaId = route.substringAfter(':', "").toLongOrNull()?.takeIf { it > 0 }
    var kind by rememberSaveable { mutableIntStateOf(PgcReviewKind.SHORT.ordinal) }
    var sort by rememberSaveable { mutableIntStateOf(PgcReviewSort.DEFAULT.ordinal) }
    var refresh by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Heading("剧评", back) { if (mediaId != null) PgcReviewWriteButton(mediaId, open) { refresh++ } }
        if (mediaId == null) {
            Text("无效的剧评链接", Modifier.padding(16.dp))
            return@Column
        }
        ContentWidth(Modifier.weight(1f)) {
            Column(Modifier.fillMaxSize()) {
                Choices(PgcReviewKind.entries.map { it.label }, kind) { kind = it }
                Spacer(Modifier.height(4.dp))
                Choices(PgcReviewSort.entries.map { it.label }, sort) { sort = it }
                key(refresh) { PgcReviewList(mediaId, PgcReviewKind.entries[kind], PgcReviewSort.entries[sort], open) }
            }
        }
    }
}

@Composable
private fun PgcReviewList(mediaId: Long, kind: PgcReviewKind, sort: PgcReviewSort, open: Open) {
    val api = LocalApp.current.api
    key(mediaId, kind, sort) {
        var reviews by remember { mutableStateOf(emptyList<PgcReview>()) }
        var cursor by remember { mutableStateOf("") }
        var total by remember { mutableIntStateOf(-1) }
        var end by remember { mutableStateOf(false) }
        var request by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(request) {
            loading = true
            error = null
            val from = cursor
            runCatching { api.guest { pgcReviews(mediaId, kind, sort, from) } }.onSuccess { chunk ->
                val known = reviews.mapTo(HashSet()) { it.id }
                val merged = reviews + chunk.reviews.filter { it.id <= 0 || it.id !in known }
                total = chunk.total
                end = chunk.ends(from, merged.size, kind, sort)
                reviews = merged
                cursor = chunk.next
            }.onFailure { if (it !is CancellationException) error = it.readable() }
            loading = false
        }
        val more = { request++; Unit }
        val shown = reviews
        LazyColumn(Modifier.fillMaxSize()) {
            if (total > 0 && !(kind == PgcReviewKind.LONG && sort == PgcReviewSort.LATEST)) item {
                Text("共 $total 条${kind.label}", Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(shown) { PgcReviewRow(it, kind == PgcReviewKind.LONG, open) }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != null -> Failure(error!!, more)
                        shown.isEmpty() -> Text("暂无${kind.label}", Modifier.padding(8.dp))
                        !end -> TextButton(more) { Text("加载更多") }
                        else -> Text("没有更多了", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun PgcReviewRow(review: PgcReview, long: Boolean, open: Open) {
    val colors = MaterialTheme.colorScheme
    val target = if (long) review.target else null
    val user: (() -> Unit)? = review.mid.takeIf { it.isNotEmpty() }?.let { mid -> { open("user:$mid") } }
    Column(Modifier.fillMaxWidth()
        .then(if (target != null) Modifier.clickable { open(target) } else Modifier)
        .padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(Modifier.then(if (user != null) Modifier.clickable(onClick = user) else Modifier),
            verticalAlignment = Alignment.CenterVertically) {
            val avatar = Modifier.size(34.dp).clip(CircleShape).background(colors.surfaceVariant)
            if (review.avatar.isNotEmpty()) AsyncImage(review.avatar, null, avatar, contentScale = ContentScale.Crop)
            else Box(avatar)
            Column(Modifier.padding(start = 10.dp)) {
                Text(review.author, color = colors.primary, style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(buildAnnotatedString {
                    if (review.time.isNotEmpty()) withStyle(SpanStyle(color = colors.onSurfaceVariant)) {
                        append(review.time + "  ")
                    }
                    withStyle(SpanStyle(color = STAR)) { append("★".repeat(review.stars)) }
                    withStyle(SpanStyle(color = colors.outline)) { append("☆".repeat(5 - review.stars)) }
                }, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (review.title.isNotEmpty()) Text(review.title, Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (review.content.isNotEmpty()) Text(review.content, Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (long) 6 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        val meta = listOf(review.progress, if (review.likes > 0) "${countText(review.likes)} 赞" else "")
            .filter(String::isNotBlank).joinToString("  ·  ")
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(meta, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (target != null) Text("阅读全文 ›", style = MaterialTheme.typography.bodySmall, color = colors.primary)
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.surfaceVariant)
}

/**
 * The 剧评 button on a season page. Season does not carry the media id, so it is read on press
 * from the same season response, then "pgcReview:<mediaId>" opens.
 */
@Composable
internal fun PgcReviewEntry(seasonRoute: String, open: Open) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var busy by remember(seasonRoute) { mutableStateOf(false) }
    TextButton({
        busy = true
        scope.launch {
            val result = runCatching { app.api.guest { seasonMediaId(seasonRoute) } }
            busy = false
            result.onSuccess { open("pgcReview:$it") }
                .onFailure { if (it !is CancellationException) app.note(it.readable()) }
        }
    }, enabled = !busy) { Text("剧评") }
}
