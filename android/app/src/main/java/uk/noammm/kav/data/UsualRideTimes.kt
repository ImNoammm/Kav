package uk.noammm.kav.data

import java.time.LocalTime
import kotlin.math.abs
import uk.noammm.kav.data.SavedTripReminderTimes as Days

// The watch on a usual ride on plain values, with nothing Android in it: when the rider usually leaves, when to look, and
// whether something is wrong with the bus. UsualRides reads the phone and the server into these, and posts what comes back.
// All times are epoch seconds but where said.
internal object UsualRideTimes {
    // Looked at this long before the usual time to leave, and once more. No later than LATEST after it: by then the rider is
    // on their way. A look this soon after another isn't made: the usual time moves a little with each search.
    const val FIRST = 20 * 60L
    const val SECOND = 5 * 60L
    const val LATEST = 5 * 60L
    const val APART = 10 * 60L

    // How far from the hour the watch was set at a search still tells its usual time, in minutes.
    private const val AROUND = 90

    // When the rider usually leaves on each day of the week (0 Sunday) the ride is a habit of, in minutes of the day: the middle
    // one of that day's searches, or with too few of them of the same kind of day's. minute: when they set the watch, so a
    // ride to the same place at another hour isn't mixed in. The habit is what Home suggests by, so the two never differ.
    fun habit(log: List<RoutePredictor.Searched>, start: Pair<Double, Double>, to: Transit.Place, minute: Int, now: Long): Map<Int, Int> {
        if (!RoutePredictor.enough(log)) return emptyMap()
        fun off(at: Long) = Math.floorMod(Days.minuteOfDay(at / 1000) - minute + 720, 1440) - 720
        fun day(at: Long) = Days.date(at / 1000).dayOfWeek.value % 7
        val near = log.filter {
            RoutePredictor.samePlace(it.to, to) && abs(off(it.at)) <= AROUND &&
                RoutePredictor.metres(it.fromLat, it.fromLon, start.first, start.second) <= RoutePredictor.SAME_START_M
        }
        return (1L..7L).mapNotNull { ahead ->
            val date = Days.date(now).plusDays(ahead)
            val d = date.dayOfWeek.value % 7
            val own = near.filter { day(it.at) == d }
            val like = if (own.size >= RoutePredictor.MIN_SUPPORT) own else near.filter { (day(it.at) <= 4) == (d <= 4) }
            if (like.isEmpty()) return@mapNotNull null
            val usual = Math.floorMod(minute + like.map { off(it.at) }.sorted()[like.size / 2], 1440)
            val place = RoutePredictor.predict(log, Days.on(date, clock(usual)) * 1000, start)
            if (place != null && RoutePredictor.samePlace(place, to)) d to usual else null
        }.toMap()
    }

    private fun clock(minute: Int): LocalTime = LocalTime.of(minute / 60, minute % 60)

    // The usual times to leave from yesterday to a week on.
    private fun leaves(days: Map<Int, Int>, now: Long): List<Long> = (-1L..7L).mapNotNull { ahead ->
        val date = Days.date(now).plusDays(ahead)
        days[date.dayOfWeek.value % 7]?.let { Days.on(date, clock(it)) }
    }

    // checked: when the ride was last looked at. One still to come is from before the clock was set back.
    private fun looks(leave: Long, checked: Long, now: Long): List<Long> =
        listOf(leave - FIRST, leave - SECOND).filter { checked > now || it >= checked + APART }

    // The usual time to leave of the ride a look is due for now, null for none.
    fun due(days: Map<Int, Int>, checked: Long, now: Long): Long? =
        leaves(days, now).firstOrNull { leave -> now <= leave + LATEST && looks(leave, checked, now).any { it <= now } }

    fun next(days: Map<Int, Int>, checked: Long, now: Long): Long? =
        leaves(days, now).flatMap { looks(it, checked, now) }.filter { it > now }.minOrNull()

    // One bus of the ride at its stop: its line (none for a train), the timetable's time, the live one where the bus is
    // really seen on its way (0 otherwise), when it sets out from its first stop, the ministry's name for the line's way, and
    // when its stop's board has it without a live one.
    class Bus(val line: String, val planned: Long, val live: Long = 0, val starts: Long = 0, val way: String = "", val due: Long = planned) {
        val at: Long get() = if (live > 0) live else due
    }

    // Late by less than this, the rider waits a little and is told nothing: most buses are a few minutes off, and so is a
    // live time this far ahead.
    const val LATE = 10 * 60L
    // No bus of the line for this long after the usual one.
    const val NONE = 40 * 60L
    // A bus later than this after the usual one is no way to go instead, tomorrow's above all.
    private const val INSTEAD = 90 * 60L
    // The usual bus leaves within this of when the rider gets to the stop, or it's no day of that ride.
    private const val SOON = 3_600L

    enum class Kind { LATE, NONE, NO_SERVICE, SKIPS_START, SKIPS_END }

    // A line the ministry's notice takes out of the ride.
    class Out(val kind: Kind, val notice: String)

    // What is wrong. minutes: how late, or how long with no bus. next: the soonest bus that works, if any; until: when
    // what's said is over.
    class Trouble(val kind: Kind, val line: String, val minutes: Int, val next: Bus?, val until: Long, val notice: String = "")

    // Whether something is wrong with the ride, null when all is well and whenever Kav isn't sure. A bus with no live time
    // counts as coming on time: about half of those the live times miss do come. buses: the timetable's, of every line the ride
    // can be taken by. out: the lines a notice takes out of it. listed: when the server has buses of the ride's lines at the
    // stop, null when its answer can't tell. leave: the usual time to; walkS: the walk to the stop.
    fun trouble(buses: List<Bus>, out: Map<String, Out>, listed: List<Long>?, leave: Long, walkS: Int, now: Long): Trouble? {
        val ready = maxOf(leave, now) + walkS
        val usual = buses.filter { it.planned >= ready }.minByOrNull { it.planned }?.takeIf { it.planned - ready <= SOON } ?: return null
        val until = usual.planned + NONE
        // A line said to have no service while a bus of it is on the road has some.
        val gone = out.filter { (line, o) -> o.kind != Kind.NO_SERVICE || buses.none { it.line == line && it.live > 0 } }
        // Two buses or more that the timetable has and the server doesn't, one of them not out yet: a single one, or ones
        // only unheard since they set out, may well come.
        val missing = buses.filter { it.planned in usual.planned..until && it.line !in gone }
        val none = listed != null && listed.none { it <= until } && missing.size >= 2 && missing.all { it.live == 0L } && missing.any { it.starts > now }
        val next = buses.filter { it.line !in gone && it.at in ready..usual.planned + INSTEAD && !(none && it in missing) }.minByOrNull { it.at }
        if (next != null && next.at - usual.planned < LATE) return null
        val end = next?.at ?: until
        val o = gone[usual.line]
        return when {
            o != null -> Trouble(o.kind, usual.line, 0, next, end, o.notice)
            usual.live - usual.planned >= LATE -> Trouble(Kind.LATE, usual.line, ((usual.live - usual.planned) / 60).toInt(), next, end)
            none -> Trouble(Kind.NONE, usual.line, ((until - now) / 60).toInt(), next, end)
            else -> null
        }
    }

    // What the rider was last told of a ride, and on which day.
    class Told(val day: Long, val kind: Kind, val minutes: Int)

    // Later the same day only something else, or a bus much later than said, is worth telling.
    fun worth(told: Told?, found: Trouble, day: Long): Boolean = told == null || told.day != day || told.kind != found.kind ||
        found.kind == Kind.LATE && found.minutes >= told.minutes + LATE_MORE
    private const val LATE_MORE = 15

    // What a notice does to a ride from one stop to another (their codes) at that time. skipped: the stops the ride's way
    // surely passes by under it. No service in one that says hours isn't sure: works at night leave the morning's bus as it is.
    fun out(n: RideAlerts.Notice, skipped: List<Int>, from: Int, to: Int, at: Long): Out? {
        return when {
            !n.on(at) -> null
            from in skipped -> Out(Kind.SKIPS_START, n.id)
            to in skipped -> Out(Kind.SKIPS_END, n.id)
            n.detour == null && n.label in NO_SERVICE && !HOURS.containsMatchIn(n.title + "\n" + n.body) -> Out(Kind.NO_SERVICE, n.id)
            else -> null
        }
    }
    private val NO_SERVICE = setOf("No service", "אין שירות")
    private val HOURS = Regex("שעות|לילה|לילות|\\bhours\\b|\\bnight|\\d:\\d\\d\\s*(-|\u2013|עד|to|until)\\s*\\d", RegexOption.IGNORE_CASE)
}
