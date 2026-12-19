package uk.noammm.kav.ui

import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Transit
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

// Shabbat, when public transport mostly stops: in Israel, from Friday noon to Saturday's nightfall at from, where the
// trip starts.
internal fun inShabbat(epoch: Long, from: Pair<Double, Double>): Boolean {
    val day = KavLive.dayOf(epoch)
    return day == 5 && KavLive.secondOfDay(epoch) >= 12 * 3600 || day == 6 && epoch < nightfall(epoch, from)
}

// When the sun is 8.5 degrees below the horizon at a place in Israel, on the day epoch is in (NOAA's approximation, a
// minute or so): the same as nightfall() in server/live.py, which tags the routes after Shabbat by it.
private fun nightfall(epoch: Long, at: Pair<Double, Double>): Long {
    // Noon in Israel is the same date in UTC.
    val noon = epoch - KavLive.secondOfDay(epoch) + 12 * 3600
    val g = 2 * PI / 365 * (Instant.ofEpochSecond(noon).atOffset(ZoneOffset.UTC).dayOfYear - 1)
    val eq = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
    val dec = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) -
        0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
    val lat = Math.toRadians(at.first)
    val hour = Math.toDegrees(acos(cos(Math.toRadians(90 + 8.5)) / (cos(lat) * cos(dec)) - tan(lat) * tan(dec)))
    return Math.floorDiv(noon, 86_400L) * 86_400 + (60 * (720 - 4 * (at.second - hour) - eq)).toLong()
}

// A search made during Shabbat that found nothing to ride. searchAt: when the rider wants to leave; from: where.
internal fun nothingOnShabbat(searchAt: Long, from: Pair<Double, Double>, routes: List<Transit.Itinerary>): Boolean =
    inShabbat(searchAt, from) && routes.none { it.rides.isNotEmpty() }

internal val SHABBAT_NOTHING get() = T(
    "No public transport during Shabbat. Try a time after it ends.",
    "אין תחבורה ציבורית בשבת. נסו שעה אחרי צאת השבת.",
)
