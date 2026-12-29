package com.example.piliplus.nativeapp

import org.json.JSONObject
import java.io.IOException
import kotlinx.coroutines.async

internal fun String.isCourseRoute() = startsWith("course:") || startsWith("lesson:")

// Course catalog and playback have distinct account purposes. Never reuse a PGC id,
// video URL, or the video account's progress as a course history entry.
internal suspend fun PiliApp.coursePage(route: String, owner: Active?, checkVideo: Active? = null,
                                       expected: Identity = accounts.state.value): Pair<Season, Long?> {
    val lesson = route.startsWith("lesson:")
    val id = requireNotNull(route.substringBefore('?').substringAfter(':').positiveId())
    val field = if (lesson) "ep_id" else "season_id"
    val resume = !prefs.getBoolean("private", false) && prefs.getBoolean("resume", true)
    val history = if (resume) accounts.playbackOwner(owner, Purpose.HISTORY, expected) else null
    if (history?.reportHistory?.value == true) reports.async { Unit }.await()
    val path = "/pugv/view/web/season"
    val root = when {
        checkVideo != null -> {
            require(!prefs.getBoolean("private", false) && checkVideo === accounts.playbackOwner(owner, Purpose.VIDEO, expected))
            playerRead(checkVideo, Purpose.VIDEO) { signedRoot(path, it, mapOf(field to id)) }
        }
        history != null -> playerRead(history, Purpose.HISTORY) { signedRoot(path, it, mapOf(field to id)) }
        else -> api.guest { api(path, field to id) }
    }
    root.requirePlayable()
    val data = root.getJSONObject("data")
    val sid = requireNotNull(data.str("season_id").positiveId())
    if (!lesson && id != sid) throw IOException("服务未返回指定课程")
    val title = data.str("title").clean().ifBlank { "课程 $sid" }
    val entry = Entry("course:$sid", title, data.str("cover").https(), data.obj("up_info").str("uname"))
    val groupBlock = data.playbackBlock() ?: if (data.obj("rights").optInt("can_watch") != 1)
        "服务未明确授权课程播放" else null
    val ids = mutableSetOf<Long>()
    val episodes = data.list("episodes").mapNotNull { row ->
        val ep = row.str("ep_id").positiveId() ?: row.str("id").positiveId() ?: return@mapNotNull null
        val cid = row.str("cid").positiveId()
        if (!ids.add(ep) || row.has("season_id") && row.str("season_id").positiveId() != sid)
            throw IOException("服务返回了不一致的课程分集")
        val badge = row.str("badge")
        val block = groupBlock ?: row.playbackBlock() ?: when {
            cid == null || row.optInt("status") != 2 -> "服务未提供可播放的课时"
            listOf("试看", "预告", "购买", "付费", "会员").any { it in badge } -> "请前往官方页面核对课程权益"
            row.obj("rights").optInt("can_watch") != 1 && row.optInt("can_watch") != 1 &&
                row.optInt("is_free") != 1 -> "服务未明确授权本课时播放"
            else -> null
        }
        val name = listOf(row.str("title"), row.str("long_title")).filter { it.isNotBlank() }.joinToString(" · ")
        Episode(ep, cid ?: 0, name.ifBlank { "课时 $ep" }, badge, block == null, videoId(row.str("bvid")),
            block, row.str("aid").positiveId())
    }
    if (episodes.isEmpty() || lesson && id !in ids) throw IOException("服务未返回指定课程分集")
    val season = Season(entry, data.str("subtitle").ifBlank { data.str("brief") },
        listOf(Chapter("课程目录", episodes)), emptyList())
    val recent = if (history != null && checkVideo == null) data.obj("user_status").obj("progress").str("last_ep_id").positiveId() else null
    val initial = when {
        lesson -> id
        !resume -> null
        recent != null && recent in ids -> recent
        else -> writes.async {
            library.list(Shelf.HISTORY, owner?.profile?.mid ?: 0L).firstNotNullOfOrNull { item ->
                item.id.takeIf { it.startsWith("lesson:") }?.substringAfter(':')?.positiveId()?.takeIf { it in ids }
            }
        }.await()
    }
    return season to initial
}

internal suspend fun PiliApp.courseStart(owner: Active?, season: Season, ep: Episode, explicit: Long?,
                                        expected: Identity = accounts.state.value): Pair<EpisodeMedia, Long> {
    val sid = requireNotNull(season.entry.id.substringAfter(':').positiveId())
    require(season.entry.id == "course:$sid" && ep.available && ep.id > 0 && ep.cid > 0 &&
        season.chapters.any { ep in it.episodes })
    val quality = prefs.getInt("quality", 32)
    val args = mapOf<String, Any>("season_id" to sid, "ep_id" to ep.id, "cid" to ep.cid, "qn" to quality,
        "fnval" to if (prefs.getBoolean("separateTracks", false)) 4048 else 1, "fnver" to 0)
    val path = "/pugv/player/web/playurl"
    val privateMode = prefs.getBoolean("private", false)
    val video = if (privateMode) null else accounts.playbackOwner(owner, Purpose.VIDEO, expected)
    val useRemote = video != null && video.profile.mid == accounts.playbackOwner(owner, Purpose.HISTORY, expected)?.profile?.mid &&
        !privateMode && prefs.getBoolean("resume", true)
    fun parse(root: JSONObject, session: Session?): EpisodeMedia {
        root.requirePlayable()
        val data = root.getJSONObject("data")
        val info = data.optJSONObject("video_info") ?: data
        val result = if (info === data) JSONObject().put("video_info", data)
            .put("play_view_business_info", data.optJSONObject("play_view_business_info"))
            .put("arc", data.optJSONObject("arc")) else data
        for (node in listOf(root, data, data.obj("arc"), info, info.obj("dash")) + info.list("durl")) {
            node.requirePlayable()
            if (node.has("ep_id") && node.str("ep_id").positiveId() != ep.id ||
                node.has("season_id") && node.str("season_id").positiveId() != sid ||
                node.has("cid") && node.str("cid").positiveId() != ep.cid ||
                ep.aid != null && node.has("aid") && node.str("aid").positiveId() != ep.aid ||
                ep.bvid != null && node.has("bvid") && node.str("bvid") != ep.bvid)
                throw IOException("服务未返回指定课程的播放源")
        }
        val media = result.parseEpisode(ep, quality, sid, { session?.mediaUrl(it) ?: allowedMedia(it) }, session != null)
        return if (useRemote) media else media.copy(remotePosition = null)
    }
    val media = if (video == null) api.guest { parse(api(path, *args.toList().toTypedArray()), null) }
        else playerRead(video, Purpose.VIDEO) { parse(signedRoot(path, it, args), it) }
    return media to (explicit?.takeIf { it in 0..MAX_POSITION } ?: media.remotePosition
        ?: resumePosition(Shelf.HISTORY, "lesson:${ep.id}", owner?.profile?.mid ?: 0L))
}
