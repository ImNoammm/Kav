package uk.noammm.kav.ui

import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.data.Transit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// accuracy: how far off the position may be, in metres, as the phone says.
data class Fix(val lat: Double, val lon: Double, val at: Long, val speed: Float = 0f, val accuracy: Float = POOR_FIX_M)

private const val FRESH_S = 150L

// A fix that doesn't say how accurate it is counts as this rough, as rough as any the trip uses.
internal const val POOR_FIX_M = 200f

// How a trip goes by a rough fix. Its distances below allow for a fix up to SHARP_FIX_M off; a rougher one has slack,
// the rest of its accuracy. A step ends when its end is within one slack more, but for the walk that ends the trip, which
// nothing after it would take back. Anything else that moves the trip on,
// starting a ride above all, has to hold with three slacks to spare, so a rough fix jumping round a stop or a walk never
// starts a ride. Only the ride's route itself gets just one.
private const val SHARP_FIX_M = 20f

internal val Fix.slack: Double get() = (accuracy.coerceIn(0f, POOR_FIX_M) - SHARP_FIX_M).coerceAtLeast(0f).toDouble()

internal fun Fix.isFresh(now: Long) = now - at <= FRESH_S
internal fun Fix.distanceTo(p: Pair<Double, Double>) = metres(lat, lon, p.first, p.second)
internal fun Fix.aboard(shape: List<Pair<Double, Double>>) =
    shape.size >= 2 && distanceToPath(lat, lon, shape) < 80 && alongPath(lat, lon, shape) >= 60

private class Flat(lat0: Double, lon0: Double) {
    private val kx = cos(Math.toRadians(lat0)) * 111_320.0
    private val ky = 110_574.0
    private val lat0 = lat0; private val lon0 = lon0
    fun x(lon: Double) = (lon - lon0) * kx
    fun y(lat: Double) = (lat - lat0) * ky
}

// How near a trip's way the rider has to be for the map's button to take the map to them. Further, as with a trip
// between places far from where they are, it frames the trip's step again instead.
internal const val NEAR_TRIP_M = 1_000.0

// Where the map's button centres the map: on the rider near the trip, else nowhere of theirs, so the map frames the step.
// A trip with no way drawn keeps the rider.
internal fun recentreOn(here: Pair<Double, Double>?, paths: List<List<Pair<Double, Double>>>): Pair<Double, Double>? {
    val at = here ?: return null
    if (paths.all { it.isEmpty() }) return at
    return at.takeIf { paths.any { distanceToPath(at.first, at.second, it) <= NEAR_TRIP_M } }
}

internal fun distanceToPath(lat: Double, lon: Double, path: List<Pair<Double, Double>>): Double {
    if (path.isEmpty()) return Double.MAX_VALUE
    if (path.size == 1) return metres(lat, lon, path[0].first, path[0].second)
    val f = Flat(lat, lon)
    var best = Double.MAX_VALUE
    for (i in 0 until path.lastIndex) {
        val ax = f.x(path[i].second); val ay = f.y(path[i].first)
        val bx = f.x(path[i + 1].second); val by = f.y(path[i + 1].first)
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else ((-ax) * dx + (-ay) * dy) / len2
        val u = t.coerceIn(0.0, 1.0)
        val px = ax + dx * u; val py = ay + dy * u
        best = min(best, sqrt(px * px + py * py))
    }
    return best
}

internal fun alongPath(lat: Double, lon: Double, path: List<Pair<Double, Double>>): Double {
    if (path.size < 2) return 0.0
    val f = Flat(lat, lon)
    var best = Double.MAX_VALUE; var bestAlong = 0.0; var walked = 0.0
    for (i in 0 until path.lastIndex) {
        val ax = f.x(path[i].second); val ay = f.y(path[i].first)
        val bx = f.x(path[i + 1].second); val by = f.y(path[i + 1].first)
        val dx = bx - ax; val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        val t = if (len == 0.0) 0.0 else (((-ax) * dx + (-ay) * dy) / (len * len)).coerceIn(0.0, 1.0)
        val px = ax + dx * t; val py = ay + dy * t
        val d = sqrt(px * px + py * py)
        if (d < best) { best = d; bestAlong = walked + seg * t }
        walked += seg
    }
    return bestAlong
}

// How far along a road a place is: where the road passes nearest it, within reach metres, at least from metres along
// (less 5, for a report that went back a little). A road that comes back on itself, a U-turn, is met at both of its
// sides; from says which side comes next on the way. Null where the road doesn't pass that close, or where a stretch
// already passed is clearly nearer: the vehicle went back, not round.
internal fun alongFrom(at: Pair<Double, Double>, path: List<Pair<Double, Double>>, from: Double = 0.0, reach: Double = 40.0): Double? {
    if (path.size < 2) return null
    val f = Flat(at.first, at.second)
    var nearest = Double.MAX_VALUE
    var best = Double.MAX_VALUE; var found: Double? = null; var walked = 0.0
    var fx = 0.0; var fy = 0.0
    for (i in 0 until path.lastIndex) {
        val ax = f.x(path[i].second); val ay = f.y(path[i].first)
        val bx = f.x(path[i + 1].second); val by = f.y(path[i + 1].first)
        val dx = bx - ax; val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        val t = if (len == 0.0) 0.0 else (((-ax) * dx + (-ay) * dy) / (len * len)).coerceIn(0.0, 1.0)
        val px = ax + dx * t; val py = ay + dy * t
        val d = sqrt(px * px + py * py)
        val along = walked + seg * t
        nearest = min(nearest, d)
        // Out of a dead end by the way in, a place is on both: the pass that comes first.
        val later = found?.let { along - it > 2 * hypot(px - fx, py - fy) + 10 } == true
        if (d <= reach && along >= from - 5.0 && d < best - (if (later) SAME_PLACE_M else TIE_M)) { best = d; found = along; fx = px; fy = py }
        walked += seg
    }
    return found?.takeIf { best <= nearest + 10.0 }
}

// How far along a road a place is, the first time the road passes it from `from` metres on (less 5, for a report that
// went back a little). Where a road comes back by the same corner, a loop or a U-turn, it's the pass the way gets to
// first, even when the place lies a few metres (slack) nearer the later one. When a stretch before `from` is clearly
// nearer than any after it, that's where it is: the place went back, or `from` was another bus's.
internal fun alongNext(at: Pair<Double, Double>, path: List<Pair<Double, Double>>, from: Double = 0.0, slack: Double = 15.0): Double {
    if (path.size < 2) return 0.0
    val f = Flat(at.first, at.second)
    val n = path.lastIndex
    val d = DoubleArray(n); val along = DoubleArray(n)
    val x = DoubleArray(n); val y = DoubleArray(n)
    var walked = 0.0
    for (i in 0 until n) {
        val ax = f.x(path[i].second); val ay = f.y(path[i].first)
        val bx = f.x(path[i + 1].second); val by = f.y(path[i + 1].first)
        val dx = bx - ax; val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        val t = if (len == 0.0) 0.0 else (((-ax) * dx + (-ay) * dy) / (len * len)).coerceIn(0.0, 1.0)
        x[i] = ax + dx * t; y[i] = ay + dy * t
        d[i] = sqrt(x[i] * x[i] + y[i] * y[i])
        along[i] = walked + seg * t
        walked += seg
    }
    val ahead = (0 until n).firstOrNull { along[it] >= from - 5.0 } ?: 0
    val nearest = d.min()
    val start = if ((ahead until n).minOf { d[it] } > nearest + BACK_CLEAR_M) 0 else ahead
    val best = (start until n).minOf { d[it] }
    // The first run of stretches about as near as the nearest: one pass by the place. A road back at the same spot without
    // having gone far from it, out of a dead end, is a later pass all the same, unless it's clearly nearer.
    var runBest = Double.MAX_VALUE; var runAt = start; var inRun = false
    for (i in start until n) {
        if (d[i] <= best + slack) {
            inRun = true
            val later = along[i] - along[runAt] > 2 * hypot(x[i] - x[runAt], y[i] - y[runAt]) + 10
            if (d[i] < runBest - (if (later) LATER_PASS_M else TIE_M)) { runBest = d[i]; runAt = i }
        } else if (inRun) break
    }
    return along[runAt]
}

// Clearly nearer: a stretch passed already beats every one ahead by this much.
private const val BACK_CLEAR_M = 50.0
// A later pass of the same run is taken when it's nearer by this much.
private const val LATER_PASS_M = 6.0
// For a place known to be on the road, two passes this near each other are as near; and nearer by less than TIE_M is only rounding.
private const val SAME_PLACE_M = 1.0
private const val TIE_M = .01

// The walks the rider is on or was on lately, each with what is left of it (WalkDistance), going on from where they were last, as
// on a ride (RideAlong): a walk that comes back by where it set out (up one street and back along the next) isn't taken for
// where they are.
internal object WalkAlong {
    internal val walks = object : LinkedHashMap<String, WalkDistance>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, WalkDistance>) = size > 30
    }

    fun of(shape: List<Pair<Double, Double>>, dep: Long): WalkDistance = synchronized(walks) {
        walks.getOrPut("$dep:${shape.size}:${shape.firstOrNull()}:${shape.lastOrNull()}") { WalkDistance(shape) }
    }

    fun of(walk: Transit.Leg): WalkDistance = of(walk.shape, walk.dep)
}

// How far along a ride the rider or their bus is, going on from where it was last: the road passing the same corner
// again later (line 37's loop) isn't taken for where they are now, which showed the loop ridden while it was still ahead.
// A place a little behind the last is the GPS wandering, not the bus going back: they stay where they were until it has been
// behind for a while. at: when they were there; bus: its trip, for a bus's own report, which is kept apart from the phone's
// place, as the two are never from the same moment.
internal object RideAlong {
    private class Place(val spot: Pair<Double, Double>, val at: Long, val along: Double, val behindSince: Long)
    private val last = HashMap<String, Place>()

    fun of(ride: Transit.Leg, fix: Fix): Double = of(ride, fix.lat to fix.lon, fix.at)

    fun of(ride: Transit.Leg, spot: Pair<Double, Double>, at: Long = 0, bus: Long = 0): Double {
        val key = "${ride.tripId}:${ride.fromStop}:${ride.toStop}:$bus"
        synchronized(last) {
            val was = last[key]
            // The same fix again, or its place on the road (RideRoad), which the trip's map asks about next.
            if (was != null && was.at == at && (was.spot == spot || pointAlong(ride.shape, was.along) == spot)) return was.along
            val held = was?.along ?: 0.0
            var along = alongNext(spot, ride.shape, held - BACK_M)
            var behind = 0L
            if (was != null && along < held) {
                // Back the way they came, where the road itself comes straight back, out of a dead end or round a U-turn: that's
                // the road ahead of them, not the one behind.
                if (along < held - WANDER_M) alongFrom(spot, ride.shape, held, reach = distanceToPath(spot.first, spot.second, ride.shape) + 3)
                    ?.takeIf { it <= held + (held - along) + 2 * WANDER_M }?.let { along = max(it, held) }
                if (along < held - WANDER_M) behind = if (was.behindSince > 0) was.behindSince else at
                if (along >= held - BACK_M && (behind == 0L || at - behind < BEHIND_S)) along = max(along, held) else behind = 0L
            }
            last[key] = Place(spot, at, along, behind)
            return along
        }
    }

    // The trip's rides lie on other roads now, of the same way (RoadsNow.kt): as far along those as they were on the ones before.
    fun moved(was: Transit.Itinerary, now: Transit.Itinerary) = synchronized(last) {
        for ((a, b) in was.rides.flatMap { it.options }.zip(now.rides.flatMap { it.options })) if (a.shape !== b.shape)
            for ((key, place) in last) if (key.startsWith("${a.tripId}:${a.fromStop}:${a.toStop}:")) {
                val about = place.along * pathLength(b.shape) / pathLength(a.shape).coerceAtLeast(1.0)
                val along = pointAlong(a.shape, place.along)?.let { alongNext(it, b.shape, about - 2 * BACK_M) } ?: about
                last[key] = Place(place.spot, place.at, along, place.behindSince)
            }
    }
}

// Behind by less is the GPS wandering; by more than BACK_M, or for BEHIND_S, they went back.
private const val WANDER_M = 10.0
private const val BACK_M = 30.0
private const val BEHIND_S = 10L

// Where a rider on a ride is shown: on its road, as a navigation app keeps a car on its road while the GPS wanders off
// it, until the phone has been well off the road for a while, or far off at once, when the bus has gone another way and
// the phone's own place shows (null).
internal object RideRoad {
    private val offSince = HashMap<String, Long>()

    fun place(ride: Transit.Leg, fix: Fix): Fix? {
        if (ride.shape.size < 2) return null
        val key = "${ride.tripId}:${ride.fromStop}:${ride.toStop}"
        val off = distanceToPath(fix.lat, fix.lon, ride.shape)
        synchronized(offSince) {
            if (off <= OFF_ROAD_M) offSince.remove(key)
            else {
                val since = offSince.getOrPut(key) { fix.at }
                if (off > FAR_OFF_ROAD_M || fix.at - since >= OFF_ROAD_S) return null
            }
        }
        val (lat, lon) = pointAlong(ride.shape, RideAlong.of(ride, fix)) ?: return null
        return fix.copy(lat = lat, lon = lon)
    }
}

private const val OFF_ROAD_M = 80.0
private const val FAR_OFF_ROAD_M = 300.0
private const val OFF_ROAD_S = 10L

// Each of a ride's stops along its road, in the ride's order: two stops at one corner of a loop each on their own pass.
internal fun stopAlongs(ride: Transit.Leg, pointOf: (Int) -> Pair<Double, Double>?): List<Double?> {
    var from = 0.0
    return ride.stops.map { id -> pointOf(id)?.let { p -> alongNext(p, ride.shape, from).also { from = it } } }
}

// The stretch of a road between two places on it, the second ahead of the first the way the road goes, to glide a
// vehicle along. Null when either is off the road, the second is behind, or the way round is far longer than the gap,
// the road meeting the place again further on. after: how far along the first is known to be at least, on a road that passes
// it more than once.
internal class RoadStretch(val from: Double, val to: Double, val points: List<Pair<Double, Double>>)

internal fun roadBetween(
    from: Pair<Double, Double>, to: Pair<Double, Double>, path: List<Pair<Double, Double>>, after: Double? = null,
): RoadStretch? {
    val a = after?.let { alongFrom(from, path, it) } ?: alongFrom(from, path) ?: return null
    val b = alongFrom(to, path, a) ?: return null
    if (b <= a || b - a > 3 * metres(from.first, from.second, to.first, to.second) + 300) return null
    val out = arrayListOf(pointAlong(path, a) ?: return null)
    var walked = 0.0
    for (i in 0 until path.lastIndex) {
        walked += metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        if (walked > a && walked < b) out += path[i + 1]
    }
    out += pointAlong(path, b) ?: return null
    return RoadStretch(a, b, out)
}

// The way a road goes where it passes nearest a place.
internal fun bearingAlong(lat: Double, lon: Double, path: List<Pair<Double, Double>>): Float? =
    RoadWay.of(path)?.heading(alongPath(lat, lon, path))

// Which way a road goes from metres `at` along it, corners cut: whether something goes the same way as it. What an arrow
// on it faces is RoadWay's.
internal fun bearingAt(path: List<Pair<Double, Double>>, at: Double, lookahead: Double = 40.0): Float? {
    if (path.size < 2) return null
    val from = pointAlong(path, at) ?: return null
    val to = pointAlong(path, at + lookahead) ?: path.last()
    val back = pointAlong(path, max(0.0, at - lookahead)) ?: path.first()
    val (a, b) = if (metres(from.first, from.second, to.first, to.second) > 3.0) from to to else back to from
    return bearing(a.first, a.second, b.first, b.second)
}

internal fun pointAlong(path: List<Pair<Double, Double>>, metresAlong: Double): Pair<Double, Double>? {
    if (path.isEmpty()) return null
    if (path.size == 1 || metresAlong <= 0.0) return path.first()
    var walked = 0.0
    for (i in 0 until path.lastIndex) {
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        if (walked + seg >= metresAlong) {
            val t = if (seg == 0.0) 0.0 else (metresAlong - walked) / seg
            return (path[i].first + (path[i + 1].first - path[i].first) * t) to
                (path[i].second + (path[i + 1].second - path[i].second) * t)
        }
        walked += seg
    }
    return path.last()
}

internal fun bearing(la1: Double, lo1: Double, la2: Double, lo2: Double): Float {
    val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2)
    val dl = Math.toRadians(lo2 - lo1)
    val y = kotlin.math.sin(dl) * cos(p2)
    val x = cos(p1) * kotlin.math.sin(p2) - kotlin.math.sin(p1) * cos(p2) * cos(dl)
    return ((Math.toDegrees(kotlin.math.atan2(y, x)) + 360.0) % 360.0).toFloat()
}

internal fun splitPath(path: List<Pair<Double, Double>>, lat: Double, lon: Double): Pair<List<Pair<Double, Double>>, List<Pair<Double, Double>>> {
    if (path.size < 2) return path to emptyList()
    val at = alongPath(lat, lon, path)
    val cut = pointAlong(path, at) ?: return emptyList<Pair<Double, Double>>() to path
    var walked = 0.0
    for (i in 0 until path.lastIndex) {
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        if (walked + seg >= at) {
            return (path.subList(0, i + 1) + cut) to (listOf(cut) + path.subList(i + 1, path.size))
        }
        walked += seg
    }
    return path to emptyList()
}

private fun rideOf(step: Step.Wait, chosen: Map<Int, Int>) = boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first
private fun rideOf(step: Step.Ride, chosen: Map<Int, Int>) = boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first

internal fun stepTarget(step: Step, r: Transit.Resolved, chosen: Map<Int, Int>): Pair<Double, Double>? = when (step) {
    is Step.Start -> step.focus.firstOrNull()
    is Step.Walk -> r.stop(step.toStop)?.point ?: step.leg.shape.lastOrNull()
    is Step.Wait -> rideOf(step, chosen).let { r.stop(it.fromStop)?.point ?: it.shape.firstOrNull() }
    is Step.Ride -> rideOf(step, chosen).let { r.stop(it.toStop)?.point ?: it.shape.lastOrNull() }
    is Step.Taxi -> step.leg.taxiDropoff ?: step.leg.shape.lastOrNull()
    is Step.Cycle -> step.leg.shape.lastOrNull()
    is Step.Car -> step.leg.shape.lastOrNull()
    is Step.Arrive -> step.focus.lastOrNull()
}

private fun departureOf(step: Step.Wait, r: Transit.Resolved, chosen: Map<Int, Int>): Transit.Departure {
    val ride = rideOf(step, chosen)
    return r.tripDepartures(ride, step.wait).firstOrNull { it.tripId == ride.tripId }
        ?: Transit.Departure(ride.tripId, ride.dep)
}

// On a ride: on its route, `past` metres beyond where it is boarded. A phone moving at bus speed is on it. One reporting
// no speed, as in a bus stopped at a light or at a location set by hand, is too when it is off every walk of the
// trip, since only speed tells the bus from walking along its street.
private fun riding(fix: Fix, shape: List<Pair<Double, Double>>, onRoute: Double, past: Double, walks: List<List<Pair<Double, Double>>>) =
    shape.size >= 2 && distanceToPath(fix.lat, fix.lon, shape) < onRoute + fix.slack &&
        alongPath(fix.lat, fix.lon, shape) > past + 3 * fix.slack && fix.distanceTo(shape.first()) >= 3 * fix.slack && offWalks(fix, walks)

// A bus of the ride can be the one the rider is on: one of its line is due at the stop within a few minutes or was due
// already (it may be running late), or one is reported near them. Not while the next is still minutes away and the
// bus they're on, another line's, only goes their next line's way for a while. A train is one due then by its own time
// (trainLeaves), wherever its place, made from its times, has it and whatever its station's board has left. At a walker's pace
// they are on none that hasn't left: a rider back along the railway from a stop too far was on the train they walked to.
// gone: the bus that left without them (rideGone), which isn't the one that can be there with no other known: a rider who stayed on
// past their stop was on it for 50 minutes.
private fun busCanBeThere(ride: Transit.Leg, wait: Transit.Leg?, r: Transit.Resolved, now: Long, fix: Fix, gone: Long): Boolean =
    if (r.isTrain(ride) && fix.speed in STROLLS..WALKS) r.trainLeaves(ride) <= now
    else r.tripDepartures(ride, wait, now).filter { it.state != Transit.TimeState.CANCELED }.minOfOrNull { it.timeUtc }
        .let { if (it == null) gone == 0L || gone != ride.tripId else it <= now + DUE_SOON_S } ||
        r.live.values.any { it.lineId == ride.lineId && it.hasLocation && fix.distanceTo(it.lat to it.lon) < NEAR_BUS_M } ||
        busesBy(ride, r, fix, fix.speed).any { (bus, off) -> off < ON_BUS_M && fix.at - bus.sampleUtc <= BUS_REPORT_S } ||
        r.isTrain(ride) && r.trainLeaves(ride) <= now + DUE_SOON_S

// The buses reported on a ride's line, each with how far along its road it can be from the rider by now, gone on since its
// report at this speed, in metres. One reported ahead of them never comes nearer, however old its report.
private fun busesBy(ride: Transit.Leg, r: Transit.Resolved, fix: Fix, speed: Float): List<Pair<Transit.Arrival, Double>> {
    if (ride.shape.size < 2) return emptyList()
    val stops = ride.stops.toHashSet()
    val rider = alongPath(fix.lat, fix.lon, ride.shape)
    return r.live.values.filter { it.lineId == ride.lineId && it.hasLocation && it.stopId in stops && it.sampleUtc <= fix.at &&
        distanceToPath(it.lat, it.lon, ride.shape) < ON_BUS_M }
        .groupBy { it.tripId }.values.map { at -> at.maxBy { it.sampleUtc } }.map {
        val past = rider - alongPath(it.lat, it.lon, ride.shape)
        it to if (past < 0) -past else (past - speed * (fix.at - it.sampleUtc)).coerceAtLeast(0.0)
    }
}

private const val ON_BUS_M = 150.0
private const val BUS_REPORT_S = 90L
// Faster than a bus goes here, in metres a second.
internal const val BUS_FASTEST = 28f
private const val BUS_USUAL = 10f

// The bus of another line first seen to carry the rider, for each ride: a later report of it has to say so too.
private val carrying = java.util.concurrent.ConcurrentHashMap<Long, Transit.Arrival>()

// The lines chosen, with the one the rider is really on: another line of the stop that goes the same way, boarded with no tap
// on the card that lists it, is taken all the same (a rider on a 193 had the trip wait for the 274 for ten minutes and then
// said off the route, with no word of when to get off). Only once two reports in a row have a bus of it by the rider on its
// road, past the stop, and their own line's is known to be elsewhere: one that says nothing of where it is is still theirs.
internal fun boardedLine(steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, fix: Fix?): Map<Int, Int> {
    val step = steps.getOrNull(current)
    val (ride, wait, leg) = when (step) {
        is Step.Walk -> Triple(step.toRide ?: return chosen, step.toWait, step.toLeg)
        is Step.Wait -> Triple(step.ride, step.wait, step.legIndex)
        is Step.Ride -> Triple(step.ride, step.wait, step.legIndex)
        else -> return chosen
    }
    val live = fix?.takeIf { it.isFresh(now) } ?: return chosen
    val options = Transit.boardingOptions(ride, wait)
    if (options.size < 2) return chosen
    val pick = boardingIndex(chosen[leg] ?: 0, options.size)
    val (own, ownWait) = options[pick]
    // Only with the rider on its road too: on another that turns off at the stop, theirs pulling in there spoke for them, and the trip said
    // they had left the route.
    if ((own.shape.isEmpty() || distanceToPath(live.lat, live.lon, own.shape) < ON_BUS_M) && busesBy(own, r, live, BUS_FASTEST).any { it.second < ON_BUS_M }) { carrying.remove(ride.tripId); return chosen }
    val theirs = if (step is Step.Ride) listOfNotNull(riderTrip(own, r, live, now)) else
        r.tripDepartures(own, ownWait, now).filter { it.state != Transit.TimeState.CANCELED && it.timeUtc <= now + DUE_SOON_S }.map { it.tripId }
    if (theirs.any { busOn(own, r, it) == null }) return chosen
    val walks = steps.take(current + 1).mapNotNull { (it as? Step.Walk)?.leg?.shape?.takeIf { s -> s.isNotEmpty() } }
    val (on, bus) = options.indices.filter { it != pick && riding(live, options[it].first.shape, 60.0, 150.0, walks) }
        .flatMap { i -> busesBy(options[i].first, r, live, live.speed).filter { live.at - it.first.sampleUtc <= BUS_REPORT_S }.map { i to it } }
        .minByOrNull { it.second.second }?.takeIf { it.second.second < ON_BUS_M } ?: return chosen
    val first = carrying[ride.tripId]?.takeIf { it.tripId == bus.first.tripId }
    if (first == null) carrying[ride.tripId] = bus.first
    if (first == null || first.sampleUtc >= bus.first.sampleUtc) return chosen
    return chosen + (leg to on)
}

// Supplemental evidence for boarding the current ride only. Near either alighting point, the existing ride-end test
// could consume both boarding and alighting at once, so do not infer boarding there from a newly associated position.
private fun boardingSpotNear(ride: Transit.Leg, r: Transit.Resolved, now: Long, fix: Fix): Boolean {
    val start = ride.shape.firstOrNull() ?: return false
    val end = ride.shape.lastOrNull() ?: return false
    if (start == end || fix.distanceTo(end) < 60 + fix.slack) return false
    if (r.stop(ride.toStop)?.point?.let { fix.distanceTo(it) < 45 + fix.slack } == true) return false
    return r.boarding.values.any {
        it.lineId == ride.lineId && now - it.sampleUtc < uk.noammm.kav.data.KavLive.FRESH_S &&
            fix.distanceTo(it.lat to it.lon) < NEAR_BUS_M
    }
}

private const val DUE_SOON_S = 180L

// Off every walk of the trip: by a walk's width, or at bus speed by nothing more than a rough fix's three slacks.
private fun offWalks(fix: Fix, walks: List<List<Pair<Double, Double>>>): Boolean {
    val clear = (if (fix.speed > 5f) 0.0 else ON_WALK_M) + 3 * fix.slack
    return walks.none { distanceToPath(fix.lat, fix.lon, it) < clear }
}

private fun onStep(step: Step, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix, walks: List<List<Pair<Double, Double>>>, gone: Long): Boolean = when (step) {
    is Step.Walk -> {
        val start = step.leg.shape.firstOrNull()
        distanceToPath(fix.lat, fix.lon, step.leg.shape) < ON_WALK_M - 3 * fix.slack &&
            (start == null || fix.distanceTo(start) > 100 + 3 * fix.slack)
    }
    is Step.Wait -> stepTarget(step, r, chosen)?.let { fix.distanceTo(it) < 40 - 3 * fix.slack } == true
    is Step.Ride -> rideOf(step, chosen).let { riding(fix, it.shape, 50.0, 150.0, walks) && busCanBeThere(it, step.wait, r, fix.at, fix, gone) }
    is Step.Arrive -> stepTarget(step, r, chosen)?.let { fix.distanceTo(it) < 40 - 3 * fix.slack } == true
    else -> false
}

// A phone that stops reporting hasn't moved, so where you were last seen beats the timetable.
// `seen` is that place, or null once a ride has been assumed since; `waitForFix` holds the
// timetable back while a first fix is still to come.
// placeToCome: Kav has just been started and the phone is about to say where it is: a ride's own time doesn't end it before that,
// as one running late was over the moment Android started Kav again on it.
// startNow: the rider wants a trip to move to its first walk at once (Settings), not at its time or once they move off.
// fromHere: they began the trip where it starts, so moving off it starts the trip; one from elsewhere waits for its time,
// unless they are on its first walk (firstWalk) as far past its start: they set out, whatever was known when they began it.
// late: how much later than planned the ride before it got there, which with no place since all that comes after it is too.
private fun done(
    step: Step, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, live: Fix?, seen: Fix?, waitForFix: Boolean,
    walks: List<List<Pair<Double, Double>>>, startNow: Boolean = false, fromHere: Boolean = true,
    firstWalk: List<Pair<Double, Double>> = emptyList(), currentWait: Boolean = false, placeToCome: Boolean = false, gone: Long = 0, late: Long = 0,
): Boolean {
    val target = stepTarget(step, r, chosen)
    val slack = live?.slack ?: 0.0
    return when (step) {
        // At the stop itself there is no walk to time: on to the wait at its own time, or the bus's where that comes sooner.
        is Step.Start -> startNow || now >= (step.leave?.let {
            if (it.atStop) minOf(step.time, leaveAtFor(boardsAt(it, r, chosen), it.walkS, it.marginS)) else lastLeave(it, r, chosen)
        } ?: step.time) || live != null && target != null &&
            live.distanceTo(target) > 60 + 3 * slack &&
            (fromHere || distanceToPath(live.lat, live.lon, firstWalk) < ON_WALK_M + slack)
        is Step.Walk -> {
            // The walk that ends the trip gives a rough fix no slack: nothing after it takes an early end back, and one fix
            // well off had the trip arrive with a few hundred metres still to walk.
            val last = step.toName != null
            when {
                target == null -> now >= step.leg.arr
                live != null -> live.distanceTo(target) < 40 + if (last) 0.0 else slack
                seen != null -> seen.distanceTo(target) < 40 + if (last) 0.0 else seen.slack
                else -> !waitForFix && now >= step.leg.arr + late
            }
        }
        is Step.Wait -> {
            val ride = rideOf(step, chosen)
            if (live != null && target != null) {
                val away = live.distanceTo(target)
                val onRoute = distanceToPath(live.lat, live.lon, ride.shape) < 60 + slack
                // Past the stop along the ride's road, not coming up to it: the bus that brings a rider to a change of
                // lines at this stop is on that road and moving too, with the stop still ahead.
                val past = alongPath(live.lat, live.lon, ride.shape) > 20 + 3 * slack
                (onRoute && past && away > 40 + 3 * slack && live.speed > 5f && offWalks(live, walks) ||
                    riding(live, ride.shape, 60.0, 150.0, walks)) &&
                    (busCanBeThere(ride, step.wait, r, now, live, gone) || currentWait && boardingSpotNear(ride, r, now, live))
            } else {
                // Seen at the stop once it was gone, as its card says by then (stillDue), they weren't on it: it's the next one after.
                val own = departureOf(step, r, chosen)
                val at = seen?.at ?: ((step.wait?.dep ?: ride.dep) + late)
                val dep = if (seen == null && late == 0L || r.stillDue(ride, own, at)) own
                    else r.tripDepartures(ride, step.wait, now).filter { it.status != 3 && it.timeUtc > at }.minByOrNull { it.timeUtc } ?: return false
                (dep.status != 3 && now >= dep.timeUtc && when {
                    target == null -> true
                    seen != null -> seen.distanceTo(target) < 60 - 3 * seen.slack
                    else -> !waitForFix
                // Put on that one, the ride and what comes after it go by it: they were over by the time of the one that had left.
                }).also { if (it && dep !== own) uk.noammm.kav.trains[ride.tripId] = uk.noammm.kav.Train(dep.tripId, uk.noammm.kav.numberOf(ride, dep.tripId, r), dep.timeUtc - ride.dep, ride.dep) }
            }
        }
        is Step.Ride -> {
            val ride = rideOf(step, chosen)
            // Near the stop the ride's own way round: its road passing close by before it gets there, as round a loop,
            // isn't the stop yet.
            val reached = live != null && (ride.shape.size < 2 ||
                RideAlong.of(ride, live) > pathLength(ride.shape) - REACHED_M - slack)
            (live != null && ride.shape.isNotEmpty() && reached && live.distanceTo(ride.shape.last()) < 60 + slack) ||
                if (live != null && target != null) reached && live.distanceTo(target) < 45 + slack else !placeToCome && now >= maxOf(r.alightAt(ride), alightBy(ride, r, seen, now)) + 60
        }
        is Step.Taxi -> if (live != null && target != null) live.distanceTo(target) < 45 + slack else now >= step.leg.arr
        is Step.Cycle -> if (live != null && target != null) live.distanceTo(target) < 45 + slack else now >= step.leg.arr
        is Step.Car -> carDone(step, live, target, slack, now)
        is Step.Arrive -> false
    }
}

// Back to the walk to a ride's stop when the trip has moved on to waiting for or riding it, but the phone is on that
// walk again and well off the ride's route, as after a location that only passed the route.
private fun walkedBack(steps: List<Step>, i: Int, chosen: Map<Int, Int>, fix: Fix): Int? {
    val shape = when (val s = steps[i]) {
        is Step.Wait -> rideOf(s, chosen).shape
        is Step.Ride -> rideOf(s, chosen).shape
        else -> return null
    }
    if (shape.isEmpty() || distanceToPath(fix.lat, fix.lon, shape) < 80 + 3 * fix.slack) return null
    val k = (i - 1 downTo 0).firstOrNull { steps[it] is Step.Walk || steps[it] is Step.Ride } ?: return null
    val walk = steps[k] as? Step.Walk ?: return null
    return k.takeIf { distanceToPath(fix.lat, fix.lon, walk.leg.shape) < ON_WALK_M - 3 * fix.slack }
}

// Back to a wait or a ride the trip has gone on from while the rider hasn't: it went by the clock with no position to go
// by, or the bus that brought them went on along the next one's road. They stand at the stop of the ride they were to
// board, or are still riding the one they were to get off, whose bus isn't at their stop yet by its live time.
private fun goneTooSoon(steps: List<Step>, i: Int, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix, walks: (Int) -> List<List<Pair<Double, Double>>>): Int? {
    val step = steps[i]
    if (step is Step.Arrive || fix.accuracy > POOR_FIX_M / 4) return null
    val k = (i - 1 downTo max(0, i - 2)).firstOrNull { steps[it] is Step.Wait }
    if (k != null && fix.speed < WALKS && stepTarget(steps[k], r, chosen)?.let { fix.distanceTo(it) < BY_STOP_M } == true &&
        (if (step is Step.Ride) RideAlong.of(rideOf(step, chosen), fix) < 100 else step !is Step.Walk || distanceToPath(fix.lat, fix.lon, step.leg.shape) > ON_WALK_M)) return k
    val j = (i - 1 downTo max(0, i - 2)).firstOrNull { steps[it] is Step.Ride } ?: return null
    val ride = rideOf(steps[j] as Step.Ride, chosen)
    val due = r.live[Transit.ArrivalKey(ride.toStop, riderTrip(ride, r, fix, fix.at) ?: return null)] ?: return null
    return j.takeIf {
        fix.speed > 5f && fix.at - due.sampleUtc < 120 && due.rtUtc > fix.at + 30 && riding(fix, ride.shape, 50.0, 150.0, walks(j)) &&
            alongPath(fix.lat, fix.lon, ride.shape) < pathLength(ride.shape) - 2 * REACHED_M
    }
}

// The ride whose last stretch the rider's bus is still driving, the trip at it or at the walk or the wait after it: the next bus's
// stop and road are often within reach by then, and the trip was on that one before they had got off the first.
private fun stillAboard(steps: List<Step>, i: Int, chosen: Map<Int, Int>, fix: Fix): Int? {
    val j = (i downTo max(0, i - 2)).firstOrNull { steps[it] is Step.Ride } ?: return null
    val ride = rideOf(steps[j] as Step.Ride, chosen)
    if (fix.speed <= WALKS || ride.shape.size < 2 || distanceToPath(fix.lat, fix.lon, ride.shape) > ON_WALK_M + fix.slack) return null
    return j.takeIf { pathLength(ride.shape) - RideAlong.of(ride, fix) in BY_STOP_M + fix.slack..REACHED_M }
}

// Off the ride that ends the trip, though not seen at its stop: on foot near it, on a train's platform, which is long, or past a
// bus's stop a minute after it got there.
private fun offAtEnd(step: Step, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix, now: Long): Boolean {
    val ride = (step as? Step.Ride)?.let { rideOf(it, chosen) }?.takeIf { it.shape.size >= 2 } ?: return false
    if (fix.speed > WALKS || fix.accuracy > POOR_FIX_M / 4 || fix.distanceTo(ride.shape.last()) > NEAR_END_M) return false
    val left = pathLength(ride.shape) - RideAlong.of(ride, fix)
    return if (r.isTrain(ride)) left < REACHED_M else left < BY_STOP_M && now >= r.alightAt(ride) + 60
}

private const val BY_STOP_M = 25.0

private fun rideLeftBehind(step: Step.Ride, chosen: Map<Int, Int>, fix: Fix): Boolean {
    val ride = rideOf(step, chosen)
    if (ride.shape.size < 2) return false
    return RideAlong.of(ride, fix) > pathLength(ride.shape) - 60 - fix.slack
}

// Out of a car: not while it drives on past the place, but once it has slowed down there; with no fix, a minute after the
// plan has it there.
private fun carDone(step: Step.Car, live: Fix?, target: Pair<Double, Double>?, slack: Double, now: Long): Boolean =
    if (live != null && target != null) live.distanceTo(target) < 60 + slack && live.speed <= CAR_SLOW &&
        carAlong(step.leg, live) > pathLength(step.leg.shape) - REACHED_M - slack else now >= step.leg.arr + 60

// Out of a car, whose step isn't done by its own place: let out a little before it, or at the next ride's stop already.
// Its road often goes where the rider then walks or rides, so being there alone doesn't say they are out of the car.
private fun carLeftBehind(steps: List<Step>, i: Int, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix): Boolean {
    val step = steps[i] as Step.Car
    if (fix.speed <= CAR_SLOW && carAlong(step.leg, fix) > pathLength(step.leg.shape) - 2 * REACHED_M - fix.slack) return true
    val next = steps.drop(i + 1).firstOrNull { it is Step.Wait } ?: return false
    return fix.speed <= WALKS && stepTarget(next, r, chosen)?.let { fix.distanceTo(it) < 40 + fix.slack } == true
}

// A car about to stop, and a rider on foot, in metres a second.
private const val CAR_SLOW = 8f
private const val WALKS = 2.5f
private const val STROLLS = .5f

// How far before the end of its road a ride counts as at its stop, by the way it goes.
private const val REACHED_M = 150.0

// Minutes until the ride reaches the rider's stop (minsLeft()): the time its last stop gets below.
internal fun minutesToAlight(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Long =
    minsLeft(secondsToAlight(ride, r, fix, now))

// "Now" waits until the rider's stop is the next one: the minutes go by the bus's times and the stops by where it is, and
// a rider who trusts the first word would get off early. progress: the stops passed (stopsProgress), of the ride's stops.
internal fun minutesOff(mins: Long, progress: Float, stops: Int): Long =
    if (progress >= 1f && stops - progress.toInt() > 1) mins.coerceAtLeast(1) else mins

internal fun secondsToAlight(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Long =
    (alightBy(ride, r, fix, now) - now).coerceAtLeast(0)

// When the ride gets to the rider's stop by where the phone last had them, however long ago, and their bus then: silent since, it
// still tells a late ride from its plan, and theirs from the bus they missed.
internal fun alightBy(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Long {
    val at = fix?.at ?: now
    return rideTimes(ride, r, riderTrip(ride, r, fix, at), emptyMap(), fix, at).lastOrNull()?.utc ?: r.alightAt(ride)
}

// When the rider's bus gets to a stop of the ride, and whether that's its live time.
internal class StopTime(val utc: Long, val live: Boolean)

// The stops' times of a ride ahead, moved to when the bus it goes by now leaves and gets off (Later): the plan's own can be gone.
internal fun List<StopTime>.between(leaves: Long, off: Long): List<StopTime> {
    if (isEmpty()) return this
    val first = leaves - first().utc
    val last = off - last().utc
    return mapIndexed { i, t -> StopTime(t.utc + first + (last - first) * i / lastIndex.coerceAtLeast(1), t.live) }
}

internal const val NEAR_BUS_M = 400.0
private const val ELSEWHERE_M = 1_500.0

// The bus the rider is on. Aboard, it's the one of the ride's line reported nearest to them; when that isn't near and
// the planned one is reported far off, they're on a bus with no live data (null). Otherwise it's the planned one, or the later
// train they waited for instead (trainOf).
internal fun riderTrip(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Long? {
    val theirs = uk.noammm.kav.trainOf(ride)
    val aboard = fix?.takeIf { it.isFresh(now) && it.aboard(ride.shape) } ?: return theirs
    val stops = ride.stops.toHashSet()
    val buses = r.live.values.filter { it.lineId == ride.lineId && it.hasLocation && it.stopId in stops }
        .groupBy { it.tripId }.mapValues { (_, at) -> at.maxBy { it.sampleUtc } }
    fun away(a: Transit.Arrival) = metres(aboard.lat, aboard.lon, a.lat, a.lon)
    // Theirs has gone on since its report, so it's where that has it by now, not the one whose last report is nearest: another
    // of the line passing by was taken for theirs for a moment, and the trip's arrival with it.
    val rider = RideAlong.of(ride, aboard)
    fun off(a: Transit.Arrival): Double {
        if (distanceToPath(a.lat, a.lon, ride.shape) > ON_BUS_M) return away(a)
        val since = (aboard.at - a.sampleUtc) * max(aboard.speed, BUS_USUAL).toDouble()
        val past = rider - RideAlong.of(ride, a.lat to a.lon, a.sampleUtc, a.tripId)
        return abs(past - past.coerceIn(min(since, 0.0), max(since, 0.0)))
    }
    buses.values.minWithOrNull(compareBy({ (off(it) / ON_BUS_M).toInt() }, ::away))?.takeIf { away(it) < NEAR_BUS_M || off(it) < ON_BUS_M }?.let { return it.tripId }
    // The two were never seen at the same moment: with the phone asked every two minutes, their own bus has gone on since.
    return if (buses[theirs]?.let { away(it) > ELSEWHERE_M + BUS_FASTEST * abs(it.sampleUtc - aboard.at) } == true) null else theirs
}

// Where the rider's bus was reported last, among its live times at the ride's stops.
internal fun busOn(ride: Transit.Leg, r: Transit.Resolved, trip: Long?): Transit.Arrival? {
    if (trip == null) return null
    val stops = ride.stops.toHashSet()
    return r.live.values.filter { it.tripId == trip && it.hasLocation && it.stopId in stops }.maxByOrNull { it.sampleUtc }
}

// A train ride's times from station to station, as the timetable has them (KavLive.trainClock), found once for each ride.
private val trainClocks = java.util.concurrent.ConcurrentHashMap<String, IntArray>()
private fun trainClock(ride: Transit.Leg, r: Transit.Resolved): IntArray? {
    if (!r.isTrain(ride)) return null
    val net = uk.noammm.kav.Loaded.net ?: return null
    val key = "${ride.tripId}:${ride.dep}:${ride.fromStop}:${ride.toStop}"
    if (trainClocks.size > 200) trainClocks.clear()
    return trainClocks.getOrPut(key) {
        uk.noammm.kav.data.KavLive.trainClock(net, ride.stops.map { r.stops[it]?.ministryCode() ?: 0 }, ride.dep) ?: IntArray(0)
    }
}

// When the rider's bus reaches each stop of the ride: its live time where there is one. Elsewhere it's in step with the
// nearest things known around the stop (live times, the rider aboard right now), at the plan's pace past the last of
// them, so a jam that holds the bus up moves every stop after it. With nothing known, the plan moved by the ride's delay.
internal fun rideTimes(
    ride: Transit.Leg, r: Transit.Resolved, trip: Long?, names: Map<Int, Transit.StopInfo>, fix: Fix?, now: Long,
): List<StopTime> {
    val n = ride.stops.size
    if (n == 0) return emptyList()
    val shape = ride.shape
    val length = if (shape.size >= 2) pathLength(shape) else 0.0
    // How far along the ride each stop is, 0 to 1: by the road where the stop's place is known, else by its count. Kept
    // in the ride's order, as two stops at one corner can land either way round on the road.
    var furthest = 0.0
    val alongs = stopAlongs(ride) { (names[it] ?: r.stops[it])?.point }
    val share = ride.stops.indices.map { i ->
        val a = alongs[i]
        val f = if (length > 0 && a != null) (a / length).coerceIn(0.0, 1.0)
            else if (n > 1) i.toDouble() / (n - 1) else 1.0
        f.coerceAtLeast(furthest).also { furthest = it }
    }
    val span = (ride.arr - ride.dep).coerceAtLeast(0)
    // The plan's own pace: even along the road, and for a train as the timetable has it from station to station, whose
    // stretches differ by far: the last one to Jerusalem takes 9 minutes less than an even pace gives it.
    val pace = trainClock(ride, r)?.takeIf { it.size == n && it.last() > 0 }
    fun planned(f: Double): Long {
        if (pace == null) return ride.dep + (f * span).toLong()
        val i = share.indexOfLast { it <= f }.coerceIn(0, n - 2)
        val along = if (share[i + 1] > share[i]) ((f - share[i]) / (share[i + 1] - share[i])).coerceIn(0.0, 1.0) else 1.0
        return ride.dep + ((pace[i] + along * (pace[i + 1] - pace[i])) / pace.last() * span).toLong()
    }
    val live = ride.stops.map { id -> trip?.let { r.live[Transit.ArrivalKey(id, it)] }?.rtUtc?.takeIf { it > 0 } }
    val known = ArrayList<Pair<Double, Long>>()
    ride.stops.indices.forEach { i -> live[i]?.let { known += share[i] to it } }
    if (length > 0) riddenTo(ride, busOn(ride, r, trip), fix, now)?.let { known += (it.along / length) to it.at }
    val delay = r.lateBy(ride)
    return ride.stops.indices.map { i ->
        live[i]?.let { return@map StopTime(it, true) }
        val before = known.filter { it.first <= share[i] }.maxByOrNull { it.first }
        val after = known.filter { it.first >= share[i] }.minByOrNull { it.first }
        StopTime(
            when {
                before != null && after != null && after.first > before.first ->
                    before.second + ((share[i] - before.first) / (after.first - before.first) * (after.second - before.second)).toLong()
                before != null -> before.second + (planned(share[i]) - planned(before.first))
                after != null -> after.second - (planned(after.first) - planned(share[i]))
                else -> planned(share[i]) + delay
            },
            // In step with the bus's live times (or the rider aboard it), it shows as live; only the plan alone is grey.
            before != null || after != null,
        )
    }
}

internal fun pathLength(path: List<Pair<Double, Double>>): Double {
    var m = 0.0
    for (i in 0 until path.lastIndex) m += metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
    return m
}

// The trip is over: at its destination once its last step is reached or its planned arrival has passed; near it a
// while after that arrival (got there another way, or the destination pin is off the door), once they have been there for
// longer than walking up to it takes: a late trip was over 250 m from the door, the rider still walking or on the bus,
// and one standing in traffic 150 m from it counted as there too;
// or long after it, wherever the rider is. It then ends by itself (MainActivity, TripService).
internal fun arrivedAtEnd(steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, fix: Fix?, arr: Long): Boolean {
    if (now > arr + OVER_S) return true
    val end = steps.lastOrNull() as? Step.Arrive ?: return false
    val pin = stepTarget(end, r, chosen)
    if (steps.getOrNull(current) !is Step.Ride && fix != null && pin != null && NearEnd.since(fix, pin)?.let { now - it >= AT_END_S } == true && now > arr + LATE_S) return true
    val live = fix?.takeIf { it.isFresh(now) } ?: return false
    // Their bus can go right past the door on its way to the stop.
    if (steps.getOrNull(current) is Step.Ride && live.speed > WALKS) return false
    return onStep(end, r, chosen, live, emptyList(), 0) && (current == steps.lastIndex || now > arr)
}

// Since when the rider has been near the trip's end, a phone that has said nothing since counting as still there.
private object NearEnd {
    private var pin: Pair<Double, Double>? = null
    private var since = 0L

    @Synchronized fun since(fix: Fix, end: Pair<Double, Double>): Long? {
        val near = fix.distanceTo(end) < NEAR_END_M
        if (!near || pin != end || fix.at < since) since = fix.at
        pin = end.takeIf { near }
        return since.takeIf { near }
    }
}

// Longer than a slow walk of NEAR_END_M takes.
private const val AT_END_S = 360L
private const val OVER_S = 2 * 3600L
private const val LATE_S = 15 * 60L
private const val NEAR_END_M = 250.0

// How long a trip shows it has arrived before it ends by itself.
internal const val ARRIVED_END_S = 20L

// At the trip's end or close by, by a fresh fix. A trip long over ends by itself wherever the rider is, and one there
// without having arrived isn't told they have.
internal fun atItsEnd(steps: List<Step>, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, fix: Fix?): Boolean {
    val live = fix?.takeIf { it.isFresh(now) } ?: return false
    val end = steps.lastOrNull() as? Step.Arrive ?: return false
    return stepTarget(end, r, chosen)?.let { live.distanceTo(it) < NEAR_END_M } == true
}

// The trip with when the rider set out on it, and when they got to its end (there), each noted once and kept.
internal fun ActiveJourney.noted(step: Int, there: Boolean, now: Long): ActiveJourney {
    val out = if (setOut == 0L && step > 0) now else setOut
    val end = if (arrived == 0L && there) now else arrived
    return if (out == setOut && end == arrived) this else copy(setOut = out, arrived = end)
}

// How long the trip took and the stops ridden on it, "31 min · 12 stops", what isn't known left out.
internal fun tripTook(journey: ActiveJourney): String {
    val mins = if (journey.setOut > 0 && journey.arrived > journey.setOut) ((journey.arrived - journey.setOut + 30) / 60).toInt() else 0
    val stops = chosenLegs(journey.cutTrip(), journey.chosen).filter { it.kind == Transit.LegKind.RIDE }.sumOf { (it.stops.size - 1).coerceAtLeast(0) }
    return listOfNotNull(
        durMinutes(mins).takeIf { mins > 0 },
        T.count(stops, "1 stop", "תחנה אחת", "stops", "תחנות").takeIf { stops > 0 },
    ).joinToString(" · ")
}

internal fun journeyProgress(
    steps: List<Step>,
    current: Int,
    r: Transit.Resolved,
    chosen: Map<Int, Int>,
    now: Long,
    fix: Fix?,
    canLocate: Boolean,
    startNow: Boolean = false,
    fromHere: Boolean = true,
    // Seconds since Kav was started or began to watch the trip.
    up: Long = 0,
    // The bus seen leaving without the rider (rideGone), by its trip.
    gone: Long = 0,
): Int {
    if (steps.isEmpty()) return 0
    var i = current.coerceIn(0, steps.lastIndex)
    // A trip for later, started to be told when to leave, isn't begun by what the rider does until then: one for Sunday, started on
    // Friday at its stop, went on to wait for its bus, and never said when to leave.
    if (i == 0 && !startNow && (steps[0] as? Step.Start)?.let { it.time - now > FOR_LATER_S } == true) return 0
    val live = fix?.takeIf { it.isFresh(now) }
    // The walks that tell walking from riding, for the step at k: all of the trip's, but for a rough fix only those
    // before it, as a rider on a later walk is past the ride.
    fun walks(k: Int) = steps.filterIndexed { j, s -> s is Step.Walk && (j < k || live == null || live.slack == 0.0) }
        .mapNotNull { (it as Step.Walk).leg.shape.takeIf { s -> s.isNotEmpty() } }
    if (live != null) (goneTooSoon(steps, i, r, chosen, live, ::walks) ?: walkedBack(steps, i, chosen, live))?.let { i = it }
    // Off a ride by its last stretch the trip goes on to what comes next, and no further while the bus still drives there.
    // Only soon after a ride: one who has stood at the stop for a while and drives off is on one of them, listed or not.
    val left = gone.takeIf { (steps.take(i + 1).lastOrNull { it is Step.Ride } as? Step.Ride)?.let { now < r.alightAt(rideOf(it, chosen)) + STAYED_ON_S } == true } ?: 0
    val aboard = live?.let { stillAboard(steps, i, chosen, it) }?.let { it + 1 } ?: steps.lastIndex
    // Nor to the end of a trip that a ride ends while it drives by there: a rider who stayed on was told "You're here" for two hours.
    // Seen slower there once, they are there, whatever takes them on from it.
    val drivenBy = live != null && live.speed > WALKS && steps.getOrNull(steps.lastIndex - 1) is Step.Ride
    val last = if (drivenBy) aboard.coerceAtMost(maxOf(i, steps.lastIndex - 1)) else aboard
    if (live != null) {
        for (k in last downTo i + 1) {
            if (!onStep(steps[k], r, chosen, live, walks(k), left)) continue
            if ((i until k).any { j ->
                    steps[j] is Step.Car && !done(steps[j], r, chosen, now, live, fix, false, emptyList()) &&
                        !carLeftBehind(steps, j, r, chosen, live) ||
                    steps[j] is Step.Ride && !done(steps[j], r, chosen, now, live, fix, false, walks(j)) &&
                        !(j == i && rideLeftBehind(steps[j] as Step.Ride, chosen, live))
                }
            ) continue
            i = k
            break
        }
    }
    val waitForFix = fix == null && canLocate
    while (i < last) {
        val seen = fix?.takeIf { f ->
            (0 until i).none { j -> (steps[j] as? Step.Ride)?.let { f.at < rideOf(it, chosen).arr - 300 } == true }
        }
        if (!done(steps[i], r, chosen, now, live, seen, waitForFix, walks(i), startNow, fromHere,
                (steps.getOrNull(i + 1) as? Step.Walk)?.leg?.shape.orEmpty(), currentWait = i == current,
                placeToCome = uk.noammm.kav.placeToCome(fix, up - uk.noammm.kav.GET_OFF_HEARD_S, canLocate), gone = left,
                late = (steps.take(i).lastOrNull { it is Step.Ride } as? Step.Ride)?.let { rideOf(it, chosen) }?.let { r.alightAt(it) - it.arr }?.coerceAtLeast(0) ?: 0) &&
            !(i == steps.lastIndex - 1 && live != null && offAtEnd(steps[i], r, chosen, live, now))) break
        i++
    }
    return i
}

// A trip that leaves later than this from now is one for later, in seconds.
private const val FOR_LATER_S = 3_600L

// How long after a ride's end its rider can be one who stayed on.
private const val STAYED_ON_S = 600L

internal const val ON_WALK_M = 45.0

internal const val AT_WALK_START_M = 80.0

// Whether a rider is on a walk or by its start, for the map to go with them. One who looks at it from elsewhere sees the walk:
// with the map on their own street it would be out of sight.
internal fun onWalkNow(lat: Double, lon: Double, path: List<Pair<Double, Double>>): Boolean {
    if (path.isEmpty() || distanceToPath(lat, lon, path) <= ON_WALK_M) return true
    val s = path.first()
    return metres(lat, lon, s.first, s.second) <= AT_WALK_START_M
}

// How close the map is as it goes with a rider on a walk: off it, as far out as keeps the way back to it in sight at the edge, up to
// a couple of kilometres. A rough fix far off keeps the walk in sight too.
internal fun walkZoom(lat: Double, lon: Double, path: List<Pair<Double, Double>>): Float {
    val off = if (path.isEmpty()) 0.0 else distanceToPath(lat, lon, path)
    return (WALK_ZOOM - kotlin.math.log2((off / WALK_EDGE_M).coerceAtLeast(1.0))).coerceAtLeast(WALK_FAR_ZOOM).toFloat()
}

private const val WALK_ZOOM = 19.1
private const val WALK_FAR_ZOOM = 14.7
// This far off a walk its line is still between the off the route card and the step's own at WALK_ZOOM, whichever way it lies, in
// large text too.
private const val WALK_EDGE_M = 90.0

// How far along its road a ride is by now: where the phone or the rider's bus (arrival) said last, and when. The bus counts
// once it's under way on the ride's road, past the boarding stop by where it is on it (raw positions can sit off it a little).
// The phone's word is the rider's own, but far from the stop it's asked only every two minutes: a later report of the bus,
// no further on than a bus gets in that time, has them there. Not of a bus the phone's last word had elsewhere (notTheirs):
// one of their line they missed, a kilometre ahead.
internal class RiddenTo(val along: Double, val at: Long)

internal fun riddenTo(ride: Transit.Leg, arrival: Transit.Arrival?, fix: Fix?, now: Long): RiddenTo? {
    val shape = ride.shape
    val phone = fix?.takeIf { it.isFresh(now) && it.aboard(shape) }?.let { RiddenTo(RideAlong.of(ride, it), it.at) }
    val bus = arrival?.takeIf {
        it.hasLocation && distanceToPath(it.lat, it.lon, shape) < 150 && alongPath(it.lat, it.lon, shape) >= 60
    }?.let { RiddenTo(RideAlong.of(ride, it.lat to it.lon, it.sampleUtc, it.tripId), it.sampleUtc) }
    if (bus == null) return phone
    // Seen still at the start of the road, they aren't on a bus kilometers along it.
    if (phone == null) return bus.takeIf { fix == null || !fix.isFresh(now) || distanceToPath(fix.lat, fix.lon, shape) >= 150 || canBeTheirs(ride, arrival, fix) }
    return if (canBeTheirs(ride, arrival, fix) && bus.at > phone.at && bus.along >= phone.along) bus else phone
}

// Whether a bus of the ride's line can be the one the rider is on, by its report and the phone's place, the one gone on
// since the other. One the phone had elsewhere isn't until the two are seen together (notTheirs).
private fun canBeTheirs(ride: Transit.Leg, bus: Transit.Arrival, fix: Fix): Boolean {
    val ahead = RideAlong.of(ride, bus.lat to bus.lon, bus.sampleUtc, bus.tripId) - RideAlong.of(ride, fix)
    val far = ON_BUS_M + BUS_FASTEST * abs(bus.sampleUtc - fix.at)
    val can = ahead in (if (bus.sampleUtc <= fix.at) -far..ON_BUS_M else -ON_BUS_M..far)
    val which = ride.tripId to bus.tripId
    if (abs(ahead) <= ON_BUS_M) notTheirs -= which else if (!can && bus.sampleUtc <= fix.at) notTheirs += which
    return can && which !in notTheirs
}

private val notTheirs = java.util.Collections.synchronizedSet(HashSet<Pair<Long, Long>>())

internal fun stopsProgress(
    ride: Transit.Leg,
    stops: Map<Int, Transit.StopInfo>,
    arrival: Transit.Arrival?,
    fix: Fix?,
    now: Long,
): Float {
    val shape = ride.shape
    if (shape.size >= 2) {
        val along = riddenTo(ride, arrival, fix, now)?.along
        if (along != null) {
            var passed = 0
            var prev = 0.0
            var next = Double.NaN
            for (a in stopAlongs(ride) { stops[it]?.point }) {
                if (a == null) continue
                if (a <= along) { passed++; prev = a } else { next = a; break }
            }
            val frac = if (!next.isNaN() && next > prev) ((along - prev) / (next - prev)).toFloat().coerceIn(0f, 1f) else 0f
            return (passed + frac).coerceAtMost(ride.stops.size.toFloat())
        }
    }
    return -1f
}
