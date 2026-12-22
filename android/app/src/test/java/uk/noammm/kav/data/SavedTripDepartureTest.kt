package uk.noammm.kav.data

import org.junit.Assert.*
import org.junit.Test

class SavedTripDepartureTest {
    private val a = Transit.Leg(Transit.LegKind.RIDE, lineId = 1, fromStop = 2, toStop = 3)
    private val b = Transit.Leg(Transit.LegKind.RIDE, lineId = 4, fromStop = 3, toStop = 5)
    private fun trip(vararg rides: Transit.Leg, provider: String = "") = Transit.Itinerary("trip", 0, rides.toList(), 0, 0, provider = provider)

    @Test fun sameRideSequenceOnly() {
        val kept = trip(a, b)
        assertTrue(SavedTripDeparture.sameRoute(kept, trip(a.copy(tripId = 23), b.copy(tripId = 87))))
        assertFalse(SavedTripDeparture.sameRoute(kept, trip(a)))
        assertFalse(SavedTripDeparture.sameRoute(kept, trip(b, a)))
        assertFalse(SavedTripDeparture.sameRoute(kept, trip(a, b.copy(fromStop = 7))))
        assertFalse(SavedTripDeparture.sameRoute(kept, trip(a, b, provider = "other")))
        val unknown = trip(a.copy(fromStop = -1), b)
        assertFalse(SavedTripDeparture.sameRoute(unknown, unknown))
    }

    @Test fun rideOfSeveralLinesMatchesByAnyOfThem() {
        val other = a.copy(lineId = 9)
        val third = a.copy(lineId = 11)
        val kept = trip(a.copy(alternatives = listOf(a, other)), b)
        assertTrue(SavedTripDeparture.sameRoute(kept, trip(other.copy(alternatives = listOf(other, a)), b)))
        assertTrue(SavedTripDeparture.sameRoute(kept, trip(other, b)))
        assertFalse(SavedTripDeparture.sameRoute(kept, trip(third, b)))
        assertFalse(SavedTripDeparture.sameRoute(trip(a, b), trip(other, b)))
        assertFalse(SavedTripDeparture.sameRoute(kept, trip(other.copy(fromStop = 7), b)))
    }

    // A planner whose line 1 leaves its stop at these minutes of a day, 3 minutes' walk from the start, answering as
    // Kav's does: the route once, by its first departure from the time asked, with the line's next four; set out 2 minutes
    // to spare before the walk, but never before the time asked. made: from which of them the rest of the route is made.
    // listed: whether the route is among the few it lists, asked from a minute.
    private class Line(val minutes: List<Int>, val listed: (Int) -> Boolean = { true }, val made: (Int) -> Boolean = { true }) {
        val asked = ArrayList<Int>()
        fun answer(from: Long): SavedTripDeparture.Result {
            asked += (from / 60).toInt()
            if (!listed((from / 60).toInt())) return SavedTripDeparture.Result.None
            val ahead = minutes.filter { (it - 3) * 60L >= from }
            val first = ahead.firstOrNull(made) ?: return SavedTripDeparture.Result.None
            val deps = ahead.filter { it >= first }.take(5).map { Transit.Departure(it.toLong(), it * 60L) }
            val wait = Transit.Leg(Transit.LegKind.WAIT, lineId = 1, fromStop = 2, toStop = 3, nextDeps = deps)
            val ride = Transit.Leg(Transit.LegKind.RIDE, lineId = 1, tripId = first.toLong(), dep = first * 60L, fromStop = 2, toStop = 3, nextDeps = deps.take(1))
            return SavedTripDeparture.Result.Found(listOf(uk.noammm.kav.ActiveJourney(
                Transit.Itinerary("t", 0, listOf(wait, ride), maxOf((first - 5) * 60L, from), 0), Transit.Resolved(), "Home", "Work")))
        }
        // The kept trip, leaving home at this minute.
        fun day(kept: Int) = SavedTripDeparture.onDay(uk.noammm.kav.ActiveJourney(
            Transit.Itinerary("k", 0, listOf(Transit.Leg(Transit.LegKind.RIDE, lineId = 1, fromStop = 2, toStop = 3)), 0, 0),
            Transit.Resolved(), "Home", "Work"), kept * 60L, ::answer)
    }
    private val noon = 1_000_000 // a minute, around midday in Israel
    private fun every(step: Int, vararg not: Int) = (-20..20).map { noon + it * step }.filter { it - noon !in not }

    @Test fun theKeptMinuteTakesOneSearch() {
        val line = Line(every(30))
        assertEquals((noon - 5) * 60L, line.day(noon - 5).departure)
        assertEquals(listOf(noon - 5), line.asked)
    }

    @Test fun aMovedBusIsFoundLaterAndEarlier() {
        val later = Line((every(30, 0) + (noon + 3)).sorted())
        assertEquals((noon - 2) * 60L, later.day(noon - 5).departure)
        assertEquals(3, later.asked.size)
        val earlier = Line((every(30, 0) + (noon - 6)).sorted())
        assertEquals((noon - 11) * 60L, earlier.day(noon - 5).departure)
        // Behind other departures in the list, it is asked for itself: its whole route is made from it.
        val listed = Line((every(12, 0) + (noon - 4)).sorted())
        assertEquals((noon - 9) * 60L, listed.day(noon - 5).departure)
    }

    @Test fun anotherBusOfAFrequentLineIsNotNamed() {
        // Every 5 minutes with one gone, and every 3 minutes, whose departures take more than one search to see.
        assertNull(Line(every(5, 0)).day(noon - 5).departure)
        val three = Line(every(3, 0))
        assertNull(three.day(noon - 5).departure)
        assertFalse(three.day(noon - 5).unavailable)
        // Every 4 minutes around it, the nearest three minutes off and the next four: asked again just past the last bus
        // seen, the planner gives that one once more, set out later, and it isn't another.
        assertNull(Line(listOf(-19, -15, -11, -7, -3, 4, 9, 14).map { noon + it }).day(noon - 5).departure)
        // Retimed by a minute, it still is found.
        val retimed = Line((every(5, 0) + (noon + 1)).sorted())
        assertEquals((noon - 4) * 60L, retimed.day(noon - 5).departure)
    }

    @Test fun aRouteTheListLeavesOutEarlierIsStillFound() {
        val times = (every(30, 0) + (noon + 2)).sorted()
        // Listed only from its own time on: the first answer already has it.
        val own = Line(times, { it >= noon - 5 })
        assertEquals((noon - 3) * 60L, own.day(noon - 5).departure)
        assertEquals(4, own.asked.size)
        // Or from ten minutes before.
        assertEquals((noon - 3) * 60L, Line(times, { it >= noon - 15 }).day(noon - 5).departure)
        assertNull(Line(times, { false }).day(noon - 5).departure)
    }

    @Test fun aLineThatDoesNotRunThenHasNoDeparture() {
        val day = Line(listOf(noon + 90, noon + 120)).day(noon - 5)
        assertNull(day.departure)
        assertFalse(day.unavailable)
        assertNull(Line(emptyList()).day(noon - 5).departure)
    }

    @Test fun aMovedBusWhoseChangeIsNoLongerMadeIsNotTheTrip() {
        val times = (every(30, 0) + (noon + 3)).sorted()
        assertNotNull(Line(times).day(noon - 5).departure)
        assertNull(Line(times) { it != noon + 3 }.day(noon - 5).departure)
    }

    @Test fun aPlannerThatStopsAnsweringIsNotTakenAsNoRoute() {
        for (answers in 0..2) {
            val line = Line((every(12, 0) + (noon - 4)).sorted())
            val kept = uk.noammm.kav.ActiveJourney(Transit.Itinerary("k", 0,
                listOf(Transit.Leg(Transit.LegKind.RIDE, lineId = 1, fromStop = 2, toStop = 3)), 0, 0), Transit.Resolved(), "Home", "Work")
            val day = SavedTripDeparture.onDay(kept, (noon - 5) * 60L) {
                if (line.asked.size < answers) line.answer(it) else SavedTripDeparture.Result.Unavailable
            }
            assertTrue(day.unavailable)
            assertNull(day.departure)
        }
    }
}
