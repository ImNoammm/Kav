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
// about this hour, on this kind of day, from about here. Nothing until the log holds enough to go by, and nothing where no
// place clearly stands out.
object RoutePredictor {
    // One search that found routes: when the trip was for (epoch ms), where it started and where to.
    class Searched(val at: Long, val fromLat: Double, val fromLon: Double, val to: Transit.Place)

    // Enough to go by: this many searches over at least this many days.
    const val MIN_SEARCHES = 8
    const val MIN_SPAN_DAYS = 7

    // A habit: at least this many searches like now to the place, or searches at about this hour on this many different
    // days of the week, and this share of the searches like now.
    const val MIN_SUPPORT = 3
    const val MIN_SHARE = 0.45
    // A search like now: within about an hour, on the same weekday, from about here. Another day of the same kind
    // (workday or weekend) at the very same hour isn't, so a Sunday-only trip isn't suggested on Tuesday.
    private const val SUPPORT_LIKENESS = 0.45
    // At about this hour on this kind of day, whichever the weekday.
    private const val SAME_HOUR_LIKENESS = 0.3

    // Places this close are the same place; a search from this close started where the rider is; this close to a
    // place the rider is already there.
    const val SAME_PLACE_M = 400.0
    const val SAME_START_M = 1_500.0
    const val THERE_M = 500.0

    private const val DAY_MS = 86_400_000L
    private const val HOUR_SIGMA_MIN = 60.0
    private const val HALF_LIFE_DAYS = 90.0
    const val MAX_AGE_DAYS = 180

    private val ISRAEL: TimeZone = TimeZone.getTimeZone("Asia/Jerusalem")

    fun predict(log: List<Searched>, now: Long, here: Pair<Double, Double>?, zone: TimeZone = ISRAEL): Transit.Place? {
        val past = log.filter { it.at <= now && now - it.at <= MAX_AGE_DAYS * DAY_MS }
        if (!enough(past)) return null
        fun there(p: Transit.Place) = here != null && metres(here.first, here.second, p.lat, p.lon) <= THERE_M
        return habit(past, now, When.of(now, zone), here, zone, ::there)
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
        val weekdays = HashMap<Int, HashSet<Int>>()
        val places = places(log)
        log.forEachIndexed { i, s ->
            val at = When.of(s.at, zone)
            val like = likeness(s, at, nowAt, here)
            val w = like * 0.5.pow((now - s.at).toDouble() / DAY_MS / HALF_LIFE_DAYS)
            total += w
            val p = places[i]
            scores[p] = (scores[p] ?: 0.0) + w
            if (like >= SUPPORT_LIKENESS) support[p] = (support[p] ?: 0) + 1
            if (like >= SAME_HOUR_LIKENESS) weekdays.getOrPut(p) { HashSet() } += at.weekday
        }
        if (total <= 0.0) return null
        // Each place as it was searched for last.
        val latest = log.indices.groupBy { places[it] }.mapValues { (_, ii) -> log[ii.maxBy { log[it].at }].to }
        val (best, score) = scores.filterKeys { !there(latest.getValue(it)) }.maxByOrNull { it.value } ?: return null
        if (maxOf(support[best] ?: 0, weekdays[best]?.size ?: 0) < MIN_SUPPORT || score / total < MIN_SHARE) return null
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

    // A moment as the rider lives it: the weekday (Calendar's, Sunday 1) and the minute of the day.
    private class When(val weekday: Int, val minute: Int) {
        // Israel's working week: Sunday to Thursday.
        val workday: Boolean get() = weekday in Calendar.SUNDAY..Calendar.THURSDAY

        companion object {
            fun of(at: Long, zone: TimeZone): When {
                val c = Calendar.getInstance(zone).apply { timeInMillis = at }
                return When(c.get(Calendar.DAY_OF_WEEK), c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE))
            }
        }
    }

    fun samePlace(a: Transit.Place, b: Transit.Place): Boolean = metres(a.lat, a.lon, b.lat, b.lon) <= SAME_PLACE_M

    internal fun metres(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(la2 - la1)
        val dLon = Math.toRadians(lo2 - lo1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(la1)) * cos(Math.toRadians(la2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }
}
