package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.IOException
import kotlin.math.roundToLong

internal data class EpisodeMedia(val episode: Episode, val stream: Stream, val clips: List<SkipSegment>,
                                 val seasonId: Long = 0, val remotePosition: Long? = null, val subType: Int? = null)

internal fun Bili.episodeMedia(episode: Episode, quality: Int, dash: Boolean, sid: Long = 0): EpisodeMedia {
    if (!episode.available || episode.id <= 0 || episode.cid <= 0)
        throw IOException("服务未明确允许公开播放")
    val root = api("/pgc/player/web/v2/playurl", "ep_id" to episode.id, "cid" to episode.cid,
        "qn" to quality, "fnval" to (if (dash) 4048 else 1), "fnver" to 0)
    root.requirePlayable()
    val result = root.getJSONObject("result")
    return result.parseEpisode(episode, quality, sid, authorized = false)
}

internal fun JSONObject.parseEpisode(episode: Episode, quality: Int, sid: Long = 0,
                                     allowed: (String) -> Boolean = ::allowedMedia,
                                     authorized: Boolean = sid > 0): EpisodeMedia {
    val result = this
    result.requirePlayable()
    result.obj("arc").requirePlayable()
    result.obj("play_view_business_info").requirePlayable()
    val video = result.optJSONObject("video_info") ?: throw IOException("服务未提供指定分集的播放授权")
    for (node in listOf(result, result.obj("arc"), video, video.obj("dash"))) {
        node.requirePlayable()
        if ((sid > 0 && node.has("season_id") && node.optLong("season_id") != sid) || (node.has("ep_id") && node.optLong("ep_id") != episode.id) ||
            (node.has("cid") && node.optLong("cid") != episode.cid))
            throw IOException("服务未提供指定分集的公开播放源")
    }
    if (video.list("durl").any { !it.canWatch() || !allowed(it.str("url")) })
        throw IOException("服务未提供允许的媒体地址")
    val stream = if (authorized) video.authorizedDash(quality, allowed) else video.playable(quality, allowed = allowed)
    if (stream.quality <= 0 || (stream.videoTracks.isNotEmpty() && stream.audioTracks.isEmpty()))
        throw IOException("服务未提供完整的公开音视频")
    val progress = result.obj("play_view_business_info").obj("user_status").obj("watch_progress")
    val position = progress.str("current_watch_progress").toLongOrNull()?.takeIf {
        authorized && sid > 0 && it in -1..MAX_POSITION &&
            (!progress.has("ep_id") || progress.optLong("ep_id") == episode.id) &&
            (!progress.has("cid") || progress.optLong("cid") == episode.cid)
    }?.coerceAtLeast(0)
    return EpisodeMedia(episode, stream, parseEpisodeClips(video), sid, position,
        result.obj("arc").optInt("season_type").takeIf { it > 0 })
}

internal fun parseEpisodeClips(video: JSONObject): List<SkipSegment> =
    video.list("clip_info_list").mapNotNull { clip ->
        val category = when (clip.str("clipType")) {
            "CLIP_TYPE_OP" -> SegmentCategory.INTRO
            "CLIP_TYPE_ED" -> SegmentCategory.OUTRO
            else -> return@mapNotNull null
        }
        val start = clip.optDouble("start") * 1000
        val end = clip.optDouble("end") * 1000
        if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start ||
            end > video.optLong("timelength").takeIf { it > 0 }.let { it ?: Long.MAX_VALUE }) null
        else SkipSegment(category, start.roundToLong(), end.roundToLong()).takeIf { it.skippable }
    }.distinct().sortedBy { it.start }

// Official clips have no SponsorBlock UUID. Never send them to a third party.
@Composable
internal fun BoxScope.EpisodeSkip(player: Player, clips: List<SkipSegment>, mode: SkipAction, visible: Boolean) {
    if (mode == SkipAction.OFF || clips.isEmpty()) return
    var prompt by remember(player, mode) { mutableStateOf<SkipSegment?>(null) }
    LaunchedEffect(player, mode, clips) {
        val handled = mutableSetOf<String>()
        while (true) {
            val clip = clips.firstOrNull {
                it.end <= player.duration && player.currentPosition in it.start until it.end
            }
            if (mode == SkipAction.SKIP && clip != null && player.isPlaying && handled.add(clip.id))
                player.seekTo(clip.end)
            prompt = clip.takeIf { mode == SkipAction.PROMPT }
            delay(150)
        }
    }
    if (visible) prompt?.let { clip ->
        Button({ player.seekTo(clip.end); prompt = null }, Modifier.align(Alignment.CenterEnd)) {
            Text(if (clip.category == SegmentCategory.INTRO) "跳过片头" else "跳过片尾")
        }
    }
}
