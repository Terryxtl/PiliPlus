package com.example.piliplus.nativeapp

import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.GzipSource
import okio.buffer

// lib/grpc/reply.dart and bilibili/main/community/reply/v1.pb.dart.
// Unary TranslateReply only. Send public comment IDs, no comment text, cookies or account credentials.
private const val TRANSLATE = "https://app.bilibili.com/bilibili.main.community.reply.v1.Reply/TranslateReply"
private const val MESSAGE_LIMIT = 1024L * 1024

private fun Buffer.putNumber(number: Long) {
    var n = number
    while (n >= 128) {
        writeByte((n.toInt() and 127) or 128)
        n = n ushr 7
    }
    writeByte(n.toInt())
}

private fun Buffer.number(): Long {
    var n = 0L
    for (shift in 0..63 step 7) {
        val b = readByte().toInt() and 255
        if (shift == 63 && b > 1) break
        n = n or ((b and 127).toLong() shl shift)
        if (b < 128) return n
    }
    throw AccountFailure("翻译数据格式异常")
}

// Skip unneeded protobuf fields without recursively parsing untrusted payloads.
private inline fun Buffer.fields(numberField: (Int, Long) -> Unit = { _, _ -> }, bytes: (Int, Buffer) -> Unit) {
    while (!exhausted()) {
        val key = number().toInt()
        val field = key ushr 3
        when (key and 7) {
            0 -> numberField(field, number())
            1 -> skip(8)
            2 -> {
                val length = number()
                if (length !in 0L..size) throw AccountFailure("翻译数据不完整")
                bytes(field, Buffer().also { it.write(this, length) })
            }
            5 -> skip(4)
            else -> throw AccountFailure("翻译数据格式异常")
        }
    }
}

internal fun translatedReply(frame: Buffer, rpid: Long): String {
    if (frame.size < 5) throw AccountFailure("没有可用的翻译")
    val flag = frame.readByte().toInt()
    val length = frame.readInt().toLong()
    if (flag !in 0..1 || length !in 1..MESSAGE_LIMIT || length != frame.size) throw AccountFailure("翻译数据不完整")
    val payload = if (flag == 0) frame else GzipSource(frame).buffer().use {
        if (it.request(MESSAGE_LIMIT + 1)) throw AccountFailure("翻译数据过大")
        Buffer().write(it.readByteArray())
    }
    // TranslateReplyResp.translated_replies[requested id].translated_content.message
    payload.fields { field, entry ->
        if (field == 1) {
            var id = 0L
            var message = ""
            entry.fields({ tag, n -> if (tag == 1) id = n }) { tag, reply ->
                if (tag == 2) reply.fields { n, content ->
                    if (n == 17) content.fields { key, text -> if (key == 1) message = text.readUtf8() }
                }
            }
            if (id == rpid && message.isNotBlank()) return message
        }
    }
    throw AccountFailure("没有可用的翻译")
}

internal fun translateReply(client: OkHttpClient, oid: Long, type: Int, rpid: Long,
                            started: (okhttp3.Call) -> Unit = {}): String {
    require(type > 0 && oid > 0 && rpid > 0)
    val proto = Buffer().apply {
        writeByte(8).putNumber(type.toLong())
        writeByte(16).putNumber(oid)
        writeByte(24).putNumber(rpid)
    }
    val frame = Buffer().writeByte(0).writeInt(proto.size.toInt()).apply { writeAll(proto) }
    val request = Request.Builder().url(TRANSLATE).header("te", "trailers")
        .header("grpc-accept-encoding", "gzip").header("Cache-Control", "no-store")
        .post(frame.readByteArray().toRequestBody("application/grpc".toMediaType())).build()
    client.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build().newCall(request).also(started).execute().use { response ->
            if (!response.isSuccessful) throw AccountFailure("翻译服务返回 HTTP ${response.code}")
            val source = response.body?.source() ?: throw AccountFailure("没有可用的翻译")
            if (source.request(MESSAGE_LIMIT + 6)) throw AccountFailure("翻译数据过大")
            val bytes = source.readByteArray()
            val status = response.header("grpc-status") ?: response.trailers()["grpc-status"]
            if (status != "0") throw AccountFailure("翻译服务暂不可用")
            return translatedReply(Buffer().write(bytes), rpid)
        }
}
