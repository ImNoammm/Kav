package uk.noammm.kav.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import uk.noammm.kav.ext.NativeMap
import uk.noammm.kav.map.RustMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

// What is on a map as Kav's own engine takes it (RustDrawer), and what lies under a finger there. No Android and no
// engine in here, only arithmetic.

// Where the engine's camera has a place on the screen, and back: its own sums (src/camera.rs), the same as MapLibre's.
internal class RustView(
    val x: Double, val y: Double, val zoom: Double, val bearing: Double, val tilt: Double, val anchor: Offset, val w: Float, val h: Float,
) {
    private val px = Geo.SIZE * 2.0.pow(zoom)
    // From the eye to the ground at the anchor, in pixels.
    private val eye = h * .5 / tan(FIELD / 2)
    private val cosB = cos(Math.toRadians(bearing)); private val sinB = sin(Math.toRadians(bearing))
    private val cosT = cos(Math.toRadians(tilt)); private val sinT = sin(Math.toRadians(tilt))

    // Null behind the eye.
    fun toScreen(lat: Double, lon: Double): Offset? {
        val dx = (Geo.x(lon) - x) * px; val dy = (Geo.y(lat) - y) * px
        val across = dx * cosB + dy * sinB
        val up = dx * sinB - dy * cosB
        val far = eye + up * sinT
        if (far <= 0) return null
        return Offset((anchor.x + across * eye / far).toFloat(), (anchor.y - up * cosT * eye / far).toFloat())
    }

    // Over the horizon, the farthest ground there is.
    fun toPlace(at: Offset): Pair<Double, Double> {
        val vx = (at.x - anchor.x).toDouble(); val vy = (anchor.y - at.y).toDouble()
        val k = (cosT * eye - vy * sinT).coerceAtLeast(eye / 30)
        val gx = vx * eye * cosT / k; val gy = -(vy * eye / k)
        return Geo.lat(y + (gx * sinB + gy * cosB) / px) to Geo.lon(x + (gx * cosB - gy * sinB) / px)
    }

    companion object {
        private const val FIELD = 0.6435011087932844

        // A MapLibre camera's view on a map of w x h dp, scale pixels to a dp.
        fun of(lat: Double, lon: Double, zoom: Double, w: Int, h: Int, scale: Float) = (w * scale to h * scale).let { (pw, ph) ->
            RustView(Geo.x(lon), Geo.y(lat), zoom + 1 + log2(scale.toDouble()), 0.0, 0.0, Offset(pw / 2, ph / 2), pw, ph)
        }
    }

    val corners get() = listOf(Offset.Zero, Offset(w, 0f), Offset(w, h), Offset(0f, h)).map(::toPlace)
}

private fun world(points: List<Pair<Double, Double>>) = DoubleArray(points.size * 2).also { a ->
    points.forEachIndexed { i, (lat, lon) -> a[2 * i] = Geo.x(lon); a[2 * i + 1] = Geo.y(lat) }
}

private fun share(kept: Map<String, Float>, id: String?) = if (kept.isEmpty()) 1f else kept[id?.substringBefore(':')] ?: 1f

// Shapes made ready off the main thread, by which of Kav's layers of a source draws them.
internal sealed interface RustShapes {
    // Six layers, as LINES_UNDER and LINES have them: dashes, casings and lines under the rides, then over them.
    class Lines(lines: List<MapLine>, over: (MapLine) -> Boolean) : RustShapes {
        val layers: List<List<RustMap.Line>>
        // A trip's walks over its rides: their dashes' outline, and the dashes (OVER_RIDES).
        val dashes: List<List<RustMap.Line>>

        init {
            val all = lines.filter { it.points.size >= 2 }.map { it to world(it.points) }
            fun casing(l: MapLine) = MapInk.bg.copy(alpha = l.colour.alpha).toArgb()
            layers = listOf(false, true).flatMap { above ->
                val mine = all.filter { over(it.first) == above }
                listOf(
                    mine.filter { it.first.dashed }.map { (l, at) -> RustMap.Line(at, l.colour.toArgb(), l.width, dash = 1.5f * l.width, space = 2.5f * l.width) },
                    mine.filter { !it.first.dashed && it.first.casing > 0f }.map { (l, at) -> RustMap.Line(at, casing(l), l.casing) },
                    mine.filter { !it.first.dashed }.map { (l, at) -> RustMap.Line(at, l.colour.toArgb(), l.width) },
                )
            }
            dashes = listOf(4.5f, 2.5f).mapIndexed { n, wide ->
                all.map { (l, at) -> RustMap.Line(at, if (n == 0) casing(l) else l.colour.toArgb(), wide, dash = 3f, space = 8f) }
            }
        }
    }

    class Dots(val dots: List<MapDot>) : RustShapes {
        // kept: the share of its opacity a vehicle over the rider's arrow keeps (OverArrow).
        fun of(kept: Map<String, Float> = emptyMap(), which: (MapDot) -> Boolean): List<RustMap.Dot> = dots.mapNotNull { d ->
            if (!which(d)) null else RustMap.Dot(Geo.x(d.lon), Geo.y(d.lat), d.radius, d.fill.copy(alpha = d.fill.alpha * d.alpha * share(kept, d.id)).toArgb(),
                d.strokeWidth, d.stroke.toArgb(), d.id)
        }
    }

    class Marks(val marks: List<MapMarker>) : RustShapes {
        // picture: the engine's name for an icon.
        fun of(picture: (String) -> String, kept: Map<String, Float> = emptyMap(), scale: Float = 1f, which: (MapMarker) -> Boolean): List<RustMap.Mark> = marks.mapNotNull { m ->
            if (!which(m)) null else RustMap.Mark(Geo.x(m.lon), Geo.y(m.lat), picture(m.icon), m.rotation, m.turns, m.bottom,
                alpha = m.alpha * share(kept, m.id), id = m.id, scale = scale)
        }
    }
}

// The live layer: as vehicles glide, their own marks and halos put elsewhere.
internal class RustLive(g: MapGeometry, fades: Map<String, Pair<Float, Float>>) : LiveShapes(g, fades) {
    override val dots = RustShapes.Dots(g.dots)

    private fun owner(id: String?) = id?.substringBefore(':')

    override fun still(moving: Set<String>) =
        RustShapes.Dots(haloList.filter { owner(it.id) !in moving }) to RustShapes.Marks(markList.filter { owner(it.id) !in moving })

    override fun moving(t: Float, glides: Map<String, Glide>, stayHalos: Set<String>, stayMarks: Set<String>,
        fade: (String, Pair<Float, Float>) -> Float): Pair<RustShapes.Dots, RustShapes.Marks> {
        fun alpha(id: String?, own: Float) = fades[id]?.let { fade(id!!, it) } ?: own
        val halos = haloList.mapNotNull { d ->
            val id = owner(d.id) ?: return@mapNotNull null
            val (lat, lon) = glides[id]?.place(t) ?: if (id in stayHalos) d.lat to d.lon else return@mapNotNull null
            d.copy(lat = lat, lon = lon, alpha = alpha(d.id, d.alpha))
        }
        val marks = markList.mapNotNull { m ->
            val id = owner(m.id) ?: return@mapNotNull null
            val (lat, lon) = glides[id]?.place(t) ?: if (id in stayMarks) m.lat to m.lon else return@mapNotNull null
            m.copy(lat = lat, lon = lon, alpha = alpha(m.id, m.alpha), rotation = (if (m.turns) glides[id]?.faces(t) else null) ?: m.rotation)
        }
        return RustShapes.Dots(halos) to RustShapes.Marks(marks)
    }

    override fun together(t: Float, glides: Map<String, Glide>, fade: (String, Pair<Float, Float>) -> Float) =
        moving(t, glides, haloList.mapNotNullTo(HashSet()) { owner(it.id) }, markList.mapNotNullTo(HashSet()) { owner(it.id) }, fade)
}

// Taps: what the engine was last given, looked up here, so a tap is answered at once.

// The ids of the marks drawn within r px, nearest first, those fading out left out. size: an icon's in px.
internal fun marksAt(marks: List<MapMarker>, view: RustView, x: Float, y: Float, r: Float, size: (String) -> Pair<Int, Int>?): List<String> =
    marks.mapNotNull { m ->
        val id = m.id ?: return@mapNotNull null
        if (m.turns || m.alpha < .5f) return@mapNotNull null
        val at = view.toScreen(m.lat, m.lon) ?: return@mapNotNull null
        val (w, h) = size(m.icon) ?: return@mapNotNull null
        val middle = if (m.bottom) at.y - h / 2f else at.y
        if (abs(at.x - x) > r + w / 2f || abs(middle - y) > r + h / 2f) null else id to hypot(at.x - x, at.y - y)
    }.sortedBy { it.second }.map { it.first }.distinct()

// The key of the extension's shape at a place: a marker before a line before an area, in each what is right under the
// finger before what is near it (reach), and the last given on top.
internal fun shapeAt(shapes: List<NativeMap.Shape>, view: RustView, x: Float, y: Float, reach: Float, density: Float): String? {
    fun NativeMap.Shape.at() = (0 until points.size / 2).mapNotNull { view.toScreen(points[2 * it], points[2 * it + 1]) }
    // How far the finger is from it, px; 0 on it.
    fun away(s: NativeMap.Shape): Float? {
        val at = s.at().ifEmpty { return null }
        return when (s.kind) {
            NativeMap.Kind.MARKER -> {
                val (w, h) = s.icon?.let { it.width to it.height } ?: (16 * density).toInt().let { it to it }
                val dx = if (s.icon == null) 0f else s.dxDp * density
                val dy = if (s.icon == null) 0f else s.dyDp * density
                hypot((abs(at[0].x + dx - x) - w / 2f).coerceAtLeast(0f), (abs(at[0].y + dy - y) - h / 2f).coerceAtLeast(0f))
            }
            NativeMap.Kind.LINE -> (at.zipWithNext { a, b -> toSegment(a, b, x, y) }.minOrNull() ?: return null).minus(s.widthDp * density / 2).coerceAtLeast(0f)
            NativeMap.Kind.AREA -> if (at.size < 3) null else if (inside(at, x, y)) 0f else (at + at[0]).zipWithNext { a, b -> toSegment(a, b, x, y) }.min()
        }
    }
    for (kind in listOf(NativeMap.Kind.MARKER, NativeMap.Kind.LINE, NativeMap.Kind.AREA)) {
        val near = shapes.asReversed().filter { it.kind == kind }.mapNotNull { s -> away(s)?.takeIf { it <= reach }?.let { s.key to it } }
        near.firstOrNull { it.second == 0f }?.let { return it.first }
        near.minByOrNull { it.second }?.let { return it.first }
    }
    return null
}

private fun toSegment(a: Offset, b: Offset, x: Float, y: Float): Float {
    val dx = b.x - a.x; val dy = b.y - a.y
    val long = dx * dx + dy * dy
    val t = if (long == 0f) 0f else (((x - a.x) * dx + (y - a.y) * dy) / long).coerceIn(0f, 1f)
    return hypot(a.x + dx * t - x, a.y + dy * t - y)
}

private fun inside(ring: List<Offset>, x: Float, y: Float): Boolean {
    var odd = false
    var b = ring.last()
    for (a in ring) {
        if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) odd = !odd
        b = a
    }
    return odd
}
