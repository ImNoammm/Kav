package uk.noammm.kav.ui

import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.TripAlert
import uk.noammm.kav.followsBus
import uk.noammm.kav.goesBy
import uk.noammm.kav.nextWaited
import uk.noammm.kav.data.KavPlan
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ridesOf
import kotlin.math.abs
import kotlin.math.max
import uk.noammm.kav.ext.with

// A trip under way whose plan no longer works, and a new route from where the rider is. Every rule here decides only
// on what Kav knows for sure: a missing or old fix, or a bus with no live data, decides nothing.
internal enum class Broken { CANCELLED, GONE, LATE_CHANGE, OFF_ROUTE }

// Where a new route starts: a place and the time to leave it (0, now), and how many of the trip's legs stay before it,
// the ride the rider is on and all before it when it starts where that ride ends. done: the legs behind the rider, whose
// stops on the way are passed. riding: where the phone is, so perhaps between two stops with the rider still on a ride past
// their stop (stayedOn).
internal class ReplanFrom(val at: Pair<Double, Double>, val time: Long, val keep: Int, val done: Int, val riding: Boolean = false)

// missed: the ride that can't be taken; riding, the one the rider is on when it's a change. arrive and leaves: when the
// rider gets to the change and when its bus leaves, or a bus gone (GONE) left. next: the next departure there they can
// still take, 0 if none known.
// bus: off the route on a ride, the ride whose bus left its road with the rider on it; otherBus, the rider is on another
// bus while that ride's own goes its way.
internal class Failure(
    val kind: Broken,
    val key: String,
    val from: ReplanFrom,
    val missed: Transit.Leg? = null,
    val arrive: Long = 0,
    val leaves: Long = 0,
    val next: Long = 0,
    val bus: Transit.Leg? = null,
    val otherBus: Boolean = false,
    // The line of the next departure.
    val nextLine: Transit.Leg? = null,
) {
    constructor(kind: Broken, key: String, from: ReplanFrom, missed: Transit.Leg, arrive: Long = 0, leaves: Long = 0, next: Pair<Long, Transit.Leg?>) :
        this(kind, key, from, missed, arrive, leaves, next.first, nextLine = next.second)
}

internal fun retainedFailure(held: Pair<Int, Failure>?, step: Int, failing: Failure?): Pair<Int, Failure>? = when {
    failing?.kind == Broken.OFF_ROUTE -> null
    failing != null -> step to failing
    else -> held?.takeIf { it.first == step && it.second.kind != Broken.OFF_ROUTE }
}

// A bus counts as past the rider's stop this far along its road beyond it, by a report at most BUS_FRESH_S old, on the
// road (ON_ROAD_M), with the rider at least BEHIND_M behind it.
private const val PAST_STOP_M = 200.0
private const val BUS_FRESH_S = 180L
private const val ON_ROAD_M = 100.0
private const val BEHIND_M = 150.0

// A rider no further than this along a train's line from the station is still there: a platform is up to 300 m long.
private const val AT_STATION_M = 250.0

// A change fails when the rider gets to its stop more than this after every bus there that the plan offers has left: a
// bus a minute or two late is no failure.
internal const val CHANGE_LATE_S = 120L

// Whether a bus at a change is still made by a rider there at `ready`, off the ride `from` (in a car, the ride it takes them to).
internal fun changeMade(from: Transit.Leg, dep: Transit.Departure, ready: Long, now: Long, car: Boolean = false): Boolean =
    dep.status != 3 && surelyMade(from, dep.tripId, dep.timeUtc + CHANGE_LATE_S - ready, now, dep.timeUtc - now, car)

// The same by the times alone, with nothing kept of what was said before: for what only lists departures or looks ahead, which
// would change what the warning about the change goes by.
internal fun inTime(dep: Transit.Departure, ready: Long): Boolean = dep.timeUtc + CHANGE_LATE_S >= ready

// When the rider is at the stop of the trip's ride at leg, off the ride before it (off: when that one gets there); 0 for the first.
internal fun readyAt(trip: Transit.Itinerary, leg: Int, off: (Int) -> Long): Long {
    val before = (leg - 1 downTo 0).firstOrNull { trip.legs[it].kind == Transit.LegKind.RIDE } ?: return 0
    return off(before) + walkBetween(trip, before, leg)
}

// Whether a rider makes a bus, spare: the seconds they have over. What was said of it stays until the other is sure: by
// MADE_SURE_S at once, by less once it has lasted MADE_LASTS_S. A bus just made or just missed had the trip's arrival go there
// and back by the time between two buses at every report. ahead: how long until it leaves. Far off, both take a twentieth of that:
// two minutes say nothing of a change an hour and a half away. after: the ride they come off, whose trip has
// the same id every day (MadeBus.dep). A car's rider has to know at once that they're too late.
private fun surelyMade(after: Transit.Leg, bus: Long, spare: Long, now: Long, ahead: Long, car: Boolean): Boolean {
    if (busesMade.size > 200) busesMade.clear()
    val made = spare >= 0
    return busesMade.compute(after.tripId to bus) { _, last ->
        val was = last?.takeIf { abs(it.dep - after.dep) < 43_200 }
        val since = was?.doubtSince ?: now
        if (was == null || made == was.made || abs(spare) >= max(MADE_SURE_S, ahead / 20) || now - since >= max(MADE_LASTS_S, ahead / 20) || car && !made) MadeBus(made, null, after.dep)
        else MadeBus(was.made, since, after.dep)
    }!!.made
}

// doubtSince: when its times began to say the other, null while they don't. dep: when the plan has the ride they come off leave.
internal class MadeBus(val made: Boolean, val doubtSince: Long?, val dep: Long)

internal val busesMade = java.util.concurrent.ConcurrentHashMap<Pair<Long, Long>, MadeBus>()
private const val MADE_SURE_S = 120L
internal const val MADE_LASTS_S = 75L

// Far off the route: this far from everything still ahead in the trip.
internal const val OFF_ROUTE_M = 500.0

// A bus off its road on a ride: the rider on it this far from the ride's road by a sharp fix (OFF_WALK_ACCURACY_M),
// moving at a bus's pace and not a walker's, so the bus took other streets (a 600 in Netanya on 15 Dec 2026 went about
// 500 m from the road Kav drew).
private const val RIDE_OFF_M = 250.0
private const val RIDE_OFF_SPEED = 5f

// Off the route on a walk for sure, for a new route without a tap: OFF_WALK_FIXES sharp fixes off it in a row (each at
// most OFF_WALK_ACCURACY_M off, as the phone says), the first and last OFF_WALK_S apart, none more than OFF_WALK_GAP_S
// after the one before. A rough fix decides nothing; a sharp one on the route starts it over.
private const val OFF_WALK_FIXES = 3
private const val OFF_WALK_S = 15L
private const val OFF_WALK_GAP_S = 60L
private const val OFF_WALK_ACCURACY_M = 50f
// A walk walked again keeps its planned pace, but never quicker than this, seconds a metre: about 24 km/h, quicker than
// anyone runs to a bus (walkSecondsAtPace()).
private const val PACE_FASTEST = 0.15
// And only when it was planned quicker than anyone walks, seconds a metre: about 6.5 km/h, past Kav's own fast walking
// pace (1.6 m/s, server/live.py). Not told by the planner's pace: its walk from here can be slower by the metre for the
// street's own reasons (stairs, a crossing), and a walker would be taken for a runner who makes the bus.
private const val PACE_WALKED = 0.55

// The fixes off the walk in a row: since, the first one's time, 0 with none; last, the last fix looked at.
internal data class OffWalk(val since: Long = 0, val fixes: Int = 0, val last: Long = 0) {
    val sure get() = fixes >= OFF_WALK_FIXES && last - since >= OFF_WALK_S
}

// The watch after a fix. off: the trip's plan fails as off the route by this fix, on a walk.
internal fun offWalk(w: OffWalk, fix: Fix?, off: Boolean, now: Long): OffWalk = when {
    fix == null || !fix.isFresh(now) || fix.at <= w.last || fix.accuracy > OFF_WALK_ACCURACY_M -> w
    !off -> OffWalk(last = fix.at)
    w.fixes == 0 || fix.at - w.last > OFF_WALK_GAP_S -> OffWalk(fix.at, 1, fix.at)
    else -> w.copy(fixes = w.fixes + 1, last = fix.at)
}

// A small detour on a walk: the rider took another street. Off the walk's own path by DETOUR_M more than the fix says it
// may be off (so the sidewalk across the street is still on it), for as many sharp fixes as offWalk() counts, the walk
// follows them: walked again from where they are to where it went, the rest of the trip as it was while its next ride
// can still be made from there. A new walk at most every DETOUR_EVERY_S.
internal const val DETOUR_M = 50.0
internal const val DETOUR_EVERY_S = 30L

internal fun offWalkPath(step: Step, fix: Fix): Boolean =
    step is Step.Walk && distanceToPath(fix.lat, fix.lon, step.leg.shape).let { it != Double.MAX_VALUE && it > DETOUR_M + fix.accuracy }

// The part of a walk walked again: its first run of legs in the street, without the steps inside a station before or
// after it, which stay as they were.
private fun streetLegs(step: Step.Walk, trip: Transit.Itinerary): IntRange? {
    val legs = step.legs.filter { it in trip.legs.indices }
    val first = legs.firstOrNull { !trip.legs[it].pathway } ?: return null
    val end = legs.firstOrNull { it > first && trip.legs[it].pathway } ?: (legs.last() + 1)
    return first until end
}

// Where the walk walked again goes: the end of that part.
internal fun detourTarget(step: Step.Walk, trip: Transit.Itinerary): Pair<Double, Double>? =
    streetLegs(step, trip)?.let { run -> run.reversed().firstNotNullOfOrNull { trip.legs[it].shape.lastOrNull() } }

// The planner's walk from here to there, by the trip's own planner; null when it gives none. Network: call it off the
// main thread.
internal fun walkFromHere(trip: Transit.Itinerary, here: Pair<Double, Double>, to: Pair<Double, Double>, routeTypes: List<Int>): List<Transit.Leg>? {
    val planner = KavPlan.replanAt(trip) ?: return null
    val planned = uk.noammm.kav.data.plannerFor(planner).plan(
        uk.noammm.kav.data.PlanRequest(here, to, 0L, Transit.TIME_DEPARTURE, routeTypes, false, settings = KavPlan.settings))
    return planned.plan.itineraries.firstOrNull { it.legs.isNotEmpty() && it.legs.all { l -> l.kind == Transit.LegKind.WALK } }?.legs
}

// The seconds the planner's walk from here takes at the pace of the walk it replaces, when that walk was planned faster
// than walking (an extension's route laid out at a jog or a run, by "results.add"): a rider who took another
// street keeps the pace they set out at. Never faster than PACE_FASTEST.
internal fun walkSecondsAtPace(walkSeconds: Long, walkMeters: Int, plannedSeconds: Long, plannedMeters: Int): Long {
    if (walkMeters <= 0 || plannedMeters <= 0 || plannedSeconds <= 0) return walkSeconds
    val pace = maxOf(plannedSeconds.toDouble() / plannedMeters, PACE_FASTEST)
    if (pace > PACE_WALKED) return walkSeconds
    return minOf(walkSeconds, Math.round(walkMeters * pace))
}

// The rider's own way since they left a walk's planned one, by the phone's sharp positions, for what's drawn behind them
// once the walk is made anew. Kept only while they're off it, and in the trip alone (Leg.behind).
internal class OwnWay {
    private var walk: List<Pair<Double, Double>> = emptyList()
    private val way = ArrayList<Pair<Double, Double>>()

    fun points(): List<Pair<Double, Double>> = way.toList()

    fun add(step: Step?, fix: Fix) {
        val planned = (step as? Step.Walk)?.leg?.shape.orEmpty()
        if (planned != walk) { walk = planned; way.clear() }
        if (planned.isEmpty() || fix.accuracy > OWN_WAY_ACCURACY_M) return
        val at = fix.lat to fix.lon
        if (distanceToPath(fix.lat, fix.lon, planned) <= OWN_WAY_OFF_M) way.clear()
        if (way.isEmpty() || metres(way.last(), at) >= OWN_WAY_EVERY_M) way.add(at)
    }
}

private const val OWN_WAY_ACCURACY_M = 25f
private const val OWN_WAY_OFF_M = 20.0
private const val OWN_WAY_EVERY_M = 8.0
// Two places further apart than this aren't joined: the line between them would go through houses.
private const val OWN_WAY_GAP_M = 40.0

private fun metres(a: Pair<Double, Double>, b: Pair<Double, Double>) = metres(a.first, a.second, b.first, b.second)

// What is behind a rider who walks on anew from here: what was behind already, of the walk they strayed from (its legs) the
// way to where they left it, and their own way from there (OwnWay), as far as it's known. The walk goes on beginning where it
// began.
internal fun walkedOn(walk: List<Transit.Leg>, here: Pair<Double, Double>?, own: List<Pair<Double, Double>>): List<Transit.Walked> {
    val before = walk.flatMap { it.behind }
    val way = walk.flatMap { it.shape }
    if (here == null || way.isEmpty()) return before
    val left = own.firstOrNull() ?: here
    val planned = if (way.size < 2) way else splitPath(way, left.first, left.second).first
    val pieces = arrayListOf(arrayListOf(planned.last()))
    for (p in own + here) if (metres(pieces.last().last(), p) <= OWN_WAY_GAP_M) pieces.last().add(p) else pieces.add(arrayListOf(p))
    return before + Transit.Walked(planned) + pieces.filter { pathLength(it) > 0 }.map { Transit.Walked(it, own = true) }
}

// When the walk that begins with this leg of the trip began: the trip's first, when the rider set out (ActiveJourney.setOut),
// which may be long before the plan had them to.
private fun walkBegan(leg: Transit.Leg, index: Int, setOut: Long): Long =
    if (leg.began > 0) leg.began else if (index == 0 && setOut > 0) setOut else leg.dep

// The trip with its walk's street part walked from here, leaving now: the planner's walk as one leg in its place, and
// empty legs at its end for the rest of the legs it had, so every leg after it keeps its place (the lines chosen, the
// alerts given). The legs after it in the walk, and the wait after the walk, move with its new end; the trip's own end
// too when the walk ends it. The walk from here keeps the pace of the part it replaces (walkSecondsAtPace()).
internal fun followedWalk(trip: Transit.Itinerary, step: Step.Walk, walk: List<Transit.Leg>, now: Long, own: List<Pair<Double, Double>> = emptyList(), setOut: Long = 0): Transit.Itinerary? {
    val run = streetLegs(step, trip) ?: return null
    if (walk.isEmpty() || walk.any { it.kind != Transit.LegKind.WALK }) return null
    val to = detourTarget(step, trip) ?: return null
    val arrive = now + walkSecondsAtPace(
        walk.sumOf { (it.arr - it.dep).coerceAtLeast(0) }, walk.sumOf { it.meters },
        run.sumOf { (trip.legs[it].arr - trip.legs[it].dep).coerceAtLeast(0) }, run.sumOf { trip.legs[it].meters },
    )
    val first = trip.legs[run.first]
    val last = trip.legs[run.last]
    val walked = Transit.Leg(
        Transit.LegKind.WALK, dep = now, arr = arrive, toStop = last.toStop, meters = walk.sumOf { it.meters },
        shape = walk.flatMap { it.shape }, turns = walk.flatMap { it.turns }, visit = first.visit,
        insideMeters = walk.sumOf { it.insideMeters }, insideSeconds = walk.sumOf { it.insideSeconds },
        behind = walkedOn(run.map { trip.legs[it] }, walk.firstNotNullOfOrNull { it.shape.firstOrNull() }, own),
        began = walkBegan(first, run.first, setOut),
    )
    val shift = arrive - last.arr
    val end = step.legs.last
    val legs = trip.legs.mapIndexed { i, l ->
        when {
            i == run.first -> walked
            i in run -> Transit.Leg(Transit.LegKind.WALK, dep = arrive, arr = arrive, toStop = last.toStop)
            i in run.last + 1..end -> l.copy(dep = l.dep + shift, arr = l.arr + shift)
            else -> l
        }
    }.toMutableList()
    val there = legs[end].arr
    for (i in end + 1 until legs.size) {
        if (legs[i].kind != Transit.LegKind.WAIT) break
        legs[i] = legs[i].copy(dep = minOf(there, legs[i].arr))
    }
    return Transit.Itinerary(
        trip.guid, trip.group, legs, trip.dep, if (end == trip.legs.lastIndex) there else trip.arr, trip.fare, trip.currency,
        trip.co2g, trip.accessible, trip.tags, trip.section, trip.sectionId, trip.singleFares, trip.provider, trip.policy,
    )
}

// A detour followed: the trip on with the walk from here, or, when the walk's next ride can't be made from here, the
// rider asked whether to plan a new route.
internal sealed interface Detour {
    class Follow(val trip: Transit.Itinerary) : Detour
    class Ask(val failure: Failure) : Detour
}

// The walk the rider is on (step `at`), walked from here by the planner's walk: null when it can't take its place. The
// ride after it is made when one of its lines leaves no more than CHANGE_LATE_S before the rider gets to it, as for a
// change.
internal fun detour(
    trip: Transit.Itinerary, steps: List<Step>, at: Int, walk: List<Transit.Leg>, here: Pair<Double, Double>,
    r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, own: List<Pair<Double, Double>> = emptyList(), setOut: Long = 0,
): Detour? {
    val step = steps.getOrNull(at) as? Step.Walk ?: return null
    val next = followedWalk(trip, step, walk, now, own, setOut) ?: return null
    val after = buildSteps(next, "", "")
    if (after.size != steps.size) return null
    val arrive = (after[at] as? Step.Walk)?.leg?.arr ?: return null
    val ride = step.toRide ?: return Detour.Follow(next)
    val options = Transit.boardingOptions(ride, step.toWait)
    if (options.any { (o, w) -> departureOf(o, w, r, now).let { it.status != 3 && it.timeUtc + CHANGE_LATE_S >= arrive } }) {
        return Detour.Follow(next)
    }
    val (missed, wait) = boardingChoice(ride, step.toWait, chosen[step.toLeg] ?: 0)
    return Detour.Ask(Failure(Broken.OFF_ROUTE, "aside-$at", ReplanFrom(here, 0, legsKept(step, trip), legsDone(step, trip)),
        missed, arrive, departureOf(missed, wait, r, now).timeUtc, nextDeparture(options, r, now, arrive - CHANGE_LATE_S)))
}

// In a car: the ride the rider gets out for is cancelled, or leaves before the car gets there (CHANGE_LATE_S, as for a
// change, by carOffAt()), or the car is far from its road, on another or past the place. Where the rider is says it, so
// nothing is said without a fresh fix; only a cancelled ride needs no place. A new route starts where the rider is, in
// place of the car ride (replanned()).
private fun carFailure(
    step: Step.Car, steps: List<Step>, at: Int, trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, live: Fix?, now: Long,
): Failure? {
    val waiting = waitedFor(steps, at)
    if (live == null) {
        val (ride, wait) = waiting?.let { choice(it, chosen) } ?: return null
        val from = ReplanFrom(step.leg.shape.firstOrNull() ?: return null, 0, step.legIndex, step.legIndex)
        if (departureOf(ride, wait, r, now).status != 3) return null
        return Failure(Broken.CANCELLED, "cancelled-${waiting.legIndex}-${ride.tripId}", from, ride,
            next = nextDeparture(Transit.boardingOptions(waiting.ride, waiting.wait), r, now, step.leg.arr, ride.tripId))
    }
    val from = ReplanFrom(live.lat to live.lon, 0, step.legIndex, step.legIndex)
    if (distanceToPath(live.lat, live.lon, step.leg.shape) > OFF_ROUTE_M + 3 * live.slack)
        return Failure(Broken.OFF_ROUTE, "off-$at", from)
    if (waiting == null) return null
    val (ride, wait) = choice(waiting, chosen)
    val ready = carOffAt(step.leg, live, now) + walkBetween(trip, step.legIndex, waiting.legIndex)
    val options = Transit.boardingOptions(waiting.ride, waiting.wait)
    val own = departureOf(ride, wait, r, now)
    if (own.status == 3) return Failure(Broken.CANCELLED, "cancelled-${waiting.legIndex}-${ride.tripId}", from, ride,
        next = nextDeparture(options, r, now, ready, ride.tripId))
    if (options.any { (o, w) -> changeMade(ride, departureOf(o, w, r, now), ready, now, car = true) }) return null
    return Failure(Broken.LATE_CHANGE, "late-${waiting.legIndex}-${ride.tripId}", from, ride, ready, own.timeUtc,
        nextDeparture(options, r, now, ready))
}

private fun choice(step: Step.Wait, chosen: Map<Int, Int>) = boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0)

private fun departureOf(ride: Transit.Leg, wait: Transit.Leg?, r: Transit.Resolved, now: Long) =
    r.tripDepartures(ride, wait, now).firstOrNull { it.tripId == ride.tripId } ?: Transit.Departure(ride.tripId, ride.dep)

// The soonest departure from `from` on of any of the lines and its line, not the bus missed nor a cancelled one; 0 if none known.
private fun nextDeparture(options: List<Pair<Transit.Leg, Transit.Leg?>>, r: Transit.Resolved, now: Long, from: Long, except: Long = 0L): Pair<Long, Transit.Leg?> =
    options.flatMap { (o, w) -> r.tripDepartures(o, w, now).map { it to o } }
        .filter { (d, _) -> d.tripId != except && d.status != 3 && d.timeUtc >= from }
        .minByOrNull { it.first.timeUtc }?.let { (d, o) -> d.timeUtc to o } ?: (0L to null)

// The plan's own walk from one ride to the next.
internal fun walkBetween(trip: Transit.Itinerary, from: Int, to: Int): Long {
    val after = (from + 1).coerceIn(0, trip.legs.size)
    return trip.legs.subList(after, to.coerceIn(after, trip.legs.size)).filter { it.kind == Transit.LegKind.WALK }.sumOf { it.arr - it.dep }
}

// The leg a walk goes to: its ride, or with none the leg after the walk (on from a stop on the way, or the trip's end).
private fun walkedTo(step: Step.Walk, trip: Transit.Itinerary): Int =
    step.toLeg.takeIf { it >= 0 } ?: if (step.legs.isEmpty()) trip.legs.size else step.legs.last + 1

// The legs behind a rider on this step.
private fun legsDone(step: Step, trip: Transit.Itinerary): Int = when (step) {
    is Step.Walk -> walkedTo(step, trip)
    is Step.Wait -> step.legIndex
    is Step.Ride -> step.legIndex + 1
    is Step.Taxi -> trip.legs.indexOfFirst { it === step.leg } + 1
    is Step.Cycle -> trip.legs.indexOfFirst { it === step.leg } + 1
    is Step.Car -> step.legIndex + 1
    is Step.Start -> 0
    is Step.Arrive -> trip.legs.size
}

// The legs a new route from where the rider is keeps before it, at their places: those of the steps behind them and the
// ride they're on, without the walk and wait that brought them to where they stand.
private fun legsKept(step: Step, trip: Transit.Itinerary): Int {
    val legs = trip.legs
    var n = when (step) {
        is Step.Walk -> walkedTo(step, trip)
        is Step.Wait -> step.legIndex
        is Step.Ride -> step.legIndex + 1
        is Step.Taxi -> legs.indexOfFirst { it === step.leg } + 1
        is Step.Cycle -> legs.indexOfFirst { it === step.leg } + 1
        is Step.Car -> step.legIndex + 1
        is Step.Start -> 0
        is Step.Arrive -> legs.size
    }.coerceIn(0, legs.size)
    while (n > 0 && legs[n - 1].kind.let { it == Transit.LegKind.WALK || it == Transit.LegKind.WAIT }) n--
    return n
}

// The plan's bus has gone past the rider's stop without them: it was reported, lately and on its road, well past the
// stop, and the rider's own fix, taken no earlier than that report, has them well behind it. A bus doesn't go back,
// so at that fix it was ahead of them: they aren't on it. The stop's own listing of the bus vetoes this, but only
// while it's at least as fresh as that report: an older one is the feed's memory of the bus being there, which can
// linger long after it left. One that still has the bus due later than now always vetoes: a bus on its way to the stop
// along a street its road comes back by, round a loop, is near that later stretch and looks past the stop.
// A train never by its place: that is where its times put it (Kav's server), which runs on from a station while the
// train may still stand there. It has gone TRAIN_LEFT_S after the time it leaves (trainLeaves), known while a stop of
// the ride has a live time for it, with the rider not on their way along the line.
internal fun busGone(ride: Transit.Leg, r: Transit.Resolved, rider: Fix, now: Long): Boolean {
    if (r.isTrain(ride)) {
        return ride.stops.any { (r.live[Transit.ArrivalKey(it, ride.tripId)]?.rtUtc ?: 0L) > 0 } && ride.shape.size >= 2 &&
            now > r.trainLeaves(ride) + Transit.TRAIN_LEFT_S && rider.speed < RIDE_OFF_SPEED &&
            alongPath(rider.lat, rider.lon, ride.shape) <= AT_STATION_M + 3 * rider.slack
    }
    val shape = ride.shape
    if (shape.size < 2) return false
    val bus = busOn(ride, r, ride.tripId)?.takeIf { now - it.sampleUtc <= BUS_FRESH_S && rider.at >= it.sampleUtc } ?: return false
    val atStop = r.live[Transit.ArrivalKey(ride.fromStop, ride.tripId)]
    if (atStop != null && (atStop.sampleUtc >= bus.sampleUtc || atStop.rtUtc > now)) return false
    if (distanceToPath(bus.lat, bus.lon, shape) > ON_ROAD_M) return false
    val ahead = alongPath(bus.lat, bus.lon, shape)
    return ahead >= PAST_STOP_M && alongPath(rider.lat, rider.lon, shape) + BEHIND_M + 3 * rider.slack < ahead
}

// The ride walked to or waited for, before any ride.
private fun waitedFor(steps: List<Step>, at: Int): Step.Wait? =
    steps.drop(at).takeWhile { it !is Step.Ride }.firstOrNull { it is Step.Wait } as? Step.Wait

// The ride waited for that has gone without the rider, by its trip; 0 for none. What shows a bus gone (busGone) lasts
// only while that bus still reports, so a ride once seen gone (was) stays so for as long as the trip waits for it.
internal fun rideGone(
    was: Long, steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix?, now: Long,
): Long {
    if (steps.isEmpty()) return 0L
    val at = current.coerceIn(0, steps.lastIndex)
    if (steps[at] is Step.Start || steps[at] is Step.Arrive) return 0L
    val ride = waitedFor(steps, at)?.let { choice(it, chosen).first } ?: return 0L
    if (was != 0L && ride.tripId == was) return was
    val live = fix?.takeIf { it.isFresh(now) } ?: return 0L
    return if (busGone(ride, r, live, now)) ride.tripId else 0L
}

// When a rider on the walk to the stop of the ride waited for gets there, at the plan's pace over what is left of the
// walk (all of it with no fix); now at the stop. Null on any other step: nothing says when they would be there.
private fun reachStop(step: Step, waiting: Step.Wait, fix: Fix?, now: Long): Long? {
    if (step === waiting) return now
    val walk = (step as? Step.Walk)?.takeIf { it.toLeg == waiting.legIndex }?.leg ?: return null
    return walkEnds(walk, fix, now)
}

// Whether a rider on the walk makes a bus: at the plan's pace, only by hurrying (HURRY_PACE), or not even so.
internal enum class Made { IN_TIME, HURRY, MISSED }

// The bus a rider on the walk to its stop is told of: the one its wait counts to (nextWaited), made or not. One that hasn't
// left is never passed over for a later one: a rider told of a bus in 14 minutes slows down, and misses the one that
// comes early (31 Dec 2026). made: known only by a sharp fix on the walk taken just now; without it, only the bus. spare: the
// seconds between getting to the stop and its leaving, for one made at the plan's pace, known only by a live time, as a
// minute's mistake has someone miss a bus. then: with that bus not made so, the one after it.
internal class WalkBus(
    val ride: Transit.Leg, val dep: Transit.Departure, val spare: Long? = null, val made: Made? = null, val then: WalkBus? = null,
) {
    val tight get() = spare != null && spare < 60
    fun due(now: Long) = dep.status != 3 && dep.timeUtc >= now - 60
}

// A walk can be hurried up to this many times the plan's pace.
private const val HURRY_PACE = 2

// reach: when the rider gets to the stop at the plan's pace.
private fun madeOf(at: Long, reach: Long, now: Long, by: Long = hurried(reach, now)): Made = when {
    at >= reach -> Made.IN_TIME
    at >= by -> Made.HURRY
    else -> Made.MISSED
}

internal fun hurried(reach: Long, now: Long): Long = now + (reach - now) / HURRY_PACE

// The bus the rider is on the way to at a step: the walk's own, and before setting out the one the time to leave is for.
internal fun nextBus(steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix?, now: Long, gone: Long): WalkBus? =
    when (val step = steps.getOrNull(current)) {
        is Step.Walk -> walkBus(step, r, chosen, fix, now, gone)
        is Step.Start -> step.leave?.let { startBus(it, r, chosen, now, gone) }
        else -> null
    }?.takeIf { it.due(now) }

// Before setting out: the bus the time to leave is for, and the trip's own first while it hasn't left, though the walk to its
// stop doesn't make it at the plan's pace any more.
internal fun startBus(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, gone: Long): WalkBus {
    val (ride, at) = boarding(p, r, chosen, now)
    val wait = Transit.boardingOptions(p.ride, p.wait).firstOrNull { it.first == ride }?.second
    val next = WalkBus(ride, r.tripDepartures(ride, wait, now).firstOrNull { it.timeUtc == at } ?: Transit.Departure(ride.tripId, at),
        made = madeOf(at, now + p.walkS, now))
    val (own, ownWait) = boardingChoice(p.ride, p.wait, chosen[p.legIndex] ?: 0)
    val first = r.tripDepartures(own, ownWait, now)
        .firstOrNull { it.tripId == own.tripId && (gone == 0L || it.tripId != gone) && it.status != 3 && it.timeUtc < at && r.stillDue(own, it, now) } ?: return next
    // The time to leave has gone on to the next one (boarding), so this one is hurried for from its very last second on.
    return WalkBus(own, first, made = madeOf(first.timeUtc - 1, now + p.walkS, now), then = next)
}

private const val WALK_FIX_S = 30L

// When the earliest bus leaves that a rider on a walk still makes, by when they get to its stop (walkReach): by hurrying, and at
// a change, as on board (changeArrival), and for a train, which stands a while, up to CHANGE_LATE_S late. The walk's card and the
// trip's arrival both go by it.
internal fun walkMakes(step: Step.Walk, reach: Long, now: Long, train: Boolean): Long =
    minOf(hurried(reach, now), reach - if (train || step.legs.first > 0) CHANGE_LATE_S else 0L)

// When a rider on a walk gets to its stop at the plan's pace, while what is left of it is known (WalkDistance); else null.
internal fun walkReach(step: Step.Walk, fix: Fix?, now: Long): Long? =
    fix?.takeIf { it.isFresh(now) && WalkAlong.of(step.leg).remaining(it) != null }?.let { walkEnds(step.leg, it, now) }

internal fun walkBus(step: Step.Walk, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix?, now: Long, gone: Long): WalkBus? {
    val planned = step.toRide ?: return null
    val pick = chosen[step.toLeg]
    val all = Transit.boardingOptions(planned, step.toWait)
    val own = boardingChoice(planned, step.toWait, pick ?: 0)
    val reach = walkReach(step, fix, now)
    fun soonest(lines: List<Pair<Transit.Leg, Transit.Leg?>>, after: Long) = lines
        .flatMap { (o, w) -> r.tripDepartures(o, w, now).map { o to it } }
        .filter { (o, d) -> d.status != 3 && (gone == 0L || d.tripId != gone) && r.stillDue(o, d, now) && d.timeUtc > after }
        .minByOrNull { it.second.timeUtc }
    // Another line's when it leaves sooner and gets there no later, as at the stop (nextWaited).
    fun next(after: Long) = soonest(listOf(own), after)?.let { mine ->
        if (pick != null) mine else uk.noammm.kav.soonerLine(own.first, mine.second, all, r, now, gone, after) ?: mine
    } ?: if (pick != null) null else soonest(all, after)
    val waited = uk.noammm.kav.nextWaited(own.first, own.second, r, now, gone, all, pick != null, walking = true)
    val (ride, dep) = (if (waited.status == 3) next(0) else null)
        ?: ((listOf(own) + all).firstOrNull { (o, w) -> o.tripId == waited.tripId || r.tripDepartures(o, w, now).any { it.tripId == waited.tripId } }?.first ?: own.first) to waited
    if (reach == null) return WalkBus(ride, dep)
    val by = walkMakes(step, reach, now, r.isTrain(own.first))
    val made = madeOf(dep.timeUtc, reach, now, by)
    // A place no longer a moment old says no more than that it is made: not to hurry, to someone who has walked on since.
    if (made != Made.MISSED && now - fix!!.at > WALK_FIX_S) return WalkBus(ride, dep)
    if (made == Made.IN_TIME) return WalkBus(ride, dep, if (dep.live) dep.timeUtc - reach else null, made)
    // The one after it that is made, by hurrying too: between the two may be one that isn't.
    val then = next(maxOf(dep.timeUtc, by - 1)) ?: next(dep.timeUtc)
    return WalkBus(ride, dep, made = made, then = then?.let { (o, d) -> WalkBus(o, d, made = madeOf(d.timeUtc, reach, now, by)) })
}

// When a rider on a walk gets to its end, at the plan's pace over what is left of it (all of it with no fix). Off it, as it was
// when they were last seen on it: by the nearest part of the walk it went minutes down and up again.
internal fun walkEnds(walk: Transit.Leg, fix: Fix?, now: Long): Long {
    val whole = (walk.arr - walk.dep).coerceAtLeast(0)
    val length = if (walk.shape.size >= 2) pathLength(walk.shape) else 0.0
    if (fix == null || length <= 0) return now + whole
    val walked = WalkAlong.of(walk)
    walked.remaining(fix)
    if (walked.begun) return maxOf(now, (if (walked.seenAt >= fix.at) now else walked.seenAt) + (walked.left / length * whole).toLong())
    return now + ((1 - alongPath(fix.lat, fix.lon, walk.shape) / length).coerceIn(0.0, 1.0) * whole).toLong()
}

// With no change after a missed ride, the next bus is good enough when it gets there at most this much after the plan's, or
// when it is about to come: no new route beats a bus that is already there.
private const val GOOD_TIME_S = 600L
private const val NEXT_HERE_S = 180L

// next: when it leaves; inTime: within GOOD_TIME_S, or in time for the change.
internal class Kept(val next: Long, val inTime: Boolean)

// A missed ride (gone, its trip) whose plan goes on as it was with the next departure at the same stop: that
// departure, null when there is none. It is the soonest of any line the plan offers there, from when the rider can
// be at the stop, and it gets them to the change after the ride, by its own live time there or else the time its
// line's ride takes in the plan, with CHANGE_LATE_S to spare before a bus the plan offers at the change leaves. A change
// fails only when it is missed by more than CHANGE_LATE_S; saying nothing has to be as sure the other way.
internal fun keptOnNext(
    steps: List<Step>, at: Int, waiting: Step.Wait, trip: Transit.Itinerary, r: Transit.Resolved, fix: Fix?, now: Long, gone: Long,
): Kept? {
    val rideStep = steps.getOrNull(steps.indexOf(waiting) + 1) as? Step.Ride ?: return null
    // At the stop the next one is still there for a minute past its time, as the wait card has it.
    val reach = reachStop(steps[at], waiting, fix, now)?.let { if (steps[at] === waiting) it - 59 else it } ?: return null
    val (option, next) = Transit.boardingOptions(waiting.ride, waiting.wait)
        .flatMap { (o, w) -> r.tripDepartures(o, w, now).map { o to it } }
        .filter { (_, d) -> d.tripId != gone && d.status != 3 && d.timeUtc >= reach }
        .minByOrNull { it.second.timeUtc } ?: return null
    val arrive = r.live[Transit.ArrivalKey(option.toStop, next.tripId)]?.rtUtc?.takeIf { it > 0 }
        ?: (next.timeUtc + (option.arr - option.dep))
    val change = rideStep.change ?: return (arrive - waiting.ride.arr <= GOOD_TIME_S).let { inTime ->
        if (inTime || next.timeUtc - now <= NEXT_HERE_S) Kept(next.timeUtc, inTime) else null
    }
    val ready = arrive + walkBetween(trip, rideStep.legIndex, change.legIndex)
    val made = Transit.boardingOptions(change.ride, change.wait).any { (o, w) ->
        departureOf(o, w, r, now).let { it.status != 3 && it.timeUtc - CHANGE_LATE_S >= ready }
    }
    return if (made) Kept(next.timeUtc, true) else null
}

// A missed ride the plan goes on without, for the wait card: its step, and the card's one line about it. Null when no
// ride is known gone, or its plan doesn't go on as it was (planFailure says that).
internal class MissedKept(val step: Int, val line: String)

internal fun missedKept(
    steps: List<Step>, current: Int, trip: Transit.Itinerary, r: Transit.Resolved, fix: Fix?, now: Long, gone: Long,
): MissedKept? {
    if (gone == 0L || steps.isEmpty()) return null
    val at = current.coerceIn(0, steps.lastIndex)
    val waiting = waitedFor(steps, at) ?: return null
    val kept = keptOnNext(steps, at, waiting, trip, r, fix?.takeIf { it.isFresh(now) }, now, gone) ?: return null
    val i = steps.indexOf(waiting)
    return MissedKept(i, when {
        (steps.getOrNull(i + 1) as? Step.Ride)?.change != null -> T("The next one still makes your change", "גם ביציאה הבאה תספיקו להחליף")
        kept.inTime -> T("The next one still gets you there in time", "גם ביציאה הבאה תגיעו בזמן")
        // Later than that, only that theirs has gone: the card has the next one's own time.
        else -> goneTitle(waiting.ride.options.firstOrNull { it.tripId == gone } ?: waiting.ride, r)
    })
}

// Whether the trip's plan has stopped working, and where a new route would start: null while it works, or while Kav
// can't tell. Nothing is decided before the trip sets out.
internal fun planFailure(
    steps: List<Step>, current: Int, trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix?, now: Long,
    // The ride waited for already known to have gone (rideGone), by its trip; 0 for none.
    gone: Long = 0L,
): Failure? {
    // A followed bus is no route to plan again. Nor is a plan judged by its own times while its live ones are still asked for.
    if (steps.isEmpty() || trip.followsBus || r.unasked && KavPlan.refreshes(trip)) return null
    val at = current.coerceIn(0, steps.lastIndex)
    val step = steps[at]
    if (step is Step.Start || step is Step.Arrive) return null
    val live = fix?.takeIf { it.isFresh(now) }
    if (step is Step.Car) return carFailure(step, steps, at, trip, r, chosen, live, now)
    val done = legsDone(step, trip)
    val keep = legsKept(step, trip)
    // The ride walked to or waited for, before any ride; or the ride the rider is on.
    val waiting = steps.drop(at).takeWhile { it !is Step.Ride }.firstOrNull { it is Step.Wait } as? Step.Wait
    val riding = step as? Step.Ride
    val fromHere = (live?.let { it.lat to it.lon } ?: waiting?.let { r.stop(choice(it, chosen).first.fromStop)?.point })
        ?.let { ReplanFrom(it, 0, keep, done, riding = live != null) }
    // On a ride, a new route starts where it ends, as the bus gets there, behind it.
    fun fromChange(ride: Transit.Leg, arrive: Long) = (r.stop(ride.toStop)?.point ?: ride.shape.lastOrNull())
        ?.let { ReplanFrom(it, max(now, arrive), riding!!.legIndex + 1, riding.legIndex + 1) }
    fun ridden() = riding?.let { boardingChoice(it.ride, it.wait, chosen[it.legIndex] ?: 0).first }
    fun arrival(ride: Transit.Leg) = if (riding != null)
        rideTimes(ride, r, riderTrip(ride, r, live, now), r.stops, live, now).lastOrNull()?.utc ?: r.alightAt(ride)
        else rideTimes(ride, r, ride.tripId, r.stops, null, now).lastOrNull()?.utc ?: r.alightAt(ride)

    // The next ride to board is cancelled.
    (waiting ?: riding?.change)?.let { board ->
        val (ride, wait) = choice(board, chosen)
        if (departureOf(ride, wait, r, now).status == 3) {
            val from = (if (riding != null) fromChange(ridden()!!, arrival(ridden()!!)) else fromHere) ?: return null
            return Failure(Broken.CANCELLED, "cancelled-${board.legIndex}-${ride.tripId}", from, ride,
                next = nextDeparture(Transit.boardingOptions(board.ride, board.wait), r, now, now, ride.tripId))
        }
    }

    // Its bus has gone by without the rider, as seen now or before (gone). While the plan goes on as it was with the
    // next departure at the same stop (keptOnNext) nothing is wrong, and the wait card says so (missedKept).
    var kept = false
    if (waiting != null) {
        val (ride, _) = choice(waiting, chosen)
        if (gone != 0L && ride.tripId == gone || live != null && busGone(ride, r, live, now)) {
            kept = keptOnNext(steps, at, waiting, trip, r, live, now, ride.tripId) != null
            if (!kept) return Failure(Broken.GONE, "gone-${waiting.legIndex}-${ride.tripId}", fromHere ?: return null, ride,
                leaves = minOf(now, departureOf(ride, waiting.wait, r, now).timeUtc),
                next = nextDeparture(Transit.boardingOptions(waiting.ride, waiting.wait), r, now, now, ride.tripId))
        }
    }

    // The change after the ride ridden, or after the one walked to or waited for, can't be made: its bus gets there more
    // than CHANGE_LATE_S after every bus the plan offers there has left.
    // Not after a missed ride the plan goes on without: that was judged by the bus the rider can still take, not by
    // the one that went.
    val rideStep = riding ?: waiting?.takeIf { !kept }?.let { steps.getOrNull(steps.indexOf(it) + 1) as? Step.Ride }
    val change = rideStep?.change
    if (rideStep != null && change != null) {
        val ride = boardingChoice(rideStep.ride, rideStep.wait, chosen[rideStep.legIndex] ?: 0).first
        // Another line the trip goes by at the stop (goesBy) that makes the change is no failure.
        val sooner = waiting?.let { w ->
            goesBy(steps, at, r, chosen, now, gone).takeIf { it != chosen }?.let { by -> choice(w, by).first }?.let { line ->
                nextWaited(ride, choice(w, chosen).second, r, now, gone, Transit.boardingOptions(w.ride, w.wait), w.legIndex in chosen, step is Step.Walk).timeUtc + (line.arr - line.dep)
            }
        }
        val arrive = arrival(ride).let { if (sooner == null) it else minOf(it, sooner) }
        val ready = arrive + walkBetween(trip, rideStep.legIndex, change.legIndex)
        val options = Transit.boardingOptions(change.ride, change.wait)
        if (options.none { (o, w) -> changeMade(ride, departureOf(o, w, r, now), ready, now) }) {
            val from = (if (riding != null) fromChange(ride, arrive) else fromHere) ?: return null
            val (next, nextWait) = choice(change, chosen)
            return Failure(Broken.LATE_CHANGE, "late-${change.legIndex}-${next.tripId}", from, next, arrive,
                departureOf(next, nextWait, r, now).timeUtc, nextDeparture(options, r, now, ready))
        }
    }

    // On a bus, the bus off its road (RIDE_OFF_M). Not beyond the ride's end: the bus went on past the rider's stop
    // along its own road, which the ride's road doesn't have. Nor on a ride with no road of its own, drawn stop to stop
    // (KavPlan, OnBoard.along: no more points than stops): the streets between its stops can be farther than that from
    // the straight line.
    if (live != null && riding != null && live.accuracy <= OFF_WALK_ACCURACY_M && live.speed >= RIDE_OFF_SPEED) {
        val ride = ridden()!!
        if (legMode(ride, r) == Mode.BUS && ride.shape.size > ride.stops.size &&
            distanceToPath(live.lat, live.lon, ride.shape) > RIDE_OFF_M + 3 * live.slack &&
            alongPath(live.lat, live.lon, ride.shape) < pathLength(ride.shape) - 1.0) {
            val from = ReplanFrom(live.lat to live.lon, 0, keep, done)
            // The ride's own bus reported fresh on its road: the rider is on another bus once it's farther from them than
            // its report's age at their pace explains (a 608 taken for the 600 at the stop both serve, 15 Dec 2026).
            // Nearer, its next report decides.
            val own = busOn(ride, r, ride.tripId)?.takeIf {
                freshnessOf(it.sampleUtc, now) == Freshness.LIVE && distanceToPath(it.lat, it.lon, ride.shape) <= RIDE_OFF_M
            } ?: return Failure(Broken.OFF_ROUTE, "off-$at", from, bus = ride)
            val lag = live.speed * (now - own.sampleUtc).coerceAtLeast(0)
            return if (metres(live.lat, live.lon, own.lat, own.lon) > lag + NEAR_BUS_M + 3 * live.slack)
                Failure(Broken.OFF_ROUTE, "off-$at", from, bus = ride, otherBus = true) else null
        }
    }

    // Far from everything still ahead in the trip, and from the step before it.
    if (live != null && at > 0) {
        val ahead = steps.drop(at - 1).flatMap { s ->
            when (s) {
                is Step.Walk -> listOf(s.leg.shape)
                is Step.Wait -> listOfNotNull(stepTarget(s, r, chosen)?.let(::listOf))
                is Step.Ride -> listOf(boardingChoice(s.ride, s.wait, chosen[s.legIndex] ?: 0).first.shape)
                is Step.Taxi -> listOf(s.leg.shape)
                is Step.Cycle -> listOf(s.leg.shape)
                is Step.Car -> listOf(s.leg.shape)
                is Step.Arrive -> listOf(s.focus.takeLast(1))
                is Step.Start -> emptyList()
            }
        }.filter { it.isNotEmpty() }
        if (ahead.isNotEmpty() && ahead.all { distanceToPath(live.lat, live.lon, it) > OFF_ROUTE_M + 3 * live.slack }) {
            return Failure(Broken.OFF_ROUTE, "off-$at", ReplanFrom(live.lat to live.lon, 0, keep, done, riding = true))
        }
    }
    return null
}

// A ride's name, "Bus 7", kept whole: a line break never falls inside it.
internal fun rideName(ride: Transit.Leg, r: Transit.Resolved): String {
    val number = numberSaid(ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() })
    val mode = modeName(legMode(ride, r))
    return (if (number.isBlank()) mode else "$mode $number").replace(' ', '\u00A0')
}

// A bus gone without the rider, as every place says it.
internal fun goneTitle(ride: Transit.Leg, r: Transit.Resolved): String {
    val line = rideName(ride, r)
    return T("$line has left", if (feminine(legMode(ride, r))) "$line כבר יצאה" else "$line כבר יצא")
}

internal fun failureTitle(f: Failure, r: Transit.Resolved): String {
    val line = f.missed?.let { rideName(it, r) }.orEmpty()
    val she = f.missed?.let { feminine(legMode(it, r)) } == true
    return when (f.kind) {
        Broken.CANCELLED -> T("$line is canceled", if (she) "$line מבוטלת" else "$line מבוטל")
        Broken.GONE -> f.missed?.let { goneTitle(it, r) }.orEmpty()
        Broken.LATE_CHANGE -> T("This connection won't work", "לא תספיקו להחליף")
        Broken.OFF_ROUTE -> f.bus?.let { rideName(it, r) }?.let {
            if (f.otherBus) T("You're not on $it", "אתם לא ב$it") else T("$it left its route", "$it יצא מהמסלול")
        }
            ?: T("You're off the route", "יצאתם מהמסלול")
    }
}

// What went wrong in a line: when the rider gets to the change and when its bus leaves, and the next departure there.
internal fun failureText(f: Failure, r: Transit.Resolved, now: Long): String? {
    val hm = clockFormat()
    fun time(utc: Long) = hm.format(java.util.Date(utc * 1000))
    fun number(ride: Transit.Leg?) = ride?.let { numberSaid(it.shortName.ifBlank { r.line(it.lineId)?.number.orEmpty() }) }.orEmpty()
    // Another line than the one missed, by its number.
    val line = number(f.nextLine).takeIf { it.isNotBlank() && it != number(f.missed) }
    val next = f.next.takeIf { it > 0 }?.let { minsLeft(it - now) }
        ?.let { if (it == 0L) line?.let { T("The $line is now", "קו $line ממש עכשיו") } ?: T("The next one is now", "היציאה הבאה ממש עכשיו")
            else it.toInt().let { m -> line?.let { T("The $line is in ${durMinutes(m)}", "קו $line בעוד ${heDur(m)}") } ?: T("The next one is in ${durMinutes(m)}", "היציאה הבאה בעוד ${heDur(m)}") } }
    val change = f.missed?.takeIf { f.kind == Broken.LATE_CHANGE || f.kind == Broken.OFF_ROUTE }?.let { ride ->
        val stop = r.stopName(ride.fromStop)?.takeIf { it.isNotBlank() }
        val line = rideName(ride, r)
        if (stop != null) T("You get to $stop at ${time(f.arrive)}, after $line leaves at ${time(f.leaves)}",
            "הגעה ל$stop ב-${time(f.arrive)}, אחרי היציאה של $line ב-${time(f.leaves)}")
        else T("You get there at ${time(f.arrive)}, after $line leaves at ${time(f.leaves)}",
            "הגעה ב-${time(f.arrive)}, אחרי היציאה של $line ב-${time(f.leaves)}")
    }
    return listOfNotNull(change, next).joinToString("") { "$it. " }.trimEnd().ifEmpty { null }
}

// What the card's one tap does, said as it turns out: with a later bus there known (next), the planner's route from here
// is that bus or a better way, and the route is updated; with none known, it's a new route from here. The card's button,
// the alert's line, and the card's line when the planner found none. While it asks, the button keeps its words.
internal class ReplanWords(val button: String, val alert: String, val failed: String)

internal fun replanWords(f: Failure, offline: Boolean = false): ReplanWords = if (f.next > 0) ReplanWords(
    T("Update the route", "עדכון המסלול"),
    T("Tap to update the route", "הקישו לעדכון המסלול"),
    if (offline) noConnection() else T("Couldn't update the route. Try again.", "המסלול לא עודכן. נסו שוב."),
) else ReplanWords(
    T("New route from here", "מסלול חדש מכאן"),
    T("Tap for a new route from here", "הקישו למסלול חדש מכאן"),
    if (offline) noConnection() else T("Couldn't find a new route. Try again.", "לא נמצא מסלול חדש. נסו שוב."),
)

private fun noConnection() = T("No connection", "אין חיבור לאינטרנט")

// The trip alert for a plan that stopped working, once per failure; the app's card has the new route.
internal fun replanAlert(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long = 0L): TripAlert? {
    val steps = journey.steps()
    val f = planFailure(steps, current, journey.trip, journey.resolved, journey.chosen, fix, now, gone) ?: return null
    val title = failureTitle(f, journey.resolved)
    return TripAlert("replan-${f.key}", title, replanWords(f).alert, title)
}

// On a ride's card with a change: the bus the rider changes to, the minutes from getting off to its leaving, and how
// long after it the next one there leaves (null when none is known). Both are of any line the plan offers at the change:
// the rider takes the first to leave once they are there (arrive: when their ride gets to its stop, then the plan's walk
// on), as a change is made (CHANGE_LATE_S), and the next one is the first after it. tight: less than that is left over.
internal class NextChange(val ride: Transit.Leg, val dep: Transit.Departure, val minutes: Long, val tight: Boolean, val nextLater: Long?)

internal fun nextChange(
    step: Step.Ride, r: Transit.Resolved, now: Long, arrive: Long,
    made: (Transit.Departure, Long) -> Boolean = ::inTime,
): NextChange? {
    val change = step.change ?: return null
    val ready = arrive + ((change.wait?.dep ?: step.ride.arr) - step.ride.arr).coerceAtLeast(0)
    val deps = Transit.boardingOptions(change.ride, change.wait).flatMap { (o, w) -> r.tripDepartures(o, w, now).map { o to it } }
        .filter { it.second.status != 3 }.sortedBy { it.second.timeUtc }
    val (ride, taken) = deps.firstOrNull { made(it.second, ready) } ?: return null
    val next = deps.firstOrNull { it.second.timeUtc >= taken.timeUtc + 60 && it.second.tripId != taken.tripId }?.second
    return NextChange(ride, taken, minsLeft(taken.timeUtc - arrive), taken.timeUtc - ready < CHANGE_LATE_S,
        next?.let { minsLeft(it.timeUtc - taken.timeUtc) })
}

internal fun missedChangeNext(step: Step.Ride, r: Transit.Resolved, now: Long, arrive: Long): Long? = nextChange(step, r, now, arrive)?.nextLater

// On board with a change ahead, when the trip gets there: by the first bus the plan offers at the change that the rider can
// still make, as a change is made (CHANGE_LATE_S). The wait there takes up a late bus's delay, and coming early only makes
// it longer. A change after that one takes up a delay the same way. Null without a change, or with no bus known there.
internal fun changeArrival(
    trip: Transit.Itinerary, step: Step.Ride, riding: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long,
): Long? {
    val change = step.change ?: return null
    val later = (changeBus(trip, step, riding, r, fix, now) ?: return null).off(r) - change.ride.arr
    val after = trip.legs.drop(change.legIndex + 1)
    if (after.none { it.kind == Transit.LegKind.RIDE }) return trip.arr + later
    return trip.arr + (later - after.filter { it.kind == Transit.LegKind.WAIT }.sumOf { it.arr - it.dep }).coerceAtLeast(0)
}

// That first bus at the change: of its lines' next ones, the one that gets off first.
internal fun changeBus(trip: Transit.Itinerary, step: Step.Ride, riding: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): WaitedBus? {
    val change = step.change ?: return null
    // Not with a stop on the way before it, where the rider stays as long as they asked.
    if (trip.legs.subList(step.legIndex + 1, change.legIndex + 1).any { it.visit != null }) return null
    val ready = now + secondsToAlight(riding, r, fix, now) + walkBetween(trip, step.legIndex, change.legIndex)
    return Transit.boardingOptions(change.ride, change.wait).flatMap { (o, w) ->
        r.tripDepartures(o, w, now).filter { changeMade(riding, it, ready, now) }.map { WaitedBus(o, it.timeUtc, it.tripId == o.tripId, it.live) }
    }.minByOrNull { it.off(r) }
}

// Before setting out: how long after the bus the rider changes to the next one leaves, by the leg changed to, where that
// is a long wait (LONG_MISS_MIN). By the plan's own times, which the page opens with. later: the trip's times when it
// leaves on a later bus than the plan's.
internal fun longMissedChanges(trip: Transit.Itinerary, r: Transit.Resolved, now: Long, later: Later? = null): Map<Int, Long> {
    val planned = Transit.Resolved(r.lines, r.stops, r.routeTypes)
    return buildSteps(trip, "", "").filterIsInstance<Step.Ride>().mapNotNull { step ->
        val wait = missedChangeNext(step, planned, now, step.ride.arr + (later?.arr(step.legIndex) ?: 0L))
        if (wait != null && wait > LONG_MISS_MIN) step.change!!.legIndex to wait else null
    }.toMap()
}

// Three of four buses are followed by their line's next one within this, so a longer wait is one to know of.
private const val LONG_MISS_MIN = 30L

// The trip on a new route from where the failure says to where it ends, through the stops on the way not passed yet:
// the planner's first route, after the legs it keeps; and the step the trip is on then. Null when no planner answers or
// none is found. Network: call it off the main thread.
// riddenOn: the route found for a rider still on a ride past their stop, with the journey's ride going on to where it starts.
internal fun replanned(
    journey: ActiveJourney, given: ReplanFrom, routeTypes: List<Int>, current: Int, riddenOn: RidingOn? = null,
    own: List<Pair<Double, Double>> = emptyList(),
): Pair<ActiveJourney, Int>? {
    // In a car: the new route starts where the rider is, in place of the car ride. The extension that added it may give
    // the car going on to another place (results.add), which keeps the ride's own start and time; else the rider gets out
    // here, and the car ride ends where they are.
    val car = journey.steps().getOrNull(current) as? Step.Car
    val from = if (car == null) given else ReplanFrom(given.at, 0, car.legIndex, car.legIndex)
    // The trip as it is followed, with a destination changed on the way: a new route goes where it ends now, and its
    // stops on the way are the ones left before there.
    val trip = journey.cutTrip()
    val end = trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull() ?: return null
    // Its own planner, never another one: an extension's trip isn't sent to Kav's server, nor Kav's to an extension.
    val planner = KavPlan.replanAt(trip) ?: return null
    val visitsDone = trip.legs.take(from.done).count { it.visit != null }
    val stopovers = journey.stopovers.drop(visitsDone).take((trip.legs.count { it.visit != null } - visitsDone).coerceAtLeast(0))
    val now = System.currentTimeMillis() / 1000
    // Still on a ride past their stop: on from the stop ahead that gets them there first, not from where the phone is.
    if (from.riding && riddenOn == null) {
        val on = uk.noammm.kav.TripBridge.fixNow?.invoke()?.let { stayedOn(journey, current, it, now) }
        // The stops on the way not passed yet: those after the ride.
        val left = on?.let { o -> journey.stopovers.drop(trip.legs.take(o.leg + 1).count { it.visit != null })
            .take(trip.legs.drop(o.leg + 1).count { it.visit != null }) }
        val next = on?.let { ridingOn(journey, it, end, routeTypes, left!!, planner) }
        if (next != null) return replanned(next.journey, next.from, routeTypes, on.step, next)
            ?.let { (j, step) -> j.copy(before = journey.before + journey.trip) to step }
    }
    val planned = riddenOn?.planned
        ?: KavPlan.plan(from.at, end, from.time * 1000, Transit.TIME_DEPARTURE, routeTypes, false, stopovers, planner)
    // On Kav's own planner, an extension that adds routes (ext/KavPlans.kt) may give the new route: theirs come first.
    val added = if (trip.provider.isNotEmpty()) null else runCatching {
        uk.noammm.kav.ext.KavPlans.ask("replan", uk.noammm.kav.ext.KavPlans.Query(from.at, end, if (from.time > 0) from.time else now, 'd',
            KavPlan.settings, routeTypes, stopovers), now, planned.plan.laidOut().filterNot(planned.plan::isTaxiCard), planned.resolved,
            // The trip under way as trip events tell it (its route, the step the rider is on, its steps), without an event.
            uk.noammm.kav.ext.TripEvents.json("", journey, current, journey.steps(), fix = uk.noammm.kav.TripBridge.fixNow?.invoke(), now = now)
                .apply { remove("event") })
    }.getOrNull()
    val found = added?.routes.orEmpty() + planned.plan.laidOut()
    val resolved = added?.resolved ?: planned.resolved
    // The route rules the journey was chosen under (its pinned snapshot), not whatever the rider picked since. If a
    // required one fails, no new route: the trip keeps the one it has.
    val routes = if (trip.policy.isEmpty()) found else {
        val q = uk.noammm.kav.ext.Pipeline.Query('d', if (from.time > 0) from.time else now, now, KavPlan.settings.letters, T.lang.code,
            stopovers.map { it.stayMin * 60L })
        // Rules that can't all be read back: no new route, rather than one judged under only some of them.
        val pinned = uk.noammm.kav.ext.Snapshot.parseWhole(trip.policy) ?: return null
        val c = uk.noammm.kav.ext.Hooks.check(found, resolved, q, pinned)
        if (c.failure != null) return null
        c.routes
    }
    val route = routes.firstOrNull { !planned.plan.isTaxiCard(it) && it.legs.isNotEmpty() } ?: return null
    if (car != null) {
        val first = route.legs.first()
        if (first.kind == Transit.LegKind.CAR) {
            val going = route.with(legs = listOf(carGoingOn(car.leg, first, from.at)) + route.legs.drop(1), dep = car.leg.dep)
            val next = switched(journey, from, going, resolved, journey.stopovers.take(trip.legs.take(from.keep).count { it.visit != null }) + stopovers)
            return next to stepAfterSwitch(next, from, current)
        }
        val out = journey.copy(trip = journey.trip.with(legs = journey.trip.legs.mapIndexed { i, l -> if (i == car.legIndex) carEndedHere(l, from.at, now) else l }))
        val past = ReplanFrom(from.at, from.time, car.legIndex + 1, car.legIndex + 1)
        // The trip as it was kept, not the copy with the car ride ended here, opens the journey it became.
        val next = switched(out, past, route, resolved, journey.stopovers.take(trip.legs.take(past.keep).count { it.visit != null }) + stopovers)
            .copy(before = journey.before + journey.trip)
        return next to stepAfterSwitch(next, past, current)
    }
    // The stops on the way that the legs kept visit stay the trip's too, so its list goes on matching its legs. One passed
    // whose leg on isn't kept (the rider is on the walk from it) is behind the trip.
    val visitsKept = trip.legs.take(from.keep).count { it.visit != null }
    // From the middle of a walk, the new route's own first walk goes on from it.
    val strayed = (journey.steps().getOrNull(current) as? Step.Walk)?.takeIf { from.time == 0L && route.legs.first().kind == Transit.LegKind.WALK }
    val on = if (strayed == null) route else route.with(legs = route.legs.mapIndexed { i, l ->
        if (i == 0) l.copy(behind = walkedOn(listOf(strayed.leg), l.shape.firstOrNull() ?: from.at, own),
            began = walkBegan(strayed.leg, strayed.legs.first, journey.setOut)) else l })
    val next = switched(journey, from, on, resolved, journey.stopovers.take(visitsKept) + stopovers)
    return next to stepAfterSwitch(next, from, current)
}

// The trip going on with a new route: the trip's legs it keeps, at their places, then the route, under the trip's own name
// and time.
internal fun switched(
    journey: ActiveJourney, from: ReplanFrom, route: Transit.Itinerary, b: Transit.Resolved, stopovers: List<Transit.Place>,
): ActiveJourney {
    // The legs kept are the trip's as followed: a ride whose destination was changed on the way stays ending there.
    val trip = journey.cutTrip()
    val a = journey.resolved
    val kept = trip.legs.take(from.keep)
    val legs = kept + route.legs
    // Marked accessible while every part with a ride is: the rides kept, and the route.
    val accessible = legs.any { it.kind == Transit.LegKind.RIDE } && (trip.accessible || kept.none { it.kind == Transit.LegKind.RIDE }) &&
        (route.accessible || route.rides.isEmpty())
    val joined = Transit.Itinerary(trip.guid, trip.group, legs, trip.dep, route.arr, accessible = accessible, tags = route.tags, sectionId = trip.sectionId,
        provider = trip.provider, policy = trip.policy)
    return journey.copy(
        trip = joined,
        resolved = Transit.Resolved(a.lines + b.lines, a.stops + b.stops, a.routeTypes + b.routeTypes, a.live + b.live,
            a.pollSecs, a.patterns + b.patterns, a.delays + b.delays),
        chosen = journey.chosen.filterKeys { it < from.keep },
        stopovers = stopovers,
        // The route goes where the trip ends now: a destination changed on the way names it.
        toLabel = journey.endLabel(),
        // The trip as it was kept opens the journey it became (DirectionsOnline), so its own self, not the shortened
        // copy the new route was planned from.
        before = journey.before + journey.trip,
        // The joined trip ends where the change made it end: no change left to apply.
        cut = null,
    )
}

// The step a trip is on once it has gone on with a new route: still the one it was on when the route starts where a ride
// it keeps ends (on that ride, or about to board it); else the route's first, after the steps of the legs it keeps. The
// rider is under way by then, so never the start, which keeps the trip's own time as it was started.
internal fun stepAfterSwitch(next: ActiveJourney, from: ReplanFrom, current: Int): Int = when {
    from.time > 0 -> current
    else -> buildSteps(Transit.Itinerary(next.trip.guid, next.trip.group, next.trip.legs.take(from.keep), next.trip.dep, next.trip.arr),
        next.fromLabel, next.toLabel).size - 1
}.coerceIn(0, buildSteps(next.trip, next.fromLabel, next.toLabel).lastIndex)

// The trip's alerts already given, once it has gone on with a new route under its own name: those of the legs it changed
// may come again, and those of the failures behind it are done with. A leg the same at its place keeps its alerts, as
// a ride after a walk walked again does. Only a walk that follows the rider is no new route: "off the route" came again at each
// one, nine times in four minutes to a rider carried past their station.
internal fun firedAfterSwitch(fired: Set<String>, was: List<Transit.Leg>, now: List<Transit.Leg>): Set<String> =
    fired.filterNot { k ->
        k.startsWith("replan-") && !(k.startsWith("replan-off-") && ridesOf(was) == ridesOf(now)) ||
            LEG_ALERT.matchEntire(k)?.let { legChanged(it.groupValues[1], was, now) } == true
    }.toSet()

private fun legChanged(leg: String, was: List<Transit.Leg>, now: List<Transit.Leg>): Boolean =
    leg.toIntOrNull()?.let { was.getOrNull(it) != now.getOrNull(it) } == true

// Whether the alert in the shade goes then too: the failure's, one that may come again, and the time to leave for a bus the trip
// no longer takes, which isn't told again to a rider on the way.
internal fun goesAtSwitch(key: String, was: List<Transit.Leg>, now: List<Transit.Leg>): Boolean =
    key.startsWith("replan-") || firedAfterSwitch(setOf(key), was, now).isEmpty() || key.startsWith("leave-") && legChanged(key.substringAfter('-'), was, now)

// A ride's alerts by its leg (tripAlert): arriving (the next bus's with that bus after the leg), get off, its bus early on
// the walk to it (hurryAlert).
private val LEG_ALERT = Regex("(?:wait|ride|car|made|hurry)-(\\d+)(?:-.+)?")
