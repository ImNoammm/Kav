package uk.noammm.kav.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.animate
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
internal object MapTop {
    var pages by mutableIntStateOf(0)
    var covered by mutableStateOf(false)
    val clear get() = pages > 0 && !covered
}

// Counted while its tab is in front.
@Composable
private fun OnMapTop() {
    val seen = LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(seen) {
        if (seen) MapTop.pages++
        onDispose { if (seen) MapTop.pages-- }
    }
}

// The status bar's height, which a page beside a map page keeps clear of (behindStatusBar).
@Composable
internal fun statusBarHeight(): Dp = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()

// For what holds a map page among others: its box goes on up behind the status bar, so nothing cuts the map there while
// the pages change. The others are padded by statusBarHeight().
@Composable
internal fun Modifier.behindStatusBar(): Modifier {
    val up = WindowInsets.safeDrawing.getTop(LocalDensity.current)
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
}

// What the sheet has room for: the page's size, what its buttons take at the top and the tab bar at the bottom, the
// least it shows at rest, and the text's scale, by which what's on it is measured. low: what LOW shows, over the tab bar,
// for a page that knows it before anything is laid out; 0 where it's measured (peek).
internal data class SheetRoom(
    val width: Float, val page: Float, val top: Float, val bottom: Float, val least: Float, val near: Float, val scale: Float,
    val low: Float = 0f,
)

// peek: the height of what LOW shows; lead: of what REST does. Half the page, more where the facts need it, and never
// so much that little of the map is left. A LOW near REST isn't a place of its own.
internal fun sheetStops(room: SheetRoom, peek: Float, lead: Float): SheetStops {
    val full = (room.page - room.top).coerceAtLeast(0f)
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
    return if (goal == SheetAt.LOW && stops.low == stops.rest) SheetAt.REST else goal
}

@Stable
internal class MapSheet(private val scope: CoroutineScope, start: SheetAt) {
    // Where it rests, or is on its way to.
    var at by mutableStateOf(start)
        private set
    val scroll = ScrollState(0)
    // How much of it shows while it moves; null at rest.
    private var moving by mutableStateOf<Float?>(null)
    private var room by mutableStateOf(SheetRoom(0f, 0f, 0f, 0f, 0f, 0f, 0f))
    // As first measured: what opens in them later (a live time, a tag) doesn't move the sheet or the map.
    private var peek by mutableIntStateOf(0)
    private var lead by mutableIntStateOf(0)
    private var held = false
    private var going: Job? = null
    // The place the map is framed over: the last it had but FULL, which covers it.
    private var framed by mutableStateOf(start)

    private val stops get() = sheetStops(room, if (room.low > 0f) room.low else peek.toFloat(), lead.toFloat())
    val height: Float get() = moving ?: stops.of(at)
    val under: Float get() = stops.of(framed)
    val lowest: Float get() = stops.low
    // Derived, or the page would be composed again at each frame of a pull down from FULL.
    val covers by derivedStateOf { at == SheetAt.FULL && moving == null }
    // Below the map's own button, which sits under the page's.
    val clear: Boolean get() = room.page - height >= room.top + room.near * 1.5f

    fun fit(to: SheetRoom) {
        if (to == room) return
        if (to.width != room.width || to.scale != room.scale) { peek = 0; lead = 0 }
        room = to
    }

    // On what LOW shows, and on all that REST does.
    fun Modifier.peek(): Modifier = sized { if (peek == 0) peek = it }
    fun Modifier.lead(): Modifier = sized { if (lead == 0) lead = it }

    private fun Modifier.sized(told: (Int) -> Unit): Modifier = layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        told(GRABBER.roundToPx() + p.height)
        layout(p.width, p.height) { p.place(0, 0) }
    }

    fun to(place: SheetAt) = glide(place, 0f)

    // Back from FULL: to where it rested, its top in view again.
    fun lower() {
        glide(framed, 0f)
        scope.launch { scroll.animateScrollTo(0, spring(dampingRatio = 1f, stiffness = 500f)) }
    }

    // A finger's move, down positive: how much of it the sheet took.
    fun drag(by: Float): Float {
        val s = stops
        val from = moving ?: s.of(at)
        val to = (from - by).coerceIn(s.low, s.full)
        if (to == from) return 0f
        going?.cancel()
        held = true
        moving = to
        return from - to
    }

    // The finger lifted, at a speed (px a second, down positive): true when the sheet goes on with it, false when it's
    // the content's.
    fun letGo(speed: Float): Boolean {
        if (!held) return false
        held = false
        val from = moving ?: return false
        if (from >= stops.full) { at = SheetAt.FULL; moving = null; return false }
        glide(sheetGoal(stops, from, -speed, room.near * 6), -speed)
        return true
    }

    private fun glide(place: SheetAt, speed: Float) {
        going?.cancel()
        held = false
        val from = height
        moving = from
        at = place
        if (place != SheetAt.FULL) framed = place
        going = scope.launch {
            animate(from, stops.of(place), speed, spring(dampingRatio = 1f, stiffness = 500f)) { v, _ -> moving = v.coerceAtMost(stops.full) }
            moving = null
        }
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

// Kept by the page, so it is as it was left when the page comes back from what it opened (Live location).
@Composable
internal fun rememberMapSheet(key: Any?, start: SheetAt = SheetAt.REST): MapSheet {
    val scope = rememberCoroutineScope()
    return remember(key) { MapSheet(scope, start) }
}

internal val GRABBER = 24.dp

// The page. map: drawn over the whole of it, given the room its buttons and the sheet take; null for one with nothing on
// a map, which is a plain page. header: its buttons (MapPageHeader). least: the least the sheet shows at rest, over the
// tab bar; low: what it shows at its lowest, where that isn't measured (peek). content: what's on the sheet, told how
// high it is when it's full. On a phone on its side the sheet is a panel beside the map, as navigation's cards are.
@Composable
internal fun MapPage(
    sheet: MapSheet,
    map: (@Composable (Modifier, PaddingValues) -> Unit)?,
    header: @Composable () -> Unit,
    least: Dp = 0.dp,
    low: Dp = 0.dp,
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
    BoxWithConstraints(Modifier.fillMaxSize().background(K.bg)) {
        val top = up + with(density) { headerHeight.toDp() }
        val beside = maxHeight - bottom < 480.dp && maxWidth > maxHeight
        val panel = (maxWidth * .46f).coerceIn(240.dp, 340.dp).coerceAtMost(maxWidth * .60f)
        val scale = density.density * density.fontScale
        with(density) { sheet.fit(SheetRoom(maxWidth.toPx(), maxHeight.toPx(), top.toPx(), bottom.toPx(), least.toPx(), 48.dp.toPx(), scale, low.toPx())) }
        CompositionLocalProvider(LocalLiquidBackdrop provides liquid, LocalMapGlass provides area,
            LocalMapCovered provides (LocalMapCovered.current || !beside && sheet.covers)) {
            map(
                Modifier.fillMaxSize().glassBackdrop(liquid),
                if (beside) PaddingValues(top = top, end = panel, bottom = bottom)
                else PaddingValues(top = top, bottom = with(density) { sheet.under.toDp() }),
            )
        }
        // The clock and the battery read over the map's streets and names.
        Spacer(Modifier.fillMaxWidth().height(up + K.gap3).background(Brush.verticalGradient(listOf(K.bg.copy(alpha = .75f), K.bg.copy(alpha = 0f)))))
        BackHandler(enabled = !beside && sheet.at == SheetAt.FULL) { sheet.lower() }
        val shape = if (beside) RoundedCornerShape(topStart = K.rSheet, bottomStart = K.rSheet) else RoundedCornerShape(topStart = K.rSheet, topEnd = K.rSheet)
        val room = if (beside) maxHeight - up else maxHeight - top
        CompositionLocalProvider(LocalLiquidBackdrop provides null, LocalMapGlass provides null) {
            Column(
                Modifier.align(Alignment.TopEnd)
                    .then(if (beside) Modifier.width(panel).fillMaxHeight()
                        else Modifier.offset { IntOffset(0, (constraints.maxHeight - sheet.height).roundToInt()) }.fillMaxWidth().height(room))
                    // The tab bar's glass has the sheet behind it, not the map.
                    .coversMap()
                    .clip(shape).background(K.bg).cardOutline(shape)
                    // Its touches never go through to the map.
                    .pointerInput(Unit) {}
                    .then(if (beside) Modifier.padding(top = up) else Modifier.nestedScroll(sheet.scrolling)),
            ) {
                if (beside) Spacer(Modifier.height(GRABBER)) else Grabber(sheet)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(sheet.scroll)) { content(room - GRABBER) }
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
            ) { if (open) sheet.lower() else sheet.to(SheetAt.FULL) }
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
