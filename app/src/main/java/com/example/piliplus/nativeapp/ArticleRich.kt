package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import org.json.JSONObject

internal data class ArticleSpan(val from: Int, val to: Int, val route: String, val bold: Boolean,
                                val italic: Boolean, val strike: Boolean)
internal data class ArticleFormat(val spans: List<ArticleSpan> = emptyList(), val align: Int = 0)

internal fun articleText(nodes: List<JSONObject>, kind: Int, align: Int, prefix: String = ""): Block? {
    val text = StringBuilder()
    val spans = mutableListOf<ArticleSpan>()
    for (node in nodes) {
        val rich = node.obj("rich")
        val word = node.obj("word")
        val link = node.obj("link")
        val body = when {
            link.length() > 0 -> link
            rich.length() > 0 -> rich
            else -> word
        }
        val value = when {
            node.has("formula") && !node.isNull("formula") -> articleFormula(node.obj("formula").str("latex_content"))
            body === link -> link.str("show_text").ifBlank { link.str("link") }
            body === rich -> rich.str("text").ifEmpty { rich.str("orig_text") }
            else -> word.str("words")
        }
        if (value.isEmpty()) continue
        val route = when {
            body === link -> cardRoute(link.str("link"))
            rich.str("type") == "RICH_TEXT_NODE_TYPE_AT" && rich.socialId("rid") > 0 -> "user:" + rich.socialId("rid")
            body === rich -> cardRoute(rich.str("jump_url"))
            else -> ""
        }
        val style = body.obj("style")
        val bold = style.optBoolean("bold")
        val italic = style.optBoolean("italic")
        val strike = style.optBoolean("strikethrough")
        if (route.isNotEmpty() || bold || italic || strike)
            spans += ArticleSpan(text.length, text.length + value.length, route, bold, italic, strike)
        text.append(value)
    }
    val line = text.toString().trim('\n')
    if (line.isBlank()) return null
    val shift = prefix.length - text.indexOf(line)
    val format = ArticleFormat(spans.mapNotNull {
        val start = maxOf(prefix.length, it.from + shift)
        val end = minOf(prefix.length + line.length, it.to + shift)
        if (start < end) it.copy(from = start, to = end) else null
    }, align)
    return when (kind) {
        4 -> Block.Quote(prefix + line, format)
        8 -> Block.Heading(prefix + line, format)
        else -> Block.Paragraph(prefix + line, format)
    }
}

@Composable
internal fun ArticleLine(value: String, format: ArticleFormat, open: Open, style: TextStyle,
                         modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val current by rememberUpdatedState(open)
    val annotated = remember(value, format, primary) {
        buildAnnotatedString {
            append(value)
            for (span in format.spans) {
                addStyle(SpanStyle(fontWeight = if (span.bold) FontWeight.Bold else null,
                    fontStyle = if (span.italic) FontStyle.Italic else null,
                    textDecoration = if (span.strike) TextDecoration.LineThrough else null), span.from, span.to)
                if (span.route.isNotEmpty()) addLink(LinkAnnotation.Clickable(span.route,
                    TextLinkStyles(SpanStyle(color = primary))) { current(span.route) }, span.from, span.to)
            }
        }
    }
    Text(annotated, modifier.fillMaxWidth(), style = style,
        textAlign = when (format.align) { 1 -> TextAlign.Center; 2 -> TextAlign.End; else -> TextAlign.Start })
}
