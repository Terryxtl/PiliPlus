package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
internal data class WhisperCard(val text: String, val links: List<WhisperLinkTarget>, val cover: String?, val subtitle: String = "",
                                val gallery: List<String> = emptyList())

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

// Apply the same native route checks as incoming links, including comment anchors and short links.
// Never extract a BV from an unrelated domain, an arbitrary query or a javascript URI.
internal fun whisperRoute(raw: String): String? {
    val input = raw.trim()
    if (input.length !in 1..4096 || input.any { it.isISOControl() || it.isWhitespace() }) return null
    val text = when {
        input.startsWith("//") -> "https:$input"
        input.startsWith("www.bilibili.com/") || input.startsWith("b23.tv/") ||
            input.startsWith("bili2233.cn/") -> "https://$input"
        else -> input
    }
    externalVideoId(text)?.let { return it }
    val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return null
    if (uri.host == null || uri.rawUserInfo != null || uri.port !in listOf(-1, 443)) return null
    if (uri.scheme.equals("bilibili", true) && uri.host.equals("audio", true)) {
        val sid = Regex("/(?:au)?([1-9][0-9]{0,17})/?").matchEntire(uri.rawPath)?.groupValues?.get(1)
        return sid?.let { "audio:$it" }
    }
    return incomingRoute(text) ?: feedRoute(text)
}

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
            "［分享］" + listOf(title, str("headline")).filter(String::isNotBlank).distinct().joinToString("\n")
        }
        10 -> {
            for (suffix in listOf("", "_2", "_3", "1", "2", "3")) {
                whisperRoute(str("jump_uri$suffix"))?.let {
                    links += WhisperLinkTarget(str("jump_text$suffix").ifBlank { "查看详情" }, it)
                }
            }
            (listOf(title, str("text")) + list("modules").map { listOf(it.str("title"), it.str("detail")).filter(String::isNotBlank).joinToString("  ") })
                .filter(String::isNotBlank).joinToString("\n")
        }
        11 -> {
            if (has("times") && optInt("times") == 0) return WhisperCard("内容已失效", emptyList(), null)
            (videoId(str("bvid")) ?: positive("aid")?.let(::dynamicAvToBv))?.let { links += WhisperLinkTarget("查看视频", it) }
            val attachment = optJSONObject("attach_msg") ?: runCatching { JSONObject(str("attach_msg")) }.getOrNull()
            listOf(title, attachment?.str("content").orEmpty()).filter(String::isNotBlank).joinToString("\n")
        }
        12 -> {
            positive("rid")?.let { links += WhisperLinkTarget("查看专栏", "article:$it") }
            listOf(title, str("summary")).filter(String::isNotBlank).joinToString("\n")
        }
        13 -> {
            whisperRoute(str("jump_url"))?.let { links += WhisperLinkTarget("查看详情", it) }
            title.ifBlank { "［图片卡片］" }
        }
        14 -> {
            if (str("source") == "直播") positive("sourceID")?.let {
                links += WhisperLinkTarget("进入直播间", "live:$it")
            }
            title
        }
        16 -> {
            val plain = mutableListOf(str("main_title"))
            list("sub_cards").take(20).forEach { sub ->
                whisperRoute(sub.str("jump_url"))?.let {
                    links += WhisperLinkTarget(sub.str("field1").ifBlank { "查看详情" }, it,
                        sub.str("cover_url").whisperCdn(),
                        listOf(sub.str("field2"), sub.str("field3")).filter(String::isNotBlank).joinToString("\n"))
                } ?: run {
                    plain += listOf(sub.str("field1"), sub.str("field2"), sub.str("field3"))
                        .filter(String::isNotBlank).joinToString(" · ")
                }
            }
            plain.filter(String::isNotBlank).joinToString("\n")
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
    val images = if (type == 12) optJSONArray("image_urls") else null
    val gallery = (0 until minOf(9, images?.length() ?: 0)).mapNotNull { images?.optString(it)?.whisperCdn() }
    return WhisperCard(text.ifBlank { "［消息卡片］" }, links.distinct(), cover, subtitle, gallery.distinct())
}

@Composable
internal fun WhisperCardLinks(card: WhisperCard, active: Active, open: Open) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    if (card.subtitle.isNotBlank()) Text(card.subtitle, style = MaterialTheme.typography.bodySmall)
    fun follow(target: WhisperLinkTarget) {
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
    }
    val images = card.gallery.ifEmpty { listOfNotNull(card.cover) }
    val only = card.links.singleOrNull()
    if (images.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEach { url ->
            val tap = if (only != null) Modifier.clickable(enabled = !loading) { follow(only) } else Modifier
            AsyncImage(whisperMedia(url), "卡片封面", tap.width(if (images.size > 1) 116.dp else 192.dp).height(116.dp))
        }
    }
    card.links.forEach { target ->
        TextButton({ follow(target) }, enabled = !loading) {
            target.cover?.let { AsyncImage(whisperMedia(it), "子卡片封面", Modifier.width(112.dp).height(63.dp)) }
            Column(Modifier.padding(start = 6.dp)) {
                Text(target.label, maxLines = 2)
                if (target.detail.isNotBlank()) Text(target.detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private val whisperToken = Regex("""(?:(?:https?|bilibili)://|(?<![a-zA-Z0-9.])(?:www\.bilibili\.com|b23\.tv|bili2233\.cn)/)[^\s<>，。！？、；）】》]+|\[[^\[\]\n]{1,62}]""")

@Composable
internal fun WhisperText(row: WhisperMessage, modifier: Modifier, color: Color, open: Open) {
    val links = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    val images = mutableMapOf<String, InlineTextContent>()
    val rich = buildAnnotatedString {
        var offset = 0
        for (match in whisperToken.findAll(row.text).take(256)) {
            append(row.text.substring(offset, match.range.first))
            val token = match.value.trimEnd('.', ',', ';', '!', ')')
            val image = row.emotes[token]
            val route = if (token.startsWith('[')) null else whisperRoute(token)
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
            append(match.value.substring(token.length))
            offset = match.range.last + 1
        }
        append(row.text.substring(offset))
    }
    Text(rich, modifier, color = color, inlineContent = images)
}
