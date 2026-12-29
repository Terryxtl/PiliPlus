package com.example.piliplus.nativeapp

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun LiveSourcePicker(play: LivePlay, index: Int, requested: Int, quality: (Int) -> Unit, line: (Int) -> Unit) {
    val source = play.lines[index]
    // Avoid three horizontally scrollable rows with a single non-actionable chip each.
    if (play.lines.size == 1 && source.options.size == 1) {
        Text(source.label + " · " + source.options.getValue(source.quality), style = MaterialTheme.typography.bodySmall)
        return
    }
    if (requested > 0 && requested != source.quality)
        Text("所选画质不可用，当前为${source.options[source.quality]}")
    Choices(source.options.values.toList(), source.options.keys.indexOf(source.quality)) {
        val next = source.options.keys.elementAt(it)
        if (next != source.quality) quality(next)
    }
    val variants = play.lines.distinctBy { it.variant }
    if (variants.size > 1) Choices(variants.map { it.label }, variants.indexOfFirst { it.variant == source.variant }) {
        line(play.choose(variants[it].variant, 0, source.quality))
    } else Text(source.label, style = MaterialTheme.typography.bodySmall)
    val lines = play.lines.indices.filter { play.lines[it].variant == source.variant }
    Choices(lines.mapIndexed { i, j ->
        val item = play.lines[j]
        val extra = if (item.quality == source.quality) "" else " · " + item.options[item.quality]
        "线路 ${i + 1} · ${item.format.uppercase()}" + extra
    }, lines.indexOf(index)) { line(lines[it]) }
}

@Composable
internal fun LiveElapsed(start: Long) {
    if (start <= 0) return
    val minutes by produceState(-1L, start) {
        while (true) {
            value = (System.currentTimeMillis() / 1000 - start) / 60
            delay(60_000)
        }
    }
    if (minutes >= 0) Text(when {
        minutes == 0L -> "刚刚开播"
        minutes < 60 -> "开播 ${minutes} 分钟"
        else -> "开播 ${minutes / 60} 小时 ${minutes % 60} 分钟"
    }, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun LiveLinks(room: Long) {
    val app = LocalApp.current
    val clipboard = LocalClipboardManager.current
    val url = "https://live.bilibili.com/$room"
    Row(Modifier.fillMaxWidth()) {
        TextButton({ clipboard.setText(AnnotatedString(url)); app.note("已复制直播间链接") }) { Text("复制直播间链接") }
        TextButton({
            val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
            runCatching { app.startActivity(Intent.createChooser(share, "分享直播间").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { app.note("没有可用的分享应用") }
        }) { Text("分享直播间") }
    }
}

@Composable
internal fun LiveSuperOverlay(item: LiveSuper, modifier: Modifier, open: Open) {
    val values = rememberSettings(LocalApp.current.prefs)
    if (!LivePrefs.fullSuper.read(values)) return
    val style = MaterialTheme.typography.bodyMedium
    Surface(onClick = { open("user:${item.uid}") },
        modifier = modifier.padding(8.dp).widthIn(max = LivePrefs.superWidth.read(values).dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = LivePrefs.superOpacity.read(values)),
        shape = MaterialTheme.shapes.medium) {
        val scale = LivePrefs.superScale.read(values)
        Text("${item.author} ¥${item.price} · ${item.message}", Modifier.padding(8.dp), maxLines = 3,
            style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale))
    }
}
