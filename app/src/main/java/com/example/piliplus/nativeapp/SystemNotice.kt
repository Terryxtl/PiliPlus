package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration

internal data class NoticeSpan(val text: String, val route: String? = null)

private val noticeToken = Regex(
    """#\{([^}]{1,160})}\{([^}]{1,2048})}|【((?:BV[0-9A-Za-z]{10})|(?:[1-9]\d{0,15}))】|（([1-9]\d{0,19})）|(?:https?://|www\.)[^\s<>，。！？、）【】]+"""
)

// Keep malformed/blocked tokens visible, never execute remote schemes or raw markup.
internal fun noticeSpans(text: String): List<NoticeSpan> = buildList {
    var at = 0
    for (match in noticeToken.findAll(text).take(128)) {
        val (label, link, video, dynamic) = match.destructured
        val span = when {
            label.isNotEmpty() -> NoticeSpan(label, feedRoute(link.trim().removeSurrounding("\"")))
            video.isNotEmpty() -> NoticeSpan("【$video】", videoId(video) ?: video.toLongOrNull()?.let(::dynamicAvToBv))
            dynamic.isNotEmpty() -> NoticeSpan("（查看动态）", "dynamic:$dynamic")
            else -> {
                val raw = match.value
                NoticeSpan("网页链接", feedRoute(if (raw.startsWith("www.")) "https://$raw" else raw))
            }
        }
        if (span.route == null) continue
        if (match.range.first > at) add(NoticeSpan(text.substring(at, match.range.first)))
        add(span)
        at = match.range.last + 1
    }
    if (at < text.length) add(NoticeSpan(text.substring(at)))
}

@Composable
internal fun SystemNoticeBody(body: String, open: Open) {
    val spans = remember(body) { noticeSpans(body) }
    val style = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    Text(buildAnnotatedString {
        spans.forEach { span ->
            if (span.route == null) append(span.text)
            else withLink(LinkAnnotation.Clickable(span.route, style) { open(span.route) }) { append(span.text) }
        }
    })
}
