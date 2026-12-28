package uk.noammm.kav.ui

import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.KavPlan
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.OnBoard
import uk.noammm.kav.data.Schedules
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ext.KavPlans
import uk.noammm.kav.ext.with
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// A rider who stayed on their train, light rail or bus past their stop: a new route can't start where the phone is, on the
// way between two stops, but at a stop still ahead, when the ride gets there. Its stops and times are its own run's, from
// the timetable on the phone.

// step: the ride's step, and leg its place in the trip's legs; ride: the ride as the rider took it. ahead: the stops it
// still lets riders off at, in order.
internal class StayedOn(val step: Int, val leg: Int, val ride: Transit.Leg, val ahead: List<Ahead>) {
    // stops: those of the run from the rider's own stop (not in it) to this one. at: when the ride gets there, as late as
    // it runs now; planned: the same by the ride's own plan.
    class Ahead(val stops: List<Transit.StopInfo>, val at: Long, val planned: Long) {
        val stop get() = stops.last()
    }
}

// Whether the rider is still on the ride they were to get off, by where they are (fix): on the way its run goes on after
// their stop, about when it's there, moving as a vehicle does or further than they'd have walked. Null when they
// aren't, or when Kav can't tell: no timetable, or a run it doesn't have.
internal fun stayedOn(
    journey: ActiveJourney, current: Int, fix: Fix, now: Long, net: Net? = uk.noammm.kav.Loaded.net, today: LocalDate = Schedules.today(),
): StayedOn? {
    if (net == null || !fix.isFresh(now)) return null
    val steps = journey.steps()
    val k = (current.coerceAtMost(steps.lastIndex) downTo 0).firstOrNull { steps[it] is Step.Ride } ?: return null
    val step = steps[k] as Step.Ride
    val (ride, wait) = boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0)
    val r = journey.resolved
    val run = runOf(net, ride, wait, r, today) ?: return null
    val last = net.tripStart[run.trip + 1] - 1
    if (run.off >= last) return null
    fun at(i: Int) = run.base + net.stDep[i]
    fun away(i: Int) = net.stStop[i].let { metres(fix.lat, fix.lon, net.lat[it], net.lon[it]) }
    fun apart(i: Int) = metres(net.lat[net.stStop[i]], net.lon[net.stStop[i]], net.lat[net.stStop[i + 1]], net.lon[net.stStop[i + 1]])
    // Between which two stops, by how little further than their own distance it is by way of the rider; and when the run is
    // there, by how far between them.
    val train = r.isTrain(ride)
    val between = (run.off until last).mapNotNull { i ->
        val own = apart(i)
        val round = away(i) + away(i + 1) - own
        // Further from the next stop than the one before it is: back the way it came, not on.
        if (round > own * ROUND_SHARE + ROUND_M || away(i + 1) > own + ROUND_M) return@mapNotNull null
        val part = away(i) / max(1.0, away(i) + away(i + 1))
        Triple(i, round, now - (at(i) + (part * (at(i + 1) - at(i))).toLong()))
    }
    // How late it was at the rider's own stop: on the way on, about as late still. Another bus along the same street isn't.
    val late = r.alightAt(ride) - at(run.off)
    val here = between.filter { (i, _, by) -> abs(by - late) <= LATE_S + min((at(i + 1) - at(run.off)) / 2, LATE_MORE_S) }.minByOrNull { it.second } ?: return null
    // On foot from their stop they'd be nowhere near this far by now.
    if (fix.speed < MOVING && away(run.off) <= ON_FOOT * max(60L, now - r.alightAt(ride))) return null
    // Standing at a stop of it, whether still aboard or just off, the route starts there.
    val standing = listOf(here.first, here.first + 1).filter { it > run.off && away(it) <= (if (train) TRAIN_STOP_M else STOP_M) + fix.slack }
        .minByOrNull(::away)?.takeIf { fix.speed < MOVING }
    val first = standing ?: (here.first + 1)
    val stops = (run.off + 1..last).map { i -> net.stStop[i].let(OnBoard.stopInfo(net)) }
    val ahead = (first..last).filter { it == standing || net.letsOff(it) }.map { i ->
        StayedOn.Ahead(stops.subList(0, i - run.off), if (i == standing) now else max(now + 30, at(i) + here.third), ride.arr + at(i) - at(run.off))
    }
    return if (ahead.isEmpty()) null else StayedOn(k, step.legIndex, ride, ahead)
}

// The ride's run in the timetable: its trip, the stop times it's boarded and left at, and where its day's seconds count from.
private class Run(val trip: Int, val off: Int, val base: Long)

private fun runOf(net: Net, ride: Transit.Leg, wait: Transit.Leg?, r: Transit.Resolved, today: LocalDate): Run? {
    val on = r.stop(ride.fromStop)?.ministryCode() ?: return null
    val off = r.stop(ride.toStop)?.ministryCode() ?: return null
    if (KavLive.stopOfCode(net, on) < 0) return null
    val line = r.line(ride.lineId)?.number.orEmpty()
    val train = r.isTrain(ride)
    // By the timetable's own time there, as a plan's is the one expected.
    val due = (ride.nextDeps + wait?.nextDeps.orEmpty()).firstOrNull { it.tripId == ride.tripId && it.staticUtc > 0 }?.staticUtc
    var best: Run? = null
    var nearest = (if (due != null) 90L else RUN_S) + 1
    for (back in 0L..1L) {
        val day = today.minusDays(back)
        val base = Schedules.base(day)
        for (t in net.tripRoute.indices) {
            val route = net.tripRoute[t]
            if (if (train) net.rType[route] != 2 else net.rShort[route] != line || net.rType[route] == 2) continue
            if (!net.runsOn(t, day.dayOfWeek.value % 7)) continue
            val from = net.tripStart[t]
            val to = net.tripStart[t + 1]
            for (b in from until to) {
                if (net.code[net.stStop[b]] != on) continue
                val apart = abs(base + net.stDep[b] - (due ?: ride.dep))
                if (apart >= nearest) continue
                val e = (b + 1 until to).firstOrNull { net.code[net.stStop[it]] == off } ?: continue
                best = Run(t, e, base)
                nearest = apart
            }
        }
    }
    return best
}

// The new route for a rider who stayed on: from whichever stop ahead gets them there first, planned from all of them, a
// few at a time while one further on could still be the best. The journey is the trip with the ride going on to that stop,
// and from where the new route starts.
internal class RidingOn(val journey: ActiveJourney, val from: ReplanFrom, val planned: KavPlan.Planned)

internal fun ridingOn(
    journey: ActiveJourney, on: StayedOn, end: Pair<Double, Double>, routeTypes: List<Int>, stopovers: List<Transit.Place>, planner: String,
    plan: (List<StayedOn.Ahead>) -> List<KavPlan.Planned?> = { some -> planFrom(some, end, routeTypes, stopovers, planner) },
): RidingOn? {
    var best: Pair<StayedOn.Ahead, KavPlan.Planned>? = null
    var arrives = Long.MAX_VALUE
    var walks = Int.MAX_VALUE
    for (some in on.ahead.chunked(KavPlans.STARTS_MOST)) {
        // No stop from here on is reached before the best way so far is there.
        if (some.first().at >= arrives) break
        // One found stays found when asking further on fails.
        val routes = try { plan(some) } catch (e: java.io.IOException) { if (best == null) throw e else break }
        some.zip(routes).forEach { (stop, planned) ->
            val route = planned?.plan?.let { p -> p.laidOut().firstOrNull { !p.isTaxiCard(it) && it.legs.isNotEmpty() } } ?: return@forEach
            val walk = route.legs.filter { it.kind == Transit.LegKind.WALK }.sumOf { it.meters }
            if (route.arr < arrives || route.arr == arrives && walk < walks) { best = stop to planned; arrives = route.arr; walks = walk }
        }
    }
    val (stop, planned) = best ?: return null
    val trip = journey.cutTrip()
    val ride = goingOn(on.ride, stop, journey.resolved)
    val legs = trip.legs.mapIndexed { i, l -> if (i == on.leg) ride else l }
    val r = journey.resolved
    val kept = journey.copy(
        trip = trip.with(legs), cut = null, toLabel = journey.endLabel(), chosen = journey.chosen - on.leg,
        resolved = Transit.Resolved(r.lines, r.stops + stop.stops.associateBy { it.id }, r.routeTypes, r.live, r.shapes, r.pollSecs, r.patterns, r.delays),
    )
    return RidingOn(kept, ReplanFrom(stop.stop.point ?: return null, stop.at, on.leg + 1, on.leg + 1), planned)
}

private fun planFrom(
    some: List<StayedOn.Ahead>, end: Pair<Double, Double>, routeTypes: List<Int>, stopovers: List<Transit.Place>, planner: String,
): List<KavPlan.Planned?> {
    fun one(a: StayedOn.Ahead) = KavPlan.plan(a.stop.lat to a.stop.lon, end, a.at * 1000, Transit.TIME_DEPARTURE, routeTypes, false, stopovers, planner)
    // An extension's planner, and a server from before it could, plan from one place at a time: from the next stop alone.
    val onlyNext = { some.mapIndexed { i, a -> if (i == 0) one(a) else null } }
    if (uk.noammm.kav.ext.Extensions.isAddress(planner)) return onlyNext()
    return try {
        KavPlan.planFrom(some.map { Triple(it.stop.lat, it.stop.lon, it.at) }, end, some.first().at, 'd', routeTypes, planner, stopovers = stopovers)
    } catch (e: java.io.IOException) { onlyNext() }
}

// The ride going on to a stop past its own, by its line's road, else stop to stop.
private fun goingOn(ride: Transit.Leg, to: StayedOn.Ahead, r: Transit.Resolved): Transit.Leg {
    val points = listOfNotNull(r.stop(ride.toStop)?.point ?: ride.shape.lastOrNull()) + to.stops.mapNotNull { it.point }
    val road = KavPlan.routeOf(ride.lineId)?.let { runCatching { KavLive.shape(it) }.getOrNull() }.orEmpty()
    return ride.copy(
        toStop = to.stop.id, stops = ride.stops + to.stops.map { it.id }, arr = to.planned, alternatives = emptyList(), toPlatform = "",
        shape = ride.shape + if (points.size < 2) emptyList() else OnBoard.along(road, points, if (r.isTrain(ride)) TRAIN_STOP_M else STOP_M),
    )
}

// As fast as a vehicle, in metres a second, and the most a rider on foot covers.
private const val MOVING = 5f
private const val ON_FOOT = 2.0
// How far round between two stops a road or a track goes: this share of the way straight between them, and this much.
private const val ROUND_SHARE = 0.35
private const val ROUND_M = 300.0
// How much later or earlier than at the rider's own stop the ride can run on, besides half the time it has gone on since, up to
// LATE_MORE_S.
private const val LATE_S = 180L
private const val LATE_MORE_S = 240L
// How near a stop a rider standing there is; a train's platforms are up to 300 m long.
private const val STOP_M = 100.0
private const val TRAIN_STOP_M = 250.0
// How far a run can be from the time a plan expects it, when the timetable's own time for it isn't known.
private const val RUN_S = 600L
