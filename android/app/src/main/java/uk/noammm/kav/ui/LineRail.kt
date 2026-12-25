package uk.noammm.kav.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Transit
import kotlin.math.abs

// The line that joins the stops of a line's page, with its live buses on it. Each row draws its own stretch, and where a
// bus stands is read only while drawing, so one that glides makes no row again.
internal class LineRail {
    // The buses' newest positions, asked for once for this line and the map over it.
    var spots by mutableStateOf(emptyMap<String, KavLive.Spot>())
    val buses = mutableStateListOf<RailBus>()

    // Each row's dot: how far it is under the row's top (x) and over its foot (y).
    private val dots = HashMap<Int, MutableState<Offset>>()
    fun dot(row: Int): MutableState<Offset> = dots.getOrPut(row) { mutableStateOf(Offset.Unspecified) }

    // How many buses are between a row's stop and the next one's.
    fun between(row: Int): Int = buses.count { it.to?.toInt() == row }

    fun show(found: List<Pair<Transit.Arrival, Double>>, places: List<Float>) {
        val ids = found.map { vehicleMarkId(it.first) }
        buses.forEach { if (it.id !in ids) it.to = null }
        found.forEachIndexed { k, (a, along) ->
            val bus = buses.firstOrNull { it.id == ids[k] } ?: RailBus(ids[k], a, places[k]).also { buses.add(it) }
            bus.arrival = a
            bus.along = along
            bus.to = places[k]
        }
    }
}

// A bus on the line. to: where it is among the rows, 2.5 halfway from the third to the fourth, null once it's gone; at:
// where it's drawn on its way there; shown: how much of its size it has; along: how many metres down the road it is.
internal class RailBus(val id: String, arrival: Transit.Arrival, place: Float) {
    var arrival by mutableStateOf(arrival)
    var along = 0.0
    var to by mutableStateOf<Float?>(place)
    val at = Animatable(place)
    val shown = Animatable(0f)
    var ink by mutableStateOf<State<Color>?>(null)
}

// The calls' places along the road they're on.
private class CallsOnRoad(val calls: List<Pair<Double, Double>>, val path: List<Pair<Double, Double>>, val alongs: DoubleArray)

// Keeps the rail's buses where the line's live ones are. rows: the row of each call. asked: whether newer positions are
// asked for, which the page's map needs.
@Composable
internal fun LiveOnRail(
    rail: LineRail, vehicles: List<Transit.Arrival>, shape: List<Pair<Double, Double>>, calls: List<Pair<Double, Double>>,
    rows: List<Int>, trains: Boolean, asked: Boolean,
) {
    // A train line's trains are where their times put them (KavLive.withTrainsPlaced), which the ministry's positions
    // for them don't change: those can stay where a train stood, with fresh times, while it runs on.
    val spots = rememberKavSpots(remember(vehicles, trains, asked) { if (trains || !asked) emptyList() else KavLive.routesOf(vehicles) })
    SideEffect { rail.spots = spots }
    // Trains are placed straight from station to station, so not on the track.
    val path = if (trains) calls else shape.ifEmpty { calls }
    val reach = if (trains) Double.MAX_VALUE else if (shape.isEmpty()) NO_ROAD_REACH_M else ROAD_REACH_M
    val road by produceState<CallsOnRoad?>(null, calls, path) {
        value = withContext(Dispatchers.Default) { CallsOnRoad(calls, path, callsAlong(calls, path)) }
    }
    LaunchedEffect(rail, vehicles, spots, road, calls, path) {
        val on = road?.takeIf { it.calls == calls && it.path == path } ?: return@LaunchedEffect
        val last = rail.buses.associate { it.id to it.along }
        val (found, places) = withContext(Dispatchers.Default) {
            val found = vehicles.map { KavLive.fresher(it, spots) }.filter { it.hasLocation }.distinctBy(::vehicleMarkId)
                .mapNotNull { a -> railAlong(a.lat to a.lon, a.bearing, path, last[vehicleMarkId(a)], reach)?.let { a to it } }
            found to railPlaces(found.map { it.second }, on.alongs).map { p ->
                val s = p.toInt()
                rows[s] + (p - s) * (rows[s + 1] - rows[s])
            }
        }
        if (places.size == found.size) rail.show(found, places)
    }
    val now = rememberAging(vehicles to spots)
    for (bus in rail.buses) key(bus) { BusOnRail(rail, bus, now) }
}

// One bus's motion: it glides on with its mark on the map, or, too far on for that, goes and comes at its new place.
@Composable
private fun BusOnRail(rail: LineRail, bus: RailBus, now: Long) {
    val a = bus.arrival
    val ink = animateColorAsState(if (a.vehicleStatus == 2) K.problem else freshColour(freshnessOf(a.sampleUtc, now)), tween(220), label = "railBus")
    SideEffect { bus.ink = ink }
    LaunchedEffect(bus.to) {
        val to = bus.to
        if (to == null) {
            bus.shown.animateTo(0f, tween(150))
            rail.buses.remove(bus)
            return@LaunchedEffect
        }
        if (abs(to - bus.at.value) > GLIDE_STOPS) {
            bus.shown.animateTo(0f, tween(150))
            bus.at.snapTo(to)
        }
        launch { bus.at.animateTo(to, tween(BUS_GLIDE_MS)) }
        bus.shown.animateTo(1f, tween(220))
    }
}

// A stop's row on the line: its shade when it's the open one, the line over that, the row itself, and the buses by it. A
// bus between two rows is drawn by both, as the later one covers the first. room: the space over and under the row's
// tile; head: the height of the tile's first part, the dot in its middle.
internal fun Modifier.onRail(
    rail: LineRail, row: Int, last: Int, tint: Color, mode: Mode, shade: Color, room: Dp, head: IntArray,
): Modifier = layout { inner, constraints ->
    val placed = inner.measure(constraints)
    val top = room.toPx() + head[0] / 2f
    rail.dot(row).value = Offset(top, placed.height - top)
    layout(placed.width, placed.height) { placed.place(0, 0) }
}.drawWithContent {
    val own = rail.dot(row).value
    val x = RAIL_X.toPx().let { if (layoutDirection == LayoutDirection.Rtl) size.width - it else it }
    val space = room.toPx()
    if (shade.alpha > 0f) drawRoundRect(shade, Offset(0f, space), Size(size.width, size.height - 2 * space), CornerRadius(K.rTile.toPx()))
    if (last > 0) drawLine(tint, Offset(x, if (row == 0) own.x else 0f), Offset(x, if (row == last) own.x else size.height), 3.dp.toPx())
    drawContent()
    val r = 11.dp.toPx()
    for (bus in rail.buses) {
        val at = bus.at.value
        val before = at.toInt()
        val share = at - before
        // A row not laid out yet is taken to be like this one.
        val y = when (before) {
            row -> own.x + share * (own.y + rail.dot(row + 1).value.let { if (it.isSpecified) it.x else own.x })
            row - 1 -> own.x - (1 - share) * (own.x + rail.dot(row - 1).value.let { if (it.isSpecified) it.y else own.y })
            else -> continue
        }
        val ink = bus.ink?.value
        if (ink == null || y < -r || y > size.height + r) continue
        val middle = Offset(x, y)
        scale(bus.shown.value, middle) {
            drawCircle(K.bg, r, middle)
            drawCircle(ink, 9.dp.toPx(), middle)
            drawModeMark(mode, middle, 12.dp.toPx())
        }
    }
}

// What TalkBack hears of the buses between a stop and the next.
internal fun betweenStops(count: Int, bus: Boolean, from: String, to: String): String = if (bus) T.count(
    count, "1 bus between \u2068$from\u2069 and \u2068$to\u2069", "אוטובוס אחד בין \u2068$from\u2069 ל${heMark(to, "־")}\u2068$to\u2069",
    "buses between \u2068$from\u2069 and \u2068$to\u2069", "אוטובוסים בין \u2068$from\u2069 ל${heMark(to, "־")}\u2068$to\u2069",
) else T.count(
    count, "1 train between \u2068$from\u2069 and \u2068$to\u2069", "רכבת אחת בין \u2068$from\u2069 ל${heMark(to, "־")}\u2068$to\u2069",
    "trains between \u2068$from\u2069 and \u2068$to\u2069", "רכבות בין \u2068$from\u2069 ל${heMark(to, "־")}\u2068$to\u2069",
)

// How many metres along the road each call is, none before the one it follows: a street the way passes twice is met first
// on its first pass.
internal fun callsAlong(calls: List<Pair<Double, Double>>, path: List<Pair<Double, Double>>): DoubleArray {
    var from = 0.0
    return DoubleArray(calls.size) { i -> alongNext(calls[i], path, from).coerceAtLeast(from).also { from = it } }
}

// How many metres along the road a bus is: on from where it last was (last), else where the road first passes it, or
// passes it the way the bus is heading. Null when it's off the road by more than reach.
internal fun railAlong(at: Pair<Double, Double>, bearing: Int, path: List<Pair<Double, Double>>, last: Double?, reach: Double): Double? {
    last?.let { alongFrom(at, path, it, reach) }?.let { return it }
    if (path.size < 2 || distanceToPath(at.first, at.second, path) > reach) return null
    fun heads(along: Double): Boolean {
        val way = bearingAt(path, along) ?: return true
        return bearing < 0 || abs(((bearing - way) % 360f + 540f) % 360f - 180f) < 90f
    }
    val first = alongNext(at, path)
    return if (heads(first)) first else alongFrom(at, path, first + NEXT_PASS_M, reach)?.takeIf(::heads) ?: first
}

// Where buses that many metres along the road stand among the calls: the call before each and the share of the way to the
// next, kept clear of both calls' dots. One at a call is still before it until it's AT_STOP_M past. Buses close together
// stand a little apart, so each is seen.
internal fun railPlaces(alongs: List<Double>, calls: DoubleArray): List<Float> {
    if (calls.size < 2) return emptyList()
    val out = FloatArray(alongs.size) { k ->
        val before = calls.indexOfLast { it + AT_STOP_M <= alongs[k] }.coerceIn(0, calls.size - 2)
        val gap = calls[before + 1] - calls[before]
        val share = if (gap <= 0) 0.0 else ((alongs[k] - calls[before]) / gap).coerceIn(0.0, 1.0)
        before + DOT_CLEAR + (1 - 2 * DOT_CLEAR) * share.toFloat()
    }
    for ((before, group) in out.indices.groupBy { out[it].toInt() }) {
        if (group.size < 2) continue
        val front = group.sortedByDescending { alongs[it] }
        val apart = minOf(BUSES_APART, (1 - 2 * DOT_CLEAR) / (front.size - 1))
        for (k in 1 until front.size) out[front[k]] = minOf(out[front[k]], out[front[k - 1]] - apart)
        front.forEachIndexed { k, b -> out[b] = maxOf(out[b], before + DOT_CLEAR + (front.size - 1 - k) * apart) }
    }
    return out.toList()
}

// The middle of a row's dot from the row's start: its padding and half the dots' column (PageStops).
private val RAIL_X = K.gap3 + 9.dp
// As the map glides a vehicle (TileMap), and how many stops on it still does.
private const val BUS_GLIDE_MS = 800
private const val GLIDE_STOPS = 3f
// How far off the line's road a bus is still on it; with no road to go by, off the straight way from stop to stop.
private const val ROAD_REACH_M = 100.0
private const val NO_ROAD_REACH_M = 300.0
private const val NEXT_PASS_M = 100.0
private const val AT_STOP_M = 30.0
// In shares of the way between two stops: how near a dot a bus stands, and two buses to each other.
private const val DOT_CLEAR = .3f
private const val BUSES_APART = .2f
