package uk.noammm.kav.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.composed
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.spring

private const val FAST = 240
private const val MED = 360

fun forward(): ContentTransform =
    (slideInHorizontally(tween(MED)) { it / 6 } + fadeIn(tween(MED))) togetherWith
        fadeOut(tween(FAST))

fun backward(): ContentTransform =
    fadeIn(tween(MED)) togetherWith
        (slideOutHorizontally(tween(MED)) { it / 6 } + fadeOut(tween(FAST)))

// Between things picked with chips, as a line's ways: the new one comes in from the side of its chip, the old one leaves
// the other way.
fun sideways(next: Boolean): ContentTransform {
    val from = if (next != T.rtl) 1 else -1
    return (slideInHorizontally(tween(MED)) { from * it / 6 } + fadeIn(tween(MED))) togetherWith
        (slideOutHorizontally(tween(MED)) { -from * it / 6 } + fadeOut(tween(FAST)))
}

private val lift = spring<IntOffset>(dampingRatio = .9f, stiffness = 380f)

// No size animation: the default one grows search out of the middle of the screen.
fun searchIn(rise: Int) = ContentTransform(
    slideInVertically(lift) { rise } + fadeIn(tween(220, delayMillis = 30, easing = LinearOutSlowInEasing)),
    fadeOut(tween(FAST)), sizeTransform = null,
)

fun searchOut(rise: Int) = ContentTransform(
    fadeIn(tween(FAST)),
    slideOutVertically(tween(FAST, easing = FastOutLinearInEasing)) { rise } + fadeOut(tween(160)), sizeTransform = null,
)

@Composable
fun underSearch(open: Boolean): State<Float> = animateFloatAsState(
    if (open) 0f else 1f,
    if (open) tween(120, easing = LinearOutSlowInEasing) else tween(200, delayMillis = 80, easing = LinearOutSlowInEasing),
    label = "underSearch",
)

// A tab's icon tapped while the tab is in front: its list glides to its top. Each tap starts afresh, so a glide the
// rider's finger stopped doesn't keep the next tap from working.
@Composable
internal fun TopOnTap(model: uk.noammm.kav.KavModel, tab: uk.noammm.kav.Tab, toTop: suspend () -> Unit) {
    val go by rememberUpdatedState(toTop)
    LaunchedEffect(model, tab) { model.toTop.collectLatest { if (it == tab) go() } }
}

@Composable
fun LanguageSwitch(content: @Composable () -> Unit) {
    val dip = remember { Animatable(1f) }
    LaunchedEffect(T.wanted) {
        if (T.wanted == null) {
            if (dip.value < 1f) dip.animateTo(1f, tween(MED, easing = LinearOutSlowInEasing))
            return@LaunchedEffect
        }
        dip.animateTo(0f, tween(FAST / 2, easing = FastOutLinearInEasing))
        T.commit()
        dip.animateTo(1f, tween(MED, easing = LinearOutSlowInEasing))
    }
    val drift = if (T.rtl) -1f else 1f
    VeilMaps { dip.value < 1f }
    // Over the look's own color: the window behind is the phone's, a white flash under a black Kav on a light phone.
    Box(
        Modifier.fillMaxSize().background(K.bg).graphicsLayer {
            val p = dip.value
            alpha = p
            scaleX = 0.985f + 0.015f * p
            scaleY = 0.985f + 0.015f * p
            translationX = (1f - p) * 14.dp.toPx() * drift
        },
    ) { content() }
}

// The phone's power saver is on: what moves only for looks stays still.
internal fun savingPower(ctx: android.content.Context): Boolean =
    ctx.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true

@Composable
fun rememberLivePulse(): State<Float> {
    val t = rememberInfiniteTransition(label = "pulse")
    return t.animateFloat(
        initialValue = 0.85f, targetValue = 1.35f,
        animationSpec = infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulseScale",
    )
}

// bottom: pages held to the bottom (navigation's cards over the map). A taller one draws above the height between two
// pages, over the map, instead of losing its top mid-swipe.
fun Modifier.pageSized(pager: PagerState, heights: Map<Int, Int>, ceiling: Int, bottom: Boolean): Modifier =
    (if (bottom) this else clipToBounds()).layout { measurable, constraints ->
        val page = measurable.measure(constraints.copy(minHeight = 0, maxHeight = ceiling))
        val from = pager.currentPage
        val slide = pager.currentPageOffsetFraction
        val to = if (slide > 0f) from + 1 else from - 1
        val here = heights[from] ?: page.height
        val next = heights[to] ?: here
        val h = (here + (next - here) * abs(slide)).roundToInt().coerceIn(0, page.height)
        layout(page.width, h) { page.place(0, if (bottom) h - page.height else 0) }
    }

@Composable
fun Modifier.popIn(index: Int, key: Any?): Modifier {
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        if (progress.value >= 1f) return@LaunchedEffect
        delay(minOf(index, 7) * 45L)
        progress.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 420f))
    }
    return graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * 22.dp.toPx()
        scaleX = 0.97f + 0.03f * p
        scaleY = 0.97f + 0.03f * p
    }
}

// List keys that are each used once: a repeat gets the count of those before it, as a list can't show one key twice.
fun uniqueKeys(keys: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return keys.map { k -> seen.merge(k, 1, Int::plus)!!.let { n -> if (n == 1) k else "$k#$n" } }
}

// Eases a move within its parent instead of jumping there: a departure that moves along its row glides over. Off
// (enabled false), it's placed where it's put, as a row being dragged is, and glides again from there once on.
fun Modifier.glide(enabled: Boolean = true): Modifier = composed {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val shift = remember { Animatable(androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Offset.VectorConverter) }
    val last = remember { arrayOfNulls<androidx.compose.ui.geometry.Offset>(1) }
    layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        layout(p.width, p.height) {
            val at = coordinates?.positionInParent()
            val before = last[0]
            var offset = shift.value
            if (at != null) {
                last[0] = at
                // Drawn where it was this frame, then on its way.
                if (enabled && before != null && before != at) {
                    offset += before - at
                    val from = offset
                    scope.launch {
                        shift.snapTo(from)
                        shift.animateTo(androidx.compose.ui.geometry.Offset.Zero, spring(dampingRatio = 1f, stiffness = 500f))
                    }
                }
            }
            p.place(offset.x.roundToInt(), offset.y.roundToInt())
        }
    }
}

// A screen over the tabs (Settings, paying, the payment history, a report) slides up whole and opaque and back down,
// so the screen under it never shows through a fade.
fun modalIn(): EnterTransition = slideInVertically(spring(dampingRatio = 1f, stiffness = 400f)) { it }
fun modalOut(): ExitTransition = slideOutVertically(spring(dampingRatio = 1f, stiffness = 400f)) { it }

// A list's card or row as it comes, goes or moves, the same in every list: it fades in and out and glides to its place.
// quick: a row of a list that changes as it's typed into or picked from, which fades in as the one it replaces fades out,
// with no pause that would leave a hole in the card. glide false: placed where it's put, as a row being dragged is.
fun androidx.compose.foundation.lazy.LazyItemScope.listMotion(quick: Boolean = false, glide: Boolean = true): Modifier = Modifier.animateItem(
    fadeInSpec = if (quick) tween(120) else tween(220, delayMillis = 60),
    fadeOutSpec = tween(if (quick) 120 else 150),
    placementSpec = if (glide) spring(dampingRatio = 1f, stiffness = 500f, visibilityThreshold = IntOffset.VisibilityThreshold) else null,
)
