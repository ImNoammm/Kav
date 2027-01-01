package uk.noammm.kav.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.RailPlatforms
import uk.noammm.kav.data.Transit

// The road a route takes, from Kav's server: empty until it comes, or if the route has none.
@Composable
internal fun rememberKavShape(route: Int): List<Pair<Double, Double>> = rememberKavRoad(route).road

// missed: a try for it has ended without one.
internal class KavRoad(val road: List<Pair<Double, Double>>, val missed: Boolean)

@Composable
@android.annotation.SuppressLint("ProduceStateDoesNotAssignValue")
internal fun rememberKavRoad(route: Int): KavRoad = androidx.compose.runtime.key(route, KavLive.source, KavLive.server) {
    val shape by produceState(KavRoad(KavLive.shapeNow(route), route <= 0)) {
        if (route <= 0) return@produceState
        // One that didn't come is asked for again within a second: a request lost on the way is the usual reason, and until
        // it's here the map has nothing of the line, or its stops alone. Then less and less often, for as long as it's
        // wanted: the server may be restarting.
        var wait = 0L
        while (value.road.isEmpty()) {
            delay(wait)
            val road = withContext(Dispatchers.IO) { runCatching { KavLive.shape(route) }.getOrNull() }?.takeIf { it.size >= 2 }
            if (road != null) value = KavRoad(road, false) else if (!value.missed) value = KavRoad(emptyList(), true)
            wait = (wait * 2).coerceIn(700, 30_000)
        }
        // One kept from before the last night shows at once, and then today's: a line's road changes from one day to another.
        withContext(Dispatchers.IO) { runCatching { KavLive.shapeToday(route) }.getOrNull() }?.takeIf { it.size >= 2 && it != value.road }?.let { value = KavRoad(it, false) }
    }
    shape
}

// Bus positions from Kav's server for these routes while the screen is on, asked again when the
// server expects newer ones.
@Composable
internal fun rememberKavSpots(routes: List<Int>): Map<String, KavLive.Spot> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val asked = remember(routes) { routes.distinct().take(KavLive.FOLLOW_MAX).sorted() }
    // Each refresh can bring a slightly different set of routes; that alone asks no more than every 10 s.
    val last = remember { longArrayOf(0L) }
    val spots by produceState(emptyMap<String, KavLive.Spot>(), asked, lifecycle, KavLive.source, KavLive.server) {
        value = emptyMap()
        if (asked.isEmpty()) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay((last[0] + 10_000 - System.currentTimeMillis()).coerceIn(0, 10_000))
            while (true) {
                last[0] = System.currentTimeMillis()
                val wait = try {
                    val answer = withContext(Dispatchers.IO) { KavLive.ask(asked) }
                    value = answer.spots
                    answer.next - System.currentTimeMillis() / 1000
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    30L
                }
                delay(wait.coerceIn(5, 30) * 1000L)
            }
        }
    }
    return spots
}

// How fresh a bus's position is, coloured as the search results colour live times: green, yellow, red.
internal enum class Freshness { LIVE, ESTIMATED, OFF }

internal fun freshnessOf(sampleUtc: Long, now: Long): Freshness = when {
    now - sampleUtc < KavLive.FRESH_S -> Freshness.LIVE
    now - sampleUtc < KavLive.STALE_S -> Freshness.ESTIMATED
    else -> Freshness.OFF
}

// The second the marks of these positions are colored by: when they came, and again every AGE_MS for as long as nothing
// newer does. Colored only as answers came, they stayed green on a map whose answers had stopped.
@Composable
internal fun rememberAging(positions: Any?): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var quiet by remember { mutableIntStateOf(0) }
    LaunchedEffect(positions, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { delay(AGE_MS); quiet++ } }
    }
    return remember(positions, quiet) { System.currentTimeMillis() / 1000 }
}

// Longer than the answers are apart, so nothing is drawn again between them.
private const val AGE_MS = 20_000L

internal fun freshColour(f: Freshness): androidx.compose.ui.graphics.Color = when (f) {
    Freshness.LIVE -> K.realtime
    Freshness.ESTIMATED -> K.problem
    Freshness.OFF -> K.critical
}

// The same for a vehicle drawn on a map, in the colours of the map under it (MapInk).
internal fun mapFreshColour(f: Freshness): androidx.compose.ui.graphics.Color = when (f) {
    Freshness.LIVE -> MapInk.icons.realtime
    Freshness.ESTIMATED -> MapInk.icons.problem
    Freshness.OFF -> MapInk.icons.critical
}

// What a bus card says about a position it has: a live one by how long ago it came, to the second.
internal fun locationHeadline(sampleUtc: Long, now: Long): Pair<String, androidx.compose.ui.graphics.Color> =
    when (freshnessOf(sampleUtc, now)) {
        Freshness.LIVE -> updatedAgo(now - sampleUtc) to K.realtime
        Freshness.ESTIMATED -> T("Location is estimated", "המיקום משוער") to K.problem
        Freshness.OFF -> T("Location may not be accurate", "ייתכן שהמיקום אינו מדויק") to K.critical
    }

internal fun updatedAgo(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return if (s < 60) T("Location updated $s s ago", "המיקום עודכן לפני $s שנ׳")
    else T("Location updated ${s / 60} min ago", "המיקום עודכן לפני ${T.heMin(s / 60)}")
}

// Whether a bus really stands, as the map holds it (BusRoad.learnedEstimate): it reported speed 0 before its trip's first
// departure, or HELD_AFTER_S or more at one spot. Of all the buses at speed 0, most have moved on 30 s later.
internal fun standsStill(a: Transit.Arrival): Boolean {
    if (a.speed != 0) return false
    val first = a.firstUtc.takeIf { it > 0 } ?: KavLive.firstOf(a.vehicleId) ?: 0
    return a.sampleUtc < first || KavLive.stoodAt(a.vehicleId, a.sampleUtc) >= HELD_AFTER_S
}

// When the bus last reported where it was, and how fast it went then when Kav's server says.
internal fun updatedLabel(a: Transit.Arrival): String {
    val at = clockFormat().format(java.util.Date(a.sampleUtc * 1000))
    val speed = when {
        !a.hasLocation || a.speed < 0 -> ""
        standsStill(a) -> T(" · standing still", " · עומד במקום")
        else -> T(" · ${a.speed} km/h", " · ${a.speed} קמ״ש")
    }
    return T("Location updated: $at", "המיקום עודכן: $at") + speed
}

// The line under a bus card's headline: when the headline already says how long ago the position came, only how fast
// the bus went (or nothing), so "Location updated" is said once.
internal fun updatedLine(a: Transit.Arrival, headline: String, now: Long): String? {
    if (headline != updatedAgo(now - a.sampleUtc)) return updatedLabel(a)
    return when {
        !a.hasLocation || a.speed < 0 -> null
        standsStill(a) -> T("Standing still", "עומד במקום")
        else -> T("${a.speed} km/h", "${a.speed} קמ״ש")
    }
}

// A trip's live layer with its buses where Kav's server last saw them, when that's newer.
@Composable
internal fun rememberFresher(trip: Transit.Itinerary, r: Transit.Resolved): Transit.Resolved {
    val routes = remember(trip, r.live) { KavLive.tripRoutes(trip, r) }
    val spots = rememberKavSpots(routes)
    return remember(r, spots) { if (spots.isEmpty()) r else r.withLive(KavLive.fresher(r.live, spots)) }
}

// A bus station's platforms come from the timetable, so a trip with a bus has it loaded. A train's platforms that
// neither the plan nor live times give are asked of the railway (RailPlatforms).
@Composable
internal fun PlannedPlatforms(trip: Transit.Itinerary, r: Transit.Resolved) {
    val app = LocalContext.current.applicationContext
    val buses = remember(trip, r.lines) { trip.rides.flatMap { it.options }.any { !r.isTrain(it) } }
    LaunchedEffect(buses) { if (buses) runCatching { uk.noammm.kav.loadNet(app) } }
    LaunchedEffect(trip) {
        val trains = trip.rides.mapNotNull(r::railAsk)
        if (trains.isNotEmpty()) withContext(Dispatchers.IO) {
            trains.forEach(RailPlatforms::ask)
        }
    }
}

// The trains a trip still has to board, asked of the railway again every KEEP_MS while the trip is in front, the wait on
// the platform too: a platform the railway changes is then the one the cards show, not the one the plan made.
@Composable
internal fun KeepPlatforms(trip: Transit.Itinerary, r: Transit.Resolved) {
    val resolved by rememberUpdatedState(r)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(trip, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val trains = resolved.trainsToKeep(trip.rides, System.currentTimeMillis() / 1000)
                if (trains.isNotEmpty()) withContext(Dispatchers.IO) { trains.forEach(RailPlatforms::ask) }
                delay(KEEP_MS)
            }
        }
    }
}

private const val KEEP_MS = 120_000L
