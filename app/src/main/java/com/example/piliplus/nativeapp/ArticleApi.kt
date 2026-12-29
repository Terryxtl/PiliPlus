package com.example.piliplus.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Native 专栏 (cv) reading. Ported from upstream lib/http/dynamics.dart (articleView, articleList)
 * and lib/pages/article (body selection: opus paragraphs, then ops JSON, then HTML).
 *
 * Bodies are reduced to a few plain blocks. Nothing here runs page code: HTML is tokenised only
 * to find text, headings, quotes, dividers and images, and everything else degrades to text.
 */
internal sealed interface Block {
    data class Heading(val text: String, val format: ArticleFormat = ArticleFormat()) : Block
    data class Paragraph(val text: String, val format: ArticleFormat = ArticleFormat()) : Block
    data class Quote(val text: String, val format: ArticleFormat = ArticleFormat()) : Block
    data class Code(val text: String) : Block
    /** [width] and [height] are the source pixels when the service gives them, otherwise 0. */
    data class Image(val url: String, val width: Int = 0, val height: Int = 0, val caption: String = "") : Block
    /** A linked card. [target] is a native route, a bilibili.com https address, or empty. */
    data class Card(val title: String, val image: String, val target: String) : Block
    data class Product(val card: DynamicAttachment) : Block
    data class Poll(val id: Long, val title: String, val info: String) : Block
    data object Divider : Block
}

internal data class Article(
    val id: Long, val title: String, val author: String, val mid: Long, val face: String,
    val published: Long, val views: Long, val likes: Long, val replies: Long, val favorites: Long,
    val words: Long, val banner: String, val blocks: List<Block>,
    /** The 文集 this article belongs to, or 0. */
    val listId: Long = 0, val listName: String = "",
    /** The article's dynamic, which upstream likes through; empty when the service gave none. */
    val dynId: String = "",
) {
    val url get() = "https://www.bilibili.com/read/cv$id"
}

internal data class ArticleItem(val id: Long, val title: String, val published: Long)
internal data class ArticleList(
    val id: Long, val name: String, val author: String, val mid: Long, val summary: String,
    val articles: List<ArticleItem>,
) {
    val url get() = "https://www.bilibili.com/read/readlist/rl$id"
    /** The articles before and after [cvid] in the list's own order. */
    fun neighbors(cvid: Long): Pair<ArticleItem?, ArticleItem?> {
        val index = articles.indexOfFirst { it.id == cvid }
        if (index < 0) return null to null
        return articles.getOrNull(index - 1) to articles.getOrNull(index + 1)
    }
}

/**
 * Upstream signs these with WBI. [Bili.api] only signs paths containing "/wbi/", so the
 * integrator should add `|| path in ARTICLE_SIGNED_PATHS` to its signing condition.
 */
internal val ARTICLE_SIGNED_PATHS = setOf("/x/article/view")

private val cvRoute = Regex(
    """(?:https://(?:www|m)\.bilibili\.com/read/(?:mobile/|native/)?)?cv([1-9]\d{0,17})/?(?:[?#].*)?""",
    RegexOption.IGNORE_CASE)
private val mobileRoute = Regex("""https://(?:www|m)\.bilibili\.com/read/(?:mobile|native)/([1-9]\d{0,17})/?(?:[?#].*)?""")
private val listRoute = Regex(
    """(?:https://(?:www|m)\.bilibili\.com/read/readlist/)?rl([1-9]\d{0,17})/?(?:[?#].*)?""",
    RegexOption.IGNORE_CASE)

/** Maps cv ids and bilibili.com read addresses to "article:<cvid>" or "readlist:<id>" routes. */
internal fun articleRoute(input: String): String? {
    val text = input.trim()
    (cvRoute.matchEntire(text) ?: mobileRoute.matchEntire(text))?.groupValues?.get(1)?.toLongOrNull()
        ?.let { return "article:$it" }
    listRoute.matchEntire(text)?.groupValues?.get(1)?.toLongOrNull()?.let { return "readlist:$it" }
    return null
}

internal fun Bili.article(cvid: Long): Article {
    require(cvid > 0)
    val data = api("/x/article/view", "id" to cvid, "gaia_source" to "main_web", "web_location" to "333.976")
        .optJSONObject("data") ?: throw IOException("服务未返回专栏内容")
    return parseArticle(data, cvid)
}

internal fun Bili.articleList(id: Long): ArticleList {
    require(id > 0)
    val data = api("/x/article/list/web/articles", "id" to id, "web_location" to "333.1400")
        .optJSONObject("data") ?: throw IOException("服务未返回文集")
    return parseArticleList(data, id)
}

internal fun parseArticle(data: JSONObject, cvid: Long): Article {
    val id = data.optLong("id", cvid)
    if (id != cvid) throw IOException("服务未返回指定专栏")
    val author = data.obj("author")
    val stats = data.obj("stats")
    val paragraphs = data.obj("opus").obj("content").list("paragraphs")
    val content = data.str("content")
    var blocks = when {
        paragraphs.isNotEmpty() -> opusBlocks(paragraphs)
        data.optInt("type") == 3 -> opsBlocks(data.optJSONArray("ops") ?: opsFrom(content))
        else -> htmlBlocks(content)
    }
    // A type 3 article without readable ops may still carry HTML.
    if (blocks.isEmpty() && paragraphs.isEmpty() && content.isNotBlank() && content.trimStart().first() !in "{[")
        blocks = htmlBlocks(content)
    if (blocks.isEmpty()) data.str("summary").decodeEntities().trim().takeIf(String::isNotEmpty)
        ?.let { blocks = listOf(Block.Paragraph(it)) }
    val list = data.optJSONObject("list")
    return Article(id, data.str("title").decodeEntities().trim().ifBlank { "专栏 cv$id" },
        author.str("name"), author.optLong("mid"), author.str("face").https(),
        data.optLong("publish_time").takeIf { it > 0 } ?: data.optLong("ctime"),
        stats.optLong("view"), stats.optLong("like"), stats.optLong("reply"), stats.optLong("favorite"),
        data.optLong("words"), articleImage(data.str("banner_url")).orEmpty(), blocks,
        list?.optLong("id")?.takeIf { it > 0 } ?: 0L, list?.str("name")?.decodeEntities().orEmpty(),
        data.str("dyn_id_str").takeIf { it.isNotEmpty() && it.all(Char::isDigit) }.orEmpty())
}

// ---- 点赞与收藏 (upstream lib/pages/article/controller.dart onLike, onFav) ----

/** The account's state on an article from /x/article/viewinfo. Counts are -1 when the service gave none. */
internal data class ArticleState(val liked: Boolean, val favorite: Boolean, val likes: Long, val favorites: Long)

internal fun parseArticleState(data: JSONObject): ArticleState {
    val stats = data.obj("stats")
    fun count(key: String) = if (stats.has(key) && !stats.isNull(key)) stats.optLong(key, -1) else -1
    return ArticleState(data.optInt("like") == 1 || data.optBoolean("like"), data.optBoolean("favorite"),
        count("like"), count("favorite"))
}

private fun wbiParams(params: Map<String, Any>, webKey: String): Map<String, Any> {
    if (webKey.length < 59) return params
    return signedQuery(params, webKey, System.currentTimeMillis() / 1000).split('&').associate {
        val pair = it.split('=', limit = 2)
        java.net.URLDecoder.decode(pair[0], "UTF-8") to java.net.URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }
}

/** Like and favourite state, read with the account; WBI-signed with the profile's key, as upstream. */
internal fun AccountApi.articleState(session: Session, cvid: Long, webKey: String = ""): ArticleState {
    require(cvid > 0)
    return parseArticleState(signed("/x/article/viewinfo", session, wbiParams(mapOf("id" to cvid, "mobi_app" to "pc",
        "from" to "web", "gaia_source" to "main_web"), webKey)))
}

/**
 * Likes the article ([like] true) or cancels. Upstream thumbs the article's dynamic; without one,
 * the article's own web like (/x/article/like, type 1 like, 2 cancel) is used.
 */
internal fun AccountApi.likeArticle(session: Session, cvid: Long, dynId: String, like: Boolean) {
    require(cvid > 0)
    if (dynId.isNotEmpty() && dynId.all(Char::isDigit)) {
        signedJson("/x/dynamic/feed/dyn/thumb", session, JSONObject().put("dyn_id_str", dynId)
            .put("up", if (like) 1 else 2).put("spmid", "333.1365.0.0"))
    } else signedRoot("/x/article/like", session, form = mapOf("id" to cvid, "type" to if (like) 1 else 2))
}

/** Adds the article to the account's 收藏 ([add] true) or removes it. */
internal fun AccountApi.favArticle(session: Session, cvid: Long, add: Boolean) {
    require(cvid > 0)
    signedRoot(if (add) "/x/article/favorites/add" else "/x/article/favorites/del", session, form = mapOf("id" to cvid))
}

internal fun parseArticleList(data: JSONObject, id: Long): ArticleList {
    val info = data.obj("list")
    val listId = info.optLong("id", id)
    if (listId != id) throw IOException("服务未返回指定文集")
    val author = data.obj("author")
    val articles = data.list("articles").mapNotNull { item ->
        val cv = item.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
        ArticleItem(cv, item.str("title").decodeEntities().trim().ifBlank { "cv$cv" }, item.optLong("publish_time"))
    }.distinctBy { it.id }
    return ArticleList(id, info.str("name").decodeEntities().trim().ifBlank { "文集 rl$id" },
        author.str("name"), author.optLong("mid").takeIf { it > 0 } ?: info.optLong("mid"),
        info.str("summary").decodeEntities().trim(), articles)
}

private val imageHosts = listOf("hdslb.com", "biliimg.com", "bilibili.com")

/** An https image on Bilibili's own image hosts, or null. */
internal fun articleImage(raw: String): String? {
    val url = raw.trim().https().takeIf { it.isNotEmpty() && ' ' !in it } ?: return null
    val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase() ?: return null
    return url.takeIf { imageHosts.any { host == it || host.endsWith(".$it") } }
}

// ---- opus paragraphs (lib/models/dynamics/article_content_model.dart) ----

private fun JSONObject.childNodes() = list("children").flatMap { it.obj("text").list("nodes") }

internal fun opusBlocks(paragraphs: List<JSONObject>): List<Block> = paragraphs.flatMap { item ->
    val kind = item.optInt("para_type")
    val nodes = item.obj("text").list("nodes")
    val align = item.optInt("align")
    when (kind) {
        1, 4 -> listOfNotNull(articleText(nodes.ifEmpty { item.obj("blockquote").childNodes() }, kind, align))
        2 -> item.obj("pic").list("pics").ifEmpty { listOf(item.obj("pic")) }.mapNotNull { pic ->
            articleImage(pic.str("url"))?.let { Block.Image(it, pic.optInt("width"), pic.optInt("height"), pic.str("caption")) }
        }
        3 -> listOf(Block.Divider)
        5 -> item.obj("list").let { list ->
            list.list("children").ifEmpty { list.list("items") }.mapNotNull { entry ->
                val indent = "  ".repeat((entry.optInt("level", 1) - 1).coerceIn(0, 4))
                articleText(entry.childNodes().ifEmpty { entry.list("nodes") }, kind, align, "$indent• ")
            }
        }
        6 -> linkCards(item.obj("link_card").obj("card"))
        7 -> listOfNotNull(item.obj("code").str("content").takeIf(String::isNotBlank)?.let(Block::Code))
        8 -> listOfNotNull(articleText(item.obj("heading").list("nodes").ifEmpty { nodes }, kind, align))
        else -> listOfNotNull(articleText(nodes.ifEmpty { item.obj("heading").list("nodes") }, kind, align))
    }
}

private fun linkCards(card: JSONObject): List<Block> {
    val type = card.str("type").removePrefix("LINK_CARD_TYPE_").lowercase()
    if (type == "goods") return dynamicAttachments(JSONObject().put("goods", card.obj("goods"))).map(Block::Product)
    if (type == "vote" || type == "eva3_vote") {
        val vote = if (type == "vote") card.obj("vote") else card.obj("eva3_vote").obj("info")
        val id = vote.socialId("vote_id").takeIf { it > 0 } ?: card.socialId("oid")
        val desc = vote.str("desc").ifBlank { vote.str("title") }
        if (id <= 0) return listOfNotNull(desc.takeIf(String::isNotBlank)?.let { Block.Paragraph(it) })
        return listOf(Block.Poll(id, desc, vote.str("join_num").let { if (it.isBlank()) "" else it + "人参与" }))
    }
    if (type == "eva3_comment") {
        val comment = card.obj(type)
        val info = comment.obj("info")
        val title = info.str("link_show_text").ifBlank { info.obj("source").str("desc") }
        return listOf(Block.Card(title.ifBlank { "查看评论" }, "", cardRoute(comment.str("resource_url"))))
    }
    if (type == "eva3_toy") {
        val info = card.obj(type).obj("info")
        return listOf(Block.Card(info.str("title").ifBlank { "查看详情" },
            articleImage(info.str("poster")).orEmpty(), cardRoute(info.str("jump_uri"))))
    }
    if (type == "eva3_user") {
        val user = card.obj(type).obj("info").obj("user")
        val mid = user.socialId("mid")
        if (mid > 0) return listOf(Block.Card(user.str("name").ifBlank { mid.toString() },
            articleImage(user.str("face")).orEmpty(), "user:$mid"))
    }
    val body = when (type) {
        "eva3_opus", "eva3_video" -> card.obj(type).obj("info")
        else -> listOf("ugc", "opus", "common", "live", "music").map(card::obj).firstOrNull { it.length() > 0 }
    }
    if (body == null) return listOfNotNull(card.obj("item_null").str("text")
        .takeIf(String::isNotBlank)?.let { Block.Paragraph(it) })
    val title = body.str("title").ifBlank { body.str("head_text") }.ifBlank { body.str("content") }.decodeEntities().trim()
    if (title.isBlank()) return emptyList()
    val cover = body.str("cover").ifBlank { body.list("pics").firstOrNull()?.str("src").orEmpty() }
    return listOf(Block.Card(title, articleImage(cover).orEmpty(), cardRoute(body.str("jump_url"))))
}

// ---- ops (lib/models_new/article/article_view/ops.dart, type 3 articles) ----

private fun opsFrom(content: String): JSONArray? = runCatching {
    val text = content.trim()
    when {
        text.startsWith("[") -> JSONArray(text)
        text.startsWith("{") -> JSONObject(text).optJSONArray("ops")
        else -> null
    }
}.getOrNull()

internal fun opsBlocks(ops: JSONArray?): List<Block> {
    val blocks = mutableListOf<Block>()
    val text = StringBuilder()
    fun flush() {
        text.split('\n').map(String::trim).filter(String::isNotEmpty).mapTo(blocks, Block::Paragraph)
        text.clear()
    }
    for (i in 0 until (ops?.length() ?: 0)) {
        val op = ops?.optJSONObject(i) ?: continue
        when (val insert = op.opt("insert")) {
            is String -> text.append(insert)
            is JSONObject -> {
                flush()
                val kind = insert.keys().asSequence().firstOrNull { it.endsWith("-card") } ?: continue
                val card = insert.obj(kind)
                val image = articleImage(card.str("url"))
                val id = card.str("id")
                val route = when (kind) {
                    "article-card" -> id.removePrefix("cv").removePrefix("CV").toLongOrNull()?.takeIf { it > 0 }?.let { "article:$it" }
                    "video-card" -> videoId(id)
                    else -> null
                }
                if (route != null) blocks += Block.Card(
                    card.str("alt").ifBlank { if (kind == "article-card") "相关专栏" else "相关视频" }, image.orEmpty(), route)
                else if (image != null) blocks += Block.Image(image, card.optDouble("width", 0.0).toInt(),
                    card.optDouble("height", 0.0).toInt())
            }
        }
    }
    flush()
    return blocks
}

// ---- HTML (old articles) ----

private val htmlToken = Regex("""<!--[\s\S]*?-->|<(/?)([a-zA-Z][a-zA-Z0-9]*)((?:[^>"']|"[^"]*"|'[^']*')*)>""")
private val htmlAttribute = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
private val skipped = setOf("script", "style", "noscript", "iframe", "object", "svg", "template", "head", "title",
    "video", "audio", "canvas", "select", "textarea", "math")
private val boxes = setOf("p", "div", "section", "article", "header", "footer", "figure", "ul", "ol", "table",
    "tr", "dl", "dt", "dd", "main", "aside", "nav")
private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val spaces = Regex("""[ \t\r\n\u000c]+""")

private fun attributes(raw: String) = htmlAttribute.findAll(raw).associate { match ->
    match.groupValues[1].lowercase() to match.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty().decodeEntities()
}

internal fun htmlBlocks(html: String): List<Block> {
    val blocks = mutableListOf<Block>()
    val text = StringBuilder()
    var skip = 0
    var heading = 0
    var quote = 0
    var pre = 0
    var caption = false
    val lists = ArrayDeque<IntArray>() // [-1] for unordered, [n] counter for ordered
    fun flush() {
        val lines = text.toString().split('\n')
        text.clear()
        val value = if (pre > 0) lines.joinToString("\n") { it.trimEnd() }.trim('\n')
            else lines.map(String::trim).filter(String::isNotEmpty).joinToString("\n")
        if (value.isBlank()) return
        val last = blocks.lastOrNull()
        blocks += when {
            caption && last is Block.Image && last.caption.isEmpty() -> { blocks.removeAt(blocks.lastIndex); last.copy(caption = value) }
            pre > 0 -> Block.Code(value)
            heading > 0 -> Block.Heading(value)
            quote > 0 -> Block.Quote(value)
            else -> Block.Paragraph(value)
        }
    }
    fun appendText(raw: String) {
        val decoded = raw.decodeEntities()
        text.append(if (pre > 0) decoded.replace("\r", "") else decoded.replace(spaces, " "))
    }
    var position = 0
    for (match in htmlToken.findAll(html)) {
        if (skip == 0 && match.range.first > position) appendText(html.substring(position, match.range.first))
        position = match.range.last + 1
        val name = match.groupValues[2].lowercase()
        if (name.isEmpty()) continue // comment
        val closing = match.groupValues[1] == "/"
        val raw = match.groupValues[3]
        val selfClosing = raw.trimEnd().endsWith("/")
        if (name in skipped) {
            if (closing) skip = (skip - 1).coerceAtLeast(0) else if (!selfClosing) skip++
            continue
        }
        if (skip > 0) continue
        when (name) {
            "br" -> text.append('\n')
            "hr" -> { flush(); blocks += Block.Divider }
            "img" -> {
                val attrs = attributes(raw)
                val source = attrs["data-src"]?.takeIf(String::isNotBlank) ?: attrs["src"].orEmpty()
                val url = articleImage(source)
                if (url != null && "/mall/" !in url) when {
                    "/emote/" in url -> text.append(attrs["alt"].orEmpty())
                    "cut-off" in attrs["class"].orEmpty() -> { flush(); blocks += Block.Divider }
                    else -> {
                        flush()
                        blocks += Block.Image(url, attrs["width"]?.toDoubleOrNull()?.toInt() ?: 0,
                            attrs["height"]?.toDoubleOrNull()?.toInt() ?: 0)
                    }
                }
            }
            "li" -> {
                flush()
                if (!closing) {
                    val counter = lists.lastOrNull()
                    text.append(if (counter != null && counter[0] >= 0) "${++counter[0]}. " else "• ")
                }
            }
            "ul", "ol" -> {
                flush()
                if (closing) lists.removeLastOrNull()
                else if (!selfClosing) lists.addLast(intArrayOf(if (name == "ol") 0 else -1))
            }
            "figcaption" -> { flush(); caption = !closing }
            "blockquote" -> { flush(); quote = (quote + if (closing) -1 else 1).coerceAtLeast(0) }
            "pre" -> { flush(); pre = (pre + if (closing) -1 else 1).coerceAtLeast(0) }
            "td", "th" -> if (closing) text.append(' ')
            in headings -> { flush(); heading = (heading + if (closing) -1 else 1).coerceAtLeast(0) }
            in boxes -> flush()
            else -> {} // inline or unknown tags keep only their text
        }
    }
    if (skip == 0 && position < html.length) appendText(html.substring(position))
    flush()
    return blocks
}

private val entity = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});""")
private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "ensp" to " ", "emsp" to " ", "thinsp" to " ", "hellip" to "…", "mdash" to "—", "ndash" to "–",
    "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "middot" to "·", "copy" to "©",
    "reg" to "®", "times" to "×", "laquo" to "«", "raquo" to "»", "bull" to "•", "zwj" to "", "zwnj" to "")

/** Decodes HTML character references without touching anything else. */
internal fun String.decodeEntities(): String = if ('&' !in this) this else entity.replace(this) { match ->
    val value = match.groupValues[1]
    val code = when {
        value.startsWith("#x") || value.startsWith("#X") -> value.substring(2).toIntOrNull(16)
        value.startsWith("#") -> value.substring(1).toIntOrNull()
        else -> return@replace named[value] ?: match.value
    }
    if (code == null || code == 0 || !Character.isValidCodePoint(code)) match.value else String(Character.toChars(code))
}

/** 1234 → "1234", 12345 → "1.2万", 123456789 → "1.2亿". */
internal fun countText(value: Long): String = when {
    value >= 100_000_000 -> String.format(java.util.Locale.ROOT, "%.1f亿", value / 100_000_000.0)
    value >= 10_000 -> String.format(java.util.Locale.ROOT, "%.1f万", value / 10_000.0)
    else -> value.coerceAtLeast(0).toString()
}
