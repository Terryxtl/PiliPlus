package com.example.piliplus.nativeapp

import android.text.Html
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

const val REFERER = "https://www.bilibili.com/"
const val AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
private const val BASE = "https://api.bilibili.com"
private val bv = Regex("""BV[a-zA-Z0-9]{10}""")

fun videoId(input: String): String? = bv.matchEntire(input)?.value
    ?: Regex("""https://(?:www|m)\.bilibili\.com/video/(BV[a-zA-Z0-9]{10})(?:[/?#].*)?""")
        .matchEntire(input)?.groupValues?.get(1)

fun videoRoute(input: String): String? {
    val id = videoId(input) ?: return null
    val number = android.net.Uri.parse(input).takeIf { it.isHierarchical }?.getQueryParameter("p")?.toIntOrNull()
    return if (number != null && number > 1) "$id#${number - 1}" else id
}

data class Entry(
    val id: String, val title: String, val image: String = "", val by: String = "",
    val mid: String = "", val info: String = ""
)
data class Part(val cid: Long, val name: String)
data class Detail(val video: Entry, val aid: Long, val description: String, val parts: List<Part>,
                  val offlineAllowed: Boolean = false)
data class Comment(val author: String, val message: String, val likes: Int, val replies: List<Comment>)
fun JSONArray?.objects() = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }
fun JSONObject.obj(key: String) = optJSONObject(key) ?: JSONObject()
fun JSONObject.list(key: String) = optJSONArray(key).objects()
fun JSONObject.str(key: String) = optString(key).takeUnless { it == "null" }.orEmpty()
fun String.https() = when {
    startsWith("//") -> "https:$this"
    startsWith("http://") -> replaceFirst("http:", "https:")
    startsWith("https://") -> this
    else -> ""
}
fun String.clean() = Html.fromHtml(this, Html.FROM_HTML_MODE_LEGACY).toString().trim()
private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("%7E", "~")
private fun query(params: Map<String, Any>) = params.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value.toString()) }

// Ported from upstream lib/utils/wbi_sign.dart. Use only the guest navigation response.
internal fun signedQuery(params: Map<String, Any>, key: String, seconds: Long): String {
    require(key.length >= 59) { "服务未返回有效的公开请求参数" }
    val order = listOf(46,47,18,2,53,8,23,32,15,50,10,31,58,3,45,35,27,43,5,49,33,9,42,19,29,28,14,39,12,38,41,13)
    val mix = order.joinToString("") { key[it].toString() }
    val text = query((params + ("wts" to seconds)).toSortedMap().mapValues {
        it.value.toString().replace(Regex("[!'()*]"), "")
    })
    val hash = MessageDigest.getInstance("MD5").digest((text + mix).toByteArray()).joinToString("") { "%02x".format(it) }
    return "$text&w_rid=$hash"
}

private val client = OkHttpClient.Builder().followRedirects(false).callTimeout(18, TimeUnit.SECONDS).build()
private val defaultGet: (String) -> ByteArray = { request(it) }
private fun request(url: String, started: (Call) -> Unit = {}): ByteArray {
    val request = Request.Builder().url(url).header("Referer", REFERER).header("User-Agent", AGENT).build()
    client.newCall(request).also(started).execute().use {
        if (!it.isSuccessful) throw IOException("服务返回 HTTP ${it.code}")
        return it.body?.bytes() ?: throw IOException("响应为空")
    }
}

class Bili(private val get: (String) -> ByteArray = defaultGet) {
    // A page can own several sequential requests (navigation keys, then play info).
    // Cancel the current call even when it is blocked reading the response body.
    internal suspend fun <T> guest(load: Bili.() -> T): T = withContext(Dispatchers.IO) {
        if (get !== defaultGet) return@withContext runInterruptible { load() }
        suspendCancellableCoroutine { continuation ->
            val current = AtomicReference<Call>()
            continuation.invokeOnCancellation { current.get()?.cancel() }
            val scoped = Bili { url ->
                request(url) { call ->
                    current.set(call)
                    if (!continuation.isActive) call.cancel()
                }
            }
            continuation.resumeWith(runCatching { scoped.load() })
        }
    }

    private var keys = ""
    private var updated = 0L

    @Synchronized
    private fun key(now: Long): String {
        if (now - updated !in 0..21600 || keys.isEmpty()) {
            val nav = JSONObject(String(get("$BASE/x/web-interface/nav")))
            if (nav.optInt("code") !in listOf(0, -101)) throw IOException("无法加载公开请求参数")
            val img = nav.obj("data").obj("wbi_img")
            keys = listOf("img_url", "sub_url").joinToString("") {
                img.str(it).substringAfterLast('/').substringBefore('.')
            }
            updated = now
        }
        return keys
    }

    internal fun api(path: String, vararg args: Pair<String, Any>): JSONObject {
        val now = System.currentTimeMillis() / 1000
        val params = if ("/wbi/" in path || path == "/x/web-interface/ranking/v2" ||
            path.endsWith("/getRoomPlayInfo") || path in ARTICLE_SIGNED_PATHS ||
            path in VIDEO_EXTRAS_SIGNED_PATHS || path in LIVE_EXTRAS_SIGNED_PATHS || path in SPACE_SIGNED_PATHS || path in MUSIC_SIGNED_PATHS) signedQuery(mapOf(*args), key(now), now) else query(mapOf(*args))
        val url = if (path.startsWith("https://")) path else BASE + path
        val response = JSONObject(String(get("$url?$params")))
        val code = response.optInt("code", -1)
        if (code != 0) throw IOException("接口 $code · " + when (code) {
            -101 -> "需要登录"
            -352, -412, -403 -> "服务限制了本次访问，请稍后重试"
            else -> response.str("message").take(90)
        })
        return response
    }

    private fun JSONObject.video(): Entry? {
        val id = videoId(str("bvid")) ?: return null
        val owner = obj("owner")
        val stat = obj("stat")
        val count = stat.str("view").ifBlank { str("play") }
        return Entry(id, str("title").clean(), str("pic").https(),
            owner.str("name").ifBlank { str("author") }, owner.str("mid").ifBlank { str("mid") },
            if (count.isBlank()) "" else "$count 播放")
    }

    fun feed(section: String, page: Int, zone: Int): List<Entry> {
        val data = when (section) {
            "推荐" -> api("/x/web-interface/wbi/index/top/feed/rcmd", "fresh_idx" to page - 1, "version" to 1, "homepage_ver" to 1,
                "brush" to page - 1, "fresh_type" to 4, "ps" to 20, "feed_version" to "V8").obj("data").list("item")
            "热门" -> api("/x/web-interface/popular", "pn" to page, "ps" to 20).obj("data").list("list")
            "分区" -> api("/x/web-interface/ranking/v2", "rid" to zone, "type" to "all").obj("data").list("list")
            "直播" -> return api("https://api.live.bilibili.com/xlive/web-interface/v1/second/getUserRecommend",
                "page" to page, "page_size" to 30, "platform" to "web").obj("data").list("list").mapNotNull { it.liveEntry() }
            else -> return api("/pgc/season/index/result", "st" to 1, "order" to 3,
                "season_version" to -1, "spoken_language_type" to -1, "area" to -1, "is_finish" to -1,
                "copyright" to -1, "season_status" to -1, "season_month" to -1, "year" to -1,
                "style_id" to -1, "sort" to 0, "season_type" to 1, "type" to 1,
                "page" to page, "pagesize" to 20,
                *if (section == "影视") arrayOf("index_type" to 102) else emptyArray()).obj("data").list("list").mapNotNull { it.seasonEntry() }
        }
        return data.mapNotNull { it.video() }
    }

    fun weekly() = api("/x/web-interface/popular/series/list").obj("data").list("list")
        .map { it.getInt("number") to it.str("subject") }
    fun weeklyVideos(number: Int) = api("/x/web-interface/popular/series/one", "number" to number)
        .obj("data").list("list").mapNotNull { it.video() }
    fun classics(page: Int) = api("/x/web-interface/popular/precious", "page_size" to 100, "page" to page)
        .obj("data").list("list").mapNotNull { it.video() }
    fun suggestions(input: String) = api("/x/web-interface/suggest", "term" to input, "highlight" to 0)
        .obj("data").obj("result").list("tag").map { it.str("term") }.filter { it.isNotBlank() }

    fun trending(): List<String> = api("/x/v2/search/trending/ranking", "limit" to 20)
        .obj("data").list("list").map { it.str("keyword") }.filter(String::isNotBlank)

    fun search(term: String, type: String, page: Int, order: String, duration: Int): List<Entry> =
        searchPage(term, type, page, order, duration).items

    internal fun searchPage(term: String, type: String, page: Int, order: String = "", duration: Int = 0,
                            filter: SearchTypeFilter? = null): SearchBatch<Entry> {
        val args = buildList<Pair<String, Any>> {
            val sort = filter?.order ?: order
            if (sort.isNotEmpty()) add("order" to sort)
            if (type == "video" && duration > 0) add("duration" to duration)
            if (type == "article") add("category_id" to (filter?.category ?: 0))
            if (type == "bili_user") {
                add("order_sort" to (filter?.direction ?: 0))
                add("user_type" to (filter?.category ?: 0))
            }
        }
        val data = api("/x/web-interface/wbi/search/type", "keyword" to term, "search_type" to type,
            "page" to page, *args.toTypedArray(), "page_size" to 20, "platform" to "pc",
            "web_location" to 1430654).searchData()
        val entries = data.list("result").mapNotNull {
            val title = it.str("title").clean()
            when (type) {
                "bili_user" -> it.allResultUser()
                "media_bangumi", "media_ft" -> it.seasonEntry()
                "live_room" -> it.liveEntry()
                "article" -> it.optLong("id").takeIf { cv -> cv > 0 }?.let { cv -> Entry("article:$cv", title,
                    it.optJSONArray("image_urls")?.optString(0).orEmpty().https(), it.str("author")) }
                else -> it.allResultVideo()
            }
        }
        return SearchBatch(entries, data.searchPages(type))
    }

    fun detail(id: String): Detail {
        require(videoId(id) == id)
        val data = api("/x/web-interface/wbi/view", "bvid" to id).getJSONObject("data")
        data.obj("rights").requirePublic()
        val entry = data.video() ?: throw IOException("无视频详情")
        val parts = data.list("pages").map { Part(it.getLong("cid"), it.str("part")) }
        return Detail(entry, data.getLong("aid"), data.str("desc"),
            parts.ifEmpty { listOf(Part(data.getLong("cid"), entry.title)) },
            entry.id == id && data.permitsOffline())
    }
    fun related(id: String) = api("/x/web-interface/archive/related", "bvid" to id).list("data").mapNotNull { it.video() }
    fun comments(aid: Long, sort: Int, page: Int): List<Comment> {
        fun comment(item: JSONObject, nested: Boolean): Comment = Comment(item.obj("member").str("uname"),
            item.obj("content").str("message"), item.optInt("like"),
            if (nested) emptyList() else item.list("replies").map { comment(it, true) })
        return api("/x/v2/reply", "type" to 1, "oid" to aid, "sort" to sort, "pn" to page)
            .obj("data").list("replies").map { comment(it, false) }
    }

    fun posts(mid: String): List<Entry> {
        require(mid.toLongOrNull()?.let { it > 0 } == true)
        return api("/x/polymer/web-dynamic/v1/feed/space", "host_mid" to mid)
            .obj("data").list("items").mapNotNull { item ->
                val modules = item.obj("modules")
                val author = modules.obj("module_author")
                val dynamic = modules.obj("module_dynamic")
                val major = dynamic.obj("major")
                val archive = major.obj("archive")
                val video = videoId(archive.str("bvid"))
                    ?: major.obj("article").optLong("id").takeIf { it > 0 }?.let { "article:$it" }
                val text = dynamic.obj("desc").str("text").ifEmpty { archive.str("title") }
                val target = video ?: item.str("id_str").takeIf(::validDynamicId)?.let { "dynamic:$it" }
                if (text.isBlank() || target == null) null else Entry(target,
                    text, archive.str("cover").ifBlank {
                        major.obj("draw").list("items").firstOrNull()?.str("src").orEmpty()
                    }.https(), author.str("name"), mid, author.str("pub_time"))
            }
    }

    fun submissions(mid: String, page: Int) =
        api("/x/space/wbi/arc/search", "mid" to mid, "pn" to page, "ps" to 30, "order" to "pubdate")
            .obj("data").obj("list").list("vlist").mapNotNull { it.video() }

    fun stream(id: String, cid: Long, quality: Int, separateTracks: Boolean = false): Stream {
        val data = api("/x/player/wbi/playurl", "bvid" to id, "cid" to cid, "qn" to quality,
            "fnval" to 16, "fnver" to 0,
            *if (separateTracks) emptyArray() else arrayOf("platform" to "html5")).getJSONObject("data")
        return data.playable(quality)
    }

    internal fun offlineSource(task: OfflineItem): OfflineSource {
        // Always re-read permission and part membership, even for a resumed transfer.
        val detail = detail(task.bvid)
        if (!detail.offlineAllowed || detail.parts.none { it.cid == task.cid })
            throw OfflineError("服务未授权该分集离线缓存")
        val data = api("/x/player/wbi/playurl", "bvid" to task.bvid, "cid" to task.cid,
            "qn" to task.quality, "fnval" to 16, "fnver" to 0, "platform" to "html5").getJSONObject("data")
        return data.offlineSource(task.quality)
    }

    fun captions(id: String, cid: Long): List<Caption> =
        api("/x/player/wbi/v2", "bvid" to id, "cid" to cid).obj("data")
            .obj("subtitle").list("subtitles").mapNotNull { it.caption() }

    fun cues(track: Caption): List<Cue> {
        require(validCaptionUrl(track.url))
        return parseCues(get(track.url))
    }

    fun danmaku(cid: Long) = parseDanmaku(get("$BASE/x/v1/dm/list.so?oid=$cid"))
}
