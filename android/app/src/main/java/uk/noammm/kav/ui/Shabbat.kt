package uk.noammm.kav.ui

import uk.noammm.kav.data.Transit
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

private val ISRAEL_ZONE: ZoneId = ISRAEL.toZoneId()
// The Hebrew calendar's first day, HEBREW_EPOCH in server/live.py.
private val HEBREW_EPOCH: LocalDate = LocalDate.ofEpochDay(-2_092_590)

// Shabbat and the holidays, when most lines stop (some run on: Haifa's, Nazareth's, Eilat's, the cities' weekend lines,
// shared taxis): the days off in a row a time falls in, or on the afternoon before, when most stop early. shabbat,
// holiday: which they are (a holiday on Shabbat itself is Shabbat).
internal class DaysOff(val before: Boolean, val shabbat: Boolean, val holiday: Boolean) {
    // Never that there is no public transport: only that a search found none, and why that may be.
    val note get() = when {
        shabbat && holiday && before -> T(
            "Most lines stop early before Shabbat and the holiday. Try a time after they end.",
            "רוב הקווים מסיימים מוקדם לפני השבת והחג. בחרו שעה שאחרי צאתם.",
        )
        shabbat && holiday -> T(
            "Most lines don't run on Shabbat and the holiday. Try a time after they end.",
            "רוב הקווים לא פועלים בשבת ובחג. בחרו שעה שאחרי צאתם.",
        )
        holiday && before -> T(
            "Most lines stop early before the holiday. Try a time after it ends.",
            "רוב הקווים מסיימים מוקדם בערב חג. בחרו שעה שאחרי צאת החג.",
        )
        holiday -> T(
            "Most lines don't run on the holiday. Try a time after it ends.",
            "רוב הקווים לא פועלים בחג. בחרו שעה שאחרי צאת החג.",
        )
        before -> T(
            "Most lines stop early on Fridays. Try a time after Shabbat ends.",
            "רוב הקווים מסיימים מוקדם ביום שישי. בחרו שעה שאחרי צאת השבת.",
        )
        else -> T(
            "Most lines don't run on Shabbat. Try a time after it ends.",
            "רוב הקווים לא פועלים בשבת. בחרו שעה שאחרי צאת השבת.",
        )
    }
}

// The days off at a time, from noon the day before them to the nightfall they end at, where the trip starts; else null.
internal fun daysOff(epoch: Long, from: Pair<Double, Double>): DaysOff? {
    val at = Instant.ofEpochSecond(epoch).atZone(ISRAEL_ZONE)
    val today = at.toLocalDate()
    val eve = !dayOff(today)
    if (eve && (at.hour < 12 || !dayOff(today.plusDays(1)))) return null
    var first = if (eve) today.plusDays(1) else today
    while (dayOff(first.minusDays(1))) first = first.minusDays(1)
    var last = first
    while (dayOff(last.plusDays(1))) last = last.plusDays(1)
    if (epoch >= sunDown(last, from, NIGHTFALL)) return null
    val days = generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.toList()
    return DaysOff(
        before = eve && epoch < sunDown(today, from, SUNSET),
        shabbat = days.any { it.dayOfWeek == DayOfWeek.SATURDAY },
        holiday = days.any { it.dayOfWeek != DayOfWeek.SATURDAY },
    )
}

private fun dayOff(day: LocalDate) = day.dayOfWeek == DayOfWeek.SATURDAY || day in holidays(day.year)

// Israel's holidays with no work in a year, as holidays() in server/live.py has them: Pesach's first and seventh days and
// Shavuot (from 15 Nisan, 163 days before Rosh Hashana), both days of Rosh Hashana, Yom Kippur, Sukkot's first day and
// Shmini Atzeret.
internal fun holidays(year: Int): List<LocalDate> =
    hebrewNewYear(year + 3761).let { autumn -> listOf(-163L, -157L, -113L, 0L, 1L, 9L, 14L, 21L).map(autumn::plusDays) }

// The date of 1 Tishrei of a Hebrew year, by the calendar's own arithmetic, as hebrew_new_year() in server/live.py.
private fun hebrewNewYear(year: Int): LocalDate {
    fun elapsed(y: Int): Int {
        val months = (235 * y - 234) / 19
        val days = 29 * months + ((12_084L + 13_753L * months) / 25_920L).toInt()
        return if (3 * (days + 1) % 7 < 3) days + 1 else days
    }
    val was = elapsed(year - 1); val now = elapsed(year); val next = elapsed(year + 1)
    return HEBREW_EPOCH.plusDays(now + if (next - now == 356) 2L else if (now - was == 382) 1L else 0L)
}

// How many degrees below the horizon the sun is at sunset, and at nightfall as server/live.py has it (REST_SUN).
private const val SUNSET = 0.833
private const val NIGHTFALL = 8.5

// When the sun is that far below the horizon in the evening at a place in Israel (NOAA's approximation, a minute or
// so): the same as nightfall() in server/live.py, which tags the routes after Shabbat or a holiday by it.
private fun sunDown(day: LocalDate, at: Pair<Double, Double>, below: Double): Long {
    val g = 2 * PI / 365 * (day.dayOfYear - 1)
    val eq = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
    val dec = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) -
        0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
    val lat = Math.toRadians(at.first)
    val hour = Math.toDegrees(acos(cos(Math.toRadians(90 + below)) / (cos(lat) * cos(dec)) - tan(lat) * tan(dec)))
    return day.atStartOfDay().toEpochSecond(ZoneOffset.UTC) + (60 * (720 - 4 * (at.second - hour) - eq)).toLong()
}

// The days off a search that found nothing to ride was made on, or just before; null when there were none, or a ride
// was found. searchAt: when the rider wants to leave; from: where.
internal fun nothingOnDaysOff(searchAt: Long, from: Pair<Double, Double>, routes: List<Transit.Itinerary>): DaysOff? =
    if (routes.any { it.rides.isNotEmpty() }) null else daysOff(searchAt, from)

// Whether a search found a walk of ten minutes at most all the way: with no ride beside it, nobody needs one.
internal fun shortWalk(routes: List<Transit.Itinerary>): Boolean =
    routes.any { t -> t.legs.all { it.kind == Transit.LegKind.WALK } && t.arr - t.dep <= 600 }
