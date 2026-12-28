package com.example.piliplus.nativeapp

import android.graphics.Paint
import android.util.Xml
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.media3.common.Player
import kotlinx.coroutines.*
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** [user] is the sender hash from the XML `p` attribute (CRC32 of the UID in hex), empty when absent. */
data class Bullet(val ms: Long, val mode: Int, val color: Int, val message: String, val user: String = "",
                  val id: Long = 0, val likes: Long = 0, val weight: Int = 0, val fontSize: Int = 25)

internal fun parseDanmaku(bytes: ByteArray): List<Bullet> {
    val input = ByteArrayInputStream(bytes)
    val text = if (bytes.firstOrNull()?.toInt() == 60) input else InflaterInputStream(input, Inflater(true))
    return text.use {
        val parser = Xml.newPullParser()
        parser.setInput(it, "UTF-8")
        val bullets = mutableListOf<Bullet>()
        while (parser.next() != XmlPullParser.END_DOCUMENT && bullets.size < 20000) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "d") continue
            val args = parser.getAttributeValue(null, "p")?.split(',') ?: continue
            if (args.size < 4) continue
            val ms = args[0].toDoubleOrNull()?.times(1000)?.toLong() ?: continue
            val mode = args[1].toIntOrNull() ?: continue
            if (mode !in 1..5 || ms < 0) continue
            val color = args[3].toIntOrNull() ?: 0xffffff
            val user = args.getOrNull(6)?.trim()?.take(16).orEmpty()
            bullets.add(Bullet(ms, mode, color or (0xff shl 24), parser.nextText().take(120), user,
                args.getOrNull(7)?.toLongOrNull() ?: 0L))
        }
        bullets.sortedBy(Bullet::ms)
    }
}

@Composable
fun Overlay(cid: Long, player: Player, sent: SentBullets? = null) {
    key(cid, player) { VideoBullets(cid, player, sent) }
}

@Composable
private fun VideoBullets(cid: Long, player: Player, sent: SentBullets?) {
    val app = LocalApp.current
    var comments by remember { mutableStateOf(emptyList<Bullet>()) }
    var clock by remember { mutableLongStateOf(player.currentPosition) }
    val block by app.danmakuBlock.state.collectAsState()
    val active = signedIn()
    val cloud = active?.cloudRules?.collectAsState()?.value
    val values = rememberSettings(app.prefs)
    val options = block.options.copy(merge = block.options.merge || AppSettings.mergeDm.read(values))
    val localFilter = block.filter
    val cloudFilter = cloud?.filter
    val filtered by produceState(emptyList<Bullet>(), comments, localFilter, cloudFilter, options) {
        value = emptyList()
        value = withContext(Dispatchers.Default) {
            options.applyTo(comments, localFilter, cloudFilter)
        }
    }
    LaunchedEffect(Unit) {
        // Keep the previous segment's tail at the boundary. A seek cancels the in-flight HTTP call.
        val cache = linkedMapOf<Long, List<Bullet>>()
        snapshotFlow { segmentAt(clock) }.collectLatest { index ->
            val tail = cache[index - 1].orEmpty().takeLastWhile { it.ms >= (index - 1) * DM_SEGMENT_MS - 6000 }
            comments = tail
            try {
                val batch = cache[index] ?: app.api.guest { parseDmSegment(danmakuSegment(cid, index)) }
                cache.keys.removeAll { it !in index - 1..index + 1 }
                cache[index] = batch
                comments = tail + batch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.note("弹幕加载失败 · ${e.readable()}")
            }
        }
    }
    LaunchedEffect(Unit) {
        while (isActive) {
            clock = player.currentPosition
            delay(if (player.isPlaying) 32 else 200)
        }
    }
    val shown = withSent(filtered, sent)
    var selected by remember(active) { mutableStateOf<Bullet?>(null) }
    val likes = remember(active) { mutableStateMapOf<Long, Boolean>() }
    BulletLayer(shown, { clock }, if (AppSettings.tapDm.read(values)) ({ selected = it }) else null)
    selected?.let { bullet ->
        BulletActions(cid, bullet, active, likes[bullet.id] == true, { likes[bullet.id] = it }) { selected = null }
    }
}

// Hit targets occupy only the actual text. Empty space is left to the Media3 controls and gestures.
@Composable
internal fun BulletLayer(shown: List<Bullet>, clock: () -> Long, select: ((Bullet) -> Unit)? = null) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val width = constraints.maxWidth
        val values = rememberSettings(LocalApp.current.prefs)
        val fontScale = AppSettings.dmFont.read(values)
        val opacity = AppSettings.dmOpacity.read(values)
        val lane = (16f * fontScale * AppSettings.dmHeight.read(values)).dp
        val rows = (maxHeight.value * .62f / lane.value).toInt().coerceAtLeast(1)
        val paint = remember(constraints) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(4f, 1f, 1f, android.graphics.Color.BLACK) }
        }
        // Only recompose the set of on-screen items when a bullet enters or leaves.
        val range by remember(shown, clock) {
            derivedStateOf {
                val now = clock()
                val match = shown.binarySearchBy(now - 6000) { it.ms }
                var start = if (match < 0) match.inv() else match
                while (start > 0 && shown[start - 1].ms >= now - 6000) start--
                var end = start
                while (end < minOf(shown.size, start + 80) && shown[end].ms <= now) end++
                start until end
            }
        }
        val density = androidx.compose.ui.platform.LocalDensity.current.density
        for (i in range) key(i, shown[i]) {
            val bullet = shown[i]
            val sizePx = (if (bullet.fontSize <= 18) 13f else 16f) * density * fontScale
            val length = remember(bullet, sizePx) {
                paint.textSize = sizePx
                paint.measureText(bullet.message) + 2
            }
            val y = when (bullet.mode) {
                4 -> maxHeight - lane * 2
                5 -> 0.dp
                else -> lane * (i % rows)
            }
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val frozen = remember(hovered) { if (hovered) clock() else null }
            val target = if (select == null) Modifier else Modifier
                .hoverable(interaction)
                .semantics { contentDescription = "弹幕 · ${bullet.message}" }
                .clickable(interaction, null) { select(bullet) }
            Canvas(Modifier.offset {
                val x = if (bullet.mode in 4..5) (width - length) / 2 else
                    width - ((frozen ?: clock()) - bullet.ms) / 6000f * (width + length)
                IntOffset(x.toInt(), y.roundToPx())
            }.requiredSize((length / density).dp, lane).then(target)) {
                paint.textSize = sizePx
                paint.color = bullet.color
                paint.alpha = (255 * opacity).toInt()
                paint.isUnderlineText = hovered
                drawContext.canvas.nativeCanvas.drawText(bullet.message, 0f, size.height * .8f, paint)
            }
        }
    }
}
