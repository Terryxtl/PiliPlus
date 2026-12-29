package com.example.piliplus.nativeapp

import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.brotli.dec.BrotliInputStream
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.InflaterInputStream

internal const val LIVE_DANMU_INFO = "$LIVE_CHAT_HOST/xlive/web-room/v1/index/getDanmuInfo"
private const val LIVE_SC = "$LIVE_CHAT_HOST/av/v1/SuperChat/getMessageList"

internal class LiveTicket(val token: String, val servers: List<String>, val uid: Long,
                          val valid: () -> Boolean = { true })

internal fun liveTicket(data: JSONObject, uid: Long): LiveTicket {
    data.checkAccess()
    val token = data.str("token")
    val servers = data.list("host_list").mapNotNull {
        val host = it.str("host").lowercase()
        if (it.optInt("wss_port") != 443 || !host.matches(Regex("([a-z0-9-]+\\.)+bilibili\\.com"))) null
        else "wss://$host/sub"
    }.distinct()
    require(token.isNotBlank() && token.length <= 8192 && servers.isNotEmpty())
    return LiveTicket(token, servers, uid)
}

internal suspend fun PiliApp.roomTicket(id: Long, owner: Active?): LiveTicket {
    val params = mapOf("id" to id, "web_location" to "444.8")
    if (owner == null) return api.guest {
        liveTicket(api(LIVE_DANMU_INFO, *params.toList().toTypedArray()).getJSONObject("data"), 0)
    }
    val key = owner.profile.webKey
    val path = LIVE_DANMU_INFO.removePrefix(LIVE_CHAT_HOST) + "?" +
        signedQuery(params, key, System.currentTimeMillis() / 1000)
    return cancellableCalls { started ->
        accounts.scopedFor(owner, Purpose.HISTORY) { session ->
            val ticket = liveTicket(observing(started).signed(path, session, host = LIVE_CHAT_HOST), session.mid)
            LiveTicket(ticket.token, ticket.servers, ticket.uid) {
                accounts.state.value.forUse(Purpose.HISTORY) === owner &&
                    owner.session === session && !prefs.getBoolean("private", false)
            }
        }
    }
}

internal fun livePacket(operation: Int, body: ByteArray = byteArrayOf(), seq: Int = 1): ByteString =
    ByteBuffer.allocate(16 + body.size).apply {
        putInt(capacity()); putShort(16); putShort(1); putInt(operation); putInt(seq); put(body)
    }.array().toByteString()

internal fun LiveTicket.auth(id: Long): ByteString = livePacket(7, JSONObject()
    .put("roomid", id).put("uid", uid).put("protover", 3).put("platform", "web")
    .put("type", 2).put("key", token).toString().toByteArray())

internal sealed interface LiveEvent {
    class Auth(val accepted: Boolean) : LiveEvent
    data object Heartbeat : LiveEvent
    class Message(val chat: LiveMessage) : LiveEvent
    class Super(val item: LiveSuper) : LiveEvent
    class Medal(val badge: RoomBadge) : LiveEvent
    class Remove(val ids: Set<Long>) : LiveEvent
    class Watched(val text: String) : LiveEvent
    class Online(val count: Long) : LiveEvent
    class Title(val text: String) : LiveEvent
    data object Ended : LiveEvent
}

internal class LiveSuper(val id: Long, val uid: Long, val author: String, val message: String,
                         val price: Int, val end: Long, val token: String, val ts: Long, val badge: RoomBadge? = null)

private fun JSONObject.superChat(): LiveSuper? {
    val id = str("id").toLongOrNull() ?: return null
    val uid = optLong("uid")
    val message = str("message")
    val end = optLong("end_time")
    val price = optInt("price")
    if (uid <= 0 || id <= 0 || message.isBlank() || end <= 0 || price <= 0) return null
    return LiveSuper(id, uid, obj("user_info").str("uname").take(80), message.take(500),
        price, end, str("token").take(2048), optLong("ts"), obj("uinfo").obj("medal").badge(true) ?: obj("medal_info").badge(true))
}

internal fun Bili.currentSuperChats(id: Long) = api(LIVE_SC, "room_id" to id)
    .getJSONObject("data").list("list").take(100).mapNotNull { it.superChat() }

private fun command(root: JSONObject, room: Long): LiveEvent? {
    val data = root.obj("data")
    if (listOf(root, data).any { source ->
        listOf("roomid", "room_id").any { source.optLong(it).let { id -> id > 0 && id != room } }
    }) return null
    return when (root.str("cmd").substringBefore(':')) {
        "DANMU_MSG" -> {
            val info = root.optJSONArray("info") ?: return null
            val first = info.optJSONArray(0) ?: return null
            val modern = first.optJSONObject(15)
            val user = modern?.obj("user")
            val legacy = info.optJSONArray(2)
            val uid = user?.optLong("uid")?.takeIf { it > 0 } ?: legacy?.optLong(0) ?: 0
            val name = user?.obj("base")?.str("name").orEmpty().ifBlank { legacy?.optString(1).orEmpty() }
            val extra = runCatching { JSONObject(modern?.str("extra").orEmpty()) }.getOrNull()
            val text = (info.opt(1) as? String)?.takeIf { it.isNotBlank() } ?: return null
            val check = info.optJSONObject(9)
            LiveEvent.Message(LiveMessage(name.take(80), text.take(500), uid, extra?.str("id_str").orEmpty().take(80),
                extra?.optInt("color", 0xffffff) ?: first.optInt(3, 0xffffff),
                extra?.optInt("mode", 1) ?: first.optInt(1, 1), extra?.str("reply_uname").orEmpty().take(80),
                extra?.optInt("dm_type") ?: 0, check?.optLong("ts") ?: 0, check?.str("ct").orEmpty().take(1024),
                user?.obj("medal")?.badge(true), extra?.obj("emots")?.liveIcons().orEmpty(),
                first.optJSONObject(13)?.liveImage(), extra?.optLong("reply_mid") ?: 0))
        }
        "MESSAGEBOX_USER_MEDAL_CHANGE" -> data.obj("uinfo_medal").badge()?.let(LiveEvent::Medal)
        "SUPER_CHAT_MESSAGE" -> data.superChat()?.let(LiveEvent::Super)
        "SUPER_CHAT_MESSAGE_DELETE" -> data.optJSONArray("ids")?.let { ids ->
            LiveEvent.Remove((0 until minOf(500, ids.length())).mapTo(mutableSetOf()) { ids.optLong(it) })
        }
        "WATCHED_CHANGE" -> data.str("text_large").takeIf { it.isNotBlank() }?.let { LiveEvent.Watched(it.take(80)) }
        "ONLINE_RANK_COUNT" -> data.optLong("count", -1).takeIf { it >= 0 }?.let(LiveEvent::Online)
        "ROOM_CHANGE" -> data.str("title").takeIf { it.isNotBlank() }?.let { LiveEvent.Title(it.take(150)) }
        "PREPARING", "ROOM_LOCK" -> LiveEvent.Ended
        else -> null
    }
}

// One WebSocket message can contain multiple packets, including compressed batches.
internal const val MAX_LIVE_FRAME = 2 * 1024 * 1024
internal fun decodeLive(bytes: ByteArray, room: Long): List<LiveEvent> {
    require(bytes.size in 16..MAX_LIVE_FRAME)
    val events = mutableListOf<LiveEvent>()
    var budget = MAX_LIVE_FRAME * 2
    var packets = 0
    fun unpack(buffer: ByteBuffer, depth: Int) {
        while (buffer.hasRemaining()) {
            require(++packets <= 2048 && buffer.remaining() >= 16)
            val start = buffer.position()
            val size = buffer.int
            val header = buffer.short.toInt() and 65535
            val version = buffer.short.toInt()
            val operation = buffer.int
            buffer.int
            require(header in 16..size && size <= buffer.limit() - start)
            buffer.position(start + header)
            val body = ByteArray(size - header)
            buffer.get(body)
            when {
                operation == 3 -> events.add(LiveEvent.Heartbeat)
                operation == 8 -> events.add(LiveEvent.Auth(
                    runCatching { JSONObject(String(body)).getInt("code") == 0 }.getOrDefault(false)))
                operation != 5 -> continue
                version == 2 || version == 3 -> {
                    require(depth == 0)
                    val stream = if (version == 2) InflaterInputStream(body.inputStream()) else BrotliInputStream(body.inputStream())
                    val out = ByteArrayOutputStream()
                    stream.use {
                        val chunk = ByteArray(8192)
                        while (true) {
                            val n = it.read(chunk)
                            if (n < 0) break
                            budget -= n
                            require(budget >= 0)
                            out.write(chunk, 0, n)
                        }
                    }
                    unpack(ByteBuffer.wrap(out.toByteArray()), depth + 1)
                }
                version in 0..1 && body.size <= 256 * 1024 ->
                    runCatching { command(JSONObject(String(body)), room) }.getOrNull()?.let(events::add)
            }
        }
    }
    unpack(ByteBuffer.wrap(bytes), 0)
    return events
}
