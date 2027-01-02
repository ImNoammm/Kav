package uk.noammm.kav.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CustomLayer
import java.nio.IntBuffer
import kotlin.math.roundToInt

// Liquid glass over a moving map. A copy of a map on its own surface is behind the map and costs a whole pass of the
// window for each of its frames, so the map draws the glass itself, in the same frame as what's under it: a layer at the
// top of its style (android/glass/glass.cpp), told where the panes over it are. Kav's own pane is then only its hairline
// and what's written on it, and the map shows through as glass. A map in Kav's own layer (MAP_ON_SURFACE) draws only that
// of its own buttons.
//
// While a pane moves over its map or changes size, or something passes between them, the map's glass would be drawn where
// the pane was a moment before: it is the page's own glass meanwhile, over a copy of the map (liquidPane), so it never
// stops being glass. A map's own buttons have no copy, and are the cards' see-through shade (LIVE_SHADE) until they rest.
//
// The glass stays in the map for a few frames after its pane has left, and in every copy of the map. So before a pane's
// glass is drawn the map is read under it (Bare): that lies over the glass left behind (covers), and in the copy under the
// page's own glass (MapStills.drawUnder), or it would be glass on glass, flat and gray.

// Whether a list or a pager is at rest: not scrolled, nor stretched still from a pull past its end. A stretch draws what's
// on it elsewhere than where it's laid out, so glass drawn by a map wouldn't be under its pane.
@Composable
internal fun atRest(scrolled: ScrollableState, stretch: OverscrollEffect?): () -> Boolean {
    val rests = remember(scrolled, stretch) { mutableStateOf(true) }
    LaunchedEffect(scrolled, stretch) {
        snapshotFlow { scrolled.isScrollInProgress }.collectLatest { on ->
            if (!on) while (stretch?.isInProgress == true) withFrameNanos {}
            rests.value = !on
        }
    }
    return remember(rests) { { rests.value && !scrolled.isScrollInProgress } }
}

// The maps and what floats straight on them, on one screen: only a pane given one (LocalMapGlass) can be glass drawn by a
// map. What covers a map (a sheet, a list) gives null to what floats on it, or that would show the map's glass through
// whatever lies between. clear: false while something passes between them, as a list scrolled under a fixed bar.
// maps: those of the screen's own area, for panes on it that are clear by themselves (a pager's cards).
internal class MapGlassArea(val maps: SnapshotStateList<MapGlass> = mutableStateListOf(), clear: () -> Boolean = { true }) {
    // Derived, or every pane would be drawn again at each frame of the scroll or the pull it's worked out from.
    val clear by derivedStateOf(clear)
}

internal val LocalMapGlass = compositionLocalOf<MapGlassArea?> { null }

private object GlassLayer {
    const val ID = "kav-glass"
    val loaded by lazy { runCatching { System.loadLibrary("kavglass") }.isSuccess }
    external fun open(): Long
    external fun close(slot: Long)
    external fun host(slot: Long): Long
    external fun ready(slot: Long): Boolean
    // VALUES of glass.cpp for each pane.
    external fun panes(slot: Long, values: FloatArray)
    // Asks for the map under the panes, and the answer once it's there: the number of the asking, then BARE of glass.cpp.
    external fun ask(slot: Long): Int
    external fun bare(slot: Long): IntArray?
}

// The map under a pane, without its glass, and where on the map it is.
internal class Bare(val box: IntRect, val image: ImageBitmap, val ground: Ground? = null)

// A pane whose glass is, or was, on the map at place, and the map under it.
internal class Under(val pane: MapPane, val place: Rect, val bare: Bare)

// In a picture of the map: those there as it was asked for, and those there once it came. The map gives up what it no longer
// needs meanwhile, and the glass of a pane without its own would stay in the picture as gray.
internal fun underIn(before: List<Under>, after: List<Under>): List<Under> =
    before.filter { b -> after.none { it.pane === b.pane && it.place == b.place } } + after

private fun bares(v: IntArray, ground: Ground?) = buildMap {
    var i = 1
    while (i < v.size) {
        val w = v[i + 5]
        val h = v[i + 6]
        val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        image.copyPixelsFromBuffer(IntBuffer.wrap(v, i + 7, w * h))
        image.setHasAlpha(false)
        put(v[i], Bare(IntRect(v[i + 1], v[i + 2], v[i + 3], v[i + 4]), image.asImageBitmap(), ground))
        i += 7 + w * h
    }
}

internal val libreGlassLoaded get() = GlassLayer.loaded

// The glass as a layer of a MapLibre style.
internal fun libreGlass(map: MapLibreMap, style: Style) = object : MapStyle.GlassLayer {
    private val slot = GlassLayer.open()
    private val layer = CustomLayer(GlassLayer.ID, GlassLayer.host(slot))

    init { style.addLayer(layer) }

    override val ready get() = GlassLayer.ready(slot)

    // Above what was added to the map since, or that would lie on the glass.
    override fun raise() {
        if (style.isFullyLoaded && style.layers.lastOrNull()?.id != GlassLayer.ID && style.removeLayer(layer)) style.addLayer(layer)
    }

    override fun panes(values: FloatArray) = GlassLayer.panes(slot, values)
    override fun ask() = GlassLayer.ask(slot)
    override fun bare() = GlassLayer.bare(slot)
    override fun repaint() = map.triggerRepaint()

    override fun close() {
        if (style.isFullyLoaded) style.removeLayer(layer)
        GlassLayer.close(slot)
    }
}

// One map's glass: where the map is, and the panes on it.
internal class MapGlass(
    map: MapDrawer, private val layer: MapStyle.GlassLayer, private val scope: CoroutineScope,
    private val pictures: (IntArray, Ground?) -> Map<Int, Bare> = ::bares,
) {
    private val panes = LinkedHashSet<MapPane>()
    var root: Any? = null
    var box by mutableStateOf(Rect.Zero)
    // How large it's drawn: a page that follows the back gesture is smaller, with all that's on it.
    var scale by mutableStateOf(1f)
    // The still that stands in for the map while pages change.
    var still: MapStill? = null
    // The map has the layer and can draw with it: until then, and on a phone whose graphics won't take it, panes keep
    // their shade.
    var ready by mutableStateOf(false)
        private set
    // The map has come in whole: over one still hidden or fading in, glass would show the empty ground through itself.
    var shown by mutableStateOf(false)

    // For each pane the map draws, or did until a few frames ago.
    private val bare = mutableStateMapOf<MapPane, Bare>()
    // In the order they're drawn: what's read around a pane has the glass of those before it. One that has gone too, for as
    // long as its glass may still be there.
    val unders get() = (panes + bare.keys).mapNotNull { p -> bare[p]?.let { b -> p.place?.let { Under(p, it, b) } } }
    // Where the panes are whose glass is on the screen.
    val lifted get() = panes.filter { it.lifted && it.on === this }.associateWith { it.place }
    // Counts what the map was sent, and the times panes left it.
    var sent = 0
        private set
    var left by mutableIntStateOf(0)
        private set

    private var frames = 0
    private var asked = 0
    private var answered = 0
    // Where the map looked at each asking not answered yet.
    private val grounds = HashMap<Int, Ground?>()
    // The panes the map was last sent.
    private var last = emptySet<MapPane>()
    private var open = true
    private val drawn = map.onDrew {
        frames++
        if (open) {
            layer.ready.let { if (it != ready) ready = it }
            if (answered < asked) layer.bare()?.let { v -> scope.launch {
                // The answer's number is the map's own by then, that of its asking or a later one.
                val ground = grounds.filterKeys { it <= v[0] }.maxByOrNull { it.key }?.value
                grounds.keys.removeAll { it <= v[0] }
                val new = withContext(Dispatchers.Default) { pictures(v, ground) }
                panes.forEach { p -> new[p.id]?.let { bare[p] = it } }
                answered = v[0]
            } }
        }
    }

    init { layer.repaint() }

    fun close() {
        open = false
        drawn.close()
        layer.close()
        panes.clear()
    }

    fun add(pane: MapPane) { if (open) panes += pane }

    // Whether all of its panes have their glass by now.
    val whole get() = panes.all { it.lifted || it.under !== this }

    // Where on the map a box in the root is, however large the two are drawn.
    fun placeOf(at: Rect) = placeOn(box, scale, at)

    // Whether what's seen here has this pane's glass: the map, or while pages change its still, which may be from before it.
    fun has(pane: MapPane) = still?.let { !it.shows() || it.lifted[pane].let { at -> at != null && at == pane.place } } ?: true

    fun raise() { if (open) layer.raise() }

    fun send() {
        if (!open) return
        val all = panes.filter { (it.glass.value > 0f || it.whole || it.reads) && it.on === this }
        val v = FloatArray(all.size * 13)
        all.forEachIndexed { i, p ->
            val r = placeOf(p.box)
            floatArrayOf(r.left, r.top, r.right, r.bottom, p.radius, p.tint.red, p.tint.green, p.tint.blue, p.tint.alpha,
                p.saturation, p.dp, if (p.whole) 1f else p.glass.value, p.id.toFloat()).copyInto(v, i * 13)
        }
        layer.panes(v)
        sent++
        layer.repaint()
        last = all.toSet()
        val gone = bare.keys.filter { it !in last }
        if (gone.isNotEmpty()) {
            left++
            // Whatever else is sent meanwhile: with a card changing height that was at every frame, and what lay under another
            // that had gone stayed on a map flying off for most of a second.
            scope.launch {
                drawnSent()
                gone.forEach { if (it !in last) bare.remove(it) }
            }
        }
    }

    // Without a pane that the page's own glass stands in for by now: once that is on the screen, or the pane would be clear
    // until then, as the map can be the quicker of the two.
    fun sendWithout() = scope.launch { repeat(3) { withFrameNanos {} }; send() }

    // Until what the map was last sent is on the screen: its next frame may have been on its way, and one is said to be done
    // before it's shown.
    suspend fun drawnSent(read: Int = 0) {
        val from = frames
        withTimeoutOrNull(1000) {
            while (open && (frames < from + 3 || answered < read)) { layer.repaint(); withFrameNanos {} }
        }
    }

    // The map under the panes as it is now, once that's on the screen.
    suspend fun read() {
        if (!open || panes.isEmpty() && bare.isEmpty()) return
        asked = layer.ask()
        grounds[asked] = still?.groundNow()
        drawnSent(read = asked)
    }

    // What covers() draws, each with how the ground under it has moved since. Flown off too far to tell, it is nowhere near.
    fun covered(): List<Pair<Under, Matrix?>> {
        val still = still
        if (still?.shows() == true) return still.unders.filter { !it.pane.here && it.pane.copied }.map { it to null }
        return unders.filter { !it.pane.here && it.pane.copied }.mapNotNull { u ->
            val ground = u.bare.ground ?: return@mapNotNull u to null
            still?.movedSince(ground)?.let { u to it }
        }
    }

    // Over the map, where it still has the glass of a pane that has moved or gone: the map as it was under it. The glass
    // of one with no copy goes along with it.
    fun DrawScope.covers() {
        for ((u, by) in covered()) {
            val r = u.pane.radius.coerceAtMost(u.place.minDimension / 2)
            clipPath(Path().apply { addRoundRect(RoundRect(u.place.inflate(1f), CornerRadius(r + 1f))) }) {
                onGround(Offset.Zero, by) {
                    drawImage(u.bare.image, dstOffset = u.bare.box.topLeft, dstSize = u.bare.box.size)
                }
            }
        }
    }

    // The pane has gone from the screen: its glass goes in a moment, as it faded itself.
    fun drop(pane: MapPane) {
        if (pane !in panes) return
        pane.whole = false
        // Under the page's own glass, there at once.
        if (pane.copied && !pane.gone) { panes -= pane; sendWithout(); return }
        scope.launch {
            pane.fade(0f, 120)
            // Back on this map meanwhile (the small trip window grown again): it stays, or nobody would draw its glass.
            if (pane.on === this@MapGlass && !pane.gone) return@launch
            panes -= pane
            send()
        }
    }
}

// One pane that may lie over a map.
internal class MapPane(private val area: MapGlassArea, private val root: Any) {
    var box by mutableStateOf(Rect.Zero)
    var radius = 0f
    var tint = Color.Transparent
    var saturation = 1f
    var dp = 1f
    // How much of it is the map's glass; the rest is its shade.
    val glass = Animatable(0f)
    // The map draws all of its glass, whatever there still is of the shade over it.
    var whole = false
    // The map is read under it, with no glass of it there yet.
    var reads = false
    val id = ++last
    var on: MapGlass? = null
        private set

    // The map wholly under it, if one there can draw its glass.
    val under: MapGlass? get() = if (!area.clear) null else area.maps.firstOrNull {
        it.ready && it.shown && it.root === root && !box.isEmpty && it.placeOf(box).let { at ->
            at.left >= -1 && at.top >= -1 && at.right <= it.box.width + 1 && at.bottom <= it.box.height + 1
        }
    }

    // The map it moves over, seen itself and not a still of it, for that map's picture of a frame ago (LiveMap).
    val over: MapStill? get() = area.maps.firstOrNull { it.ready && it.shown && it.root === root }?.still?.takeIf { it.live != null && !it.shows() }

    // The page's own glass stands in for the map's (liquidPane), until that one is there.
    var copied = false
    // It does as the pane moves, or waits for the map's: not for good, as on the cards cut at the edge beside the one in front.
    val passes get() = (!area.clear || !box.isEmpty) && area.maps.any { it.ready }
    // The map's glass is there: from then the page's own goes, or, with no copy, the shade is see-through as the pane moves.
    var lifted by mutableStateOf(false)
        private set

    // Where on the map its glass was sent to, and whether it's still over that, and seen there.
    var place by mutableStateOf<Rect?>(null)
        private set
    val here get() = on?.let { under === it && place == it.placeOf(box) && it.has(this) } ?: false

    // How much of the cards' shade lies on it, with a of it meant to be glass. All of it until it was glass once: the map
    // would show through it sharp, and then as glass.
    fun shade(a: Float) = 1f - a.coerceIn(0f, 1f) * (glass.value + (1f - glass.value) * (if (lifted) 1f - LIVE_SHADE else 0f))

    suspend fun fade(to: Float, ms: Int) = glass.animateTo(to, tween(ms)) { on?.send() }

    suspend fun follow() = snapshotFlow { under?.let { it to it.placeOf(box) } }.collectLatest { at ->
        if (at?.first !== on) {
            on?.drop(this)
            glass.snapTo(0f)
            lifted = false
            on = at?.first
        }
        val map = on ?: return@collectLatest
        map.add(this)
        // Under the page's glass, which is there at once, the map's goes unseen. With none of its own drawn the map isn't
        // asked for anything: it would draw itself again at each frame of the pane's move.
        if (glass.value > 0f || whole) {
            whole = false
            if (copied) { lifted = false; glass.snapTo(0f); map.sendWithout() } else map.send()
            if (glass.value > 0f) fade(0f, (90 * glass.value).toInt())
        }
        delay(80)
        map.raise()
        reads = true
        try { map.send(); map.read() } finally { reads = false }
        place = at?.second
        // The map's glass is on the screen before the page's goes from over it, or the pane would be clear until then. They
        // look the same, so it goes at once: over the map's it's glass on glass, which is flat and dark.
        if (copied) {
            glass.snapTo(1f)
            map.send()
            map.drawnSent()
            lifted = true
        } else {
            // Nothing but its shade over it: that goes only once the glass is there, or a busy map shows through sharp.
            whole = true
            map.send()
            map.drawnSent()
            // Under the picture of the last look nobody sees it come.
            if (map.still?.turning?.invoke() == true) glass.snapTo(1f) else glass.animateTo(1f, tween(220))
            lifted = true
        }
    }

    // No longer on the screen, for good.
    var gone = false
        private set

    fun leave() { gone = true; on?.drop(this) }

    private companion object { var last = 0 }
}

@Composable
internal fun rememberMapPane(radius: Dp, clear: Boolean = false): MapPane? {
    val area = LocalMapGlass.current ?: return null
    val root = LocalView.current
    val density = LocalDensity.current
    val pane = remember(area, root) { MapPane(area, root) }
    val tint = if (clear) clearTint else liquidTint
    val light = K.light
    SideEffect {
        pane.radius = with(density) { radius.toPx() }
        pane.dp = density.density
        pane.saturation = if (light) 1.3f else 1.1f
        if (pane.tint != tint) { pane.tint = tint; pane.on?.send() }
    }
    LaunchedEffect(pane) { pane.follow() }
    DisposableEffect(pane) { onDispose { pane.leave() } }
    return pane
}

internal fun boxInRoot(at: LayoutCoordinates) = Rect(at.positionInRoot(), at.size.toSize())

// Where a box at at, in the root, is on a map at map drawn at this scale. In whole pixels: a page shrinking under the back
// gesture moves nothing on its map, and rounding would make it look so at each of its frames.
internal fun placeOn(map: Rect, scale: Float, at: Rect) =
    Rect(Offset(((at.left - map.left) / scale).roundToInt().toFloat(), ((at.top - map.top) / scale).roundToInt().toFloat()),
        Size(at.width.roundToInt().toFloat(), at.height.roundToInt().toFloat()))

// Where a pane is, for its map. None while something cuts it, as the cards beside the one in front are cut at the edge
// of their pager: the map can't cut its glass there, and would draw it whole over what's beside them.
private fun paneInRoot(at: LayoutCoordinates): Rect {
    val root = at.findRootCoordinates()
    val whole = root.localBoundingBoxOf(at, clipBounds = false)
    val seen = root.localBoundingBoxOf(at)
    val cut = seen.left > whole.left + 1 || seen.top > whole.top + 1 || seen.right < whole.right - 1 || seen.bottom < whole.bottom - 1
    return if (cut) Rect.Zero else boxInRoot(at)
}

internal fun Modifier.placed(pane: MapPane): Modifier = onGloballyPositioned { pane.box = paneInRoot(it) }

// A pane on a map with no copy of the page to blur (a map's own buttons): the map's glass, or the cards' own shade.
@Composable
internal fun Modifier.mapPane(pane: MapPane, radius: Dp, glass: (() -> Float)?): Modifier =
    placed(pane).clip(RoundedCornerShape(radius)).drawBehind {
        drawRect(K.surface, alpha = if (pane.under != null) pane.shade(glass?.invoke() ?: 1f) else 1f)
    }

// A map's own part: its glass, for as long as its style and the screen last. The modifier goes on the map's box. shown:
// whether the map has come in.
@Composable
internal fun Modifier.drawsGlass(area: MapGlassArea, map: MapDrawer, style: MapStyle?, shown: Boolean, still: MapStill): Modifier {
    if (!K.liquid || !liquidGlassReady) return this
    val root = LocalView.current
    val scope = rememberCoroutineScope()
    var box by remember { mutableStateOf(Rect.Zero) }
    var glass by remember { mutableStateOf<MapGlass?>(null) }
    // Made anew for each style, all the panes were without it for a while after a change of look.
    var first by remember(map) { mutableStateOf<MapStyle?>(null) }
    if (first == null && style?.isFullyLoaded == true) first = style
    val of = if (map.keepsGlass) first else style
    DisposableEffect(area, map, of) {
        val made = of?.takeIf { map.keepsGlass || it.isFullyLoaded }?.glass()?.let { MapGlass(map, it, scope) }?.also { it.root = root; it.box = box; it.still = still; it.shown = shown; area.maps += it }
        glass = made
        still.glass = made
        onDispose { made?.let { area.maps -= it; it.close() }; glass = null; still.glass = null }
    }
    SideEffect { glass?.shown = shown }
    return onGloballyPositioned {
        box = boxInRoot(it)
        glass?.box = box
        glass?.scale = if (it.size.width == 0) 1f else it.findRootCoordinates().localBoundingBoxOf(it, clipBounds = false).width / it.size.width
    }
}
