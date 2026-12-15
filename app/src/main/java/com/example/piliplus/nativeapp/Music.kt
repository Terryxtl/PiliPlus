package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// J1 · 音乐详情 (upstream lib/pages/music) and 相关视频 (lib/pages/music/video): cover, title, artists,
// release date, rank, 看MV, 原唱/专辑/出处, 热度/总播放量/使用稿件量, the recent heat trend, 分享, 点赞 (wish,
// signed in, confirmed first), the comment area and the videos that use the music.
// Wide windows keep the details beside the comments and videos.

private fun musicDate(seconds: Long): String =
    if (seconds <= 0) "" else SimpleDateFormat("MM-dd", Locale.ROOT).format(Date(seconds * 1000))

@Composable
fun MusicPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val id = musicId(route)
    val active = signedIn()
    var loaded by remember { mutableStateOf<MusicDetail?>(null) }
    Column(Modifier.fillMaxSize()) {
        Heading("音乐详情", back) {
            val detail = loaded
            if (detail != null && !detail.noShare) IconButton({
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, detail.shareUrl)
                }
                app.startActivity(Intent.createChooser(send, "分享音乐").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Icon(Icons.Default.Share, "分享音乐") }
        }
        if (id == null) Text("无效的音乐链接", Modifier.padding(16.dp))
        else Load(id to active, {
            // Signed in, the account's own 点赞 state comes back; signed out, the public detail.
            if (active != null) app.accounts.scoped(active) { musicDetail(it, id, active.profile.webKey) }
            else app.api.guest { musicDetail(id) }
        }) { detail ->
            LaunchedEffect(detail) { loaded = detail }
            MusicBody(detail, active, open)
        }
    }
}

@Composable
private fun MusicBody(detail: MusicDetail, active: Active?, open: Open) {
    val app = LocalApp.current
    val layout = rememberWindowLayout()
    var wished by remember(detail) { mutableStateOf(detail.wished) }
    var wishCount by remember(detail) { mutableIntStateOf(detail.wishCount) }
    var confirm by remember { mutableStateOf(false) }
    val tabs = if (layout.twoPane) listOf("评论", "使用稿件") else listOf("详情", "评论", "使用稿件")
    var tab by rememberSaveable { mutableStateOf("") }
    val shown = tab.takeIf { it in tabs } ?: tabs.first()

    val details = @Composable { modifier: Modifier ->
        Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            MusicCard(detail, open) { tab = "使用稿件" }
            MusicTrend(detail.trend)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(wished, {
                    if (active == null) app.note("请先登录")
                    confirm = active != null
                },{ Text(if (wished) "已点赞 $wishCount" else "点赞 $wishCount") })
            }
        }
    }
    val others = @Composable { modifier: Modifier ->
        Column(modifier) {
            TabRow(tabs.indexOf(shown)) {
                tabs.forEach { name -> Tab(shown == name, { tab = name }, text = { Text(name) }) }
            }
            when (shown) {
                "详情" -> details(Modifier.fillMaxSize())
                "评论" -> if (detail.noComment || detail.commentOid <= 0) Text("评论区已关闭", Modifier.padding(16.dp))
                    else ReplyList(detail.commentOid, detail.commentType, open, Modifier.fillMaxSize())
                else -> Feed("music:${detail.id}", open, paginate = false, cell = feedCell(layout)) {
                    app.api.guest { musicVideos(detail.id) }
                }
            }
        }
    }
    if (layout.twoPane) TwoPane(layout, primaryWeight = .45f, primary = { details(it) }, secondary = { others(it) })
    else others(Modifier.fillMaxSize())

    if (confirm && active != null) ConfirmWrite(if (wished) "取消点赞？" else "点赞这首音乐？", detail.title, "确定",
        { confirm = false }, {
            app.accounts.scoped(active) { musicWish(it, detail.id, wished) }
        }, {
            confirm = false
            wishCount = (wishCount + if (wished) -1 else 1).coerceAtLeast(0)
            wished = !wished
        })
}

@Composable
private fun MusicCard(detail: MusicDetail, open: Open, showVideos: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row {
            val shape = RoundedCornerShape(8.dp)
            if (detail.cover.isEmpty()) Box(Modifier.size(80.dp).clip(shape).background(colors.surfaceVariant))
            else AsyncImage(detail.cover, "音乐封面", Modifier.size(80.dp).clip(shape).background(colors.surfaceVariant),
                contentScale = ContentScale.Crop)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(detail.title, style = MaterialTheme.typography.titleMedium)
                if (detail.publish.isNotEmpty()) Text("发行日期：${detail.publish}",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (detail.rank.isNotEmpty()) Surface(shape = RoundedCornerShape(4.dp), color = colors.secondaryContainer) {
                        Text(detail.rank, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
                    }
                    detail.mvBvid?.let { bvid -> TextButton({ open(bvid) }) { Text("看MV") } }
                }
            }
        }
        if (detail.artists.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            detail.artists.forEach { artist ->
                val label = if (artist.identity.isEmpty()) artist.name else "${artist.identity}: ${artist.name}"
                Text(label, (if (artist.mid > 0) Modifier.clickable { open("user:${artist.mid}") } else Modifier)
                    .padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
                    color = if (artist.mid > 0) colors.primary else colors.onSurface)
            }
        }
        val facts = listOfNotNull(
            detail.originArtist.ifEmpty { null }?.let { "原唱：$it" },
            detail.album.ifEmpty { null }?.let { "专辑：$it" },
            detail.source.ifEmpty { null }?.let { "出处：$it" },
        )
        if (facts.isNotEmpty()) Text(facts.joinToString("\n"), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("热歌榜排名", style = MaterialTheme.typography.bodySmall)
            MusicStat(detail.heat, "热度")
            MusicStat(detail.plays, "总播放量")
            MusicStat(detail.relations, "使用稿件量", showVideos)
        }
    }
}

@Composable
private fun MusicStat(value: Long?, label: String, onClick: (() -> Unit)? = null) {
    Column(if (onClick != null) Modifier.clickable(onClick = onClick).padding(4.dp) else Modifier.padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value?.let(::audioCount) ?: "-", style = MaterialTheme.typography.titleSmall)
        Text(if (onClick != null) "$label ›" else label, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Upstream draws a line chart of song_heat; this keeps the line, the range and the first and last day. */
@Composable
private fun MusicTrend(points: List<MusicHeat>) {
    if (points.size < 2) return
    val color = MaterialTheme.colorScheme.primary
    val low = points.minOf { it.heat }
    val high = points.maxOf { it.heat }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text("近${points.size}日热度趋势", style = MaterialTheme.typography.titleSmall)
        Text("最高 ${audioCount(high)} · 最低 ${audioCount(low)}", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Canvas(Modifier.fillMaxWidth().height(120.dp).padding(vertical = 8.dp)
            .semantics { contentDescription = "热度趋势图" }) {
            val span = (high - low).coerceAtLeast(1).toFloat()
            val path = Path()
            points.forEachIndexed { i, point ->
                val x = size.width * i / (points.size - 1)
                val y = size.height - size.height * ((point.heat - low).toFloat() / span)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
        }
        Row(Modifier.fillMaxWidth()) {
            Text(musicDate(points.first().date), style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.weight(1f))
            Text(musicDate(points.last().date), style = MaterialTheme.typography.labelSmall)
        }
    }
}
