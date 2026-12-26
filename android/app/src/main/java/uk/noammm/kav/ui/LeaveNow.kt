package uk.noammm.kav.ui

import uk.noammm.kav.data.Transit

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

internal fun lastLeave(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>): Long = lastLeaveFor(boardsAt(p, r, chosen), p.walkS)

internal fun leaveNowDue(p: LeavePlan, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long): Boolean =
    leaveNowFor(boarding(p, r, chosen, now).second, p.walkS, p.marginS, now)

// A trip's leave time, as every place says it: when to set off, and whether that has come. Null for a route with no
// ride to be in time for, which goes by its own time.
internal class LeaveTime(val at: Long, val now: Boolean)

internal fun leaveTime(trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, asked: Long = 0): LeaveTime? {
    val p = leavePlan(trip) ?: return null
    val at = boarding(p, r, chosen, now, asked).second
    return LeaveTime(leaveAtFor(at, p.walkS, p.marginS), leaveNowFor(at, p.walkS, p.marginS, now))
}

// How much later than planned the trip's times are when its time to leave is for a later bus than the plan's (the
// plan's own can't be made any more, or runs late): each leg's start and end, less what the waits on the way take up. A
// card and a trip's page show their times by it, so none comes before the time to leave beside it. Null while that bus
// leaves by the plan. left: the rider has set out, so it's the bus their time to leave was for (boardsAt), a later line they
// picked on the way or their own running late.
internal class Later(private val legs: List<Pair<Long, Long>>) {
    fun dep(leg: Int) = legs[leg].first
    fun arr(leg: Int) = legs[leg].second
    val end get() = legs.last().second
}

internal fun laterThanPlanned(trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, asked: Long = 0, left: Boolean = false): Later? {
    val p = leavePlan(trip) ?: return null
    val (ride, at) = if (left) boardingChoice(p.ride, p.wait, chosen[p.legIndex] ?: 0).first to boardsAt(p, r, chosen)
        else boarding(p, r, chosen, now, asked)
    val plan = trip.legs[p.legIndex]
    val behind = (at - plan.dep).takeIf { it > 60 } ?: 0L
    if (behind == 0L && chosen.none { it.key > p.legIndex }) return null
    // A train's end is already as the railway expects it in (tripEndAt).
    val off = if (r.isTrain(plan)) r.alightAt(plan) else plan.arr
    var late = if (behind == 0L) 0L else (at + (ride.arr - ride.dep) - off).coerceAtLeast(0)
    return Later(trip.legs.mapIndexed { i, l ->
        when {
            i < p.legIndex -> 0L to 0L
            i == p.legIndex -> behind to late
            l.kind == Transit.LegKind.WAIT -> late to (late - (l.arr - l.dep)).coerceAtLeast(0).also { late = it }
            // Another line picked for a later ride gets off at its own time.
            l.kind == Transit.LegKind.RIDE -> late to maxOf(late, boardingChoice(l, null, chosen[i] ?: 0).first.arr - l.arr).also { late = it }
            else -> late to late
        }
    })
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

// The routes with those that go by a bus an hour or more after the plan's under the rest of their section.
internal fun hoursLaterLast(
    routes: List<Transit.Itinerary>, section: (Transit.Itinerary) -> String, hoursLater: (Transit.Itinerary) -> Boolean,
): List<Transit.Itinerary> = if (routes.none(hoursLater)) routes
    else routes.groupBy(section).values.flatMap { group -> group.filterNot(hoursLater) + group.filter(hoursLater) }
