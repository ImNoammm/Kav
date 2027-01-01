package uk.noammm.kav.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.nextDepartures

// The last ones found for a boarding, kept for this run of the app: a card shown again (Home, the trip) starts from them
// while they're refreshed, instead of saying it's refreshing. For as long as a stop's board keeps its times live (StopSaid.aged).
internal object LastFound {
    private val kept = HashMap<String, Pair<Long, List<Transit.Departure>>>()
    private fun keyOf(ride: Transit.Leg) = "${ride.fromStop}:${ride.toStop}:${ride.lineId}:${ride.tripId}"
    @Synchronized fun of(ride: Transit.Leg, now: Long = upSec()) = kept[keyOf(ride)]?.takeIf { now - it.first <= Transit.STALE_LIVE_S }?.second
    @Synchronized fun keep(ride: Transit.Leg, found: List<Transit.Departure>, now: Long = upSec()) { kept[keyOf(ride)] = now to found }
}

// A boarding's own line's next departures: the plan's while any is still to come; once they've all gone (or are
// cancelled), the line's next ones from the stop, live buses before timetable rows, so its card shows when the line comes
// next. Only its own line: another line is never listed in a line's card.
// ready: when the rider is there, changing to it (readyAt): none that leaves before is listed, as none gone is.
@Composable
internal fun rememberLineDepartures(ride: Transit.Leg, wait: Transit.Leg?, r: Transit.Resolved, now: Long, onTrip: Boolean = false, ready: Long = 0): List<Transit.Departure> {
    val planned = (if (onTrip) r.tripDepartures(ride, wait, now) else r.departures(ride, wait, now)).filter { inTime(it, ready) }
    val upcoming = planned.any { r.stillDue(ride, it, now) && it.state != Transit.TimeState.CANCELED }
    val ctx = LocalContext.current.applicationContext
    var found by remember(ride) { mutableStateOf(LastFound.of(ride)) }
    LaunchedEffect(ride, upcoming, now / 20, KavLive.origin) {
        if (upcoming) return@LaunchedEffect
        // An extension's stop: its own publisher's board, never Kav's server or the ministry's timetable, whose stop with
        // the same code is another stop.
        if (uk.noammm.kav.ext.RefTable.isHandle(ride.fromStop)) {
            val theirs = withContext(Dispatchers.IO) { uk.noammm.kav.ext.Extensions.lineDepartures(ride, now) }
            val next = (theirs as? uk.noammm.kav.ext.Outcome.Ok)?.value.orEmpty()
                .filter { it.timeUtc >= now - 60 }.sortedBy { it.timeUtc }.take(3)
            LastFound.keep(ride, next)
            found = next
            return@LaunchedEffect
        }
        val net = try { uk.noammm.kav.loadNet(ctx) } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return@LaunchedEffect
        }
        val code = r.stop(ride.fromStop)?.code?.toIntOrNull()
        val board = if (KavLive.stopsEnabled && code != null) withContext(Dispatchers.IO) {
            try { KavLive.stops(listOf(code)) } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) { null }
        } else null
        val number = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
        val next = withContext(Dispatchers.Default) {
            net.nextDepartures(ride, r, maxOf(now, ready - CHANGE_LATE_S), board)
                .filter { it.number.ifBlank { net.rShort[it.route] } == number }
                .flatMap { it.departures }.distinctBy { it.timeUtc }.sortedBy { it.timeUtc }.take(3)
        }
        LastFound.keep(ride, next)
        found = next
    }
    return if (upcoming) planned else found?.filter { inTime(it, ready) }?.takeIf { it.isNotEmpty() } ?: planned
}
