package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException

private const val LIVE = "https://api.live.bilibili.com"
private const val ROOM = "$LIVE/xlive/web-room"

internal data class Area(val id: Long, val name: String, val children: List<Area> = emptyList())
internal data class Room(val id: Long, val title: String, val anchor: String, val uid: Long,
                         val area: String, val watched: String, val description: String, val status: Int?)
internal class LiveMessage(val author: String, val text: String, val uid: Long = 0, val id: String = "",
                           val color: Int = 0xffffff, val mode: Int = 1, val reply: String = "",
                           val dmType: Int = 0, val ts: Long = 0, val sign: String = "",
                           val badge: RoomBadge? = null, val icons: Map<String, String> = emptyMap(),
                           val sticker: String? = null, val replyUid: Long = 0)

internal fun JSONObject.liveEntry(): Entry? {
    val id = optLong("roomid", optLong("room_id"))
    if (id <= 0) return null
    val image = str("cover").ifBlank { str("user_cover") }.ifBlank { str("keyframe") }
    val badge = when (optInt("live_status", -1)) {
        0 -> "未开播"
        2 -> "轮播"
        else -> obj("watched_show").str("text_large").ifBlank { str("area_name") }
    }
    return Entry("live:$id", str("title").clean().ifBlank { "直播间 $id" }, image.https(),
        str("uname").clean(), info = badge)
}

internal fun Bili.areas(): List<Area> {
    fun area(item: JSONObject): Area? {
        val id = item.optLong("id")
        val name = item.str("name")
        return if (id > 0 && name.isNotBlank()) Area(id, name) else null
    }
    return api("$LIVE/room/v1/Area/getList", "need_entrance" to 1).list("data").mapNotNull {
        area(it)?.copy(children = it.list("list").mapNotNull(::area).distinctBy(Area::id))
    }.distinctBy(Area::id)
}

internal fun Bili.areaRooms(parent: Long, child: Long, page: Int): List<Entry> =
    api("$LIVE/xlive/web-interface/v1/second/getList", "parent_area_id" to parent,
        "area_id" to child, "page" to page, "page_size" to 30, "sort_type" to "online",
        "platform" to "web").obj("data").list("list").mapNotNull { it.liveEntry() }

internal fun JSONObject.checkAccess() {
    requirePublic()
    if (listOf("is_locked", "is_hidden", "encrypted", "is_encrypted", "area_limit", "ban_area_show",
            "is_pay_room", "is_paid", "is_vip", "vip_only", "need_pay", "is_payed",
            "is_area_limit", "is_login_required", "is_vip_only", "is_preview_only", "drm_type")
            .any { optBoolean(it) || optInt(it) > 0 })
        throw IOException("服务限制了此内容，无法公开播放")
}

internal fun Bili.room(id: Long): Room {
    val data = api("$ROOM/v1/index/getH5InfoByRoom", "room_id" to id).getJSONObject("data")
    data.checkAccess()
    val info = data.getJSONObject("room_info")
    info.checkAccess()
    val roomId = info.optLong("room_id", id)
    require(roomId > 0)
    return Room(roomId, info.str("title").ifBlank { "直播间 $roomId" },
        data.obj("anchor_info").obj("base_info").str("uname"), info.optLong("uid"),
        info.str("area_name"), data.obj("watched_show").str("text_large"),
        info.str("description").clean(), info.optInt("live_status", -1).takeIf { it >= 0 })
}

internal fun Bili.recentMessages(id: Long) =
    api("$ROOM/v1/dM/gethistory", "roomid" to id).getJSONObject("data").list("room").takeLast(50).mapNotNull { it.historyMessage() }

internal fun Bili.livePlay(id: Long, qn: Int): LivePlay {
    val data = api("$ROOM/v2/index/getRoomPlayInfo", "room_id" to id, "protocol" to "0,1",
        "format" to "0,1,2", "codec" to "0,1,2", "qn" to qn, "platform" to "web",
        "ptype" to 8, "dolby" to 5, "panorama" to 1, "web_location" to "444.8").getJSONObject("data")
    require(data.getLong("room_id") == id || data.optLong("short_id") == id)
    return data.parsePlay(liveDecoders)
}

internal fun allowedMedia(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    return parsed.isHttps && parsed.port == 443 && parsed.username.isEmpty() && parsed.password.isEmpty() &&
        listOf(".bilivideo.com", ".bilivideo.cn", ".bilivideo.net").any { parsed.host.endsWith(it) }
}

internal fun JSONObject.parsePlay(decoders: Set<String> = liveDecoders): LivePlay {
    checkAccess()
    val status = getInt("live_status")
    if (status != 1) return LivePlay(status)
    val info = obj("playurl_info")
    info.checkAccess()
    val play = info.obj("playurl")
    play.checkAccess()
    val labels = play.list("g_qn_desc").associateBy { it.optInt("qn") }
    val lines = mutableListOf<LiveLine>()
    for (stream in play.list("stream")) {
        stream.checkAccess()
        for (format in stream.list("format")) {
            val name = format.str("format_name")
            if (name !in listOf("ts", "fmp4", "flv")) continue
            format.checkAccess()
            for (codec in format.list("codec")) {
                val family = codec.str("codec_name").lowercase()
                val protocol = stream.str("protocol_name")
                if (protocol.isNotBlank() && protocol != (if (name == "flv") "http_stream" else "http_hls")) continue
                if (family !in decoders || "$name/$family" !in LivePrefs.stream.choices) continue
                codec.checkAccess()
                val current = codec.optInt("current_qn")
                if (current <= 0) continue
                val options = linkedMapOf<Int, String>()
                val base = codec.str("base_url")
                if (!base.startsWith("/") || base.startsWith("//")) continue
                val candidates = codec.list("url_info").mapNotNull {
                    it.checkAccess()
                    val host = it.str("host").trimEnd('/')
                    val origin = host.toHttpUrlOrNull() ?: return@mapNotNull null
                    if (origin.encodedPath != "/" || origin.query != null || origin.fragment != null) return@mapNotNull null
                    val url = host + base + it.str("extra")
                    if (allowedMedia(url) && url.toHttpUrlOrNull()?.host == origin.host)
                        LiveLine(url, name, family, current, options) else null
                }
                if (candidates.isEmpty()) continue
                labels[current]?.checkAccess()
                lines.addAll(candidates)
                val accepted = codec.optJSONArray("accept_qn")
                for (i in -1 until (accepted?.length() ?: 0)) {
                    val qn = if (i == -1) current else accepted!!.optInt(i)
                    val label = labels[qn]
                    if (qn > 0 && runCatching { label?.checkAccess() }.isSuccess)
                        options[qn] = label?.str("desc").orEmpty().ifBlank { "画质 $qn" }
                }
            }
        }
    }
    if (lines.isEmpty()) throw IOException("服务未提供可用的公开直播线路")
    return LivePlay(status, lines.distinctBy { it.url }, optBoolean("is_portrait") || optInt("is_portrait") == 1,
        optLong("live_time").coerceAtLeast(0))
}
