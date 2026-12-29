package com.example.piliplus.nativeapp

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.util.zip.GZIPInputStream

// Unary messages only. Fixed service names and field numbers from grpc/url.dart and
// grpc/bilibili/app/{im,listener}/v1.pb.dart at cc14046. Never use web cookies here.
internal enum class InboxAudioRpc(val path: String) {
    DM_SEGMENT("/bilibili.community.service.dm.v1.DM/DmSegMobile"),
    LIST("/bilibili.app.im.v1.im/KeywordBlockingList"),
    ADD("/bilibili.app.im.v1.im/KeywordBlockingAdd"),
    DELETE("/bilibili.app.im.v1.im/KeywordBlockingDelete"),
    PIN("/bilibili.app.im.v1.im/PinSession"),
    UNPIN("/bilibili.app.im.v1.im/UnpinSession"),
    CLEAR("/bilibili.app.im.v1.im/ClearUnread"),
    DELETE_LIST("/bilibili.app.im.v1.im/DeleteSessionList"),
    GROUP_FEED("/bilibili.im.interface.v1.ImInterface/GroupAssisMsg"),
    GROUP_UNREAD("/bilibili.im.interface.v1.ImInterface/MyGroupUnread"),
    IM_SETTINGS("/bilibili.app.im.v1.im/GetImSettings"),
    IM_SET("/bilibili.app.im.v1.im/SetImSettings"),
    PLAYLIST("/bilibili.app.listener.v1.Listener/Playlist"),
    PLAY_URL("/bilibili.app.listener.v1.Listener/PlayURL"),
    THUMB("/bilibili.app.listener.v1.Listener/ThumbUp"),
    COIN("/bilibili.app.listener.v1.Listener/CoinAdd"),
    TRIPLE("/bilibili.app.listener.v1.Listener/TripleLike");

    fun request(session: Session, bytes: ByteArray): Request {
        if (!session.canUseApp()) throw AccountFailure("需要有效的客户端登录，请重新登录")
        val metadata = ImProto().string(1, session.accessKey).string(2, "android_hd")
            .string(3, "android").number(4, 2001100).string(5, "master").string(7, "android")
        val frame = Buffer().writeByte(0).writeInt(bytes.size).write(bytes).readByteArray()
        return Request.Builder().url("https://app.bilibili.com$path")
            .header("Authorization", "identify_v1 ${session.accessKey}")
            .header("x-bili-metadata-bin", metadata.bytes().toByteString().base64())
            .header("TE", "trailers").header("grpc-accept-encoding", "identity,gzip")
            .header("Cache-Control", "no-store").header("User-Agent", AGENT)
            .post(frame.toRequestBody("application/grpc".toMediaType())).build()
    }
}

private const val MAX_REPLY = 512 * 1024

/** Minimal protobuf codec for the small fixed request and response schemas above. */
internal class ImProto {
    private val out = Buffer()
    private fun varint(value: Long) {
        require(value >= 0)
        var v = value
        while (v >= 128) {
            out.writeByte(v.toInt() or 128)
            v = v ushr 7
        }
        out.writeByte(v.toInt())
    }

    fun number(field: Int, value: Long) = apply {
        varint(field * 8L)
        varint(value)
    }

    fun data(field: Int, value: ByteArray) = apply {
        varint(field * 8L + 2)
        varint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) = data(field, value.toByteArray())
    fun packed(field: Int, value: Long) = data(field, ImProto().apply { varint(value) }.bytes())
    fun bytes() = out.readByteArray()
}

private fun Buffer.readImInt(): Long {
    var value = 0L
    for (shift in 0..63 step 7) {
        val byte = readByte().toInt() and 255
        if (shift == 63 && byte > 1) throw IOException("服务响应格式异常")
        value = value or ((byte and 127).toLong() shl shift)
        if (byte < 128) return value
    }
    throw IOException("服务响应格式异常")
}

internal class ImFields(bytes: ByteArray) {
    private val blobs = mutableMapOf<Int, MutableList<ByteArray>>()
    private val numbers = mutableMapOf<Int, Long>()
    init {
        val source = Buffer().write(bytes)
        var count = 0
        while (!source.exhausted()) {
            require(++count <= 4096)
            val tag = source.readImInt()
            require(tag in 8..0xffffffffL)
            val id = (tag ushr 3).toInt()
            when (tag.toInt() and 7) {
                0 -> numbers[id] = source.readImInt()
                1 -> source.skip(8)
                2 -> {
                    val size = source.readImInt()
                    require(size in 0..source.size)
                    blobs.getOrPut(id) { mutableListOf() }.add(source.readByteArray(size))
                }
                5 -> source.skip(4)
                else -> throw IOException("服务响应格式异常")
            }
        }
    }

    fun all(field: Int) = blobs[field].orEmpty()
    fun string(field: Int) = all(field).lastOrNull()?.decodeToString(throwOnInvalidSequence = true).orEmpty()
    fun number(field: Int) = numbers[field] ?: 0L
}

internal fun Call.imReply(): ImFields = execute().use { response ->
    if (!response.isSuccessful) throw AccountFailure("服务返回 HTTP ${response.code}")
    val bytes = response.body?.byteStream()?.readNBytesCompat(MAX_REPLY + 1)
        ?: throw IOException("服务响应为空")
    if (bytes.size > MAX_REPLY) throw IOException("服务响应过大")
    val trailer = try { response.trailers()["grpc-status"] } catch (_: IllegalStateException) { null }
    val status = (trailer ?: response.header("grpc-status"))?.toIntOrNull()
    when (status) {
        0 -> Unit
        16 -> throw AccountFailure("客户端登录已失效，请重新登录")
        7 -> throw AccountFailure("服务拒绝了此操作，请检查账号权限")
        null -> throw AccountFailure("服务未返回操作状态")
        else -> throw AccountFailure("服务未完成操作（$status）")
    }
    val frame = Buffer().write(bytes)
    val compression = frame.readByte().toInt()
    require(frame.readInt().toLong() == frame.size)
    val proto = when (compression) {
        0 -> frame.readByteArray()
        1 -> GZIPInputStream(frame.inputStream()).use { it.readNBytesCompat(MAX_REPLY + 1) }
        else -> throw IOException("服务响应压缩格式异常")
    }
    require(proto.size <= MAX_REPLY)
    ImFields(proto)
}

// Like loadVideoStart, cancellation owns only the request of the departing page.
// The account guard still runs before dispatch and on return, even for the same UID.
internal suspend fun <T> Accounts.inboxRequest(active: Active, purpose: Purpose? = null, action: AccountApi.(Session) -> T): T =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        val pending = java.util.concurrent.atomic.AtomicReference<Call>()
        continuation.invokeOnCancellation { pending.get()?.cancel() }
        continuation.resumeWith(runCatching {
            scopedFor(active, purpose) { session ->
                observing { call ->
                    pending.set(call)
                    if (!continuation.isActive) call.cancel()
                }.action(session)
            }
        })
    }
