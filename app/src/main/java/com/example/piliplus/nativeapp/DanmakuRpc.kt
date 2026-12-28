package com.example.piliplus.nativeapp

import okhttp3.Call
import okio.Buffer
import java.io.IOException
import java.util.zip.GZIPInputStream

// Same unary framing as inbox, but the response is a whole six-minute segment.
// Reject a missing status, non-unary framing and expansion beyond the segment parser's cap.
internal const val DM_MAX_BYTES = 8 * 1024 * 1024

internal fun Call.dmSegmentReply(): ByteArray = execute().use { response ->
    if (!response.isSuccessful) throw AccountFailure("弹幕服务返回 HTTP ${response.code}")
    val bytes = response.body?.byteStream()?.readNBytesCompat(DM_MAX_BYTES + 6)
        ?: throw IOException("服务响应为空")
    require(bytes.size <= DM_MAX_BYTES + 5)
    val trailer = try { response.trailers()["grpc-status"] } catch (_: IllegalStateException) { null }
    when (trailer ?: response.header("grpc-status")) {
        "0" -> Unit
        "16" -> throw AccountFailure("客户端登录已失效，请重新登录")
        "7" -> throw AccountFailure("服务拒绝访问弹幕")
        else -> throw AccountFailure("弹幕服务未返回成功状态")
    }
    val frame = Buffer().write(bytes)
    val flag = frame.readByte().toInt()
    require(frame.readInt().toLong() == frame.size)
    when (flag) {
        0 -> frame.readByteArray()
        1 -> {
            require(response.header("grpc-encoding") == "gzip")
            GZIPInputStream(frame.inputStream()).use { it.readNBytesCompat(DM_MAX_BYTES + 1) }
                .also { require(it.size <= DM_MAX_BYTES) }
        }
        else -> throw IOException("服务响应压缩格式异常")
    }
}
