package uk.noammm.kav.ui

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
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CustomLayer

// Liquid glass over a moving map. A copy of a map on its own surface is behind the map and costs a whole pass of the
// window for each of its frames, so the map draws the glass itself, in the same frame as what's under it: a layer at the
// top of its style (android/glass/glass.cpp), told where the panes over it are. Kav's own pane is then only its hairline
// and what's written on it, and the map shows through as glass. A map in Kav's own layer (MAP_ON_SURFACE) draws only that
// of its own buttons.
//
// While a pane moves over its map or changes size, or something passes between them, the map's glass would be drawn where
// the pane was a moment before: it is the page's own glass meanwhile, over a copy of the map (liquidPane), so it never
// stops being glass. A map's own buttons have no copy, and are the cards' see-through shade (LIVE_SHADE) until they rest.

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
}

// One map's glass: where the map is, and the panes on it.
internal class MapGlass(private val view: MapView, private val map: MapLibreMap, private val style: Style, private val scope: CoroutineScope) {
    private val slot = GlassLayer.open()
    private val layer = CustomLayer(GlassLayer.ID, GlassLayer.host(slot))
    private val panes = LinkedHashSet<MapPane>()
    var root: Any? = null
    var box by mutableStateOf(Rect.Zero)
    // The map has the layer and can draw with it: until then, and on a phone whose graphics won't take it, panes keep
    // their shade.
    var ready by mutableStateOf(false)
        private set
    // The map has come in whole: over one still hidden or fading in, glass would show the empty ground through itself.
    var shown by mutableStateOf(false)

    private var frames = 0
    private val drawn = MapView.OnDidFinishRenderingFrameListener { _, _, _ -> frames++; if (open) GlassLayer.ready(slot).let { if (it != ready) ready = it } }
    private var open = true

    init {
        style.addLayer(layer)
        view.addOnDidFinishRenderingFrameListener(drawn)
        map.triggerRepaint()
    }

    fun close() {
        open = false
        view.removeOnDidFinishRenderingFrameListener(drawn)
        if (style.isFullyLoaded) style.removeLayer(layer)
        GlassLayer.close(slot)
        panes.clear()
    }

    fun add(pane: MapPane) { if (open) panes += pane }

    // Above what was added to the map since, or that would lie on the glass.
    fun raise() {
        if (!open || !style.isFullyLoaded) return
        if (style.layers.lastOrNull()?.id != GlassLayer.ID && style.removeLayer(layer)) style.addLayer(layer)
    }

    fun send() {
        if (!open) return
        val all = panes.filter { (it.glass.value > 0f || it.whole) && it.on === this }
        val v = FloatArray(all.size * 12)
        all.forEachIndexed { i, p ->
            val r = p.box.translate(-box.left, -box.top)
            floatArrayOf(r.left, r.top, r.right, r.bottom, p.radius, p.tint.red, p.tint.green, p.tint.blue, p.tint.alpha,
                p.saturation, p.dp, if (p.whole) 1f else p.glass.value).copyInto(v, i * 12)
        }
        GlassLayer.panes(slot, v)
        map.triggerRepaint()
    }

    // Until what the map was last sent is on the screen: its next frame may have been on its way, and one is said to be done
    // before it's shown.
    suspend fun drawnSent() {
        val from = frames
        withTimeoutOrNull(1000) {
            while (open && frames < from + 3) { map.triggerRepaint(); withFrameNanos {} }
        }
    }

    // The pane has gone from the screen: its glass goes in a moment, as it faded itself.
    fun drop(pane: MapPane) {
        if (pane !in panes) return
        pane.whole = false
        // Under the page's own glass, there at once.
        if (pane.copied && !pane.gone) { panes -= pane; send(); return }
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
    var on: MapGlass? = null
        private set

    // The map wholly under it, if one there can draw its glass.
    val under: MapGlass? get() = if (!area.clear) null else area.maps.firstOrNull {
        it.ready && it.shown && it.root === root && !box.isEmpty && box.left >= it.box.left - 1 && box.top >= it.box.top - 1 &&
            box.right <= it.box.right + 1 && box.bottom <= it.box.bottom + 1
    }

    // The page's own glass stands in for the map's (liquidPane), until that one is there.
    var copied = false
    // The map's glass is there: from then the page's own goes, or, with no copy, the shade is see-through as the pane moves.
    var lifted by mutableStateOf(false)
        private set

    // How much of the cards' shade lies on it, with a of it meant to be glass. All of it until it was glass once: the map
    // would show through it sharp, and then as glass.
    fun shade(a: Float) = 1f - a.coerceIn(0f, 1f) * (glass.value + (1f - glass.value) * (if (lifted) 1f - LIVE_SHADE else 0f))

    suspend fun fade(to: Float, ms: Int) = glass.animateTo(to, tween(ms)) { on?.send() }

    suspend fun follow() = snapshotFlow { under?.let { it to box.translate(-it.box.left, -it.box.top) } }.collectLatest { at ->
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
            if (copied) { lifted = false; glass.snapTo(0f) }
            map.send()
            if (glass.value > 0f) fade(0f, (90 * glass.value).toInt())
        }
        delay(80)
        map.raise()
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
            glass.animateTo(1f, tween(220))
            lifted = true
        }
    }

    // No longer on the screen, for good.
    var gone = false
        private set

    fun leave() { gone = true; on?.drop(this) }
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
internal fun Modifier.drawsGlass(area: MapGlassArea, view: MapView, map: MapLibreMap?, style: Style?, shown: Boolean): Modifier {
    if (!K.liquid || !liquidGlassReady || !GlassLayer.loaded) return this
    val root = LocalView.current
    val scope = rememberCoroutineScope()
    var box by remember { mutableStateOf(Rect.Zero) }
    var glass by remember { mutableStateOf<MapGlass?>(null) }
    DisposableEffect(area, view, map, style) {
        val made = if (map != null && style != null && style.isFullyLoaded) MapGlass(view, map, style, scope).also { it.root = root; it.box = box; it.shown = shown; area.maps += it } else null
        glass = made
        onDispose { made?.let { area.maps -= it; it.close() }; glass = null }
    }
    SideEffect { glass?.shown = shown }
    return onGloballyPositioned { box = boxInRoot(it); glass?.box = box }
}
