package com.example.piliplus.nativeapp

import org.json.JSONObject

// Module J2. 小站 (upstream lib/pages/bubble at the PARITY baseline; not present in the local Flutter
// checkout, so the endpoint and fields here follow the web client and are only tested with synthetic JSON).
// Reached from www.bilibili.com/bubble/home/<id> and www.bilibili.com/tribee/home/<id> through the in-app
// browser's link routing (WebPage.kt webRoute).

internal data class BubblePost(val id: String, val title: String, val author: String, val time: String, val info: String)
internal data class BubbleCategory(val id: String, val name: String)
internal data class BubbleSort(val type: Int, val text: String)
internal data class BubbleFeed(
    val name: String, val posts: List<BubblePost>, val categories: List<BubbleCategory>,
    /** Empty when the service does not offer sorting. */
    val sorts: List<BubbleSort>, val sort: Int?,
)

internal fun parseBubble(data: JSONObject): BubbleFeed {
    val posts = data.obj("content").list("dyn_list").mapNotNull {
        val id = it.str("dyn_id")
        val title = it.str("title").trim()
        if (!validDynamicId(id) || title.isEmpty()) return@mapNotNull null
        val meta = it.obj("meta")
        val info = listOf(meta.str("view_stat"), meta.str("reply_count").takeIf { r -> r.isNotBlank() }?.let { r -> "$r 评论" })
            .filterNotNull().filter { s -> s.isNotBlank() }.joinToString(" · ")
        BubblePost(id, title, meta.str("author"), meta.str("time_text"), info)
    }.distinctBy { it.id }
    val categories = data.obj("category").list("category_list").mapNotNull {
        val name = it.str("name")
        if (name.isBlank()) null else BubbleCategory(it.str("id"), name)
    }
    val sortInfo = data.obj("sort_info")
    val sorts = if (sortInfo.optBoolean("show_sort")) sortInfo.list("sort_items").mapNotNull {
        val text = it.str("text")
        if (text.isBlank() || !it.has("sort_type")) null else BubbleSort(it.optInt("sort_type"), text)
    } else emptyList()
    val current = if (sortInfo.has("cur_sort_type")) sortInfo.optInt("cur_sort_type") else null
    return BubbleFeed(data.obj("base_info").obj("tribe_info").str("title"), posts, categories, sorts, current)
}

internal fun Bili.bubble(tribeId: Long, categoryId: String?, sortType: Int?, page: Int): BubbleFeed {
    require(tribeId > 0 && page >= 1)
    val args = mutableListOf<Pair<String, Any>>("tribee_id" to tribeId)
    if (!categoryId.isNullOrBlank()) args += "category_id" to categoryId
    if (sortType != null) args += "sort_type" to sortType
    args += listOf("page_size" to 20, "page_num" to page, "web_location" to "333.40165",
        "x-bili-device-req-json" to """{"platform":"web","device":"pc","spmid":"333.40165"}""")
    return parseBubble(api("/x/tribee/v1/dyn/all", *args.toTypedArray()).obj("data"))
}
