package uk.noammm.kav.data

import java.io.IOException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import uk.noammm.kav.ext.with

// A trip kept on the phone (the one under way, a saved one, the last route, a link's) has its buses' roads as they were when it
// was planned, and the server makes its roads anew each night. So each ride goes onto its line's road of now (KavLive.shape),
// from where it starts to where it ends, when that is the same way.

// all: every line's road was there to ask for; without, those not reached keep the trip's own until they're asked again.
internal class OnRoads(val trip: Transit.Itinerary, val all: Boolean)

// Asks the server, for the lines whose road of today isn't on the phone.
internal fun roadsNow(trip: Transit.Itinerary, r: Transit.Resolved): OnRoads {
    if (!KavPlan.owns(trip)) return OnRoads(trip, true)
    var all = true
    fun ask(question: () -> List<Pair<Double, Double>>) = try { question() } catch (e: IOException) {
        // One the server has no road for isn't asked about again.
        if (!e.message.orEmpty().startsWith("Kav live HTTP 4")) all = false
        emptyList()
    }
    val roads = trip.rides.flatMap { it.options }.filterNot(r::isTrain).mapNotNull { KavPlan.routeOf(it.lineId) }.distinct()
        // The last one kept where today's can't be had.
        .associateWith { route -> ask { KavLive.shape(route) }.let { kept -> ask { KavLive.shapeToday(route) }.ifEmpty { kept } } }
    return OnRoads(trip.onRoads { roads[it].orEmpty() }, all)
}

// The same trip with its rides on these roads, by route; itself when that moves none of them.
internal fun Transit.Itinerary.onRoads(road: (Int) -> List<Pair<Double, Double>>): Transit.Itinerary {
    fun on(ride: Transit.Leg): Transit.Leg {
        val shape = KavPlan.routeOf(ride.lineId)?.let { sameWayOn(road(it), ride.shape) } ?: ride.shape
        val others = ride.alternatives.map(::on)
        return if (shape === ride.shape && others.indices.all { others[it] === ride.alternatives[it] }) ride
            else ride.copy(shape = shape, alternatives = others)
    }
    val now = legs.map { if (it.kind == Transit.LegKind.RIDE) on(it) else it }
    return if (now.indices.all { now[it] === legs[it] }) this else with(legs = now, of = first)
}

// Whether a trip's legs are these but for the roads under its rides.
internal fun sameButRoads(a: List<Transit.Leg>, b: List<Transit.Leg>): Boolean {
    fun bare(l: Transit.Leg): Transit.Leg = if (l.kind != Transit.LegKind.RIDE) l else l.copy(shape = emptyList(), alternatives = l.alternatives.map(::bare))
    return a.size == b.size && a.indices.all { a[it] === b[it] || bare(a[it]) == bare(b[it]) }
}

// How far apart the two may be, both at the ride's ends.
private const val SAME_WAY_M = 30.0
// But for a place here and there, no further than this: where a road was rebuilt the ministry's line is the old one, and it may
// go round a junction once more than the bus does. So many of them, or a tenth of the way.
private const val APART_M = 120.0
private const val APART = 10
// Nearer than this everywhere it's the same line, rounded: the trip stays as it is.
private const val SAME_LINE_M = 1.0
// How often along the way the two are held against each other, and how much further on than that the other may be.
private const val EVERY_M = 20.0
private const val ROOM_M = 400.0
// What being further on or back than expected counts for, a metre: at a corner the road passes twice, the pass that comes next.
private const val AHEAD = .25

// The part of road that goes as way does, from way's start to its end: way itself when that's where it lies already, null when
// the road goes another way. A road may pass the same place twice (a loop, a dead end), so way is followed along it from
// each pass by its start, always onward, and then the part found along way.
internal fun sameWayOn(road: List<Pair<Double, Double>>, way: List<Pair<Double, Double>>): List<Pair<Double, Double>>? {
    if (road.size < 2 || way.size < 2) return null
    val on = Measured(road, way[0]); val its = Measured(way, way[0])
    var best: Followed? = null; var from = 0.0
    for (start in on.passes(0.0, 0.0)) {
        val f = its.along(0.0, its.length, on, start) ?: continue
        if (best == null || f.cost < best.cost) { best = f; from = start }
    }
    val to = best?.end ?: return null
    if (to <= from) return null
    val back = on.along(from, to, its, 0.0) ?: return null
    if (back.end < its.length - APART * EVERY_M) return null
    return if (maxOf(best.most, back.most) < SAME_LINE_M) way else on.part(from, to)
}

private class Followed(val end: Double, val cost: Double, val most: Double)

// A road on a flat plane around a place, and how far along it each of its points is.
private class Measured(val points: List<Pair<Double, Double>>, around: Pair<Double, Double>) {
    private val kx = cos(Math.toRadians(around.first)) * 111_320.0
    private val x = DoubleArray(points.size) { (points[it].second - around.second) * kx }
    private val y = DoubleArray(points.size) { (points[it].first - around.first) * 110_574.0 }
    private val far = DoubleArray(points.size).also { for (i in 1 until it.size) it[i] = it[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1]) }
    val length get() = far.last()

    // The stretch a place so far along is on.
    private fun piece(at: Double): Int {
        val i = far.binarySearch(at)
        return (if (i >= 0) i else -i - 2).coerceIn(0, points.size - 2)
    }

    private fun share(i: Int, at: Double) = (far[i + 1] - far[i]).let { if (it == 0.0) 0.0 else ((at - far[i]) / it).coerceIn(0.0, 1.0) }

    // How far along the stretch i is nearest the place px, py.
    private fun nearest(i: Int, px: Double, py: Double): Double {
        val dx = x[i + 1] - x[i]; val dy = y[i + 1] - y[i]; val l2 = dx * dx + dy * dy
        return far[i] + (if (l2 == 0.0) 0.0 else (((px - x[i]) * dx + (py - y[i]) * dy) / l2).coerceIn(0.0, 1.0)) * (far[i + 1] - far[i])
    }

    private fun off(i: Int, at: Double, px: Double, py: Double): Double {
        val t = share(i, at)
        return hypot(x[i] + (x[i + 1] - x[i]) * t - px, y[i] + (y[i + 1] - y[i]) * t - py)
    }

    // Each time the road comes by a place: how far along it is there.
    fun passes(px: Double, py: Double): List<Double> {
        val at = DoubleArray(points.size - 1) { nearest(it, px, py) }
        val d = DoubleArray(at.size) { off(it, at[it], px, py) }
        return d.indices.filter { d[it] <= SAME_WAY_M && (it == 0 || d[it] < d[it - 1]) && (it == d.lastIndex || d[it] <= d[it + 1]) }.map { at[it] }
    }

    // This road from from to to, followed on another from start on: how far along that it ends, null where the two part.
    fun along(from: Double, to: Double, other: Measured, start: Double): Followed? {
        val n = maxOf(1, ((to - from) / EVERY_M).roundToInt()); val step = (to - from) / n
        var at = start; var sum = 0.0; var most = 0.0; var apart = 0
        for (k in 0..n) {
            val here = from + k * step; val i = piece(here); val t = share(i, here)
            val px = x[i] + (x[i + 1] - x[i]) * t; val py = y[i] + (y[i + 1] - y[i]) * t
            val due = if (k == 0) at else at + step
            var j = other.piece(at); var cost = Double.MAX_VALUE; var next = at; var off = Double.MAX_VALUE
            while (j < other.points.size - 1 && other.far[j] <= due + ROOM_M) {
                val a = other.nearest(j, px, py).coerceIn(at, maxOf(at, due + ROOM_M)).coerceIn(other.far[j], maxOf(other.far[j], other.far[j + 1]))
                val d = other.off(j, a, px, py); val c = d + AHEAD * abs(a - due)
                if (c < cost) { cost = c; next = a; off = d }
                j++
            }
            if (off > SAME_WAY_M && (k == 0 || k == n || off > APART_M || ++apart > maxOf(APART, n / 10))) return null
            at = next; sum += cost; most = maxOf(most, off)
        }
        return Followed(at, sum / (n + 1), most)
    }

    fun part(from: Double, to: Double): List<Pair<Double, Double>> {
        fun place(at: Double): Pair<Double, Double> {
            val i = piece(at); val t = share(i, at); val a = points[i]; val b = points[i + 1]
            return (a.first + (b.first - a.first) * t) to (a.second + (b.second - a.second) * t)
        }
        return buildList {
            add(place(from))
            for (i in points.indices) if (far[i] > from + .05 && far[i] < to - .05) add(points[i])
            add(place(to))
        }
    }
}
