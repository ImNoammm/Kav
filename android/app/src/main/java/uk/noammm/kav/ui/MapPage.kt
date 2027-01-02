package uk.noammm.kav.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// A page about something on the map (a trip, a line, a stop, Live): the map fills the screen, on up behind the status bar, its buttons
// float over it, and the facts are on a sheet over its lower part, pulled up over the map and back down.

// Whether such a page is on the screen, for the parts of the window it goes on up behind: the strip behind the status
// bar is clear and its icons go by the map. covered: something Kav's own lies over the page (Settings, a report).
// scrolled: Home's map has scrolled away from up there.
internal object MapTop {
    var pages by mutableIntStateOf(0)
    var covered by mutableStateOf(false)
    var scrolled by mutableStateOf(false)
    val clear get() = pages > 0 && !covered && !(scrolled && pages == 1)
}

// How much of its bottom a page's sheet takes from its map at this frame (MapSheet.over): the map goes along with it. null: no
// sheet under it.
internal val LocalMapSheet = androidx.compose.runtime.staticCompositionLocalOf<SheetOver?> { null }
// later: the same at any frame to come (frame times, ns) of the glide going on, asked on any thread; null when none is.
// shows: what shows of it, which a short list on it makes less (MapSheet.map).
internal class SheetOver(private val now: () -> Float, val shows: () -> Float = now, val later: () -> ((Long) -> Float)?) { operator fun invoke() = now() }

// A sheet's glide: a spring that stops without swinging (glide). off, speed: how far from its place and how fast (px, px/s) s seconds before.
private const val STIFF = 500f
internal fun glideAt(off: Float, speed: Float, s: Float): Float {
    val w = kotlin.math.sqrt(STIFF)
    return (off + (speed + w * off) * s) * kotlin.math.exp(-w * s)
}

// Counted while its tab is in front.
@Composable
internal fun OnMapTop() {
    val seen = LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(seen) {
        if (seen) MapTop.pages++
        onDispose { if (seen) MapTop.pages-- }
    }
}

// The clock and the battery read over the map's streets and names.
@Composable
internal fun MapShade() = Spacer(Modifier.fillMaxWidth().height(statusBarHeight() + K.gap3)
    .background(Brush.verticalGradient(listOf(K.bg.copy(alpha = .75f), K.bg.copy(alpha = 0f)))))

// Over a map that goes on up behind the status bar (its modifier has behindStatusBar) from a page that begins under it.
@Composable
internal fun MapBehindStatusBar() {
    OnMapTop()
    Box(Modifier.behindStatusBar().fillMaxSize()) { MapShade() }
}

// The status bar's height, which a page beside a map page keeps clear of (behindStatusBar).
@Composable
internal fun statusBarHeight(): Dp = screenEdges.asPaddingValues().calculateTopPadding()

// For what holds a map page among others: its box goes on up behind the status bar, so nothing cuts the map there while
// the pages change. The others are padded by statusBarHeight().
@Composable
internal fun Modifier.behindStatusBar(): Modifier {
    val up = screenEdges.getTop(LocalDensity.current)
    return layout { measurable, constraints ->
        val page = measurable.measure(constraints.copy(minHeight = constraints.minHeight + up, maxHeight = constraints.maxHeight + up))
        layout(page.width, (page.height - up).coerceAtLeast(0)) { page.place(0, -up) }
    }
}

// Where the sheet rests: LOW shows only what names the page, REST its main facts with the map well in view, FULL the
// whole of it, up to the buttons.
internal enum class SheetAt { LOW, REST, FULL }

// How much of the sheet shows at each, in px from the page's bottom.
internal data class SheetStops(val low: Float, val rest: Float, val full: Float) {
    fun of(at: SheetAt): Float = when (at) { SheetAt.LOW -> low; SheetAt.REST -> rest; SheetAt.FULL -> full }
    // One no lower or higher than REST isn't a place of its own.
    fun place(at: SheetAt): SheetAt = if (of(at) == rest) SheetAt.REST else at
}

// What the sheet has room for: the page's size, what its buttons take at the top and the tab bar at the bottom, the
// least it shows at rest, and the text's scale, by which what's on it is measured. low: what LOW shows, over the tab bar,
// for a page that knows it before anything is laid out; 0 where it's measured (peek).
internal data class SheetRoom(
    val width: Float, val page: Float, val top: Float, val bottom: Float, val least: Float, val near: Float, val scale: Float,
    val low: Float = 0f,
    // It is a panel beside the map, which shows whole.
    val whole: Boolean = false,
)

// peek: the height of what LOW shows; lead: of what REST does. Half the page, more where the facts need it, and never
// so much that little of the map is left. A LOW near REST isn't a place of its own. all: the height of all that's on it, over
// which it never stands, or it ended in an empty strip over the tab bar; 0 where that isn't known.
internal fun sheetStops(room: SheetRoom, peek: Float, lead: Float, all: Float = 0f): SheetStops {
    val full = (room.page - room.top).coerceAtMost(if (all > 0f) all else Float.MAX_VALUE).coerceAtLeast(0f)
    val rest = maxOf(room.page * .5f, maxOf(lead, room.least) + room.bottom).coerceAtMost(room.page * MOST_AT_REST).coerceAtMost(full)
    val low = (peek + room.bottom).coerceAtMost(rest)
    return SheetStops(if (peek <= 0f || rest - low < room.near) rest else low, rest, full)
}

private const val MOST_AT_REST = .62f

// Where a sheet let go goes: on the way it was thrown, one place at a time, else to the nearest. speed: px a second, up.
internal fun sheetGoal(stops: SheetStops, height: Float, speed: Float, fast: Float): SheetAt {
    val goal = when {
        speed > fast -> if (height < stops.rest) SheetAt.REST else SheetAt.FULL
        speed < -fast -> if (height > stops.rest) SheetAt.REST else SheetAt.LOW
        else -> SheetAt.entries.minBy { abs(stops.of(it) - height) }
    }
    return stops.place(goal)
}

@Stable
internal class MapSheet(private val scope: CoroutineScope, start: SheetAt, framed: SheetAt = start, scrolled: Int = 0) {
    // Where it rests, or is on its way to.
    var at by mutableStateOf(start)
        private set
    val scroll = ScrollState(scrolled)
    private var room by mutableStateOf(SheetRoom(0f, 0f, 0f, 0f, 0f, 0f, 0f))
    // As first measured: what opens in them later (a live time, a tag) doesn't move the sheet or the map.
    private var peek by mutableIntStateOf(0)
    private var lead by mutableIntStateOf(0)
    // What all that's on it takes. Only the sheet goes with it: the map stays as it was framed.
    private var all by mutableFloatStateOf(0f)
    // That is known only some time after the page opened: the sheet was there already, and glides.
    var late = false
    private var held = false
    // The place the map is framed over: the last it had but FULL, which covers it.
    private var framed by mutableStateOf(framed)

    // As rememberMapSheet keeps it.
    fun kept() = arrayListOf<Any>(at.name, framed.name, scroll.value)

    // rows: a list has no place left out for being near another (Live's LOW is one height for every list).
    private fun stops(all: Float): SheetStops =
        sheetStops(if (rows) room.copy(near = 0f) else room, if (room.low > 0f) room.low else peek.toFloat(), lead.toFloat(), all)
    private val stops get() = stops(all)
    // It is two heights: what shows of it, and what of the map counts as covered. They are one, but for a list on it (rows), whose
    // rows come and go: only the sheet goes with those, and the map stays as if the list were long, or it would slide under the
    // fingers that zoom it.
    private val top = Edge { stops }
    private val map = Edge { if (rows) stops(0f) else stops }
    private var rows by mutableStateOf(false)
    val height: Float get() = top.now
    val under: Float get() = stops(0f).of(framed)
    val lowest: Float get() = stops(0f).low
    // What can show of it from its top down to the page's bottom, for a card on it that takes all it's given: as at rest when it is
    // lower, and as the finger raises it. A panel beside the map (whole) shows all of itself.
    val shows: Float get() = if (room.whole) room.page else maxOf(height, stops(0f).rest)
    // How much of it lies over the map at each frame, as it's pulled and as it glides: past REST it covers the map, which stays.
    val over: Float get() = map.now.coerceIn(stops.low, stops(0f).rest)
    // What shows of it there.
    val seen: Float get() = height.coerceIn(stops.low, stops(0f).rest)
    fun later(): ((Long) -> Float)? = map.later()?.let { later -> val seen = stops.low..stops(0f).rest; { t -> later(t).coerceIn(seen) } }

    // One of the two: it goes along with the finger, and glides to its place, as far as it still has to go for one that moves meanwhile.
    private inner class Edge(private val stops: () -> SheetStops) {
        // While it moves; null at rest.
        var moving by mutableStateOf<Float?>(null)
        private var going: Job? = null
        // How fast it glides, for a glide that bends to another place.
        private var pace = 0f
        // The glide as its last frame had it: how far from its place, and when that was.
        private var off = 0f
        private var offAt = 0L
        private var slow = 1f
        val goal: Float get() = stops().of(at)
        val now: Float get() = moving ?: goal

        fun drag(to: Float) { going?.cancel(); moving = to }

        fun glide(speed: Float = pace, from: Float = now) {
            going?.cancel()
            moving = from
            offAt = 0L
            going = scope.launch {
                slow = kotlin.coroutines.coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor?.takeIf { it > 0f } ?: 1f
                AnimationState(from - goal, speed).animateTo(0f, spring(dampingRatio = 1f, stiffness = STIFF)) {
                    // Not over the top of what there is to show, but for what it has to come down from.
                    moving = (goal + value).coerceAtMost(maxOf(stops().full, from))
                    pace = velocity
                    off = value
                    offAt = lastFrameTimeNanos
                }
                moving = null
                pace = 0f
            }
        }

        fun later(): ((Long) -> Float)? {
            if (going?.isActive != true || moving == null || offAt == 0L) return null
            val (off, pace, offAt) = Triple(off, pace, offAt)
            val (slow, to) = slow to goal
            return { t -> to + glideAt(off, pace, (t - offAt) / 1e9f / slow) }
        }
    }
    // Derived, or the page would be composed again at each frame of a pull down from FULL.
    val covers by derivedStateOf { at == SheetAt.FULL && top.moving == null && stops.full >= room.page - room.top }
    // Below the map's own button, which sits under the page's.
    val clear: Boolean get() = room.page - height >= room.top + room.near * 1.5f

    fun fit(to: SheetRoom) {
        if (to == room) return
        if (to.width != room.width || to.scale != room.scale) { peek = 0; lead = 0 }
        room = to
    }

    // All that's on it takes this much, from its own top to the page's bottom, in px. What opens there by itself has the sheet
    // open with it; more at once (a list that came) and the sheet glides there. rows: a list's, which come and go whole, so it
    // glides at each of them. 0 where the sheet needn't end at it.
    fun holds(px: Float, rows: Boolean = false) {
        if (px == all && rows == this.rows) return
        val first = all == 0f && !late
        val least = if (rows || this.rows) 1f else room.near * 2
        val was = listOf(top, map).map { Triple(it, it.goal, it.now) }
        all = px
        this.rows = rows
        if (first || held) return
        for ((edge, goal, now) in was) if (abs(edge.goal - goal) > least) {
            if (at != SheetAt.FULL) framed = at
            edge.glide(from = now)
        }
    }

    // On what LOW shows, and on all that REST does.
    fun Modifier.peek(): Modifier = sized { if (peek == 0) peek = it }
    fun Modifier.lead(): Modifier = sized { if (lead == 0) lead = it }

    // On all that's on it, down to the page's bottom. hidden: what a list in it has beyond what it shows.
    fun Modifier.holding(hidden: () -> Int = { 0 }): Modifier = sized { px ->
        val whole = px + hidden()
        Snapshot.withoutReadObservation { holds(whole.toFloat()) }
    }

    fun Modifier.sized(told: (Int) -> Unit): Modifier = layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        told(GRABBER.roundToPx() + p.height)
        layout(p.width, p.height) { p.place(0, 0) }
    }

    // How much of it a long list would show where it is now.
    val fills get() = if (room.whole) room.page else stops(0f).of(at)
    // Whether a list on it has any more to show further up.
    val rises get() = !rows || stops.full > height + 1f

    // All the way up only where there is more to show.
    fun to(place: SheetAt) = glide(if (place == SheetAt.FULL && room.page > 0f) stops.place(place) else place, 0f, 0f)

    // Back from FULL: to where it rested, its top in view again.
    fun lower() {
        glide(framed, 0f, 0f)
        scope.launch { scroll.animateScrollTo(0, spring(dampingRatio = 1f, stiffness = 500f)) }
    }

    // A finger's move, down positive: how much of it the sheet took.
    fun drag(by: Float): Float {
        val s = stops
        val from = top.now
        val to = (from - by).coerceIn(s.low, s.full)
        if (to == from) return 0f
        held = true
        map.drag(map.now + (to - from) * wide)
        top.drag(to)
        return from - to
    }

    // How much further the map goes than the finger, so that both are there together: over a short list it has the longer way.
    private val wide get() = stops.let { s -> if (rows && s.rest > s.low) stops(0f).let { (it.rest - it.low) / (s.rest - s.low) } else 1f }

    // The finger lifted, at a speed (px a second, down positive): true when the sheet goes on with it, false when it's
    // the content's.
    fun letGo(speed: Float): Boolean {
        if (!held) return false
        held = false
        val from = top.moving ?: return false
        if (from >= stops.full) { at = stops.place(SheetAt.FULL); top.moving = null; if (rows) map.glide(0f) else map.moving = null; return false }
        glide(sheetGoal(stops, from, -speed, room.near * 6), -speed, -speed * wide)
        return true
    }

    private fun glide(place: SheetAt, speed: Float, speedOfMap: Float) {
        held = false
        val (from, over) = top.now to map.now
        at = place
        if (place != SheetAt.FULL) framed = place
        top.glide(speed, from)
        map.glide(speedOfMap, over)
    }

    // Its content's scrolling: a finger going up raises the sheet before it scrolls what's on it, and one going down
    // lowers it once what's on it is back at its top. A fling of the content never moves it.
    val scrolling = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (source == NestedScrollSource.UserInput && available.y < 0) Offset(0f, drag(available.y)) else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (source == NestedScrollSource.UserInput && available.y > 0) Offset(0f, drag(available.y)) else Offset.Zero

        override suspend fun onPreFling(available: Velocity): Velocity = if (letGo(available.y)) available else Velocity.Zero
    }

    // For a list on it (a line's stops, a stop's departures): what's above the list scrolls away first, then the list, which
    // has the whole sheet once it is all that's left.
    val leadFirst = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0 && scroll.canScrollForward) Offset(0f, -scroll.dispatchRawDelta(-available.y)) else Offset.Zero
    }
}

// What a page keeps when the screens are made anew, as the phone's text size or language changes. Found by its name:
// rememberSaveable finds by the place among the screens, and a trip opened anew is another one there. Only for this run of
// Kav: the pages aren't there in the next, and its timetable can number its lines anew.
@Composable
internal fun <T : Any> rememberKept(key: Any?, name: String, keep: (T) -> Any, make: (Any?) -> T): T {
    val registry = LocalSaveableStateRegistry.current
    val it = remember(key) {
        val (run, kept) = registry?.consumeRestored(name) as? List<*> ?: listOf(null, null)
        make(kept.takeIf { run == RUN })
    }
    DisposableEffect(registry, it) {
        val entry = registry?.registerProvider(name) { arrayListOf(RUN, keep(it)) }
        onDispose { entry?.unregister() }
    }
    return it
}

private val RUN = System.nanoTime().toString()

// Kept by the page, so it is as it was left when the page comes back from what it opened (Live location), or is made anew.
// of: the page.
@Composable
internal fun rememberMapSheet(key: Any?, of: String, start: SheetAt = SheetAt.REST): MapSheet {
    val scope = rememberCoroutineScope()
    return rememberKept(key, "sheet $of", MapSheet::kept) {
        (it as? List<*>)?.let { (at, framed, scrolled) ->
            MapSheet(scope, SheetAt.valueOf(at as String), SheetAt.valueOf(framed as String), scrolled as Int)
        } ?: MapSheet(scope, start)
    }
}

internal val GRABBER = 24.dp

// The page. map: drawn over the whole of it, given the room its buttons and the sheet take; null for one with nothing on
// a map, which is a plain page. header: its buttons (MapPageHeader). least: the least the sheet shows at rest, over the
// tab bar; low: what it shows at its lowest, where that isn't measured (peek). known: what's on it is all there, which the sheet
// then stands no taller than; false for a page that says so itself (MapSheet.holding). content: what's on the sheet, told how
// high it is when it's full. On a phone on its side the sheet is a panel beside the map, as navigation's cards are.
@Composable
internal fun MapPage(
    sheet: MapSheet,
    map: (@Composable (Modifier, PaddingValues) -> Unit)?,
    header: @Composable () -> Unit,
    least: Dp = 0.dp,
    low: Dp = 0.dp,
    known: Boolean = true,
    content: @Composable ColumnScope.(room: Dp) -> Unit,
) {
    val up = statusBarHeight()
    val bottom = LocalBottomBarInset.current
    if (map == null) {
        Column(Modifier.fillMaxSize().padding(top = up)) {
            header()
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val room = maxHeight
                Column(Modifier.fillMaxSize().verticalScroll(sheet.scroll)) { content(room) }
            }
        }
        return
    }
    OnMapTop()
    val density = LocalDensity.current
    val liquid = rememberLiquidBackdrop(mapOnly = true)
    val area = remember(sheet) { MapGlassArea { sheet.clear } }
    var headerHeight by remember { mutableIntStateOf(with(density) { 72.dp.roundToPx() }) }
    PageBox(Modifier.fillMaxSize().background(K.bg)) { maxWidth, maxHeight ->
        val top = up + with(density) { headerHeight.toDp() }
        val beside = maxHeight - bottom < 480.dp && maxWidth > maxHeight
        val panel = (maxWidth * .46f).coerceIn(240.dp, 340.dp).coerceAtMost(maxWidth * .60f)
        val scale = density.density * density.fontScale
        with(density) { sheet.fit(SheetRoom(maxWidth.toPx(), (if (beside) maxHeight - up else maxHeight).toPx(), top.toPx(), bottom.toPx(), least.toPx(), 48.dp.toPx(), scale, low.roundToPx().toFloat(), beside)) }
        if (!known) SideEffect { sheet.late = true }
        val over = remember(sheet) { SheetOver({ sheet.over }, { sheet.seen }, sheet::later) }
        CompositionLocalProvider(LocalLiquidBackdrop provides liquid, LocalMapGlass provides area, LocalMapSheet provides over.takeIf { !beside },
            LocalMapCovered provides (LocalMapCovered.current || !beside && sheet.covers)) {
            map(
                Modifier.fillMaxSize().glassBackdrop(liquid),
                if (beside) PaddingValues(top = top, end = panel, bottom = bottom)
                else PaddingValues(top = top, bottom = with(density) { sheet.under.toDp() }),
            )
        }
        MapShade()
        BackHandler(enabled = !beside && sheet.at == SheetAt.FULL) { sheet.lower() }
        val shape = if (beside) RoundedCornerShape(topStart = K.rSheet, bottomStart = K.rSheet) else RoundedCornerShape(topStart = K.rSheet, topEnd = K.rSheet)
        val room = if (beside) maxHeight - up else maxHeight - top
        val tall = with(density) { maxHeight.toPx() }
        CompositionLocalProvider(LocalLiquidBackdrop provides null, LocalMapGlass provides null) {
            Column(
                Modifier.align(Alignment.TopEnd)
                    .then(if (beside) Modifier.width(panel).fillMaxHeight()
                        else Modifier.offset { IntOffset(0, (tall - sheet.height).roundToInt()) }.fillMaxWidth().height(room))
                    // The tab bar's glass has the sheet behind it, not the map.
                    .coversMap()
                    .clip(shape).background(K.bg).edgeOutline(shape, beside)
                    // Its touches never go through to the map.
                    .pointerInput(Unit) {}
                    .then(if (beside) Modifier.padding(top = up) else Modifier.nestedScroll(sheet.scrolling)),
            ) {
                if (beside) Spacer(Modifier.height(GRABBER)) else Grabber(sheet)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(sheet.scroll).then(if (known) with(sheet) { Modifier.wrapContentHeight(Alignment.Top).holding() } else Modifier)) {
                    content(room - GRABBER)
                }
            }
        }
        CompositionLocalProvider(LocalLiquidBackdrop provides liquid, LocalMapGlass provides area) {
            Box(Modifier.align(Alignment.TopStart).padding(top = up)
                .then(if (beside) Modifier.width(maxWidth - panel) else Modifier.fillMaxWidth())
                .onSizeChanged { if (it.height > 0) headerHeight = it.height }) { header() }
        }
    }
}

// Pulled, the sheet goes with the finger; tapped, it goes all the way up, or back to where it rested.
@Composable
private fun Grabber(sheet: MapSheet) {
    val open = sheet.at == SheetAt.FULL
    val does = if (open) T("Show less", "הצגת פחות") else T("Show more", "הצגת עוד")
    Box(
        Modifier.fillMaxWidth().height(GRABBER)
            .draggable(rememberDraggableState { sheet.drag(it) }, Orientation.Vertical, onDragStopped = { sheet.letGo(it) })
            .clickable(
                remember { MutableInteractionSource() }, indication = null, onClickLabel = does, role = Role.Button,
            ) { if (open) sheet.lower() else if (sheet.rises) sheet.to(SheetAt.FULL) }
            .semantics { contentDescription = does },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(36.dp, 4.dp).clip(K.capsule).background(K.textTertiary.copy(alpha = .5f))) }
}

// The buttons over the page's map: Back at the start, the page's own at the end. title: only on a page with no map, where
// there is room for it; over a map the sheet names the page.
// Back goes the way the phone's Back does, a step at a time: a raised sheet first.
@Composable
internal fun MapPageHeader(title: String?, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val backs = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    Row(
        Modifier.fillMaxWidth().then(if (title != null) Modifier.topBar() else Modifier)
            .padding(horizontal = K.gap4, vertical = K.gap3).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        BackButton { if (backs != null) backs.onBackPressed() else onBack() }
        if (title == null) Spacer(Modifier.weight(1f))
        else Text(title, style = K.type.title, color = topBarInk, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}
