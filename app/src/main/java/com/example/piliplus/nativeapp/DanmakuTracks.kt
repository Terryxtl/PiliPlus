package com.example.piliplus.nativeapp

import kotlin.math.min

internal data class DmTrack(
    val bullet: Bullet, val mode: Int, val width: Float, val duration: Long,
    val top: Int, val height: Int
) {
    val end get() = bullet.ms + duration
    fun x(at: Long, viewport: Int): Float {
        val travel = (at - bullet.ms).toFloat() / duration * (viewport + width)
        return when (mode) {
            4, 5 -> (viewport - width) / 2
            6 -> travel - width
            else -> viewport - travel
        }
    }

    // Relative position is affine, so testing both ends covers the whole shared interval.
    fun collides(other: DmTrack, viewport: Int, gap: Float): Boolean {
        val start = maxOf(bullet.ms, other.bullet.ms)
        val until = min(end, other.end)
        if (until <= start || top + height <= other.top || other.top + other.height <= top) return false
        val first = x(start, viewport) - other.x(start, viewport)
        val last = x(until, viewport) - other.x(until, viewport)
        return min(first, last) < other.width + gap && maxOf(first, last) > -width - gap
    }
}

internal class DmTracks(
    private val viewport: Int, private val height: Int, private val lane: Int, private val rows: Int,
    private val scroll: Long, private val fixed: Long, private val gap: Float,
    private val constant: Boolean, private val convert: Boolean
) {
    private val decisions = java.util.IdentityHashMap<Bullet, DmTrack?>()
    private var last = -1L
    private var lastEnd = -1
    private var source: List<Bullet>? = null
    private var visible = emptyList<DmTrack>()

    // Keep admission and lane stable across arrivals, expiry, and sliding live batches.
    fun layout(items: List<Bullet>, now: Long, showMotion: Boolean, measure: (Bullet) -> Float): List<DmTrack> {
        if (now < last) decisions.clear()
        var lo = 0
        var end = items.size
        while (lo < end) {
            val mid = (lo + end) ushr 1
            if (items[mid].ms <= now) lo = mid + 1 else end = mid
        }
        if (items === source && end == lastEnd && now >= last) {
            last = now
            if (visible.any { it.end <= now }) visible = visible.filter { it.end > now }
            return visible
        }
        last = now
        source = items
        lastEnd = end
        var start = end
        while (start > 0 && end - start < 2048 && now - items[start - 1].ms < DM_WINDOW) start--
        val active = ArrayList<DmTrack>()
        val next = java.util.IdentityHashMap<Bullet, DmTrack?>()
        for (i in start until end) {
            val bullet = items[i]
            if (!decisions.containsKey(bullet)) continue
            val previous = decisions[bullet]
            next[bullet] = previous
            if (previous != null && previous.end > now) active.add(previous)
        }
        for (i in start until end) {
            val bullet = items[i]
            if (next.containsKey(bullet)) continue
            next[bullet] = null
            if (active.size >= 80) continue
            val mode = if (convert && bullet.mode in 4..5) 1 else bullet.mode
            // Authored paths are in their own coordinate space and must not be moved into a lane.
            if (bullet.motion != null) {
                if (showMotion && now - bullet.ms < bullet.motion.lifetime) {
                    val track = DmTrack(bullet, mode, 0f, bullet.motion.lifetime, 0, 0)
                    active.add(track)
                    next[bullet] = track
                }
                continue
            }
            if (now - bullet.ms >= (if (mode in 4..5) fixed else if (constant) DM_WINDOW else scroll)) continue
            val width = measure(bullet)
            val duration = when {
                mode in 4..5 -> fixed
                constant -> (scroll * (viewport + width) / (viewport * 1.25f)).toLong().coerceIn(1, DM_WINDOW)
                else -> scroll
            }
            if (now - bullet.ms >= duration) continue
            val lines = (bullet.message.count { it == '\n' } + 1).coerceAtMost(6)
            val span = lane * lines
            for (row in 0..(rows - lines).coerceAtLeast(0)) {
                val top = if (mode == 4) (height - span - lane * row).coerceAtLeast(0) else row * lane
                val candidate = DmTrack(bullet, mode, width, duration, top, span)
                if (active.none { candidate.collides(it, viewport, gap) }) {
                    active.add(candidate)
                    next[bullet] = candidate
                    break
                }
            }
        }
        decisions.clear()
        decisions.putAll(next)
        visible = active
        return active
    }
}
