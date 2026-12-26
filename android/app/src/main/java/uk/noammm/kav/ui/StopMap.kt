package uk.noammm.kav.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.metronitStops
import uk.noammm.kav.data.nearestStops
import kotlin.math.cos

// A bus on its way to a stop that says where it is: what its row on the board was made from, its mode, and its route's
// name in the timetable (MapBus).
internal class ComingBus(val live: LiveAt, val spot: KavLive.Spot, val mode: Mode, val routeName: String) {
    // Where it was seen last, by whatever asked about it since.
    fun arrival() = KavLive.busArrival(KavLive.Bus(live.key, KavLive.routeOf(live.key) ?: 0, spot))
}

// The buses a stop's rows show, soonest first. No trains: the ministry's place for one can stay where it stood, with a
// fresh time, while it runs on.
internal fun comingBuses(net: Net, lines: List<LineBoard>, each: Int): List<ComingBus> =
    lines.flatMap { it.rows.take(each) }.sortedBy { it.shown }.mapNotNull { row ->
        val live = row.own ?: row.at ?: return@mapNotNull null
        val spot = live.spot ?: return@mapNotNull null
        val route = if (row.own == null) net.tripRoute[net.tripOf(row.c)] else -1
        val type = row.own?.type ?: net.rType[route]
        if (type == 2 || live.key.isEmpty()) null else ComingBus(live, spot, modeOf(type), if (route >= 0) net.rLong[route] else "")
    }.distinctBy { it.live.key }

// How far around its stop the map reaches as it opens, and how far off the rider may be to be on it from the start.
private const val STOP_REACH_M = 300.0
private const val STOP_RIDER_M = 800.0
// How far the stops around are looked up before the map is moved.
private const val STOPS_AROUND_KM = 1.5
// The roads of so many of the soonest buses are asked for, for them to glide along.
private const val STOP_ROADS = 6

// What the map frames: the stop in the middle, and the rider too where they're near it.
internal fun stopFrame(at: Pair<Double, Double>, me: Pair<Double, Double>?): List<Pair<Double, Double>> {
    val away = me?.let { metres(at.first, at.second, it.first, it.second) }?.takeIf { it <= STOP_RIDER_M } ?: 0.0
    val reach = maxOf(STOP_REACH_M, away) / 111_000.0
    val side = reach / cos(Math.toRadians(at.first))
    return listOf(at.first - reach to at.second - side, at.first + reach to at.second + side)
}

// The halos of the buses near what the map looks at (its middle and how far around it, in km), and the rider's with them.
internal fun halosInView(buses: List<MapDot>, rider: List<MapDot>, look: Pair<Pair<Double, Double>, Double>): List<MapDot> {
    val (centre, reach) = look
    fun seen(d: MapDot) = metres(centre.first, centre.second, d.lat, d.lon) <= pickerStopsRadiusM(reach)
    val near = buses.filter(::seen)
    return if (near.isEmpty()) near else near + rider.filter(::seen)
}

// The map behind a stop's page: the stop, marked as Live marks an open one, the stops around it, each a tap away, the
// buses on their way to it, and the rider. stop: its place in the timetable, or an extension's own (RefTable), which has
// the mark of a plain stop.
@Composable
internal fun StopMap(
    net: Net, stop: Int, at: Pair<Double, Double>, buses: List<ComingBus>, modifier: Modifier, contentPadding: PaddingValues,
    me: Pair<Double, Double>?, heading: Float?, onStop: (Int) -> Unit, onBus: (String?) -> Unit,
) {
    val density = LocalDensity.current
    var look by remember { mutableStateOf<Pair<Pair<Double, Double>, Double>?>(null) }
    // Too far out for the stops around, which go as on the picker's map.
    var out by remember { mutableStateOf(false) }
    val around by produceState(emptyList<Int>(), net, look) {
        val (centre, reach) = look ?: (at to STOPS_AROUND_KM)
        value = withContext(Dispatchers.Default) {
            net.metronitStops()
            net.nearestStops(centre.first, centre.second, k = PICKER_STOPS_MAX, radius = pickerStopsRadiusM(reach)).map { it.first }.filter { it != stop }
        }
    }
    val stopsShown = animateFloatAsState(if (out) 0f else 1f, tween(220), label = "stopsAround")
    val geometry = remember(net, around, density.density, MapInk.bg, MapInk.muted, MapInk.icons) { stopMarks(net, around, density.density) }
    // The Metronit's stops are found once a run, over the whole week: not in the page's first frame.
    val mark by produceState<Pair<MapMarker, androidx.compose.ui.graphics.ImageBitmap>?>(null, net, stop, density, MapInk.bg, MapInk.accent, MapInk.icons) {
        withContext(Dispatchers.Default) { net.metronitStops() }
        val (name, image) = stationLook(net, stop)?.let { stationMark(it, density.density, picked = true) } ?: pickedStopMark(null, density)
        value = MapMarker(at.first, at.second, name) to image
    }
    val spots = rememberKavSpots(remember(buses) { buses.mapNotNull { KavLive.routeOf(it.live.key) }.distinct() })
    val shown = remember(buses, spots) { buses.map { KavLive.fresher(it.arrival(), spots) to it } }
    LaunchedEffect(buses) {
        delay(1_000)
        withContext(Dispatchers.IO) {
            buses.mapNotNull { KavLive.routeOf(it.live.key) }.distinct().take(STOP_ROADS).forEach { r -> runCatching { KavLive.shape(r) } }
        }
    }
    val aged = rememberAging(shown)
    val moving = remember(shown, aged, density, MapInk.icons) {
        val names = shown.associate { (a, bus) -> a.vehicleId to bus.routeName }
        vehicleGeometry(shown.map { (a, bus) -> a to bus.mode }, density, routeName = { names[it.vehicleId].orEmpty() })
    }
    val rider = remember(me, heading != null, density, MapInk.text, MapInk.icons) { riderArrowGeometry(me, heading?.let { 0f }, density) }
    // Halos only where the map looks, and the rider's only beside a bus's: every halo pulses, and the map would be drawn
    // thirty times a second for a bus half an hour away.
    val live = remember(moving, rider, look, out) {
        val halos = if (out) moving.halos + rider.halos else halosInView(moving.halos, rider.halos, look ?: (at to STOPS_AROUND_KM))
        moving.copy(halos = halos, images = moving.images + rider.images, together = true)
    }
    val busReach = with(density) { 22.dp.toPx() }
    val stopReach = with(density) { 20.dp.toPx() }
    TileMap(
        // As the page opened: the map doesn't move by itself after that.
        remember { stopFrame(at, me) }, modifier, contentPadding = contentPadding, focusKey = stop, fitMaxZoom = 18.4f,
        geometry = geometry, selection = mark, live = live, rider = rider.markers.firstOrNull(), riderHeading = heading,
        outStops = { stopsShown.value },
        onLook = { centre, reach ->
            val was = look
            val wasOut = out
            out = pickerStopsOff(centre?.let { reach }, wasOut)
            when {
                centre == null -> look = null
                out -> Unit
                pickerLookChanged(was, centre, reach, wasOut) -> look = centre to reach
            }
        },
        lookDelayMs = PICKER_LOOK_DELAY_MS,
        name = "stop page",
        onTap = { to, proj ->
            fun away(la: Double, lo: Double) = (proj.point(la, lo) - to).getDistance()
            // A bus before a stop, as on Live.
            val bus = shown.map { (a, b) -> b.live.key to away(a.lat, a.lon) }.filter { it.second <= busReach }.minByOrNull { it.second }?.first
            onBus(bus)
            if (bus == null && !out) around.map { it to away(net.lat[it], net.lon[it]) }.filter { it.second <= stopReach }.minByOrNull { it.second }
                // The page's own stop is there already.
                ?.takeIf { it.second < away(at.first, at.second) }?.let { onStop(it.first) }
        },
    )
}
