package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import coil.compose.SubcomposeAsyncImage
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class RoomBadge(val name: String, val level: Int, val id: Long, val anchor: Long,
                              val start: Int, val end: Int, val foreground: Int)

private fun JSONObject.rgb(key: String, fallback: Int): Int {
    val hex = str(key).removePrefix("#")
    return if (hex.length == 6 || hex.length == 8) hex.take(6).toIntOrNull(16)?.takeIf { it >= 0 } ?: fallback else fallback
}

internal fun JSONObject.badge(litOnly: Boolean = false): RoomBadge? {
    if (litOnly && optInt("is_light") != 1) return null
    val label = str("name").ifBlank { str("medal_name") }.trim().take(16)
    val level = optInt("level", optInt("medal_level"))
    if (label.isBlank() || level !in 1..999) return null
    val start = rgb("v2_medal_color_start", optInt("medal_color_start", 0x34569b))
    return RoomBadge(label, level, optLong("id"), optLong("ruid", optLong("target_id")),
        start, rgb("v2_medal_color_end", optInt("medal_color_end", start)), rgb("v2_medal_color_text", 0xffffff))
}

internal fun JSONObject.liveImage(): String? {
    val url = str("url").takeIf { it.length in 1..2048 }?.https()?.toHttpUrlOrNull() ?: return null
    return url.takeIf { it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
        (it.host.endsWith(".hdslb.com") || it.host.endsWith(".bilibili.com") || it.host.endsWith(".biliimg.com")) }?.toString()
}

internal fun JSONObject.liveIcons() = buildMap<String, String> {
    for (key in keys().asSequence().take(32)) {
        if (key.length in 3..32 && key.startsWith('[') && key.endsWith(']'))
            obj(key).liveImage()?.let { put(key, it) }
    }
}

internal fun JSONObject.historyMessage(): LiveMessage? {
    val text = str("text").trim().take(500)
    if (text.isBlank()) return null
    val user = obj("user")
    val check = obj("check_info")
    val reply = obj("reply")
    return LiveMessage(user.obj("base").str("name").ifBlank { str("nickname") }.take(80), text,
        user.optLong("uid", optLong("uid")), str("id_str").take(80),
        optInt("color", 0xffffff), optInt("mode", 1), reply.str("reply_uname").take(80),
        optInt("dm_type"), check.optLong("ts"), check.str("ct").take(1024),
        user.obj("medal").badge(true), obj("emots").liveIcons(), obj("emoticon").liveImage(), reply.optLong("reply_mid"))
}

private fun opaque(rgb: Int) = Color(rgb or 0xff000000.toInt())

@Composable
internal fun RoomBadgeLabel(badge: RoomBadge) {
    Text("${badge.name} ${badge.level}", Modifier.background(
        Brush.horizontalGradient(listOf(opaque(badge.start), opaque(badge.end))), RoundedCornerShape(4.dp))
        .padding(horizontal = 5.dp, vertical = 2.dp), color = opaque(badge.foreground),
        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
}

private val iconPattern = Regex("""\[[^\[\]\n]{1,30}]""")

@Composable
internal fun RichLiveMessage(msg: LiveMessage, showMedal: Boolean, click: () -> Unit) {
    val tint = MaterialTheme.colorScheme.primary
    val (label, icons) = remember(msg, tint) {
        val icons = mutableMapOf<String, InlineTextContent>()
        val label = buildAnnotatedString {
            if (msg.author.isNotBlank()) {
                withStyle(SpanStyle(color = tint, fontWeight = FontWeight.Medium)) { append(msg.author) }
                append("  ")
            }
            if (msg.reply.isNotBlank()) withStyle(SpanStyle(color = tint)) { append("回复 @${msg.reply} ") }
            fun icon(key: String, url: String, size: Int) {
                icons[key] = InlineTextContent(Placeholder(size.em, size.em, PlaceholderVerticalAlign.TextCenter)) {
                    SubcomposeAsyncImage(url, key, Modifier.fillMaxSize(), error = { Text(key, maxLines = 1) })
                }
                appendInlineContent(key, key)
            }
            if (msg.sticker != null) icon(msg.text, msg.sticker, 3)
            else {
                var start = 0
                for (match in iconPattern.findAll(msg.text)) {
                    val url = msg.icons[match.value] ?: continue
                    append(msg.text.substring(start, match.range.first))
                    icon(match.value, url, 1)
                    start = match.range.last + 1
                    if (icons.size >= 16) break
                }
                append(msg.text.substring(start))
            }
        }
        label to icons
    }
    Row(Modifier.fillMaxWidth().clickable(onClick = click).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showMedal && msg.badge != null) RoomBadgeLabel(msg.badge)
        Text(label, Modifier.weight(1f), inlineContent = icons, style = MaterialTheme.typography.bodyMedium)
    }
}
