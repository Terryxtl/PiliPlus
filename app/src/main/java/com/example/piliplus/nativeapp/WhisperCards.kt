package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class WhisperLinkTarget(val label: String, val route: String, val cover: String? = null, val detail: String = "")
internal data class WhisperCard(val text: String, val links: List<WhisperLinkTarget>, val cover: String?, val subtitle: String = "")

// Remote IM images use only the Bilibili image CDN. Never let stranger-controlled cards
// request arbitrary hosts on receipt. Text remains readable when an emote is unknown.
internal fun String.whisperCdn(): String? = https().toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
        it.host.endsWith(".hdslb.com")
}?.toString()

internal fun JSONObject.whisperEmotes(): Map<String, String> =
    (list("e_infos") + list("emotion_info") + list("emotes")).take(256).mapNotNull {
        val text = it.str("text")
        if (text.length !in 3..64 || !text.startsWith('[') || !text.endsWith(']')) return@mapNotNull null
        val image = it.str("gif_url").whisperCdn() ?: it.str("url").whisperCdn() ?: return@mapNotNull null
        text to image
    }.toMap()

internal fun JSONObject.whisperCard(type: Int): WhisperCard? {
    fun positive(key: String) = str(key).toLongOrNull()?.takeIf { it > 0 }
    val links = mutableListOf<WhisperLinkTarget>()
    val title = str("title")
    val id = positive("id")
    val text = when (type) {
        7 -> {
            val route = when (optInt("source")) {
                2 -> id?.let { "album:$it" }
                5 -> videoId(str("bvid")) ?: id?.let(::dynamicAvToBv)
                6 -> id?.let { "article:$it" }
                11 -> str("id").takeIf(::validDynamicId)?.let { "dynamic:$it" }
                16 -> id?.let { "ep:$it" }
                else -> null
            }
            if (route != null) links += WhisperLinkTarget("查看分享", route)
            "［分享］" + str("headline").ifBlank { title }
        }
        10 -> {
            for (suffix in listOf("", "_2", "_3", "1", "2", "3")) {
                feedRoute(str("jump_uri$suffix"))?.let {
                    links += WhisperLinkTarget(str("jump_text$suffix").ifBlank { "查看详情" }, it)
                }
            }
            (listOf(title, str("text")) + list("modules").map { listOf(it.str("title"), it.str("detail")).filter(String::isNotBlank).joinToString("  ") })
                .filter(String::isNotBlank).joinToString("\n")
        }
        11 -> {
            if (has("times") && optInt("times") == 0) return WhisperCard("内容已失效", emptyList(), null)
            videoId(str("bvid"))?.let { links += WhisperLinkTarget("查看视频", it) }
            listOf(title, obj("attach_msg").str("content")).filter(String::isNotBlank).joinToString("\n")
        }
        12 -> {
            positive("rid")?.let { links += WhisperLinkTarget("查看专栏", "article:$it") }
            listOf(title, str("summary")).filter(String::isNotBlank).joinToString("\n")
        }
        13 -> {
            feedRoute(str("jump_url"))?.let { links += WhisperLinkTarget("查看详情", it) }
            title.ifBlank { "［图片卡片］" }
        }
        14 -> {
            if (str("source") == "直播") positive("sourceID")?.let {
                links += WhisperLinkTarget("进入直播间", "live:$it")
            }
            title
        }
        16 -> {
            list("sub_cards").take(20).forEach { sub ->
                feedRoute(sub.str("jump_url"))?.let {
                    links += WhisperLinkTarget(sub.str("field1").ifBlank { "查看详情" }, it,
                        sub.str("cover_url").whisperCdn(),
                        listOf(sub.str("field2"), sub.str("field3")).filter(String::isNotBlank).joinToString("\n"))
                }
            }
            str("main_title")
        }
        else -> return null
    }
    val cover = listOf(str("thumb"), str("cover"), str("pic_url"), optJSONArray("image_urls")?.optString(0).orEmpty())
        .firstNotNullOfOrNull { it.whisperCdn() }
    val subtitle = when (type) {
        7, 14 -> {
            val kind = if (type == 14) str("source") else mapOf(2 to "相簿", 5 to "视频", 6 to "专栏",
                11 to "动态", 16 to "番剧")[optInt("source")].orEmpty()
            listOf(str("author"), kind).filter(String::isNotBlank).joinToString(" · ")
        }
        11 -> optLong("times").takeIf { it > 0 }?.let(::audioClock).orEmpty()
        else -> ""
    }
    return WhisperCard(text.ifBlank { "［消息卡片］" }, links.distinct(), cover, subtitle)
}

@Composable
internal fun WhisperCardLinks(card: WhisperCard, active: Active, open: Open) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    if (card.subtitle.isNotBlank()) Text(card.subtitle, style = MaterialTheme.typography.bodySmall)
    card.cover?.let { AsyncImage(whisperMedia(it), "卡片封面", Modifier.width(192.dp).heightIn(max = 116.dp)) }
    card.links.forEach { target ->
        TextButton({
            if (!target.route.startsWith("album:")) open(target.route)
            else if (!loading) {
                loading = true
                scope.launch {
                    try {
                        val id = withContext(Dispatchers.IO) {
                            app.accounts.scoped(active) { session ->
                                signed("/x/polymer/web-dynamic/v1/detail", session, mapOf(
                                    "rid" to target.route.substringAfter(':'), "type" to 2
                                )).obj("item").str("id_str").takeIf(::validDynamicId)
                                    ?: throw AccountFailure("相簿动态不可用")
                            }
                        }
                        open("dynamic:$id")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        app.note(e.readable())
                    } finally {
                        loading = false
                    }
                }
            }
        }, enabled = !loading) {
            target.cover?.let { AsyncImage(whisperMedia(it), "子卡片封面", Modifier.width(112.dp).height(63.dp)) }
            Column(Modifier.padding(start = 6.dp)) {
                Text(target.label, maxLines = 2)
                if (target.detail.isNotBlank()) Text(target.detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private val whisperToken = Regex("""https?://[^\s<>，。！？]+|\[[^\[\]\n]{1,62}]""")

@Composable
internal fun WhisperText(row: WhisperMessage, modifier: Modifier, color: Color, open: Open) {
    val links = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    val images = mutableMapOf<String, InlineTextContent>()
    val rich = buildAnnotatedString {
        var offset = 0
        for (match in whisperToken.findAll(row.text).take(256)) {
            append(row.text.substring(offset, match.range.first))
            val token = match.value
            val image = row.emotes[token]
            val route = if (token.startsWith("http")) feedRoute(token) else null
            when {
                image != null -> {
                    images[token] = InlineTextContent(Placeholder(1.4.em, 1.4.em, PlaceholderVerticalAlign.TextCenter)) {
                        AsyncImage(whisperMedia(image), token, Modifier.fillMaxSize())
                    }
                    appendInlineContent(token, token)
                }
                route != null -> withLink(LinkAnnotation.Clickable(token, links) { open(route) }) { append(token) }
                else -> append(token)
            }
            offset = match.range.last + 1
        }
        append(row.text.substring(offset))
    }
    Text(rich, modifier, color = color, inlineContent = images)
}
