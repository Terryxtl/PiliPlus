package com.example.piliplus.nativeapp

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

// Only geometry. Keep decoding and per-comment storage bounded even for malformed streams.
private val pathNumber = Regex("""[+-]?(?:\d+(?:\.\d*)?|\.\d+)""")

internal fun dmPath(path: String): List<DmPoint> {
    val points = ArrayList<DmPoint>()
    var cursor = 0
    var x = 0f
    var y = 0f
    var cx = 0f
    var cy = 0f
    var previous = ' '
    var command = ' '
    fun whitespace() {
        while (cursor < path.length && path[cursor].isWhitespace()) cursor++
    }
    fun number(): Float {
        whitespace()
        if (path.getOrNull(cursor) == ',') { cursor++; whitespace() }
        val match = requireNotNull(pathNumber.matchAt(path, cursor))
        cursor = match.range.last + 1
        return match.value.toFloat().also { require(abs(it) <= 6720f) }
    }
    fun add(px: Float, py: Float) {
        require(points.size < 256 && abs(px) <= 3360f && abs(py) <= 2190f)
        points += DmPoint(px / 672f, py / 438f)
        x = px
        y = py
    }
    while (cursor < path.length) {
        whitespace()
        if (cursor == path.length) break
        if (path[cursor].isLetter()) command = path[cursor++]
        val op = command.uppercaseChar()
        require((op == 'M') == points.isEmpty())
        val x0 = x
        val y0 = y
        val relative = command.isLowerCase()
        fun px() = number() + if (relative) x0 else 0f
        fun py() = number() + if (relative) y0 else 0f
        when (op) {
            'M', 'L' -> {
                add(px(), py())
                command = if (relative) 'l' else 'L'
            }
            'H' -> add(px(), y)
            'V' -> add(x, py())
            'Z' -> {
                add(points.first().x * 672, points.first().y * 438)
                command = ' '
            }
            'Q', 'T', 'C', 'S' -> {
                val quadratic = op == 'Q' || op == 'T'
                val smooth = op == 'S' || op == 'T'
                val reflect = previous in (if (quadratic) "QT" else "CS")
                val x1 = if (!smooth) px() else if (reflect) 2 * x0 - cx else x0
                val y1 = if (!smooth) py() else if (reflect) 2 * y0 - cy else y0
                val x2 = if (quadratic) x1 else px()
                val y2 = if (quadratic) y1 else py()
                val x3 = px()
                val y3 = py()
                cx = x2
                cy = y2
                // Use the second derivative to allocate more segments to sharper bends.
                fun curvature(a: Float, b: Float, c: Float, d: Float) =
                    if (quadratic) 2 * abs(a - 2*b + d)
                    else 6 * max(abs(a - 2*b + c), abs(b - 2*c + d))
                val bend = max(curvature(x0,x1,x2,x3), curvature(y0,y1,y2,y3))
                val steps = ceil(sqrt(bend / 4f)).toInt().coerceIn(2, 64)
                for (i in 1..steps) {
                    val t = i.toFloat() / steps
                    val u = 1f - t
                    fun evaluate(a: Float, b: Float, c: Float, d: Float) =
                        if (quadratic) u*u*a + 2*u*t*b + t*t*d
                        else u*u*u*a + 3*u*t*(u*b + t*c) + t*t*t*d
                    add(evaluate(x0,x1,x2,x3), evaluate(y0,y1,y2,y3))
                }
            }
            else -> error("Unsupported motion path")
        }
        previous = op
    }
    return points.also { require(it.isNotEmpty()) }
}
