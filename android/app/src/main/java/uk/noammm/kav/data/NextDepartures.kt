package uk.noammm.kav.data

import java.time.Instant
import java.time.ZoneId

internal class LineDepartures(val route: Int, val departures: List<Transit.Departure>, val number: String = "")

// The timetable's own departure of a ride from where it boards, matched by the public codes of its stops, for opening its
// line: by the line's number, and by the time nearest its own among those that also reach where it gets off. A train,
// which the timetable gives no number, by its two stations and its time alone. null for a ride the timetable doesn't have.
internal fun Net.departureOf(ride: Transit.Leg, r: Transit.Resolved): Int? {
    val (runs, there) = runsOf(ride, r) ?: return null
    val at = KavLive.secondOfDay(ride.dep)
    return there.ifEmpty { if (r.isTrain(ride)) emptyList() else runs }
        .minByOrNull { val gap = kotlin.math.abs(stDep[it] % 86_400 - at); minOf(gap, 86_400 - gap) }
}

// The stop times of the ride's line where it boards, and those of them that also reach where it gets off.
private fun Net.runsOf(ride: Transit.Leg, r: Transit.Resolved): Pair<List<Int>, List<Int>>? {
    val from = r.stop(ride.fromStop)?.ministryCode()?.takeIf { it > 0 } ?: return null
    val to = r.stop(ride.toStop)?.ministryCode()
    val train = r.isTrain(ride)
    val number = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
    val runs = stopsWith(from)
        .flatMap { s -> (dStart[s] until dStart[s + 1]).map { dConn[it] } }
        .filter { st -> tripRoute[tripOf(st)].let { if (train) rType[it] == 2 else rShort[it] == number } }
    return runs to runs.filter { st -> (st + 1 until tripStart[tripOf(st) + 1]).any { code[stStop[it]] == to } }
}

// When the timetable has the ride's line take riders from where it boards to where it gets off, in the service of these
// days, in epoch seconds.
internal fun Net.departuresOn(ride: Transit.Leg, r: Transit.Resolved, days: List<java.time.LocalDate>): List<Long> {
    val to = r.stop(ride.toStop)?.ministryCode()
    val runs = runsOf(ride, r)?.second.orEmpty().filter { st ->
        takesOn(st) && (st + 1 until tripStart[tripOf(st) + 1]).any { code[stStop[it]] == to && letsOff(it) }
    }
    return days.flatMap { day ->
        val base = Schedules.base(day)
        runs.filter { runsOn(tripOf(it), day.dayOfWeek.value % 7) }.map { base + stDep[it] }
    }.distinct().sorted()
}

// Catchable alternatives for an old ride, still boarding and alighting at the same public stops.
// Called in the background: a busy stop can have thousands of timetable rows.
internal fun Net.nextDepartures(
    ride: Transit.Leg, r: Transit.Resolved, now: Long, board: KavLive.Board? = null,
): List<LineDepartures> {
    val from = r.stop(ride.fromStop)?.ministryCode() ?: return emptyList()
    val to = r.stop(ride.toStop)?.ministryCode() ?: return emptyList()
    val type = r.routeType(r.line(ride.lineId)?.agencyId ?: -1)
    if (from <= 0 || to <= 0) return emptyList()
    val rows = ArrayList<Int>()
    val boarding = stopsWith(from)
    for (s in boarding) {
        for (i in dStart[s] until dStart[s + 1]) {
            val st = dConn[i]
            val trip = tripOf(st)
            val route = tripRoute[trip]
            if (rType[route] != type) continue
            if ((st + 1 until tripStart[trip + 1]).any { code[stStop[it]] == to && letsOff(it) }) rows += st
        }
    }
    fun grouped(deps: List<Pair<Int, Transit.Departure>>, labels: Map<Int, String> = emptyMap()): List<LineDepartures> = deps
        .groupBy { (route, _) -> Triple(labels[route] ?: rShort[route], rAgency[route], rType[route]) }
        .values.map { line -> LineDepartures(line.first().first,
            line.map { it.second }.distinctBy { it.timeUtc }.sortedBy { it.timeUtc }.take(3), labels[line.first().first].orEmpty()) }
        .sortedBy { it.departures.first().timeUtc }
    val excluded = HashSet<Pair<Int, Long>>()
    val waiting = HashMap<Pair<Int, Long>, Long>()
    if (board != null) {
        val byTrip = rows.groupBy { tripOf(it) }
        val (waits, known) = boarding.flatMap { s -> KavLive.boardTimes(this, s, board, now) }.partition { it.waits }
        val midnight = now - KavLive.secondOfDay(now)
        waits.associateTo(waiting) { (it.trip to midnight + it.static) to midnight + it.rt }
        val matched = known
            .filter { time ->
                val reaches = byTrip[time.trip]?.any { st ->
                    val dest = time.to
                    val end = if (dest == null) tripStart[time.trip + 1] - 1 else
                        (st + 1 until tripStart[time.trip + 1]).firstOrNull {
                            val station = name[stStop[it]]
                            station.startsWith(dest) || dest.startsWith(station)
                        } ?: return@any false
                    (st + 1..end).any { code[stStop[it]] == to && letsOff(it) }
                } == true
                // Or one that has gone by before its time (Board.past).
                if (time.due.expected < now - 60 || !reaches && time.to != null && time.trip in byTrip)
                    excluded += time.trip to (midnight + time.static)
                time.due.expected >= now - 60 && reaches
            }
        val live = matched
            .map { tripRoute[it.trip] to KavLive.dueArrival(it.due, ride.fromStop, ride.lineId, now = now).departure() }
        if (live.isNotEmpty()) return grouped(live, matched.associate { tripRoute[it.trip] to it.due.number })
    }
    val zone = ZoneId.of("Asia/Jerusalem")
    val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
    val out = ArrayList<Pair<Int, Transit.Departure>>()
    for (offset in -1L..7L) {
        val day = today.plusDays(offset)
        val base = Schedules.base(day)
        for (st in rows) {
            val trip = tripOf(st)
            val planned = base + stDep[st]
            val at = waiting[trip to planned] ?: planned
            if (at >= now && (trip to planned) !in excluded && runsOn(trip, day.dayOfWeek.value % 7))
                out += tripRoute[trip] to Transit.Departure(0, at, platform = platform[stStop[st]])
        }
    }
    return grouped(out)
}
