package com.example.piliplus.nativeapp

import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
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
                  val id: Long = 0, val likes: Long = 0, val weight: Int = 0, val fontSize: Int = 25,
                  val vip: Boolean = false, val motion: DmMotion? = null)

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
            if (mode !in 1..7 || ms < 0) continue
            val color = args[3].toIntOrNull() ?: 0xffffff
            val user = args.getOrNull(6)?.trim()?.take(16).orEmpty()
            Bullet(ms, mode, color or (0xff shl 24), parser.nextText().take(if (mode == 7) 4097 else 120), user,
                args.getOrNull(7)?.toLongOrNull() ?: 0L, fontSize = args[2].toIntOrNull() ?: 25)
                .decodeMotion()?.let(bullets::add)
        }
        bullets.sortedBy(Bullet::ms)
    }
}

@Composable
fun Overlay(cid: Long, player: Player, sent: SentBullets? = null) {
    key(cid, player, signedIn()) { VideoBullets(cid, player, sent) }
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
            val tail = cache[index - 1].orEmpty().takeLastWhile { it.ms >= (index - 1) * DM_SEGMENT_MS - DM_WINDOW }
            comments = tail
            try {
                val batch = cache[index] ?: if (active != null && active.session.canUseApp()) {
                    withContext(Dispatchers.IO) {
                        parseDmSegment(app.accounts.inboxRequest(active) { mobileSegment(it, cid, index) })
                    }
                } else app.api.guest { parseDmSegment(danmakuSegment(cid, index)) }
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
        val fontScale = (if (LocalDmFull.current) DmLayoutPrefs.fullscreen else AppSettings.dmFont).read(values)
        val dense = DmLayoutPrefs.dense.read(values)
        val constant = DmLayoutPrefs.fixedSpeed.read(values)
        val convert = DmLayoutPrefs.scrollPinned.read(values)
        val weight = DmLayoutPrefs.weight.read(values)
        val density = androidx.compose.ui.platform.LocalDensity.current.density
        val stroke = AppSettings.dmStroke.read(values)
        val opacity = AppSettings.dmOpacity.read(values)
        val lane = maxOf(16f * fontScale * AppSettings.dmHeight.read(values) * (if (dense) .8f else 1f),
            18f * fontScale + stroke).dp
        val rows = (maxHeight.value * AppSettings.dmArea.read(values) / lane.value).toInt().coerceAtLeast(1)
        val gradient = AppSettings.dmVip.read(values)
        val showMotion = AppSettings.dmAdvanced.read(values)
        val scroll = (AppSettings.dmScrollTime.read(values) * 1000).toLong()
        val fixed = (AppSettings.dmFixedTime.read(values) * 1000).toLong()
        val height = constraints.maxHeight
        if (width <= 0 || height <= 0) return@BoxWithConstraints
        val (aspect, resize) = LocalDmViewport.current
        val frame = dmFrame(width, height, aspect, resize)
        val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
        val normal = remember(weight) { dmTypeface(Typeface.DEFAULT, weight) }
        val lanePx = with(androidx.compose.ui.platform.LocalDensity.current) { lane.roundToPx().coerceAtLeast(1) }
        val tracks = remember(width, height, lanePx, rows, scroll, fixed, constant, convert,
            dense, weight, fontScale, stroke, density, showMotion) {
            DmTracks(width, height, lanePx, rows, scroll, fixed, (if (dense) 2f else 8f) * density, constant, convert)
        }
        fun size(b: Bullet) = (if (b.fontSize <= 18) 13f else 16f) * density * fontScale
        fun measure(lines: List<String>, font: Typeface, px: Float): Float {
            paint.typeface = font
            paint.textSize = px
            return (lines.maxOf { paint.measureText(it) } + stroke * density + 2f).coerceIn(2f, 16000f)
        }
        val currentClock by rememberUpdatedState(clock)
        val visible by produceState(emptyList<DmTrack>(), tracks, shown) {
            snapshotFlow { currentClock() }.collect { now ->
                value = tracks.layout(shown, now, showMotion) { measure(it.message.split('\n', limit = 6), normal, size(it)) }
            }
        }
        for ((i, track) in visible.withIndex()) key(i, track.bullet) {
            val bullet = track.bullet
            val motion = bullet.motion
            val sizePx = if (motion == null) size(bullet)
                else bullet.fontSize.coerceIn(10, 80) * frame.x / 672f * fontScale
            val font = remember(motion?.font, weight) {
                when (motion?.font) {
                    "SimSun", "宋体", "serif" -> dmTypeface(Typeface.SERIF, weight)
                    "monospace" -> dmTypeface(Typeface.MONOSPACE, weight)
                    else -> normal
                }
            }
            val lines = remember(bullet) { bullet.message.split('\n', limit = 6) }
            val length = if (motion == null) track.width else remember(lines, sizePx, font, stroke, density) {
                measure(lines, font, sizePx)
            }
            val shader = remember(bullet.vip, gradient, length) {
                if (bullet.vip && gradient) LinearGradient(0f, 0f, length, 0f,
                    intArrayOf(0xffff6699.toInt(), 0xffffda72.toInt(), 0xff72eeff.toInt()),
                    null, Shader.TileMode.CLAMP) else null
            }
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val frozen = remember(hovered) { if (hovered) clock() else null }
            val target = if (select == null) Modifier else Modifier
                .hoverable(interaction)
                .semantics { contentDescription = "弹幕 · ${bullet.message}" }
                .clickable(interaction, null) { select(bullet) }
            val rotation = if (motion == null) Modifier else Modifier.graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0f)
                rotationZ = -motion.rotateZ
                rotationY = -motion.rotateY
            }
            val lineHeight = if (motion == null) lane else (sizePx * 1.25f / density).dp
            Canvas(Modifier.offset {
                val elapsed = (frozen ?: clock()) - bullet.ms
                if (motion != null) {
                    val point = motion.point(elapsed)
                    IntOffset(((width - frame.x) / 2f + frame.x * point.x).toInt(),
                        ((height - frame.y) / 2f + frame.y * point.y).toInt())
                } else {
                    IntOffset(track.x(bullet.ms + elapsed, width).toInt(), track.top)
                }
            }.wrapContentSize(androidx.compose.ui.Alignment.TopStart, unbounded = true).requiredSize((length / density).dp, lineHeight * lines.size).then(rotation).then(target)) {
                val alpha = (255 * opacity * (motion?.alpha((frozen ?: clock()) - bullet.ms) ?: 1f)).toInt()
                paint.typeface = font
                paint.textSize = sizePx
                paint.isUnderlineText = hovered
                lines.forEachIndexed { n, text ->
                    val baseline = (n + .8f) * lineHeight.toPx()
                    if (stroke > 0 && motion?.outline != false) {
                        paint.shader = null
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = stroke * density
                        paint.color = if (bullet.color == android.graphics.Color.BLACK)
                            android.graphics.Color.WHITE else android.graphics.Color.BLACK
                        paint.alpha = alpha
                        drawContext.canvas.nativeCanvas.drawText(text, 0f, baseline, paint)
                    }
                    paint.shader = shader
                    paint.style = Paint.Style.FILL
                    paint.color = bullet.color
                    paint.alpha = alpha
                    drawContext.canvas.nativeCanvas.drawText(text, 0f, baseline, paint)
                }
            }
        }
    }
}

private fun dmTypeface(base: Typeface, weight: Int) =
    if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, (weight + 1) * 100, false)
    else Typeface.create(base, if (weight >= 5) Typeface.BOLD else Typeface.NORMAL)
