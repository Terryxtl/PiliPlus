package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

// Only the control request is authenticated. Media3 and LAN renderers receive a CDN URL,
// never a Passport cookie, App key, CSRF token or the authenticated transport.
internal fun credentialFreeMediaUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    return allowedMedia(url) && parsed.queryParameterNames.none {
        it.lowercase() in setOf("access_key", "mobile_access_key", "access_token", "refresh_token",
            "bili_jct", "sessdata", "csrf", "cookie")
    }
}

internal fun Session.mediaUrl(url: String): Boolean =
    credentialFreeMediaUrl(url) && (accessKey.isEmpty() || !url.contains(accessKey))

private fun JSONObject.checkSource(cid: Long, bvid: String? = null, episode: Long? = null) {
    playbackBlock()?.let { throw AccountFailure(it) }
    if ((has("cid") && optLong("cid") != cid) ||
        (episode != null && has("ep_id") && optLong("ep_id") != episode) ||
        (bvid != null && has("bvid") && str("bvid") != bvid))
        throw AccountFailure("服务未授权播放指定视频")
}

private fun PiliApp.videoAccount(main: Active?, expected: Identity): Active? =
    if (prefs.getBoolean("private", false)) null else accounts.playbackOwner(main, Purpose.VIDEO, expected)

private suspend fun <T> Accounts.videoRequest(video: Active, params: Map<String, Any>, episode: Boolean,
                                              parse: (JSONObject, Session) -> T): T =
    cancellableCalls { started ->
        scopedFor(video, Purpose.VIDEO) { session ->
            val path = if (episode) "/ogv/player/playview" else "/x/player/wbi/playurl"
            val args = params + mapOf("fnver" to 0, "fourk" to 1, "voice_balance" to 0,
                "gaia_source" to "pre-load", "web_location" to 1315873)
            val query = signedQuery(args, video.profile.webKey, System.currentTimeMillis() / 1000)
            val response = observing(started).signedRoot("$path?$query", session)
            response.playbackBlock()?.let { throw AccountFailure(it) }
            parse(response.obj("data"), session)
        }
    }

internal suspend fun PiliApp.authorizedVideo(main: Active?, id: String, cid: Long, quality: Int, dash: Boolean,
                                             expected: Identity = accounts.state.value): Stream {
    val video = videoAccount(main, expected) ?: return api.guest { stream(id, cid, quality, dash) }
    require(videoId(id) == id && cid > 0)
    val params = mapOf("bvid" to id, "cid" to cid, "qn" to quality, "fnval" to if (dash) 4048 else 1)
    return accounts.videoRequest(video, params, false) { data, session ->
        data.checkSource(cid, id)
        data.obj("dash").checkSource(cid, id)
        data.authorizedDash(quality, session::mediaUrl).also {
            if (it.videoTracks.isNotEmpty() && it.audio == null) throw AccountFailure("服务未提供可用音轨")
        }
    }
}

internal suspend fun PiliApp.authorizedEpisode(main: Active?, episode: Episode, quality: Int, dash: Boolean, sid: Long = 0,
                                               expected: Identity = accounts.state.value): EpisodeMedia {
    val video = videoAccount(main, expected) ?: return api.guest { episodeMedia(episode, quality, dash, sid) }
    if (!episode.available || episode.id <= 0 || episode.cid <= 0) throw AccountFailure("服务未授权播放指定分集")
    val params = mapOf("ep_id" to episode.id, "cid" to episode.cid, "qn" to quality, "fnval" to if (dash) 4048 else 1,
        "biz_type" to "ogv", "scene" to "normal", "from_client" to "BROWSER", "drm_tech_type" to 0, "app_id" to 100)
    return accounts.videoRequest(video, params, true) { data, session ->
        val info = data.obj("video_info")
        for (node in listOf(data, data.obj("arc"), info, info.obj("dash"))) {
            node.checkSource(episode.cid, episode = episode.id)
        }
        data.parseEpisode(episode, quality, sid, session::mediaUrl)
    }
}

internal suspend fun PiliApp.authorizedCast(main: Active?, target: CastTarget, quality: Int,
                                            expected: Identity = accounts.state.value): CastStream {
    val video = videoAccount(main, expected) ?: return api.guest { castStream(target, quality) }
    return cancellableCalls { started ->
        if (video.session.refresh.isNotEmpty()) accounts.ensureGrant(video, Purpose.VIDEO, started)
        accounts.scopedFor(video, Purpose.VIDEO) { session ->
            val params = mutableMapOf<String, Any>("actionKey" to "appkey", "cid" to target.cid, "fourk" to 1,
                "is_proj" to 1, "mobi_app" to "android", "object_id" to target.objectId, "platform" to "android",
                "playurl_type" to if (target.pgc) 2 else 1, "protocol" to 0, "qn" to quality)
            if (session.canUseApp()) {
                params["access_key"] = session.accessKey
                params["mobile_access_key"] = session.accessKey
            }
            val args = castSignedArgs(params, System.currentTimeMillis() / 1000).toMap()
            val response = observing(started).signedRoot("/x/tv/playurl", session, args)
            response.playbackBlock()?.let { throw AccountFailure(it) }
            response.requireCastAllowed()
            val data = response.obj("data")
            data.checkSource(target.cid)
            if (data.has("object_id") && data.optLong("object_id") != target.objectId)
                throw AccountFailure("服务未返回指定投屏视频")
            data.list("durl").forEach { it.checkSource(target.cid) }
            val cast = parseCastStream(data, false)
            if (!session.mediaUrl(cast.url)) throw AccountFailure("投屏地址不受信任")
            cast
        }
    }
}
