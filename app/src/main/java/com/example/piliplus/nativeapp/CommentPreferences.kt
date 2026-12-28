package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow

/** Work on the displayed message only, never the request or the server's pagination cursor. */
internal class CommentPreferences(values: Map<String, *>) {
    val lines = AppSettings.lines.read(values)
    private val maximum = AppSettings.mentions.read(values)
    private val mentionsOnly = AppSettings.mentionOnly.read(values)
    private val words = AppSettings.words.read(values).lines().map(String::trim).filter(String::isNotEmpty)

    fun hidden(message: String): Boolean {
        if (words.any { message.contains(it, ignoreCase = true) }) return true
        if (maximum > 0 && message.count { it == '@' } >= maximum) return true
        return mentionsOnly && '@' in message && mention.replace(message, "").isBlank()
    }

    fun filter(items: List<Reply>): List<Reply> {
        if (words.isEmpty() && maximum == 0 && !mentionsOnly) return items
        return items.filterNot { hidden(it.message) }.map { reply ->
            if (reply.preview.isEmpty()) reply else reply.copy(preview = reply.preview.filterNot { hidden(it.message) })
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
