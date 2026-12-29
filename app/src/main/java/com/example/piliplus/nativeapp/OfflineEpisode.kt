package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import org.json.JSONObject

internal enum class OfflineKind(val view: String, val play: String, val field: String) {
    SEASON("/pgc/view/web/season", "/pgc/player/web/v2/playurl", "result"),
    COURSE("/pugv/view/web/season", "/pugv/player/web/playurl", "data")
}

internal data class OfflineEpisode(val kind: OfflineKind, val season: Long, val id: Long) {
    init { require(season > 0 && id > 0) }
    val group get() = "${kind.name}-$season"
    val url get() = if (kind == OfflineKind.COURSE) "${REFERER}cheese/play/ep$id" else "${REFERER}bangumi/play/ep$id"
    fun json() = JSONObject().put("kind", kind.name).put("season", season).put("id", id)
    constructor(data: JSONObject) : this(OfflineKind.valueOf(data.getString("kind")), data.getLong("season"), data.getLong("id"))
}

internal data class CacheEpisode(val target: OfflineEpisode, val bvid: String, val cid: Long, val title: String,
                                val number: Int, val duration: Long)
internal data class CacheCatalog(val name: String, val episodes: List<CacheEpisode>)

private fun JSONObject.permitsEpisode(course: Boolean): Boolean {
    val rights = obj("rights")
    return canWatch() && clearForOffline(course) && rights.clearForOffline(course) &&
        listOf("allow_download", "new_allow_download", "download", "allow_cache").any {
            rights.opt(it) == 1 || opt(it) == 1
        }
}

internal fun JSONObject.cacheCatalog(kind: OfflineKind, season: Long): CacheCatalog {
    val course = kind == OfflineKind.COURSE
    val data = getJSONObject(kind.field)
    if (!clearForOffline(course) || data.optLong("season_id") != season || !data.permitsEpisode(course) ||
        data.obj("rights").opt("can_watch") != 1) throw OfflineError("服务未明确授权本季离线缓存")
    var number = 0
    val episodes = (listOf(data) + data.list("section")).flatMap { section ->
        val permitted = section.canWatch() && section.clearForOffline(course)
        section.list("episodes").mapNotNull { row ->
            number++
            if (!permitted) return@mapNotNull null
            val episode = row.optLong("ep_id", row.optLong("id"))
            val cid = row.optLong("cid")
            val bvid = row.str("bvid")
            if (episode <= 0 || cid <= 0 || !row.canWatch() || !row.clearForOffline(course) ||
                row.optLong("season_id", season) != season || bvid.isNotEmpty() && videoId(bvid) != bvid ||
                row.optInt("status", -1) != 2 || row.optInt("is_preview") != 0 ||
                listOf("会员", "付费", "试看", "购买", "限免", "预告").any { it in row.str("badge") } ||
                kind == OfflineKind.COURSE && !row.permitsEpisode(course)) return@mapNotNull null
            val title = listOf(row.str("title"), row.str("long_title")).filter { it.isNotEmpty() }
                .joinToString(" · ").ifEmpty { "EP$episode" }
            val duration = row.optLong("duration")
            val unit = if (course) 1000L else 1L
            CacheEpisode(OfflineEpisode(kind, season, episode), bvid, cid, title, number,
                if (duration in 1..(MAX_POSITION / unit)) duration * unit else 0)
        }
    }
    val cids = episodes.groupingBy { it.cid }.eachCount()
    val ids = episodes.groupingBy { it.target }.eachCount()
    return CacheCatalog(data.str("title").ifBlank { "剧集 $season" },
        episodes.filter { cids[it.cid] == 1 && ids[it.target] == 1 })
}

internal fun Bili.episodeDownload(task: OfflineItem): JSONObject {
    val target = checkNotNull(task.episode)
    val kind = target.kind
    val course = kind == OfflineKind.COURSE
    val catalog = api(kind.view, "season_id" to target.season).cacheCatalog(kind, target.season)
    val lesson = catalog.episodes.singleOrNull {
        it.target == target && it.cid == task.cid && it.bvid == task.bvid
    } ?: throw OfflineError("服务未明确授权此分集离线缓存")
    val response = api(kind.play, "ep_id" to target.id, "cid" to task.cid, "qn" to task.quality,
        "fnval" to if (task.options.format == OfflineFormat.MP4) 1 else 4048, "fnver" to 0)
    val result = response.getJSONObject(kind.field)
    val video = if (kind == OfflineKind.SEASON || result.has("video_info")) result.getJSONObject("video_info") else result
    for (node in listOf(response, result, result.obj("arc"), result.obj("play_view_business_info"), video)) {
        if (!node.canWatch() || !node.clearForOffline(course) ||
            node.has("ep_id") && node.optLong("ep_id") != target.id ||
            node.has("season_id") && node.optLong("season_id") != target.season ||
            node.has("cid") && node.optLong("cid") != task.cid ||
            node.has("bvid") && node.str("bvid") != task.bvid)
            throw OfflineError("服务未提供已授权的分集缓存源")
    }
    if (!video.has("timelength") && lesson.duration > 0) video.put("timelength", lesson.duration)
    return video
}

@Composable
internal fun EpisodeCacheButton(kind: OfflineKind, season: Long, current: Long?, open: Open) {
    val app = LocalApp.current
    val owner = signedIn()
    var visible by remember(owner, owner?.session, season) { mutableStateOf(false) }
    Row {
        TextButton({ visible = true }) { Text(if (kind == OfflineKind.COURSE) "缓存课程" else "缓存剧集") }
        if (kind == OfflineKind.COURSE && current == null)
            TextButton({ open("course-cache:ss$season") }) { Text("离线选课") }
    }
    if (!visible) return
    val dismiss = { visible = false }
    var loaded by remember { mutableStateOf<CacheCatalog?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(season, owner) {
        try {
            loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val response = if (owner == null) app.api.guest { api(kind.view, "season_id" to season) }
                else app.accounts.scoped(owner) { signedRoot(kind.view, it, mapOf("season_id" to season)) }
                response.cacheCatalog(kind, season)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.readable()
        }
    }
    val catalog = loaded
    if (catalog == null || catalog.episodes.isEmpty()) {
        AlertDialog(dismiss, title = { Text("检查离线授权") }, text = {
            when {
                error != null -> Text(error.orEmpty())
                catalog == null -> LinearProgressIndicator()
                else -> Text("没有明确授权的可缓存分集")
            }
        }, confirmButton = { TextButton(dismiss) { Text("关闭") } })
    } else {
        val index = if (current == null) 0 else catalog.episodes.indexOfFirst { it.target.id == current }
        val detail = Detail(Entry(catalog.episodes.first().target.group, catalog.name), 0, "",
            catalog.episodes.map { Part(it.cid, it.title) }, offlineAllowed = true)
        CacheDialog(detail, index, open, catalog, dismiss)
    }
}
