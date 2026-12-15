package com.example.piliplus.nativeapp

import org.json.JSONObject

// Upstream lib/pages/video/reply_search_item (+ child): the 插入内容 picker of the comment composer.
// The user searches videos or articles and the picked item's address is inserted into the comment.
// Upstream reads ReplyGrpc.searchItem (app gRPC gateway, SearchItemType VIDEO / ARTICLE). This app has
// no gRPC client, so the guest web search (/x/web-interface/wbi/search/type, WBI-signed through its
// "/wbi/" segment) stands in: video results are UGC only (no 番剧 / PGC), and an empty keyword shows
// a hint instead of the gateway's suggestions.

/** The two tabs, upstream ReplySearchType. [searchType] is the web search_type. */
enum class ReplySearchKind(val label: String, internal val searchType: String) {
    VIDEO("视频", "video"), ARTICLE("专栏", "article")
}

/**
 * One result. [url] is what goes into the comment, [route] what this app opens.
 * [duration] is the service's text (m:ss), empty for articles.
 */
data class ReplySearchItem(
    val title: String, val url: String, val route: String, val cover: String,
    val up: String = "", val duration: String = "",
) {
    /** Upstream inserts the address followed by a space. */
    val insertText get() = "$url "
}

/** [next] is the next page number, null at the end. */
data class ReplySearchResult(val items: List<ReplySearchItem>, val next: Int?)

internal fun Bili.replySearchItems(keyword: String, kind: ReplySearchKind, page: Int = 1): ReplySearchResult {
    val term = keyword.trim()
    require(term.isNotEmpty() && page > 0) { "请输入关键词" }
    val data = api("/x/web-interface/wbi/search/type", "keyword" to term, "search_type" to kind.searchType,
        "page" to page, "page_size" to 20, "platform" to "pc").obj("data")
    return parseReplySearch(data, kind, page)
}

/** Parses a search `data` object; results without a usable id or title are dropped. */
internal fun parseReplySearch(data: JSONObject, kind: ReplySearchKind, page: Int): ReplySearchResult {
    val items = data.list("result").mapNotNull { if (kind == ReplySearchKind.VIDEO) it.searchVideo() else it.searchArticle() }
    val pages = data.optInt("numPages", 0)
    val more = data.list("result").isNotEmpty() && page < pages
    return ReplySearchResult(items.distinctBy { it.url }, if (more) page + 1 else null)
}

private fun JSONObject.searchVideo(): ReplySearchItem? {
    val bvid = videoId(str("bvid")) ?: return null
    val title = str("title").clean().ifBlank { return null }
    return ReplySearchItem(title, "https://www.bilibili.com/video/$bvid", bvid, str("pic").https(),
        str("author").clean(), str("duration").takeIf { durationText.matches(it) }.orEmpty())
}

private fun JSONObject.searchArticle(): ReplySearchItem? {
    val cv = (str("id").toLongOrNull() ?: optLong("id")).takeIf { it > 0 } ?: return null
    val title = str("title").clean().ifBlank { return null }
    return ReplySearchItem(title, "https://www.bilibili.com/read/cv$cv", "article:$cv",
        optJSONArray("image_urls")?.optString(0).orEmpty().https(), str("author").clean())
}

private val durationText = Regex("""\d{1,3}(:\d{1,2}){1,2}""")
