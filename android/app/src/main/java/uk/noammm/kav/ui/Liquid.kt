package uk.noammm.kav.ui

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.draw
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

// The AGSL shaders below are from Kyant0's AndroidLiquidGlass (Apache License 2.0, Copyright 2025 Kyant).

// Over the bare page a pane comes out the cards' own shade, with what passes under it showing through.
internal val liquidTint: Color get() = glassTint(.72f)

// A round button's: small and with no words on it, it's clearer, or over a dark map nothing would show through it.
internal val clearTint: Color get() = glassTint(.45f)

private fun glassTint(a: Float): Color {
    fun over(card: Float, page: Float) = ((card - (1 - a) * page) / a).coerceIn(0f, 1f)
    return Color(over(K.surface.red, K.bg.red), over(K.surface.green, K.bg.green), over(K.surface.blue, K.bg.blue), a)
}

// How much of the cards' shade covers a live map under a pane: text on it stays easy to read.
internal const val LIVE_SHADE = .84f

// blurred: only over a page that is nothing but its map, the copy of it that the panes moving over it share.
class LiquidBackdrop internal constructor(internal val layer: GraphicsLayer, internal val blurred: MapBlur?) {
    internal var origin by mutableStateOf(Offset.Zero)
}

// A map's copy at half size, blurred once for all the panes over it and kept so: a pane that moves only bends its own
// piece of it. Blurred for each pane by itself, navigation's step cards had nine of them blurred at every frame of a swipe.
// It's made again when the map draws, and not at all while no pane asks for it. flies: MapStills.drawUnder's.
internal class MapBlur(private val blur: GraphicsLayer, private val kept: GraphicsLayer) {
    private var made: Any? = null

    @RequiresApi(33)
    fun DrawScope.of(backdrop: LiquidBackdrop, flies: Boolean): GraphicsLayer {
        val page = backdrop.layer.size
        val now = listOf(page, backdrop.origin, K.bg, K.light, density, MapStills.shown.map { listOf(it.image, it.bare(flies), it.at, it.size, it.shows()) })
        if (now == made) return kept
        made = now
        val half = IntSize((page.width * SCALE).roundToInt().coerceAtLeast(1), (page.height * SCALE).roundToInt().coerceAtLeast(1))
        blur.renderEffect = glassBlur(GLASS_BLUR.toPx() * SCALE).asComposeRenderEffect()
        blur.record(size = half) {
            scale(SCALE, SCALE, pivot = Offset.Zero) {
                drawLayer(backdrop.layer)
                with(MapStills) { drawUnder(backdrop.origin, flies = flies) }
            }
            drawRect(K.bg, blendMode = BlendMode.DstOver)
        }
        // In a layer of its own, so what's blurred is kept as a picture.
        kept.compositingStrategy = CompositingStrategy.Offscreen
        kept.record(size = half) { drawLayer(blur) }
        return kept
    }

    companion object { const val SCALE = .5f }
}

private val GLASS_BLUR = 4.dp

@RequiresApi(33)
private fun glassBlur(radius: Float) = RenderEffect.createChainEffect(
    RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP),
    RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(if (K.light) 1.3f else 1.1f) })),
)

private fun glassColors() = ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(if (K.light) 1.3f else 1.1f) })

@Composable
internal fun rememberLiquidLayer(mapOnly: Boolean = false): LiquidBackdrop {
    val layer = rememberGraphicsLayer()
    val blur = if (mapOnly) rememberGraphicsLayer() else null
    val kept = if (mapOnly) rememberGraphicsLayer() else null
    return remember(layer) { LiquidBackdrop(layer, if (blur != null && kept != null) MapBlur(blur, kept) else null) }
}

// In a layer of its own, or what moves over it (a card swiped, a sheet pulled) has it all recorded again at every frame.
internal fun Modifier.liquidSource(backdrop: LiquidBackdrop): Modifier = this
    .graphicsLayer()
    .onPlaced { backdrop.origin = it.positionInRoot() }
    .drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }

// For a view that redraws every frame, like a map: Compose reports a change anywhere as the whole screen changing, so
// each frame of the map would make every glass pane over the same page draw itself again, even one nowhere near it.
// Drawn into a RenderNode that clips to its bounds, the change stays the map's own box, and only a pane over the map
// redraws with it. The layer inside is what the view's own redraws record again.
// fades: of a list's row, whose picture fades out after the row itself is gone.
internal fun Modifier.ownDamage(fades: Boolean = false): Modifier =
    if (Build.VERSION.SDK_INT >= 29) then(OwnDamageElement(fades)).graphicsLayer() else this

@RequiresApi(29)
private data class OwnDamageElement(private val fades: Boolean) : ModifierNodeElement<OwnDamageNode>() {
    override fun create() = OwnDamageNode(fades)
    override fun update(node: OwnDamageNode) {}
}

@RequiresApi(29)
private class OwnDamageNode(private val fades: Boolean) : Modifier.Node(), DrawModifierNode {
    private var clipped: RenderNode? = null

    override fun ContentDrawScope.draw() {
        val out = drawContext.canvas.nativeCanvas
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        if (!out.isHardwareAccelerated || w <= 0 || h <= 0) { drawContent(); return }
        val n = clipped ?: RenderNode("ownDamage").also { clipped = it }
        n.setClipToBounds(true)
        n.setPosition(0, 0, w, h)
        val content = this
        val rec = n.beginRecording(w, h)
        try {
            draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(rec), size, drawContext.graphicsLayer) {
                content.drawContent()
            }
        } finally {
            n.endRecording()
        }
        out.drawRenderNode(n)
    }

    override fun onDetach() {
        if (!fades) clipped?.discardDisplayList()
        clipped = null
    }
}

// glass: how much of it is glass, read as it's drawn; the rest is the cards' own solid shade, which the glass comes to
// over the bare page. At none the glass isn't drawn at all, which spares the GPU while a pane moves over a moving map.
@Composable
@RequiresApi(33)
internal fun Modifier.liquidPane(backdrop: LiquidBackdrop, radius: Dp, glass: (() -> Float)? = null, clear: Boolean = false): Modifier {
    val pane = rememberGraphicsLayer()
    // The pane over a map: only bent, as what's under it is blurred already (MapBlur).
    val bent = if (backdrop.blurred != null) rememberGraphicsLayer() else null
    val lens = remember { RuntimeShader(LIQUID_REFRACTION) }
    var at by remember { mutableStateOf(Offset.Zero) }
    // Over a map in Kav's own layer its copy is as new as the map, and this glass stays: given over to the map's and back
    // at each move, one lay on the other for a frame or two.
    val onMap = if (MAP_ON_SURFACE) rememberMapPane(radius, clear) else null
    return this
        .onPlaced { at = it.positionInRoot() }
        .then(if (onMap != null) Modifier.placed(onMap) else Modifier)
        .clip(RoundedCornerShape(radius))
        .drawWithCache {
            val r = radius.toPx().coerceAtMost(size.minDimension / 2)
            val dispersion = .25f
            val blur = GLASS_BLUR.toPx()
            val band = (size.minDimension * .3f).coerceIn(24.dp.toPx(), 48.dp.toPx())
            val reach = (size.minDimension * .65f).coerceIn(52.dp.toPx(), 110.dp.toPx())
            // A shader only gets the pixels inside its clip, so the lens bends inward: it never looks past the pane's edge,
            // and only the blur needs a margin of what's around it.
            val pad = blur * 3 + 2.dp.toPx()
            // A card or a sheet is sampled at half size: under the blur it looks the same, and its effects cost a quarter
            // as much, which is what keeps a map that redraws every frame smooth under it.
            val s = if (size.minDimension >= 120.dp.toPx()) .5f else 1f
            lens.setFloatUniform("size", size.width * s, size.height * s)
            lens.setFloatUniform("offset", -pad * s, -pad * s)
            lens.setFloatUniform("cornerRadii", r * s, r * s, r * s, r * s)
            lens.setFloatUniform("refractionHeight", band * s)
            lens.setFloatUniform("refractionAmount", -reach * s)
            lens.setFloatUniform("depthEffect", 1f)
            lens.setFloatUniform("chromaticAberration", dispersion)
            bent?.renderEffect = RenderEffect.createRuntimeShaderEffect(lens, "content").asComposeRenderEffect()
            pane.renderEffect = RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(lens, "content"),
                glassBlur(blur * s),
            ).asComposeRenderEffect()
            val padded = IntSize(((size.width + 2 * pad) * s).roundToInt(), ((size.height + 2 * pad) * s).roundToInt())
            onDrawBehind {
                val a = glass?.invoke()?.coerceIn(0f, 1f) ?: 1f
                if (a <= 0f) { drawRect(K.surface); return@onDrawBehind }
                // Over a map that draws the glass itself (MapGlass) this one is only there until the map's is.
                // A map on its own surface is copied from its still: with none yet, the shade.
                val copied = !MAP_ON_SURFACE || MapStills.ready
                onMap?.copied = copied
                if (bent != null) onMap?.over?.live?.want()
                if (onMap?.under != null && (!copied || onMap.lifted && onMap.here)) {
                    drawRect(K.surface, alpha = onMap.shade(a))
                    return@onDrawBehind
                }
                if (!copied && MapStills.over(at, size)) { drawRect(K.surface, alpha = 1f - (1f - LIVE_SHADE) * a); return@onDrawBehind }
                val away = at - backdrop.origin
                // Off the page to its side (navigation's cards beside the one shown): nobody sees it.
                val page = backdrop.layer.size
                if (page.width > 0 && (away.x >= page.width || away.x + size.width <= 0f)) { drawRect(K.surface); return@onDrawBehind }
                val passes = onMap?.passes == true
                if (passes) MapStills.stoodIn = android.os.SystemClock.uptimeMillis()
                val over = if (bent != null) onMap?.over else null
                val live = over?.live?.picture
                val shared = if (bent != null && live == null) backdrop.blurred?.run { of(backdrop, MapStills.standsIn) } else null
                val out = if (bent != null && (live != null || shared != null)) bent else pane
                out.record(size = padded) {
                    scale(s, s, pivot = Offset.Zero) {
                        translate(pad - away.x, pad - away.y) {
                            if (live != null) (over.at - backdrop.origin).let {
                                drawImage(live, dstOffset = IntOffset(it.x.roundToInt(), it.y.roundToInt()), dstSize = over.size, colorFilter = glassColors())
                            } else if (shared != null) scale(1 / MapBlur.SCALE, 1 / MapBlur.SCALE, pivot = Offset.Zero) { drawLayer(shared) }
                            else {
                                drawLayer(backdrop.layer)
                                // A map on its own surface is a hole in the layer: its still goes in it.
                                with(MapStills) { drawUnder(backdrop.origin, flies = passes) }
                            }
                        }
                    }
                    // The page's ground under all of it, wherever nothing was drawn.
                    drawRect(K.bg, blendMode = BlendMode.DstOver)
                }
                translate(-pad, -pad) { scale(1 / s, 1 / s, pivot = Offset.Zero) { drawLayer(out) } }
                drawRect(if (clear) clearTint else liquidTint)
                if (a < 1f) drawRect(K.surface, alpha = 1f - a)
            }
        }
}

private const val ROUNDED_RECT_SDF = """
float radiusAt(float2 coord, float4 radii) {
    if (coord.x >= 0.0) {
        if (coord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (coord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return sign(coord) * normalize(max(cornerCoord, 0.0));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}"""

private const val LIQUID_REFRACTION = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;

$ROUNDED_RECT_SDF

float circleMap(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(coord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    sd = min(sd, 0.0);

    float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = normalize(gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * normalize(centeredCoord));

    float2 refractedCoord = coord + d * grad;
    float dispersionIntensity = chromaticAberration * ((centeredCoord.x * centeredCoord.y) / (halfSize.x * halfSize.y));
    float2 dispersedCoord = d * grad * dispersionIntensity;

    half4 color = half4(0.0);

    half4 red = content.eval(refractedCoord + dispersedCoord);
    color.r += red.r / 3.5;
    color.a += red.a / 7.0;

    half4 orange = content.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
    color.r += orange.r / 3.5;
    color.g += orange.g / 7.0;
    color.a += orange.a / 7.0;

    half4 yellow = content.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
    color.r += yellow.r / 3.5;
    color.g += yellow.g / 3.5;
    color.a += yellow.a / 7.0;

    half4 green = content.eval(refractedCoord);
    color.g += green.g / 3.5;
    color.a += green.a / 7.0;

    half4 cyan = content.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
    color.g += cyan.g / 3.5;
    color.b += cyan.b / 3.0;
    color.a += cyan.a / 7.0;

    half4 blue = content.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
    color.b += blue.b / 3.0;
    color.a += blue.a / 7.0;

    half4 purple = content.eval(refractedCoord - dispersedCoord);
    color.r += purple.r / 7.0;
    color.b += purple.b / 3.0;
    color.a += purple.a / 7.0;

    return color;
}"""
