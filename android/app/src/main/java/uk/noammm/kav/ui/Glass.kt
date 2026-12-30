package uk.noammm.kav.ui

import android.os.Build
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

val LocalLiquidBackdrop = staticCompositionLocalOf<LiquidBackdrop?> { null }

// AGSL needs Android 13.
@get:androidx.annotation.ChecksSdkIntAtLeast(api = 33)
val liquidGlassReady get() = Build.VERSION.SDK_INT >= 33

// mapOnly: what the glass shows is a map and nothing else (LiquidBackdrop.blurred).
@Composable
fun rememberLiquidBackdrop(mapOnly: Boolean = false): LiquidBackdrop? =
    if (liquidGlassReady) rememberLiquidLayer(mapOnly) else null

fun Modifier.glassBackdrop(liquid: LiquidBackdrop?): Modifier =
    if (K.liquid && liquid != null) liquidSource(liquid) else this

// The floating layer: the tab bar, buttons over a map or a list, a field that stays on top. The cards' own shade and
// hairline, so it sits with them; glass where it's chosen, that same shade over the bare page.
// glass: how much of it is glass right now, read as it's drawn (liquidPane); none is the cards' solid shade.
// clear: a round button's clearer glass, with an edge of its own (glassEdge).
// outline: the hairline; the tab bar goes without it. One at the card corner on a skin's card is that card (panel).
@Composable
fun Modifier.glassSurface(radius: Dp = K.rCard, glass: (() -> Float)? = null, outline: Boolean = true, clear: Boolean = false): Modifier {
    val liquid = LocalLiquidBackdrop.current
    if (radius == K.rCard && (K.skin?.get("card") != null || K.skin?.get("cardTitle") != null)) return panel(radius, outline = outline)
    if (!liquidGlassReady || !K.liquid) return shade(radius, outline = outline)
    val pane = (if (liquid != null) liquidPane(liquid, radius, glass, clear)
        else rememberMapPane(radius, clear)?.let { mapPane(it, radius, glass) } ?: return shade(radius, outline = outline)).cardPiece()
    return if (clear) pane.glassEdge(RoundedCornerShape(radius)) else if (outline) pane.cardOutline(RoundedCornerShape(radius)) else pane
}

// A card on the page: its own shade and a hairline. solid: one that floats over others, a sheet or a menu. A card (one
// at the card corner) on a skin's card piece, and with its cardTitle strip across the top, the content below it.
fun Modifier.panel(radius: Dp = K.rCard, solid: Boolean = false, outline: Boolean = true): Modifier {
    val card = K.skin?.get("card")
    val title = K.skin?.get("cardTitle")
    if (radius != K.rCard || (card == null && title == null)) return shade(radius, solid, outline)
    val face = if (card != null) clip(RoundedCornerShape(radius)).skin(card).cardPiece() else shade(radius, solid, outline)
    if (title == null) return face
    val strip = (title.image.height * title.scale).dp
    return face.drawBehind { nineSlice(title, bottom = strip.toPx()) }.padding(top = strip)
}

// The cards' shade and hairline, never a skin's: the floating layer's when it isn't glass.
private fun Modifier.shade(radius: Dp, solid: Boolean = false, outline: Boolean = true): Modifier {
    val shape = RoundedCornerShape(radius)
    val pane = clip(shape).background(if (solid) K.surfaceRaised else K.surface).cardPiece()
    return if (outline) pane.cardOutline(shape) else pane
}

// How much of the page covers what scrolls under a page's title, from all of it down to none: easing away from both ends,
// as in a straight ramp the content was cut by a line where it began.
private val EDGE = Array(13) { i -> (i / 12f).let { t -> t to 1f - t * t * t * (t * (6f * t - 15f) + 10f) } }

@Composable
fun ScrollEdge(scrolled: Boolean, height: Dp = 40.dp) {
    val shown by animateFloatAsState(if (scrolled) 1f else 0f, tween(180), label = "scrollEdge")
    if (shown > 0f) Box(
        Modifier.fillMaxWidth().height(height).graphicsLayer { alpha = shown }
            .background(edgeBrush()),
    )
}

private fun edgeBrush(end: Float = Float.POSITIVE_INFINITY) =
    Brush.verticalGradient(*Array(EDGE.size) { i -> EDGE[i].let { (at, cover) -> at to K.bg.copy(alpha = cover) } }, endY = end)

// A page that scrolls whole, with that fade at its top.
@Composable
fun Modifier.scrolledPage(): Modifier = rememberScrollState().let { scrollEdge(it).verticalScroll(it) }

// The fade alone, for a page with its own scroll state: put before its verticalScroll.
@Composable
fun Modifier.scrollEdge(scroll: ScrollState, height: Dp = 40.dp): Modifier {
    val shown = animateFloatAsState(if (scroll.canScrollBackward) 1f else 0f, tween(180), label = "scrollEdge")
    return drawWithContent {
        drawContent()
        if (shown.value > 0f) drawRect(edgeBrush(height.toPx()), size = Size(size.width, height.toPx()), alpha = shown.value)
    }
}

@Composable
fun FloatingTop(
    top: @Composable ColumnScope.() -> Unit,
    estimate: Dp = 64.dp,
    fade: Dp = 0.dp,
    content: @Composable (topSpace: Dp, backdrop: Modifier) -> Unit,
) {
    val liquid = rememberLiquidBackdrop()
    val density = LocalDensity.current
    var topSpace by remember { mutableStateOf(estimate) }
    Box(Modifier.fillMaxSize()) {
        content(topSpace, Modifier.glassBackdrop(liquid))
        if (fade > 0.dp) ScrollEdge(scrolled = true, height = fade)
        CompositionLocalProvider(LocalLiquidBackdrop provides liquid) {
            Column(
                Modifier.fillMaxWidth().onSizeChanged { topSpace = with(density) { it.height.toDp() } },
                content = top,
            )
        }
    }
}
