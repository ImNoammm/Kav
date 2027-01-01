package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uk.noammm.kav.KavModel
import uk.noammm.kav.toFollow
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.TrainsToday
import uk.noammm.kav.data.OnBoard
import uk.noammm.kav.data.RideAlerts
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.Schedules
import uk.noammm.kav.data.StopNames
import uk.noammm.kav.data.representativeTrip
import uk.noammm.kav.data.DAY_STARTS
import uk.noammm.kav.data.departureOf
import uk.noammm.kav.data.lineTimesAt
import uk.noammm.kav.data.nearestStops
import uk.noammm.kav.data.searchRoutes
import uk.noammm.kav.data.trainLine
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.OutlinedFlag
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.graphics.graphicsLayer

private val FILTERS = listOf(
    "All" to intArrayOf(),
    "Bus" to intArrayOf(3, 11, 715, 8),
    "Light rail" to intArrayOf(0, 1, 12),
    "Israel Railways" to intArrayOf(2),
    "Carmelit / Rakavlit" to intArrayOf(7, 5, 6),
    "Shuttle" to intArrayOf(711),
)

private fun filterLabel(label: String): String = when (label) {
    "Bus" -> T("Bus", "אוטובוס")
    "Light rail" -> T("Light rail", "רכבת קלה")
    "Israel Railways" -> T("Train", "רכבת")
    "Carmelit / Rakavlit" -> T("Carmelit & Rakavlit", "כרמלית ורכבלית")
    "Shuttle" -> T("Shuttle", "שאטל")
    else -> T("All", "הכול")
}

@Composable
fun LinesScreen(model: KavModel) {
    WithTimetable(model, { LinesHeader() }) { net -> LinesBody(model, net) }
}

@Composable
private fun LinesHeader() = KavPart("lines.header", Unit, { org.json.JSONObject() }) { ScreenHeader(T("Lines", "קווים")) }

@Composable
private fun LinesBody(model: KavModel, net: Net) {
    val follow = rememberBackFollow()
    PageBack(follow, model.lineRoute >= 0 || model.returnsTo(uk.noammm.kav.Tab.Lines), { model.under(uk.noammm.kav.Tab.Lines) }) { model.backFromLine() }
    TabPage(model, uk.noammm.kav.Tab.Lines, model.lineRoute >= 0)
    val list = remember(net) { lineListFor(net) }
    FollowedContent(
        targetState = model.lineRoute, follow,
        modifier = Modifier.behindStatusBar().fillMaxSize(),
        transitionSpec = { if (targetState >= 0) forward() else backward() },
        label = "line", stays = Staying({ it < 0 }),
    ) { route ->
        if (route >= 0) PageRoom { TimetableLineDetail(model, net, route) { model.backFromLine() } }
        else Box(Modifier.padding(top = statusBarHeight())) { LineList(model, net, list) }
    }
}

// Kept across tab switches, and filled as soon as the timetable loads, so Recent is there the moment Lines opens.
private var kept: Pair<Net, LineListState>? = null

private fun lineListFor(net: Net): LineListState =
    kept?.takeIf { it.first === net }?.second ?: LineListState().also { kept = net to it }

// here: null while it isn't known yet; what's near the rider is then still to come.
suspend fun warmLines(ctx: android.content.Context, net: Net, here: Pair<Double, Double>?) {
    val list = lineListFor(net)
    if (list.leadReady) return
    prepareLines(net, list)
    val lead = withContext(Dispatchers.Default) { leadSections(ctx, net, here, list.endpoints) }
    if (!list.leadReady) { list.lead = lead; list.leadReady = here != null }
}

// What the lines over the full list are there for. Its name is read as it's shown, so it's in Kav's language at once after
// that changes.
private enum class Lead {
    SAVED, RECENT, NEARBY, NEAREST;

    val label: String get() = when (this) {
        SAVED -> T("Saved", "שמורים")
        RECENT -> T("Recent", "אחרונים")
        NEARBY -> T("Nearby", "בקרבת מקום")
        NEAREST -> T("Nearest to you", "הקרובים אליכם")
    }
}

private val preparing = kotlinx.coroutines.sync.Mutex()

// What the list takes from the whole timetable, worked out once for the warm-up and the tab alike: the second to ask
// waits for the first.
private suspend fun prepareLines(net: Net, list: LineListState) = preparing.withLock {
    if (list.endpoints.isNotEmpty()) return@withLock
    val (ends, sections) = withContext(Dispatchers.Default) {
        val ends = lineEndpoints(net)
        stopSetsFor(net)
        val sections = async { foldLines(net, "", FILTERS[0].second, ends) }
        twinsFor(net, ends)
        ends to sections.await()
    }
    list.sections = sections
    list.endpoints = ends
}

// Whether the list under the rider's own lines and the nearby ones shows: once its rows are known by their ends (ends),
// and those above it are all in (lead), or have been waited for long enough (waited), so nothing pushes it down later;
// what was searched or picked (asked) has nothing to wait for.
internal fun linesReady(ends: Boolean, lead: Boolean, waited: Boolean, asked: Boolean): Boolean = ends && (lead || waited || asked)

// How long the list waits for where the rider is before it shows without what's nearby.
private const val NEARBY_WAIT_MS = 3_000L

// Kept while a line is open, so coming back lands where the list was.
private class LineListState {
    var types by mutableStateOf(FILTERS[0].second)
    val scroll = LazyListState()
    var scrolled by mutableStateOf(false)
    var sections by mutableStateOf(emptyList<Pair<String, List<LineRow>>>())
    var endpoints by mutableStateOf(emptyMap<Int, Pair<Int, Int>>())
    var lead by mutableStateOf(emptyList<Pair<Lead, List<LineRow>>>())
    var leadReady by mutableStateOf(false)
}

@Composable
private fun LineList(model: KavModel, net: Net, list: LineListState) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var q by model::lineQuery
    var types by list::types
    val listState = list.scroll
    TopOnTap(model, uk.noammm.kav.Tab.Lines) { listState.animateScrollToItem(0) }
    var sections by list::sections
    var endpoints by list::endpoints
    LaunchedEffect(net) {
        prepareLines(net, list)
    }
    LaunchedEffect(net, q, types, endpoints) {
        if (endpoints.isEmpty()) return@LaunchedEffect
        sections = withContext(Dispatchers.Default) { foldLines(net, q, types, endpoints) }
    }
    val twins = remember(net, endpoints) { twinsFor(net, endpoints) }
    var lead by list::lead
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.untilShown()
        if (model.here == null && uk.noammm.kav.hasLocationPermission(ctx)) {
            uk.noammm.kav.requestLocationOnce(ctx) { model.locate(it.first, it.second) }
        }
    }
    val here = heldWhileHidden { model.here }
    LaunchedEffect(net, endpoints, here, q, types, model.savedLines) {
        if (endpoints.isEmpty()) return@LaunchedEffect
        lead = if (q.isNotBlank()) {
            if (here == null) emptyList()
            else withContext(Dispatchers.Default) {
                val rows = foldRoutes(net, nearestMatches(net, q, types, here), endpoints, namesakeEnds(net, endpoints)).take(NEAREST_SHOWN)
                if (rows.isEmpty()) emptyList() else listOf(Lead.NEAREST to rows)
            }
        } else if (types.isNotEmpty()) emptyList()
        else withContext(Dispatchers.Default) { leadSections(ctx, net, here, endpoints) }
        if (here != null || !uk.noammm.kav.hasLocationPermission(ctx)) list.leadReady = true
    }
    FreshAlerts()
    val soon = rememberSoonNear(net, if (q.isBlank()) lead.filter { it.first == Lead.SAVED || it.first == Lead.NEARBY }.flatMap { it.second } else emptyList(), here)
    var waited by remember(net) { mutableStateOf(false) }
    LaunchedEffect(net) { delay(NEARBY_WAIT_MS); waited = true }
    // The full list waits for Recent and Nearby, so it doesn't flash up first and then get pushed down.
    val listReady = linesReady(endpoints.isNotEmpty(), list.leadReady, waited, q.isNotBlank() || types.isNotEmpty())

    Column(Modifier.fillMaxSize()) {
        LinesHeader()
        var scrolled by list::scrolled
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress }.collect { if (it) scrolled = true }
        }
        LaunchedEffect(lead) { if (lead.isNotEmpty() && !scrolled) listState.scrollToItem(0) }
        Box(Modifier.fillMaxSize()) {
        val riding = rememberRideNow(model, net)
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(
            start = K.gap4, end = K.gap4, bottom = LocalBottomBarInset.current + K.gap4,
        )) {
            item(key = "search") { LineSearch(q, { q = it }, types) { types = it } }
            // Under the search, where the list's sections start: above it, a row that comes once the list is up would be
            // over the top of the screen, the list keeping the search where it was.
            if (riding != null) item(key = "riding") {
                Box(listMotion()) {
                    RideNowSection {
                        val row = remember(riding, endpoints) { rideRow(net, riding.route, endpoints) }
                        KavPart("lines.row", row.route, { lineRowArgs(net, row) }) {
                            LineRowCard(model, net, row, true, true, twins) { openRideNow(model, net, riding) }
                        }
                    }
                }
            }
            lead.forEach { (part, rows) ->
                item(key = "lead-$part") { Box(listMotion()) { SectionLabel(part.label) } }
                itemsIndexed(rows, key = { _, it -> "lead-$part-${it.route}" }) { i, row -> Box(listMotion()) { KavPart("lines.row", row.route, { lineRowArgs(net, row) }) { LineRowCard(model, net, row, i == 0, i == rows.lastIndex, twins, if (part == Lead.SAVED || part == Lead.NEARBY) soon[row.route] else null, timed = part == Lead.NEARBY) } } }
            }
            if (!listReady) item(key = "waiting") {
                Box(Modifier.animateItem().fillMaxWidth().fillParentMaxHeight(if (lead.isEmpty()) .6f else .3f), contentAlignment = Alignment.Center) {
                    LoadingPulse(T("Opening the timetable", "פותחים את לוח הזמנים"))
                }
            }
            else if (sections.isEmpty() && lead.isEmpty()) item(key = "nothing") { NoteCard(T("Nothing found.", "לא נמצאו תוצאות."), listMotion()) }
            else sections.forEach { (operator, rows) ->
                if (operator.isNotBlank()) item(key = "op-$operator") {
                    Box(listMotion()) { SectionLabel(operatorLabel(operator)) }
                }
                itemsIndexed(rows, key = { _, it -> it.route }) { i, row -> Box(listMotion()) { KavPart("lines.row", row.route, { lineRowArgs(net, row) }) { LineRowCard(model, net, row, i == 0, i == rows.lastIndex, twins) } } }
            }
        }
        ScrollEdge(listState.canScrollBackward)
        }
    }
}

// The search card and the mode chips over a list of lines.
@Composable
private fun LineSearch(q: String, onQ: (String) -> Unit, types: IntArray, onTypes: (IntArray) -> Unit) {
    Column {
        // The same field as the Stops tab's search.
        KavPart("lines.search", q, { org.json.JSONObject().put("query", q) }) {
            KavField(q, onQ, T("Line number or name", "מספר או שם קו"), Modifier.fillMaxWidth(), search = true, floating = true)
        }
        Spacer(Modifier.height(K.gap2))
        KavPart("lines.filters", types, { org.json.JSONObject().put("modes", org.json.JSONArray(types.toList())) }) {
            Row(
                Modifier
                    .bleed(K.gap4)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = K.gap4),
                horizontalArrangement = Arrangement.spacedBy(K.gap2),
            ) {
                FILTERS.forEach { (label, t) -> Chip(filterLabel(label), types === t) { onTypes(t) } }
            }
        }
        Spacer(Modifier.height(K.gap3))
    }
}

private fun Modifier.bleed(by: androidx.compose.ui.unit.Dp): Modifier = layout { measurable, constraints ->
    val side = by.roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + 2 * side, maxWidth = constraints.maxWidth + 2 * side),
    )
    layout(constraints.maxWidth, placeable.height) { placeable.place(-side, 0) }
}

@Composable
private fun SectionLabel(label: String) = SectionHeader(label)

@Composable
private fun LineRowCard(
    model: KavModel, net: Net, row: LineRow, first: Boolean, last: Boolean, twins: Map<String, Boolean>,
    // Its next bus near the rider (soonNear), at the row's end, and which way that goes where the row is of both.
    soon: BoardLine? = null,
    // One is sure to come (the lines nearby): its room is there before it, or the ends would wrap anew beside it and push
    // the rows under them down, away from a finger on its way.
    timed: Boolean = false,
    // In place of opening the line at its start: the ride pinned on top opens it where the rider is.
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .groupItem(first, last)
            .clickable(role = Role.Button) {
                if (onClick != null) onClick()
                else if (!lineTaken(model, model.net?.rShort?.getOrNull(row.route), -1)) model.lineRoute = row.route
            }
            .padding(horizontal = K.gap4, vertical = K.gap3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        val plate = @Composable { LineIdentity(net.rType[row.route], net.rShort[row.route], busOperator(net.rType[row.route], -1) { Operators.of(net, row.route) }) }
        val shown = remember { arrayOfNulls<BoardLine>(1) }
        // In large text, or after a plate with a name in it, it goes under the ends, which have too little room beside it. In large
        // text such a plate goes over them too.
        val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
        val named = sababusLabel(net.rShort[row.route]) != null
        val under = large || named
        if (!(large && named)) plate()
        if (soon != null) shown[0] = soon
        val skipped by remember(net, soon) { derivedStateOf { shown[0]?.skips(net, midnightSec()) == true } }
        // Where the next bus goes to one of a both-ways row's ends, the ends say so themselves (A → B).
        val way = remember(net, row, soon?.to) { soon?.let { row.towards(net, it.to) } ?: row }
        Column(Modifier.weight(1f)) {
            if (large && named) Box(Modifier.padding(bottom = K.gap1)) { plate() }
            SeldomChanging(way) { LineSpan(net, it, twins) }
            // Another place on the way, as a bus that ends early.
            Sometimes(soon != null && way.both && row.a != row.b, fadeIn() + expandVertically(), fadeOut() + shrinkVertically()) {
                shown[0]?.let { LiveText(T("to ${it.to}", "אל ${it.to}"), style = K.type.subhead, color = K.textSecondary) }
            }
            Sometimes(soon != null && under, fadeIn() + expandVertically(), fadeOut() + shrinkVertically()) {
                shown[0]?.let { BoardTime(it, it.time, K.type.bodyStrong.tabular, 12.dp, Modifier.padding(top = K.gap1), skipped = skipped) }
            }
        }
        val time = @Composable { SometimesBeside(soon != null && !under) { shown[0]?.let { BoardTime(it, it.time, K.type.bodyStrong.tabular, 12.dp, skipped = skipped) } } }
        if (timed && !under) Box(Modifier.widthIn(min = 72.dp), contentAlignment = Alignment.CenterEnd) { time() } else time()
        RowChevron()
    }
}

// The line the rider is on now, in a trip Kav follows (Start on a trip's page): pinned at the top of Lines while on
// board, so all its stops are a tap away, to see (or tell someone) whether it goes to a certain place. Shown from the
// Ride step until the rider gets off; not while walking to it or waiting for it.
private class RideNow(val route: Int, val ride: Transit.Leg, val res: Transit.Resolved, val boardStop: Int)

@Composable
private fun rememberRideNow(model: KavModel, net: Net): RideNow? {
    val journey = model.activeJourney
    val step = model.journeyStep
    return produceState<RideNow?>(null, net, journey, step) {
        // Set only once worked out, so the row doesn't blink out each time Kav refreshes the trip's live times.
        val j = journey ?: run { value = null; return@produceState }
        value = withContext(Dispatchers.Default) {
            val s = j.steps().getOrNull(step) as? Step.Ride ?: return@withContext null
            // The line the rider chose at the stop, when another than the planned one came first.
            val ride = boardingChoice(s.ride, s.wait, j.chosen[s.legIndex] ?: 0).first
            rideRoute(net, j.resolved, ride)
        }
    }.value
}

// The ride's line in the timetable, as a trip's page opens it (TripDetail's openLine).
private fun rideRoute(net: Net, res: Transit.Resolved, ride: Transit.Leg): RideNow? =
    net.departureOf(ride, res)?.let { RideNow(net.tripRoute[net.tripOf(it)], ride, res, net.stStop[it]) }

// The stop of the ride the rider is at or nearest now, by the phone's location, so the line opens there; the stop
// where they got on when there's no location yet.
private fun rideStopNow(net: Net, now: RideNow, fix: Fix?): Int {
    if (fix == null) return now.boardStop
    val along = (listOf(now.ride.fromStop) + now.ride.stops + listOf(now.ride.toStop)).distinct()
    val nearest = along.mapNotNull { id ->
        val s = now.res.stop(id) ?: return@mapNotNull null
        val p = s.point ?: return@mapNotNull null
        s to metres(fix.lat, fix.lon, p.first, p.second)
    }.minByOrNull { it.second }?.first ?: return now.boardStop
    val code = nearest.ministryCode() ?: return now.boardStop
    return net.code.indexOfFirst { it == code }.takeIf { it >= 0 } ?: now.boardStop
}

// The line ridden, as the list's own rows show it: its ends, folded with its other way as the list folds it.
private fun rideRow(net: Net, route: Int, ends: Map<Int, Pair<Int, Int>>): LineRow =
    foldRoutes(net, listOf(route), ends, namesakeEnds(net, ends)).firstOrNull() ?: LineRow(route, -1, -1, false)

private fun openRideNow(model: KavModel, net: Net, now: RideNow) =
    openTimetableLine(model, now.route, rideStopNow(net, now, model.fix))

// "Your ride", over the line's row.
@Composable
private fun RideNowSection(row: @Composable () -> Unit) {
    Column {
        SectionLabel(T("Your ride", "הנסיעה שלכם"))
        row()
    }
}

// The chevron at the end of a row that opens something.
@Composable
private fun RowChevron() = Icon(
    Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp),
)

internal fun lineEndpoints(net: Net): Map<Int, Pair<Int, Int>> {
    val longest = IntArray(net.nRoutes) { -1 }
    for (t in net.tripRoute.indices) {
        val route = net.tripRoute[t]
        val previous = longest[route]
        if (previous < 0 || net.tripStart[t + 1] - net.tripStart[t] >
            net.tripStart[previous + 1] - net.tripStart[previous]) longest[route] = t
    }
    return buildMap {
        longest.forEachIndexed { route, t ->
            if (t >= 0 && net.tripStart[t + 1] > net.tripStart[t])
                put(route, net.stStop[net.tripStart[t]] to net.stStop[net.tripStart[t + 1] - 1])
        }
    }
}

private data class LineRow(val route: Int, val a: Int, val b: Int, val both: Boolean, val routes: List<Int> = listOf(route))

// A both-ways row as the one way that ends there, or null where neither end is it.
private fun LineRow.towards(net: Net, to: String): LineRow? {
    fun ends(stop: Int) = to.substringBefore('/').trim() == shownEnd(net, stop)
    return if (!both || a == b) null else if (ends(b)) copy(both = false) else if (ends(a)) copy(a = b, b = a, both = false) else null
}

// What a line's row in the Lines tab is told (lines.row): its number, operator, mode and ends, as its row names them.
private fun lineRowArgs(net: Net, row: LineRow): org.json.JSONObject = org.json.JSONObject().put("number", net.rShort[row.route])
    .put("operator", net.agencyOf(row.route)).put("mode", net.rType[row.route]).put("from", shownEnd(net, row.a)).put("to", shownEnd(net, row.b))

private fun terminusName(net: Net, stop: Int): String = net.name[stop].substringBefore('/').trim()

// An end's name as lines group and pair by it (issue #138): the dashes and spaces the ministry writes one way here
// and another there ("ת. רכבת תל אביב - סבידור" beside "ת. רכבת תל אביב- סבידור") set straight, so one line's two
// directions don't split into two one-way rows over a space.
private fun terminusKey(net: Net, stop: Int): String = net.endKey(stop)

// A directed way of a line: its two ends, first then last, as grouping names.
private fun wayKey(net: Net, e: Pair<Int, Int>): Pair<String, String> = terminusKey(net, e.first) to terminusKey(net, e.second)

// Each route's stops this week, worked out once (stopSetsKept), for pairing a line's rows by the ground they cover:
// two rows of one line whose stops mostly overlap are its two directions, however differently their ends are named.
// Sorted, each stop once.
@Volatile private var stopSetsKept: Pair<Net, Array<IntArray?>>? = null
private fun stopSetsFor(net: Net): Array<IntArray?> {
    stopSetsKept?.takeIf { it.first === net }?.let { return it.second }
    val sets = arrayOfNulls<IntArray>(net.nRoutes)
    // Most of a route's trips call at the very stops of the one before: they add nothing.
    val before = IntArray(net.nRoutes) { -1 }
    for (t in net.tripRoute.indices) {
        val r = net.tripRoute[t]
        val from = net.tripStart[t]
        val n = net.tripStart[t + 1] - from
        val p = before[r]
        before[r] = t
        if (p >= 0 && net.sameRun(t, p)) continue
        val had = sets[r] ?: IntArray(0)
        var known = 0
        while (known < n && had.binarySearch(net.stStop[from + known]) >= 0) known++
        if (known < n) sets[r] = union(had, IntArray(n) { net.stStop[from + it] }.apply { sort() })
    }
    stopSetsKept = net to sets
    return sets
}

// Two sorted lists as one, each number once: a itself when b adds nothing to it.
internal fun union(a: IntArray, b: IntArray): IntArray {
    val out = IntArray(a.size + b.size)
    var i = 0; var j = 0; var n = 0
    while (i < a.size || j < b.size) {
        val v = if (j >= b.size || (i < a.size && a[i] <= b[j])) a[i++] else b[j++]
        if (n == 0 || out[n - 1] != v) out[n++] = v
    }
    return if (n == a.size) a else out.copyOf(n)
}

// How many numbers two such lists share.
internal fun inBoth(a: IntArray, b: IntArray): Int {
    var i = 0; var j = 0; var n = 0
    while (i < a.size && j < b.size) when {
        a[i] < b[j] -> i++
        a[i] > b[j] -> j++
        else -> { n++; i++; j++ }
    }
    return n
}

// Two bus rows of a line share this much of their stops when they're its two directions (against the ministry's own
// line ids and directions on the week's timetable: no two lines it keeps apart come this close).
private const val WAY_OVERLAP = 0.3

// Whether two routes are the same line: their operator, kind and number.
private fun sameLine(net: Net, a: Int, b: Int) = net.rShort[a] == net.rShort[b] && net.rType[a] == net.rType[b] &&
    net.rAgency.getOrElse(a) { -1 } == net.rAgency.getOrElse(b) { -1 }

// A line's end as its row shows it, up to any "/": in another language by the whole stop's translation first, as the
// part before "/" seldom has one of its own.
internal fun shownEnd(net: Net, stop: Int): String =
    (StopNames.added?.of(net.name[stop]) ?: net.nameEn.getOrNull(stop)?.takeIf { StopNames.english && it.isNotEmpty() })
        ?.substringBefore('/')?.trim()
        ?: net.shown(terminusName(net, stop))

internal fun lineKey(net: Net, r: Int) =
    "${net.rAgency.getOrElse(r) { -1 }}|${net.rType[r]}|${net.rShort[r]}|${net.rLong[r]}"

private fun namesakeEnds(net: Net, ends: Map<Int, Pair<Int, Int>>): Map<String, Pair<Int, Int>> {
    namesKept?.takeIf { it.first === ends }?.let { return it.second }
    val byName = HashMap<String, Pair<Int, Int>>(ends.size * 2)
    for ((r, e) in ends) byName.putIfAbsent(lineKey(net, r), e)
    if (ends.isNotEmpty()) namesKept = ends to byName
    return byName
}
@Volatile private var namesKept: Pair<Map<Int, Pair<Int, Int>>, Map<String, Pair<Int, Int>>>? = null

// The lines' ends once the list has worked out all that a line's page takes from them, so it has it in its first frame; null
// before that. Found off that frame, the line's buttons and its alert came in as the page did, and pushed the rest down.
private fun LineListState.ready(): Map<Int, Pair<Int, Int>>? = endpoints.takeIf { it.isNotEmpty() && namesKept?.first === it }

// The row of the list a route goes in: its operator, kind and number, and its two ends either way round.
private fun foldKey(net: Net, r: Int, e: Pair<Int, Int>?): String = if (e == null) "lone-$r" else {
    val a = terminusKey(net, e.first); val b = terminusKey(net, e.second)
    val (lo, hi) = if (a <= b) a to b else b to a
    "${net.rAgency.getOrElse(r) { -1 }}|${net.rType[r]}|${net.rShort[r]}|$lo $hi"
}

// Whether a way has the same two ends as one of the line's ways, either way round.
internal fun sameEnds(ways: Collection<Pair<String, String>>, way: Pair<String, String>): Boolean =
    ways.any { (a, b) -> (a == way.first && b == way.second) || (a == way.second && b == way.first) }

// The ways of the line a route is, as its row in the list stands for them (an A ↔ B row is both): one route a way, the
// route itself for its own, each with its button's words. Fewer than two: nothing to switch between.
internal fun weekWays(net: Net, route: Int, ends: Map<Int, Pair<Int, Int>>): List<Pair<Int, String>> {
    val byName = namesakeEnds(net, ends)
    fun endsOf(r: Int) = ends[r] ?: byName[lineKey(net, r)]
    val row = foldRoutes(net, (0 until net.nRoutes).filter { sameLine(net, it, route) }, ends, byName)
        .firstOrNull { route in it.routes } ?: return emptyList()
    // The ministry sometimes codes one line's two directions under numbers that differ by a letter ("30" one way, "30א"
    // the other): same operator and mode, same number bar the letter, and the very same two ends (a shared end alone is not
    // enough: lines of different cities can start at one station).
    val base = net.rShort[route].trimEnd { it in '\u05d0'..'\u05ea' }
    val myWays = row.routes.mapNotNull { r -> endsOf(r)?.let { wayKey(net, it) } }
    // Sababus uses the whole color as its number. Its return bus can start at a different stop.
    val kin = if (net.agencyOf(route) == "סבבוס") (0 until net.nRoutes).filter { sameLine(net, it, route) }
    else if (base.isEmpty() || net.rType[route] != 3) emptyList() else (0 until net.nRoutes).filter { r ->
        net.rShort[r] != net.rShort[route] && net.rType[r] == net.rType[route] && net.rShort[r].trimEnd { it in '\u05d0'..'\u05ea' } == base &&
            net.rAgency.getOrElse(r) { -1 } == net.rAgency.getOrElse(route) { -1 } &&
            endsOf(r)?.let { sameEnds(myWays, wayKey(net, it)) } == true
    }
    val byWay = LinkedHashMap<Pair<String, String>, Pair<Int, Pair<Int, Int>>>()
    for (r in listOf(route) + row.routes + kin) {
        val e = endsOf(r) ?: continue
        byWay.putIfAbsent(wayKey(net, e), r to e)
    }
    if (byWay.size < 2) return emptyList()
    val chips = byWay.values.map { (r, e) -> Triple(r, e, T("To ⁨${shownEnd(net, e.second)}⁩", "אל ⁨${shownEnd(net, e.second)}⁩")) }
    val repeated = chips.groupingBy { it.third }.eachCount().filter { it.value > 1 }.keys
    // Two ways ending at the same place (a variant setting out mid-line) say where they're from, so their buttons differ.
    return chips.map { (r, e, label) ->
        r to if (label in repeated) T(
            "From ⁨${shownEnd(net, e.first)}⁩ to ⁨${shownEnd(net, e.second)}⁩",
            "מ⁨${shownEnd(net, e.first)}⁩ אל ⁨${shownEnd(net, e.second)}⁩",
        ) else label
    }
}

// The routes a line's page shows its way through: its own and its variants', the other routes the timetable keeps for
// the same way of the same line, so a line whose evening or Saturday buses run on another route of the timetable still
// shows them (issue #138). The other direction's routes stay out: the page's buttons switch to them.
private fun wayRoutes(
    net: Net, route: Int, ends: Map<Int, Pair<Int, Int>>, byName: Map<String, Pair<Int, Int>>,
): Set<Int> {
    fun endsOf(r: Int) = ends[r] ?: byName[lineKey(net, r)]
    val way = endsOf(route)?.let { wayKey(net, it) } ?: return setOf(route)
    val row = foldRoutes(net, (0 until net.nRoutes).filter { sameLine(net, it, route) }, ends, byName)
        .firstOrNull { route in it.routes } ?: return setOf(route)
    return row.routes.filterTo(HashSet()) { r -> endsOf(r)?.let { wayKey(net, it) == way } == true }
        .ifEmpty { setOf(route) }
}

private fun foldRoutes(
    net: Net, routes: Iterable<Int>, ends: Map<Int, Pair<Int, Int>>,
    byName: Map<String, Pair<Int, Int>>,
): Collection<LineRow> {
    // The routes by their line, then by their way's unordered ends, in the order they come.
    val lines = LinkedHashMap<String, MutableList<Pair<Int, Pair<Int, Int>?>>>()
    for (r in routes) {
        val e = ends[r] ?: byName[lineKey(net, r)]
        if (e == null && ends.isNotEmpty()) continue
        lines.getOrPut("${net.rAgency.getOrElse(r) { -1 }}|${net.rType[r]}|${net.rShort[r]}") { mutableListOf() }.add(r to e)
    }
    val sets by lazy { stopSetsFor(net) }
    val out = ArrayList<LineRow>()
    for ((_, rs) in lines) {
        val ways = LinkedHashMap<String, MutableList<Pair<Int, Pair<Int, Int>?>>>()
        for ((r, e) in rs) ways.getOrPut(foldKey(net, r, e)) { mutableListOf() }.add(r to e)
        // Join the ways whose stops mostly overlap: a bus line's two directions, whatever its ends are named, and a
        // variant reaching a little past another. Trains share their stops across the network, so only buses join.
        val keys = ways.keys.toList()
        val parent = IntArray(keys.size) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val wayStops = HashMap<Int, IntArray>()
        fun stopsOf(i: Int): IntArray = wayStops.getOrPut(i) {
            var s = IntArray(0)
            for ((r, _) in ways.getValue(keys[i])) sets[r]?.let { s = union(s, it) }
            s
        }
        if (rs.any { net.rType[it.first] == 3 }) for (i in keys.indices) for (j in i + 1 until keys.size) {
            if (find(i) == find(j)) continue
            val a = stopsOf(i); val b = stopsOf(j)
            if (a.isEmpty() || b.isEmpty()) continue
            val shared = inBoth(a, b)
            if (shared.toDouble() / (a.size + b.size - shared) >= WAY_OVERLAP) parent[find(j)] = find(i)
        }
        val merged = LinkedHashMap<Int, MutableList<Pair<Int, Pair<Int, Int>?>>>()
        for (i in keys.indices) merged.getOrPut(find(i)) { mutableListOf() }.addAll(ways.getValue(keys[i]))
        for ((_, members) in merged) {
            val (r0, e0) = members[0]
            val directed = members.mapNotNullTo(HashSet()) { (_, e) -> e?.let { wayKey(net, it) } }
            val both = directed.any { (a, b) -> directed.contains(b to a) }
            out.add(LineRow(r0, e0?.first ?: -1, e0?.second ?: -1, both, members.map { it.first }))
        }
    }
    return out
}

// Rows of one line (its operator, kind and number) that would show the same start or the same end though the stops
// differ, and the ends that tell them apart, by line, end name and town: true for an end of that name in another town
// too, shown with its town; false for another stop of that name in the same town, shown with its whole name. Rows out
// of, or into, the very same stop already differ at their other end and stay as they are, as do loops.
internal fun twinEnds(net: Net, ends: Map<Int, Pair<Int, Int>>): Map<String, Boolean> {
    if (ends.isEmpty()) return emptyMap()
    val out = HashMap<String, Boolean>()
    val rows = foldRoutes(net, 0 until net.nRoutes, ends, namesakeEnds(net, ends))
        .filter { it.a >= 0 && terminusName(net, it.a) != terminusName(net, it.b) }
    for ((line, rs) in rows.groupBy { twinLine(net, it.route) }) {
        if (rs.size < 2) continue
        fun mark(s: Int, town: Boolean) { val k = twinKey(net, line, s); out[k] = town || out[k] == true }
        for (i in rs.indices) for (j in i + 1 until rs.size) for (start in listOf(true, false)) {
            val (r1, r2) = rs[i] to rs[j]
            val s1 = if (start) r1.a else r1.b; val s2 = if (start) r2.a else r2.b
            if (terminusName(net, s1) != terminusName(net, s2)) continue
            if (net.name[s1] == net.name[s2] && net.cityOf[s1] == net.cityOf[s2]) continue
            val town = net.cityOf[s1] != net.cityOf[s2]
            mark(s1, town); mark(s2, town)
        }
    }
    return out
}

internal fun twinLine(net: Net, r: Int) = "${net.rAgency.getOrElse(r) { -1 }}|${net.rType[r]}|${net.rShort[r]}"
internal fun twinKey(net: Net, line: String, s: Int) = "$line|${terminusName(net, s)}|${net.cityOf[s]}"

// Kept with the ends they're from, worked out off the main thread before the list shows them.
@Volatile private var twinsKept: Pair<Map<Int, Pair<Int, Int>>, Map<String, Boolean>>? = null

private fun twinsFor(net: Net, ends: Map<Int, Pair<Int, Int>>): Map<String, Boolean> =
    if (ends.isEmpty()) emptyMap() else twinsKept?.takeIf { it.first === ends }?.second ?: twinEnds(net, ends).also { twinsKept = ends to it }

private fun foldLines(
    net: Net, q: String, types: IntArray, ends: Map<Int, Pair<Int, Int>>,
): List<Pair<String, List<LineRow>>> {
    val rows = foldRoutes(net, net.searchRoutes(q, types).asIterable(), ends, namesakeEnds(net, ends))
    return rows.groupBy { net.agencyOf(it.route) }.mapValues { (_, rs) ->
        rs.sortedWith(compareBy(
            { net.rShort[it.route].toIntOrNull() ?: Int.MAX_VALUE },
            { net.rShort[it.route] },
            { if (it.a >= 0) terminusName(net, it.a) else "" },
        ))
    }.toList()
}

// A search's lines nearest the rider, by their nearest stop: the ones numbered exactly as searched when there are any
// (27, not 270), so the 27 that stops near you is first, not wherever its operator's list puts it.
private fun nearestMatches(net: Net, q: String, types: IntArray, here: Pair<Double, Double>): List<Int> {
    val found = net.searchRoutes(q, types)
    val number = q.trim().lowercase().split(Regex("\\s+")).firstOrNull { t -> t.any(Char::isDigit) }
    val exact = found.filter { net.rShort[it].lowercase() == number }
    val wanted = (exact.ifEmpty { found.toList() }).toHashSet()
    if (wanted.isEmpty()) return emptyList()
    val near = HashMap<Int, Double>()
    // One trip a route is enough to place it: its ways and variants share their stops near the rider.
    for (t in wanted.mapNotNull { net.tripsOf(it).firstOrNull() }.sorted()) {
        var best = Double.MAX_VALUE
        for (i in net.tripStart[t] until net.tripStart[t + 1]) {
            val st = net.stStop[i]
            best = minOf(best, metres(here.first, here.second, net.lat[st], net.lon[st]))
        }
        near[net.tripRoute[t]] = best
    }
    return near.entries.sortedBy { it.value }.map { it.key }
}

private const val NEAREST_SHOWN = 3

// The routes calling at the stops near a rider (near, nearest first), each by the nearest of them one of its trips calls
// at, nearest first. Not by a stop where the trip only lets riders off: the line isn't near for a rider there.
internal fun nearRoutes(net: Net, near: List<Int>): List<Int> {
    if (near.isEmpty()) return emptyList()
    // Each route's nearest stop, and the first of its trips to call at one of them.
    val nearest = IntArray(net.nRoutes) { Int.MAX_VALUE }
    val first = IntArray(net.nRoutes) { Int.MAX_VALUE }
    val rank = IntArray(net.nStops) { -1 }
    near.forEachIndexed { i, s -> rank[s] = i }
    fun calls(t: Int, o: Int) {
        val route = net.tripRoute[t]
        nearest[route] = minOf(nearest[route], o)
        first[route] = minOf(first[route], t)
    }
    // From those stops' own departures, not every trip's every stop: the week has millions. They leave out where a trip ends.
    near.forEachIndexed { i, s -> for (c in net.dStart[s] until net.dStart[s + 1]) calls(net.tripOf(net.dConn[c]), i) }
    for (t in net.tripRoute.indices) {
        val end = net.tripStart[t + 1] - 1
        if (end >= net.tripStart[t] && rank[net.stStop[end]] >= 0 && net.takesOn(end)) calls(t, rank[net.stStop[end]])
    }
    val best = HashMap<Int, Int>()
    for (route in first.indices.filter { first[it] < Int.MAX_VALUE }.sortedBy { first[it] }) best[route] = nearest[route]
    return best.entries.sortedBy { it.value }.map { it.key }
}

// Each row's next departure at the nearest of the stops (nearest first) it leaves from, by its first route. live: what's
// said live at a stop.
private fun soonNear(net: Net, rows: List<LineRow>, stops: List<Int>, t0: Int, live: (Int) -> List<LiveAt>): Map<Int, Pair<Int, BoardRow>> {
    val rowOf = HashMap<Int, Int>()
    for (row in rows) for (r in row.routes) rowOf.putIfAbsent(r, row.route)
    val out = HashMap<Int, Pair<Int, BoardRow>>()
    for (s in stops) {
        val here = HashMap<Int, BoardRow>()
        for (b in boardRows(net, s, t0, live(s), 120)) {
            val route = if (b.own == null) net.tripRoute[net.tripOf(b.c)] else ownRoute(net, s, b.own)
            here.putIfAbsent(rowOf[route] ?: continue, b)
        }
        for ((row, b) in here) out.putIfAbsent(row, s to b)
    }
    return out
}

// The rows' next departures near the rider as a stop's board has them, live, asked again every 30 s while shown; none
// for a line with none left today.
@Composable
private fun rememberSoonNear(net: Net, rows: List<LineRow>, here: Pair<Double, Double>?): Map<Int, BoardLine> {
    var t0 by remember { mutableIntStateOf(nowSec()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { t0 = nowSec(); delay(30_000) } }
    }
    var soon by remember(net) { mutableStateOf(emptyMap<Int, BoardLine>()) }
    LaunchedEffect(net, rows, here, t0, KavLive.origin) {
        if (rows.isEmpty() || here == null) { soon = emptyMap(); return@LaunchedEffect }
        lifecycle.untilShown()
        val stops = withContext(Dispatchers.Default) {
            soonNear(net, rows, net.nearestStops(here.first, here.second, k = 20, radius = 900.0).map { it.first }, t0) { emptyList() }.values.map { it.first }.distinct()
        }
        if (stops.isEmpty()) { soon = emptyMap(); return@LaunchedEffect }
        val board = withTimeoutOrNull(5_000) {
            runCatching { withContext(Dispatchers.IO) { KavLive.stops(stops.map { net.code.getOrElse(it) { 0 } }.filter { it > 0 }.distinct().take(KavLive.STOPS_MAX)) } }.getOrNull()
        }
        soon = withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis() / 1000
            val said = if (board == null) emptyMap() else stops.associateWith { StopsSaid.heard(net, it, board, now).live }
            soonNear(net, rows, stops, t0) { said[it].orEmpty() }
                .mapValues { (_, at) -> boardLine(net, at.first, at.second, TrainsToday(), t0, t0) }.filterValues { !it.tomorrow }
        }
    }
    return soon
}

private fun leadSections(
    ctx: android.content.Context, net: Net, here: Pair<Double, Double>?,
    ends: Map<Int, Pair<Int, Int>>,
): List<Pair<Lead, List<LineRow>>> {
    if (ends.isEmpty()) return emptyList()
    val byName = namesakeEnds(net, ends)
    val out = ArrayList<Pair<Lead, List<LineRow>>>()

    // Lines by their keys, in the keys' order.
    fun keyed(keys: List<String>): List<LineRow> {
        val slot = HashMap<String, Int>()
        keys.forEachIndexed { i, k -> slot.putIfAbsent(k, i) }
        val routes = arrayOfNulls<Int>(keys.size)
        for (r in 0 until net.nRoutes) {
            val i = slot[lineKey(net, r)] ?: continue
            if (routes[i] == null) routes[i] = r
        }
        return foldRoutes(net, routes.filterNotNull(), ends, byName).toList()
    }
    // Saved from a line's page.
    val saved = keyed(uk.noammm.kav.Prefs.savedLines(ctx))
    if (saved.isNotEmpty()) out.add(Lead.SAVED to saved)
    val recent = keyed(uk.noammm.kav.Prefs.recentLines(ctx))
    if (recent.isNotEmpty()) out.add(Lead.RECENT to recent)

    if (here != null) {
        val near = net.nearestStops(here.first, here.second, k = 20, radius = 900.0)
        if (near.isNotEmpty()) {
            // Those with a bus in the next hour first, by the timetable, and the nearest first among them: in the middle of
            // Tel Aviv the list opened with two lines to the north that left hours later.
            val all = foldRoutes(net, nearRoutes(net, near.map { it.first }), ends, byName).toList()
            val t0 = nowSec()
            val due = soonNear(net, all, near.map { it.first }, t0) { emptyList() }.filterValues { it.second.shown < t0 + 3600 }
            val rows = all.sortedBy { it.route !in due }.take(10)
            if (rows.isNotEmpty()) out.add(Lead.NEARBY to rows)
        }
    }
    return out
}

internal fun operatorLabel(name: String): String = when (name) {
    "סבבוס" -> T("Sababus", "סבבוס")
    // The weekend lines: the planner gives them their feed's own name, the city's.
    uk.noammm.kav.data.NAIM_NAME, "עיריית תל אביב-יפו" -> T("Na'im BeSofash", "נעים בסופ״ש")
    "רכבת ישראל" -> T("Israel Railways", "רכבת ישראל")
    // As the light rail's two operators write themselves.
    "כפיר" -> T("Cfir", "כפיר")
    "תבל" -> T("Tevel Metro", "תבל")
    "כרמלית" -> T("Carmelit", "כרמלית")
    "כבל אקספרס" -> T("Rakavlit (Cable Express)", "רכבלית (כבל אקספרס)")
    "דן נתיבים בעמ" -> T("Dan Nativim", "דן נתיבים")
    // In a language Kav has no name of it in, its English one, as the stops around it are.
    else -> Operators.english(name)?.let { en -> T.words.let { if (it == null) T.own(en, name) else it.name(en, name) ?: en } } ?: name
}

// A line row's ends as pieces that wrap only between them: the start, then the arrow with the end, so a name that doesn't
// fit beside the other moves to the next line whole instead of breaking in the middle. Each name is isolated, so its own
// language orders its words; the pieces follow the layout, start first, whatever language the names are in.
internal fun lineSpanPieces(a: String, b: String, both: Boolean): List<String> =
    if (a == b) listOf("\u2068$a\u2069")
    else listOf("\u2068$a\u2069", (if (both) "↔" else T.arrow) + "\u00A0\u2068$b\u2069")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineSpan(net: Net, row: LineRow, twins: Map<String, Boolean>, modifier: Modifier = Modifier) {
    if (row.a < 0) {
        Text(T("Route stops", "תחנות המסלול"), style = K.type.body, color = K.muted, modifier = modifier)
        return
    }
    val line = twinLine(net, row.route)
    // An end that would read the same as another row's of the line: with its town, or as its whole name (twinEnds).
    fun end(s: Int): String = when (twins[twinKey(net, line, s)]) {
        true -> net.cityName(s).takeIf { it.isNotBlank() && it != shownEnd(net, s) }?.let { "${shownEnd(net, s)} · $it" } ?: net.stopName(s)
        false -> net.stopName(s)
        null -> shownEnd(net, s)
    }
    val (a, b) = if (shownEnd(net, row.a) == shownEnd(net, row.b)) shownEnd(net, row.a).let { it to it } else end(row.a) to end(row.b)
    // A row told apart by a longer end has a line more, so the longer end isn't cut off.
    val longer = a != shownEnd(net, row.a) || b != shownEnd(net, row.b)
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(K.gap1)) {
        for (piece in lineSpanPieces(a, b, row.both)) {
            Text(piece, style = K.type.bodyStrong, maxLines = if (longer) 3 else 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// A line as the stop boards show it: its plate, with the mode's mark and the number, at least as wide as a three-digit
// line's so a list lines up, and a longer number as wide as it needs.
@Composable
private fun LineIdentity(rt: Int, number: String, operator: Color? = null) {
    LinePlateBadge(number.ifBlank { null }, modeOf(rt), linePlate(rt, -1) { operator }, Modifier.widthIn(min = listPlateWidth()))
}

// The least a plate in a list of lines is wide, so what's beside them lines up: a three-digit line's.
@Composable
internal fun listPlateWidth(): androidx.compose.ui.unit.Dp {
    val density = LocalDensity.current
    val fonts = androidx.compose.ui.platform.LocalFontFamilyResolver.current
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    return remember(density, fonts, direction) { threeDigitPlate(density, fonts, direction) }
}

// The same for every row, so it's measured once rather than for each row as it scrolls into view.
private var threeDigits: Pair<List<Any>, androidx.compose.ui.unit.Dp>? = null

private fun threeDigitPlate(
    density: androidx.compose.ui.unit.Density, fonts: androidx.compose.ui.text.font.FontFamily.Resolver,
    direction: androidx.compose.ui.unit.LayoutDirection,
): androidx.compose.ui.unit.Dp {
    val style = K.type.bodyStrong.tabular.copy(fontWeight = FontWeight.Medium)
    val key = listOf(density, fonts, direction, style)
    threeDigits?.takeIf { it.first == key }?.let { return it.second }
    val width = with(density) {
        linePlateWidth(androidx.compose.ui.text.TextMeasurer(fonts, density, direction, 1).measure("888", style).size.width.toDp())
    }
    threeDigits = key to width
    return width
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineAtStop(
    model: KavModel, net: Net, routes: Set<Int>, stop: Int, last: Boolean, only: Int = 0, getOff: (() -> Unit)? = null,
    late: Pair<KavLive.Lateness, Set<Int>>? = null, onBoard: () -> Unit,
) {
    // Counted by the clock now, every second, as the stop's board and the trip page are.
    val now = rememberClockSec()
    // The schedule is the day's the rider picks: today's, or any of the six days after it, which the timetable has.
    // Before 01:00 (DAY_STARTS) today's is still the night before's, its clock past 24:00.
    val night = now < DAY_STARTS
    val today = remember(night) { (java.util.Calendar.getInstance(ISRAEL).get(java.util.Calendar.DAY_OF_WEEK) - 1 + if (night) 6 else 0) % 7 }
    val shownNow = if (night) now + 86_400 else now
    var day by remember(routes, stop) { mutableIntStateOf(0) }
    val week = remember(routes, stop, today) {
        if (last) emptyList()
        else (0 until 7).map { d -> routes.flatMap { net.lineTimesAt(stop, it, (today + d) % 7) }.distinct().sorted() }
    }
    val train = routes.any { net.rType[it] == 2 }
    var all by remember(routes, stop) { mutableStateOf(false) }
    // The stop board's own rows of the line, live where they are, so both give a bus the same time. None where the line
    // takes no one on: the stop's row says so, and its card has no times to give.
    val noBoarding = only and Net.NO_BOARDING != 0
    val (live, shownAt) = rememberStopLive(net, if (last || noBoarding) -1 else stop)
    val next = remember(routes, stop, live, shownAt, last) {
        if (last) emptyList()
        else lineNext(net, stop, routes, shownAt, live, java.util.Calendar.getInstance(ISRAEL).get(java.util.Calendar.DAY_OF_WEEK) - 1)
    }
    // Which of them pass the stop by, as its board says.
    val skips by remember(net, next, stop) { derivedStateOf {
        next.map { n -> skipsStop(net, if (n.st >= 0) net.tripRoute[net.tripOf(n.st)] else routes.first(), stop, midnightSec() + n.at) }
    } }
    Column(
        Modifier.fillMaxWidth().padding(start = K.gap3 + 18.dp + K.gap3, end = K.gap3, bottom = K.gap3),
        verticalArrangement = Arrangement.spacedBy(K.gap2),
    ) {
        when {
            last -> LiveText(T("This line ends here.", "הקו מסתיים כאן."), style = K.type.body.tabular)
            next.isEmpty() && noBoarding -> {}
            next.isEmpty() && train -> LiveText(T("No more trains on this line today.", "אין עוד רכבות בקו הזה היום."), style = K.type.body.tabular)
            next.isEmpty() && routes.none { modeOf(net.rType[it]) == Mode.BUS } -> LiveText(T("No more departures today.", "אין עוד יציאות היום."), style = K.type.body.tabular)
            next.isEmpty() -> LiveText(T("No more buses on this line today.", "אין עוד יציאות בקו הזה היום."), style = K.type.body.tabular)
            else -> NextTimes(next, skips, shownAt, now, rememberUsual(late, now))
        }
        NotHere(skips.firstOrNull() == true)
        androidx.compose.animation.AnimatedVisibility(
            all,
            enter = androidx.compose.animation.expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top) +
                androidx.compose.animation.fadeIn(tween(200, delayMillis = 60)),
            exit = androidx.compose.animation.shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top) +
                androidx.compose.animation.fadeOut(tween(120)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(K.gap2)) {
                // The days scroll from one edge of the stop's card to the other, past the panel's own indent.
                val before = K.gap3 + 18.dp + K.gap3
                val after = K.gap3
                Row(
                    Modifier.layout { measurable, constraints ->
                        val s = before.roundToPx(); val e = after.roundToPx()
                        val placed = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + s + e))
                        layout(placed.width - s - e, placed.height) { placed.placeRelative(-s, 0) }
                    }.horizontalScroll(rememberScrollState()).padding(start = before, end = after),
                    horizontalArrangement = Arrangement.spacedBy(K.gap2),
                ) {
                    for (d in 0 until 7) Chip(scheduleDay(d, night), d == day) { day = d }
                }
                // The picked day's times slide in from its chip's side, the height following.
                val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
                AnimatedContent(
                    day,
                    transitionSpec = {
                        val dir = (if (targetState > initialState) 1 else -1) * (if (rtl) -1 else 1)
                        (androidx.compose.animation.slideInHorizontally(spring(dampingRatio = 1f, stiffness = 500f)) { w -> dir * w / 5 } +
                            fadeIn(tween(200, delayMillis = 60))) togetherWith
                            (androidx.compose.animation.slideOutHorizontally(spring(dampingRatio = 1f, stiffness = 500f)) { w -> -dir * w / 5 } +
                                fadeOut(tween(120))) using
                            SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 1f, stiffness = 500f) }
                    },
                    label = "scheduleDay",
                ) { d -> DayTimes(week.getOrElse(d) { emptyList() }, if (d == 0) shownNow else -1) }
            }
        }
        // The next departure, or the one of these that is followed already.
        val follow = System.currentTimeMillis().let { ms ->
            val midnight = ms / 1000 - secOfDay(ms)
            toFollow(net, next.map { it.bus(midnight) }, model.activeJourney, midnight + now) { skipsStop(net, net.tripRoute[net.tripOf(it.st)], stop, it.due) }
        }
        val lastFollow = remember { arrayOf(follow) }
        if (follow != null) lastFollow[0] = follow
        FlowRow(horizontalArrangement = Arrangement.spacedBy(K.gap2), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
            androidx.compose.animation.AnimatedVisibility(
                follow != null,
                enter = fadeIn(tween(200, delayMillis = 60)) + expandHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
                exit = fadeOut(tween(120)) + shrinkHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
            ) { lastFollow[0]?.let { FollowButton(model, net, it) } }
            if (week.any { it.isNotEmpty() }) KavButton(
                if (all) T("Hide schedule", "הסתרת לוח הזמנים") else T("Schedule", "לוח הזמנים"),
                { all = !all }, style = ButtonStyle.Secondary,
            )
            KavButton(T("Stop board", "לוח התחנה"), onBoard, style = ButtonStyle.Secondary)
            getOff?.let { KavButton(T("Get off here", "ירידה כאן"), it, style = ButtonStyle.Secondary) }
        }
    }
}

// A day's times as chips with the whole time (08:17), four to a row (three with AM/PM), starting from the page's own
// side as the day buttons above them do (the right in Hebrew). now: today's clock, so the times gone are dimmed and the
// next one is in the accent; -1 on another day.
@Composable
private fun DayTimes(times: List<Int>, now: Int) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(K.rTile)).background(K.fill).padding(K.gap3),
        verticalArrangement = Arrangement.spacedBy(K.gap2),
    ) {
        if (times.isEmpty()) {
            Text(T("Nothing leaves here that day.", "אין יציאות מכאן ביום הזה."), style = K.type.subhead, color = K.textSecondary)
            return@Column
        }
        val next = if (now >= 0) times.firstOrNull { it >= now } else null
        val perRow = if (Shown.twelveHour) 3 else 4
        for (row in times.chunked(perRow)) Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            for (t in row) Box(
                Modifier.weight(1f).clip(RoundedCornerShape(K.rTile)).background(if (t == next) K.accent else K.fillStrong)
                    .padding(vertical = K.gap2),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    hhmm(t), style = K.type.subhead.tabular.copy(fontWeight = if (t == next) FontWeight.SemiBold else FontWeight.Normal),
                    maxLines = 1,
                    color = when {
                        t == next -> K.onAccent
                        now >= 0 && t < now -> K.textTertiary
                        else -> K.text
                    },
                )
            }
            // A short last row keeps its chips the size of the rest.
            repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

// A day of the schedule, counted from today: today, tomorrow, then the day of the week. night: before 01:00, when
// today is still the day before's.
private fun scheduleDay(d: Int, night: Boolean): String = when (d) {
    0 -> T("Today", "היום")
    1 -> T("Tomorrow", "מחר")
    else -> T.dates("EEE").apply { timeZone = ISRAEL }
        .format(java.util.Date.from(java.time.LocalDate.now(ISRAEL.toZoneId()).plusDays(d.toLong() - if (night) 1 else 0).atTime(12, 0).atZone(ISRAEL.toZoneId()).toInstant()))
}

// A stop's live times (stopLive) and the clock they were asked at, every 30 s while shown, as its board asks for them.
// stop -1 asks nothing.
@Composable
private fun rememberStopLive(net: Net, stop: Int): Pair<List<LiveAt>, Int> {
    var t0 by remember(stop) { mutableIntStateOf(nowSec()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(stop, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                t0 = nowSec()
                delay(30_000)
            }
        }
    }
    var said by remember(stop, KavLive.origin) { mutableStateOf(StopsSaid.of(net, stop)) }
    var shownAt by remember(stop) { mutableIntStateOf(t0) }
    LaunchedEffect(stop, t0, KavLive.origin) {
        movingOn({ shownAt = t0 }) { if (stop >= 0) stopLive(net, stop)?.let { said = StopSaid(it.first, at = upSec()) } }
    }
    return remember(said, shownAt) { said.aged().live } to shownAt
}

// Which of a stop card's next times the usual lateness goes after: once, after the last timetable time (none on the
// board), -1 when there is none. Kav's time for a bus that hasn't set out counts it already.
internal fun usualTagAt(next: List<LineNext>): Int = next.indexOfLast { it.live == null && !it.waits }

// "Next:" and a line's next times at a stop, each with its mark as the stop's board has it: the live mark coloured as
// sure as the time is, else the signal struck through, the time grey.
@Composable
private fun NextTimes(next: List<LineNext>, skips: List<Boolean>, shownAt: Int, clock: Int, usual: Int? = null) {
    // In Hebrew in the header's words: a sign beside a number reads the wrong way round from right to left. Unbroken
    // spaces, so it wraps whole rather than inside its brackets.
    val usualTag = usual?.let { u ->
        val by = T.heMin(kotlin.math.abs(u), "ב").replace("-", "-\u2060").replace(' ', '\u00A0')
        if (u > 0) T(" (usually\u00A0+$u\u00A0min)", " (בדרך\u00A0כלל\u00A0מאחר\u00A0$by)")
        else T(" (usually\u00A0$u\u00A0min)", " (בדרך\u00A0כלל\u00A0מקדים\u00A0$by)")
    }
    val tagAt = if (usualTag == null) -1 else usualTagAt(next)
    LiveText(
        androidx.compose.ui.text.buildAnnotatedString {
            append(T("Next: ", "הבאים: "))
            next.forEachIndexed { i, n ->
                if (i > 0) append(" · ")
                appendInlineContent("mark$i", "·")
                withStyle(androidx.compose.ui.text.SpanStyle(color = n.live?.takeIf { !skips[i] }?.let(::depColour) ?: K.scheduled)) {
                    append(countdown(n.at, shownAt, clock) ?: hhmm(n.at))
                    if (i == tagAt && usualTag != null) append(usualTag)
                }
            }
        },
        inlineContent = next.indices.associate { i ->
            "mark$i" to androidx.compose.foundation.text.InlineTextContent(
                androidx.compose.ui.text.Placeholder(16.sp, 13.sp, androidx.compose.ui.text.PlaceholderVerticalAlign.TextCenter),
            ) {
                val size = with(LocalDensity.current) { 12.sp.toDp() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                    DepMarkGlyph(next[i].live.takeIf { !skips[i] }, size)
                }
            }
        },
        style = K.type.body.tabular,
    )
}

// shape: the line's road from Kav's server; routes: the server's routes that are this line, when it was asked.
// at: when its vehicles were told of (upSec).
internal class LineLive(
    val checked: Boolean,
    val failed: Boolean = false,
    val vehicles: List<Transit.Arrival> = emptyList(),
    val shape: List<Pair<Double, Double>> = emptyList(),
    val routes: Set<Int> = emptySet(),
    val at: Long = 0,
) {
    fun with(shape: List<Pair<Double, Double>> = this.shape, routes: Set<Int> = this.routes) = LineLive(checked, failed, vehicles, shape, routes, at)

    // Live for as long as a stop's times are (StopSaid.aged). Past that only the line's road is left, as before its first answer: with
    // no connection its page went on saying how many were on the road an hour before.
    fun aged(now: Long = upSec()) = if (!checked || failed || now - at <= Transit.STALE_LIVE_S) this else LineLive(checked = false, shape = shape, routes = routes)

    // After a question that got no answer.
    fun missed(now: Long = upSec()) = aged(now).let { if (it.checked) it else LineLive(checked = true, failed = true, shape = it.shape, routes = it.routes) }
}

// Before its first answer: the server's routes that are this line and its road, where Kav has heard of them already.
private fun unasked(net: Net, route: Int): LineLive {
    val routes = KavLive.routesNamed(net.rLong[route].trim(), net.rShort[route].trim())
    return LineLive(checked = false, shape = routes.minOrNull()?.let(KavLive::shapeNow).orEmpty(), routes = routes)
}

// The line's buses, every 20 s while the page is on screen: the week's route, asked by its number and name, and its
// stops. A way of the line shown before opens on what was last found for it, never checking again from nothing.
@Composable
private fun rememberLive(net: Net, route: Int, stops: List<Int>): LineLive {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val about = liveKey(route)
    val live = remember { mutableStateOf(LineLives.get(about)?.aged() ?: unasked(net, route)) }
    val shownFor = remember { arrayOfNulls<Any>(1) }
    LaunchedEffect(about, stops, lifecycle) {
        if (shownFor[0] != about) { live.value = LineLives.get(about)?.aged() ?: unasked(net, route); shownFor[0] = about }
        if (stops.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            live.value = live.value.aged()
            val tracks = HashMap<Int, List<Pair<Double, Double>>>()
            // Its road beside the question for its buses, not after it.
            live.value.routes.minOrNull()?.takeIf { live.value.shape.isEmpty() }?.let { r ->
                launch {
                    val road = withContext(Dispatchers.IO) { runCatching { KavLive.shape(r) }.getOrNull() }.orEmpty()
                    if (live.value.shape.isEmpty()) live.value = live.value.with(shape = road)
                }
            }
            while (true) {
                live.value = try {
                    withContext(Dispatchers.IO) { lineLiveNow(net, route, stops, tracks) { found ->
                        // The answer may come after another way was picked.
                        if (shownFor[0] == about && found != live.value.routes) live.value = live.value.with(routes = found)
                    } }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.value.missed()
                }
                LineLives.put(about, live.value)
                delay(20_000)
            }
        }
    }
    return live.value
}

// What a line's live state is kept by: the week's route it's asked by, and the source.
private fun liveKey(route: Int): List<Any?> = listOf(route, KavLive.source, KavLive.server)

// Each way's live state as last found, for the session.
private object LineLives {
    private val kept = HashMap<List<Any?>, LineLive>()
    fun get(key: List<Any?>): LineLive? = synchronized(kept) { kept[key] }
    fun put(key: List<Any?>, live: LineLive) = synchronized(kept) { kept[key] = live }
}

// The line's buses now, as rememberLive asks every 20 s. tracks: a train line's track by the route of a train of it
// under way, each asked once.
private fun lineLiveNow(
    net: Net, route: Int, stops: List<Int>, tracks: HashMap<Int, List<Pair<Double, Double>>>, found: (Set<Int>) -> Unit,
): LineLive {
    // The timetable gives a train no number to look its line up by, and each train a route of its own.
    val number = net.rShort[route].trim()
    val train = net.rType[route] == 2 && number.isEmpty()
    if (!train) return serverLineLive(number, net.rLong[route].trim(), stops.lastOrNull()?.let { net.name[it] }, stops.map { net.code[it] }, found)
    val on = KavLive.trainsOn(net, net.trainLine(route), stops)
    val track = on.map { -it.lineId }.distinct().firstNotNullOfOrNull { r ->
        tracks.getOrPut(r) { runCatching { KavLive.shape(r) }.getOrDefault(emptyList()) }.takeIf { it.size >= 2 }
    }
    return LineLive(checked = true, vehicles = on, shape = track.orEmpty(), at = upSec())
}

// The line's buses from Kav's server: the routes with its number that are this one, by the ministry's name for it, or
// for a timetable a little older than the ministry's, by where they end. With the name, the road the route takes too,
// whether or not a bus is on it now: the line is drawn on its streets, not stop to stop.
private fun serverLineLive(number: String, name: String, last: String?, codes: List<Int>, found: (Set<Int>) -> Unit): LineLive {
    val area = KavLive.line(number, codes)
    val exact = area.lines.filterValues { name.isNotBlank() && it.name == name }.keys
    val routes = exact.ifEmpty { area.lines.filterValues { last != null && it.to == last }.keys }
    // Told before the road is asked for: what else the page asks by them goes beside it.
    found(routes)
    val shape = exact.minOrNull()?.let { runCatching { KavLive.shape(it) }.getOrNull() }.orEmpty()
    return LineLive(checked = true, vehicles = area.buses.filter { it.route in routes }.map { KavLive.busArrival(it) }, shape = shape, routes = routes, at = upSec())
}

@Composable
private fun LineRouteMap(
    calls: List<Pair<Double, Double>>, shape: List<Pair<Double, Double>>, rt: Int,
    vehicles: List<Transit.Arrival>, routeName: String, modifier: Modifier,
    // The buses' newer positions (LiveOnRail).
    spots: Map<String, KavLive.Spot>,
    // The room the page's buttons and sheet take over the map, and its road drawing itself as the page opens.
    contentPadding: PaddingValues, draw: RouteDraw, selected: Int = -1, onSelect: ((Int) -> Unit)? = null,
    operator: Color? = null, frame: Any? = null,
    // Where the rider is and which way the phone faces, drawn as the trip map draws them; a bus tapped (null: none).
    me: Pair<Double, Double>? = null, heading: Float? = null, onBus: ((Transit.Arrival?) -> Unit)? = null,
) {
    val tint = plateFor(rt)?.fill ?: operator?.takeIf(::hued)?.let { onScreen(it, MapInk.light) } ?: MapInk.route
    val path = shape.ifEmpty { calls }
    // A new road for the line (another way's, or a road in place of stop to stop) glides over from the one drawn, rather
    // than taking its place at once.
    var drawn by remember { mutableStateOf(path) }
    LaunchedEffect(path) {
        if (drawn == path || drawn.size < 2 || path.size < 2) { drawn = path; return@LaunchedEffect }
        val from = resampled(drawn, 160)
        val to = resampled(path, 160)
        androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(400, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { t, _ ->
            drawn = if (t >= 1f) path else from.indices.map { i ->
                (from[i].first + (to[i].first - from[i].first) * t) to (from[i].second + (to[i].second - from[i].second) * t)
            }
        }
        drawn = path
    }
    val shown = remember(vehicles, spots) { vehicles.map { KavLive.fresher(it, spots) } }
    val placed = remember(path, calls) { calls.map { onRoute(it, path) } }
    // Another way of the line (frame): its stops' circles go first, the road glides to the new one as the map reframes,
    // and only then do the new way's circles come (WAY_SWITCH_MS), so none stand on a road that's moving. Going and
    // coming, they fade as the map fades any stop leaving or joining its list (TileMap), drawn frame by frame.
    val circles = remember { WayCircles(frame, placed to selected) }
    if (circles.frame != frame) { circles.frame = frame; circles.fading = true; circles.switches++ }
    if (!circles.fading) circles.shown = placed to selected
    val switches = circles.switches
    var between by remember { mutableStateOf(false) }
    LaunchedEffect(switches) {
        if (switches == 0) return@LaunchedEffect
        between = true
        kotlinx.coroutines.delay(WAY_SWITCH_MS.toLong())
        circles.fading = false
        between = false
    }
    val (stops, chosen) = circles.shown
    val geometry = remember(drawn, stops, tint, MapInk.bg, MapInk.text, MapInk.accent, chosen, between) {
        val start = stops.first()
        val end = stops.last()
        MapGeometry(
            lines = listOf(MapLine(drawn, tint, 4f, casing = 8f, leg = 0)),
            route = listOf(drawn),
            dots = if (between) emptyList() else stops.drop(1).dropLast(1).flatMap { (lat, lon) ->
                listOf(MapDot(lat, lon, MapInk.bg, 6f), MapDot(lat, lon, Color.Transparent, 3.5f, tint, 2f))
            } + listOf(
                MapDot(start.first, start.second, MapInk.bg, 7f),
                MapDot(start.first, start.second, Color.Transparent, 5f, MapInk.text, 2f),
                MapDot(end.first, end.second, MapInk.bg, 8f),
                MapDot(end.first, end.second, MapInk.text, 5f),
            ) + listOfNotNull(stops.getOrNull(chosen)).flatMap { (lat, lon) ->
                listOf(MapDot(lat, lon, MapInk.bg, 11f), MapDot(lat, lon, Color.Transparent, 7f, MapInk.accent, 3f), MapDot(lat, lon, MapInk.text, 2.5f))
            },
        )
    }
    val mode = modeOf(rt)
    val reach = with(LocalDensity.current) { 22.dp.toPx() }
    // The open stop with the stops either side of it, so it's seen where it is on the line.
    val framed = if (selected in placed.indices) placed.subList((selected - 1).coerceAtLeast(0), (selected + 2).coerceAtMost(placed.size)) else path
    val density = LocalDensity.current
    rememberAging(shown)
    val moving = vehicleGeometry(shown.map { it to mode }, density, track = { path },
        routeName = { if (shape.size >= 2 && !between) routeName else "" })
    val rider = remember(me, heading != null, density, MapInk.text, MapInk.icons) { riderArrowGeometry(me, heading?.let { 0f }, density) }
    TileMap(
        // frame: a new one (another way of the line) frames the map again.
        framed, modifier, contentPadding = contentPadding, geometry = geometry, draw = draw, focusKey = selected to frame,
        live = if (me == null) moving else moving.copy(halos = moving.halos + rider.halos, images = moving.images + rider.images, together = true),
        rider = rider.markers.firstOrNull(), riderHeading = heading,
        onTap = if (onSelect == null && onBus == null) null else { at, proj ->
            // A bus before a stop, as on Live.
            val bus = shown.map { it to (proj.point(it.lat, it.lon) - at).getDistance() }
                .filter { it.second <= reach }.minByOrNull { it.second }?.first
            onBus?.invoke(bus)
            if (bus == null) placed.indices.map { it to (proj.point(placed[it].first, placed[it].second) - at).getDistance() }
                .filter { it.second <= reach }.minByOrNull { it.second }?.let { onSelect?.invoke(it.first) }
        },
    )
}

// A path as n points evenly spaced along it, for gliding one road into another.
private fun resampled(path: List<Pair<Double, Double>>, n: Int): List<Pair<Double, Double>> {
    val k = kotlin.math.cos(Math.toRadians(path.first().first))
    val at = DoubleArray(path.size)
    for (i in 1 until path.size) {
        val dy = path[i].first - path[i - 1].first; val dx = (path[i].second - path[i - 1].second) * k
        at[i] = at[i - 1] + kotlin.math.sqrt(dx * dx + dy * dy)
    }
    val total = at.last()
    if (total <= 0.0) return List(n) { path.first() }
    var j = 1
    return List(n) { i ->
        val goal = total * i / (n - 1)
        while (j < path.lastIndex && at[j] < goal) j++
        val seg = at[j] - at[j - 1]
        val f = if (seg <= 0.0) 1.0 else ((goal - at[j - 1]) / seg).coerceIn(0.0, 1.0)
        (path[j - 1].first + (path[j].first - path[j - 1].first) * f) to (path[j - 1].second + (path[j].second - path[j - 1].second) * f)
    }
}

@Composable
// status: the line's live location alone; else its next departures and how busy it is.
private fun LineLiveNote(
    fresh: LineLive, next: NextStart?, busy: Pair<String, Pair<uk.noammm.kav.data.GoogleCrowd.Crowd, Long?>>? = null,
    status: Boolean = false, late: String? = null,
    // What stands unseen under the next departures in the place of late and busy until their answers are there; null once they are.
    lateWaits: String? = null, busyWaits: Pair<String, Pair<uk.noammm.kav.data.GoogleCrowd.Crowd, Long?>>? = null,
) {
    // Never a "Checking...": until the first answer the note keeps the last it had (another way of the line
    // picked), else holds its place unseen.
    var kept by remember { mutableStateOf<LineLive?>(null) }
    if (fresh.checked) kept = fresh
    val live = if (fresh.checked) fresh else kept?.aged() ?: fresh
    val count = live.vehicles.size
    val text = when {
        !live.checked -> ""
        live.failed -> T("Couldn't check for a live location", "לא ניתן היה לבדוק מיקום בזמן אמת")
        count == 0 -> T("No live location right now", "אין כרגע מיקום בזמן אמת")
        else -> T("Live location · $count on the road", "מיקום בזמן אמת · $count בדרך")
    }
    // What's found fades in, and the next departure slides open under it, instead of popping in.
    var shownNext by remember { mutableStateOf(next) }
    if (next != null) shownNext = next
    val tint = animateColorAsState(
        if (!live.checked) Color.Transparent else if (count > 0) K.realtime else K.textTertiary, tween(200), label = "lineLiveTint",
    )
    Column(Modifier.padding(horizontal = K.gap4).padding(top = K.gap3), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (status) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            LiveGlyph(tint, 14.dp)
            AnimatedContent(
                text to (count > 0),
                transitionSpec = {
                    (fadeIn(tween(200, delayMillis = 60)) togetherWith fadeOut(tween(120)))
                        .using(SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 1f, stiffness = 500f) })
                },
                label = "lineLive",
            ) { (t, on) -> Text(t, style = K.type.subhead, color = if (on) K.realtime else K.textSecondary) }
        }
        // One quiet panel: the next departures as a label, their times and the stop they leave from, there from the first
        // frame as they're in the timetable on the phone; then how late the line usually runs and how busy it is, which
        // open in it as they come.
        var shownLate by remember { mutableStateOf(late) }
        if (late != null) shownLate = late
        var heldLate by remember { mutableStateOf(lateWaits) }
        if (lateWaits != null) heldLate = lateWaits
        var heldBusy by remember { mutableStateOf(busyWaits) }
        if (busyWaits != null) heldBusy = busyWaits
        var shownBusy by remember { mutableStateOf(busy) }
        if (busy != null) shownBusy = busy
        val nextShows = next != null
        if (!status) AnimatedVisibility(
            nextShows || late != null || busy != null,
            enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeIn(tween(200, delayMillis = 60)),
            exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeOut(tween(120)),
        ) {
            Column(Modifier.fillMaxWidth().panel(K.rCard).padding(K.gap4)) {
                // The next three as a route card shows them: minutes within the hour, else the time, its day only when
                // it isn't today.
                AnimatedVisibility(
                    nextShows,
                    enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeIn(tween(200, delayMillis = 60)),
                    exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeOut(tween(120)),
                ) {
                    shownNext?.let { n ->
                        val now = rememberNow() / 1000
                        Column(verticalArrangement = Arrangement.spacedBy(K.gap1)) {
                            Text(T("Next departures", "היציאות הבאות"), style = K.type.caption)
                            DepartureTimes(n.times.map { Transit.Departure(0, it) }, now)
                            Text(T("From \u2068${n.from}\u2069", "מ${heMark(n.from, "־")}\u2068${n.from}\u2069"), style = K.type.subhead,
                                color = K.textSecondary)
                        }
                    }
                }
                // How late it usually runs at this time of the week (lateLine()), once the server has said.
                AnimatedVisibility(
                    late != null || lateWaits != null,
                    enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeIn(tween(200, delayMillis = 60)),
                    exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeOut(tween(120)),
                ) {
                    (shownLate ?: heldLate)?.let {
                        Text(it, style = K.type.subhead, color = K.textSecondary,
                            modifier = Modifier.padding(top = if (nextShows) K.gap3 else 0.dp).comes(late != null))
                    }
                }
                // At the rider's stop: when the line's next bus leaves it, and how busy it usually is then (Google's
                // level). Not "From", which the line's next departures already start with. Kav's own level is the line's
                // at this hour: no stop.
                AnimatedVisibility(
                    busy != null || busyWaits != null,
                    enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeIn(tween(200, delayMillis = 60)),
                    exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeOut(tween(120)),
                ) {
                    (shownBusy ?: heldBusy)?.let { (stop, crowd) ->
                        Column(Modifier.padding(top = if (nextShows || late != null || lateWaits != null) K.gap3 else 0.dp).comes(busy != null)) {
                            val at = crowd.second?.let { clockFormat().format(java.util.Date(it * 1000)) }
                            // Kav's own level says which hour it's for itself: no line above it.
                            if (stop.isNotEmpty()) Text(
                                if (at != null) T("How busy at $stop at $at", "עומס ${heJoin("ב", stop)} ב-$at") else T("How busy at $stop", "עומס ${heJoin("ב", stop)}"),
                                style = K.type.subhead,
                            )
                            CrowdLevel(crowd.first)
                        }
                    }
                }
            }
        }
    }
}

// In its place unseen, and not read out, until it's there; then it fades in.
@Composable
private fun Modifier.comes(there: Boolean): Modifier {
    val a = androidx.compose.animation.core.animateFloatAsState(if (there) 1f else 0f, tween(200), label = "comes")
    return animateContentSize(spring(dampingRatio = 1f, stiffness = 500f)).graphicsLayer { alpha = a.value }.then(if (there) Modifier else Modifier.clearAndSetSemantics {})
}

// As long as what lateLine() mostly says now, to hold its place.
private fun usualLate(): String? {
    val band = lateBand(java.util.Calendar.getInstance(ISRAEL))
    val today = java.time.LocalDate.now(ISRAEL.toZoneId())
    return lateLine(KavLive.Lateness("$today", mapOf(0 to mapOf(band to KavLive.LateFigure(300, 500, 1, 1)))), setOf(0), band, today)
}

// The band of the week a line's lateness is told for now, as the server bands its trips by when they set out (live.py
// lateness_band()): Sunday to Thursday, morning 6 to 9, midday 9 to 14, evening 14 to 19, else night; Friday; Saturday.
// Before 4 in the morning, the day before's late trips.
internal fun lateBand(at: java.util.Calendar): String {
    val c = at.clone() as java.util.Calendar
    val hour = c.get(java.util.Calendar.HOUR_OF_DAY)
    if (hour < 4) c.add(java.util.Calendar.DAY_OF_MONTH, -1)
    return when (c.get(java.util.Calendar.DAY_OF_WEEK)) {
        java.util.Calendar.FRIDAY -> "friday"
        java.util.Calendar.SATURDAY -> "saturday"
        else -> when (hour) { in 6..8 -> "morning"; in 9..13 -> "midday"; in 14..18 -> "evening"; else -> "night" }
    }
}

// How late the line usually runs in the band, as one plain line: its median lateness at its stops and how many of ten
// passings were on time. Its route with the most runs in the band, else over the whole week;
// null when the server has no figures for it (too few runs), or they were made more than LATE_STALE_DAYS days
// before today (the server gives none older either: live.py LATENESS_STALE).
internal fun lateLine(late: KavLive.Lateness, routes: Set<Int>, band: String, today: java.time.LocalDate): String? {
    val made = runCatching { java.time.LocalDate.parse(late.made) }.getOrNull() ?: return null
    if (made.isBefore(today.minusDays(LATE_STALE_DAYS))) return null
    fun most(b: String) = routes.mapNotNull { late.routes[it]?.get(b) }.maxByOrNull { it.runs }
    val inBand = most(band)
    val f = inBand ?: most("all") ?: return null
    val phrase = if (inBand == null) "" else when (band) {
        "morning" -> T(" in the morning rush", " בשעת העומס בבוקר")
        "midday" -> T(" at midday", " בצהריים")
        "evening" -> T(" in the evening rush", " בשעת העומס אחר הצהריים")
        "night" -> T(" in the evening and at night", " בערב ובלילה")
        "friday" -> T(" on Fridays", " בימי שישי")
        "saturday" -> T(" on Saturdays", " בשבת")
        else -> ""
    }
    val m = Math.round(f.late / 60.0).toInt()
    val lead = when {
        m > 0 -> T("Usually $m min late", "בדרך כלל מאחר ${T.heMin(m, "ב")}")
        m < 0 -> T("Usually ${-m} min early", "בדרך כלל מקדים ${T.heMin(-m, "ב")}")
        else -> T("Usually on time", "בדרך כלל בזמן")
    }
    val on = Math.round(f.onTime / 100.0).toInt()
    return lead + phrase + T(" · on time\u00A0$on\u00A0of\u00A010", " · בזמן\u00A0$on\u00A0מתוך\u00A010")
}

// How many minutes late the way usually runs in this band of the week (the server's figures, as lateLine says them), when
// it is 2 or more either way; null otherwise, or without figures for the band.
internal fun usualShiftMin(late: KavLive.Lateness, routes: Set<Int>, band: String, today: java.time.LocalDate): Int? {
    val made = runCatching { java.time.LocalDate.parse(late.made) }.getOrNull() ?: return null
    if (made.isBefore(today.minusDays(LATE_STALE_DAYS))) return null
    val f = routes.mapNotNull { late.routes[it]?.get(band) }.maxByOrNull { it.runs } ?: return null
    val m = Math.round(f.late / 60.0).toInt()
    return m.takeIf { it >= 2 || it <= -2 }
}

// How late a way usually runs in this band of the week, beside a stop card's timetable times (Shown.usualLate): from the
// figures the line page's header has, and the routes they're for (late), looked at again as the clock moves on.
@Composable
private fun rememberUsual(late: Pair<KavLive.Lateness, Set<Int>>?, now: Int): Int? {
    val band = remember(now / 60) { lateBand(java.util.Calendar.getInstance(ISRAEL)) }
    return if (!Shown.usualLate) null
        else late?.let { (l, routes) -> usualShiftMin(l, routes, band, java.time.LocalDate.now(ISRAEL.toZoneId())) }
}

// Figures made more than this many days before today aren't shown (live.py LATENESS_STALE).
private const val LATE_STALE_DAYS = 3L

// A line's next departures from its first stop: the stop, and up to three times, in epoch seconds.
internal class NextStart(val from: String, val times: List<Long>)

// The first of the next three trips, and their times in seconds from today's midnight.
private fun nextStart(net: Net, routes: Set<Int>): Pair<Int, List<Long>>? {
    val today = java.util.Calendar.getInstance(ISRAEL).get(java.util.Calendar.DAY_OF_WEEK) - 1
    val now = nowSec()
    val found = ArrayList<Pair<Long, Int>>()
    for (t in net.tripsOf(routes)) {
        if (net.tripStart[t + 1] <= net.tripStart[t]) continue
        val dep = net.stDep[net.tripStart[t]].toLong()
        for (k in -1..7) {
            if (!net.runsOn(t, ((today + k) % 7 + 7) % 7)) continue
            val at = k * 86_400L + dep
            if (at >= now) found += at to t
        }
    }
    val next = found.sortedBy { it.first }.distinctBy { it.first }.take(3)
    return if (next.isEmpty()) null else next.first().second to next.map { it.first }
}

// A line opened from the list, a stop's board or a trip, by its route in the week on the phone.
@Composable
private fun TimetableLineDetail(model: KavModel, net: Net, route: Int, onBack: () -> Unit) {
    val code = remember(route) { model.lineFocusStop.takeIf { it >= 0 }?.let { net.code[it] } ?: -1 }
    // The line's other way, where its row in the list stands for both (A ↔ B), switched to on this page.
    val list = remember(net) { lineListFor(net) }
    var ways by remember(route) { mutableStateOf(list.ready()?.let { weekWays(net, route, it) }.orEmpty()) }
    // Its buttons' words, made again in a new language, the stop names' included.
    LaunchedEffect(route, T.said, StopNames.said) {
        val ends = list.endpoints.ifEmpty { withContext(Dispatchers.Default) { lineEndpoints(net).also { twinsFor(net, it) } }.also { list.endpoints = it } }
        ways = withContext(Dispatchers.Default) { weekWays(net, route, ends) }
    }
    var shown by rememberKept(route, "way $route", { it.intValue }) { mutableIntStateOf(it as? Int ?: route) }
    LinePage(model, net, shown, code, onBack, keyRoute = route, weekWays = ways, onWeekWay = { shown = it })
}

// A stop of the line as its page lists it: its code and names, the week's stop it is, where it is, and its
// mark where the line only takes riders on there or only lets them off (Net.onlyAt).
private class PageStop(val code: Int, val name: String, val city: String, val week: Int, val lat: Double, val lon: Double, val only: Int = 0)

// What a marked stop's row says under its name on a line's page.
internal fun onlyTag(only: Int): String? = when (only) {
    Net.NO_BOARDING -> T("Drop-off only", "הורדה בלבד")
    Net.NO_ALIGHTING -> T("Pickup only", "איסוף בלבד")
    Net.NO_BOARDING or Net.NO_ALIGHTING -> T("No pickup or drop-off", "ללא איסוף והורדה")
    else -> null
}

private fun pageStopRef(s: PageStop): String? = s.code.takeIf { it > 0 }?.let { "il.mot/gtfs/stop/$it" }

// The way's ends over the stops, and which way they are (order, for the slide when another is picked).
private data class PageEnds(val key: String, val order: Int, val to: String?, val from: String?)

// A line's page, from the week on the phone.
@Composable
private fun LinePage(
    model: KavModel, net: Net, route: Int, code: Int, onBack: () -> Unit, keyRoute: Int,
    weekWays: List<Pair<Int, String>>, onWeekWay: (Int) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(keyRoute) { uk.noammm.kav.Prefs.rememberLine(ctx, lineKey(net, keyRoute)) }
    // A train's line is every train between its two stations the same way, each of which the timetable keeps as a
    // route of its own; another line's way is its route and its variants' routes, found off the first frame if they aren't known yet.
    val train = net.rType[route] == 2 && net.rShort[route].isBlank()
    val known = remember(route) { if (train) null else lineListFor(net).ready()?.let { wayRoutes(net, route, it, namesakeEnds(net, it)) } }
    var wayVariants by remember(route) { mutableStateOf(known?.takeIf { it.size > 1 }) }
    // Whether they are in: by its own route alone its next departures showed for a moment as Saturday's.
    var waysIn by remember(route) { mutableStateOf(train || known != null) }
    LaunchedEffect(route) {
        if (waysIn) return@LaunchedEffect
        val v = withContext(Dispatchers.Default) {
            val list = lineListFor(net)
            val ends = list.endpoints.ifEmpty {
                lineEndpoints(net).also { twinsFor(net, it) }.also { list.endpoints = it }
            }
            wayRoutes(net, route, ends, namesakeEnds(net, ends))
        }
        if (v.size > 1) wayVariants = v
        waysIn = true
    }
    val routes = remember(route, wayVariants) {
        if (train) net.trainLine(route)
        else wayVariants ?: setOf(route)
    }
    // Found on the page's first frame, so its stops are there as it opens.
    val weekStops = remember(route, wayVariants) {
        val t = if (routes.size == 1) net.representativeTrip(route) else {
            var best = -1; var bestLen = -1
            for (i in net.tripsOf(routes)) {
                val len = net.tripStart[i + 1] - net.tripStart[i]
                if (len > bestLen) { bestLen = len; best = i }
            }
            best
        }
        if (t < 0) emptyList() else (net.tripStart[t] until net.tripStart[t + 1]).map { net.stStop[it] }
    }
    // The stop it was opened at, by its code, and as the week's stop.
    val opensAt = remember(route) { code }
    val weekFocus = remember(route) {
        model.lineFocusStop.takeIf { it >= 0 } ?: opensAt.takeIf { it > 0 }?.let { KavLive.stopOfCode(net, it) } ?: -1
    }
    val listKey = if (route != keyRoute && weekWays.isNotEmpty()) "week-$route" else "week"
    val weekPick = weekWays.indexOfFirst { it.first == route }
    // The bus tapped on the map, by its vehicle, for this way of the line.
    var tappedBus by remember(listKey) { mutableStateOf<String?>(null) }
    // The rider's location and compass while a line's map is open, as for a trip's map.
    DisposableEffect(Unit) { model.lineMapShown = true; onDispose { model.lineMapShown = false } }
    // Stop names follow their own language setting, so they're made again when it changes, as the page's words are with
    // Kav's language.
    val weekOnly = remember(route, wayVariants) { net.onlyAt(routes, weekStops) }
    val rows = remember(weekStops, StopNames.said) {
        weekStops.mapIndexed { i, s -> PageStop(net.code[s], net.stopName(s), net.cityName(s), s, net.lat[s], net.lon[s], weekOnly?.getOrNull(i) ?: 0) }
    }
    val keys = remember(rows) { uniqueKeys(rows.map { "${it.code}" }) }
    val opened = rememberKept(route, "open stop $route", { HashMap(it) }) { kept ->
        mutableStateMapOf<String, String>().apply { (kept as? Map<*, *>)?.forEach { (k, v) -> put(k as String, v as String) } }
    }
    val lists = rememberKept(route, "stops $route", ::keptLists, ::listsOf)
    fun listFor(key: String) = lists.getOrPut(key) { LazyListState() }
    // The stop a list opens on: the one the page was opened at, or for; -1 for none.
    fun openingAt(r: List<PageStop>): Int = r.indexOfFirst { weekFocus >= 0 && it.week == weekFocus }
    // Open from the page's first frame, so its map is framed on the stop at once; once the effect below has had its say
    // for the list, what's open is only what's kept there (closing the stop leaves none open).
    val decided = remember(route) { mutableStateMapOf<String, Boolean>() }
    val firstOpen = remember(rows, listKey) { openingAt(rows).takeIf { it >= 0 }?.let { keys.getOrNull(it) } }
    val open = if (decided[listKey] == true) opened[listKey] else opened[listKey] ?: firstOpen
    val scope = rememberCoroutineScope()
    LaunchedEffect(rows, listKey) {
        if (model.lineFocusStop >= 0) model.lineFocusStop = -1
        if (opened[listKey] != null) { decided[listKey] = true; return@LaunchedEffect }
        val at = openingAt(rows)
        if (at >= 0) opened[listKey] = keys[at]
        decided[listKey] = true
        if (at >= 0) listFor(listKey).scrollToItem(at)
    }

    val sheet = rememberMapSheet(keyRoute, "line $keyRoute")
    val live = rememberLive(net, route, remember(rows) { rows.map { it.week } })
    // How late the way shown usually runs now, once Kav's server has named its routes; asked once a way, and its words made
    // from what it said, again in a new language.
    // This and how busy it is hold their place in the page until their answers are there (lateWaits, busyWaits): they came a moment after
    // the rest, one by one, and each pushed the stops down. One that has nothing to say gives its place up only while the page's top is in
    // view: what's being read never moves.
    var lateness by remember(route) { mutableStateOf<KavLive.Lateness?>(null) }
    var lateWaits by remember(route) { mutableStateOf(KavLive.tellsLateness && net.rShort[route].isNotBlank()) }
    val unknown = live.checked && live.routes.isEmpty()
    LaunchedEffect(live.routes, unknown) {
        if (live.routes.isNotEmpty()) lateness = withContext(Dispatchers.IO) { KavLive.lateness(live.routes) }
        else if (!unknown) return@LaunchedEffect
        snapshotFlow { sheet.scroll.value }.first { it == 0 }
        lateWaits = false
    }
    val late = remember(lateness, live.routes, T.said) {
        lateness?.let { lateLine(it, live.routes, lateBand(java.util.Calendar.getInstance(ISRAEL)), java.time.LocalDate.now(ISRAEL.toZoneId())) }
    }
    // Found again once the first of them has left.
    var nextLook by remember { mutableIntStateOf(0) }
    // The other way's stay until this one's are known.
    val lastNext = remember { arrayOfNulls<NextStart>(1) }
    val next = remember(route, wayVariants, waysIn, StopNames.said, nextLook) {
        if (!waysIn) lastNext[0] else nextStart(net, routes)?.let { (t, at) ->
            val from = net.stopName(net.stStop[net.tripStart[t]])
            val midnight = Schedules.base(Schedules.today())
            NextStart(from, at.map { midnight + it })
        }.also { lastNext[0] = it }
    }
    LaunchedEffect(next) {
        val first = next?.times?.firstOrNull() ?: return@LaunchedEffect
        delay((first * 1000 - System.currentTimeMillis()).coerceAtLeast(0L) + 61_000)
        nextLook++
    }

    // How busy the line's next bus from the rider's stop usually is (GoogleCrowd): the stop it was opened at, else the
    // way's stop nearest the rider, with the end of the line for its Google id: adjacent stops can give only a walk.
    val number = net.rShort[route]
    val here = model.here
    val mine = remember(rows, opensAt, here) {
        rows.indexOfFirst { it.code == opensAt }.takeIf { it >= 0 } ?: here?.let { (la, lo) ->
            rows.indices.filter { rows[it].lat.isFinite() && rows[it].lon.isFinite() }
                .minByOrNull { (rows[it].lat - la) * (rows[it].lat - la) + (rows[it].lon - lo) * (rows[it].lon - lo) }
        } ?: -1
    }
    val myStop = rows.getOrNull(mine)
    val toward = rows.lastOrNull()?.takeIf { it.code != myStop?.code } ?: rows.getOrNull(mine - 1)
    val asksStop = uk.noammm.kav.data.GoogleCrowd.enabled && myStop != null && toward != null && myStop.lat.isFinite() && toward.lat.isFinite()
    var busyWaits by remember(route, uk.noammm.kav.data.KavCrowd.enabled, asksStop) { mutableStateOf(uk.noammm.kav.data.KavCrowd.enabled || asksStop) }
    if (asksStop) {
        LaunchedEffect(myStop!!.code, number) {
            val stop = uk.noammm.kav.data.GoogleCrowd.Stop("${myStop.code}", myStop.lat to myStop.lon, toward!!.lat to toward.lon)
            while (true) {
                uk.noammm.kav.data.GoogleCrowd.refreshStops(listOf(stop))
                if (sheet.scroll.value == 0) busyWaits = false
                delay(60_000)
            }
        }
    }
    // Or, from Kav's server, how this hour compares with the way's own hours (KavCrowd), by the routes the server named.
    if (uk.noammm.kav.data.KavCrowd.enabled) LaunchedEffect(live.routes, unknown) {
        uk.noammm.kav.data.KavCrowd.refresh(live.routes)
        if (!unknown && live.routes.isEmpty()) return@LaunchedEffect
        snapshotFlow { sheet.scroll.value }.first { it == 0 }
        busyWaits = false
    }
    val busy = live.routes.firstNotNullOfOrNull { uk.noammm.kav.data.KavCrowd.at(it, System.currentTimeMillis() / 1000) }?.let { "" to (it to null) }
        ?: myStop?.let { s -> uk.noammm.kav.data.GoogleCrowd.nextOf("${s.code}", number, System.currentTimeMillis() / 1000)
        ?.takeIf { uk.noammm.kav.data.GoogleCrowd.displayed(it.first, net.rType[route] == 2) != null }
        ?.let { s.name to it } }

    val rt = net.rType[route]
    val operator = Operators.of(net, route)
    // A train line's track comes with a train of it under way, which the next look may not have.
    var road by remember(route, KavLive.source, KavLive.server) { mutableStateOf(emptyList<Pair<Double, Double>>()) }
    LaunchedEffect(live.shape) { if (live.shape.isNotEmpty()) road = live.shape }
    val placed = remember(rows) { rows.indices.filter { rows[it].lat.isFinite() && rows[it].lon.isFinite() } }
    val calls = remember(rows, placed) { placed.map { rows[it].lat to rows[it].lon } }
    val shape = live.shape.ifEmpty { road }
    // Get off here (OnBoard): the timetable's routes of the line, both ways and any branch, the order of the way's stops
    // telling which; a train's, every train of it.
    val lineRoutes = remember(route, number, rt) {
        if (number.isBlank()) routes else (0 until net.nRoutes).filterTo(HashSet()) {
            net.rShort[it] == number && net.rType[it] == rt &&
                net.agencyOf(it) == net.agencyOf(route)
        }
    }
    // What the line page's parts are told (line.header, line.live, line.map, line.stop): its number and operator.
    val lineAbout = { org.json.JSONObject().put("number", net.rShort[route]).put("operator", net.agencyOf(route)) }
    val askStart = askBeforeStart(model)
    fun getOffOwn(stops: List<PageStop>, i: Int) {
        val at = model.here?.takeIf { model.hereFresh }
        val road = shape
        val buses = live.vehicles.filter { it.hasLocation }.mapNotNull { v -> KavLive.firstOf(v.vehicleId)?.let { it to (v.lat to v.lon) } }
        scope.launch {
            val built = withContext(Dispatchers.Default) {
                // The live bus at or just behind the rider, when there is one, is the one they're on.
                val first = at?.let { OnBoard.liveBus(road, it, buses) }
                OnBoard.trip(net, lineRoutes, stops.map { it.week }, i, at, System.currentTimeMillis() / 1000, road, first = first)
            }
            if (built == null) {
                android.widget.Toast.makeText(ctx, T("No trip of this line gets there now.", "אין עכשיו נסיעה של הקו הזה שמגיעה לשם."),
                    android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            askStart(null) {
                // On board from the start: the trip opens on its ride, under way.
                model.journeyStep = buildSteps(built.trip, built.from, built.to).indexOfFirst { it is Step.Ride }.coerceAtLeast(0)
                model.activeJourney = uk.noammm.kav.ActiveJourney(built.trip, built.resolved, built.from, built.to)
                model.openJourney = true
                model.tab = uk.noammm.kav.Tab.Directions
            }
        }
    }

    // "Get off here": an extension holding line.getoff is told the line, the stop and its place on the way first.
    fun getOff(stops: List<PageStop>, i: Int) {
        if (!uk.noammm.kav.ext.Actions.take(ctx, "line.getoff") { lineAbout().put("stop", pageStopRef(stops[i]) ?: org.json.JSONObject.NULL)
                .put("name", stops[i].name).put("index", i) }) getOffOwn(stops, i)
    }
    // Kav's own "Get off here" at a stop of the way shown, for an extension's Kav.kavAction while this page is open.
    SideEffect {
        uk.noammm.kav.ext.Actions.own("line.getoff") { _, a ->
            a.optInt("index", -1).takeIf { it in 1 until rows.size }?.let { getOffOwn(rows, it) }
        }
    }
    // A train has no number: its two ends, as its row in the list names it.
    fun twoEnds(a: String, b: String) = "\u2068$a\u2069 ${T.arrow} \u2068$b\u2069"
    val ends = if (number.isNotBlank()) null
        else weekStops.takeIf { it.size >= 2 }?.let { twoEnds(shownEnd(net, it.first()), shownEnd(net, it.last())) }
    // A bus, train or light rail of the line reported, on the form's questions for its kind (ReportFor.train): its
    // stops in order, the rider picking where they got on, and a train's number on the form where the rider knows it.
    val mode = modeOf(rt)
    val rail = mode == Mode.TRAM || mode == Mode.SUBWAY
    val report: (() -> Unit)? = if ((mode == Mode.TRAIN || rail || mode == Mode.BUS) && rows.isNotEmpty()) {
        {
            val first = rows.first(); val last = rows.last()
            model.openReport(ReportFor(
                line = if (mode == Mode.TRAIN) "" else number,
                agency = if (mode == Mode.BUS) net.agencyOf(route) else "",
                origin = first.name, destination = last.name,
                stops = rows.map { ReportStop(it.week, it.name, it.code.takeIf { c -> c > 0 }?.toString()) },
                at = System.currentTimeMillis() / 1000,
                near = here,
                towns = if (mode == Mode.BUS && first.city.isNotBlank() && last.city.isNotBlank()) first.city to last.city else null,
                direction = if (mode == Mode.BUS) ministryDirection(net.rLong[route]) else null,
                train = mode != Mode.BUS,
                trainType = if (rail) lightRailType(first.lat.takeIf { it.isFinite() }?.let { it to first.lon }) else "1",
            ))
        }
    } else null
    val draw = rememberRouteDraw(keyRoute)
    val mapPart = rememberPart("line.map", route, lineAbout)
    val mapped = calls.size >= 2 && mapPart?.replaced == null
    val chosen = keys.indexOf(open)
    // The line joining the stops, in the line's color, and its live buses on it.
    val busRail = remember(listKey, rows) { LineRail() }
    val tint = plateFor(rt)?.fill ?: operator?.takeIf(::hued)?.let { onScreen(it) } ?: K.route
    LiveOnRail(busRail, live.vehicles, shape, calls, placed, trains = rt == 2, asked = mapped)
    // Detours and other changes on the line, from the list the phone keeps for its trips.
    FreshAlerts()
    val alert by remember(net, routes) { derivedStateOf { routesAlert(net, routes) } }
    // The page's own scroll goes with what was tapped on the map: to the stops, or to the bus's card at its top, with
    // the sheet up enough to show it.
    fun scrollPage(to: () -> Int) {
        if (sheet.at == SheetAt.LOW) sheet.to(SheetAt.REST)
        scope.launch { sheet.scroll.animateScrollTo(to(), spring(dampingRatio = 1f, stiffness = 500f)) }
    }
    MapPage(
        sheet,
        map = if (!mapped) null else ({ modifier, room ->
            LineRouteMap(
                calls, shape, rt, live.vehicles, net.rLong[route], modifier, busRail.spots, room, draw,
                placed.indexOf(chosen),
                { i ->
                    opened[listKey] = keys[placed[i]]
                    scope.launch { listFor(listKey).glideTo(placed[i]) }
                    scrollPage { sheet.scroll.maxValue }
                },
                operator, frame = listKey,
                me = model.here?.takeIf { model.hereFresh }, heading = model.heading,
                onBus = {
                    tappedBus = if (it == null || it.vehicleId == tappedBus) null else it.vehicleId
                    if (tappedBus != null) scrollPage { 0 }
                },
            )
        }),
        header = {
            MapPageHeader(if (mapped) null else ends ?: sababusLabel(number) ?: T("Line $number", "קו $number"), onBack) {
                // Before the star, once the line's stops are in.
                AnimatedVisibility(report != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(120))) {
                    KavIconButton(
                        Icons.Rounded.OutlinedFlag,
                        when {
                            mode == Mode.TRAIN -> T("Report a train on this line", "דיווח על רכבת בקו הזה")
                            rail -> T("Report a light rail on this line", "דיווח על רכבת קלה בקו הזה")
                            else -> T("Report a bus on this line", "דיווח על אוטובוס בקו הזה")
                        },
                        { report?.invoke() }, floating = true, tint = K.text,
                    )
                }
                // Kept at the top of the Lines tab, by the week's line it is.
                val key = lineKey(net, keyRoute)
                val saved = key in model.savedLines
                StarButton(saved, if (saved) T("Saved, tap to remove", "שמור, הקישו להסרה") else T("Save this line", "שמירת הקו")) {
                    model.saveLines(ctx, if (saved) model.savedLines - key else listOf(key) + model.savedLines)
                }
            }
        },
        // The line's name, its ways and its next departures.
        least = 250.dp * LocalDensity.current.fontScale,
        known = rows.isNotEmpty(),
    ) { room ->
        Column(with(sheet) { Modifier.lead() }) {
            Column(with(sheet) { Modifier.peek() }) {
                KavPart("line.header", route, lineAbout) {
                Row(
                    Modifier.padding(horizontal = K.gap4).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(K.gap3),
                ) {
                    // Said as the page's title: the line, whole, which its badge only draws.
                    Box(Modifier.clearAndSetSemantics { contentDescription = lineDescription(rt, number); heading() }) {
                        LineIdentity(rt, number, busOperator(rt, -1) { Operators.of(net, route) })
                    }
                    fun weekName(stop: Int): String = net.stopName(stop).let { name -> net.cityName(stop).takeIf { it.isNotBlank() && it != name }?.let { "$name · $it" } ?: name }
                    val order = weekPick.coerceAtLeast(0)
                    val ends = if (weekStops.isNotEmpty()) PageEnds(listKey, order, weekName(weekStops.last()), weekName(weekStops.first()))
                        else PageEnds(listKey, order, null, null)
                    // The way's ends move with its stops below when another way is picked.
                    AnimatedContent(
                        ends, Modifier.weight(1f),
                        transitionSpec = {
                            if (initialState.key != targetState.key) sideways(targetState.order > initialState.order).using(SizeTransform(clip = false))
                            else (fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(150))).using(SizeTransform(clip = false))
                        },
                        label = "wayEnds",
                    ) { e ->
                        Column(verticalArrangement = Arrangement.spacedBy(K.gap1)) {
                            when {
                                e.to != null && e.from != null -> {
                                    // More of them at a large text size, where two hold half a name.
                                    val most = if (LocalDensity.current.fontScale > 1.6f) 4 else 2
                                    Text(T("To \u2068${e.to}\u2069", "אל \u2068${e.to}\u2069"),
                                        style = K.type.bodyStrong, maxLines = most, overflow = TextOverflow.Ellipsis)
                                    Text(T("From \u2068${e.from}\u2069", "מ${heMark(e.from, "־")}\u2068${e.from}\u2069"),
                                        fontSize = 12.sp, lineHeight = 17.sp, color = K.dim, maxLines = most, overflow = TextOverflow.Ellipsis)
                                }
                                else -> Text(T("Route stops", "תחנות המסלול"), style = K.type.body, color = K.muted)
                            }
                        }
                    }
                }
                }
                AnimatedVisibility(
                    weekWays.size > 1,
                    enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top) + fadeIn(tween(200, delayMillis = 60)),
                    exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
                ) {
                    Row(
                        Modifier.padding(top = K.gap3).horizontalScroll(rememberScrollState()).padding(horizontal = K.gap4),
                        horizontalArrangement = Arrangement.spacedBy(K.gap2),
                    ) {
                        weekWays.forEach { (r, label) -> Chip(label, r == route) { if (r != route) onWeekWay(r) } }
                    }
                }
            }
            Box(Modifier.padding(horizontal = K.gap4)) { AlertRow(alert) }
            // A bus tapped on the map: how long ago its location came and how fast it went, as Live's card says.
            val bus = tappedBus?.let { id -> live.vehicles.firstOrNull { it.vehicleId == id } }
            AnimatedVisibility(
                bus != null,
                enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeIn(tween(200, delayMillis = 60)),
                exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeOut(tween(120)),
            ) {
                var kept by remember { mutableStateOf(bus) }
                if (bus != null) kept = bus
                kept?.let { a ->
                    val now = rememberNow() / 1000
                    val (headline, ink) = locationHeadline(a.sampleUtc, now)
                    Column(Modifier.padding(horizontal = K.gap4).padding(top = K.gap1)) {
                        Text(listOfNotNull(KavLive.plateOf(a.vehicleId), headline).joinToString(" · "), style = K.type.subhead, color = ink)
                        updatedLine(a, headline, now)?.let { Text(it, style = K.type.subhead, color = K.textSecondary) }
                    }
                }
            }
            // The line's next departures and how busy it is lead, under its name.
            if (rows.isNotEmpty()) KavPart("line.live", route, lineAbout, inset = K.gap4) { LineLiveNote(live, next, busy, late = late,
                lateWaits = remember(lateWaits, next != null, T.said) { if (lateWaits && next != null) usualLate() else null },
                busyWaits = if (busyWaits && next != null) (if (asksStop) myStop!!.name else "") to (uk.noammm.kav.data.GoogleCrowd.Crowd.Usual('2', "") to null) else null) }
        }
        // What extensions put round the map, or in its place.
        if (mapPart != null) KavPart(mapPart, inset = K.gap4) {}
        if (rows.isNotEmpty()) LineLiveNote(live, null, status = true)
        ChangingText(
            when {
                rows.isEmpty() -> T("No trips on this line in the loaded timetable", "אין נסיעות בקו הזה בלוח הזמנים הטעון")
                else -> T.count(rows.size, "1 stop", "תחנה אחת", "stops", "תחנות") + T(" · full route", " · המסלול המלא")
            },
        ) { SectionHeader(it, Modifier.padding(horizontal = K.gap4)) }
        // Another way's stops go as its road starts to change, and its own come once the road and the map have
        // moved (WAY_SWITCH_MS), with the map's circles.
        AnimatedContent(
            PageList(listKey, rows, keys, busRail), Modifier.fillMaxWidth().heightIn(max = room).nestedScroll(sheet.leadFirst),
            transitionSpec = { fadeIn(tween(220, delayMillis = WAY_SWITCH_MS)) togetherWith fadeOut(tween(120)) },
            contentKey = { it.key }, label = "way",
        ) { l ->
            PageStops(
                model, net, routes, l.rows, l.keys, listFor(l.key), opened[l.key], ::getOff,
                l.rail, tint, mode, late = lateness?.let { it to live.routes },
            ) { k ->
                if (k == null) opened.remove(l.key) else opened[l.key] = k
            }
        }
    }
}

// A line's lists of stops, by its way, as its page keeps them: where each was read to.
internal fun keptLists(lists: HashMap<String, LazyListState>) =
    lists.mapValuesTo(HashMap()) { (_, l) -> arrayListOf(l.firstVisibleItemIndex, l.firstVisibleItemScrollOffset) }

internal fun listsOf(kept: Any?) = HashMap<String, LazyListState>().apply {
    (kept as? Map<*, *>)?.forEach { (way, at) -> (at as List<*>).let { (item, by) -> put(way as String, LazyListState(item as Int, by as Int)) } }
}

// Equal while what it holds is, so the page recomposing (live times, the map) isn't another list for its transition.
private data class PageList(val key: String, val rows: List<PageStop>, val keys: List<String>, val rail: LineRail)

// How long a switch to another way of the line takes to settle: TileMap's camera move (its moveMs), longer than the road's
// glide (400 ms). The new way's stops show after it.
private const val WAY_SWITCH_MS = 520

// The circles a line's map shows: frame, the way they're of; shown, its stops and the open one; fading, the last way's
// still going.
private class WayCircles(var frame: Any?, var shown: Pair<List<Pair<Double, Double>>, Int>) {
    var fading = false
    var switches = 0
}

// A stop picked, on the map or in the list, glides to the top of the list in one motion, whether it's on screen or not
// (the last few only as far as the list goes). Aimed each frame at where the row is, so it never runs past it and snaps
// back as the card opening and the one closing change the rows on the way. Kav's spring (critically damped, stiffness 500).
private suspend fun LazyListState.glideTo(index: Int) = scroll {
    val k = 500f
    var speed = 0f
    var then = withFrameNanos { it }
    while (true) {
        val now = withFrameNanos { it }
        val dt = ((now - then) / 1e9f).coerceIn(0f, 1 / 30f)
        then = now
        val left = towardTop(index)
        if (kotlin.math.abs(left) < 1f && kotlin.math.abs(speed) < 60f) break
        speed += (k * left - 2 * kotlin.math.sqrt(k) * speed) * dt
        val step = speed * dt
        // At the list's end the last stops can't come to the top.
        if (kotlin.math.abs(scrollBy(step) - step) > 0.5f) break
    }
}

// How far the list has to move to bring a row to its top: exactly once the row is in view, else as far as rows the
// size of those in view would take.
private fun LazyListState.towardTop(index: Int): Float {
    val info = layoutInfo
    val seen = info.visibleItemsInfo
    seen.firstOrNull { it.index == index }?.let { return (it.offset - info.viewportStartOffset).toFloat() }
    val first = seen.firstOrNull() ?: return 0f
    val last = seen.last()
    val each = (last.offset + last.size - first.offset).toFloat() / seen.size
    return (index - first.index) * each + (first.offset - info.viewportStartOffset)
}

// The stops of what the page shows, each keyed by its stop.
@Composable
private fun PageStops(
    model: KavModel, net: Net, routes: Set<Int>, rows: List<PageStop>,
    keys: List<String>, state: LazyListState, open: String?, onGetOff: (List<PageStop>, Int) -> Unit,
    // The line that joins them, in the line's color, and the mark of what runs on it.
    rail: LineRail, tint: Color, mode: Mode,
    // The way's usual lateness as the page's header has it, and the routes it's for (LineAtStop).
    late: Pair<KavLive.Lateness, Set<Int>>? = null, onOpen: (String?) -> Unit,
) {
    // What each stop's part (line.stop) is told of the line, as the page's other parts are.
    val first = routes.minOrNull()
    val pageAbout = { org.json.JSONObject().put("number", first?.let { net.rShort[it] } ?: org.json.JSONObject.NULL)
        .put("operator", first?.let { net.agencyOf(it) } ?: org.json.JSONObject.NULL) }
    // Rows glide to their places only as the stops themselves change: beside a card opening or closing they move with it, as one, never lagging over it.
    val glide = remember(keys) { mutableStateOf(true) }
    LaunchedEffect(keys) { delay(600); glide.value = false }
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxWidth(), state = state, contentPadding = PaddingValues(
        start = K.gap2, end = K.gap2, bottom = LocalBottomBarInset.current,
    )) {
        items(rows.size, key = { keys[it] }) { i ->
            val s = rows[i]
            val chosen = open == keys[i]
            val ends = i == 0 || i == rows.lastIndex
            val shade by seldomTint(if (chosen) K.plateStrong else K.plateStrong.copy(alpha = 0f), tween(220))
            val room by seldomSize(if (chosen) K.gap1 else 0.dp, spring(dampingRatio = 1f, stiffness = 500f))
            // Each stop is a part of its own (line.stop), told the line, the stop and its place on the way.
            KavPartRow("line.stop", keys[i], { pageAbout().put("stop", pageStopRef(s) ?: org.json.JSONObject.NULL).put("name", s.name)
                .put("index", i).put("count", rows.size) }, Modifier.animateItem(
                    fadeInSpec = tween(220, delayMillis = 60),
                    placementSpec = if (glide.value) spring(dampingRatio = 1f, stiffness = 500f, visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold) else null,
                    fadeOutSpec = tween(150),
                ),
            ) { m ->
            val head = remember { IntArray(1) }
            Column(m.onRail(rail, i, rows.lastIndex, tint, mode, shade, room, head).padding(vertical = room).clip(RoundedCornerShape(K.rTile))) {
                Row(
                    Modifier
                        .onSizeChanged { head[0] = it.height }
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(K.rTile))
                        .clickable {
                            onOpen(if (chosen) null else keys[i])
                            if (!chosen) scope.launch { state.glideTo(i) }
                        }
                        .padding(horizontal = K.gap3, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StopDot(rail, i, chosen, ends, tint) { n -> betweenStops(n, mode == Mode.BUS, s.name, rows.getOrNull(i + 1)?.name.orEmpty()) }
                    Spacer(Modifier.width(K.gap3))
                    Column(Modifier.weight(1f)) {
                        ChangingText(s.name) {
                            Text(
                                T.iso(it), fontSize = 16.sp, color = if (chosen || ends) K.text else K.muted,
                                fontWeight = if (chosen) FontWeight.Medium else null,
                            )
                        }
                        // Its town and, where the line only takes riders on or only lets them off there, that: under the
                        // name, which keeps the row's whole width. The town apart, so a Hebrew one doesn't turn the line round.
                        // A second line where a long town leaves the mark no room: the mark goes there whole, never cut.
                        val mark = onlyTag(s.only)?.replace(' ', '\u00a0')
                        val under = listOfNotNull(s.city.takeIf { it.isNotBlank() }?.let { "\u2068$it\u2069" }, mark).joinToString(" · ")
                        if (under.isNotEmpty()) ChangingText(under) { Text(it, style = K.type.subhead, maxLines = if (mark == null) 1 else 2) }
                    }
                }
                // Opens downwards from under the stop, so what's in it stays where it lands.
                Sometimes(
                    chosen,
                    enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top) + fadeIn(tween(200, delayMillis = 60)),
                    exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
                ) {
                    // Not where the way starts: a rider on board gets off at any stop after it that lets riders off.
                    val getOff = if (i > 0 && s.only and Net.NO_ALIGHTING == 0) { { onGetOff(rows, i) } } else null
                    LineAtStop(model, net, routes, s.week, last = i == rows.lastIndex, only = s.only, getOff = getOff, late = late) { model.openStation(s.week) }
                }
            }
            }
        }
    }
}

// A stop's dot on the line. said: what TalkBack hears of that many buses on their way from it to the next stop.
@Composable
private fun StopDot(rail: LineRail, i: Int, chosen: Boolean, ends: Boolean, tint: Color, said: (Int) -> String) {
    val buses by remember(rail, i) { derivedStateOf { rail.between(i) } }
    Box(
        Modifier.width(18.dp).then(if (buses > 0) Modifier.semantics { contentDescription = said(buses) } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        // Picked, the dot grows into a ring with the row, and back.
        val dot by seldomSize(if (chosen) 13.dp else 7.dp, spring(dampingRatio = 1f, stiffness = 500f))
        val ink by seldomTint(if (chosen) K.accent else if (ends) K.text else tint, tween(220))
        val hole = if (ends) dot - 7.dp else 3.dp + (dot - 7.dp) / 2
        Box(
            Modifier.size(dot).drawBehind { drawCircle(K.bg, size.minDimension / 2 + 2.dp.toPx()) }.clip(K.capsule).background(ink),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(hole.coerceAtLeast(0.dp)).clip(K.capsule).background(K.bg))
        }
    }
}

// The alert on a line, by its routes: the gravest of theirs, with the notices of all. Each is found by the ministry's name
// for the route in the list the phone keeps (RideAlerts), so nothing is asked about the line.
internal fun routesAlert(net: Net, routes: Collection<Int>): RideAlerts.Alert? =
    routes.mapNotNull { net.rLong.getOrNull(it) }.distinct()
        .mapNotNull { RideAlerts.of(Transit.LineInfo(0, "", -1, "", "", "", it)) }
        .filter { it.category >= 3 }.sortedByDescending { it.category }
        .fold<RideAlerts.Alert, RideAlerts.Alert?>(null) { all, a -> RideAlerts.combined(all, a) }

// A Hebrew prefix and a name that may be in either language (a stop's, as the stop names are set): straight onto a
// Latin one ("בIbn Gabirol"), with the mark before a Hebrew one, as before.
internal fun heJoin(prefix: String, name: String, mark: String = "-"): String = prefix + heMark(name, mark) + name

// The mark between a Hebrew prefix and that name: none before a Latin one.
internal fun heMark(name: String, mark: String = "-"): String =
    if (name.firstOrNull()?.let { it in 'A'..'Z' || it in 'a'..'z' } == true) "" else mark

// A line's page opened from a stop's board or a trip, on the Lines tab: an extension holding
// "line.open" goes first (ext/Actions.kt).
internal fun openTimetableLine(model: KavModel, route: Int, stop: Int) {
    if (!lineTaken(model, model.net?.rShort?.getOrNull(route), stop)) openTimetableLineOwn(model, route, stop)
}

internal fun openTimetableLineOwn(model: KavModel, route: Int, stop: Int) {
    model.rememberReturn(uk.noammm.kav.Tab.Lines)
    model.lineFocusStop = stop; model.lineRoute = route; model.tab = uk.noammm.kav.Tab.Lines
}

// The time, every second (or every so many ms), while its screen shows: a tab behind another, or Kav away, doesn't tick.
// Compose makes a screen again as its clock ticks even with the phone's screen off, so a clock that went on in the
// background had a trip's whole screen made every second in the rider's pocket.
@Composable
@android.annotation.SuppressLint("ProduceStateDoesNotAssignValue")
internal fun rememberNow(every: Long = 1000L): Long {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    return produceState(System.currentTimeMillis(), lifecycle, every) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            // Not again for a time just read: what works from it would be made twice as it opens.
            while (true) {
                val now = System.currentTimeMillis()
                if (now - value !in 0 until every) value = now
                delay(every - (now - value))
            }
        }
    }.value
}
