package uk.noammm.kav.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.ceil
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Transit

private const val ROUTE_HUE_NUDGE = 34f
private const val ROUTE_HUE_RUNGS = 3

private fun routeBase(ride: Transit.Leg, r: Transit.Resolved, light: Boolean, fallback: Color): Color {
    val info = r.line(ride.lineId) ?: return fallback
    val type = r.routeType(info.agencyId)
    return plateFor(type, info.agencyId)?.fill
        ?: busOperator(type, info.agencyId) { sababusColor(info.number) ?: Operators.of(r, info.agencyId) }?.takeIf(::hued)?.let { onScreen(it, light) }
        ?: fallback
}

private fun turned(base: Color, rung: Int): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(base.toArgb(), hsv)
    hsv[0] = (hsv[0] + ROUTE_HUE_NUDGE * rung).mod(360f)
    hsv[1] = hsv[1].coerceAtLeast(0.55f)
    hsv[2] = hsv[2].coerceAtLeast(0.82f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

// light: whether what they're drawn on is light, the app's pages by default (a map's is MapInk.light); fallback: a ride
// whose line has no colour of its own.
internal fun routeTints(
    rides: List<Transit.Leg>, r: Transit.Resolved, light: Boolean = K.light, fallback: Color = K.route,
): List<Color> {
    var run = 0
    var last: Color? = null
    return rides.map { ride ->
        val base = routeBase(ride, r, light, fallback)
        run = if (base == last) (run + 1).mod(ROUTE_HUE_RUNGS) else 0
        last = base
        if (run == 0) base else turned(base, run)
    }
}

internal fun boardingDots(at: Pair<Double, Double>, tint: Color, core: Color = tint): List<MapDot> = listOf(
    MapDot(at.first, at.second, MapInk.bg, 9f),
    MapDot(at.first, at.second, Color.Transparent, 7f, tint, 2.5f),
    MapDot(at.first, at.second, core, 3.5f),
)

internal fun boardingMarkers(
    rides: List<Transit.Leg>,
    tints: List<Color>,
    r: Transit.Resolved,
    stops: Map<Int, Transit.StopInfo> = r.stops,
): List<MapDot> = boardingStops(rides, tints, stops).flatMap { it.second }

// Where each ride's rings are, where it's boarded and where it's left, on its road. A change at one stop has one ring for
// both rides, between their roads.
private fun rideRings(
    rides: List<Transit.Leg>, stops: Map<Int, Transit.StopInfo>,
): List<Pair<Pair<Double, Double>?, Pair<Double, Double>?>> {
    val board = rides.map { l ->
        (stops[l.fromStop]?.point ?: l.stops.firstOrNull()?.let { stops[it] }?.point ?: l.shape.firstOrNull())
            ?.let { onRoute(it, l.shape) }
    }
    val alight = rides.map { l ->
        (stops[l.toStop]?.point ?: l.stops.lastOrNull()?.let { stops[it] }?.point ?: l.shape.lastOrNull())
            ?.let { onRoute(it, l.shape) }
    }
    val shared = rides.indices.map { i -> alight[i]?.takeIf { changesAt(rides, i) }?.let { between(it, board[i + 1] ?: it) } }
    return rides.indices.map { i -> (shared.getOrNull(i - 1) ?: board[i]) to (shared[i] ?: alight[i]) }
}

// Whether the ride after this one is boarded at the stop this one is left at.
private fun changesAt(rides: List<Transit.Leg>, i: Int) =
    i < rides.lastIndex && rides[i].toStop > 0 && rides[i].toStop == rides[i + 1].fromStop

// board: the colour of each ride's ring where it's boarded, its own (tints) or gray once it's behind the rider.
private fun boardingStops(
    rides: List<Transit.Leg>, tints: List<Color>, stops: Map<Int, Transit.StopInfo>,
    current: Int = 0, board: List<Color> = tints, done: Set<Int> = emptySet(),
): List<Pair<Int, List<MapDot>>> = buildList {
    val rings = rideRings(rides, stops)
    for (i in rides.indices) {
        if (i == 0 || !changesAt(rides, i - 1)) rings[i].first?.let { add(i to boardingDots(it, board[i])) }
        rings[i].second?.let {
            if (!changesAt(rides, i)) add(i to boardingDots(it, tints[i]))
            // Off the first of the two, the stop is only where the next one is boarded.
            else add((if (current > i) i + 1 else i) to boardingDots(it, if (i in done) board[i + 1] else tints[i], board[i + 1]))
        }
    }
}

// How far a leg's end can be from the ring it leads to and still be drawn up to it, straight: the ring is on the ride's
// road, up to 35 m from the stop the walk goes to. Further, a line would cut across blocks.
internal const val JOIN_M = 40.0

internal fun joined(way: List<Pair<Double, Double>>, from: Pair<Double, Double>?, to: Pair<Double, Double>?): List<Pair<Double, Double>> {
    fun near(end: Pair<Double, Double>, ring: Pair<Double, Double>?) =
        ring?.takeIf { metres(end.first, end.second, it.first, it.second) in 0.5..JOIN_M }
    if (way.isEmpty()) return way
    val before = near(way.first(), from); val after = near(way.last(), to)
    return if (before == null && after == null) way else listOfNotNull(before) + way + listOfNotNull(after)
}

// A trip's legs as the map draws them, one line from its start to its end: a walk from the ring of the ride before it to
// the ring of the ride after it, and a ride from ring to ring, also where they aren't on its road (a change's, between two).
// A walk inside a station has no way of its own, and none is made up: its ends have marks (stationMarks).
internal fun tripWays(legs: List<Transit.Leg>, stops: Map<Int, Transit.StopInfo>): List<List<Pair<Double, Double>>> {
    val rides = legs.indices.filter { legs[it].kind != Transit.LegKind.WALK && legs[it].shape.size >= 2 }
    val rings = rides.zip(rideRings(rides.map { legs[it] }, stops)).toMap()
    fun ring(i: Int?) = i?.let { rings[it] }
    return legs.mapIndexed { i, l ->
        if (l.kind == Transit.LegKind.WALK) {
            if (l.pathway) return@mapIndexed l.shape
            val before = (i - 1 downTo 0).firstOrNull { legs[it].kind != Transit.LegKind.WAIT }
            val after = (i + 1..legs.lastIndex).firstOrNull { legs[it].kind != Transit.LegKind.WAIT }
            joined(l.shape, ring(before)?.second, ring(after)?.first)
        } else {
            val (from, to) = rings[i] ?: return@mapIndexed l.shape
            // A road drawn a little past its ring ends there.
            var way = l.shape
            to?.let { alongRoute(it, way) }?.takeIf { pathLength(way) - it in 0.5..JOIN_M }?.let { way = splitRoute(way, it).first }
            from?.let { alongRoute(it, way) }?.takeIf { it in 0.5..JOIN_M }?.let { way = splitRoute(way, it).second }
            fun off(at: Pair<Double, Double>?) = at?.takeIf { distanceToPath(it.first, it.second, way) > 0.5 }
            joined(way, off(from), off(to))
        }
    }
}

// Front to back. Keep the order of the coming rides, then the ones already taken.
internal fun rideOrder(count: Int, current: Int): List<Int> {
    val first = current.coerceIn(0, count)
    return (first until count) + (first - 1 downTo 0)
}

// A trip's stops: where it's boarded and left, and the ones between, all of them together at any zoom.
// Which ones show doesn't turn on the zoom, or they'd come and go in groups under the fingers. Left out for good is one
// at a stop already there, and one on the road of a ride drawn over its own. Later ones in front: the coming ride's.
internal fun tripStops(
    rides: List<Transit.Leg>, order: List<Int>, tints: List<Color>, stops: Map<Int, Transit.StopInfo>,
    gray: List<Pair<Double, Double>>, starts: List<Pair<Double, Double>>,
    intermediate: List<Pair<Int, Pair<Double, Double>>> = emptyList(),
    // The ride the rider is on, its stops behind them, and the rides they are done with: gray, as the road there is.
    riding: Int = -1, passed: Set<Pair<Double, Double>> = emptySet(), done: Set<Int> = emptySet(),
): List<MapDot> {
    val inks = tints.mapIndexed { i, tint -> if (i in done) MapInk.routeIdle else tint }
    val ends = boardingStops(rides, inks, stops, order.firstOrNull() ?: 0,
        inks.mapIndexed { i, ink -> if (i == riding && passed.isNotEmpty()) MapInk.routeIdle else ink }, done)
        .sortedBy { order.indexOf(it.first) }.map { it.second }.distinctBy { it.first().lat to it.first().lon }
    val there = ends.mapTo(ArrayList()) { it.first().lat to it.first().lon }
    val above = ArrayList<List<Pair<Double, Double>>>()
    val beads = ArrayList<List<MapDot>>()
    fun bead(at: Pair<Double, Double>, dots: List<MapDot>) {
        if (there.any { metres(at.first, at.second, it.first, it.second) < SAME_STOP_M }) return
        if (above.any { distanceToPath(at.first, at.second, it) < SAME_STOP_M }) return
        there += at
        beads += dots
    }
    val setOut = starts.distinct().filter { (lat, lon) -> there.none { metres(lat, lon, it.first, it.second) < SAME_STOP_M } }
    for (i in order) {
        for ((ride, at) in intermediate) if (ride == i) {
            val tint = if (i == riding && at in passed) MapInk.routeIdle else inks[i]
            bead(at, listOf(MapDot(at.first, at.second, MapInk.bg, 6f),
                MapDot(at.first, at.second, Color.Transparent, 3.5f, tint, 2f)))
        }
        above += rides[i].shape
    }
    for (at in gray) bead(at, greyStopDots(listOf(at)))
    return beads.asReversed().flatten() + setOut.flatMap { (lat, lon) ->
        listOf(MapDot(lat, lon, MapInk.bg, 7f), MapDot(lat, lon, Color.Transparent, 5f, MapInk.text, 2f))
    } + ends.asReversed().flatten()
}

internal const val SAME_STOP_M = 15.0

// The walk inside a station has no path, so each end gets a mark instead of a line.
internal enum class StationPoint { ENTRANCE, EXIT, PLATFORM }

internal class StationMark(
    val lat: Double,
    val lon: Double,
    val point: StationPoint,
    val mode: Mode = Mode.TRAIN,
    val tint: Color = MapInk.route,
)

internal fun stationMarks(
    legs: List<Transit.Leg>,
    rides: List<Transit.Leg>,
    tints: List<Color>,
    r: Transit.Resolved,
): List<StationMark> {
    val out = ArrayList<StationMark>()
    for (i in legs.indices) {
        if (!legs[i].pathway) continue
        val before = legs.subList(0, i).lastOrNull { !it.pathway && it.kind != Transit.LegKind.WAIT }
        val after = legs.subList(i + 1, legs.size).firstOrNull { !it.pathway && it.kind != Transit.LegKind.WAIT }
        for ((leg, ending) in listOf(before to true, after to false)) {
            if (leg == null) continue
            val (lat, lon) = (if (ending) leg.shape.lastOrNull() else leg.shape.firstOrNull()) ?: continue
            out.add(
                if (leg.kind == Transit.LegKind.WALK) {
                    StationMark(lat, lon, if (ending) StationPoint.ENTRANCE else StationPoint.EXIT)
                } else StationMark(
                    lat, lon, StationPoint.PLATFORM, modeOf(r.routeType(r.line(leg.lineId)?.agencyId ?: -1)),
                    tints.getOrElse(rides.indexOfFirst { it === leg }) { MapInk.route },
                ),
            )
        }
    }
    return out.distinctBy { Triple(it.lat, it.lon, it.point) }
}

internal class MapMarks(val markers: List<MapMarker>, val images: Map<String, ImageBitmap>)

// Station doors, platforms and the pin where the trip ends, drawn by the map itself.
internal fun tripMarks(
    marks: List<StationMark>,
    end: Pair<Double, Double>?,
    entrance: Painter,
    exit: Painter,
    density: Density,
    dir: LayoutDirection,
): MapMarks {
    val markers = ArrayList<MapMarker>()
    // Doors come after the platforms, so a door sharing a station with the next ride's platform stays in front of it.
    val doors = ArrayList<MapMarker>()
    val images = HashMap<String, ImageBitmap>()
    for (m in marks) {
        if (m.point == StationPoint.PLATFORM) {
            val (name, image) = ringedMark(m.mode, m.tint, 11f, 9f, density)
            images[name] = image
            markers += MapMarker(m.lat, m.lon, name)
            continue
        }
        val out = m.point == StationPoint.EXIT
        val (name, image) = doorIcon(if (out) exit else entrance, out, density, dir)
        images[name] = image
        doors += MapMarker(m.lat, m.lon, name)
    }
    markers += doors
    end?.let { (lat, lon) ->
        val (name, image) = pinIcon(density, dir)
        images[name] = image
        markers += MapMarker(lat, lon, name, bottom = true)
    }
    return MapMarks(markers, images)
}

private val iconCache = HashMap<String, ImageBitmap>()

private fun icon(
    name: String, w: Float, h: Float, density: Density, dir: LayoutDirection, draw: DrawScope.() -> Unit,
): Pair<String, ImageBitmap> = name to iconCache.getOrPut(name) {
    val image = ImageBitmap(ceil(w).toInt(), ceil(h).toInt())
    CanvasDrawScope().draw(density, dir, androidx.compose.ui.graphics.Canvas(image), Size(w, h), draw)
    image
}

private fun doorIcon(glyph: Painter, out: Boolean, density: Density, dir: LayoutDirection) = with(density) {
    val outer = 23.dp.toPx(); val inner = 19.dp.toPx(); val g = 14.dp.toPx()
    val ink = MapInk.icons
    val name = "kav-door-${if (out) "out" else "in"}-${ink.bg.toArgb()}-${ink.text.toArgb()}-$dir"
    icon(name, outer, outer, density, dir) {
        drawRoundRect(ink.bg, Offset.Zero, Size(outer, outer), CornerRadius(7.dp.toPx()))
        drawRoundRect(ink.text, Offset((outer - inner) / 2, (outer - inner) / 2), Size(inner, inner), CornerRadius(5.dp.toPx()))
        translate((outer - g) / 2, (outer - g) / 2) { with(glyph) { draw(Size(g, g), colorFilter = ColorFilter.tint(ink.bg)) } }
    }
}

// The end of trip pin, in 0.8dp units. The image ends at the tip so it stands on the spot.
// The end of a trip's way: a pin 28 wide and 35 tall, its point at (14, 35). A shared trip's card draws it too.
internal fun pinPath() = Path().apply {
    moveTo(0f, 14f)
    cubicTo(0f, 24.5f, 14f, 35f, 14f, 35f)
    cubicTo(14f, 35f, 28f, 24.5f, 28f, 14f)
    cubicTo(28f, 6.268f, 21.732f, 0f, 14f, 0f)
    cubicTo(6.268f, 0f, 0f, 6.268f, 0f, 14f)
    close()
}

private fun pinIcon(density: Density, dir: LayoutDirection) = with(density) {
    val u = .8f.dp.toPx()
    val bg = MapInk.icons.bg
    val accent = MapInk.iconAccent
    icon("kav-pin-${accent.toArgb()}-${bg.toArgb()}", 31.5f * u, 36.75f * u, density, dir) {
        val pin = pinPath()
        withTransform({
            scale(u, u, pivot = Offset.Zero)
            translate(1.75f, 1.75f)
        }) {
            drawPath(pin, bg, style = Stroke(3.5f))
            drawPath(pin, accent)
            drawCircle(Color.White, 5f, Offset(14f, 14f))
        }
    }
}

// A mode on its ring as one image, so marks that overlap stack whole instead of one's ring cutting through another's
// icon. The radii are in dp.
// A vehicle's glow on the Live and line maps, the rider's there too (LiveScreen).
internal const val VEHICLE_HALO_R = 18f

internal fun ringedMark(mode: Mode, fill: Color, outer: Float, inner: Float, density: Density): Pair<String, ImageBitmap> =
    with(density) {
        val o = outer.dp.toPx()
        val bg = MapInk.icons.bg
        val name = "kav-ringed-${mode.name}-${fill.toArgb()}-${bg.toArgb()}-$outer-$inner"
        icon(name, 2 * o, 2 * o, density, LayoutDirection.Ltr) {
            drawCircle(bg, o, Offset(o, o))
            drawCircle(fill, inner.dp.toPx(), Offset(o, o))
            drawModeMark(mode, Offset(o, o), 12.dp.toPx())
        }
    }

// A vehicle's mark id on the map, the same as it moves, so the map glides it (TileMap).
internal fun vehicleMarkId(a: Transit.Arrival) = "v" + a.vehicleId.ifEmpty { a.tripId.toString() }.replace(':', '.')

// Vehicles merged where they'd lie on one another (LiveGroups): a vehicle's ring a size up, how many in its middle, in
// the freshest one's colour. Big enough to cover theirs and their arrows while they glide in under it.
internal fun groupMark(count: Int, fill: Color, density: Density): Pair<String, ImageBitmap> =
    with(density) {
        val o = GROUP_MARK_R.dp.toPx()
        val bg = MapInk.icons.bg
        val label = if (count > 99) "99+" else count.toString()
        val name = "kav-group-$label-${fill.toArgb()}-${bg.toArgb()}"
        icon(name, 2 * o, 2 * o, density, LayoutDirection.Ltr) {
            drawCircle(bg, o, Offset(o, o))
            drawCircle(fill, o - 2.dp.toPx(), Offset(o, o))
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = bg.toArgb()
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                textSize = (if (label.length > 2) 11f else 14f).dp.toPx()
            }
            val baseline = o - (paint.descent() + paint.ascent()) / 2
            drawContext.canvas.nativeCanvas.drawText(label, o, baseline, paint)
        }
    }

internal const val GROUP_MARK_R = 17f

// Which way a bus is heading: an arrowhead just outside its ring, drawn pointing north for the map to turn.
internal fun headingMark(fill: Color, outer: Float, density: Density): Pair<String, ImageBitmap> =
    with(density) {
        val o = outer.dp.toPx(); val reach = (outer + 6f).dp.toPx(); val half = 4.dp.toPx()
        val c = reach + 2.dp.toPx()
        val bg = MapInk.icons.bg
        val name = "kav-heading-${fill.toArgb()}-${bg.toArgb()}-$outer"
        icon(name, 2 * c, 2 * c, density, LayoutDirection.Ltr) {
            val tip = Path().apply {
                moveTo(c, c - reach)
                lineTo(c + half, c - o + 1.dp.toPx())
                lineTo(c - half, c - o + 1.dp.toPx())
                close()
            }
            drawPath(tip, bg, style = Stroke(2.dp.toPx()))
            drawPath(tip, fill)
        }
    }

// The rider as navigation draws them: the arrow the way the phone faces, else their dot without a compass. Its id makes it
// glide from fix to fix as a vehicle does (TileMap), not jump.
internal fun riderGeometry(at: Pair<Double, Double>?, heading: Float?, alpha: Float = 1f): MapGeometry {
    val (lat, lon) = at ?: return MapGeometry()
    val halo = MapDot(lat, lon, MapInk.text.copy(alpha = 0.16f * alpha), 15f, id = "me:halo")
    val marker = if (heading != null) MapMarker(lat, lon, mapArrowIcon(), heading, alpha, turns = true, id = "me")
        else MapMarker(lat, lon, "kav-me-dot-${MapInk.icons.text.toArgb()}-${MapInk.icons.bg.toArgb()}", 0f, alpha, id = "me")
    return MapGeometry(halos = listOf(halo), markers = listOf(marker))
}

internal fun riderArrowGeometry(at: Pair<Double, Double>?, heading: Float?, density: Density, alpha: Float = 1f): MapGeometry {
    val geometry = riderGeometry(at, heading, alpha)
    val dot = geometry.markers.singleOrNull()?.takeIf { heading == null } ?: return geometry
    return geometry.copy(images = mapOf(riderDot(dot.icon, density)))
}

private fun riderDot(name: String, density: Density): Pair<String, ImageBitmap> = with(density) {
    val ink = MapInk.icons
    val reach = 9.dp.toPx()
    icon(name, 2 * reach, 2 * reach, density, LayoutDirection.Ltr) {
        val at = Offset(reach, reach)
        drawCircle(ink.bg, 8.dp.toPx(), at)
        drawCircle(ink.text, 5.dp.toPx(), at)
    }
}

// Vehicles as the Live tab draws them. alpha fades one out; track is the road it glides along (TileMap), by default its
// route's where Kav's server has given it.
internal fun vehicleGeometry(
    vehicles: List<Pair<Transit.Arrival, Mode>>,
    density: Density,
    track: (Transit.Arrival) -> List<Pair<Double, Double>>? = { a -> KavLive.routeOf(a.vehicleId)?.let(KavLive::shapeNow) },
    alpha: (Transit.Arrival) -> Float = { 1f },
    // Whether it comes or goes with what the map looks at (MapDot.fade).
    fade: (Transit.Arrival) -> Int = { 0 },
    routeName: (Transit.Arrival) -> String = { "" },
): MapGeometry {
    val halos = ArrayList<MapDot>()
    val markers = ArrayList<MapMarker>()
    val images = HashMap<String, ImageBitmap>()
    val tracks = HashMap<String, List<Pair<Double, Double>>>()
    val buses = HashMap<String, MapBus>()
    val now = System.currentTimeMillis() / 1000
    for ((a, mode) in vehicles) {
        val k = alpha(a)
        if (k <= .01f) continue
        val f = fade(a)
        val tint = mapFreshColour(freshnessOf(a.sampleUtc, now))
        // The vehicle, the same as it moves, so the map glides it (TileMap).
        val id = vehicleMarkId(a)
        if (mode == Mode.BUS) buses[id] = MapBus(a, routeName(a))
        track(a)?.takeIf { it.size >= 2 }?.let { tracks[id] = it }
        halos += MapDot(a.lat, a.lon, tint.copy(alpha = .2f * k), VEHICLE_HALO_R, id = "$id:halo", fade = f)
        val (name, image) = ringedMark(mode, tint, 11f, 9f, density)
        images[name] = image
        markers += MapMarker(a.lat, a.lon, name, alpha = k, id = id, fade = f)
        if (a.bearing >= 0) {
            val (heading, arrow) = headingMark(tint, 11f, density)
            images[heading] = arrow
            markers += MapMarker(a.lat, a.lon, heading, rotation = a.bearing.toFloat(), alpha = k, turns = true, id = "$id:turn", fade = f)
        }
    }
    return MapGeometry(markers = markers, halos = halos, images = images, tracks = tracks, buses = buses)
}

private fun between(a: Pair<Double, Double>, b: Pair<Double, Double>) =
    ((a.first + b.first) / 2) to ((a.second + b.second) / 2)

// A road's stretches in metres and its length up to each point, for the road last asked about: a line's stops are put on
// its road one after another, and measuring the whole road again for each of them takes most of a line page's first frame.
private class Measured(val path: List<Pair<Double, Double>>, val seg: DoubleArray, val walked: DoubleArray)
@Volatile private var measured: Measured? = null

private fun measuredOf(path: List<Pair<Double, Double>>): Measured {
    measured?.let { if (it.path === path) return it }
    val seg = DoubleArray(path.size); val walked = DoubleArray(path.size)
    for (i in 0 until path.lastIndex) {
        seg[i] = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        walked[i + 1] = walked[i] + seg[i]
    }
    return Measured(path, seg, walked).also { measured = it }
}

// alongPath and then pointAlong (Progress.kt), the same sums in the same order, with the road measured once.
internal fun onRoute(at: Pair<Double, Double>, path: List<Pair<Double, Double>>): Pair<Double, Double> =
    if (path.size < 2) at else pointOnRoute(path, alongRoute(at, path))

// alongPath (Progress.kt), the same sums in the same order, with the road measured once for all the places put on it.
internal fun alongRoute(at: Pair<Double, Double>, path: List<Pair<Double, Double>>): Double {
    if (path.size < 2) return 0.0
    val m = measuredOf(path)
    val kx = kotlin.math.cos(Math.toRadians(at.first)) * 111_320.0
    val ky = 110_574.0
    var best = Double.MAX_VALUE; var along = 0.0
    for (i in 0 until path.lastIndex) {
        val ax = (path[i].second - at.second) * kx; val ay = (path[i].first - at.first) * ky
        val bx = (path[i + 1].second - at.second) * kx; val by = (path[i + 1].first - at.first) * ky
        val dx = bx - ax; val dy = by - ay
        val len = kotlin.math.sqrt(dx * dx + dy * dy)
        val t = if (len == 0.0) 0.0 else (((-ax) * dx + (-ay) * dy) / (len * len)).coerceIn(0.0, 1.0)
        val px = ax + dx * t; val py = ay + dy * t
        val d = kotlin.math.sqrt(px * px + py * py)
        if (d < best) { best = d; along = m.walked[i] + m.seg[i] * t }
    }
    return along
}

// splitPath (Progress.kt) on a road measured once, at a place already measured along it (alongRoute): the road driven
// and the road ahead.
internal fun splitRoute(path: List<Pair<Double, Double>>, along: Double): Pair<List<Pair<Double, Double>>, List<Pair<Double, Double>>> {
    if (path.size < 2) return path to emptyList()
    val cut = pointOnRoute(path, along)
    val m = measuredOf(path)
    for (i in 0 until path.lastIndex) {
        if (m.walked[i] + m.seg[i] >= along) return (path.subList(0, i + 1) + cut) to (listOf(cut) + path.subList(i + 1, path.size))
    }
    return path to emptyList()
}

// A trip's way drawn up to a share of it (progress, 0 to 1), its lines given in the order they're taken: each whole once
// the way has gone past it, the one it's on up to there, and none after. Whoever draws it runs the progress.
internal fun drawRoute(way: List<MapLine>, progress: Float): List<MapLine> {
    if (progress >= 1f) return way
    val lengths = way.map { pathLength(it.points) }
    var left = lengths.sum() * progress.coerceAtLeast(0f)
    val out = ArrayList<MapLine>()
    for ((i, line) in way.withIndex()) {
        if (left <= 0.0) break
        out += if (left >= lengths[i]) line else line.copy(points = splitRoute(line.points, left).first)
        left -= lengths[i]
    }
    return out
}

// pointAlong (Progress.kt) on a road measured once.
internal fun pointOnRoute(path: List<Pair<Double, Double>>, along: Double): Pair<Double, Double> {
    if (path.size < 2 || along <= 0.0) return path.first()
    val m = measuredOf(path)
    for (i in 0 until path.lastIndex) {
        if (m.walked[i] + m.seg[i] >= along) {
            val t = if (m.seg[i] == 0.0) 0.0 else (along - m.walked[i]) / m.seg[i]
            return (path[i].first + (path[i + 1].first - path[i].first) * t) to
                (path[i].second + (path[i + 1].second - path[i].second) * t)
        }
    }
    return path.last()
}

// Walks on a map: clear of the rides' roads, and over them, where a ride's line would cover the walk's.
internal class WalksOver(val clear: List<List<Pair<Double, Double>>>, val over: List<List<Pair<Double, Double>>>)

// How near a road a walk is drawn under its line: a pavement's way is mapped a few metres off the road's.
private const val OVER_ROAD_M = 15.0
// A walk this long along a road goes along it; a shorter one only crosses it. One at the walk's end, as to a stop
// across a side street, is on one side of the road only.
private const val ALONG_ROAD_M = 45.0
private const val ALONG_ROAD_END_M = 25.0
// Off the road for less than this between two stretches along it, the walk still goes along it.
private const val OFF_ROAD_M = 30.0

internal fun walksOver(walks: List<List<Pair<Double, Double>>>, roads: List<List<Pair<Double, Double>>>): WalksOver {
    val clear = ArrayList<List<Pair<Double, Double>>>(); val over = ArrayList<List<Pair<Double, Double>>>()
    for (walk in walks) splitWalk(walk, roads, clear, over)
    return WalksOver(clear, over)
}

private fun splitWalk(
    walk: List<Pair<Double, Double>>, roads: List<List<Pair<Double, Double>>>,
    clear: MutableList<List<Pair<Double, Double>>>, over: MutableList<List<Pair<Double, Double>>>,
) {
    if (walk.size < 2) { clear += walk; return }
    val (lat0, lon0) = walk.first()
    val kx = kotlin.math.cos(Math.toRadians(lat0)) * 111_320.0
    val ky = 110_574.0
    // The walk in metres, with a place every 5 m or less; corner: one of the walk's own points.
    val x = ArrayList<Double>(); val y = ArrayList<Double>(); val at = ArrayList<Double>(); val corner = ArrayList<Boolean>()
    fun place(px: Double, py: Double, own: Boolean) {
        at += if (x.isEmpty()) 0.0 else at.last() + kotlin.math.hypot(px - x.last(), py - y.last())
        x += px; y += py; corner += own
    }
    for (i in walk.indices) {
        val px = (walk[i].second - lon0) * kx; val py = (walk[i].first - lat0) * ky
        if (i > 0) {
            val fx = x.last(); val fy = y.last()
            val n = ceil(kotlin.math.hypot(px - fx, py - fy) / 5.0).toInt()
            for (j in 1 until n) place(fx + (px - fx) * j / n, fy + (py - fy) * j / n, false)
        }
        place(px, py, true)
    }
    // Only the stretches of road around the walk: a line's whole road can be a hundred kilometres.
    val west = x.min() - OVER_ROAD_M; val east = x.max() + OVER_ROAD_M
    val south = y.min() - OVER_ROAD_M; val north = y.max() + OVER_ROAD_M
    val near = ArrayList<DoubleArray>()
    for (road in roads) for (i in 0 until road.lastIndex) {
        val ax = (road[i].second - lon0) * kx; val ay = (road[i].first - lat0) * ky
        val bx = (road[i + 1].second - lon0) * kx; val by = (road[i + 1].first - lat0) * ky
        if (maxOf(ax, bx) >= west && minOf(ax, bx) <= east && maxOf(ay, by) >= south && minOf(ay, by) <= north) {
            near += doubleArrayOf(ax, ay, bx, by)
        }
    }
    val on = BooleanArray(x.size) { i ->
        near.any { (ax, ay, bx, by) ->
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (((x[i] - ax) * dx + (y[i] - ay) * dy) / len2).coerceIn(0.0, 1.0)
            kotlin.math.hypot(ax + dx * t - x[i], ay + dy * t - y[i]) <= OVER_ROAD_M
        }
    }
    // Each stretch on or off the road, from its first place to its last.
    fun each(of: Boolean, run: (Int, Int) -> Unit) {
        var i = 0
        while (i <= on.lastIndex) {
            var j = i
            while (j < on.lastIndex && on[j + 1] == on[i]) j++
            if (on[i] == of) run(i, j)
            i = j + 1
        }
    }
    val last = on.lastIndex
    each(false) { i, j -> if (i > 0 && j < last && at[j] - at[i] < OFF_ROAD_M) on.fill(true, i, j + 1) }
    each(true) { i, j ->
        val least = if (i == 0 && j == last) 0.0 else if (i == 0 || j == last) ALONG_ROAD_END_M else ALONG_ROAD_M
        if (at[j] - at[i] < least) on.fill(false, i, j + 1)
    }
    // A stretch off the road reaches the ones on it at both ends, so the walk stays one line.
    fun points(i: Int, j: Int) = (i..j).filter { it == i || it == j || corner[it] }.map { (lat0 + y[it] / ky) to (lon0 + x[it] / kx) }
    each(false) { i, j -> clear += points((i - 1).coerceAtLeast(0), (j + 1).coerceAtMost(last)) }
    each(true) { i, j -> over += points(i, j) }
}

// Whether a trip has anything to draw on a map.
internal fun onMap(trip: Transit.Itinerary): Boolean = trip.legs.any { it.shape.size >= 2 }

// The trip under way, for its page's map: the step it's on and where the phone is.
internal class OnTrip(val step: Step?, val fix: Fix?)

// The trip's page's map. contentPadding: the room the page's buttons and sheet take over it. draw: its route draws
// itself as the page opens. me and heading: where the rider is and which way the phone faces. onShown says whether the
// map is on screen, for as long as it's there. on: under way, what's behind the rider is gray, as navigation has it.
@Composable
internal fun RouteMap(
    trip: Transit.Itinerary, r: Transit.Resolved, modifier: Modifier, contentPadding: PaddingValues, draw: RouteDraw,
    me: Pair<Double, Double>?, heading: Float?, onShown: (Boolean) -> Unit, on: OnTrip? = null,
) {
    val legs = trip.legs.filter { it.shape.size >= 2 }
    if (legs.isEmpty()) return
    var inView by remember { mutableStateOf(false) }
    val seen = inView && !LocalMapCovered.current
    DisposableEffect(seen) { onShown(seen); onDispose { onShown(false) } }
    val points = legs.flatMap { it.way }
    val ways = remember(trip, r.stops) { tripWays(trip.legs, r.stops).filterIndexed { i, _ -> trip.legs[i].shape.size >= 2 } }
    val vehicles = trip.rides.flatMap { it.options }.mapNotNull { o ->
        r.arrival(o)?.takeIf { it.hasLocation }?.let { it to modeOf(r.routeType(r.line(o.lineId)?.agencyId ?: -1)) }
    }.distinctBy { it.first.tripId }

    val rideLegs = legs.indices.filter { legs[it].kind != Transit.LegKind.WALK }
    val rides = rideLegs.map { legs[it] }
    // Each ride's line grey around it, with its stops before boarding, as navigation draws it (rememberGreyRoad).
    val greys = rides.mapIndexed { i, l ->
        androidx.compose.runtime.key(i) { if (l.kind == Transit.LegKind.RIDE) rememberGreyRoad(l, r.arrival(l), r) else null }
    }.filterNotNull()
    val greyRoads = greys.map { it.road }.filter { it.size >= 2 }
    val greyStops = greys.flatMap { it.stops }
    val tints = routeTints(rides, r, MapInk.light, MapInk.route)
    val walks = remember(ways, greyRoads) {
        val roads = rides.map { it.shape } + greyRoads
        legs.indices.filter { legs[it].kind == Transit.LegKind.WALK }.map { it to walksOver(listOf(ways[it]), roads) }
    }
    // Walked before the rider strayed from it (Leg.behind), gray as navigation has it.
    val behind = legs.indices.flatMap { i -> legs[i].behind.map { i to it.way } }
    val now = rememberNow(10_000) / 1000
    // The ride as it's drawn here, the plan's own: another of its lines taken, for as long as that goes along the same road.
    val ridden = (on?.step as? Step.Ride)?.let { trip.legs.getOrNull(it.legIndex) }
    val riding = rides.indexOfFirst { it === ridden }
    val passed = remember(riding, trip, r, on?.fix, now) { rides.getOrNull(riding)?.let { pointsBehind(it, stopsBehind(it, r, on?.fix, now), r) }.orEmpty() }
    val first = legsBehind(on?.step, trip.legs)
    val done = remember(trip, first) { rides.indices.filterTo(HashSet()) { i -> trip.legs.indexOfFirst { it === rides[i] } < first } }
    // On the ride's road, which the map has gray up to the rider's arrow (TileMap's "me" track).
    val onRoad = rides.getOrNull(riding)?.let { ride -> on?.fix?.takeIf { it.isFresh(now) }?.let { RideRoad.place(ride, it) } }
    val inks = tints.mapIndexed { i, tint -> if (i in done) MapInk.routeIdle else tint }
    val marks = remember(trip, inks, r, MapInk.light) { stationMarks(trip.legs, rides, inks, r) }
    val entrance = rememberVectorPainter(Icons.AutoMirrored.Rounded.Login)
    val exit = rememberVectorPainter(Icons.AutoMirrored.Rounded.Logout)
    val density = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val geometry = remember(legs, ways, walks, greyRoads, greyStops, r.stops, tints, riding, passed, done, marks, MapInk.bg, MapInk.text, MapInk.icons, K.accent, dir) {
        val station = tripMarks(marks, legs.last().shape.lastOrNull(), entrance, exit, density, dir)
        MapGeometry(
            lines = greyRoads.map { MapLine(it, MapInk.routeIdle, 3f, casing = 6f) } +
                behind.map { (leg, way) -> MapLine(way, MapInk.routeIdle, 2f, dashed = true, leg = leg) } +
                walks.flatMap { (leg, walk) -> walk.clear.map { MapLine(it, MapInk.muted, 2f, dashed = true, leg = leg) } } +
                rideLegs.mapIndexed { i, leg -> MapLine(ways[leg], inks[i], 4f, casing = 7f, leg = leg) }.asReversed(),
            overRides = walks.flatMap { (leg, walk) -> walk.over.map { MapLine(it, MapInk.text, 2.5f, dashed = true, leg = leg) } },
            route = ways,
            dots = tripStops(rides, rides.indices.toList(), tints, r.stops, greyStops,
                listOf(legs.first().way.first()) + legs.filter { it.visit != null }.map { it.way.first() },
                rideStopPoints(rides, r.stops), riding, passed, done),
            markers = station.markers,
            images = station.images,
        )
    }
    // Each bus's line by the ministry's name, and its road from Kav's server, which its estimated place goes along (GhostBuses).
    val names = trip.rides.flatMap { it.options }.mapNotNull { o -> r.arrival(o)?.let { it.tripId to r.line(o.lineId)?.routeName.orEmpty() } }.toMap()
    val roads = vehicles.map { (a, _) -> androidx.compose.runtime.key(a.tripId) { rememberKavShape(KavLive.routeOf(a.vehicleId) ?: -1) } }
    val moving = remember(vehicles, roads, density, MapInk.icons) {
        vehicleGeometry(vehicles, density, routeName = { names[it.tripId].orEmpty() })
    }
    val at = onRoad?.let { it.lat to it.lon } ?: me
    val facing = onRoad?.let { bearingAlong(it.lat, it.lon, rides[riding].shape) } ?: heading
    val rider = remember(at, facing != null, density, MapInk.text, MapInk.icons) {
        riderArrowGeometry(at, facing?.let { 0f }, density)
    }
    TileMap(
        points,
        modifier.onGloballyPositioned { inView = it.boundsInWindow().height > 0f },
        contentPadding = contentPadding,
        geometry = geometry,
        draw = draw,
        aheadOf = trip,
        live = moving.copy(
            halos = moving.halos + rider.halos,
            images = moving.images + rider.images,
            tracks = if (onRoad == null) moving.tracks else moving.tracks + ("me" to ways[rideLegs[riding]]),
            // All in one source as they glide, so a glow is never in two at once, drawn twice and brighter.
            together = true,
        ),
        rider = rider.markers.firstOrNull(),
        riderHeading = facing,
        showRouteControl = true,
        extOn = "trip", name = "trip page",
    )
}
