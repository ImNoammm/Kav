package uk.noammm.kav.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject
import uk.noammm.kav.data.GovMapTiles
import uk.noammm.kav.ext.NativeMap
import uk.noammm.kav.map.RustMap
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt

// Kav's own engine as Kav's maps' drawer (MapDrawer, MapEngine). It draws every change in the next frame, so what TileMap
// waits for with MapLibre (a source taken in) is there a frame later here. Each of Kav's layers is a group of the engine's,
// painted in the order they have in MapLibre's style (ensureKavLayers).
internal class RustDrawer(private val ctx: Context) : MapDrawer, MapEye {
    val map = RustMap(ctx)
    override val view get() = map
    private val main = Handler(Looper.getMainLooper())
    private val drew = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val taken = CopyOnWriteArrayList<(String) -> Unit>()
    private val pieces = CopyOnWriteArrayList<(MapArrival.News, String, String) -> Unit>()
    private val moves = CopyOnWriteArrayList<() -> Unit>()
    // The sources put and not yet drawn, by the number the engine gave the change.
    private val sent = HashMap<String, Long>()
    // Those drawn once as they were put in this style.
    private val came = HashSet<String>()
    private var style: RustStyle? = null
    private var gone = false
    // Only on the thread that reads styles.
    private var looked: String? = null
    // The style's source of picture tiles (MapArrival), and those of them that couldn't be had.
    private var pictures: String? = null
    private val missing = HashSet<String>()

    init {
        map.onFrame = { f -> main.post { if (!gone) frame(f) } }
        map.fetch = { url ->
            val got = runCatching { GovMapTiles.picture(ctx.applicationContext, url) }
            main.post { if (!gone) picture(url, got.isSuccess) }
            got.getOrThrow()
        }
        map.onStart = { MapEngine.starting(ctx) }
        map.onRefused = { if (!gone) MapEngine.refused(ctx, "its graphics can't") }
        setMaximumFps(60)
        for ((name, image) in MapShieldImages.images(ctx.resources.displayMetrics.density)) map.image(name, image)
    }

    private fun picture(url: String, came: Boolean) {
        if (came) missing -= url else missing += url
        val source = pictures ?: return
        for (p in pieces) p(if (came) MapArrival.News.CAME else MapArrival.News.FAILED, source, url)
        // One missing brings no frame by itself.
        if (!came) for (d in drew) d(style != null)
    }

    private fun frame(f: RustMap.Frame) {
        MapEngine.drew(ctx)
        drawn = f.seen
        // All that is looked at came: one that failed was somewhere the map has left.
        if (f.whole) missing.clear()
        if (sent.isNotEmpty()) for ((source, change) in sent.filterValues { it <= f.seen }) {
            sent -= source
            if (style.let { it != null && change >= it.since }) came += source
            for (t in taken) t(source)
        }
        // A frame from before the style was read is still the last one's, and one from before a kept map was moved to its new
        // screen's place is of the last screen's, whole there.
        val on = style.let { it != null && f.seen >= it.since } && f.seen >= placed
        // The map's own pieces as one: the engine says how many are missing, not which.
        if (on) for (p in pieces) {
            if (f.failed > 0) p(MapArrival.News.FAILED, SOURCE, SOURCE)
            else if (f.tiles > 0) p(MapArrival.News.CAME, SOURCE, SOURCE)
            if (!f.whole && f.failed == 0) p(MapArrival.News.ASKED, SOURCE, SOURCE)
            // Pictures the engine still had aren't fetched again.
            if (f.whole) pictures?.let { p(MapArrival.News.CAME, it, SOURCE) }
        }
        // Whole for the arrival too with failed pieces in it, which it then hears of (MapArrival.whole).
        // One made ready out of sight isn't there to be seen.
        for (d in drew) d(on && !f.early && (f.whole || f.failed > 0 || missing.isNotEmpty()))
    }

    override fun ready(then: (MapEye) -> Unit) = then(this)
    // The engine draws only while its surface is on the screen.
    override fun onStart() = map.resume()
    override fun onResume() {}
    override fun onPause() {}
    override fun onStop() = map.pause()
    override fun close() { gone = true; style = null; map.close() }
    override fun setMaximumFps(rate: Int) = map.host.maxFps(rate)
    override fun retry() { map.retry() }

    private fun <T> CopyOnWriteArrayList<T>.with(told: T): AutoCloseable { add(told); return AutoCloseable { remove(told) } }
    override fun onDrew(told: (Boolean) -> Unit) = drew.with(told)
    override val landed get() = sent.isEmpty()
    override val turned get() = came.containsAll(sent.keys)
    override fun onTaken(told: (String) -> Unit) = taken.with(told)
    override fun onPiece(told: (MapArrival.News, String, String) -> Unit) = pieces.with(told)
    override fun onMove(told: () -> Unit) = moves.with(told)

    // The first move to where its screen looks; none yet while it's kept for the next one.
    private var placed = 0L
    fun left() { placed = Long.MAX_VALUE; live.leave() }
    // Its last move, and the last change it has drawn.
    private var moved = 0L
    private var drawn = 0L
    override val there get() = drawn >= moved
    override val keepsGlass get() = true
    override val live = LiveMap(map)

    // Where it looks.
    var seen: RustView? = null
        private set
    override val zoom get() = seen?.zoom ?: 0.0
    override val bearing get() = seen?.bearing ?: 0.0

    override fun look(lat: Double, lon: Double, zoom: Double, bearing: Double, tilt: Double, anchor: Offset, w: Float, h: Float, plan: MapPlan?) {
        seen = RustView(Geo.x(lon), Geo.y(lat), zoom, bearing, tilt, anchor, w, h)
        map.anchor(anchor.x, anchor.y)
        map.ahead(w.roundToInt(), h.roundToInt())
        val change = map.camera(RustMap.Camera(Geo.x(lon), Geo.y(lat), zoom, bearing, tilt), plan?.let { p ->
            RustMap.Ahead(p.at, p.until) { t ->
                val c = p.camera(t)
                val about = p.about(t) ?: anchor
                RustMap.Camera(c.worldX + (about.x - w / 2) / c.pxPerWorld, c.worldY + (about.y - h / 2) / c.pxPerWorld, c.zoom.toDouble(), c.rotation.toDouble(), tilt) to (about.x to about.y)
            }
        })
        moved = change
        if (placed == Long.MAX_VALUE) placed = change
        for (m in moves) m()
    }

    override fun toScreen(lat: Double, lon: Double) = seen?.toScreen(lat, lon) ?: Offset(-1e6f, -1e6f)
    override fun toPlace(at: Offset) = seen?.toPlace(at) ?: (0.0 to 0.0)
    override fun metresPerPixel(lat: Double) = cos(lat * PI / 180) * EARTH / (Geo.SIZE * 2.0.pow(zoom))
    override fun outside(): Boolean {
        val c = seen?.corners ?: return false
        return MapArrival.outside(c.minOf { it.first }, c.minOf { it.second }, c.maxOf { it.first }, c.maxOf { it.second })
    }

    // The engine keeps the last picture until the new style's is there, and Kav's own things on it until its screen has put them
    // for the new one.
    override fun setStyle(json: String, done: (MapStyle) -> Unit) {
        unset()
        missing.clear()
        looks.execute {
            val sources = JSONObject(json).optJSONObject("sources") ?: JSONObject()
            val raster = sources.keys().asSequence().firstOrNull { sources.getJSONObject(it).optString("type") == "raster" }
            main.post { pictures = raster }
            // The same one set again after a try that failed (MapArrival.anew): only the pieces missing are asked for again.
            val plain = json.replace(TRY, "\"")
            val at = mapAt(json).orEmpty()
            val wrong = if (plain == looked) { map.retry(); null }
                else if (at.startsWith("http")) map.look(json, at) { from, len -> GovMapTiles.piece(ctx.applicationContext, at, from, len) }
                else map.look(json, File(at))
            looked = plain
            main.post {
                if (gone) return@post
                if (wrong != null) { MapEngine.failed(wrong); return@post }
                // One set while this was being read goes as any other.
                unset()
                val first = !styled
                styled = true
                RustStyle(this).also { style = it; if (first) { it.empty(); dropOld() } else { it.takeOver(); main.postDelayed(it::dropRest, TAKE_OVER_MS) }; done(it) }
            }
        }
    }

    private var styled = false
    private fun unset() { style?.let { old += it.pictureNames() }; style = null; came.clear() }

    // Pictures are numbered over all styles, as what the last one had stays on the map with its own until the new one has put its.
    var pictured = 0
    private val old = ArrayList<String>()
    fun dropOld() { for (name in old) map.dropImage(name); old.clear() }

    // What the main thread puts on the map in one go is drawn in one frame: a bus that goes from one group to another in two
    // calls was in neither for a frame that came between them.
    private var holding = false
    fun batched(): RustMap {
        if (!holding) {
            holding = true
            map.hold(true)
            main.postAtFrontOfQueue { holding = false; map.hold(false) }
        }
        return map
    }

    fun isSet(s: RustStyle) = !gone && style === s
    fun put(source: String, change: Long) { sent[source] = change }

    override fun liveMarksAt(x: Float, y: Float, r: Float) = style?.liveMarksAt(x, y, r).orEmpty()
    override fun extShapeAt(x: Float, y: Float) = style?.extShapeAt(x, y)

    private companion object {
        const val SOURCE = "map"
        const val TAKE_OVER_MS = 1_000L
        val TRY = Regex("~\\d+\"")
        const val EARTH = 40_075_016.68
        val looks: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "KavMapLook").apply { isDaemon = true } }
    }
}

private const val EXT_LINES = "kav-ext-line"
private const val EXT_DOTS = "kav-ext-dot"
private const val EXT_MARKS = "kav-ext-mark"
private const val EXT = "kav-ext"

internal class RustStyle(private val drawer: RustDrawer) : MapStyle {
    private val map get() = drawer.batched()
    override val isFullyLoaded get() = drawer.isSet(this)
    override fun ensureKavLayers() {}

    // Its groups' numbers in the order they're painted.
    private val layers = (LINES_UNDER + LINES_OUT.take(3) + LINES_IN.take(3) + LINES + LINES_OUT.drop(3) + LINES_IN.drop(3) +
        listOf(DRIVEN_CASING, DRIVEN_LAYER) + OVER_RIDES + EXT_LINES + DOT_LAYERS.keys + "kav-mark" + "kav-mark-turn" +
        HALO_LAYERS + "kav-live-dot" + GHOSTS + RIDER_LAYER +
        listOf(MARK_OUT, TURN_OUT, GLIDE_MARK_OUT, GLIDE_TURN_OUT, "kav-live-mark", "kav-live-turn", GLIDE_MARK, GLIDE_TURN, PICKED_ID, EXT_DOTS, EXT_MARKS))
        .withIndex().associate { (i, id) -> id to i }
    private val order = HashMap(layers)
    private val alpha = HashMap<String, Float>()
    private val put = HashMap<String, RustShapes>()
    // A picture under all the names it was added by. Live names one for each vehicle, though they look one of a few ways: each a
    // picture of its own, a city's vehicles filled the engine's sheet, and those with no room on it weren't drawn.
    private class Picture(val name: String, val size: Pair<Int, Int>) { var names = 0 }
    private val pictures = java.util.IdentityHashMap<Bitmap, Picture>()
    private val images = HashMap<String, Pair<Bitmap, Picture>>()
    // The names marks were handed over with before their pictures came.
    private val awaited = HashSet<String>()
    private fun picture(name: String) = images[name]?.second?.name ?: name.also { awaited += it }
    private var kept: Map<String, Float> = emptyMap()
    private var shapes: List<NativeMap.Shape> = emptyList()

    private fun group(layer: String) = order.getValue(layer)

    // Everything of Kav's off the map, its opacities as a style's are at first.
    // since: the number of the last of it, which comes after the style itself.
    fun empty() {
        for (id in order.keys) { map.lines(group(id), emptyList()); map.dots(group(id), emptyList()); map.marks(group(id), emptyList()); map.areas(group(id), emptyList()); set(id, 1f) }
        set(PICKED_ID, 0f)
        for (id in HALO_LAYERS) since = map.swell(group(id), 1f)
    }
    var since = Long.MAX_VALUE
        private set

    // What this style's screen has put so far.
    private val given = HashSet<String>()
    private fun filled(layer: String): Int { given += layer; return group(layer) }

    // In the place of another style on the same screen: with the theme changed all of Kav's own was gone until it was put again,
    // the stops and the arrow for half a second. What the last style had stays until then, and what isn't put again goes (dropRest).
    fun takeOver() { since = map.top(group(LINES[0]), emptyList()) }
    fun dropRest() {
        if (!isFullyLoaded) return
        for (id in order.keys) {
            if (id !in given) { map.lines(group(id), emptyList()); map.dots(group(id), emptyList()); map.marks(group(id), emptyList()); map.areas(group(id), emptyList()) }
            if (id !in alpha) set(id, if (id == PICKED_ID) 0f else 1f)
        }
        drawer.dropOld()
    }

    override fun clear() {
        put.clear(); shapes = emptyList(); kept = emptyMap(); alpha.clear(); arrow = null; turned = null
        order.putAll(layers)
        empty()
        drawer.left()
    }

    override fun lines(lines: List<MapLine>, over: (MapLine) -> Boolean): Any = RustShapes.Lines(lines, over)
    override fun dots(dots: List<MapDot>): Any = RustShapes.Dots(dots)
    override fun marks(marks: List<MapMarker>): Any = RustShapes.Marks(marks)
    override fun live(g: MapGeometry, fades: Map<String, Pair<Float, Float>>): LiveShapes = RustLive(g, fades)

    override fun put(source: String, shapes: Any) {
        val s = shapes as RustShapes
        put[source] = s
        atOnce { drawer.put(source, give(source, s)) }
    }

    override fun atOnce(what: () -> Unit) = map.atOnce(what)

    // The number of the last of its changes.
    private fun give(source: String, s: RustShapes): Long {
        var last = 0L
        fun lines(ids: List<String>, of: List<List<RustMap.Line>>) = ids.forEachIndexed { i, id -> last = map.lines(filled(id), of[i]) }
        fun dots(id: String, of: List<RustMap.Dot>) { last = map.dots(filled(id), of) }
        fun marks(id: String, of: List<RustMap.Mark>) { last = map.marks(filled(id), of) }
        when (s) {
            is RustShapes.Lines -> when (source) {
                SRC_OVER_RIDES -> lines(OVER_RIDES, s.dashes)
                SRC_LINES_IN -> lines(LINES_IN, s.layers)
                SRC_LINES_OUT -> lines(LINES_OUT, s.layers)
                else -> lines(LINES_UNDER + LINES, s.layers)
            }
            is RustShapes.Dots -> when (source) {
                SRC_DOTS -> for ((id, fade) in DOT_LAYERS) dots(id, s.of { it.fade == fade })
                SRC_LIVE_DOTS -> dots("kav-live-dot", s.of { true })
                else -> {
                    val glides = source == SRC_GLIDE_HALOS
                    fun rider(d: MapDot) = d.id == "me:halo"
                    dots(if (glides) GLIDE_HALO_OUT else HALO_OUT, s.of(kept) { !rider(it) && it.fade == FOCUS_OUT })
                    dots(if (glides) GLIDE_HALO else HALO_LAYER, s.of(kept) { !rider(it) && it.fade != FOCUS_OUT })
                    if (!glides) dots(RIDER_HALO, s.of { rider(it) })
                }
            }
            is RustShapes.Marks -> when (source) {
                SRC_MARKS -> { marks("kav-mark", s.of(::picture) { !it.turns }); marks("kav-mark-turn", s.of(::picture) { it.turns }) }
                SRC_LIVE_MARKS, SRC_GLIDE_MARKS -> {
                    val (out, turnOut, mark, turn) = if (source == SRC_LIVE_MARKS) listOf(MARK_OUT, TURN_OUT, "kav-live-mark", "kav-live-turn")
                        else listOf(GLIDE_MARK_OUT, GLIDE_TURN_OUT, GLIDE_MARK, GLIDE_TURN)
                    marks(out, s.of(::picture, kept) { !it.turns && it.fade == FOCUS_OUT })
                    marks(turnOut, s.of(::picture, kept) { it.turns && it.fade == FOCUS_OUT })
                    marks(mark, s.of(::picture, kept) { !it.turns && it.fade != FOCUS_OUT })
                    marks(turn, s.of(::picture, kept) { it.turns && it.fade != FOCUS_OUT })
                }
                GHOSTS -> marks(source, s.of(::picture, scale = .85f) { true })
                else -> marks(source, s.of(::picture) { true })
            }
        }
        return last
    }

    private var arrow: MapMarker? = null
    private var turned: Float? = null

    override fun driven(road: DrivenRoad, at: Pair<Double, Double>): Any? = road.world(at)

    override fun rider(mark: MapMarker?, driven: Any?) {
        arrow = mark
        val road = driven as DoubleArray?
        map.lines(filled(DRIVEN_CASING), listOfNotNull(road?.let { RustMap.Line(it, MapInk.bg.toArgb(), 8f) }))
        map.lines(filled(DRIVEN_LAYER), listOfNotNull(road?.let { RustMap.Line(it, MapInk.routeIdle.toArgb(), 4f) }))
        drawer.put(SRC_RIDER, giveArrow())
    }

    override fun turnRider(degrees: Float) { turned = degrees; giveArrow() }
    private fun giveArrow() = map.marks(filled(RIDER_LAYER), RustShapes.Marks(listOfNotNull(arrow?.let { it.copy(rotation = turned ?: it.rotation) })).of(::picture) { true })

    private fun set(id: String, a: Float, ms: Int = 0) { if (alpha.put(id, a) != a) map.opacity(group(id), a, ms) }

    // The picked stop's mark comes and goes over a moment by itself.
    override fun opacity(layer: String, a: Float) = set(layer, a, if (layer == PICKED_ID) PICKED_FADE_MS.toInt() else 0)

    override fun alphas() = object : LiveAlpha {
        override fun layer(id: String, a: Float) = opacity(id, a)
        // Each mark carries its own alpha here, whatever its layer's.
        override fun source(source: String, hasOwn: Boolean) {}
        override fun over(kept: Map<String, Float>) {
            if (kept == this@RustStyle.kept) return
            this@RustStyle.kept = kept
            atOnce { for (id in listOf(SRC_LIVE_HALOS, SRC_LIVE_MARKS, SRC_GLIDE_HALOS, SRC_GLIDE_MARKS)) put[id]?.let { give(id, it) } }
        }
    }

    override fun pulse(share: Float, radius: Float?) { for (id in HALO_LAYERS) map.swell(group(id), share) }

    // The headings' groups under their vehicles'. Told before a crowd is first put.
    override fun together() = atOnce {
        for ((turn, mark) in listOf(TURN_OUT to MARK_OUT, "kav-live-turn" to "kav-live-mark")) {
            val (t, m) = group(turn) to group(mark)
            if (t < m) continue
            order[turn] = m; order[mark] = t
            for (id in listOf(turn, mark)) map.opacity(group(id), alpha[id] ?: 1f)
        }
        put[SRC_LIVE_MARKS]?.let { give(SRC_LIVE_MARKS, it) }
    }

    override fun addImage(name: String, image: Bitmap) {
        val was = images[name]
        if (was?.first === image) return
        val p = pictures.getOrPut(image) { Picture("kav-picture-${drawer.pictured++}", image.width to image.height).also { map.image(it.name, image) } }
        p.names++
        images[name] = image to p
        was?.let { letGo(it) }
        // On the marks that have it already.
        if (was != null || awaited.remove(name)) atOnce {
            for ((id, s) in put) if (s is RustShapes.Marks && s.marks.any { it.icon == name }) give(id, s)
            if (arrow?.icon == name) giveArrow()
        }
    }
    fun pictureNames() = pictures.values.map { it.name }
    override fun removeImage(name: String) { images.remove(name)?.let { letGo(it) } }
    private fun letGo(it: Pair<Bitmap, Picture>) { if (--it.second.names == 0) { pictures.remove(it.first); map.dropImage(it.second.name) } }

    override fun setExtShapes(shapes: List<NativeMap.Shape>) {
        this.shapes = shapes
        // One that draws its icon anew each second would fill the engine's sheet for pictures.
        val icons = shapes.mapNotNull { it.icon }.associateBy(::iconName)
        for ((name, icon) in icons) if (name !in images) addImage(name, icon)
        fun at(s: NativeMap.Shape, i: Int = 0) = Geo.x(s.points[2 * i + 1]) to Geo.y(s.points[2 * i])
        fun road(s: NativeMap.Shape) = DoubleArray(s.points.size / 2 * 2) { k -> at(s, k / 2).let { if (k % 2 == 0) it.first else it.second } }
        map.areas(filled(EXT_LINES), shapes.filter { it.kind == NativeMap.Kind.AREA && it.points.size >= 6 }.map { RustMap.Area(road(it), it.color, it.outline) })
        map.lines(group(EXT_LINES), shapes.filter { it.kind == NativeMap.Kind.LINE && it.points.size >= 4 }.map { RustMap.Line(road(it), it.color, it.widthDp) })
        val markers = shapes.filter { it.kind == NativeMap.Kind.MARKER && it.points.size >= 2 }
        map.dots(filled(EXT_DOTS), markers.filter { it.icon == null }.map { s ->
            at(s).let { (x, y) -> RustMap.Dot(x, y, 6f, s.color, 2f, MapInk.bg.toArgb()) }
        })
        drawer.put(EXT, map.marks(filled(EXT_MARKS), markers.mapNotNull { s ->
            s.icon?.let { icon -> at(s).let { (x, y) -> RustMap.Mark(x, y, picture(iconName(icon)), dx = s.dxDp, dy = s.dyDp) } }
        }))
        for (name in images.keys.filter { it.startsWith("kav-ext-") && it !in icons }) removeImage(name)
    }

    // Closed, only its own go: on a kept map the next screen's may have taken their place already.
    private var ghosts: MapStyle.Ghosts? = null
    override fun ghosts(): MapStyle.Ghosts = object : MapStyle.Ghosts {
        override fun put(ghosts: List<MapMarker>) = this@RustStyle.put(GHOSTS, RustShapes.Marks(ghosts))
        override fun close() { if (isFullyLoaded && this@RustStyle.ghosts === this) put(emptyList()) }
    }.also { ghosts = it }

    override fun glass() = object : MapStyle.GlassLayer {
        private var last = FloatArray(0)
        override val ready get() = true
        // Always over all the rest.
        override fun raise() {}
        override fun panes(values: FloatArray) { last = values }
        override fun ask() = map.askBare().toInt()
        override fun bare() = map.bare()
        override fun repaint() { map.glass(last) }
        override fun close() { map.glass(FloatArray(0)) }
    }

    // The engine stands them up and lays them flat itself, at the same tilts.
    override fun leanBuildings(tilt: Float, last: Float) = buildingsStep(tilt, last)
    override suspend fun warmBuildings() {}

    fun liveMarksAt(x: Float, y: Float, r: Float): List<String> {
        val view = drawer.seen ?: return emptyList()
        val live = listOf(SRC_LIVE_MARKS, SRC_GLIDE_MARKS).flatMap { (put[it] as? RustShapes.Marks)?.marks.orEmpty() }
        return marksAt(live, view, x, y, r) { images[it]?.second?.size }
    }

    fun extShapeAt(x: Float, y: Float): String? {
        val density = android.content.res.Resources.getSystem().displayMetrics.density
        return shapeAt(shapes, drawer.seen ?: return null, x, y, 12 * density, density)
    }

    private companion object {
        // The dots' layers in their order, with which of them each draws (MapDot.fade).
        val DOT_LAYERS = linkedMapOf(DOT_OUT to FOCUS_OUT, DOT_STOPS to FADE_STOPS, DOT_IN to FOCUS_IN, "kav-dot" to 0)
    }
}
