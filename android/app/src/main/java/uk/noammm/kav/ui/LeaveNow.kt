package uk.noammm.kav.ui

import androidx.compose.runtime.compositionLocalOf
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ext.with
import uk.noammm.kav.goesBy

// The margin before the bus: how long before it leaves the walk is meant to reach the stop. It is what the plan leaves
// there, which the server sets from how early buses come, by day, at night and as the rider chose to change; a minute at
// least, and at most what the server ever leaves, more than that being a wait.
internal const val LEAVE_MARGIN_S = 60
internal const val LEAVE_MARGIN_MOST_S = 240

// When to leave: a route that begins with a walk to its first ride, or at its stop. The walk, the ride it goes to, the margin
// and when the plan has the rider at the stop (reach).
internal class LeavePlan(
    val ride: Transit.Leg, val wait: Transit.Leg?, val legIndex: Int, val walkS: Int, val marginS: Int, val reach: Long,
) {
    // Under a minute's walk: the rider is as good as there, with no way to set out on in time.
    val atStop get() = walkS < 60
}

// Null when anything but a walk and a wait comes before the first ride. The walk is its legs' seconds, those inside a
// station (pathway) too.
internal fun leavePlan(trip: Transit.Itinerary): LeavePlan? {
    val i = trip.legs.indexOfFirst { it.kind == Transit.LegKind.RIDE }
    if (i <= 0) return null
    val before = trip.legs.subList(0, i)
    if (before.any { it.kind != Transit.LegKind.WALK && it.kind != Transit.LegKind.WAIT }) return null
    val walkS = before.filter { it.kind == Transit.LegKind.WALK }.sumOf { (it.arr - it.dep).toInt() }
    val reach = before.first().dep + walkS
    val margin = (trip.legs[i].dep - reach).coerceIn(LEAVE_MARGIN_S.toLong(), LEAVE_MARGIN_MOST_S.toLong()).toInt()
    return LeavePlan(trip.legs[i], before.last().takeIf { it.kind == Transit.LegKind.WAIT }, i, walkS, margin, reach)
}

// When the bus leaves the first stop: its live time where the planner has one, else the plan's.
internal fun boardsAt(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>): Long {
    val (ride, wait) = boardingChoice(p.ride, p.wait, chosen[p.legIndex] ?: 0)
    return r.departures(ride, wait).firstOrNull { it.tripId == ride.tripId }?.timeUtc ?: ride.dep
}

// The bus to set off for and when it leaves the stop: of the lines the route's card names, the soonest one the walk still
// makes, live where known, as a 12 coming before the plan's own line was left out (Noam, 14 Dec 2026); of the line the
// rider picked, once they have. Never one the card leaves out (cardDepartures), gone by the time the plan has the rider
// at the stop: a card said to leave now for a stop two minutes away and listed buses in 9 and 11 minutes, and leaving
// for the bus before them mostly only made the trip longer. A route leaving over an hour from now, whose card lists the
// buses around its own, goes by its own, as does one with none left to make. asked: the time a search leaving at a time
// was for, no bus before it (cardDepartures).
internal fun boarding(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, asked: Long = 0): Pair<Transit.Leg, Long> {
    val pick = chosen[p.legIndex]
    val own = boardingChoice(p.ride, p.wait, pick ?: 0).first
    val ownAt = boardsAt(p, r, chosen)
    if (own.dep - now > 3600) return own to ownAt
    val options = if (pick != null) listOf(boardingChoice(p.ride, p.wait, pick)) else Transit.boardingOptions(p.ride, p.wait)
    val times = options.map { (ride, wait) ->
        r.departures(ride, wait, now)
            .filter { it.state != Transit.TimeState.CANCELED && (it.tripId == ride.tripId || it.timeUtc >= maxOf(asked - 60, p.reach - 30)) }
            .map { it.timeUtc }
    }
    val (i, at) = soonestMade(times, p.walkS, now) ?: return own to ownAt
    return options[i].first to at
}

// Of each line's times, the soonest one the walk still makes and its line's index, the first line's on a tie; null
// when none is.
internal fun soonestMade(times: List<List<Long>>, walkS: Int, now: Long): Pair<Int, Long>? =
    times.withIndex().mapNotNull { (i, list) -> list.filter { now < lastLeaveFor(it, walkS) }.minOrNull()?.let { i to it } }
        .minByOrNull { it.second }

// The moment to set off: the walk gets to the stop a margin before the bus leaves.
internal fun leaveAtFor(boards: Long, walkS: Int, marginS: Int): Long = boards - walkS - marginS

// The last moment to set off and still make the bus. After it the bus can't be made.
internal fun lastLeaveFor(boards: Long, walkS: Int): Long = boards - walkS

// "Leave now" from half a minute before the time to leave, until the walk can't make the bus any more.
internal fun leaveNowFor(boards: Long, walkS: Int, marginS: Int, now: Long): Boolean =
    leaveAtFor(boards, walkS, marginS) - now <= 30 && now < lastLeaveFor(boards, walkS)

internal fun leaveAt(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long): Long =
    leaveAtFor(boarding(p, r, chosen, now).second, p.walkS, p.marginS)

// A trip's time to leave by its plan alone: a link of it is read later, and a reminder is for another day, where what's
// live now says nothing.
internal fun plannedLeave(trip: Transit.Itinerary): Long = leavePlan(trip)?.let { leaveAtFor(it.ride.dep, it.walkS, it.marginS) } ?: trip.dep

// When a trip under way began, as what's shared of it says: when the rider set out (ActiveJourney.setOut), else by the plan.
internal fun leftAt(trip: Transit.Itinerary, setOut: Long): Long = if (setOut > 0) setOut else plannedLeave(trip)

internal fun lastLeave(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>): Long = lastLeaveFor(boardsAt(p, r, chosen), p.walkS)

internal fun leaveNowDue(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long): Boolean =
    leaveNowFor(boarding(p, r, chosen, now).second, p.walkS, p.marginS, now)

// A trip's leave time, as every place says it: when to set off, and whether that has come. Null for a route with no
// ride to be in time for, which goes by its own time. Never before asked: a search to leave at 7:00 had cards from 6:59.
internal class LeaveTime(val at: Long, val now: Boolean)

internal fun leaveTime(trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, asked: Long = 0): LeaveTime? {
    val p = leavePlan(trip) ?: return null
    val at = boarding(p, r, chosen, now, asked).second
    return LeaveTime(maxOf(leaveAtFor(at, p.walkS, p.marginS), asked), leaveNowFor(at, p.walkS, p.marginS, now))
}

// How much later than planned the trip's times are when its time to leave is for a later bus than the plan's (the
// plan's own can't be made any more, or runs late): each leg's start and end, less what the waits on the way take up. A
// card and a trip's page show their times by it, so none comes before the time to leave beside it. Null while that bus
// leaves by the plan. left: told to hurry for it, the rider goes by the bus their time to leave was for (byItsOwnBus, boardsAt).
// Once they set out, laterOnTheWay. own: the trip's one bus is the plan's still, only late.
internal class Later(private val legs: List<Pair<Long, Long>>, val own: Boolean = false) {
    fun dep(leg: Int) = legs[leg].first
    fun arr(leg: Int) = legs[leg].second
    val end get() = legs.last().second
}

// Whether a trip under way goes by the bus it's for, not by the next one the walk makes: the rider has set out, or is told to
// hurry for it (startBus).
internal fun byItsOwnBus(steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, gone: Long): Boolean =
    when (val step = steps.getOrNull(current)) {
        is Step.Start -> step.leave?.let { startBus(it, r, chosen, now, gone) }?.made == Made.HURRY
        else -> step != null
    }

internal fun laterThanPlanned(trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, asked: Long = 0, left: Boolean = false): Later? {
    val p = leavePlan(trip) ?: return null
    val (ride, at) = if (left) boardingChoice(p.ride, p.wait, chosen[p.legIndex] ?: 0).first to boardsAt(p, r, chosen)
        else boarding(p, r, chosen, now, asked)
    val plan = trip.legs[p.legIndex]
    val behind = (at - plan.dep).takeIf { it > 60 } ?: 0L
    if (behind == 0L && chosen.none { it.key > p.legIndex }) return null
    return laterFrom(trip, p.legIndex, behind, if (behind == 0L) 0L else offLate(plan, ride, at, r), chosen,
        own = at == boardsAt(p, r, chosen) && trip.legs.drop(p.legIndex + 1).none { it.kind == Transit.LegKind.RIDE })
}

// How much later than the plan's ride a bus of a line leaving then gets off. A train's end is already as the railway expects it in
// (tripEndAt).
private fun offLate(plan: Transit.Leg, line: Transit.Leg, at: Long, r: Transit.Resolved): Long =
    (at + (line.arr - line.dep) - if (r.isTrain(plan)) r.alightAt(plan) else plan.arr).coerceAtLeast(0)

// The ride from leaves behind later than planned and gets off gotOff later, and what comes after it goes by that. before: each leg
// before it.
private fun laterFrom(
    trip: Transit.Itinerary, from: Int, behind: Long, gotOff: Long, chosen: Map<Int, Int>, before: (Int) -> Pair<Long, Long> = { 0L to 0L },
    own: Boolean = false,
): Later {
    var late = gotOff
    return Later(trip.legs.mapIndexed { i, l ->
        when {
            i < from -> before(i)
            i == from -> behind to late
            l.kind == Transit.LegKind.WAIT -> late to (late - (l.arr - l.dep)).coerceAtLeast(0).also { late = it }
            // Another line picked for a later ride gets off at its own time.
            // One that comes sooner than planned leaves the next ride at its time.
            l.kind == Transit.LegKind.RIDE -> late.coerceAtLeast(0).let { it to maxOf(it, boardingChoice(l, null, chosen[i] ?: 0).first.arr - l.arr) }.also { late = it.second }
            else -> late to late
        }
    }, own)
}

// The same with the trip's end at arrive: the leg last gets off by it, and what's after it moves along.
private fun endingAt(trip: Transit.Itinerary, later: Later?, arrive: Long, last: Int): Later {
    val over = arrive - (trip.arr + (later?.end ?: 0L))
    return Later(trip.legs.indices.map { i ->
        (later?.dep(i) ?: 0L) + (if (i > last) over else 0L) to (later?.arr(i) ?: 0L) + if (i >= last) over else 0L
    })
}

// That for the trip under way, before the rider has set out and after.
internal fun laterUnderWay(
    trip: Transit.Itinerary, steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, goes: Map<Int, Int>, fix: Fix?, now: Long, gone: Long,
): Later? = if (steps.getOrNull(current) is Step.Start) laterThanPlanned(trip, r, goes, now, left = byItsOwnBus(steps, current, r, chosen, now, gone))
    else laterOnTheWay(trip, steps, current, r, goes, fix, now, gone, liveArrival(trip, steps, current, r, chosen, fix, now, gone))

// How much later or sooner than planned a trip's times are once the rider has set out, all by the one bus its arrival goes by
// (arrive, liveArrival): the one waited for or walked to (awaited, waitedOn), or the one ridden and the one it changes to
// (changeBus). Rides over stay at their own bus's times. chosen: the lines it goes by now (goesBy).
internal fun laterOnTheWay(
    trip: Transit.Itinerary, steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix?, now: Long, gone: Long, arrive: Long,
): Later {
    val step = steps.getOrNull(current) as? Step.Ride
    val next = awaited(trip, steps, current, r, chosen, fix, now)
    val lastRide = trip.legs.indexOfLast { it.kind == Transit.LegKind.RIDE }
    fun line(i: Int) = boardingChoice(trip.legs[i], null, chosen[i] ?: 0).first
    fun over(i: Int): Pair<Long, Long> {
        if (trip.legs[i].kind != Transit.LegKind.RIDE) return 0L to 0L
        val ride = line(i)
        return (r.live[Transit.ArrivalKey(ride.fromStop, ride.tripId)]?.departure()?.timeUtc ?: ride.dep) - trip.legs[i].dep to r.alightAt(ride) - trip.legs[i].arr
    }
    fun by(from: Int, bus: WaitedBus, before: (Int) -> Pair<Long, Long>) =
        laterFrom(trip, from, bus.at - trip.legs[from].dep, bus.off(r) - trip.legs[from].arr, chosen, before)
    val later = when {
        next != null -> by(next.legIndex, waitedOn(next.boarding.first, next.boarding.second, next.lines, r, now, gone, next.reach), ::over)
        step != null -> {
            val riding = line(step.legIndex)
            val off = now + secondsToAlight(riding, r, fix, now) - trip.legs[step.legIndex].arr
            val change = changeBus(trip, step, riding, r, fix, now)
            if (change == null) laterFrom(trip, step.legIndex, over(step.legIndex).first, off, chosen, ::over)
            else by(step.change!!.legIndex, change) { i -> if (i < step.legIndex) over(i) else if (i == step.legIndex) over(i).first to off else off to off }
        }
        else -> laterFrom(trip, trip.legs.size, 0L, 0L, chosen, ::over)
    }
    return endingAt(trip, later, arrive, if (next == null && step == null) trip.legs.lastIndex else lastRide)
}

// When a trip leaves and gets there as its card and its page show it, and its length in whole minutes from the one to the
// other, so the three always agree.
internal class TripTimes(val leave: LeaveTime?, val start: Long, val end: Long, later: Later?) {
    // Never "0 min": a ride of 50 seconds takes a minute.
    val minutes get() = (end / 60 - start / 60).toInt().coerceAtLeast(1)
    // It goes by a bus an hour or more after the plan's: no longer what the planner recommended it for.
    val hoursLater = later != null && later.end >= 3_600
}

// When a trip not set out on yet gets there: by the bus it leaves on (later), or by how late its last ride runs, as
// the trip's own screen has it from its first card on (liveArrival).
internal fun arrivalAhead(trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, later: Later?): Long =
    maxOf(tripEndAt(trip, r, later), tripArrival(trip, r, chosen))

internal fun tripTimes(trip: Transit.Itinerary, r: Transit.Resolved, now: Long, asked: Long = 0): TripTimes {
    val leave = leaveTime(trip, r, emptyMap(), now, asked)
    val later = laterThanPlanned(trip, r, emptyMap(), now, asked)
    return TripTimes(leave, leave?.at ?: trip.dep, arrivalAhead(trip, r, emptyMap(), later), later)
}

// When the first of the routes found gets there, by the times their cards show then: of those under the heading of the one
// tagged so, which the planner held against no others (a bike taken along gets there sooner than most).
internal val LocalSoonest = compositionLocalOf<(Long) -> Long> { { Long.MAX_VALUE } }

internal fun soonest(
    routes: List<Transit.Itinerary>, section: (Transit.Itinerary) -> String, r: Transit.Resolved, now: Long, asked: Long,
): Long {
    val tagged = routes.firstOrNull { "early_arrival" in it.tags } ?: return Long.MAX_VALUE
    return routes.filter { section(it) == section(tagged) }.minOf { tripTimes(it, r, now, asked).end }
}

// Whether a route's tag as the first to arrive still holds, arriving at end: the planner gave it by the times it knew, and
// live ones since can have another there before it.
internal fun stillFirst(end: Long, soonest: Long) = end / 60 <= soonest / 60

// The trip as it's shared: at the times its page says then, for whoever opens the link later. The rides to come go by the buses
// the rider would take now, the end is arrive (liveArrival, arrivalAhead), and what's behind the rider stays as it was. The legs
// move with the end, so a friend's Kav, which goes on from them by its own live times, doesn't count a late bus twice.
// steps: under way, with the one it's on (current); none before. setOut: when the rider set out (ActiveJourney.setOut).
internal fun asItStands(
    trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, arrive: Long, asked: Long = 0,
    steps: List<Step> = emptyList(), current: Int = 0, fix: Fix? = null, gone: Long = 0, setOut: Long = 0,
): Transit.Itinerary {
    val step = steps.getOrNull(current)
    val left = step != null && step !is Step.Start
    val chosen = goesBy(steps, current, r, chosen, now, gone)
    val later = if (left) laterOnTheWay(trip, steps, current, r, chosen, fix, now, gone, arrive)
        else endingAt(trip, laterThanPlanned(trip, r, chosen, now, asked, byItsOwnBus(steps, current, r, chosen, now, gone)), arrive, trip.legs.indexOfLast { it.kind == Transit.LegKind.RIDE })
    return trip.with(legs = trip.legs.mapIndexed { i, l -> l.moved(later.dep(i), later.arr(i)) },
        dep = if (!left) leaveAtShown(trip, now, r, asked, chosen, false) else leftAt(trip, setOut), arr = arrive)
}

private fun Transit.Leg.moved(start: Long, end: Long): Transit.Leg = if (start == 0L && end == 0L) this else copy(
    dep = dep + start, arr = maxOf(arr + end, dep + start), alternatives = alternatives.map { it.moved(start, end) },
    visit = visit?.let { it.copy(from = it.from + start, until = it.until + end) })

// The routes with those that go by a bus an hour or more after the plan's under the rest of their section.
internal fun hoursLaterLast(
    routes: List<Transit.Itinerary>, section: (Transit.Itinerary) -> String, hoursLater: (Transit.Itinerary) -> Boolean,
): List<Transit.Itinerary> = if (routes.none(hoursLater)) routes
    else routes.groupBy(section).values.flatMap { group -> group.filterNot(hoursLater) + group.filter(hoursLater) }
