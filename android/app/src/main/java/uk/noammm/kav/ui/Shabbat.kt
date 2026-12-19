package uk.noammm.kav.ui

import android.icu.util.HebrewCalendar
import android.icu.util.TimeZone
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

// Shabbat and the holidays, when public transport mostly stops: the days off in a row a time falls in, or on the
// afternoon before, when it stops early. shabbat, holiday: which they are (a holiday on Shabbat itself is Shabbat).
internal class DaysOff(val before: Boolean, private val shabbat: Boolean, private val holiday: Boolean) {
    val note get() = when {
        shabbat && holiday && before -> T(
            "Public transport stops early today. Try a time after Shabbat and the holiday end.",
            "התחבורה הציבורית מסתיימת היום מוקדם. נסו שעה אחרי צאת השבת והחג.",
        )
        shabbat && holiday -> T(
            "No public transport during Shabbat and the holiday. Try a time after they end.",
            "אין תחבורה ציבורית בשבת ובחג. נסו שעה אחרי שהם מסתיימים.",
        )
        holiday && before -> T(
            "Public transport stops early before the holiday. Try a time after the holiday ends.",
            "בערב חג התחבורה הציבורית מסתיימת מוקדם. נסו שעה אחרי צאת החג.",
        )
        holiday -> T(
            "No public transport during the holiday. Try a time after it ends.",
            "אין תחבורה ציבורית בחג. נסו שעה אחרי צאת החג.",
        )
        before -> T(
            "Public transport stops early on Fridays. Try a time after Shabbat ends.",
            "בימי שישי התחבורה הציבורית מסתיימת מוקדם. נסו שעה אחרי צאת השבת.",
        )
        else -> T(
            "No public transport during Shabbat. Try a time after it ends.",
            "אין תחבורה ציבורית בשבת. נסו שעה אחרי צאת השבת.",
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

private fun dayOff(day: LocalDate) = day.dayOfWeek == DayOfWeek.SATURDAY || holiday(day)

// Israel's holidays with no work, the same as holidays() in server/live.py: both days of Rosh Hashana, Yom Kippur,
// Sukkot's first day, Shmini Atzeret, Pesach's first and seventh days and Shavuot.
private fun holiday(day: LocalDate): Boolean {
    val date = HebrewCalendar(TimeZone.getTimeZone(ISRAEL_ZONE.id))
    date.timeInMillis = day.atTime(12, 0).atZone(ISRAEL_ZONE).toInstant().toEpochMilli()
    val n = date.get(HebrewCalendar.DAY_OF_MONTH)
    return when (date.get(HebrewCalendar.MONTH)) {
        HebrewCalendar.TISHRI -> n == 1 || n == 2 || n == 10 || n == 15 || n == 22
        HebrewCalendar.NISAN -> n == 15 || n == 21
        HebrewCalendar.SIVAN -> n == 6
        else -> false
    }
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
