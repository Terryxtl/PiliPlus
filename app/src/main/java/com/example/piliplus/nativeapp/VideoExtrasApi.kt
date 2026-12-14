package com.example.piliplus.nativeapp

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToLong

// Video extras (G2): chapters (view_point), AI summary (ai_conclusion) and SponsorBlock (空降助手).

// Paths that need a WBI signature but carry no "/wbi/" segment. The integrator adds these to
// the signing condition in Bili.api(); until then the summary request goes out unsigned.
internal val VIDEO_EXTRAS_SIGNED_PATHS = setOf("/x/web-interface/view/conclusion/get")

// ---- 章节 (view_point) ----

/** One chapter. [from] and [to] are seconds, as the service returns them. */
internal data class ViewPoint(val from: Long, val to: Long, val title: String, val image: String)

/** Chapters from a /x/player/wbi/v2 `data` object. Upstream shows them only when the first one has type 2. */
internal fun parseViewPoints(data: JSONObject): List<ViewPoint> {
    val items = data.list("view_points")
    if (items.firstOrNull()?.optInt("type") != 2) return emptyList()
    return items.mapNotNull {
        if (!it.has("from")) return@mapNotNull null
        val from = it.optLong("from").coerceAtLeast(0)
        val to = it.optLong("to", from).coerceAtLeast(from)
        ViewPoint(from, to, it.str("content").trim(), it.str("imgUrl").https())
    }.sortedBy { it.from }
}

/** Separate from [Bili.captions] so Bili.kt stays untouched; the same signed endpoint. */
internal fun Bili.viewPoints(id: String, cid: Long): List<ViewPoint> {
    require(videoId(id) == id && cid > 0)
    return parseViewPoints(api("/x/player/wbi/v2", "bvid" to id, "cid" to cid).obj("data"))
}

// ---- AI 摘要 (ai_conclusion) ----

internal data class AiPart(val seconds: Long, val text: String)
internal data class AiSection(val title: String, val seconds: Long, val parts: List<AiPart>)

internal sealed interface AiSummary {
    data class Ready(val summary: String, val outline: List<AiSection>) : AiSummary
    /** data.code 1: the service is still working on it. */
    data object Pending : AiSummary
    data object None : AiSummary
}

/** Parses a whole /x/web-interface/view/conclusion/get response whose outer code is 0. */
internal fun parseAiSummary(response: JSONObject): AiSummary {
    val data = response.optJSONObject("data") ?: return AiSummary.None
    when (data.optInt("code", -1)) {
        0 -> Unit
        1 -> return AiSummary.Pending
        else -> return AiSummary.None
    }
    val result = data.optJSONObject("model_result") ?: return AiSummary.None
    val outline = result.list("outline").mapNotNull { section ->
        val parts = section.list("part_outline").mapNotNull { part ->
            val text = part.str("content").trim()
            if (text.isEmpty()) null else AiPart(part.optLong("timestamp").coerceAtLeast(0), text)
        }
        val title = section.str("title").trim()
        if (title.isEmpty() && parts.isEmpty()) null
        else AiSection(title, section.optLong("timestamp").coerceAtLeast(0), parts)
    }
    val summary = result.str("summary").trim()
    return if (summary.isEmpty() && outline.isEmpty()) AiSummary.None else AiSummary.Ready(summary, outline)
}

/**
 * Upstream asks only when signed in and WBI-signs the query. This app has no signed WBI call
 * outside AccountApi, so the request goes out as a guest; the service may refuse it.
 */
internal fun Bili.aiSummary(bvid: String, cid: Long, upMid: String): AiSummary {
    require(videoId(bvid) == bvid && cid > 0)
    val mid = upMid.toLongOrNull()?.takeIf { it > 0 }
    val args = listOfNotNull<Pair<String, Any>>("bvid" to bvid, "cid" to cid, mid?.let { "up_mid" to it })
    return parseAiSummary(api("/x/web-interface/view/conclusion/get", *args.toTypedArray()))
}

// ---- 空降助手 (SponsorBlock) ----

/** Upstream HttpString.sponsorBlockBaseUrl (BilibiliSponsorBlock). */
internal const val SPONSOR_BLOCK_SERVER = "https://www.bsbsb.top"

/** Upstream SegmentType: API key, Chinese name and short name, in upstream order. */
internal enum class SegmentCategory(val key: String, val title: String, val short: String) {
    SPONSOR("sponsor", "赞助/恰饭", "赞助"),
    SELF_PROMO("selfpromo", "无偿/自我推广", "推广"),
    EXCLUSIVE_ACCESS("exclusive_access", "独家访问/抢先体验", "品牌合作"),
    INTERACTION("interaction", "三连/互动提醒", "三连提醒"),
    POI_HIGHLIGHT("poi_highlight", "精彩时刻/重点", "精彩时刻"),
    INTRO("intro", "过场/开场动画", "开场动画"),
    OUTRO("outro", "鸣谢/结束画面", "片尾"),
    PREVIEW("preview", "回顾/概要", "预览"),
    PADDING("padding", "填充内容/前黑/后黑", "填充内容"),
    FILLER("filler", "离题闲聊/玩笑", "离题"),
    MUSIC_OFFTOPIC("music_offtopic", "音乐:非音乐部分", "非音乐");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
    }
}

/** What to do when playback reaches a segment. Upstream's default is to skip (once). */
internal enum class SkipAction(val label: String) { SKIP("跳过"), PROMPT("提示"), OFF("关闭") }

/** [start] and [end] are milliseconds. */
internal data class SkipSegment(val category: SegmentCategory, val start: Long, val end: Long, val uuid: String = "") {
    val id get() = uuid.ifBlank { "${category.key}:$start-$end" }
    /** Zero-length marks (full-video labels, highlight points) are never skipped. */
    val skippable get() = end > start
}

/** Same query upstream sends: the plain BV id and cid, no hash prefix. */
internal fun sponsorBlockUrl(bvid: String, cid: Long): String {
    require(videoId(bvid) == bvid && cid > 0)
    return "$SPONSOR_BLOCK_SERVER/api/skipSegments".toHttpUrl().newBuilder()
        .addQueryParameter("videoID", bvid).addQueryParameter("cid", cid.toString()).build().toString()
}

/** The service answers a JSON array; segment bounds are seconds. Unknown categories are dropped. */
internal fun parseSkipSegments(body: String): List<SkipSegment> {
    val items = JSONArray(body).objects()
    return items.mapNotNull {
        val category = SegmentCategory.of(it.str("category")) ?: return@mapNotNull null
        val bounds = it.optJSONArray("segment") ?: return@mapNotNull null
        if (bounds.length() < 2) return@mapNotNull null
        val start = (bounds.optDouble(0) * 1000).takeIf { v -> v.isFinite() }?.roundToLong() ?: return@mapNotNull null
        val end = (bounds.optDouble(1) * 1000).takeIf { v -> v.isFinite() }?.roundToLong() ?: return@mapNotNull null
        if (start < 0 || end < start) null else SkipSegment(category, start, end, it.str("UUID"))
    }.sortedBy { it.start }
}

/** How far before and after a segment's start an automatic skip may fire during playback. */
private const val SKIP_LEAD_MS = 300L
private const val SKIP_WINDOW_MS = 1500L

/**
 * The segment to skip at [position], if any. Fires only as playback reaches a segment's start,
 * so seeking into the middle of one leaves it alone, unless [anywhere] (the first check after
 * the segments arrive, like upstream). Each segment is skipped once ([handled] holds their ids).
 */
internal fun dueSkip(segments: List<SkipSegment>, action: (SegmentCategory) -> SkipAction, position: Long,
                     handled: Set<String>, anywhere: Boolean = false): SkipSegment? =
    segments.firstOrNull {
        it.skippable && action(it.category) == SkipAction.SKIP && it.id !in handled &&
            position < it.end && position >= it.start - SKIP_LEAD_MS &&
            (anywhere || position <= it.start + SKIP_WINDOW_MS)
    }

/** The 提示 segment the position is inside, if any. */
internal fun promptAt(segments: List<SkipSegment>, action: (SegmentCategory) -> SkipAction, position: Long): SkipSegment? =
    segments.firstOrNull {
        it.skippable && action(it.category) == SkipAction.PROMPT && position >= it.start && position < it.end
    }

/** Settings live in their own prefs file. Off by default: nothing goes to the third-party server until enabled. */
internal class SponsorBlockPrefs(private val prefs: SharedPreferences) {
    val enabled get() = prefs.getBoolean("enabled", false)
    fun setEnabled(value: Boolean) = prefs.edit().putBoolean("enabled", value).apply()
    fun action(category: SegmentCategory): SkipAction =
        prefs.getString("action." + category.key, null)?.let { name -> SkipAction.entries.firstOrNull { it.name == name } }
            ?: SkipAction.SKIP
    fun setAction(category: SegmentCategory, action: SkipAction) =
        prefs.edit().putString("action." + category.key, action.name).apply()
    fun actions(): Map<SegmentCategory, SkipAction> = SegmentCategory.entries.associateWith(::action)
}

private val sponsorPrefs = WeakHashMap<PiliApp, SponsorBlockPrefs>()

internal val PiliApp.sponsorBlock: SponsorBlockPrefs
    get() = synchronized(sponsorPrefs) {
        sponsorPrefs.getOrPut(this) { SponsorBlockPrefs(getSharedPreferences("sponsor_block", Context.MODE_PRIVATE)) }
    }

/**
 * Segments for one part from the SponsorBlock server, through the app's shared OkHttp client.
 * Returns nothing, and sends nothing, while the switch is off. 404 means no segments.
 */
internal suspend fun PiliApp.sponsorSegments(bvid: String, cid: Long): List<SkipSegment> {
    if (!sponsorBlock.enabled) return emptyList()
    val request = Request.Builder().url(sponsorBlockUrl(bvid, cid))
        // Upstream identifies its requests by app name, as the server's API notes ask.
        .header("origin", "PiliPlus").header("User-Agent", AGENT).build()
    val client = mediaClient.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    val body = suspendCancellableCoroutine<String?> { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        when {
                            it.code == 404 -> null
                            !it.isSuccessful -> throw IOException("服务返回 HTTP ${it.code}")
                            else -> it.body?.string() ?: throw IOException("响应为空")
                        }
                    }
                }
                if (continuation.isActive) result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
            }
        })
    }
    return body?.let(::parseSkipSegments).orEmpty()
}
