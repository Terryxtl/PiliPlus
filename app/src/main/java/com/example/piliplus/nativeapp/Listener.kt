package com.example.piliplus.nativeapp

import java.io.IOException

// Only the three sources used by the audio, space and normal UGC entries.
// The stable route excludes transitory playback position, account data and signed URLs.
internal data class ListenTo(val source: Long, val list: Long, val oid: Long, val part: Long) {
    val video get() = source == 5L
    val type get() = if (video) 1L else 3L
    val route get() = "audio:listener:$source:$list:$oid:$part"
    fun item() = ImProto().number(1, type).number(3, oid).packed(4, part).bytes()

    companion object {
        fun parse(route: String): ListenTo? {
            val match = Regex("audio:listener:([135]):([1-9][0-9]{0,17}):([1-9][0-9]{0,17}):([1-9][0-9]{0,17})")
                .matchEntire(route.substringBefore('?')) ?: return null
            val (source, list, oid, part) = match.groupValues.drop(1).map { it.toLong() }
            return ListenTo(source, list, oid, part).takeIf {
                (it.video || oid == part) && (source != 3L || list == oid) && (!it.video || dynamicAvToBv(oid) != null)
            }
        }
    }
}

internal data class ListenerRequest(val cursor: String?, val before: Boolean, val order: AudioOrder)
internal data class ListenPage(val tracks: List<AudioSong>, val previous: String?, val next: String?)
private fun listenerArgs() = ImProto().number(1, 80).number(3, 4048).number(4, 2).number(5, 1).bytes()

internal fun ListenTo.playlistRequest(order: AudioOrder, cursor: String?): ByteArray {
    val pagination = ImProto().number(1, 20)
    val request = ImProto().number(2, list)
    if (cursor == null) request.number(1, source).data(3, item())
    else pagination.string(2, cursor)
    return request.data(5, listenerArgs()).data(7, ImProto().number(1, order.ordinal.toLong()).bytes())
        .data(8, pagination.bytes()).bytes()
}

internal fun ListenTo.parsePage(reply: ImFields, initial: Boolean): ListenPage {
    val tracks = mutableListOf<AudioSong>()
    for (raw in reply.all(4)) {
        val detail = ImFields(raw)
        val item = detail.child(1) ?: continue
        val id = item.number(3)
        val arc = detail.child(2) ?: continue
        val author = detail.child(4)
        val uid = author?.number(1) ?: 0L
        if (item.number(1) != type || id <= 0 || arc.number(1) != id ||
            (source == 1L && uid != list) || (video && dynamicAvToBv(id) == null)) continue
        val title = arc.string(2).ifBlank { if (video) "av$id" else "au$id" }
        val stat = detail.child(5)
        val base = AudioSong(id, uid, title, arc.string(3).whisperCdn().orEmpty(), author?.string(2).orEmpty(),
            arc.string(4), arc.number(5), stat?.number(6) ?: -1L, stat?.number(4) ?: -1L, arc.number(8),
            if (video) dynamicAvToBv(id) else null)
        // A server denial is never converted to a web playback request.
        if (detail.number(8) != 1L) {
            if (initial && id == oid) throw AccountFailure("服务未允许播放此条目")
            continue
        }
        if (!video && detail.all(3).isEmpty()) tracks += base.copy(listener = copy(oid = id, part = id))
        for (bytes in detail.all(3)) {
            val segment = ImFields(bytes)
            val cid = segment.number(2)
            if (segment.number(1) != id || cid <= 0 || (!video && cid != id)) continue
            val label = segment.string(3)
            val name = if (detail.all(3).size > 1) "$title · P${segment.number(5)} $label" else title
            tracks += base.copy(title = name.trim(), duration = segment.number(4).takeIf { it > 0 } ?: base.duration,
                listener = copy(oid = id, part = cid))
        }
    }
    if (initial && tracks.none { it.listener == this }) throw AccountFailure("列表未返回所选分段")
    val pages = reply.child(7)
    fun token(key: Int, end: Int) = pages?.string(key)?.takeIf { reply.number(end) == 0L && it.length in 1..4096 }
    return ListenPage(tracks.distinctBy { it.route }, token(2, 2), token(1, 3))
}

internal fun AccountApi.listenerPage(session: Session, start: ListenTo, order: AudioOrder, cursor: String?) =
    start.parsePage(inboxAudio(session, InboxAudioRpc.PLAYLIST, start.playlistRequest(order, cursor)), cursor == null)

private fun ImFields.audioAddress(main: Int, backups: Int): String? =
    (sequenceOf(string(main)) + all(backups).asSequence().map { it.decodeToString() })
        .map(String::https).firstOrNull(::allowedMedia)

internal fun ListenTo.parseStream(reply: ImFields, preferred: Int): Stream {
    val item = reply.child(1)
    if (item == null || item.number(1) != type || item.number(3) != oid || reply.number(2) != 1L)
        throw AccountFailure("服务未允许播放所选音频")
    val info = reply.all(4).map(::ImFields).singleOrNull { it.number(1) == part }?.child(2)
        ?: throw IOException("服务未返回指定分段")
    if (info.number(11) != 0L) throw AccountFailure("此分段不可播放")
    val dash = info.child(5)
    if (dash != null) {
        val audio = dash.all(3).map(::ImFields).filter {
            it.number(1) in listOf(30216L, 30232L, 30280L) &&
                it.string(6).let { codec -> codec.isEmpty() || codec.startsWith("mp4a") } &&
                it.string(5).let { mime -> mime.isEmpty() || mime.startsWith("audio/") }
        }.sortedByDescending { it.number(4) }.sortedByDescending { it.number(1) == preferred.toLong() }
        val url = audio.firstNotNullOfOrNull { it.audioAddress(2, 3) } ?: throw IOException("无可用的普通音轨")
        return Stream(listOf(url), null, 0, emptyList())
    }
    val parts = info.child(4)?.all(1).orEmpty().map(::ImFields).sortedBy { it.number(1) }
    if (parts.isEmpty() || parts.size > 256) throw IOException("无可用音频")
    val urls = parts.mapIndexed { index, p ->
        if (parts.size > 1 && (p.number(1) != index + 1L || p.number(2) !in 1..86_400_000L))
            throw IOException("音频分段不完整")
        p.audioAddress(6, 7) ?: throw IOException("无可用的分段地址")
    }
    return Stream(urls, null, 0, emptyList(), lengths = parts.map { it.number(2) })
}

internal fun AccountApi.listenerStream(session: Session, target: ListenTo, preferred: Int): Stream {
    val request = ImProto().data(1, target.item()).data(2, listenerArgs())
    val stream = target.parseStream(inboxAudio(session, InboxAudioRpc.PLAY_URL, request.bytes()), preferred)
    if (!stream.urls.all(session::mediaUrl)) throw AccountFailure("音频地址不受信任")
    return stream
}
