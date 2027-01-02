package uk.noammm.kav.ui

import android.graphics.Bitmap
import android.view.View
import androidx.compose.ui.geometry.Offset
import uk.noammm.kav.ext.NativeMap

// Who draws a map. TileMap decides what is on it, where it looks and how it all moves, and tells a drawer: MapLibre
// (LibreMap.kt) or Kav's own engine (RustDrawer.kt), whichever MapEngine says. What is on it goes by the names of its sources and layers in TileMap.kt.

// The map's view and its life, and what it tells as it draws, on the main thread; each told until closed.
internal interface MapDrawer {
    val view: View
    // Once it can be moved and given a style.
    fun ready(then: (MapEye) -> Unit)
    // The part of a start or a stop that waits for the map's own thread, to be done off the main one just before it (MapRun);
    // null where nothing waits.
    fun turning(on: Boolean): (() -> Unit)? = null
    fun onStart()
    fun onResume()
    fun onPause()
    fun onStop()
    fun close()
    fun setMaximumFps(rate: Int)
    // The network is back: the pieces that failed are asked for now, not after their pause.
    fun retry() {}
    // A frame drawn; whole: with everything it should show, or with pieces still to come.
    fun onDrew(told: (whole: Boolean) -> Unit): AutoCloseable
    // A source's shapes as last put have been taken in: the next frames have them.
    fun onTaken(told: (source: String) -> Unit): AutoCloseable
    // Whether the last frame has all that was put; null where that can't be told.
    val landed: Boolean? get() = null
    // Whether all that was put has been drawn once in this style, though some of it is on its way again, as a bus that drives always
    // is; null where that can't be told.
    val turned: Boolean? get() = null
    // Whether the last frame shows the place it was last told to look at; null where that can't be told.
    val there: Boolean? get() = null
    // Whether its glass stays from one style to the next; else each style has its own.
    val keepsGlass: Boolean get() = false
    // Its picture for the glass in Kav's window; null where it gives none.
    val live: LiveMap? get() = null
    // News of the pieces of the map itself (MapArrival).
    fun onPiece(told: (news: MapArrival.News, source: String, piece: String) -> Unit): AutoCloseable
}

// Where the map looks. Zooms are Kav's own (Geo).
internal interface MapEye {
    val zoom: Double
    val bearing: Double
    // The place lat, lon at anchor on a map of w x h pixels. plan: the move it's a moment of, for a map that can go on with it by itself.
    fun look(lat: Double, lon: Double, zoom: Double, bearing: Double, tilt: Double, anchor: Offset, w: Float, h: Float, plan: MapPlan? = null)
    fun onMove(told: () -> Unit): AutoCloseable
    // Between places and the screen as the map is drawn, tilted and turned.
    fun toScreen(lat: Double, lon: Double): Offset
    fun toPlace(at: Offset): Pair<Double, Double>
    fun metresPerPixel(lat: Double): Double
    // Whether it looks only at places outside Kav's maps' area (MapArrival.outside).
    fun outside(): Boolean
    // done: the style has been read. What was on the map before it is gone with the old one.
    fun setStyle(json: String, done: (MapStyle) -> Unit)
    // The ids of the live marks drawn within r px, nearest first, those fading out left out.
    fun liveMarksAt(x: Float, y: Float, r: Float): List<String>
    // The extension shape under a tap, the top one: its key (NativeMap.tapped), or null.
    fun extShapeAt(x: Float, y: Float): String?
}

// What is on a map: a style, and Kav's own sources and layers on it. Gone (isFullyLoaded false) once another is set.
internal interface MapStyle {
    val isFullyLoaded: Boolean
    fun ensureKavLayers()
    // Kav's own things off it, before it's kept for another screen.
    fun clear()

    // Shapes as this drawer takes them, made off the main thread, for put. over: a fading line drawn over the main lines
    // rather than under them; a main one, over those under the rides.
    fun lines(lines: List<MapLine>, over: (MapLine) -> Boolean = { !it.underRides }): Any
    fun dots(dots: List<MapDot>): Any
    fun marks(marks: List<MapMarker>): Any
    fun live(g: MapGeometry, fades: Map<String, Pair<Float, Float>> = emptyMap()): LiveShapes
    fun put(source: String, shapes: Any)
    // All that what() puts in one frame, where the drawer can.
    fun atOnce(what: () -> Unit) = what()

    // The rider's own mark, and the part of the ride driven up to at under it.
    fun driven(road: DrivenRoad, at: Pair<Double, Double>): Any?
    fun rider(mark: MapMarker?, driven: Any?)
    // The rider's arrow turned.
    fun turnRider(degrees: Float)

    fun opacity(layer: String, a: Float)
    fun alphas(): LiveAlpha
    // The halos at a share of their size; radius: the one size they all have, if they do.
    fun pulse(share: Float, radius: Float?)
    // Live's crowd: the headings under every vehicle, and all in the order they're given.
    fun together()

    fun addImage(name: String, image: Bitmap)
    fun removeImage(name: String)
    fun setExtShapes(shapes: List<NativeMap.Shape>)
    // The estimated buses, faint, under the rider's arrow and the vehicles.
    fun ghosts(): Ghosts
    // Null where it can't draw glass.
    fun glass(): GlassLayer?

    // The 3D buildings stood up or laid flat for a tilt: the step now, given the last.
    fun leanBuildings(tilt: Float, last: Float): Float
    suspend fun warmBuildings()

    interface Ghosts : AutoCloseable { fun put(ghosts: List<MapMarker>) }

    // The glass of the panes over the map (MapGlass), drawn over everything on it.
    interface GlassLayer : AutoCloseable {
        val ready: Boolean
        fun raise()
        fun panes(values: FloatArray)
        // Asks for the map under the panes, without their glass. The answer, once it's there: the number of the asking or a
        // later one, then for each pane its id, its box on the map (left, top, right, bottom), the picture's width and
        // height, and the picture.
        fun ask(): Int
        fun bare(): IntArray?
        fun repaint()
    }
}

// The opacity of the live layers that fade as layers.
internal interface LiveAlpha {
    fun layer(id: String, a: Float)
    // The vehicles over the rider's arrow and the share of their opacity each keeps (OverArrow).
    fun over(kept: Map<String, Float>)
    // Whether any of a source's shapes has an alpha of its own.
    fun source(source: String, hasOwn: Boolean)
}

// The live layer as shapes, each one's look made once an update: as vehicles glide only their places change. A mark's
// id is its vehicle's, with the halo and heading after a colon.
internal abstract class LiveShapes(g: MapGeometry, protected val fades: Map<String, Pair<Float, Float>>) {
    // At alpha 0 and not fading, a halo or mark is seen nowhere: it isn't sent (a bus merged into a group, LiveGroups).
    protected val haloList = g.halos.filter { it.alpha > 0f || it.id in fades }
    protected val markList = g.markers.filter { it.alpha > 0f || it.id in fades }
    val count = haloList.size + markList.size
    // Whether a halo or a mark has an alpha of its own (LiveAlpha): while it fades, and after.
    val ownHalos = haloList.any { it.alpha != 1f || it.id in fades }
    val ownMarks = markList.any { it.alpha != 1f || it.id in fades }
    val ownHalosAfter = haloList.any { (fades[it.id]?.second ?: it.alpha) != 1f }
    val ownMarksAfter = markList.any { (fades[it.id]?.second ?: it.alpha) != 1f }
    abstract val dots: Any

    // The halos and marks of all but the vehicles gliding, where they are.
    abstract fun still(moving: Set<String>): Pair<Any, Any>

    // The halos and marks of the vehicles gliding, t of the way, and of others staying where they are: their halos
    // (stayHalos) and marks (stayMarks) leave this source at different times. One fading is seen t of the way too.
    // fade: how much of one is seen then, by its id and its fade.
    abstract fun moving(t: Float, glides: Map<String, Glide>, stayHalos: Set<String> = emptySet(), stayMarks: Set<String> = stayHalos,
        fade: (String, Pair<Float, Float>) -> Float = { _, f -> f.first + (f.second - f.first) * t }): Pair<Any, Any>

    // All of them, the vehicles gliding t of the way.
    abstract fun together(t: Float, glides: Map<String, Glide>,
        fade: (String, Pair<Float, Float>) -> Float = { _, f -> f.first + (f.second - f.first) * t }): Pair<Any, Any>
}
