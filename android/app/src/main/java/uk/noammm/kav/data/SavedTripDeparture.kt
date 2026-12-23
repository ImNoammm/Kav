package uk.noammm.kav.data

import android.content.Context
import kotlinx.coroutines.runBlocking
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.Loaded
import uk.noammm.kav.data.SavedTripReminderTimes as Times
import uk.noammm.kav.ext.Extensions
import uk.noammm.kav.ext.with
import uk.noammm.kav.loadNet
import uk.noammm.kav.ui.CHANGE_LATE_S
import java.time.LocalDate

// Use the kept geometry and stopovers: selecting or repeating a reminder never looks up the rider's current location.
internal object SavedTripDeparture {
    sealed interface Result {
        data class Found(val routes: List<ActiveJourney>) : Result
        data object None : Result
        data object Unavailable : Result
    }

    fun canSearch(journey: ActiveJourney): Boolean = endpoints(journey) != null

    fun plannerAddress(journey: ActiveJourney): String = journey.trip.provider.takeIf { it.isNotEmpty() }
        ?.let(Extensions::address) ?: KavPlan.replanAt(journey.trip).orEmpty()

    private fun endpoints(journey: ActiveJourney): Pair<Pair<Double, Double>, Pair<Double, Double>>? {
        // A ride in someone's car the trip doesn't set out in is that day's: the planner has none to find on another.
        val car = carStart(journey.trip)
        if (car == null && journey.trip.legs.any { it.kind == Transit.LegKind.CAR }) return null
        val start = car?.at
            ?: journey.trip.legs.firstNotNullOfOrNull { it.shape.firstOrNull() ?: journey.resolved.stop(it.fromStop)?.point }
        val end = journey.trip.legs.asReversed().firstNotNullOfOrNull { it.shape.lastOrNull() ?: journey.resolved.stop(it.toStop)?.point }
        return if (start != null && end != null && start != end) start to end else null
    }

    // Same rider's route, not a different direction or an earlier alternative hidden in a grouped result. A ride several
    // lines take matches by any line both name: the planner makes whichever leaves first the ride's own line, so the
    // kept one is often another of them.
    internal fun sameRoute(kept: Transit.Itinerary, candidate: Transit.Itinerary): Boolean {
        val a = kept.rides
        val b = candidate.rides
        return kept.provider == candidate.provider && a.isNotEmpty() && a.size == b.size && a.indices.all { i ->
            a[i].lineId != -1 && a[i].fromStop != -1 && a[i].toStop != -1 &&
                a[i].fromStop == b[i].fromStop && a[i].toStop == b[i].toStop &&
                a[i].options.any { o -> o.lineId != -1 && b[i].options.any { it.lineId == o.lineId } }
        }
    }

    // The kept trip on another day, at its kept time there: when it leaves, null when it doesn't, and whether the planner
    // couldn't be asked. lead: how long after it the time to leave is, of the route found (SavedTripReminders.Rule).
    data class Day(val departure: Long?, val unavailable: Boolean = false, val lead: Long? = null)

    private fun day(trip: Transit.Itinerary) = Day(trip.dep, lead = uk.noammm.kav.ui.plannedLeave(trip) - trip.dep)

    private const val SEARCHES = 4

    // The departure of the kept minute; without one, the same bus moved (Times.sameDeparture), told by its line's
    // departures from before the kept time until those after it can't change the answer. A search lists a route once, by
    // its first departure, with its line's next few, so a frequent line takes more than one. They are told apart by when
    // they leave the stop: the server sets a route out with time to spare, less of it when asked just before.
    fun onDay(journey: ActiveJourney, at: Long, ask: (Long) -> Result): Day {
        fun routes(from: Long): List<Transit.Itinerary>? = when (val answer = ask(from)) {
            is Result.Found -> answer.routes.map { it.trip }
            Result.None -> emptyList()
            Result.Unavailable -> null
        }
        fun ahead(found: List<Transit.Itinerary>) = found.maxOfOrNull { it.rides.first().dep - it.dep } ?: 0L
        val same = routes(at) ?: return Day(null, true)
        same.firstOrNull { Times.matches(it.dep, at) }?.let { return day(it) }
        val boards = sortedSetOf<Long>()
        var before = ahead(same)
        var from = at - 2 * Times.MOVED_MOST * 60
        for (n in 1..SEARCHES) {
            val found = (if (from == at) same else routes(from)) ?: return Day(null, true)
            before = maxOf(before, ahead(found))
            val more = found.flatMap { lineDepartures(journey.trip, it) }.filter { boards.isEmpty() || it > boards.last() }
            boards += more
            if (boards.isEmpty()) {
                // The planner lists a few best ways, the kept one not always among them: nearer its time, then at it.
                if (from == at) return Day(null)
                from += Times.MOVED_MOST * 60
                continue
            }
            val off = boards.minOf { Times.apart(it - before, at) }
            val last = boards.last() - before
            if (more.isEmpty() || last >= at && Times.apart(last, at) >= 2 * minOf(off, Times.MOVED_MOST)) break
            if (n == SEARCHES) return Day(null)
            from = last + SPARE_MOST
        }
        val moved = Times.sameDeparture(at, boards.map { it - before }) ?: return Day(null)
        // Its first bus runs: the route is the kept one only when the rest of it is still made from that bus.
        val whole = routes(moved) ?: return Day(null, true)
        return whole.firstOrNull { Times.matches(it.dep, moved) }?.let(::day) ?: Day(null)
    }

    // timetable: the kept time looked up in the phone's timetable (byTimetable) once the planner's answers lack the trip.
    fun onDay(journey: ActiveJourney, at: Long, timetable: (Long) -> Day?, ask: (Long) -> Result): Day {
        val day = onDay(journey, at, ask)
        return if (day.departure == null && !day.unavailable) timetable(at) ?: day else day
    }

    // The time to spare the server sets a route out with, at most: asked this long after a bus's, it gives the next one.
    private const val SPARE_MOST = 180L

    // When each departure a found route lists of the line the kept trip sets out on leaves the stop.
    internal fun lineDepartures(kept: Transit.Itinerary, found: Transit.Itinerary): List<Long> {
        val i = found.legs.indexOfFirst { it.kind == Transit.LegKind.RIDE }
        val ride = found.legs.getOrNull(i) ?: return emptyList()
        val wait = found.legs.getOrNull(i - 1)?.takeIf { it.kind == Transit.LegKind.WAIT }
        val (own, boarding) = Transit.boardingOptions(ride, wait).firstOrNull { it.first.lineId == kept.rides.first().lineId } ?: return emptyList()
        return (boarding?.nextDeps.orEmpty() + Transit.Departure(own.tripId, own.dep)).filter { it.tripId != 0L }.map { it.timeUtc }.distinct()
    }

    // The times in a kept trip hold for the hours around it: later in the day its rides take longer or shorter.
    private const val SAME_HOURS = 45

    // The kept trip on another day by the phone's timetable (covers: the dates it was made for), as the planner lists a few
    // best ways and can leave out one that runs. Its first bus is known by the ministry's own time for it at the stop, the
    // same from day to day, or as moved from it (Times.sameDeparture). Every ride after it needs one of its lines
    // leaving once the rider is there, with CHANGE_LATE_S to spare even where the kept trip had less, and within MOVED_MOST
    // minutes of the kept one. Null when one of them has none, or the timetable can't tell: the planner's times are worked out for
    // each kind of day (server/otp/predict.py), so a workday's say nothing of a Friday.
    fun byTimetable(ctx: Context, journey: ActiveJourney, at: Long): Day? {
        val net = Loaded.net ?: runBlocking { runCatching { loadNet(ctx) }.getOrNull() } ?: return null
        return byTimetable(journey, at, net) { Timetable.covers(ctx, net, it) }
    }

    fun byTimetable(journey: ActiveJourney, at: Long, net: Net, covers: (LocalDate) -> Boolean): Day? {
        val trip = journey.trip
        val r = journey.resolved
        val date = Times.date(at)
        val first = trip.rides.firstOrNull() ?: return null
        // The kept bus's start, as it was then or by the plan, whichever the time asked for is; another bus of its line is
        // told by how many minutes from it.
        val start = listOf(trip.dep, trip.dep + planned(first) - first.dep).minBy { hours(it, at) }
        val other = hours(start, at)
        if (!covers(date) || Times.dayKind(at) != Times.dayKind(start) || other > SAME_HOURS || journey.stopovers.isNotEmpty()) return null
        val days = listOf(date.minusDays(1), date, date.plusDays(1)).filter(covers)
        val on = at - start / 60 * 60
        // When a departure at the ministry's time leaves the stop, as the planner has the kept one leave there.
        fun boards(ride: Transit.Leg, time: Long) = time + planned(ride) - ministryTime(ride)
        var departure: Long? = null
        // How much later than the kept trip the ride before gets there.
        var late = 0L
        for ((i, leg) in trip.legs.withIndex()) {
            if (leg.kind == Transit.LegKind.TAXI || leg.kind == Transit.LegKind.BIKE) return null
            if (leg.kind != Transit.LegKind.RIDE) continue
            val before = trip.legs.subList(0, i).indexOfLast { it.kind == Transit.LegKind.RIDE }
            val (ride, board) = if (before < 0) {
                val times = net.departuresOn(leg, r, days)
                leg to boards(leg, Times.sameDeparture(ministryTime(leg) + on, times)?.takeIf { known(leg, times) } ?: return null)
            } else {
                val there = trip.legs[before].arr + trip.legs.subList(before + 1, i)
                    .filter { it.kind == Transit.LegKind.WALK }.sumOf { it.arr - it.dep }
                val from = there + on + late + CHANGE_LATE_S
                leg.options.flatMap { o -> net.departuresOn(o, r, days).takeIf { known(o, it) }.orEmpty().map { o to boards(o, it) } }
                    .filter { (_, board) -> board >= from }.minByOrNull { it.second }
                    ?.takeIf { it.second <= leg.dep + on + Times.MOVED_MOST * 60 } ?: return null
            }
            if (before < 0) {
                departure = board - leg.dep + trip.dep / 60 * 60
                // Another departure of the line than the one kept has no time of its own here to tell a moved one by.
                if (other != 0 && Times.apart(departure, at) > Times.RETIMED_MOST) return null
            }
            late = board + (ride.arr - ride.dep) - leg.arr - on
        }
        return departure?.let { Day(it, lead = uk.noammm.kav.ui.plannedLeave(trip) - trip.dep) }
    }

    // How many minutes apart two times are by the clock, whatever their days.
    private fun hours(a: Long, b: Long): Int = Math.floorMod(Times.minuteOfDay(a) - Times.minuteOfDay(b), 24 * 60).let { minOf(it, 24 * 60 - it) }

    private fun departure(ride: Transit.Leg) = ride.nextDeps.firstOrNull { it.tripId == ride.tripId }

    // The ministry's own time for a kept ride at its stop.
    private fun ministryTime(ride: Transit.Leg): Long = departure(ride)?.staticUtc?.takeIf { it > 0 } ?: ride.dep

    // Whether that is the ministry's own: a trip the timetable couldn't place then, as any train, has the planner's in its
    // stead, minutes from it, unless the timetable has a departure at that minute.
    private fun known(ride: Transit.Leg, times: List<Long>): Boolean =
        departure(ride)?.let { it.statisticalUtc > 0 && it.statisticalUtc != it.staticUtc } == true ||
            times.any { Times.minuteOfDay(it) == Times.minuteOfDay(ministryTime(ride)) }

    // The planner's, without what was live then: a trip kept before that was kept beside it has the earlier of the two.
    private fun planned(ride: Transit.Leg): Long = departure(ride)?.takeIf { it.rtUtc > 0 }
        ?.let { d -> d.statisticalUtc.takeIf { it > 0 } ?: minOf(d.rtUtc, ministryTime(ride)) } ?: ride.dep

    // A kept trip that sets out in someone's car (LegKind.CAR, added by an extension): the car ride is kept as it was, to
    // the same place, as long on the road and as long before its first bus, and only the way on from where it lets the
    // rider out is planned again, so a reminder works with Kav closed and whether or not that extension is on. legs: the
    // trip's legs up to the car's end; at: where it lets the rider out; boards: when the first bus leaves; seconds: from
    // setting out to when the rider has to leave there for it.
    internal class CarStart(val legs: List<Transit.Leg>, val at: Pair<Double, Double>, val boards: Long, val seconds: Long)

    internal fun carStart(trip: Transit.Itinerary): CarStart? {
        val i = trip.legs.indexOfFirst { it.kind == Transit.LegKind.CAR }
        if (i < 0 || trip.legs.take(i).any { it.kind == Transit.LegKind.RIDE }) return null
        val at = trip.legs[i].shape.lastOrNull() ?: return null
        val ride = trip.rides.firstOrNull() ?: return null
        val leave = uk.noammm.kav.ui.plannedLeave(trip.with(legs = trip.legs.drop(i + 1), dep = trip.legs[i].arr))
        return CarStart(trip.legs.take(i + 1), at, ride.dep, maxOf(leave, trip.legs[i].arr) - trip.dep)
    }

    // A route on from where the car lets the rider out, with the kept car ride before it: as long before its first bus as
    // it was kept, or sooner where the walk to it needs that.
    internal fun withCar(car: CarStart, on: Transit.Itinerary): Transit.Itinerary {
        val ride = on.rides.firstOrNull() ?: return on
        val walk = on.legs.takeWhile { it !== ride }.filter { it.kind == Transit.LegKind.WALK }.sumOf { it.arr - it.dep }
        val by = minOf(ride.dep - car.boards, ride.dep - walk - car.legs.last().arr)
        return on.with(legs = car.legs.map { it.copy(dep = it.dep + by, arr = it.arr + by) } + on.legs, dep = car.legs.first().dep + by)
    }

    fun search(journey: ActiveJourney, from: Long, server: String = ""): Result {
        val (start, end) = endpoints(journey) ?: return Result.Unavailable
        val car = carStart(journey.trip)
        val provider = journey.trip.provider
        val planner = if (provider.isEmpty()) KavPlan.replanAt(journey.trip)?.takeIf { server.isEmpty() || it == server }?.let(::ServerPlanner)
            else Extensions.plannerAt(Extensions.address(provider))
        if (planner == null) return Result.Unavailable
        val planned = try {
            // Do not call KavPlan.plan: that would also fetch live times, which do not drive these reminders.
            planner.plan(PlanRequest(start, end, (from + (car?.seconds ?: 0)) * 1000, Transit.TIME_DEPARTURE, emptyList(), false,
                journey.stopovers, KavPlan.settings))
        } catch (e: Transit.PlannerRefusal) {
            return if (e.code == Transit.PLAN_NO_ROUTES) Result.None else Result.Unavailable
        } catch (e: Exception) {
            return Result.Unavailable
        }
        if (planned.errors.isNotEmpty()) return if (planned.errors.all { it == "NO_TRANSIT_CONNECTION" }) Result.None else Result.Unavailable
        val schedule = planned.plan.schedule()
        val options = planned.plan.itineraries.filter { it !== schedule }.map { if (car != null) withCar(car, it) else it }.filter {
            it.dep >= from && sameRoute(journey.trip, it)
        }.sortedBy { it.dep }.distinctBy { it.dep / 60 }
        return if (options.isEmpty()) Result.None else Result.Found(options.map {
            journey.copy(trip = it, resolved = planned.resolved, chosen = emptyMap(), cut = null, before = emptyList())
        })
    }
}
