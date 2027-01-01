package uk.noammm.kav.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.composed
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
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

// From one page to the next, as between the tabs (TabStack): the one left is gone first (AWAY), and only then the new one
// comes in (IN), so their words never show through each other.
internal const val AWAY = 90
private const val IN = 210

// side: where the page comes from or goes to, 1 for the right and -1 for the left.
private fun pageIn(side: Int, wait: Int = AWAY): EnterTransition =
    slideInHorizontally(tween(IN, wait, LinearOutSlowInEasing)) { side * it / 6 } + fadeIn(tween(IN, wait, LinearOutSlowInEasing))

private fun pageOut(side: Int): ExitTransition =
    slideOutHorizontally(tween(AWAY, easing = FastOutLinearInEasing)) { side * it / 6 } + fadeOut(tween(AWAY, easing = FastOutLinearInEasing))

// Where the next page is: at the end side, which is the left in Hebrew.
private val ahead: Int get() = if (T.rtl) -1 else 1

fun forward(): ContentTransform = pageIn(ahead) togetherWith fadeOut(tween(AWAY, easing = FastOutLinearInEasing))

fun backward(): ContentTransform = fadeIn(tween(IN, AWAY, LinearOutSlowInEasing)) togetherWith pageOut(ahead)

// The same, for a page that isn't AnimatedContent's own (StayingPage).
internal fun pageSpec(comes: Boolean): FiniteAnimationSpec<Float> =
    if (comes) tween(IN, AWAY, LinearOutSlowInEasing) else tween(AWAY, easing = FastOutLinearInEasing)

internal fun pageShift(width: Float): Float = ahead * width / 6

// Home into the trip its handle was pulled to: it's seen until the trip is over it, never an empty screen between the two.
internal fun fading(): ContentTransform = fadeIn(tween(IN, AWAY, LinearOutSlowInEasing)) togetherWith fadeOut(tween(AWAY + IN))

// A page that comes over one that stays under it (the trip's plan over navigation): nothing has to leave first.
fun forwardOver(): EnterTransition = pageIn(ahead, wait = 0)

// Between things picked with chips, as a line's ways: the new one comes in from the side of its chip, the old one leaves
// the other way.
fun sideways(next: Boolean): ContentTransform {
    val from = if (next) ahead else -ahead
    return pageIn(from) togetherWith pageOut(-from)
}

// One thing in another's place: the old fades out as the new fades in, and the room eases to the new one's size.
internal fun inPlace(): ContentTransform = ContentTransform(
    fadeIn(tween(220, delayMillis = 60)), fadeOut(tween(150)),
    sizeTransform = SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 1f, stiffness = 500f) },
)

// What few rows of a list ever show (a live time, a distance): AnimatedVisibility, made only once there is something to
// show, as making one for each row that has nothing cost more than the row's words. What comes later comes with its motion.
@Composable
internal fun Sometimes(shown: Boolean, enter: EnterTransition, exit: ExitTransition, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(shown) }
    state.targetState = shown
    if (shown || state.currentState || !state.isIdle) AnimatedVisibility(state, modifier, enter = enter, exit = exit) { content() }
}

// The same for what a row seldom changes to: drawn as it is until it first changes, then one in the other's place, or, with
// fade, one fading over the other.
@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun <T> SeldomChanging(now: T, fade: FiniteAnimationSpec<Float>? = null, content: @Composable (T) -> Unit) {
    val state = remember { MutableTransitionState(now) }
    state.targetState = now
    var changed by remember { mutableStateOf(false) }
    if (state.currentState != now) changed = true
    if (!changed) return content(now)
    val change = rememberTransition(state, "seldom")
    if (fade != null) change.Crossfade(animationSpec = fade) { content(it) } else change.AnimatedContent(transitionSpec = { inPlace() }) { content(it) }
}

// Sometimes, for what comes in beside words in a row: they get the room it leaves them once, instead of being laid out
// again in each frame as it widens. It's uncovered from its end, as expandHorizontally shows it.
@Composable
internal fun SometimesBeside(shown: Boolean, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(shown) }
    state.targetState = shown
    if (!shown && !state.currentState && state.isIdle) return
    val change = rememberTransition(state, "beside")
    val seen = change.animateFloat({ tween(if (targetState) 200 else 120) }, "besideSeen") { if (it) 1f else 0f }
    val open = change.animateFloat({ spring(dampingRatio = 1f, stiffness = 500f) }, "besideOpen") { if (it) 1f else 0f }
    Box(Modifier.graphicsLayer { alpha = seen.value }.drawWithContent {
        val hidden = size.width * (1f - open.value).coerceIn(0f, 1f)
        if (hidden == 0f) drawContent()
        else if (layoutDirection == LayoutDirection.Ltr) clipRect(left = hidden) { this@drawWithContent.drawContent() }
        else clipRect(right = size.width - hidden) { this@drawWithContent.drawContent() }
    }) { content() }
}

// animateFloatAsState for a value that seldom changes, on something there are many of: no coroutine waits on it at rest.
@Composable
internal fun seldomMoving(to: Float, spec: AnimationSpec<Float>): Float {
    val value = remember { Animatable(to) }
    if (value.targetValue != to || value.isRunning) LaunchedEffect(to) { value.animateTo(to, spec) }
    return value.value
}

@Composable
internal fun seldomTint(to: Color, spec: AnimationSpec<Color>): State<Color> {
    val value = remember { Animatable(to) }
    if (value.targetValue != to || value.isRunning) LaunchedEffect(to) { value.animateTo(to, spec) }
    return value.asState()
}

// A size, as seldomTint.
@Composable
internal fun seldomSize(to: Dp, spec: AnimationSpec<Dp>): State<Dp> {
    val value = remember { Animatable(to, Dp.VectorConverter) }
    if (value.targetValue != to || value.isRunning) LaunchedEffect(to) { value.animateTo(to, spec) }
    return value.asState()
}

// Android's setting to remove animations is on: every animation is over in its first frame, so what waits by the clock
// (a delay) mustn't wait either.
internal suspend fun animationsOff(): Boolean = (currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f) <= 0f

// From 0 to 1 over ms, frame by frame from a frame of its own, each adding at most two frames' time: what comes in for the
// first time (a map, a tab) is made in long frames, and timed by the clock alone it was over before it was seen; this way
// a long frame holds it back instead. With animations off it's a cut.
internal suspend fun steadily(ms: Float, step: (Float) -> Unit) {
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
    if (scale <= 0f) { step(1f); return }
    var progress = 0f
    var last = withFrameNanos { it }
    while (progress < 1f) {
        val now = withFrameNanos { it }
        progress = (progress + minOf((now - last) / 1_000_000f, 33f) / (ms * scale)).coerceAtMost(1f)
        last = now
        step(progress)
    }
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

// there: it came with the rest a while ago and is only now scrolled to, so it's simply in its place. Coming in then, it
// left a hole where the list had stopped.
@Composable
fun Modifier.popIn(index: Int, key: Any?, there: () -> Boolean = { false }): Modifier {
    val progress = remember(key) { Animatable(if (there()) 1f else 0f) }
    LaunchedEffect(key) {
        if (progress.value >= 1f) return@LaunchedEffect
        if (!animationsOff()) delay(minOf(index, 7) * 45L)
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
// (enabled false), it's placed where it's put, as a row being dragged is, and glides again from there once on. passing:
// how much of it fades halfway there, for two that trade places, so their words don't mix as they cross.
fun Modifier.glide(enabled: Boolean = true, passing: Float = 0f): Modifier = composed {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val far = remember { floatArrayOf(0f) }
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
                    far[0] = from.getDistance()
                    scope.launch {
                        shift.snapTo(from)
                        shift.animateTo(androidx.compose.ui.geometry.Offset.Zero, spring(dampingRatio = 1f, stiffness = 500f))
                    }
                }
            }
            if (passing > 0f && offset != androidx.compose.ui.geometry.Offset.Zero && far[0] > 0f) {
                val left = (offset.getDistance() / far[0]).coerceIn(0f, 1f)
                p.placeWithLayer(offset.x.roundToInt(), offset.y.roundToInt()) { alpha = 1f - passing * 4f * left * (1f - left) }
            } else p.place(offset.x.roundToInt(), offset.y.roundToInt())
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
