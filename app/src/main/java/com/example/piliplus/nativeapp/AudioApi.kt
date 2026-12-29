package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale

// Module J1 · 音频与音乐 (upstream lib/pages/audio, lib/pages/music, lib/pages/music/video).
//
// Upstream plays audio through the app gRPC service bilibili.app.listener.v1 (PlayURL, Playlist).
// This app has no protobuf runtime, so the audio page uses the public web endpoints for the same
// 音频 (au) items: song/info for the details, web/url for the stream and the uploader's song list
// (MemberHttp.spaceAudio, the MEM_SPACE playlist upstream opens from 用户音频) for the queue.
// Music detail and its videos follow lib/http/music.dart (MusicHttp.bgmDetail, bgmRecommend, wishUpdate).
// Account-specific listener actions are in AudioReactions.kt. Folder changes use the web API.

private const val AUDIO_WEB = "https://www.bilibili.com/audio/music-service-c/web"
private const val AUDIO_UPPER = "/audio/music-service/web/song/upper"
internal const val MUSIC_DETAIL = "/x/copyright-music-publicity/bgm/detail"
private const val MUSIC_RECOMMEND = "/x/copyright-music-publicity/bgm/recommend_list"
private const val MUSIC_WISH = "/x/copyright-music-publicity/bgm/wish/update"

/** Guest paths that need WBI signing; the integrator adds this set to the check in Bili.api(). */
internal val MUSIC_SIGNED_PATHS = setOf(MUSIC_DETAIL)

// ---- 音频 ----

/** One 音频 (au) item. [duration] is in seconds; counts are -1 when the service gave none. */
internal data class AudioSong(
    val id: Long, val uid: Long, val title: String, val cover: String = "", val author: String = "",
    val intro: String = "", val duration: Long = 0, val plays: Long = -1, val comments: Long = -1,
    val published: Long = 0, val bvid: String? = null, val listener: ListenTo? = null,
) {
    val route get() = listener?.route ?: "audio:$id"
    val shareUrl get() = "${REFERER}audio/au$id"
}

internal data class AudioQueuePage(val items: List<AudioSong>, val more: Boolean)

/** Route `audio:<auId>`; null for anything else. */
internal fun audioId(route: String): Long? {
    if (!route.startsWith("audio:")) return null
    val text = route.substringAfter(':')
    if (text.isEmpty() || !text.all(Char::isDigit) || text.length > 18) return null
    return text.toLongOrNull()?.takeIf { it > 0 }
}

private fun JSONObject.count(key: String): Long =
    if (has(key) && !isNull(key)) optLong(key, -1) else -1

/** Upstream dates: song/info gives seconds, the uploader list gives milliseconds. */
private fun audioSeconds(value: Long): Long = if (value > 100_000_000_000L) value / 1000 else value

internal fun JSONObject.audioSong(): AudioSong? {
    val id = optLong("id").takeIf { it > 0 } ?: return null
    val stat = optJSONObject("statistic") ?: JSONObject()
    val published = optLong("passtime").takeIf { it > 0 } ?: optLong("ctime")
    return AudioSong(
        id = id, uid = optLong("uid").coerceAtLeast(0),
        title = str("title").clean().ifBlank { "音频 au$id" },
        cover = str("cover").https(),
        author = str("uname").ifBlank { str("author") }.trim(),
        intro = str("intro").trim(),
        duration = optLong("duration").coerceAtLeast(0),
        plays = stat.count("play"), comments = stat.count("comment"),
        published = audioSeconds(published).coerceAtLeast(0),
        bvid = videoId(str("bvid")),
    )
}

internal fun Bili.audioSong(id: Long): AudioSong {
    require(id > 0) { "无效的音频" }
    val data = api("$AUDIO_WEB/song/info", "sid" to id).optJSONObject("data")
        ?: throw IOException("服务未返回音频信息")
    return data.audioSong()?.takeIf { it.id == id } ?: throw IOException("服务未返回音频信息")
}

/** Audio CDN hosts: the same bilivideo hosts as video, plus the overseas mirror upstream also uses. */
internal fun allowedAudio(url: String): Boolean {
    if (allowedMedia(url)) return true
    val parsed = url.toHttpUrlOrNull() ?: return false
    return parsed.isHttps && parsed.port == 443 && parsed.username.isEmpty() && parsed.password.isEmpty() &&
        parsed.host == "upos-hz-mirrorakam.akamaized.net"
}

/** `data` of web/url: the first allowed CDN address. A preview clip (type -1) is refused. */
internal fun parseAudioStream(data: JSONObject): String {
    data.requirePublic()
    if (data.optInt("type") == -1) throw IOException("服务只提供试听片段，无法公开播放")
    val cdns = data.optJSONArray("cdns")
    val urls = (0 until (cdns?.length() ?: 0)).map { cdns!!.optString(it).https() }
    return urls.firstOrNull { it.isNotEmpty() && allowedAudio(it) }
        ?: throw IOException("服务未提供可用的音频地址")
}

internal fun Bili.audioStream(id: Long): String {
    require(id > 0) { "无效的音频" }
    val data = api("$AUDIO_WEB/url", "sid" to id, "privilege" to 2, "quality" to 2).optJSONObject("data")
        ?: throw IOException("服务未提供可用的音频地址")
    if (data.has("sid") && data.optLong("sid") != id) throw IOException("服务返回的音频编号不符")
    return parseAudioStream(data)
}

internal fun parseAudioQueue(data: JSONObject, page: Int, size: Int): AudioQueuePage {
    val items = data.list("data").mapNotNull { it.audioSong() }.distinctBy { it.id }
    val total = data.optInt("totalSize", -1)
    val more = items.isNotEmpty() && (if (total >= 0) page * size < total else items.size >= size)
    return AudioQueuePage(items, more)
}

/** The uploader's songs, newest first, as upstream's 用户音频 list and its MEM_SPACE playlist. */
internal fun Bili.audioQueue(uid: Long, page: Int): AudioQueuePage {
    require(uid > 0 && page > 0)
    val size = 20
    return parseAudioQueue(api(AUDIO_UPPER, "pn" to page, "ps" to size, "order" to 1, "uid" to uid,
        "web_location" to "333.1387").obj("data"), page, size)
}

/** Upstream PlayRepeat without 自动连播, which only applies to videos. Saved as `audioPlayMode`. */
internal enum class AudioMode(val label: String) {
    PAUSE("播完暂停"), ORDER("顺序播放"), SINGLE("单个循环"), CYCLE("列表循环");

    companion object {
        fun of(ordinal: Int) = entries.getOrElse(ordinal) { ORDER }
    }
}

/**
 * Index to play after [index] in a queue of [size]. A manual 下一首 never wraps (upstream playNext);
 * at the end of a track [mode] decides: null keeps the player where it is.
 */
internal fun audioNext(index: Int, size: Int, mode: AudioMode, manual: Boolean): Int? {
    if (size <= 0 || index !in 0 until size) return null
    val next = (index + 1).takeIf { it < size }
    if (manual) return next
    return when (mode) {
        AudioMode.PAUSE -> null
        AudioMode.ORDER -> next
        AudioMode.SINGLE -> index
        AudioMode.CYCLE -> next ?: if (size > 1) 0 else index
    }
}

/**
 * Upstream's list orders (listener ListOrder: 无序/正序/倒序/随机). Upstream asks the gRPC playlist for the
 * order; the web queue here is reordered on the device, songs already loaded included.
 */
internal enum class AudioOrder(val label: String) {
    NONE("无序"), NORMAL("正序"), REVERSE("倒序"), RANDOM("随机");
}

/** [songs] in [order]; [seed] fixes the 随机 order so pages loaded later keep the earlier songs in place. */
internal fun arrangeAudio(songs: List<AudioSong>, order: AudioOrder, seed: Long): List<AudioSong> = when (order) {
    AudioOrder.NONE, AudioOrder.NORMAL -> songs.toList()
    AudioOrder.REVERSE -> songs.reversed()
    AudioOrder.RANDOM -> songs.sortedBy { kotlin.random.Random(seed xor it.id).nextLong() }
}

// ---- 定时关闭 (upstream services/shutdown_timer_service.dart) ----

internal enum class SleepAction(val label: String) { PAUSE("暂停音频"), EXIT("退出APP") }

/** Upstream's choices: off, 15, 30, 45 and 60 minutes, plus the current custom time. */
internal fun sleepChoices(current: Int): List<Int> = (setOf(0, 15, 30, 45, 60) + current.coerceAtLeast(0)).sorted()

/** 禁用 / N分钟 / N小时 / N小时M分钟, as upstream words them. */
internal fun sleepLabel(minutes: Int): String {
    if (minutes <= 0) return "禁用"
    if (minutes == 60) return "60分钟"
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours > 0 && rest > 0 -> "${hours}小时${rest}分钟"
        hours > 0 -> "${hours}小时"
        else -> "${rest}分钟"
    }
}

// ---- 收藏 (upstream CommonIntroController with getFavRidType (au id, 12)) ----

/** The account's folders, each marked when it holds au [sid]. Reads only. */
internal fun AccountApi.audioFolders(session: Session, sid: Long): List<Folder> {
    require(sid > 0)
    return signed("/x/v3/fav/folder/created/list-all", session, mapOf("up_mid" to session.mid, "type" to 12, "rid" to sid))
        .list("list").mapNotNull {
            val id = it.optLong("id").takeIf { folder -> folder > 0 } ?: return@mapNotNull null
            Folder(id, it.str("title"), it.optInt("media_count"), it.optInt("fav_state") == 1)
        }
}

/** Adds au [sid] to [add] folders and removes it from [remove], as upstream FavHttp.favVideo with resource type 12. */
internal fun AccountApi.changeAudioFolders(session: Session, sid: Long, add: Set<Long>, remove: Set<Long>) {
    require(sid > 0 && add.intersect(remove).isEmpty() && (add + remove).isNotEmpty())
    signed("/x/v3/fav/resource/batch-deal", session, form = mapOf("resources" to "$sid:12",
        "add_media_ids" to add.joinToString(","), "del_media_ids" to remove.joinToString(",")))
}

/** `m:ss` or `h:mm:ss`. */
internal fun audioClock(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = s / 60 % 60
    val r = s % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, r)
    else String.format(Locale.ROOT, "%d:%02d", m, r)
}

internal fun audioCount(value: Long): String = when {
    value >= 100_000_000 -> String.format(Locale.ROOT, "%.1f亿", value / 100_000_000.0)
    value >= 10_000 -> String.format(Locale.ROOT, "%.1f万", value / 10_000.0)
    else -> value.toString()
}

// ---- 音乐 ----

internal data class MusicArtist(val name: String, val identity: String, val mid: Long)
internal data class MusicHeat(val date: Long, val heat: Long)

internal data class MusicDetail(
    val id: String, val title: String, val cover: String, val originArtist: String, val album: String,
    val source: String, val publish: String, val rank: String, val mvBvid: String?,
    val artists: List<MusicArtist>, val heat: Long?, val plays: Long?, val relations: Long?,
    val trend: List<MusicHeat>, val wishCount: Int, val wished: Boolean,
    val commentOid: Long, val commentType: Int, val noComment: Boolean, val noShare: Boolean,
) {
    val shareUrl get() = "https://music.bilibili.com/h5/music-detail?music_id=$id"
}

private val musicIdPattern = Regex("[A-Za-z0-9_]{1,64}")

/** Route `music:<musicId>`; null for anything else. */
internal fun musicId(route: String): String? =
    route.takeIf { it.startsWith("music:") }?.substringAfter(':')?.takeIf(musicIdPattern::matches)

private fun JSONObject.number(key: String): Long? = if (has(key) && !isNull(key)) optLong(key) else null

internal fun parseMusicDetail(id: String, data: JSONObject): MusicDetail {
    val title = data.str("music_title").trim()
    if (title.isEmpty()) throw IOException("服务未返回音乐信息")
    val artists = data.list("artists_list").mapNotNull {
        val name = it.str("name").trim()
        if (name.isEmpty()) null else MusicArtist(name, it.str("identity").trim(), it.optLong("mid").coerceAtLeast(0))
    }
    val heat = data.optJSONObject("hot_song_heat")
    // Upstream reverses song_heat so the chart reads oldest to newest.
    val trend = heat?.list("song_heat").orEmpty().mapNotNull {
        val date = it.optLong("date")
        if (date > 0 && it.has("heat")) MusicHeat(date, it.optLong("heat")) else null
    }.reversed()
    val comment = data.optJSONObject("music_comment") ?: JSONObject()
    val flow = data.optJSONObject("flow_attr") ?: JSONObject()
    val cid = data.optLong("mv_cid")
    return MusicDetail(
        id = id, title = title, cover = data.str("mv_cover").https(),
        originArtist = data.str("origin_artist").ifBlank { data.str("origin_artist_list") }.trim(),
        album = data.str("album").trim(), source = data.str("music_source").trim(),
        publish = data.str("music_publish").trim(), rank = data.str("music_rank").trim(),
        mvBvid = if (cid > 0) videoId(data.str("mv_bvid")) else null,
        artists = artists, heat = heat?.number("last_heat"), plays = data.number("listen_pv"),
        relations = data.number("music_relation"), trend = trend,
        wishCount = data.optInt("wish_count").coerceAtLeast(0), wished = data.optBoolean("wish_listen"),
        commentOid = comment.optLong("oid").coerceAtLeast(0),
        commentType = comment.optInt("page_type").takeIf { it > 0 } ?: 47,
        noComment = flow.optBoolean("no_comment"), noShare = flow.optBoolean("no_share"),
    )
}

/** Guest read; the path is WBI-signed once [MUSIC_SIGNED_PATHS] is registered in Bili.api(). */
internal fun Bili.musicDetail(id: String): MusicDetail {
    require(musicIdPattern.matches(id)) { "无效的音乐" }
    val data = api(MUSIC_DETAIL, "music_id" to id, "relation_from" to "bgm_page").optJSONObject("data")
        ?: throw IOException("服务未返回音乐信息")
    return parseMusicDetail(id, data)
}

/** Signed-in read, so 点赞 shows the account's own state. Signed with the profile's WBI key when it has one. */
internal fun AccountApi.musicDetail(session: Session, id: String, webKey: String = ""): MusicDetail {
    require(musicIdPattern.matches(id)) { "无效的音乐" }
    val params = mapOf<String, Any>("music_id" to id, "relation_from" to "bgm_page")
    val data = if (webKey.length >= 59) {
        val query = signedQuery(params, webKey, System.currentTimeMillis() / 1000).split('&').associate {
            val pair = it.split('=', limit = 2)
            URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
        }
        signed(MUSIC_DETAIL, session, query)
    } else signed(MUSIC_DETAIL, session, params)
    return parseMusicDetail(id, data)
}

/** 点赞 (wish) or cancel it. [wished] is the current state: upstream sends state 2 to cancel, 1 to like. */
internal fun AccountApi.musicWish(session: Session, id: String, wished: Boolean) {
    require(musicIdPattern.matches(id)) { "无效的音乐" }
    signed(MUSIC_WISH, session, form = mapOf("music_id" to id, "state" to if (wished) 2 else 1))
}

/** One video that uses the music (upstream MusicVideoCardH), as a video [Entry]. */
internal fun JSONObject.musicVideo(): Entry? {
    val bvid = videoId(str("bvid")) ?: return null
    val play = optLong("play", -1)
    return Entry(bvid, str("title").clean().ifBlank { bvid }, str("cover").https(), str("up_nick_name").trim(),
        optLong("mid").takeIf { it > 0 }?.toString().orEmpty(),
        if (play >= 0) "${audioCount(play)} 播放" else "")
}

internal fun parseMusicVideos(data: JSONObject): List<Entry> =
    data.list("list").mapNotNull { it.musicVideo() }.distinctBy { it.id }

/** The whole list in one response, as upstream (checkIsEnd always ends). */
internal fun Bili.musicVideos(id: String): List<Entry> {
    require(musicIdPattern.matches(id)) { "无效的音乐" }
    return parseMusicVideos(api(MUSIC_RECOMMEND, "music_id" to id).obj("data"))
}
