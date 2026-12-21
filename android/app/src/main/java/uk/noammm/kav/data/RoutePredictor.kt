package uk.noammm.kav.data

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Where the rider is likely going now, from the searches they made before (SearchLog): the places they searched for at
// about this hour, on this kind of day, from about here. Saved Home and Work add a routine of their own: work on a workday
// morning, home in the evening, unless the searches show the rider goes there only now and then. Nothing until the log
// holds enough to go by, and nothing where no place clearly stands out.
object RoutePredictor {
    // One search that found routes: when the trip was for (epoch ms), where it started and where to.
    class Searched(val at: Long, val fromLat: Double, val fromLon: Double, val to: Transit.Place)

    enum class Why { HABIT, WORK, HOME }

    class Prediction(val to: Transit.Place, val why: Why)

    // Enough to go by: this many searches over at least this many days.
    const val MIN_SEARCHES = 8
    const val MIN_SPAN_DAYS = 7

    // A habit: at least this many searches like now to the place, and this share of the searches like now.
    const val MIN_SUPPORT = 3
    const val MIN_SHARE = 0.45
    // A search like now: within about an hour, on the same weekday, from about here. Another day of the same kind
    // (workday or weekend) at the very same hour isn't, so a Sunday-only trip isn't suggested on Tuesday.
    private const val SUPPORT_LIKENESS = 0.45

    // Places this close are the same place; a search from this close started where the rider is; this close to a
    // place the rider is already there.
    const val SAME_PLACE_M = 400.0
    const val SAME_START_M = 1_500.0
    const val THERE_M = 500.0

    private const val DAY_MS = 86_400_000L
    private const val HOUR_SIGMA_MIN = 60.0
    private const val HALF_LIFE_DAYS = 90.0
    const val MAX_AGE_DAYS = 180

    // The routine windows: work on a workday (Sunday to Thursday) morning, home in the evening, minutes of the day.
    private val WORK_HOURS = 5 * 60 until 11 * 60
    private val HOME_HOURS = 15 * 60 until 23 * 60

    // A routine the searches gainsay: as many searches in its window as this, with less than this share to the place...
    private const val GAINSAY_MIN_SEARCHES = 4
    private const val GAINSAY_SHARE = 0.35
    // ...or searches to the place on at least this many days, usually this many days or more apart.
    private const val OCCASIONAL_MIN_DAYS = 3
    private const val OCCASIONAL_GAP_DAYS = 6

    private val ISRAEL: TimeZone = TimeZone.getTimeZone("Asia/Jerusalem")

    fun predict(
        log: List<Searched>,
        now: Long,
        here: Pair<Double, Double>?,
        home: Transit.Place?,
        work: Transit.Place?,
        zone: TimeZone = ISRAEL,
    ): Prediction? {
        val past = log.filter { it.at <= now && now - it.at <= MAX_AGE_DAYS * DAY_MS }
        if (!enough(past)) return null
        val nowAt = When.of(now, zone)
        fun there(p: Transit.Place) = here != null && metres(here.first, here.second, p.lat, p.lon) <= THERE_M

        habit(past, now, nowAt, here, zone, ::there)?.let { return Prediction(it, Why.HABIT) }

        if (work != null && nowAt.workday && nowAt.minute in WORK_HOURS && !there(work) &&
            !gainsaid(past, work, zone) { it.workday && it.minute in WORK_HOURS }) return Prediction(work, Why.WORK)
        if (home != null && nowAt.minute in HOME_HOURS && !there(home) &&
            !gainsaid(past, home, zone) { it.minute in HOME_HOURS }) return Prediction(home, Why.HOME)
        return null
    }

    fun enough(log: List<Searched>): Boolean {
        if (log.size < MIN_SEARCHES) return false
        return log.maxOf { it.at } - log.minOf { it.at } >= MIN_SPAN_DAYS * DAY_MS
    }

    // The place searched for most at times and from places like now, if it clearly stands out; never the one the rider
    // is at.
    private fun habit(
        log: List<Searched>, now: Long, nowAt: When, here: Pair<Double, Double>?, zone: TimeZone,
        there: (Transit.Place) -> Boolean,
    ): Transit.Place? {
        var total = 0.0
        val scores = HashMap<Int, Double>()
        val support = HashMap<Int, Int>()
        val places = places(log)
        log.forEachIndexed { i, s ->
            val like = likeness(s, When.of(s.at, zone), nowAt, here)
            val w = like * 0.5.pow((now - s.at).toDouble() / DAY_MS / HALF_LIFE_DAYS)
            total += w
            val p = places[i]
            scores[p] = (scores[p] ?: 0.0) + w
            if (like >= SUPPORT_LIKENESS) support[p] = (support[p] ?: 0) + 1
        }
        if (total <= 0.0) return null
        // Each place as it was searched for last.
        val latest = log.indices.groupBy { places[it] }.mapValues { (_, ii) -> log[ii.maxBy { log[it].at }].to }
        val (best, score) = scores.filterKeys { !there(latest.getValue(it)) }.maxByOrNull { it.value } ?: return null
        if ((support[best] ?: 0) < MIN_SUPPORT || score / total < MIN_SHARE) return null
        return latest.getValue(best)
    }

    // How like now a search was, 0 to 1: as near the hour, on the same weekday (or kind of day), from about here.
    private fun likeness(s: Searched, at: When, now: When, here: Pair<Double, Double>?): Double {
        val apart = abs(at.minute - now.minute).let { min(it, 1440 - it) }.toDouble()
        val hour = exp(-(apart * apart) / (2 * HOUR_SIGMA_MIN * HOUR_SIGMA_MIN))
        val day = when {
            at.weekday == now.weekday -> 1.0
            at.workday == now.workday -> 0.4
            else -> 0.1
        }
        val from = if (here == null) 1.0
            else if (metres(here.first, here.second, s.fromLat, s.fromLon) <= SAME_START_M) 1.0 else 0.25
        return hour * day * from
    }

    // Each search's place, as an index: searches to within SAME_PLACE_M of a place's latest search are to that place.
    private fun places(log: List<Searched>): IntArray {
        val order = log.indices.sortedByDescending { log[it].at }
        val centres = ArrayList<Transit.Place>()
        val out = IntArray(log.size)
        for (i in order) {
            val to = log[i].to
            val k = centres.indexOfFirst { metres(it.lat, it.lon, to.lat, to.lon) <= SAME_PLACE_M }
            out[i] = if (k >= 0) k else { centres += to; centres.lastIndex }
        }
        return out
    }

    // Whether the searches show the rider doesn't keep the routine to the place: in its window they mostly go elsewhere,
    // or they go there only now and then (days apart, say a week or two).
    private fun gainsaid(log: List<Searched>, place: Transit.Place, zone: TimeZone, window: (When) -> Boolean): Boolean {
        fun toPlace(s: Searched) = metres(s.to.lat, s.to.lon, place.lat, place.lon) <= SAME_PLACE_M
        val inWindow = log.filter { window(When.of(it.at, zone)) }
        if (inWindow.size >= GAINSAY_MIN_SEARCHES && inWindow.count(::toPlace).toDouble() / inWindow.size < GAINSAY_SHARE)
            return true
        val days = log.filter(::toPlace).map { When.of(it.at, zone).day }.distinct().sorted()
        if (days.size < OCCASIONAL_MIN_DAYS) return false
        val gaps = days.zipWithNext { a, b -> b - a }.sorted()
        return gaps[gaps.size / 2] >= OCCASIONAL_GAP_DAYS
    }

    // A moment as the rider lives it: the day (counted from the epoch, in the zone), the weekday (Calendar's, Sunday 1),
    // and the minute of the day.
    private class When(val day: Long, val weekday: Int, val minute: Int) {
        // Israel's working week: Sunday to Thursday.
        val workday: Boolean get() = weekday in Calendar.SUNDAY..Calendar.THURSDAY

        companion object {
            fun of(at: Long, zone: TimeZone): When {
                val c = Calendar.getInstance(zone).apply { timeInMillis = at }
                val day = (at + zone.getOffset(at)) / DAY_MS
                return When(day, c.get(Calendar.DAY_OF_WEEK), c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE))
            }
        }
    }

    fun samePlace(a: Transit.Place, b: Transit.Place): Boolean = metres(a.lat, a.lon, b.lat, b.lon) <= SAME_PLACE_M

    private fun metres(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(la2 - la1)
        val dLon = Math.toRadians(lo2 - lo1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(la1)) * cos(Math.toRadians(la2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }
}
