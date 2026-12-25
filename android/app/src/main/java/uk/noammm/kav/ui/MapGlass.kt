package uk.noammm.kav.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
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
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CustomLayer

// Liquid glass over a moving map. A copy of a map drawn by Compose is behind the map and costs a whole pass of the
// window for each of its frames, so the map draws the glass itself, in the same frame as what's under it: a layer at the
// top of its style (android/glass/glass.cpp), told where the panes over it are. Kav's own pane is then only its hairline
// and what's written on it, and the map shows through as glass.
//
// While a pane moves over its map or changes size it is the cards' see-through shade instead (LIVE_SHADE), and its glass
// comes in once it rests: the map's next frame would draw it where it was a moment before.

// The maps and what floats straight on them, on one screen: only a pane given one (LocalMapGlass) can be glass drawn by a
// map. What covers a map (a sheet, a list) gives null to what floats on it, or that would show the map's glass through
// whatever lies between. clear: false while something passes between them, as a list scrolled under a fixed bar.
internal class MapGlassArea(val clear: () -> Boolean = { true }) { val maps = mutableStateListOf<MapGlass>() }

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

    private val drawn = MapView.OnDidFinishRenderingFrameListener { _, _, _ -> if (open) GlassLayer.ready(slot).let { if (it != ready) ready = it } }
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
        val all = panes.filter { it.glass.value > 0f && it.on === this }
        val v = FloatArray(all.size * 12)
        all.forEachIndexed { i, p ->
            val r = p.box.translate(-box.left, -box.top)
            floatArrayOf(r.left, r.top, r.right, r.bottom, p.radius, p.tint.red, p.tint.green, p.tint.blue, p.tint.alpha,
                p.saturation, p.dp, p.glass.value).copyInto(v, i * 12)
        }
        GlassLayer.panes(slot, v)
        map.triggerRepaint()
    }

    // The pane has gone from the screen: its glass goes in a moment, as it faded itself.
    fun drop(pane: MapPane) {
        if (pane !in panes) return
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
    var on: MapGlass? = null
        private set

    // The map wholly under it, if one there can draw its glass.
    val under: MapGlass? get() = if (!area.clear()) null else area.maps.firstOrNull {
        it.ready && it.shown && it.root === root && !box.isEmpty && box.left >= it.box.left - 1 && box.top >= it.box.top - 1 &&
            box.right <= it.box.right + 1 && box.bottom <= it.box.bottom + 1
    }

    // How much of the cards' shade lies on it, with a of it meant to be glass.
    fun shade(a: Float) = 1f - a.coerceIn(0f, 1f) * (glass.value + (1f - glass.value) * (1f - LIVE_SHADE))

    suspend fun fade(to: Float, ms: Int) = glass.animateTo(to, tween(ms)) { on?.send() }

    suspend fun follow() = snapshotFlow { under?.let { it to box.translate(-it.box.left, -it.box.top) } }.collectLatest { at ->
        if (at?.first !== on) {
            on?.drop(this)
            glass.snapTo(0f)
            on = at?.first
        }
        val map = on ?: return@collectLatest
        map.add(this)
        map.send()
        if (glass.value > 0f) fade(0f, (90 * glass.value).toInt())
        delay(80)
        map.raise()
        fade(1f, 220)
    }

    // No longer on the screen, for good.
    var gone = false
        private set

    fun leave() { gone = true; on?.drop(this) }
}

@Composable
internal fun rememberMapPane(radius: Dp): MapPane? {
    val area = LocalMapGlass.current ?: return null
    val root = LocalView.current
    val density = LocalDensity.current
    val pane = remember(area, root) { MapPane(area, root) }
    val tint = liquidTint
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

// A pane on a map with no copy of the page to blur (a map's own buttons): the map's glass, or the cards' own shade.
@Composable
internal fun Modifier.mapPane(pane: MapPane, radius: Dp, glass: (() -> Float)?): Modifier =
    onGloballyPositioned { pane.box = boxInRoot(it) }.clip(RoundedCornerShape(radius)).drawBehind {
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
