package uk.noammm.kav.data

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

// A road as it's driven: each corner one soft bend. A line's road comes as straight pieces, with a hard corner into and out of
// every roundabout, which is a polygon itself (Noam, 31 Dec 2026: the line is curled there). It's softened where it's read, so
// what is drawn, the arrow, the buses and the stops are all on the same road. A bend is a curve from the middle of one piece at
// most to the middle of the next, and no more than OFF_M inside its corner; the road's ends stay.
// Far out the engine draws a line straight on through a roundabout (android/map/src/overlay/round.rs).
internal fun softRoad(road: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
    if (road.size < 3) return road
    val (lat0, lon0) = road[0]
    val perLon = PER_DEGREE_M * cos(lat0 * PI / 180)
    // Metres from its start. Points closer than NEAR_M are one, between them: the server's are rounded to a metre, and two side
    // by side make a corner of their own.
    val x = DoubleArray(road.size); val y = DoubleArray(road.size); val from = IntArray(road.size)
    var n = 0
    fun add(i: Int, px: Double, py: Double) { x[n] = px; y[n] = py; from[n++] = i }
    for (i in road.indices) {
        val px = (road[i].second - lon0) * perLon; val py = (road[i].first - lat0) * PER_DEGREE_M
        if (i == road.lastIndex) while (n > 1 && hypot(px - x[n - 1], py - y[n - 1]) < NEAR_M) n--
        if (i in 1 until road.lastIndex && hypot(px - x[n - 1], py - y[n - 1]) < NEAR_M) {
            if (n > 1) { x[n - 1] = (x[n - 1] + px) / 2; y[n - 1] = (y[n - 1] + py) / 2; from[n - 1] = -1 }
        } else add(i, px, py)
    }
    fun point(px: Double, py: Double) = lat0 + py / PER_DEGREE_M to lon0 + px / perLon
    val out = ArrayList<Pair<Double, Double>>(n * 2)
    out += road[0]
    // Where the last bend ended: the next one often begins right there, and two points in one place have no direction.
    var endX = 0.0; var endY = 0.0
    for (i in 1 until n - 1) {
        val inX = x[i] - x[i - 1]; val inY = y[i] - y[i - 1]; val onX = x[i + 1] - x[i]; val onY = y[i + 1] - y[i]
        val turn = abs(atan2(inX * onY - inY * onX, inX * onX + inY * onY))
        if (turn < LEAST) { out += if (from[i] >= 0) road[from[i]] else point(x[i], y[i]); continue }
        val before = hypot(inX, inY); val after = hypot(onX, onY)
        val cut = min(2 * OFF_M / sin(turn / 2), WIDE_M)
        val a = min(before / 2, cut) / before; val b = min(after / 2, cut) / after
        val pieces = maxOf(2, ceil(turn / PIECE).toInt())
        for (k in 0..pieces) {
            val t = k.toDouble() / pieces
            val p = (1 - t) * (1 - t) * a; val q = t * t * b
            val px = x[i] - inX * p + onX * q; val py = y[i] - inY * p + onY * q
            if (k == 0 && hypot(px - endX, py - endY) < 0.05) continue
            out += point(px, py); endX = px; endY = py
        }
    }
    out += road.last()
    return out
}

private const val PER_DEGREE_M = 6_371_000.0 * PI / 180
private const val NEAR_M = 2.0
private const val OFF_M = 1.2
private const val WIDE_M = 14.0
private const val LEAST = 8 * PI / 180
private const val PIECE = 15 * PI / 180
