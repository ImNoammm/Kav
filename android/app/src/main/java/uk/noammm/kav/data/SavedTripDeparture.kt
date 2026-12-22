package uk.noammm.kav.data

import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.data.SavedTripReminderTimes as Times
import uk.noammm.kav.ext.Extensions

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
        val start = journey.trip.legs.firstNotNullOfOrNull { it.shape.firstOrNull() ?: journey.resolved.stop(it.fromStop)?.point }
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

    fun search(journey: ActiveJourney, from: Long, server: String = ""): Result {
        val (start, end) = endpoints(journey) ?: return Result.Unavailable
        val provider = journey.trip.provider
        val planner = if (provider.isEmpty()) KavPlan.replanAt(journey.trip)?.takeIf { server.isEmpty() || it == server }?.let(::ServerPlanner)
            else Extensions.plannerAt(Extensions.address(provider))
        if (planner == null) return Result.Unavailable
        val planned = try {
            // Do not call KavPlan.plan: that would also fetch live times, which do not drive these reminders.
            planner.plan(PlanRequest(start, end, from * 1000, Transit.TIME_DEPARTURE, emptyList(), false,
                journey.stopovers, KavPlan.settings))
        } catch (e: Transit.PlannerRefusal) {
            return if (e.code == Transit.PLAN_NO_ROUTES) Result.None else Result.Unavailable
        } catch (e: Exception) {
            return Result.Unavailable
        }
        if (planned.errors.isNotEmpty()) return if (planned.errors.all { it == "NO_TRANSIT_CONNECTION" }) Result.None else Result.Unavailable
        val schedule = planned.plan.schedule()
        val options = planned.plan.itineraries.filter {
            it !== schedule && it.dep >= from && sameRoute(journey.trip, it)
        }.sortedBy { it.dep }.distinctBy { it.dep / 60 }
        return if (options.isEmpty()) Result.None else Result.Found(options.map {
            journey.copy(trip = it, resolved = planned.resolved, chosen = emptyMap(), cut = null, before = emptyList())
        })
    }
}
