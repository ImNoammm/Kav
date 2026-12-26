package uk.noammm.kav.ui

import android.animation.ValueAnimator
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import uk.noammm.kav.Tab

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
    content: @Composable AnimatedContentScope.(S) -> Unit,
) {
    val pages = remember { SeekableTransitionState(targetState) }
    val transition = rememberTransition(pages, label)
    SideEffect { follow.ready = { pages.currentState == pages.targetState && pages.targetState == targetState && MapStills.ready } }
    val under = follow.under
    val left = follow.left
    val place = remember { FollowPlace() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(targetState, under, left) {
        if (under == null) {
            // Behind another tab too: the page is there as its tab comes in, rather than sliding in under that change.
            if (follow.cut || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { follow.cut = false; pages.snapTo(targetState) }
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
    transition.AnimatedContent(
        modifier.onGloballyPositioned { place.of(it) }.noTaps { follow.under != null || transition.currentState != transition.targetState },
        // Under the page that follows, the one before it just stands there.
        transitionSpec = {
            if (follow.under == null) transitionSpec()
            else ContentTransform(EnterTransition.None, ExitTransition.None, targetContentZIndex = -1f, sizeTransform = null)
        },
    ) { page ->
        val scope = this
        val peeked = follow.under != null && page != pages.currentState
        CompositionLocalProvider(
            LocalPeeked provides peeked,
            LocalLifecycleOwner provides if (peeked) Peeked else LocalLifecycleOwner.current,
        ) {
            Box(Modifier.fillMaxSize().then(if (peeked) Modifier else Modifier.follows(follow, place)), propagateMinConstraints = true) {
                scope.content(page)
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
