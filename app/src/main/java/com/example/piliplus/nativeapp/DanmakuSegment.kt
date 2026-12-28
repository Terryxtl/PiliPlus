package com.example.piliplus.nativeapp

import java.io.IOException

internal const val DM_SEGMENT_MS = 360_000L
internal fun segmentAt(ms: Long) = ms.coerceAtLeast(0) / DM_SEGMENT_MS + 1

// DmSegMobileReply / DanmakuElem share the wire fields used by web/seg.so.
// Each submessage has its own end offset. Never allocate based on an unchecked length.
private class DmReader(val data: ByteArray, var cursor: Int = 0, val end: Int = data.size) {
    fun number(): Long {
        var n = 0L
        for (shift in 0..63 step 7) {
            require(cursor < end)
            val byte = data[cursor++].toInt() and 255
            require(shift < 63 || byte < 2)
            n = n or ((byte and 127).toLong() shl shift)
            if (byte < 128) return n
        }
        error("invalid varint")
    }

    private fun advance(length: Long) {
        require(length in 0..(end - cursor).toLong())
        cursor += length.toInt()
    }

    fun nested(): DmReader {
        val length = number()
        val start = cursor
        advance(length)
        return DmReader(data, start, cursor)
    }

    fun text(max: Int): String {
        val field = nested()
        return if (field.end - field.cursor > max) ""
        else data.decodeToString(field.cursor, field.end, throwOnInvalidSequence = true)
    }

    fun skip(tag: Int) {
        when (tag and 7) {
            0 -> number()
            1 -> advance(8)
            2 -> advance(number())
            5 -> advance(4)
            else -> throw IOException("弹幕字段异常")
        }
    }

    fun tag(): Int = number().also { require(it in 8..Int.MAX_VALUE.toLong()) }.toInt()

    fun bullet(): Bullet? {
        var id = 0L
        var ms = 0L
        var mode = 0
        var color = 0xffffff
        var hash = ""
        var message = ""
        var weight = 0
        var likes = 0L
        var fontSize = 25
        var vip = false
        while (cursor < end) when (val tag = tag()) {
            8 -> id = number()
            16 -> ms = number()
            24 -> mode = number().toInt()
            32 -> fontSize = number().toInt()
            40 -> color = number().toInt()
            50 -> hash = text(16)
            58 -> message = text(4096)
            72 -> weight = number().toInt()
            98 -> text(20).toLongOrNull()?.let { if (id == 0L) id = it }
            192 -> vip = number() == 60001L
            120 -> likes = number().coerceAtLeast(0)
            else -> skip(tag)
        }
        if (ms !in 0..Int.MAX_VALUE.toLong() || mode !in 1..7 || message.isBlank()) return null
        return Bullet(ms, mode, color or 0xff000000.toInt(), if (mode == 7) message else message.take(120),
            hash, id, likes, weight, fontSize, vip)
    }
}

internal fun parseDmSegment(data: ByteArray) = parseDmSegment(data, keepTimeline = false)

// Offline storage needs the validated mode-7 wire text, not just its visible label.
internal fun parseDmSegment(data: ByteArray, keepTimeline: Boolean): List<Bullet> {
    require(data.size <= DM_MAX_BYTES)
    val reader = DmReader(data)
    val bullets = ArrayList<Bullet>()
    val seen = HashSet<Long>()
    while (reader.cursor < reader.end) when (val tag = reader.tag()) {
        10 -> reader.nested().bullet()?.let {
            val decoded = it.decodeMotion() ?: return@let
            if (bullets.size < 20_000 && (it.id <= 0 || seen.add(it.id))) {
                bullets.add(if (keepTimeline) it else decoded)
            }
        }
        16 -> if (reader.number() == 1L) throw IOException("服务已关闭本视频弹幕")
        else -> reader.skip(tag)
    }
    return bullets.sortedBy(Bullet::ms)
}
