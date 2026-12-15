package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Module I4. Ported from upstream lib/pages/video/pay_coins, lib/pages/video/note and
// lib/pages/pgc_review/post. Nothing is sent until the dialog's own 确定 / 发布 / 编辑 is pressed,
// and a failed send is never retried by itself.

private val STAR_COLOR = Color(0xFFFFAD35)
private const val COIN_WITH_LIKE = "coinWithLike"

// ---- 投币 ----

/**
 * The 投币 chip for the 简介 tab. Opens [PayCoinsDialog]; signed out it says 请先登录.
 * [copyright] skips one public lookup when the caller already knows it (1 original, 2 repost).
 */
@Composable
internal fun CoinButton(aid: Long, open: Open, copyright: Int? = null) {
    var show by remember(aid) { mutableStateOf(false) }
    var paid by remember(aid) { mutableIntStateOf(0) }
    FilterChip(paid > 0, { show = true }, { Text(if (paid > 0) "已投 $paid 币" else "投币") })
    if (show) PayCoinsDialog(aid, open, copyright, { show = false }) { count, _ ->
        paid += count
        show = false
    }
}

/**
 * Choose 1 or 2 coins and 同时点赞, see the balance, then 确定 sends. The dialog is the
 * confirmation: it names the count and the balance left before anything goes out.
 * [done] gets the coins sent and whether the video is liked afterwards.
 */
@Composable
internal fun PayCoinsDialog(aid: Long, open: Open, copyright: Int? = null, dismiss: () -> Unit,
                            done: (Int, Boolean) -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    if (active == null) {
        AlertDialog(dismiss, title = { Text("投币") }, text = { Text("请先登录") },
            dismissButton = { TextButton(dismiss) { Text("取消") } },
            confirmButton = { TextButton({ dismiss(); open("login") }) { Text("去登录") } })
        return
    }
    key(active, aid) {
        val scope = rememberCoroutineScope()
        var attempt by remember { mutableIntStateOf(0) }
        var info by remember { mutableStateOf<Result<CoinInfo>?>(null) }
        var multiply by remember { mutableIntStateOf(1) }
        var like by remember { mutableStateOf(app.prefs.getBoolean(COIN_WITH_LIKE, false)) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(attempt) {
            info = null
            val result = try {
                val kind = copyright ?: try {
                    app.api.guest { videoCopyright(aid) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    1
                }
                Result.success(withContext(Dispatchers.IO) { app.accounts.scoped(active) { coinInfo(it, aid, kind) } })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            info = result
            val fresh = result.getOrNull()
            if (fresh != null && !coinOptions(fresh).two) multiply = 1
        }
        val loaded = info?.getOrNull()
        val options = loaded?.let(::coinOptions)
        val allowed = options != null && options.reason == null && (if (multiply == 2) options.two else options.one)
        AlertDialog({ if (!busy) dismiss() }, title = { Text("投币") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val current = info
                    when {
                        current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        current.isFailure -> {
                            Text(current.exceptionOrNull()!!.readable())
                            TextButton({ attempt++ }) { Text("重试") }
                        }
                        loaded != null && options != null -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FilterChip(multiply == 1, { multiply = 1 }, { Text("1 枚") },
                                    enabled = !busy && options.one)
                                if (options.showTwo) FilterChip(multiply == 2, { multiply = 2 }, { Text("2 枚") },
                                    enabled = !busy && options.two)
                            }
                            val status = listOfNotNull(
                                loaded.balance?.let { "硬币余额：${coinText(it)}" },
                                "已投${loaded.given}枚硬币".takeIf { loaded.given > 0 },
                            ).joinToString("，")
                            if (status.isNotEmpty()) Text(status, Modifier.padding(top = 8.dp),
                                style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.fillMaxWidth().clickable(!busy) {
                                like = !like
                                app.prefs.edit().putBoolean(COIN_WITH_LIKE, like).apply()
                            }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(like, null, enabled = !busy)
                                Text("同时点赞")
                            }
                            if (options.reason != null) Text(options.reason, color = MaterialTheme.colorScheme.error)
                            else {
                                val left = loaded.balance?.let { "，投后剩余 ${coinText(it - multiply)} 枚" }.orEmpty()
                                val alsoLike = if (like && !loaded.liked) "，并点赞" else ""
                                Text("将投出 $multiply 枚硬币$left$alsoLike", style = MaterialTheme.typography.bodyMedium)
                            }
                            error?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            },
            dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
            confirmButton = {
                TextButton({
                    busy = true
                    error = null
                    val count = multiply
                    val withLike = like
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { app.accounts.scoped(active) { payCoins(it, aid, count, withLike) } }
                        }
                        busy = false
                        result.onSuccess { liked ->
                            app.note("投币成功")
                            done(count, liked || loaded?.liked == true)
                        }.onFailure { error = it.coinReadable() }
                    }
                }, enabled = allowed && !busy) { Text("确定") }
            })
    }
}

// ---- 点赞与一键三连 ----

/** 请先登录 with a way to the login page, for actions that need an account. */
@Composable
internal fun LoginNeeded(title: String, dismiss: () -> Unit, open: Open) {
    AlertDialog(dismiss, title = { Text(title) }, text = { Text("请先登录") },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ dismiss(); open("login") }) { Text("去登录") } })
}

/** Chip text: 点赞 / 已点赞 with the count when known. */
internal fun likeLabel(liked: Boolean, count: Long?): String =
    (if (liked) "已点赞" else "点赞") + (count?.takeIf { it > 0 }?.let { " " + countText(it) } ?: "")

/**
 * A chip-styled toggle that also takes a long press, for 点赞 with upstream's long-press 三连.
 * [longClick] null leaves the long press out.
 */
@Composable
internal fun LikeChip(label: String, on: Boolean, enabled: Boolean, click: () -> Unit, longClick: (() -> Unit)? = null,
                      longClickLabel: String? = null) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.padding(vertical = 8.dp).heightIn(min = 32.dp).clip(shape)
        .then(if (on) Modifier.background(colors.secondaryContainer) else Modifier.border(1.dp, colors.outlineVariant, shape))
        .combinedClickable(enabled = enabled, onLongClickLabel = longClickLabel, onLongClick = longClick, onClick = click)
        .padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (!enabled) colors.outline else if (on) colors.onSecondaryContainer else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * 点赞 for the 简介 tab: a tap likes or cancels at once (a like can be taken back), a long press asks
 * to 一键三连, which spends two coins, so it waits for 三连 in a confirmation. The account's state is read
 * when the chip appears; nothing is sent until the chip is used. Signed out it says 请先登录.
 * [likes] is the public count, null when unknown.
 */
@Composable
internal fun VideoLikeButton(aid: Long, likes: Long?, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    if (active == null) {
        var login by remember(aid) { mutableStateOf(false) }
        LikeChip(likeLabel(false, likes), false, true, { login = true }, { login = true }, "一键三连")
        if (login) LoginNeeded("点赞", { login = false }, open)
        return
    }
    key(active, aid) {
        val scope = rememberCoroutineScope()
        var relation by remember { mutableStateOf<VideoRelation?>(null) }
        var delta by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(false) }
        var triple by remember { mutableStateOf(false) }
        val outcome = remember { arrayOfNulls<TripleResult>(1) }
        LaunchedEffect(Unit) {
            relation = try {
                withContext(Dispatchers.IO) { app.accounts.scoped(active) { videoRelation(it, aid) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Upstream starts from not liked when the state cannot be read.
                VideoRelation(liked = false, coins = 0, favorite = false, seasonFav = false)
            }
        }
        val state = relation
        val liked = state?.liked == true
        val count = likes?.let { (it + delta).coerceAtLeast(if (liked) 1 else 0) }
        LikeChip(likeLabel(liked, count), liked, state != null && !busy, click = {
            val target = !liked
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { app.accounts.scoped(active) { likeVideo(it, aid, target) } }
                }
                busy = false
                result.onSuccess {
                    relation = relation?.copy(liked = target)
                    delta += if (target) 1 else -1
                    app.note(if (target) "点赞成功" else "取消赞")
                }.onFailure { app.note(it.likeReadable()) }
            }
        }, longClick = {
            val current = relation
            if (current != null && current.liked && current.coins > 0 && current.favorite) app.note("已三连")
            else triple = true
        }, longClickLabel = "一键三连")
        if (triple) ConfirmWrite("一键三连？", "将为这个视频点赞、投出 2 枚硬币并收藏到默认收藏夹", "三连", { triple = false }, {
            outcome[0] = app.accounts.scoped(active) { tripleVideo(it, aid) }
        }, {
            triple = false
            val result = outcome[0] ?: return@ConfirmWrite
            val before = relation ?: VideoRelation(liked = false, coins = 0, favorite = false, seasonFav = false)
            if (result.like && !before.liked) delta += 1
            val coins = if (result.coin && before.coins == 0) 2 else before.coins
            relation = before.copy(liked = before.liked || result.like, coins = coins, favorite = before.favorite || result.fav)
            app.note(if (coins == 0) "投币失败" else "三连成功")
        })
    }
}

// ---- 视频笔记 ----

/**
 * 笔记 entry for the 简介 tab: public notes of the video, loaded when opened. Time points in a
 * note's summary seek the player ([seek] takes milliseconds); 查看全部 reads the note natively
 * as `article:<cvid>`. 开始记笔记 opens upstream's note editor in the browser.
 * Plain column, no lazy list: it sits inside the tab's scrolling column.
 */
@Composable
internal fun VideoNotesPanel(aid: Long, seek: (Long) -> Unit, open: Open) {
    var shown by rememberSaveable(aid) { mutableStateOf(false) }
    Column(Modifier.padding(top = 6.dp)) {
        FilterChip(shown, { shown = !shown }, { Text("笔记") })
        if (shown) VideoNotes(aid, seek, open)
    }
}

@Composable
private fun VideoNotes(aid: Long, seek: (Long) -> Unit, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    key(aid, active) {
        var notes by remember { mutableStateOf(emptyList<VideoNote>()) }
        var page by remember { mutableIntStateOf(1) }
        var total by remember { mutableIntStateOf(-1) }
        var more by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var request by remember { mutableIntStateOf(0) }
        LaunchedEffect(request) {
            loading = true
            error = null
            val target = page
            try {
                val chunk = if (active != null) withContext(Dispatchers.IO) {
                    app.accounts.scoped(active) { videoNotes(it, aid, target) }
                } else app.api.guest { videoNotes(aid, target) }
                val known = notes.mapTo(HashSet()) { it.cvid }
                val merged = notes + chunk.notes.filter { it.cvid !in known }
                total = chunk.total
                more = chunk.more(merged.size, target)
                notes = merged
                page = target + 1
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            }
            loading = false
        }
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (total >= 0) "笔记($total)" else "笔记", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall)
                TextButton({
                    if (active == null) app.note("请先登录") else open(noteEditorUrl(aid))
                }) { Text("开始记笔记") }
            }
            notes.forEach { note -> NoteRow(note, seek, open) }
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> Failure(error!!) { request++ }
                notes.isEmpty() -> Text("暂无笔记", Modifier.padding(vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium)
                more -> TextButton({ request++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
            }
        }
    }
}

@Composable
private fun NoteRow(note: VideoNote, seek: (Long) -> Unit, open: Open) {
    val app = LocalApp.current
    val colors = MaterialTheme.colorScheme
    val read = { open("article:${note.cvid}") }
    Row(Modifier.fillMaxWidth().clickable(onClick = read).padding(vertical = 10.dp)) {
        val user = note.mid.takeIf { it.isNotEmpty() }?.let { mid -> { open("user:$mid") } }
        val avatar = Modifier.size(34.dp).clip(CircleShape).background(colors.surfaceVariant)
            .then(if (user != null) Modifier.clickable(onClick = user) else Modifier)
        if (note.face.isNotEmpty()) AsyncImage(note.face, null, avatar, contentScale = ContentScale.Crop) else Box(avatar)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(note.author, (if (user != null) Modifier.clickable(onClick = user) else Modifier),
                color = colors.outline, style = MaterialTheme.typography.labelLarge)
            if (note.time.isNotEmpty()) Text(note.time, color = colors.outline, style = MaterialTheme.typography.bodySmall)
            if (note.title.isNotEmpty() && note.summary.isEmpty()) Text(note.title, Modifier.padding(top = 5.dp),
                style = MaterialTheme.typography.bodyMedium)
            if (note.summary.isNotEmpty()) {
                Text(note.summary, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodyMedium)
                val marks = noteMarks(note.summary).distinctBy { it.seconds }
                if (marks.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    marks.forEach { mark ->
                        AssistChip({
                            app.note("跳转至：${mark.label}")
                            seek(mark.seconds * 1000)
                        }, { Text("跳转 ${mark.label}") })
                    }
                }
                Text("查看全部", Modifier.clickable(onClick = read), color = colors.primary,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    HorizontalDivider(color = colors.surfaceVariant)
}

// ---- 番剧短评 ----

/**
 * The 写评论 entry for the review page: 写短评 opens [PgcReviewEditor]; 写长评 opens upstream's
 * long-review editor in the browser. [posted] runs after a short review was published.
 */
@Composable
internal fun PgcReviewWriteButton(mediaId: Long, open: Open, name: String = "写短评", posted: () -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    var editor by remember(mediaId) { mutableStateOf(false) }
    val dark = isSystemInDarkTheme()
    Box {
        TextButton({ menu = true }) { Text("写评论") }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("写短评") }, { menu = false; editor = true })
            DropdownMenuItem({ Text("写长评") }, { menu = false; open(pgcLongReviewUrl(mediaId, dark)) })
        }
    }
    if (editor) PgcReviewEditor(mediaId, name, dismiss = { editor = false }, done = { editor = false; posted() })
}

/** 编辑 for a short review the signed-in account wrote; nothing for anyone else's. */
@Composable
internal fun PgcReviewEditAction(mediaId: Long, review: PgcReview, name: String = "编辑短评", changed: () -> Unit = {}) {
    val active = signedIn() ?: return
    if (review.id <= 0 || review.mid != active.profile.mid.toString()) return
    var editor by remember(review.id) { mutableStateOf(false) }
    TextButton({ editor = true }) { Text("编辑") }
    if (editor) PgcReviewEditor(mediaId, name, review.id, review.stars, review.content,
        dismiss = { editor = false }, done = { editor = false; changed() })
}

/**
 * Score with 1–5 stars and write up to 100 characters. With [reviewId] it edits that review
 * (编辑), otherwise it posts a new one (发布, optionally 分享到动态). Sent only on that button;
 * on failure the text stays for another try.
 */
@Composable
internal fun PgcReviewEditor(mediaId: Long, name: String = "写短评", reviewId: Long? = null, score: Int = 0,
                             content: String = "", dismiss: () -> Unit, done: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val modify = reviewId != null && reviewId > 0
    if (active == null) {
        AlertDialog(dismiss, title = { Text(name) }, text = { Text("请先登录") },
            confirmButton = { TextButton(dismiss) { Text("确定") } })
        return
    }
    key(active, mediaId, reviewId) {
        val scope = rememberCoroutineScope()
        var stars by remember { mutableIntStateOf(score.coerceIn(0, 5)) }
        var text by remember { mutableStateOf(content.take(PGC_SHORT_REVIEW_LIMIT)) }
        var share by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog({ if (!busy) dismiss() }, title = { Text(name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(Modifier.align(Alignment.CenterHorizontally)) {
                        for (i in 1..5) {
                            Text(if (i <= stars) "★" else "☆", Modifier
                                .semantics { contentDescription = "评 $i 星" }
                                .clickable(!busy) { stars = i }
                                .padding(horizontal = 4.dp),
                                color = if (i <= stars) STAR_COLOR else MaterialTheme.colorScheme.outline,
                                fontSize = 36.sp)
                        }
                    }
                    Text(pgcScoreLabel(stars), Modifier.align(Alignment.CenterHorizontally),
                        color = if (stars == 0) MaterialTheme.colorScheme.outline else STAR_COLOR)
                    OutlinedTextField(text, { text = it.take(PGC_SHORT_REVIEW_LIMIT) },
                        Modifier.fillMaxWidth().padding(top = 10.dp), enabled = !busy, minLines = 5, maxLines = 5,
                        placeholder = { Text("说说你的看法") },
                        supportingText = { Text("${text.length}/$PGC_SHORT_REVIEW_LIMIT") })
                    if (!modify) Row(Modifier.clickable(!busy) { share = !share }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(share, null, enabled = !busy)
                        Text("分享到动态")
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
            confirmButton = {
                TextButton({
                    busy = true
                    error = null
                    val body = text
                    val score2 = stars
                    val feed = share
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                app.accounts.scoped(active) {
                                    if (modify) modifyPgcReview(it, mediaId, reviewId!!, score2, body)
                                    else postPgcReview(it, mediaId, score2, body, feed)
                                }
                            }
                        }
                        busy = false
                        result.onSuccess {
                            app.note(if (modify) "编辑成功" else "点评成功")
                            done()
                        }.onFailure { error = it.readable() }
                    }
                }, enabled = stars > 0 && !busy) { Text(if (modify) "编辑" else "发布") }
            })
    }
}
