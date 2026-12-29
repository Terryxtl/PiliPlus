package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow

/** Work on the displayed message only, never the request or the server's pagination cursor. */
internal class CommentPreferences(values: Map<String, *>, introduction: String = "", private val blocked: Set<Long> = emptySet()) {
    private val intro = introduction.trim().takeIf { it.isNotEmpty() && AppSettings.filterIntro.read(values) }
    val foldDepth = AppSettings.foldDepth.read(values)
    val threadOrder = if (AppSettings.threadSort.read(values) == 0) ReplySort.NEW else ReplySort.HOT
    fun blocked(reply: Reply) = reply.mid.toLongOrNull() in blocked
    val lines = AppSettings.lines.read(values)
    private val maximum = AppSettings.mentions.read(values)
    private val mentionsOnly = AppSettings.mentionOnly.read(values)
    private val goods = AppSettings.goodsReplies.read(values)
    private val words = AppSettings.words.read(values).lines().map(String::trim).filter(String::isNotEmpty)

    fun hidden(message: String): Boolean = hidden(message, null)

    fun hidden(reply: Reply): Boolean = blocked(reply) || (reply.root == 0L && intro == reply.message.trim()) ||
        (goods && reply.goods) || hidden(reply.message, reply)

    private fun hidden(message: String, reply: Reply?): Boolean {
        if (words.any { message.contains(it, ignoreCase = true) }) return true
        val names = reply?.mentions
        if (maximum > 0 && (names?.size ?: message.count { it == '@' }) >= maximum) return true
        if (!mentionsOnly || reply?.hasEmotes == true || !reply?.pictures.isNullOrEmpty()) return false
        val text = if (reply != null && reply.root != reply.parent)
            message.substringAfter(':', message.substringAfter('：', message)) else message
        return '@' in text && mention.replace(text) {
            if (names == null || it.value.drop(1) in names) "" else it.value
        }.isBlank()
    }

    fun filter(items: List<Reply>, reveal: Long? = null): List<Reply> {
        if (blocked.isEmpty() && intro == null && !goods && words.isEmpty() && maximum == 0 && !mentionsOnly) return items
        return items.filterNot { hidden(it) && (it.id != reveal || blocked(it)) }.map { reply ->
            if (reply.preview.isEmpty()) reply else reply.copy(preview = reply.preview.filterNot { hidden(it) })
        }
    }

    private companion object { val mention = Regex("""@[^\s@]+""") }
}

internal val LocalComments = staticCompositionLocalOf { CommentPreferences(emptyMap<String, Any>()) }

@Composable
internal fun CommentMessage(reply: Reply, modifier: Modifier) {
    val limit = LocalComments.current.lines
    var expanded by rememberSaveable(reply.id, reply.message) { mutableStateOf(false) }
    var overflow by remember(reply.id, reply.message, limit) { mutableStateOf(false) }
    Text(reply.message, modifier, style = MaterialTheme.typography.bodyMedium,
        maxLines = if (limit == 0 || expanded) Int.MAX_VALUE else limit,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
    if (limit > 0 && (overflow || expanded)) {
        TextButton({ expanded = !expanded }) { Text(if (expanded) "收起评论" else "展开评论") }
    }
}
