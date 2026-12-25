package uk.noammm.kav.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.RecentRoutes
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.nextDepartures
import uk.noammm.kav.loadNet
import kotlin.math.ceil

// What the phone alone can still offer for a trip no planner answered for: the ways between its two places the rider kept
// or last looked at, each with its next departures, and the stop nearest the start, whose board is in the timetable on
// the phone. Kav plans nothing on the phone, so a trip it has never shown gets the stop alone.
internal class OfflineOffer(val net: Net, val ways: List<KnownWay>, val station: Station?)

// A way kept on the phone, the stop its first ride leaves from, and when that ride's lines next leave there.
internal class KnownWay(val journey: ActiveJourney, val stop: Int, val departures: List<Transit.Departure>)

// How far a kept trip's end can be from the search's and still be the same place.
private const val SAME_PLACE_M = 300.0
private const val MOST_WAYS = 2

// The kept trips that go from from to to, in their order, each way once, for a rider setting out at at: the departures
// are those they can still walk to.
internal fun knownWays(
    net: Net, kept: List<ActiveJourney>, from: Pair<Double, Double>, to: Pair<Double, Double>, at: Long,
): List<KnownWay> = kept.mapNotNull { journey ->
    val trip = journey.trip
    val start = trip.legs.firstOrNull { it.shape.isNotEmpty() }?.shape?.firstOrNull() ?: return@mapNotNull null
    val end = trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull() ?: return@mapNotNull null
    if (metres(start.first, start.second, from.first, from.second) > SAME_PLACE_M ||
        metres(end.first, end.second, to.first, to.second) > SAME_PLACE_M) return@mapNotNull null
    val r = journey.resolved
    val ride = trip.rides.firstOrNull() ?: return@mapNotNull null
    val code = r.stop(ride.fromStop)?.ministryCode() ?: return@mapNotNull null
    val stop = net.code.indexOf(code)
    if (code <= 0 || stop < 0) return@mapNotNull null
    val walk = trip.legs.takeWhile { it.kind != Transit.LegKind.RIDE }.filter { it.kind == Transit.LegKind.WALK }.sumOf { it.arr - it.dep }
    val numbers = rideNumbers(ride, r)
    val next = net.nextDepartures(ride, r, at + walk)
        .filter { r.isTrain(ride) || net.rShort[it.route] in numbers }
        .flatMap { it.departures }.distinctBy { it.timeUtc }.sortedBy { it.timeUtc }.take(3)
    if (next.isEmpty()) null else KnownWay(journey, stop, next)
}.distinctBy { way -> way.stop to way.journey.trip.rides.map { rideNumbers(it, way.journey.resolved) } }.take(MOST_WAYS)

// The offer for a search that leaves at departAt (ms, 0 for now); null when the phone has nothing to offer. saved: the
// trips the rider kept. through: the search has stops on the way, which no kept way is told to pass.
internal suspend fun offlineOffer(
    ctx: Context, saved: List<ActiveJourney>, from: Pair<Double, Double>, to: Pair<Double, Double>, departAt: Long, through: Boolean,
): OfflineOffer? {
    // None before the first timetable is on the phone, or with one that can't be read.
    val net = try { loadNet(ctx) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return null }
    return withContext(Dispatchers.Default) {
        val at = if (departAt > 0) departAt / 1000 else System.currentTimeMillis() / 1000
        val kept = if (through) emptyList() else (saved + listOfNotNull(RecentRoutes.latest(ctx))).filter { it.stopovers.isEmpty() }
        val ways = knownWays(net, kept, from, to, at)
        // Its board starts from now, so it says nothing of a trip for later.
        val station = if (departAt > 0) null else nearestStation(net, from.first, from.second)
        OfflineOffer(net, ways, station?.takeIf { s -> ways.none { it.stop in s.stops } })
            .takeIf { it.ways.isNotEmpty() || it.station != null }
    }
}

// The offer on one card: each way by the stop it starts at, its steps and its next departures, then the nearest stop.
// Each row opens its stop's board.
@Composable
internal fun OfflineCard(offer: OfflineOffer, onStop: (Int) -> Unit) {
    val now = rememberNow(10_000) / 1000
    val net = offer.net
    Column(Modifier.fillMaxWidth().panel(K.rCard)) {
        Caption(T("From the timetable", "לפי לוח הזמנים"))
        offer.ways.forEachIndexed { i, way ->
            if (i > 0) Separator()
            StopRow(net, way.stop, onStop) {
                Column {
                    RouteLine(way.journey)
                    DepartureTimes(way.departures, now)
                }
            }
        }
        offer.station?.let { s ->
            if (offer.ways.isNotEmpty()) Separator()
            StopRow(net, s.stop, onStop) {
                val walk = ceil(s.metres / 1.33 / 60).toInt().coerceAtLeast(1)
                Text(distanceLabel(s.metres) + " · " + T("$walk min walk", "$walk דק׳ הליכה"), style = K.type.subhead)
            }
        }
    }
}

@Composable
private fun StopRow(net: Net, stop: Int, onStop: (Int) -> Unit, line: @Composable () -> Unit) {
    val name = net.stopName(stop)
    SuggestionRow(
        name, T("Departures from $name", "יציאות מ$name"), { onStop(stop) },
        leading = { StopGlyphOrPhoto(net, stop, null, kind = stopMode(net, stop)) }, line = line,
    )
}
