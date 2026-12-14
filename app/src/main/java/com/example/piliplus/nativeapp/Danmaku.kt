package com.example.piliplus.nativeapp

import android.graphics.Paint
import android.util.Xml
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.media3.common.Player
import kotlinx.coroutines.*
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** [user] is the sender hash from the XML `p` attribute (CRC32 of the UID in hex), empty when absent. */
data class Bullet(val ms: Long, val mode: Int, val color: Int, val message: String, val user: String = "")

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
            bullets.add(Bullet(ms, mode, color or (0xff shl 24), parser.nextText().take(120), user))
        }
        bullets.sortedBy(Bullet::ms)
    }
}

@Composable
fun Overlay(cid: Long, player: Player, sent: SentBullets? = null) {
    val app = LocalApp.current
    var comments by remember(cid) { mutableStateOf(emptyList<Bullet>()) }
    var clock by remember { mutableLongStateOf(0L) }
    val block by remember(app) { app.danmakuBlock }.state.collectAsState()
    val filter = block.filter
    // Filtering runs off the main thread once per load or rule change, never per frame.
    val filtered by produceState(emptyList<Bullet>(), comments, filter) {
        value = emptyList()
        if (filter != null) value = withContext(Dispatchers.Default) { comments.filterNot(filter::blocked) }
    }
    LaunchedEffect(cid) {
        val result = withContext(Dispatchers.IO) { runCatching { app.api.danmaku(cid) } }
        result.onSuccess { comments = it }.onFailure { app.note("弹幕加载失败") }
    }
    LaunchedEffect(player) {
        while (isActive) {
            clock = player.currentPosition
            delay(if (player.isPlaying) 32 else 200)
        }
    }
    val shown = withSent(if (filter == null) comments else filtered, sent)
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(4f, 1f, 1f, android.graphics.Color.BLACK) } }
    Canvas(Modifier.fillMaxSize()) {
        val now = clock
        // Without rules the loaded list is drawn as before.
        val visible = shown
        val slice = visible.binarySearchBy(now - 6000) { it.ms }
        val start = if (slice < 0) slice.inv() else slice
        paint.textSize = 16f * density
        val lane = 22f * density
        val rows = (size.height * .62f / lane).toInt().coerceAtLeast(1)
        for (i in start until minOf(visible.size, start + 80)) {
            val bullet = visible[i]
            if (bullet.ms > now) break
            val length = paint.measureText(bullet.message)
            val x = if (bullet.mode in 4..5) (size.width - length) / 2 else
                size.width - (now - bullet.ms) / 6000f * (size.width + length)
            val y = when (bullet.mode) {
                4 -> size.height - lane
                5 -> lane
                else -> lane * (i % rows + 1)
            }
            paint.color = bullet.color
            drawContext.canvas.nativeCanvas.drawText(bullet.message, x, y, paint)
        }
    }
}
