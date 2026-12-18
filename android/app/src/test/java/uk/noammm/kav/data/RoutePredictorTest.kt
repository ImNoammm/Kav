package uk.noammm.kav.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uk.noammm.kav.data.RoutePredictor.Searched
import uk.noammm.kav.data.RoutePredictor.Why
import java.util.Calendar
import java.util.TimeZone

class RoutePredictorTest {
    private val zone = TimeZone.getTimeZone("Asia/Jerusalem")

    private val home = Transit.Place("Home", "", 32.0853, 34.7818)
    private val work = Transit.Place("Work", "", 32.0700, 34.7940)
    private val base = Transit.Place("Base", "", 31.2500, 34.7900)
    private val gym = Transit.Place("Gym", "", 32.1000, 34.8000)
    private val mall = Transit.Place("Mall", "", 32.0750, 34.7750)
    private val park = Transit.Place("Park", "", 32.1100, 34.8100)
    private val beach = Transit.Place("Beach", "", 32.0800, 34.7650)
    private val nowhere = 32.3000 to 34.9000

    // Sunday 1 November 2026 is the first day; day 0 is that Sunday.
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance(zone).apply {
        clear(); set(2026, Calendar.NOVEMBER, 1, hour, minute)
        add(Calendar.DAY_OF_YEAR, day)
    }.timeInMillis

    private fun from(p: Transit.Place, day: Int, hour: Int, to: Transit.Place, minute: Int = 0) =
        Searched(at(day, hour, minute), p.lat, p.lon, to)

    // Searches nobody could read anything from: each place in turn, each at every hour from 11 to 14.
    private fun noise(days: IntRange): List<Searched> = noise(days.toList())

    private fun noise(days: List<Int>): List<Searched> {
        val places = listOf(gym, mall, park, beach)
        return days.mapIndexed { i, d -> from(home, d, 11 + (i / places.size) % 4, places[i % places.size]) }
    }

    private fun predict(log: List<Searched>, now: Long, here: Pair<Double, Double>?, home: Transit.Place? = null, work: Transit.Place? = null) =
        RoutePredictor.predict(log, now, here, home, work, zone)

    @Test fun nothingWithoutEnoughSearches() {
        // A clear habit, but only five searches.
        val log = (0 until 5).map { from(home, it * 7, 8, gym) }
        assertNull(predict(log, at(35, 8), home.lat to home.lon, home, work))
    }

    @Test fun nothingWhenSearchesAreAllInADay() {
        val log = (0 until 10).map { from(home, 0, 8 + it, listOf(gym, mall)[it % 2]) }
        assertNull(predict(log, at(1, 8), home.lat to home.lon, home, work))
    }

    @Test fun nothingWhenNoPlaceStandsOut() {
        val log = noise(0 until 20)
        assertNull(predict(log, at(21, 14), home.lat to home.lon))
    }

    @Test fun habitByHourAndWeekday() {
        // The gym every Monday at 18:00 from home, among scattered searches.
        val log = noise(0 until 20) + (0 until 4).map { from(home, 1 + it * 7, 18, gym) }
        val p = predict(log, at(29, 17, 45), home.lat to home.lon)
        assertEquals("Gym", p?.to?.name)
        assertEquals(Why.HABIT, p?.why)
        // Not at three in the morning.
        assertNull(predict(log, at(29, 3), home.lat to home.lon))
    }

    @Test fun habitNeedsToStartFromAboutHere() {
        val log = noise(0 until 20) + (0 until 4).map { from(home, 1 + it * 7, 18, gym) }
        assertNull(predict(log, at(29, 18), nowhere))
    }

    @Test fun habitNeedsThreeSearches() {
        val log = noise(0 until 20) + (0 until 2).map { from(home, 1 + it * 7, 18, gym) }
        assertNull(predict(log, at(29, 18), home.lat to home.lon))
    }

    @Test fun neverWhereTheRiderAlreadyIs() {
        val log = noise(0 until 20) + (0 until 4).map { from(home, 1 + it * 7, 18, gym) }
        assertNull(predict(log, at(29, 18), gym.lat to gym.lon))
    }

    @Test fun workOnAWorkdayMorningHomeInTheEvening() {
        // Enough searches, none of them in the morning or the evening.
        val log = noise(0 until 14)
        // Monday 08:00, at home.
        assertEquals(Why.WORK, predict(log, at(15, 8), home.lat to home.lon, home, work)?.why)
        // Monday 18:00, at work.
        assertEquals(Why.HOME, predict(log, at(15, 18), work.lat to work.lon, home, work)?.why)
        // Not on Saturday morning, nor at noon, nor without enough history.
        assertNull(predict(log, at(20, 8), home.lat to home.lon, home, work))
        assertNull(predict(log, at(15, 12, 30), home.lat to home.lon, home, work))
        assertNull(predict(log.take(5), at(15, 8), home.lat to home.lon, home, work))
    }

    @Test fun noRoutineWhenAlreadyThere() {
        val log = noise(0 until 14)
        assertNull(predict(log, at(15, 8), work.lat to work.lon, home, work))
        assertNull(predict(log, at(15, 18), home.lat to home.lon, home, work))
    }

    @Test fun noRoutineWhenMorningsGoElsewhere() {
        // Workday mornings, searching anywhere but work.
        val log = noise(0 until 14) + listOf(1, 2, 3, 8, 9).mapIndexed { i, d -> from(home, d, 8, listOf(mall, park, beach)[i % 3]) }
        assertNull(predict(log, at(15, 8), home.lat to home.lon, home, work))
    }

    @Test fun commuterKeepsTheRoutine() {
        // Work most workday mornings, home most evenings.
        val days = listOf(0, 1, 2, 3, 4, 7, 8, 9, 10, 11)
        val log = days.flatMap { listOf(from(home, it, 7, work, 30), from(work, it, 17, home)) }
        val morning = predict(log, at(14, 7, 30), home.lat to home.lon, home, work)
        assertEquals("Work", morning?.to?.name)
        val evening = predict(log, at(14, 17), work.lat to work.lon, home, work)
        assertEquals("Home", evening?.to?.name)
    }

    // A rider who goes to the base, saved as work, on a Sunday morning every other week, and home from it on the Thursday
    // evening eleven days later: no routine of mornings at work and evenings at home.
    private fun everyOtherWeek(): List<Searched> {
        val log = ArrayList<Searched>()
        for (week in listOf(0, 2, 4, 6)) {
            log += from(home, week * 7, 6, base)               // Sunday 06:00
            log += from(base, week * 7 + 11, 15, home)         // Thursday of the next week, 15:00
        }
        // The days at home in between: a few searches about town at midday.
        log += noise(listOf(1, 2, 3, 15, 16, 17, 29, 30, 31, 43, 44))
        return log
    }

    @Test fun occasionalTripsAreNoRoutine() {
        val log = everyOtherWeek()
        // A Tuesday morning at home: not the base.
        assertNull(predict(log, at(51, 7), home.lat to home.lon, home, base))
        // A Tuesday evening at the base: not home.
        assertNull(predict(log, at(58, 18), base.lat to base.lon, home, base))
        // A Monday evening at home: nothing either.
        assertNull(predict(log, at(57, 18), home.lat to home.lon, home, base))
    }

    @Test fun occasionalTripsStillSuggestedWhenTheirDayComes() {
        val log = everyOtherWeek()
        // Sunday 06:00 at home: the base, as a habit rather than a routine.
        val sunday = predict(log, at(56, 6), home.lat to home.lon, home, base)
        assertEquals("Base", sunday?.to?.name)
        assertEquals(Why.HABIT, sunday?.why)
        // Thursday 15:00 at the base: home.
        val thursday = predict(log, at(67, 15), base.lat to base.lon, home, base)
        assertEquals("Home", thursday?.to?.name)
        assertEquals(Why.HABIT, thursday?.why)
    }

    @Test fun nothingFromTheFuture() {
        val log = (0 until 10).map { from(home, 40 + it, 8, gym) }
        assertNull(predict(log, at(20, 8), home.lat to home.lon))
    }
}
