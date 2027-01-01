package uk.noammm.kav.ui

import android.animation.ValueAnimator
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import uk.noammm.kav.Tab
import uk.noammm.kav.TabLifecycle

// Android's back gesture, followed by what it closes (Android 14 and later): a sheet and Settings go down a little with
// the finger, a page moves away from the finger's edge and shrinks a little over what's before it. A step inside Extensions
// moves aside alone, since its steps share one page (ExtensionsMain). Let go, it goes on
// from where it is; slid back, it returns. Elsewhere, with the three buttons and with animations off, Back is as ever.

// How far down a sheet or Settings goes with the finger, of its height.
internal const val FOLLOW_DOWN = .15f
// How far a page moves aside, and how much smaller it gets.
internal val FOLLOW_ASIDE = 24.dp
private const val FOLLOW_SMALLER = .04f

// The gesture's way eases out, so what follows it slows down before its end instead of stopping there.
private val followed = CubicBezierEasing(.1f, .1f, 0f, 1f)

// One place in Kav that Back closes. The finger's way there counts only while start took it; whatever ends the gesture
// (the finger, another app, a turned phone, what it closes going by itself), what followed is told once.
internal class FollowedBack(enabled: Boolean) : OnBackPressedCallback(enabled) {
    var start: (edge: Int) -> Boolean = { false }
    var move: (Float) -> Unit = {}
    var cancel: () -> Unit = {}
    var back: (following: Boolean) -> Unit = {}
    private var following = false

    override fun handleOnBackStarted(backEvent: BackEventCompat) { letGo(); following = start(backEvent.swipeEdge) }
    override fun handleOnBackProgressed(backEvent: BackEventCompat) { if (following) move(followed.transform(backEvent.progress)) }
    override fun handleOnBackCancelled() = letGo()
    override fun handleOnBackPressed() {
        val was = following
        following = false
        back(was)
    }

    fun letGo() { if (following) { following = false; cancel() } }
}

// As BackHandler, in the same order among the others, and told of the gesture on its way: start (whether it's followed,
// by the edge it comes from), move (how far, to 1), cancel, and onBack, whether or not it was followed.
@Composable
internal fun FollowBack(
    enabled: Boolean, start: (edge: Int) -> Boolean, move: (Float) -> Unit, cancel: () -> Unit, onBack: (following: Boolean) -> Unit,
) {
    val handler = remember { FollowedBack(enabled) }
    SideEffect {
        if (!enabled) handler.letGo()
        handler.isEnabled = enabled
        handler.start = { edge -> ValueAnimator.areAnimatorsEnabled() && start(edge) }
        handler.move = move
        handler.cancel = cancel
        handler.back = onBack
    }
    val backs = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, backs) {
        backs.addCallback(owner, handler)
        val away = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) handler.letGo() }
        owner.lifecycle.addObserver(away)
        onDispose { owner.lifecycle.removeObserver(away); handler.remove() }
    }
    val screen = LocalConfiguration.current.let { it.screenWidthDp to it.screenHeightDp }
    DisposableEffect(screen) { onDispose { handler.letGo() } }
}

// A page following the gesture, kept by what holds the page (FollowedContent).
@Stable
internal class BackFollow(private val scope: CoroutineScope) {
    // What the page uncovers: the page before it in its tab, or the tab it was opened from, over which it's on from.
    class Under(val page: Any?, val tab: Tab? = null, val from: Tab? = null)

    // Null while the page is at rest in its place.
    var under by mutableStateOf<Under?>(null)
        private set
    // How it ended: true once the page is off the screen, false once it's back in its place, null until then.
    var left by mutableStateOf<Boolean?>(null)
        private set
    // How far it has gone with the finger, and from there off the screen.
    var at by mutableFloatStateOf(0f)
        private set
    var gone by mutableFloatStateOf(0f)
        private set
    // The way it goes: 1 to the right, from the left edge, and -1 to the left.
    var side = 1
        private set
    var ready: () -> Boolean = { false }
    // Its tab gave way to the one under it: what it shows next is there at once, out of sight.
    var cut = false
    // On its way back into its place or off the screen: rest ends it, or it would mark the next gesture as over already.
    private var going: Job? = null

    fun start(edge: Int, over: Under): Boolean {
        if (under != null || !ready()) return false
        side = if (edge == BackEventCompat.EDGE_LEFT) 1 else -1
        under = over
        // One that has just gone is put back in its place first.
        if (over.tab != null) { tabs?.rest(); tabs = this }
        return true
    }

    fun move(to: Float) { at = to }

    fun cancel() {
        going = scope.launch {
            animate(at, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = 500f)) { v, _ -> at = v }
            left = false
        }
    }

    fun leave() {
        going = scope.launch {
            animate(0f, 1f, animationSpec = tween(200, easing = FastOutLinearInEasing)) { v, _ -> gone = v }
            left = true
        }
    }

    // Over: whatever is in front now stands in its place.
    fun rest() {
        going?.cancel(); going = null
        cut = gone > 0f && under?.tab != null
        under = null; left = null; at = 0f; gone = 0f
        if (tabs === this) tabs = null
    }

    companion object {
        // The page that uncovers another tab now (TabStack).
        var tabs by mutableStateOf<BackFollow?>(null)
            private set
    }
}

// How far aside a page is, in px, of a screen this wide: aside with the finger, then all the way off.
internal fun followShift(at: Float, gone: Float, aside: Float, width: Float): Float = (aside * at).let { it + (width - it) * gone }

@Composable
internal fun rememberBackFollow(): BackFollow {
    val scope = rememberCoroutineScope()
    val follow = remember { BackFollow(scope) }
    DisposableEffect(Unit) { onDispose { follow.rest() } }
    return follow
}

// Back from a page that follows the gesture. under: what it uncovers, null when Back does something else just now.
@Composable
internal fun PageBack(follow: BackFollow, enabled: Boolean = true, under: () -> BackFollow.Under?, onBack: () -> Unit) = FollowBack(
    enabled, start = { edge -> under()?.let { follow.start(edge, it) } == true }, move = follow::move, cancel = follow::cancel,
) { following ->
    onBack()
    if (following) follow.leave()
}

// Whether a page is only seen under another that follows the gesture: what costs much to start (Home's map) waits.
internal val LocalPeeked = compositionLocalOf { false }

// Whether the tab a page is in isn't the one asked for any more, though it may still be fading out (TabStack).
internal val LocalTabLeft = staticCompositionLocalOf<() -> Boolean> { { false } }

// Whether a page is on its way out, never to come back: its map stops drawing then (MapRun).
internal val LocalPageLeaving = compositionLocalOf { false }

// A page only seen under another: what it asks for, its maps and its Back wait until it's in front.
private object Peeked : LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
}

// As AnimatedContent, for pages that follow the back gesture: while one does, the page before it is made and drawn under
// it, the very one that stays when it has gone. The maps show their stills whenever pages change (MapVeil).
@Composable
internal fun <S> FollowedContent(
    targetState: S,
    follow: BackFollow,
    modifier: Modifier,
    transitionSpec: AnimatedContentTransitionScope<S>.() -> ContentTransform,
    label: String,
    stays: Staying<S>? = null,
    content: @Composable (S) -> Unit,
) {
    val pages = remember { SeekableTransitionState(targetState) }
    val transition = rememberTransition(pages, label)
    SideEffect { follow.ready = { pages.currentState == pages.targetState && pages.targetState == targetState && MapStills.ready } }
    val under = follow.under
    val left = follow.left
    val place = remember { FollowPlace() }
    val coming = remember { ComingPage() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = lifecycle.currentStateAsState()
    val tabLeft = LocalTabLeft.current
    LaunchedEffect(targetState, under, left) {
        val toMake = coming.page == targetState || stays?.page(targetState) != true
        coming.page = ComingPage.NONE
        if (under == null) {
            // Its tab goes too, with the page as it is: the next one, coming in meanwhile, flashed up over the tab's fade.
            snapshotFlow { tabLeft() && state.value.isAtLeast(Lifecycle.State.STARTED) }.first { !it }
            // Behind another tab too: the page is there as its tab comes in, rather than sliding in under that change.
            if (follow.cut || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { follow.cut = false; pages.snapTo(targetState) }
            else if (toMake && pages.currentState == pages.targetState && pages.currentState != targetState && !animationsOff()) {
                coming.leave(pages, targetState, transition)
            }
            // Also when it's there already: it's what settles the page a gesture came back to.
            pages.animateTo(targetState)
        } else if (under.tab == null) {
            @Suppress("UNCHECKED_CAST")
            val before = under.page as S
            if (left == null) pages.seekTo(0f, before)
            else { pages.snapTo(if (left) before else pages.currentState); follow.rest() }
        } else if (left == false) follow.rest() // Gone, it's the tab under it that comes in front (TabStack).
    }
    VeilMaps { follow.under != null || transition.currentState != transition.targetState }
    Box(modifier.onGloballyPositioned { place.of(it) }.noTaps { follow.under != null || transition.currentState != transition.targetState }) {
        if (stays != null) StayingPage(stays, targetState, pages, transition, follow, place, coming, content)
        transition.AnimatedContent(
            Modifier.fillMaxSize(),
            // Under the page that follows, the one before it just stands there.
            transitionSpec = {
                if (follow.under == null) transitionSpec()
                else ContentTransform(EnterTransition.None, ExitTransition.None, targetContentZIndex = -1f, sizeTransform = null)
            },
        ) { page ->
            if (stays?.page(page) == true) Spacer(Modifier.fillMaxSize())
            else {
                val peeked = follow.under != null && page != pages.currentState
                FollowedPage(follow, place, peeked) {
                    CompositionLocalProvider(LocalPageLeaving provides (!peeked && page != targetState)) {
                        coming.Room(page) { content(page) }
                    }
                }
            }
        }
    }
}

// The page coming in, made in pieces before the one left goes: made in one go, a stop's page held the screen for a tenth of
// a second before anything answered the tap.
internal class ComingPage {
    // The page being made, NONE once it can show. Null is a page as any other: Settings' list.
    var page by mutableStateOf<Any?>(NONE)
    private var room: Pair<SubcomposeLayoutState, @Composable () -> Unit>? = null
    private var size: Constraints? = null

    @Composable
    fun Room(of: Any?, content: @Composable () -> Unit) {
        val state = remember { SubcomposeLayoutState() }
        val now by rememberUpdatedState(content)
        val sized = remember { arrayOfNulls<Pair<IntSize, @Composable () -> Unit>>(1) }
        SubcomposeLayout(state, Modifier.fillMaxSize()) { constraints ->
            // Another function for another size, so the page is composed for that size before it is laid out in it.
            val at = IntSize(constraints.maxWidth, constraints.maxHeight)
            val whole = (sized[0]?.takeIf { it.first == at }
                ?: Pair<IntSize, @Composable () -> Unit>(at) { CompositionLocalProvider(LocalPageRoom provides at) { now() } }.also { sized[0] = it }).second
            val making = page == of
            if (making) { size = constraints; room = state to whole }
            val made = if (making) emptyList() else subcompose(Unit, whole).map { it.measure(constraints) }
            layout(constraints.maxWidth, constraints.maxHeight) { made.forEach { it.place(0, 0) } }
        }
    }

    // Makes it, while the first part of the change goes by (away), in which only the page left moves: that one answers the
    // tap, and goes no further than half its way until this one is whole, as nothing else would be on the screen.
    // strips: as makeAhead's.
    suspend fun <S> leave(pages: SeekableTransitionState<S>, to: S, transition: Transition<S>, away: Int = AWAY, strips: Int = 1) = coroutineScope {
        val pace = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        room = null
        page = to
        pages.seekTo(0f, to)
        val making = launch {
            while (room == null) withFrameNanos {}
            room?.let { (state, whole) -> state.makeAhead(Unit, { size }, strips, soon = true, page = whole) }
            page = NONE
        }
        val asked = withFrameNanos { it }
        var last = asked
        var at = 0f
        do {
            val now = withFrameNanos { it }
            val waits = making.isActive && now - asked < LONGEST_WAIT * 1_000_000L
            // A long frame counts as two at most, as in steadily.
            at = minOf(at + minOf((now - last) / 1e6f, 33f) / pace, if (waits) away / 2f else away.toFloat())
            last = now
            // No motion: it's there at once.
            if (transition.totalDurationNanos > away * 1_000_000L) pages.seekTo(at * 1e6f / transition.totalDurationNanos, to)
        } while (waits || at < away)
        page = NONE
        // Not ready even so: the rest is made as it shows.
        if (room == null) making.cancel()
    }

    companion object {
        val NONE = Any()
        private const val LONGEST_WAIT = 400
    }
}

@Composable
private fun FollowedPage(follow: BackFollow, place: FollowPlace, peeked: Boolean, page: @Composable () -> Unit) = CompositionLocalProvider(
    LocalPeeked provides peeked,
    LocalLifecycleOwner provides if (peeked) Peeked else LocalLifecycleOwner.current,
) {
    Box(Modifier.fillMaxSize().then(if (peeked) Modifier else Modifier.follows(follow, place)), propagateMinConstraints = true) { page() }
}

// A page others open over, which stays made under them, out of sight and with nothing in it running: going back to it only
// shows it, where making a list again held the screen for many frames. page: whether it is this one. before: whether it is
// one that this one was itself opened from: back there, it goes.
internal class Staying<S>(val page: (S) -> Boolean, val before: (S) -> Boolean = { false }) {
    // Whether anything of it is drawn. Under a page that follows the gesture, only when it's the one that page uncovers:
    // not over another tab, nor over another page of this one.
    @Suppress("UNCHECKED_CAST")
    fun shows(now: S, still: Boolean, inFront: Boolean, under: BackFollow.Under?): Boolean =
        if (under != null) inFront || (under.tab == null && page(under.page as S)) else !still || page(now)
}

// How much of a kept page shows, and how far aside it is. At rest they're made anew, whole: a change broken off by Back lasts
// longer than one that isn't, and once its page is gone the library puts these back to where they started, which was nothing.
@Composable
internal fun <S> Transition<S>.staying(stays: Staying<S>, still: Boolean): Pair<State<Float>, State<Float>> = key(still) {
    animateFloat({ pageSpec(stays.page(targetState)) }, "stayingShown") { if (stays.page(it)) 1f else 0f } to
        animateFloat({ pageSpec(stays.page(targetState)) }, "stayingAside") { if (stays.before(it)) 1f else 0f }
}

// It moves as AnimatedContent would move it by forward() and backward().
@Composable
private fun <S> StayingPage(
    stays: Staying<S>, now: S, pages: SeekableTransitionState<S>, transition: Transition<S>, follow: BackFollow, place: FollowPlace,
    coming: ComingPage, content: @Composable (S) -> Unit,
) {
    val made = remember { arrayOf<Any?>(ComingPage.NONE) }
    val still = follow.under == null && transition.currentState == transition.targetState && transition.targetState == now
    // Opened now, it is made in pieces as any page is.
    if (made[0] === ComingPage.NONE && stays.page(now) && pages.currentState != now) coming.page = now
    if (stays.page(now)) made[0] = now else if (still && stays.before(now)) made[0] = ComingPage.NONE
    if (made[0] === ComingPage.NONE) return
    @Suppress("UNCHECKED_CAST")
    val page = made[0] as S
    val (shown, aside) = transition.staying(stays, still)
    // Its field, if it was being typed in, lets the keyboard go.
    val focus = LocalFocusManager.current
    LaunchedEffect(stays.page(now)) { if (!stays.page(now)) focus.clearFocus() }
    val inFront = stays.page(pages.currentState)
    val peeked = follow.under != null && !inFront
    val shows = stays.shows(now, still, inFront, follow.under)
    TabLifecycle(!still || stays.page(now)) {
        // A layout of its own and not a modifier of one: a modifier that went from nothing to the list while its tab was out of
        // sight was measured, but never put in its place again as the tab came back, and the tab stayed empty.
        Layout(
            { FollowedPage(follow, place, peeked) { coming.Room(page) { content(page) } } },
            // The page the gesture takes away is over the one it uncovers.
            Modifier.fillMaxSize().zIndex(if (follow.under != null && inFront) 1f else -1f),
        ) { (kept), constraints ->
            val p = if (shows) kept.measure(constraints) else null
            layout(constraints.maxWidth, constraints.maxHeight) {
                p?.placeWithLayer(0, 0) {
                    if (follow.under == null) { alpha = shown.value; translationX = aside.value * pageShift(size.width) }
                }
            }
        }
    }
}

// Pages take no taps while they change places. The second tap of two quick ones landed on the page still coming in, not yet
// seen, and opened something there; one just after a back gesture landed on the page still leaving. A finger that moves
// goes on to the page it's on, so a page can be scrolled as it comes in.
internal fun Modifier.noTaps(changing: () -> Boolean): Modifier = composed {
    val now by rememberUpdatedState(changing)
    pointerInput(Unit) {
        val early = HashMap<PointerId, Offset>()
        awaitPointerEventScope {
            while (true) for (c in awaitPointerEvent(PointerEventPass.Initial).changes) {
                if (c.changedToDown()) { if (now()) early[c.id] = c.position }
                else if (!c.pressed) early.remove(c.id)?.let { if ((c.position - it).getDistance() < viewConfiguration.touchSlop) c.consume() }
            }
        }
    }
}

// Where the pages are on the screen: a theme's picture goes on under a page as it lies under the whole screen.
private class FollowPlace {
    var at = Offset.Zero
        private set
    var screen = Size.Zero
        private set

    fun of(page: LayoutCoordinates) {
        at = page.positionInRoot()
        screen = page.findRootCoordinates().size.toSize()
    }
}

// Solid over what's under it, its corners and edge coming in as it leaves its place; nothing at all at rest.
private fun Modifier.follows(follow: BackFollow, place: FollowPlace): Modifier = if (follow.under == null) this else graphicsLayer {
    val small = 1f - FOLLOW_SMALLER * follow.at
    scaleX = small
    scaleY = small
    translationX = follow.side * followShift(follow.at, follow.gone, FOLLOW_ASIDE.toPx(), size.width)
    shape = RoundedCornerShape(K.rSheet * follow.at)
    clip = true
}.drawWithContent {
    drawRect(K.bg)
    K.skin?.background?.let {
        inset(-place.at.x, -place.at.y, place.at.x + size.width - place.screen.width, place.at.y + size.height - place.screen.height) { cover(it) }
    }
    drawContent()
    drawRoundRect(K.separator, cornerRadius = CornerRadius((K.rSheet * follow.at).toPx()), style = Stroke(1.dp.toPx()), alpha = follow.at)
}
