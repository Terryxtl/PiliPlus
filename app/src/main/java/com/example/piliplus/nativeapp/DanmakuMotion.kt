package com.example.piliplus.nativeapp

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import kotlin.math.hypot

internal const val DM_WINDOW = 30_000L

data class DmPoint(val x: Float, val y: Float)

/** Mode 7 is a data-only timeline. Coordinates are stored as fractions of the video viewport. */
data class DmMotion internal constructor(
    val lifetime: Long, val delay: Long, val travel: Long,
    val startAlpha: Float, val endAlpha: Float, val rotateZ: Float, val rotateY: Float,
    val outline: Boolean, val font: String, val linear: Boolean, val points: List<DmPoint>
) {
    private val distances = FloatArray(points.size).also { d ->
        for (i in 1..points.lastIndex) {
            val a = points[i - 1]
            val b = points[i]
            d[i] = d[i - 1] + hypot((b.x - a.x) * 672f, (b.y - a.y) * 438f)
        }
    }

    fun alpha(ms: Long) = startAlpha + (endAlpha - startAlpha) * (ms.toFloat() / lifetime).coerceIn(0f, 1f)

    fun point(ms: Long): DmPoint {
        if (ms < delay) return points.first()
        if (ms >= delay + travel || distances.last() == 0f) return points.last()
        val progress = (ms - delay).toFloat() / travel
        val target = distances.last() * if (linear) progress else progress * (2f - progress)
        val index = distances.indexOfFirst { it >= target }
        if (index < 1) return points.first()
        val t = (target - distances[index - 1]) / (distances[index] - distances[index - 1])
        val a = points[index - 1]
        val b = points[index]
        return DmPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
    }
}

private val pathPoint = Regex("""[ML]\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*""")

internal fun Bullet.decodeMotion(): Bullet? {
    if (mode != 7) return this
    if (message.length > 4096) return null
    return try {
        // A flat, bounded list only. No recursive objects, scripts, or network resources.
        val fields = mutableListOf<String>()
        JsonReader(StringReader(message.replace("\n", "\\n"))).use { reader ->
            reader.beginArray()
            while (reader.hasNext()) {
                require(fields.size < 16)
                fields += when (reader.peek()) {
                    JsonToken.BOOLEAN -> reader.nextBoolean().toString()
                    JsonToken.NULL -> { reader.nextNull(); "" }
                    else -> reader.nextString()
                }
            }
            reader.endArray()
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
        fun field(i: Int) = fields.getOrNull(i).orEmpty()
        fun number(i: Int, fallback: Float = 0f) =
            field(i).ifBlank { fallback.toString() }.toFloat().also { require(it.isFinite()) }
        fun flag(i: Int) = field(i) != "0" && !field(i).equals("false", true)
        fun point(x: Float, y: Float, pixel: Boolean = false): DmPoint {
            val p = if (pixel || x !in 0f..1f || y !in 0f..1f) DmPoint(x / 672f, y / 438f) else DmPoint(x, y)
            require(p.x in -5f..5f && p.y in -5f..5f)
            return p
        }
        val label = fields[4].take(120)
        require(label.isNotBlank())
        val alpha = fields[2].split('-').map { it.toFloat().also { a -> require(a in 0f..1f) } }
        require(alpha.size <= 2)
        val duration = (number(3) * 1000).toLong()
        require(duration in 1..DM_WINDOW)
        val delay = number(10).toLong()
        val travel = number(9, duration.toFloat()).toLong()
        require(delay in 0..DM_WINDOW && travel in 0..DM_WINDOW)
        val path = field(14).trim()
        val points = if (path.isEmpty()) {
            val x = number(0)
            val y = number(1)
            listOf(point(x, y), point(number(7, x), number(8, y)))
        } else {
            require(path.startsWith('M'))
            var cursor = 0
            buildList {
                while (cursor < path.length) {
                    require(size < 128)
                    val match = requireNotNull(pathPoint.matchAt(path, cursor))
                    add(point(match.groupValues[1].toFloat(), match.groupValues[2].toFloat(), true))
                    cursor = match.range.last + 1
                }
            }
        }
        copy(message = label, motion = DmMotion(duration, delay, travel, alpha.first(), alpha.last(),
            number(5) % 360, number(6) % 360, flag(11), field(12).take(32), flag(13), points))
    } catch (_: Exception) {
        null
    }
}
