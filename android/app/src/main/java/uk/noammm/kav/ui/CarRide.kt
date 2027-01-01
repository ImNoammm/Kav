package uk.noammm.kav.ui

import uk.noammm.kav.data.Transit

// A ride in someone's car (Transit.LegKind.CAR) while the trip is under way. A car says nothing of where it is but by the
// phone in it, so everything here goes by the rider's own location on the car's road.

// On the car's road, by a fix as good as any the trip goes by.
internal fun onCarRoad(leg: Transit.Leg, fix: Fix): Boolean =
    leg.shape.size >= 2 && distanceToPath(fix.lat, fix.lon, leg.shape) < CAR_ROAD_M + fix.slack

private const val CAR_ROAD_M = 200.0

internal fun carAlong(leg: Transit.Leg, fix: Fix): Double = roadAlong(leg.shape, leg.dep, fix)

// How far along the road of a car, taxi or bicycle the rider is, going on from where they were last (alongNext).
internal fun roadAlong(shape: List<Pair<Double, Double>>, dep: Long, fix: Fix): Double {
    if (shape.size < 2) return 0.0
    val key = "$dep:${shape.first()}:${shape.last()}"
    return synchronized(lastAlong) {
        alongNext(fix.lat to fix.lon, shape, (lastAlong[key] ?: 0.0) - 30.0, maxOf(15.0, fix.accuracy.toDouble())).also { lastAlong[key] = it }
    }
}

private val lastAlong = HashMap<String, Double>()

// Seconds until the rider gets out of the car. With a fresh fix on its road: the rest of the road at the plan's pace, so a
// car that set out late or stands in traffic gets there later by as much. Its pace so far isn't taken for the rest: streets
// on the way out to a highway are slower than the drive as a whole, and a start some seconds late looked like a slow drive.
// Without one, by the plan's time.
internal fun carLeft(leg: Transit.Leg, fix: Fix?, now: Long): Long {
    val live = fix?.takeIf { it.isFresh(now) && onCarRoad(leg, it) } ?: return (leg.arr - now).coerceAtLeast(0)
    val length = pathLength(leg.shape)
    if (length <= 0.0) return (leg.arr - now).coerceAtLeast(0)
    return ((leg.arr - leg.dep).coerceAtLeast(0) * (1 - carAlong(leg, live).coerceIn(0.0, length) / length)).toLong()
}

internal fun carOffAt(leg: Transit.Leg, fix: Fix?, now: Long): Long = now + carLeft(leg, fix, now)

// The car ride going on to another place: the road behind the rider (from where it started to where the phone is, or
// where it started alone when the phone isn't on the road), then the new road on, under the ride's own start and time,
// so it stays one ride from where the rider got in. next: the new ride, from where the rider is.
internal fun carGoingOn(was: Transit.Leg, next: Transit.Leg, at: Pair<Double, Double>): Transit.Leg {
    val near = was.shape.size >= 2 && distanceToPath(at.first, at.second, was.shape) < OFF_ROUTE_M
    val behind = (if (near) splitPath(was.shape, at.first, at.second).first else was.shape.take(1)) + at
    return next.copy(dep = was.dep, meters = pathLength(behind).toInt() + next.meters, shape = behind + next.shape)
}

// The car ride ended where the rider is now: the road behind them, ending now. For a new route from here that has no car.
internal fun carEndedHere(was: Transit.Leg, at: Pair<Double, Double>, now: Long): Transit.Leg {
    val near = was.shape.size >= 2 && distanceToPath(at.first, at.second, was.shape) < OFF_ROUTE_M
    val behind = (if (near) splitPath(was.shape, at.first, at.second).first else was.shape.take(1)) + at
    return was.copy(arr = now.coerceAtLeast(was.dep), meters = pathLength(behind).toInt(), shape = behind, car = was.car?.copy(place = ""))
}
