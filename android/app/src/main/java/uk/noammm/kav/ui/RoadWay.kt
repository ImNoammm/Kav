package uk.noammm.kav.ui

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// The way a road goes at each place along it, for an arrow on it to face: a corner turns it at the corner, over HALF_M on
// each side, and a bend over the bend's own length. A road's points lie a metre or so off its real line, and a way taken
// from the points alone trembles with them, so it's taken from a string pulled tight along the road, never more than BAND_M
// from it: straight wherever the road can be, and still on the line as it's drawn round a roundabout. Taking the way from a
// place far behind to one far ahead is steady as well, but has the arrow begin to turn that far before each corner (Noam,
// on a ride, 31 Dec 2026).
// Made a stretch at a time as it's asked for, since a line's road can be 100 km long.
internal class RoadWay private constructor(private val path: List<Pair<Double, Double>>) {
    private val walked = DoubleArray(path.size).also { w ->
        // Its lengths are metres()'s, for pieces this short, at a fraction of the time: a map can have a hundred roads to measure.
        for (i in 1 until path.size) {
            val (a, b) = path[i - 1] to path[i]
            val dy = (b.first - a.first) * PER_DEGREE_M
            val dx = (b.second - a.second) * PER_DEGREE_M * cos(Math.toRadians((a.first + b.first) / 2))
            w[i] = w[i - 1] + sqrt(dx * dx + dy * dy)
        }
    }
    private val length = walked.last()
    private val pieces = max(1, ceil(length / STEP_M).toInt())
    private val step = length / pieces
    // Each stretch's pieces of string: how far east and north each goes, for one metre.
    private val stretches = arrayOfNulls<DoubleArray>((pieces - 1) / STRETCH + 1)

    // In degrees from north, at metres `along` it. Null for a road that goes nowhere.
    fun heading(along: Double): Float? {
        if (length < 1.0) return null
        val at = along.coerceIn(0.0, length)
        val from = max(0.0, at - HALF_M) / step
        val to = min(length, at + HALF_M) / step
        var east = 0.0; var north = 0.0
        for (i in from.toInt()..min(to.toInt(), pieces - 1)) {
            val way = stretch(i / STRETCH)
            val part = min(to, i + 1.0) - max(from, i.toDouble())
            east += way[i % STRETCH * 2] * part
            north += way[i % STRETCH * 2 + 1] * part
        }
        if (hypot(east, north) < 1e-6) {
            // The very end of a road that comes straight back.
            val i = (at / step).toInt().coerceAtMost(pieces - 1)
            val way = stretch(i / STRETCH)
            east = way[i % STRETCH * 2]; north = way[i % STRETCH * 2 + 1]
        }
        return ((Math.toDegrees(atan2(east, north)) + 360.0) % 360.0).toFloat()
    }

    // The way for the map that turns after the arrow, which had it before (now): the road's, but not where it only swings aside
    // on its way somewhere else. Straight through a roundabout the whole map swung to the right, to the left and back. So never
    // past both the way it had and the one the road has come to AHEAD_M on, and never further than the arrow.
    fun calm(along: Double, now: Float): Float? {
        var way = heading(along) ?: return null
        val aside = turnTo(now, way)
        var end = aside
        var at = along
        while (at < min(length, along + AHEAD_M)) {
            at += LOOK_M
            val next = heading(at) ?: break
            end += turnTo(way, next)
            way = next
        }
        return (now + aside.coerceIn(min(0f, end), max(0f, end)) + 360f) % 360f
    }

    // The string of one stretch, pulled with some of the road before and after it, so that it's the same string on both
    // sides of where two stretches meet.
    private fun stretch(n: Int): DoubleArray = stretches[n] ?: run {
        val first = max(0, n * STRETCH - BESIDE)
        val last = min(pieces, (n + 1) * STRETCH + BESIDE)
        val count = last - first + 1
        val ox = DoubleArray(count); val oy = DoubleArray(count)
        var i = walked.binarySearch(first * step).let { if (it >= 0) it else -it - 2 }.coerceIn(0, path.size - 2)
        val lat0 = path[i].first; val lon0 = path[i].second
        val perLon = PER_DEGREE_M * cos(Math.toRadians(lat0))
        for (k in 0 until count) {
            val at = (first + k) * step
            while (i < path.size - 2 && walked[i + 1] < at) i++
            val seg = walked[i + 1] - walked[i]
            val f = if (seg <= 0.0) 0.0 else ((at - walked[i]) / seg).coerceIn(0.0, 1.0)
            val (a, b) = path[i] to path[i + 1]
            ox[k] = (a.second + (b.second - a.second) * f - lon0) * perLon
            oy[k] = (a.first + (b.first - a.first) * f - lat0) * PER_DEGREE_M
        }
        val x = ox.copyOf(); val y = oy.copyOf()
        repeat(PULLS) {
            for (k in 1 until count - 1) {
                val dx = x[k] + PULL * ((x[k - 1] + x[k + 1]) / 2 - x[k]) - ox[k]
                val dy = y[k] + PULL * ((y[k - 1] + y[k + 1]) / 2 - y[k]) - oy[k]
                val off = sqrt(dx * dx + dy * dy)
                val f = if (off > BAND_M) BAND_M / off else 1.0
                x[k] = ox[k] + dx * f; y[k] = oy[k] + dy * f
            }
        }
        val skip = n * STRETCH - first
        DoubleArray(min(STRETCH, pieces - n * STRETCH) * 2).also { way ->
            for (k in 0 until way.size / 2) {
                val dx = x[skip + k + 1] - x[skip + k]; val dy = y[skip + k + 1] - y[skip + k]
                val l = hypot(dx, dy)
                if (l > 1e-9) { way[2 * k] = dx / l; way[2 * k + 1] = dy / l }
            }
            stretches[n] = way
        }
    }

    companion object {
        private const val STEP_M = 2.0
        private const val HALF_M = 3.0
        private const val BAND_M = 0.8
        private const val AHEAD_M = 50.0
        private const val LOOK_M = 3.0
        private const val STRETCH = 64
        private const val BESIDE = 30
        private const val PULLS = 200
        private const val PULL = 1.7
        private const val PER_DEGREE_M = 6_371_000.0 * PI / 180
        private const val KEPT = 100

        // A road by itself, not by its points: comparing two roads point by point costs more than making this.
        private class Key(val path: List<Pair<Double, Double>>) {
            override fun equals(other: Any?) = other is Key && other.path === path
            override fun hashCode() = System.identityHashCode(path)
        }
        private val kept = object : LinkedHashMap<Key, RoadWay>(16, .75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<Key, RoadWay>) = size > KEPT
        }

        fun of(path: List<Pair<Double, Double>>): RoadWay? =
            if (path.size < 2) null else synchronized(kept) { kept.getOrPut(Key(path)) { RoadWay(path) } }
    }
}

// How far one heading is from another, the short way round.
internal fun turnTo(from: Float, to: Float): Float = ((to - from) % 360f + 540f) % 360f - 180f
