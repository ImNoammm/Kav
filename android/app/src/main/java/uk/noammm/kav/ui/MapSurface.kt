package uk.noammm.kav.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.opengl.GLSurfaceView.EGLWindowSurfaceFactory
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.renderer.surfaceview.MapLibreGLSurfaceView
import org.maplibre.android.maps.renderer.surfaceview.keepThread
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uk.noammm.kav.data.MapFile
import uk.noammm.kav.map.Ring
import uk.noammm.kav.map.RustMap

// Each map draws on its own surface (a SurfaceView) instead of through Kav's window (a TextureView). On Noam's phone at
// 120 Hz a pinch showed 119.6 map frames a second with none over 25 ms apart this way, against 104.5 and 6 gaps through
// the window. Its surface sits under the window, seen through a hole the map punches in it, so none of Compose's
// alpha, glass or pictures of the screen see the map itself: what follows keeps the look the same on top of that.
// On Android 17 and newer it draws on a surface of its own under that one (OwnMapSurface); through the window there only if
// that can't be had.
internal val MAP_ON_SURFACE = android.os.Build.VERSION.SDK_INT < 37 || OwnMapSurface.factory != null

// The map's picture on a surface of its own, hung under its SurfaceView's. As the window changes (the small window, focus
// coming back) Android 17 holds the frames of the SurfaceView's own queue until the whole window is ready: the map's
// thread stopped in its swap, the main thread waited for that thread with no limit as the map changed size, left the
// screen or was taken down, and Kav froze until Android closed it (5.4.1 on a Pixel 7 and a Xiaomi). No sync of the window
// ever asks this surface's queue for a frame, so its swap never waits for one. The SurfaceView still places it, cuts it to
// its box and makes the hole it's seen through.
@androidx.annotation.RequiresApi(29)
internal class OwnMapSurface private constructor(private val view: SurfaceView) : EGLWindowSurfaceFactory {
    private val egl = org.maplibre.android.maps.renderer.egl.EGLWindowSurfaceFactory()
    private var under: SurfaceControl? = null
    private var layer: SurfaceControl? = null
    // What the map draws on, for a still of it (MapStill.take).
    var surface: Surface? = null
        @Synchronized get
        private set
    // Ends the map's thread, which stays as the map goes from page to page (keepThread).
    private var endThread = {}

    // On the map's thread: as the surface comes and at each new size of it. The last picture stays until the next is drawn.
    @Synchronized
    override fun createWindowSurface(e: EGL10, display: EGLDisplay, config: EGLConfig, window: Any): EGLSurface? {
        val on = view.surfaceControl?.takeIf { it.isValid } ?: return null
        val size = view.holder.surfaceFrame
        if (on !== under) {
            letGo()
            under = on
            layer = SurfaceControl.Builder().setName("Kav map").setParent(on).setFormat(PixelFormat.TRANSLUCENT)
                .setBufferSize(size.width(), size.height()).build()
                .also { SurfaceControl.Transaction().setLayer(it, 1).setVisibility(it, true).apply() }
        } else layer?.let { SurfaceControl.Transaction().setBufferSize(it, size.width(), size.height()).apply() }
        val to = surface ?: Surface(layer ?: return null).also { surface = it }
        return egl.createWindowSurface(e, display, config, to)
    }

    override fun destroySurface(e: EGL10, display: EGLDisplay, surface: EGLSurface) = egl.destroySurface(e, display, surface)

    // Once the map's thread has left it (its SurfaceView's surface going).
    @Synchronized
    fun letGo() {
        layer?.let { SurfaceControl.Transaction().reparent(it, null).apply(); it.release() }
        surface?.release()
        under = null; layer = null; surface = null
    }

    companion object {
        // Where MapLibre's surface view keeps what makes its surface: it has no way to be given another once it's made
        // (kept by name in proguard-rules.pro).
        val factory: java.lang.reflect.Field? = try {
            MapLibreGLSurfaceView::class.java.getDeclaredField("eglWindowSurfaceFactory").apply { isAccessible = true }
        } catch (_: ReflectiveOperationException) { null }

        fun of(view: SurfaceView) = view.tag as? OwnMapSurface

        fun give(view: SurfaceView) {
            if (android.os.Build.VERSION.SDK_INT < 37 || view !is MapLibreGLSurfaceView) return
            val own = OwnMapSurface(view)
            (factory ?: return).set(view, own)
            view.tag = own
            own.endThread = view.keepThread()
        }

        fun end(view: SurfaceView) {
            of(view)?.endThread?.invoke()
        }
    }
}

// MapLibre's surface has the main thread wait, with no limit, until the map has drawn at the surface's new size. If
// Android holds the window's frame for a sync just then (focus coming back, the small window, a first frame), the map's
// next frame waits for that frame and the two wait on each other: Kav froze until Android closed it (a Pixel 7, 15 Dec
// 2026). The new size goes to the map from a thread of its own instead, so the main thread never waits for it.
internal fun MapView.resizeOffMain() {
    val surface = renderView as? SurfaceView ?: return
    val own = surface as? SurfaceHolder.Callback2 ?: return
    OwnMapSurface.give(surface)
    surface.holder.removeCallback(own)
    surface.holder.addCallback(resizingOffMain(own, gone = { OwnMapSurface.of(surface)?.letGo() }))
}

// For good (MapPool, TileMap).
internal fun MapView.close() {
    (renderView as? SurfaceView)?.let(OwnMapSurface::end)
    onDestroy()
}

internal fun resizingOffMain(own: SurfaceHolder.Callback2, gone: () -> Unit = {}, run: (Runnable) -> Unit = resizing::execute): SurfaceHolder.Callback2 =
    object : SurfaceHolder.Callback2 by own {
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
            run { own.surfaceChanged(holder, format, width, height) }

        override fun surfaceDestroyed(holder: SurfaceHolder) { own.surfaceDestroyed(holder); gone() }

        // A default method of the interface, which delegation doesn't pass on: MapLibre's own tells the window when the
        // map has really drawn.
        override fun surfaceRedrawNeededAsync(holder: SurfaceHolder, drawingFinished: Runnable) =
            own.surfaceRedrawNeededAsync(holder, drawingFinished)
    }

private val resizing = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "KavMapResize").apply { isDaemon = true } }

// Whether a page is fading or sliding with a transition (a tab, a page opening or closing), read as it's drawn. A map on
// its own surface can't fade with its page: its hole goes through a fading page at full strength. So while any of these
// says so, every map shows a still of itself drawn by Compose instead, which fades and slides with its page like the rest.
internal object MapVeil {
    val sources = mutableStateListOf<() -> Boolean>()
    val on: Boolean get() = sources.any { it() }
}

// One transition the maps wait for, for as long as it's in the composition.
@Composable
internal fun VeilMaps(running: () -> Boolean) {
    if (!MAP_ON_SURFACE) return
    val now by rememberUpdatedState(running)
    DisposableEffect(Unit) {
        val source = { now() }
        MapVeil.sources += source
        onDispose { MapVeil.sources -= source }
    }
}

// In the content of an AnimatedContent or an AnimatedVisibility: while it comes or goes.
@Composable
internal fun AnimatedVisibilityScope.VeilMaps() {
    val t = transition
    VeilMaps { t.currentState != EnterExitState.Visible || t.targetState != EnterExitState.Visible }
}

// Whether a page lies over the whole of the maps here (navigation under the trip's plan, a tab under Settings). They stay
// as they are, to be there at once when it goes, but nothing on them moves by itself: a map nobody sees was drawn as often
// as the one in front of it.
internal val LocalMapCovered = compositionLocalOf { false }

// A map's last still frame and where it is, for what draws Kav's own layer where the map's hole is (the glass over a
// map, the theme's fade): image while the map rests, its plain ground colour while it moves.
internal class MapStill {
    var image by mutableStateOf<ImageBitmap?>(null)
    // The map's own glass is in the picture: the map as it is under each of its panes, and where those are whose glass is
    // in it whole.
    var unders by mutableStateOf(emptyList<Under>())
    var lifted by mutableStateOf(emptyMap<MapPane, Rect?>())
        private set
    var glass by mutableStateOf<MapGlass?>(null)
    var live: LiveMap? = null
    // Those of now over them: on a map that moves they are newer than the picture.
    // flies: on one that flies off, none of a place it has left: under a card swiped that stood still over the map.
    fun bare(flies: Boolean): List<Bare> = (glass?.unders.orEmpty() + unders).map { it.bare }.filter { !flies || it.ground == null || it.ground.moves == ground?.moves }
    // Whether the page draws it in the map's place just now (MapVeil).
    var shows: () -> Boolean = { false }
    // Where the map looks now, and how the ground has moved on the screen since it looked somewhere else: null when that
    // can't be told, the map having flown off too far.
    var groundNow: () -> Ground? = { null }
    var movedSince: (Ground) -> Matrix? = { null }
    // On a map whose glass is all its still's (Home) that moves along with the ground.
    var follows = false
    var ground: Ground? = null
    val moved: Matrix? get() = if (follows) ground?.let(movedSince) else null
    // Taken again now, for the picture of a look that goes (ThemeFade).
    var again: suspend () -> Unit = {}
    // What the map is drawn as now (mapAs), and was in the picture: null while it changes its look.
    var drawnAs: () -> Any? = { null }
    var made: Any? = null
    // The map is still in the last look, or not all of the new one is on it yet.
    var turning: () -> Boolean = { false }
    // It hadn't turned yet as the picture of the last look had to go (ThemeFade): its plain ground is seen until it has.
    var late by mutableStateOf(false)
    var at by mutableStateOf(Offset.Zero)
    var size by mutableStateOf(IntSize.Zero)
    var tint by mutableStateOf(Color.Transparent)
    // It, while the map still has its shape: a turned phone or a split screen drew it stretched until the next one.
    val fitting: ImageBitmap? get() = image?.takeIf { sameShape(it.width, it.height, size.width, size.height) }
    // What lies under glass (bare), or in the map's hole: null for plain ground. One in the last look is no ground for glass in the
    // new one: that is plain until there's another.
    fun under(bare: Boolean): ImageBitmap? = fitting.takeUnless { late || bare && turning() }
    // The two pictures it takes turns copying into, so the one shown (turn) isn't the one being written.
    val spare = arrayOfNulls<Bitmap>(2)
    var turn = 0
    // How far the camera had got (TileMap's cameraMoves) when it was taken.
    var moves = -1
        private set
    // What the map's glass had been sent (MapGlass.sent).
    var sent = 0
        private set
    private val taking = Mutex()

    // The map as it is now, and as it is under its glass. False when it couldn't be copied, or not of one moment: its glass
    // came, moved or went meanwhile (atOnce: taken all the same). small: for blurred glass alone, a quarter of it.
    suspend fun renew(surface: SurfaceView, now: Int, atOnce: Boolean = false, small: Boolean = false): Boolean = taking.withLock {
        val on = glass
        val sent = on?.sent ?: 0
        val before = on?.unders.orEmpty()
        val whole = on?.lifted.orEmpty()
        val at = groundNow()
        val made = drawnAs()
        val new = take(surface, size.width, size.height, if (small) STILL_PIXELS / 4 else STILL_PIXELS) ?: return@withLock false
        if (!atOnce && (glass !== on || (on?.sent ?: 0) != sent)) return@withLock false
        turn = 1 - turn
        moves = now
        ground = at
        this.sent = sent
        this.made = made
        image = new
        unders = underIn(before, on?.unders.orEmpty())
        lifted = whole
        true
    }
}

// The map as it was a frame ago, small, blurred and without the glass it draws itself: what the glass in Kav's window shows while a pane moves
// over the map. The window draws it straight from the GPU (RustMap.onPicture). A copy of the map (MapStill) came every few frames at best,
// and was blurred anew in the window each time: glass stood still over a map flying to the next step, and the cards swiped there dropped frames.
internal class LiveMap(private val map: RustMap) {
    private var count by mutableIntStateOf(0)
    private var made = 0
    private var image: ImageBitmap? = null
    // Those the screen may still be drawing.
    private val before = ArrayDeque<Bitmap>()

    // Whether there are any by now.
    var comes = false
        private set
    fun want() { if (map.onPicture == null) map.onPicture = { comes = true; count++ } }
    fun leave() { map.onPicture = null; comes = false; image = null }

    // The newest; whoever reads it as it's drawn is drawn again with the next one.
    val picture: ImageBitmap? get() {
        if (count != made) {
            made = count
            map.picture()?.let {
                image = it.asImageBitmap()
                before += it
                // Each holds its buffer until then, and by itself the phone lets go of them only after many.
                if (before.size > Ring.KEPT) before.removeFirst().recycle()
            }
        }
        return image
    }
}

// The map a trip starts on: its picture, and the part of the map its way was framed in.
internal class StartMap(val image: ImageBitmap, val room: Viewport)

// The picture without the glass that was on it.
internal fun MapStill.bare(): ImageBitmap? {
    val from = image?.asAndroidBitmap() ?: return null
    if (size.width <= 0 || size.height <= 0) return null
    val k = from.width / size.width.toFloat()
    val into = Bitmap.createBitmap(from.width, from.height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(into)
    canvas.drawBitmap(from, 0f, 0f, null)
    val smooth = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    for (b in unders.map { it.bare }) canvas.drawBitmap(b.image.asAndroidBitmap(), null,
        android.graphics.RectF(b.box.left * k, b.box.top * k, b.box.right * k, b.box.bottom * k), smooth)
    return into.asImageBitmap()
}

// Four places on the map as they were on the screen at the camera's move so and so (TileMap's cameraMoves).
internal class Ground(val moves: Int, val places: List<Pair<Double, Double>>)

// A picture of a map at at, moved as the ground has since.
internal fun DrawScope.onGround(at: Offset, by: Matrix?, draw: DrawScope.() -> Unit) = drawIntoCanvas {
    val c = it.nativeCanvas
    c.save()
    c.translate(at.x.roundToInt().toFloat(), at.y.roundToInt().toFloat())
    if (by != null) c.concat(by)
    draw()
    c.restore()
}

// How four places on a map at from have moved on the screen, now at to: the ground is flat, so all of a picture of it moves so.
// Null while it can't be told (a place behind the horizon).
internal fun movedBy(from: List<Offset>, to: List<Offset>): Matrix? {
    fun flat(l: List<Offset>) = FloatArray(8) { i -> l[i / 2].let { if (i % 2 == 0) it.x else it.y } }
    val all = flat(from) + flat(to)
    if (all.any { !it.isFinite() || kotlin.math.abs(it) > 1e5f }) return null
    return Matrix().takeIf { it.setPolyToPoly(flat(from), 0, flat(to), 0, 4) }
}

// Whether a w x h picture can stand for one of the other size: within a fiftieth of its shape.
internal fun sameShape(w: Int, h: Int, forW: Int, forH: Int): Boolean =
    kotlin.math.abs(w.toLong() * forH - h.toLong() * forW) * 50 <= h.toLong() * forW

// All that tells one picture of a map from another of the same place: its look, its kind and names, and the screen it was framed
// for, whose text size and side also say where the panels lay whose glass is in it.
internal fun mapAs(ctx: android.content.Context, look: Any = K.look to K.mapTone, map: Any = MapFile.type to MapFile.names): Any =
    with(ctx.resources.configuration) { listOf(look, map, MapFile.buildings3d, T.rtl, densityDpi, fontScale, screenWidthDp, screenHeightDp) }

internal class MapCover { var box by mutableStateOf(Rect.Zero) }

internal object MapStills {
    // The maps on their own surfaces seen now (started), in root coordinates.
    val shown = mutableStateListOf<MapStill>()

    // Whether each of them has a still to stand in for it: a page whose map has none yet would lose it to plain ground
    // as it follows the back gesture (BackFollow).
    val ready: Boolean get() = shown.all { it.fitting != null || it.size.height == 0 }

    // Home's map's last still as Home closed, with its ground and the place it was centered on. A page opened over Home
    // ends its map, and the Home that comes back makes a new one: it stands on this until it has drawn again
    // (TileMap's carryStill), instead of on plain ground and then "Loading the map" for most of a second.
    private var home: KeptStill? = null
    // And the followed trip's map's, as its page closed for Home, by the trip and its card (of).
    private var trip: KeptStill? = null
    // Kept only while it's still a picture of what the map would show: drawn the same (made, mapAs), the rider not 50 m away, and
    // the same trip on it, or none (of).
    private class KeptStill(val image: ImageBitmap, val made: Any, val at: Pair<Double, Double>?, val of: Any?, val camera: Camera? = null) {
        fun of(at: Pair<Double, Double>?, of: Any?, now: Any): ImageBitmap? = image.takeIf {
            made == now && this.of == of &&
                if (at == null || this.at == null) at == this.at else metres(this.at.first, this.at.second, at.first, at.second) < 50
        }
    }

    fun keepHome(image: ImageBitmap?, made: Any?, at: Pair<Double, Double>, of: Any? = null) { home = if (image == null || made == null) null else KeptStill(image, made, at, of) }
    fun homeAt(at: Pair<Double, Double>, of: Any?, now: Any): ImageBitmap? = home?.of(at, of, now)
    fun keepTrip(image: ImageBitmap, made: Any, at: Pair<Double, Double>?, of: Any, camera: Camera? = null) { trip = KeptStill(image, made, at, of, camera) }
    fun tripAt(at: Pair<Double, Double>?, of: Any, now: Any): ImageBitmap? = trip?.of(at, of, now)
    // Where the map looked in that picture: it opens there, and goes on from it to where its card has it by now.
    fun tripFrom(at: Pair<Double, Double>?, of: Any, now: Any): Camera? = trip?.takeIf { it.of(at, of, now) != null }?.camera

    // A route's map ahead of its page (MapWarmUp), by the trip: the page opens on it.
    private var ahead: KeptStill? = null
    fun keepAhead(image: ImageBitmap, made: Any, of: Any) { ahead = KeptStill(image, made, null, of) }
    fun aheadAt(of: Any, now: Any): ImageBitmap? = ahead?.of(null, of, now)

    // The map of the route's page in front, for the trip started from it, whose own map begins as this one is framed.
    var start: (() -> StartMap?)? = null

    fun drop() { home = null; trip = null; ahead = null }

    // When a pane that the map draws at rest was last drawn from its still, as it moves itself (liquidPane): navigation's cards.
    var stoodIn = 0L
    // A second, for a busy phone: each new still has it drawn again, and with that the next one is taken.
    val standsIn get() = android.os.SystemClock.uptimeMillis() - stoodIn < STILL_EVERY_MS

    // What lies solid over a map and is seen now, in root coordinates (coversMap).
    val covers = mutableStateListOf<MapCover>()

    // Whether a box at root position at, size size, lies over any map on its own surface in front now, with no sheet
    // under the whole of it.
    fun over(at: Offset, size: androidx.compose.ui.geometry.Size): Boolean = covers.none { c ->
        at.x >= c.box.left && at.y >= c.box.top && at.x + size.width <= c.box.right && at.y + size.height <= c.box.bottom
    } && shown.any { s ->
        s.size.width > 0 && s.size.height > 0 && at.x < s.at.x + s.size.width && at.x + size.width > s.at.x &&
            at.y < s.at.y + s.size.height && at.y + size.height > s.at.y
    }

    // Fills what's left transparent under what's drawn already, in the coordinates of a layer placed at origin in the
    // root: a map's hole in a copy of Kav's layer is filled with that map's still, and nothing else is touched. bare:
    // without the map's own glass, for glass to be drawn over it. While pages change there is no hole: the still is in the
    // copy, as faded as its page, and put under that too it stood in the tab bar's glass over a page that was gone.
    // flies: for a pane that moves as the map may (MapStill.bare).
    fun DrawScope.drawUnder(origin: Offset, bare: Boolean = true, flies: Boolean = false) {
        for (s in shown) {
            if (s.size.width <= 0 || s.size.height <= 0 || s.shows()) continue
            val at = s.at - origin
            val image = s.under(bare)
            if (bare && image != null) for (b in s.bare(flies)) drawImage(b.image,
                dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()) + b.box.topLeft, dstSize = b.box.size, blendMode = BlendMode.DstOver)
            if (image != null) onGround(at, s.moved) { drawImage(image, dstSize = s.size, blendMode = BlendMode.DstOver) }
            else drawRect(s.tint, at, androidx.compose.ui.geometry.Size(s.size.width.toFloat(), s.size.height.toFloat()),
                blendMode = BlendMode.DstOver)
        }
    }
}

// Lies solid over a map: glass over this has it behind, not the map.
@Composable
internal fun Modifier.coversMap(): Modifier {
    val cover = remember { MapCover() }
    val seen = LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value
        .isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(seen) {
        if (seen) MapStills.covers += cover
        onDispose { MapStills.covers -= cover }
    }
    return onGloballyPositioned { cover.box = boxInRoot(it) }
}

// About a megapixel at most: a whole screen's map at a little under full size, a map card at its own.
private const val STILL_PIXELS = 1_000_000f

internal fun View.findSurface(): SurfaceView? {
    if (this is SurfaceView) return this
    if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).findSurface()?.let { return it }
    return null
}

// The top w × h of the map's surface, copied off the GPU into one of the still's two pictures; null if it couldn't be.
internal suspend fun MapStill.take(surface: SurfaceView, w: Int, h: Int, pixels: Float = STILL_PIXELS): ImageBitmap? {
    if (w <= 0 || h <= 0 || !surface.holder.surface.isValid) return null
    val k = minOf(1f, sqrt(pixels / (w.toFloat() * h)))
    val bw = (w * k).roundToInt().coerceAtLeast(1)
    val bh = (h * k).roundToInt().coerceAtLeast(1)
    val into = spare[1 - turn]?.takeIf { it.width == bw && it.height == bh }
        ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { spare[1 - turn] = it }
    val ok = kotlinx.coroutines.suspendCancellableCoroutine { c ->
        // Kav's own engine draws on a surface of its own under this one.
        if (surface is uk.noammm.kav.map.MapHost) surface.still(into) { c.resume(it) }
        else try {
            val from = android.graphics.Rect(0, 0, w, h)
            val done = PixelCopy.OnPixelCopyFinishedListener { r -> c.resume(r == PixelCopy.SUCCESS) }
            val main = Handler(Looper.getMainLooper())
            val own = OwnMapSurface.of(surface)
            if (own == null) PixelCopy.request(surface, from, into, done, main)
            else own.surface?.let { PixelCopy.request(it, from, into, done, main) } ?: c.resume(false)
        } catch (_: IllegalArgumentException) { c.resume(false) }
    }
    return if (ok) into.asImageBitmap() else null
}
