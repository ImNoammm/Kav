package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.noammm.kav.ext.Extensions
import uk.noammm.kav.ext.Outcome
import uk.noammm.kav.ext.RefTable
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Transit
import uk.noammm.kav.BusAt
import uk.noammm.kav.KavModel
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.RideAlerts
import uk.noammm.kav.data.TrainName
import uk.noammm.kav.data.TrainsToday
import uk.noammm.kav.data.departuresAt
import uk.noammm.kav.data.nearestStops
import uk.noammm.kav.data.searchStops
import uk.noammm.kav.data.LineAlert
import uk.noammm.kav.data.SavedStopNames
import uk.noammm.kav.data.stopKey
import uk.noammm.kav.data.stopOfKey
import uk.noammm.kav.data.toward
import uk.noammm.kav.data.ways
import uk.noammm.kav.hasLocationPermission
import uk.noammm.kav.requestLocationOnce
import uk.noammm.kav.toFollow

@Composable
fun StationsScreen(model: KavModel) {
    WithTimetable(model, { StopsHeader() }) { net -> StationsBody(model, net) }
}

@Composable
private fun StopsHeader() = KavPart("stops.header", Unit, { org.json.JSONObject() }) { ScreenHeader(T("Stops", "תחנות")) }

@Composable
private fun StationsBody(model: KavModel, net: Net) {
    val follow = rememberBackFollow()
    // Back from a stop to the stop it was opened from moves as any page going back does.
    val back = remember { booleanArrayOf(false) }
    LaunchedEffect(model.stationStop) { back[0] = false }
    PageBack(follow, model.stationStop >= 0, { model.under(uk.noammm.kav.Tab.Stations) }) { back[0] = true; model.backFromStation() }
    TabPage(model, uk.noammm.kav.Tab.Stations, model.stationStop >= 0)
    val list = remember(net) { stationListFor(net) }
    FollowedContent(
        targetState = model.stationStop, follow,
        modifier = Modifier.behindStatusBar().fillMaxSize(),
        transitionSpec = { if (targetState >= 0 && !back[0]) forward() else backward() },
        label = "station", stays = Staying({ it < 0 }),
    ) { stop ->
        // An extension's stop is a handle (RefTable): its own provider's board, never the timetable's.
        if (stop >= 0) PageRoom {
            if (RefTable.isHandle(stop)) ExtStopBoard(model, net, stop) { model.backFromStation() }
            else DepartureBoard(model, net, stop) { model.backFromStation() }
        }
        else Box(Modifier.padding(top = statusBarHeight())) { StationList(model, net, list) }
    }
}

// Kept while a stop's board is open, so coming back lands where the list was.
internal class StationListState {
    val scroll = LazyListState()
    var hits by mutableStateOf(emptyList<Int>())
    // The words the hits were found for.
    var hitsFor by mutableStateOf("")
    var near by mutableStateOf(emptyList<Pair<Int, Double>>())
    // Where near was found for.
    var nearFor by mutableStateOf<Pair<Double, Double>?>(null)
    // Where the stop-board providers' stops were added to near for: warmStops finds Kav's own early, without them.
    var nearExtFor: Pair<Double, Double>? = null
}

// Kept with its timetable, and Nearby found as soon as the timetable loads, so the list is there the moment Stops opens.
private var keptStations: Pair<Net, StationListState>? = null

private fun stationListFor(net: Net): StationListState =
    keptStations?.takeIf { it.first === net }?.second ?: StationListState().also { keptStations = net to it }

// Nearby on the Stops tab: as for a search, Kav's own first, the providers' added when they're known.
internal suspend fun nearby(
    list: StationListState, here: Pair<Double, Double>?,
    own: suspend (Pair<Double, Double>) -> List<Pair<Int, Double>>, providers: suspend (Pair<Double, Double>) -> List<Pair<Int, Double>>,
) {
    if (here == null) { list.near = emptyList(); list.nearFor = null; list.nearExtFor = null; return }
    // Kav's own may already be there for this place (warmStops, as the timetable loaded); the providers' are added once.
    if (list.nearFor != here) { list.near = own(here); list.nearFor = here }
    if (list.nearExtFor == here) return
    val mine = list.near
    val more = providers(here)
    if (list.nearFor != here) return
    if (more.isNotEmpty()) list.near = mine + more
    list.nearExtFor = here
}

suspend fun warmStops(net: Net, here: Pair<Double, Double>?) {
    if (here == null) return
    val list = stationListFor(net)
    if (list.nearFor == here) return
    val near = withContext(Dispatchers.Default) { net.nearestStops(here.first, here.second).also { l -> net.ways(l.map { it.first }) } }
    list.near = near; list.nearFor = here
    if (StopPhotos.enabled) withContext(Dispatchers.IO) { StopPhotos.fromDisk(near.take(PHOTOS_AHEAD).map { lookAt(net, it.first) }) }
}

// The nearest stops whose photos are read ahead: as many as a few flings pass.
private const val PHOTOS_AHEAD = 30

@Composable
private fun StationList(model: KavModel, net: Net, list: StationListState) {
    val listState = list.scroll
    // For the saved stops' lines a detour takes past them.
    FreshAlerts()
    TopOnTap(model, uk.noammm.kav.Tab.Stations) { listState.animateScrollToItem(0) }
    val ctx = LocalContext.current
    var q by model::stopQuery
    var locating by remember { mutableStateOf(false) }
    val ask = rememberLocationTap({ locating = true; requestLocationOnce(ctx, onFail = { locating = false }) { model.locate(it.first, it.second); locating = false } })
    var onMap by remember { mutableStateOf(false) }
    val under by underSearch(onMap)

    // The stops saved, and those with line alerts, each with its next departures, live where they can be.
    val yours = remember(net, model.savedStops, model.lineAlerts) {
        (model.savedStops + model.lineAlerts.map { it.stop }).distinct().map { net.stopOfKey(it) }.filter { it >= 0 }.distinct()
    }
    // The saved stops in the rider's own order, which they can change by dragging a row's handle (or by TalkBack's Move
    // up and Move down) in Edit, where a tap on a row names it. Only Kav's saved stops move and take a name; a stop with
    // only a line alert stays after them, and an extension's stop keeps its place in the saved list.
    var arranging by remember { mutableStateOf(false) }
    // The saved stop being named, by its key.
    var naming by remember { mutableStateOf<String?>(null) }
    BackHandler(arranging) { arranging = false }
    val ownSaved = remember(net, model.savedStops) { model.savedStops.filter { net.stopOfKey(it) >= 0 } }
    fun saveOrder(order: List<String>) {
        val next = order.iterator()
        model.saveStops(ctx, model.savedStops.map { if (net.stopOfKey(it) >= 0 && next.hasNext()) next.next() else it })
    }
    val arrange = rememberArranging(ownSaved, ::saveOrder)
    val sorted = arrange.order
    val arranged = remember(sorted, yours) {
        val own = sorted.map { it to net.stopOfKey(it) }
        own + yours.filter { s -> own.none { it.second == s } }.map { null to it }
    }
    // Extensions' saved stops, after Kav's, their providers' stop lists asked off the main thread (known then counts up).
    val yoursExt = remember(model.savedStops) { model.savedStops.mapNotNull { Extensions.savedHandle(it) } }
    var known by remember { mutableIntStateOf(0) }
    LaunchedEffect(yoursExt) {
        if (yoursExt.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) { yoursExt.forEach { runCatching { Extensions.stopOf(it) } } }
        known++
    }
    var t0 by remember { mutableIntStateOf(nowSec()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                t0 = nowSec()
                delay(30_000)
            }
        }
    }
    // As on a stop's board, the rows' clock moves on with the live times asked for it.
    var shownAt by remember { mutableIntStateOf(t0) }
    // Shown only while nothing is searched for.
    val listing = q.isBlank()

    var hits by list::hits
    var hitsFor by list::hitsFor
    LaunchedEffect(net, q) {
        // Kav's own stops first, shown at once; then the stops of the timetable providers the rider has on, added when
        // they're known, so a provider starting never holds up Kav's own list.
        val own = withContext(Dispatchers.Default) {
            // A saved stop the rider named is found by that name too, first.
            val named = SavedStopNames.matching(model.stopNames, model.savedStops, q).map { net.stopOfKey(it) }.filter { it >= 0 }
            (named + net.searchStops(q).filter { it !in named }).also { net.ways(it) }
        }
        if (own.isNotEmpty() || !uk.noammm.kav.ext.Hooks.armed) { hits = own; hitsFor = q }
        val more = withContext(Dispatchers.IO) { runCatching { Extensions.searchStops(q) }.getOrDefault(emptyList()) }
        hits = own + more
        hitsFor = q
    }
    val here = heldWhileHidden { model.here }
    var near by list::near
    LaunchedEffect(net, here) {
        nearby(list, here,
            own = { withContext(Dispatchers.Default) { net.nearestStops(it.first, it.second).also { l -> net.ways(l.map { it.first }) } } },
            providers = { withContext(Dispatchers.IO) { runCatching { Extensions.nearStops(it.first, it.second) }.getOrDefault(emptyList()) } })
    }
    // Nearby, a stop's town is named only where it isn't the nearest town's.
    val homeTown = near.firstNotNullOfOrNull { if (RefTable.isHandle(it.first)) null else net.cityName(it.first).ifBlank { null } }
    // Which way each of the stops that share a name goes, worked out as each list was found.
    val hitWays = remember(net, hits, uk.noammm.kav.data.StopNames.said) { net.ways(hits) }
    val nearWays = remember(net, near, uk.noammm.kav.data.StopNames.said) { net.ways(near.map { it.first }) }
    val savedWays = remember(net, yours, uk.noammm.kav.data.StopNames.said) { net.ways(yours) }
    // A saved stop nearby is on its own card, with how far it is, and not in Nearby again.
    val others = remember(near, yours, yoursExt) { near.filter { it.first !in yours && it.first !in yoursExt } }
    // With them the first ones nearby: a stop opened from there has its live times and its buses at once, instead of the timetable's
    // rows changing places as they come.
    val ahead = remember(others) { others.map { it.first }.filterNot(RefTable::isHandle).take(NEAR_AHEAD) }
    LaunchedEffect(yours, ahead, t0, listing, KavLive.origin) {
        if (!listing || yours.isEmpty() && ahead.isEmpty()) return@LaunchedEffect
        lifecycle.untilShown()
        movingOn({ shownAt = t0 }) {
            // From Kav's server, one question for them all.
            val board = runCatching {
                withContext(Dispatchers.IO) {
                    KavLive.stops((yours + ahead).map { net.code.getOrElse(it) { 0 } }.filter { it > 0 }.distinct().take(KavLive.STOPS_MAX))
                }
            }.getOrNull()
            if (board != null) {
                for (s in yours + ahead.take((KavLive.STOPS_MAX - yours.size).coerceAtLeast(0))) stopLive(net, s, board)
            }
        }
    }
    Column(Modifier.fillMaxSize().graphicsLayer { alpha = under }) {
        StopsHeader()
        Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(
            start = K.gap4, end = K.gap4, bottom = LocalBottomBarInset.current + K.gap4,
        )) {
            item(key = "search") {
                // The search as Home's, then the map on its own card under it.
                KavPart("stops.search", q, { org.json.JSONObject().put("query", q) }) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(K.gap3)) {
                        KavField(q, { q = it }, T("Search stops", "חיפוש תחנות"), Modifier.fillMaxWidth(), search = true, floating = true)
                        Box(Modifier.fillMaxWidth().panel(K.rCard)) { SelectOnMapRow { onMap = true } }
                    }
                }
            }
            // Every row comes, goes and moves with a fade and a glide: hits as the name is typed, stops as you move.
            if (q.isNotBlank()) {
                // Nothing found is said once the search for these words is done, not for a moment while it runs.
                if (hits.isEmpty() && hitsFor == q) item(key = "no-hits") {
                    NoteCard(T("No stop by that name or code.", "אין תחנה בשם או במספר הזה."), listMotion(quick = true).padding(vertical = K.gap4))
                } else if (hits.isNotEmpty()) item(key = "hits-gap") { Spacer(listMotion(quick = true).height(K.gap2)) }
                itemsIndexed(hits, key = { _, s -> s }) { i, s ->
                    Box(listMotion(quick = true)) { KavPart("stops.row", s, { stopArgs(net, s).put("list", "search") }) {
                        if (RefTable.isHandle(s)) ExtStopListRow(s, null, first = i == 0, last = i == hits.lastIndex) { if (!stopTaken(model, s)) model.stationStop = s }
                        else StopListRow(net, s, null, town = true, first = i == 0, last = i == hits.lastIndex, given = model.stopNames[net.stopKey(s)], way = hitWays[s]) { if (!stopTaken(model, s)) model.stationStop = s }
                    } }
                }
            } else {
                if (yours.isNotEmpty() || yoursExt.isNotEmpty()) {
                    item(key = "saved") {
                        SectionHeader(T("Saved", "שמורות"), listMotion(quick = true),
                            action = if (ownSaved.isNotEmpty()) (if (arranging) T("Done", "סיום") else T("Edit", "עריכה")) else null,
                            onAction = { arranging = !arranging })
                    }
                    if (arranging) itemsIndexed(arranged, key = { _, (_, s) -> "arrange-$s" }) { i, (k, s) ->
                        val lift = arrange.lift(k)
                        val given = k?.let { model.stopNames[it] }
                        val name = given ?: net.stopName(s)
                        Box(listMotion(quick = true, glide = k == null || arrange.held != k).arranged(arrange, k, lift)) {
                            ListRow(
                                T.iso(name), Modifier.groupItem(i == 0, i == arranged.lastIndex, inset = RowInset)
                                    .background(K.surfaceRaised.copy(alpha = lift))
                                    .then(if (k == null) Modifier else Modifier.semantics { onClick(T("Name", "מתן שם"), null) }),
                                subtitle = ownDetail(net, s, given, way = savedWays[s]).ifBlank { null },
                                leading = { StationThumb(net, s) },
                                trailing = if (k == null) null else ({
                                    Icon(Icons.Rounded.Edit, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp))
                                    // A tap on the handle, short of a drag, doesn't name the row, and TalkBack keeps the handle
                                    // apart from the row, with its own Move up and Move down.
                                    if (ownSaved.size > 1) Box(Modifier.semantics(mergeDescendants = true) {}.pointerInput(Unit) { detectTapGestures { } }) {
                                        ArrangeHandle(arrange, k, name)
                                    }
                                }),
                                onClick = k?.let { { naming = it } },
                                chevron = false,
                                // Beside the handle a stop's long name takes a second line rather than being cut, as does
                                // its own name under the one the rider gave it.
                                titleMaxLines = 2,
                                subtitleMaxLines = if (given != null || s in savedWays) 2 else 1,
                            )
                        }
                    }
                    else itemsIndexed(yours, key = { _, s -> "saved-$s" }) { i, s ->
                        Box(listMotion(quick = true).padding(top = if (i == 0) 0.dp else K.gap3)) { KavPart("stops.row", s, { stopArgs(net, s).put("list", "saved") }) {
                            SavedStopCard(
                                net, s, model.stopNames[net.stopKey(s)], remember(net, KavLive.origin, StopsSaid.last(s), shownAt) { StopsSaid.of(net, s) }, shownAt, model.lineAlerts.filter { it.stop == net.stopKey(s) },
                                distance = here?.let { metres(it.first, it.second, net.lat[s], net.lon[s]) }?.takeIf { it < 2500 }?.let(::distanceLabel), way = savedWays[s],
                            ) { if (!stopTaken(model, s)) model.stationStop = s }
                        } }
                    }
                    itemsIndexed(yoursExt, key = { _, s -> "saved-x-$s" }) { i, s ->
                        Box(listMotion(quick = true).padding(top = if (i == 0 && yours.isNotEmpty()) K.gap3 else 0.dp)) {
                            key(known) { ExtStopListRow(s, null, first = i == 0, last = i == yoursExt.lastIndex) { if (!stopTaken(model, s)) model.stationStop = s } }
                        }
                    }
                }
                if (others.isNotEmpty() || near.isEmpty()) item(key = "nearby") { SectionHeader(T("Nearby", "בקרבת מקום"), listMotion(quick = true)) }
                when {
                    here == null -> item(key = "where") {
                        Column(listMotion(quick = true)) {
                            NoteCard(T("Kav doesn't know where you are yet.", "Kav עדיין לא יודעת איפה אתם."))
                            Spacer(Modifier.height(K.gap3))
                            KavButton(
                                T("Use my location", "שימוש במיקום שלי"), style = ButtonStyle.Secondary, busy = locating,
                                onClick = {
                                    if (hasLocationPermission(ctx)) {
                                        locating = true
                                        requestLocationOnce(ctx, onFail = { locating = false }) { model.locate(it.first, it.second); locating = false }
                                    } else {
                                        ask()
                                    }
                                },
                            )
                        }
                    }
                    // Said once Nearby is found for here, not for a moment before.
                    near.isEmpty() -> if (list.nearFor == here) item(key = "none-near") {
                        NoteCard(
                            T("No stops within 2.5 km of you.", "אין תחנות במרחק של 2.5 ק״מ מכם."),
                            listMotion(quick = true).padding(vertical = K.gap2),
                        )
                    }
                    else -> itemsIndexed(others, key = { _, it -> it.first }) { i, (s, d) ->
                        Box(listMotion(quick = true)) { KavPart("stops.row", s, { stopArgs(net, s).put("list", "nearby").put("metres", Math.round(d)) }) {
                            if (RefTable.isHandle(s)) ExtStopListRow(s, distanceLabel(d), first = i == 0, last = i == others.lastIndex) { if (!stopTaken(model, s)) model.stationStop = s }
                            else StopListRow(net, s, distanceLabel(d), town = net.cityName(s) != homeTown, first = i == 0, last = i == others.lastIndex, way = nearWays[s]) {
                                if (!stopTaken(model, s)) model.stationStop = s
                            }
                        } }
                    }
                }
            }
        }
        ScrollEdge(listState.canScrollBackward)
        }
    }
    TabPage(model, uk.noammm.kav.Tab.Stations, onMap)
    PageRoom { StopMapPicker(
        onMap, net, model.here,
        onPick = {}, onDismiss = { onMap = false },
        onLocate = { model.locate(it.first, it.second) },
        onStop = { s -> onMap = false; if (!stopTaken(model, s)) model.stationStop = s },
    ) }
    naming?.let { k ->
        StopNameEditor(net.stopName(net.stopOfKey(k)), model.stopNames[k], onSave = { model.nameStop(ctx, k, it); naming = null }) { naming = null }
    }
}

// Naming a saved stop, as a favorite place is named: the stop's own name over the field. An empty name takes the name
// away.
@Composable
private fun StopNameEditor(stopName: String, given: String?, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(given.orEmpty()) }
    StartDialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().panel(K.rCard, solid = true).padding(K.gap5),
            verticalArrangement = Arrangement.spacedBy(K.gap4),
        ) {
            Text(stopName, style = K.type.title)
            KavField(name, { name = SavedStopNames.limit(it) }, T("Name", "שם"), autoFocus = true, ime = ImeAction.Done, onIme = { onSave(name) })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                Spacer(Modifier.weight(1f))
                KavButton(T("Cancel", "ביטול"), onDismiss, Modifier.heightIn(min = 52.dp), style = ButtonStyle.Secondary)
                KavButton(T("Save", "שמירה"), { onSave(name) })
            }
        }
    }
}

// The line under a stop's name, with the stop's own name first where the rider gave it one of theirs, then which way it
// goes where another stop of the list has its name (Net.ways).
private fun ownDetail(net: Net, stop: Int, given: String?, town: Boolean = true, way: String? = null): String =
    listOfNotNull(given?.let { T.iso(net.stopName(stop)) }, way?.let(::toward), stopDetail(net, stop, town)).filter { it.isNotBlank() }.joinToString(" · ")

// A stop's page: the stop, the stops around it and its buses on the map, and on the sheet its name, what can be done with
// it and its board.
@Composable
private fun DepartureBoard(model: KavModel, net: Net, stop: Int, onBack: () -> Unit) {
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
    // The clock the rows are drawn at moves on with the live times asked for it, so each refresh lands at once: ahead of
    // them, a bus due now would leave the board and come back with them.
    var shownAt by remember(stop) { mutableIntStateOf(t0) }
    LaunchedEffect(stop, t0, KavLive.origin) {
        movingOn({ shownAt = t0 }) {
            // Live's card had asked for it: the page opens on the same times while it asks again.
            if (said.at == 0L) KavLive.stopSaid(net.code[stop])?.let { stopLive(net, stop, it) }
            stopLive(net, stop)?.let { (l, t) -> said = StopSaid(l, t, upSec()) }
        }
    }
    // The list asked for it before the page did, and its answer came as the page was opening.
    val listed = StopsSaid.last(stop)
    LaunchedEffect(listed) { if (said.at == 0L && listed != null) said = StopsSaid.of(net, stop) }
    val kept = remember(said, shownAt) { said.aged() }
    val live = kept.live
    // At a train station, what the live source says of the timetable's trains today: where some end early. The
    // ministry's answers can leave out a train that runs, so Kav's own server never says one doesn't.
    val trains = kept.trains
    val groups = remember(stop, shownAt, live, trains) { stopLines(net, stop, shownAt, live, trains) }

    var alerting by remember(stop) { mutableStateOf(false) }
    // The lines' own alerts, which mark their rows.
    FreshAlerts()
    // What the stop's parts are told (ExtParts.kt): which stop this is.
    val about = { stopArgs(net, stop) }
    val clock = rememberDayClock()
    val lines = remember(groups, T.said) { groups.map { boardGroup(net, stop, it, trains, shownAt, clock) } }
    // The bus tapped on the map, by its key.
    var tapped by remember(stop) { mutableStateOf<String?>(null) }
    val boardState = androidx.compose.foundation.lazy.rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        StopPage(
            model, net, stop, net.lat[stop] to net.lon[stop], onBack,
            buses = remember(groups) { comingBuses(net, groups, SHOWN_TIMES) }, tapped, { tapped = it }, boardState,
            top = {
                StopHeader(rememberPart("stop.header", stop, about), {
                    StopGlyphOrPhoto(net, stop, null, thumb = 56.dp, kind = stopMode(net, stop))
                }, T.iso(net.stopName(stop)), ownDetail(net, stop, null, way = rememberWay(net, stop))) {
                    StopActions(model, net, stop, about) { alerting = true }
                }
                TappedBus(net, tapped?.let { k -> lines.firstNotNullOfOrNull { g -> g.shown.firstOrNull { it.bus?.key == k } } }) {
                    openTimetableLine(model, it.route, stop)
                }
                // The board's notes fade from one to the next, and open and close in their place.
                BoardNote(if (groups.isEmpty()) T("Nothing more today or tomorrow.", "אין עוד יציאות היום או מחר.") else null)
            },
        ) { modifier, bottom ->
            StillUnderFinger(Triple(groups, lines, shownAt), { (_, lines) -> lines.map { it.key } }) { (groups, lines, shownAt), still ->
                BoardRows(model, net, stop, groups, lines, clock, shownAt, about, boardState, modifier.then(still), bottom)
            }
        }
        // Kav's own opening of the stop's line alerts, for an extension's Kav.kavAction while this board is open.
        SideEffect { uk.noammm.kav.ext.Actions.own("stop.alerts.open") { _, _ -> alerting = true } }
        if (alerting) AlertSheet(model, net, stop) { alerting = false }
    }
}

// What a stop's page is made of, Kav's own or an extension's: the map behind it and the sheet with what names the stop
// (top) over its board. at: where the stop is; null when nobody said, for a page with no map.
@Composable
private fun StopPage(
    model: KavModel, net: Net, stop: Int, at: Pair<Double, Double>?, onBack: () -> Unit,
    buses: List<ComingBus>, tapped: String?, onTapped: (String?) -> Unit, boardState: LazyListState,
    top: @Composable MapSheet.() -> Unit,
    // Its board has come, for one that's asked for.
    known: Boolean = true,
    board: @Composable (Modifier, Dp) -> Unit,
) {
    val sheet = rememberMapSheet(stop, "stop $stop")
    // The rider's location and compass while the map is open, as for a line's.
    DisposableEffect(Unit) { model.stopMaps++; onDispose { model.stopMaps-- } }
    // Down from its top, the sheet shows the stop and its soonest lines again, wherever its board was scrolled to;
    // so it does when the phone is turned upright again, from the panel beside the map.
    LaunchedEffect(sheet.at, LocalConfiguration.current.orientation) {
        if (sheet.at == SheetAt.FULL) return@LaunchedEffect
        if (boardState.canScrollBackward) launch { boardState.animateScrollToItem(0) }
        if (sheet.scroll.value > 0) sheet.scroll.animateScrollTo(0, spring(dampingRatio = 1f, stiffness = 500f))
    }
    val place = at?.takeIf { it.first.isFinite() && it.second.isFinite() && it.first != 0.0 }
    MapPage(
        sheet,
        map = if (place == null) null else ({ modifier, room ->
            StopMap(
                net, stop, place, buses, modifier, room, model.here?.takeIf { model.hereFresh }, model.heading,
                onStop = { model.openStation(it) },
                onBus = {
                    onTapped(it.takeIf { it != tapped })
                    if (it != null && sheet.at == SheetAt.LOW) sheet.to(SheetAt.REST)
                },
            )
        }),
        header = { MapPageHeader(if (place == null) T("Departures", "יציאות") else null, onBack) {} },
        // The stop, its actions and its next two lines.
        least = 330.dp * LocalDensity.current.fontScale,
        known = known,
    ) { room ->
        Column(with(sheet) { Modifier.lead() }) { sheet.top() }
        board(Modifier.fillMaxWidth().heightIn(max = room).nestedScroll(sheet.leadFirst), LocalBottomBarInset.current + K.gap4)
    }
}

// What names the stop, all the sheet shows at its lowest, over what can be done with it. An extension's views around it
// are part of what names it.
@Composable
private fun MapSheet.StopHeader(part: PartViews?, photo: @Composable () -> Unit, name: String, detail: String, actions: @Composable () -> Unit) {
    val peek = Modifier.peek()
    Column(if (part == null) Modifier else peek) {
        KavPart(part, inset = K.gap4) {
            Column(Modifier.padding(horizontal = K.gap4)) {
                Row((if (part == null) peek else Modifier).padding(bottom = K.gap3), verticalAlignment = Alignment.CenterVertically) {
                    photo()
                    Spacer(Modifier.width(K.gap3))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(name, Modifier.semantics { heading() }, style = K.type.headline)
                        if (detail.isNotEmpty()) Text(detail, style = K.type.subhead)
                    }
                }
                actions()
            }
        }
    }
    Spacer(Modifier.height(K.gap3))
}

// Which way the stop goes, where one across the road has its name.
@Composable
private fun rememberWay(net: Net, stop: Int): String? = remember(net, stop, uk.noammm.kav.data.StopNames.said) {
    net.ways(net.nearestStops(net.lat[stop], net.lon[stop], radius = SAME_NAME_M).map { it.first }.filter { net.name[it] == net.name[stop] })[stop]
}

private const val SAME_NAME_M = 400.0
// How many of the stops nearby are asked about ahead.
private const val NEAR_AHEAD = 6

@Composable
private fun StopActions(model: KavModel, net: Net, stop: Int, about: () -> org.json.JSONObject, onAlerts: () -> Unit) = ActionStrip {
    ActionTile(T("From here", "מכאן"), T("Plan a trip from this stop", "תכנון נסיעה מהתחנה הזו"), onClick = {
        planFromStop(model, stop, placeOf(net, stop), "from")
    }) { ink, _ -> fromHereGlyph(ink) }
    ActionDivider()
    ActionTile(T("To here", "לכאן"), T("Plan a trip to this stop", "תכנון נסיעה לתחנה הזו"), onClick = {
        planFromStop(model, stop, placeOf(net, stop), "to")
    }) { ink, _ -> toHereGlyph(ink) }
    ActionDivider()
    val ctx = LocalContext.current
    val key = net.stopKey(stop)
    val saved = key in model.savedStops
    SaveTile(saved) { model.saveStops(ctx, if (saved) model.savedStops - key else model.savedStops + key) }
    val alerts = model.lineAlerts.count { it.stop == key }
    // Alerts go by line number, or at a train station by where the trains end; a stop nothing leaves has none.
    if (alerts > 0 || remember(stop) { alertable(net, stop) }) {
        ActionDivider()
        ActionTile(
            if (alerts > 0) T("Alerts", "התראות") else T("Alert", "התראה"),
            if (alerts > 0) T.count(
                alerts, "1 line alert at this stop", "התראת קו אחת בתחנה הזו",
                "line alerts at this stop", "התראות קווים בתחנה הזו",
            ) else T("Get line alerts at this stop", "התראות על קווים בתחנה הזו"),
            lit = alerts > 0, badge = alerts,
            onClick = { if (!uk.noammm.kav.ext.Actions.take(ctx, "stop.alerts.open") { about() }) onAlerts() },
        ) { ink, fill -> bellGlyph(ink, fill) }
    }
}

@Composable
private fun BoardNote(note: String?) = androidx.compose.animation.AnimatedContent(note, transitionSpec = { inPlace() }, label = "boardNote") { said ->
    if (said != null) NoteCard(said, Modifier.padding(horizontal = K.gap4, vertical = K.gap2))
}

// The bus tapped on the map: its line and its time as its row has them, and how long ago it said where it is.
@Composable
private fun TappedBus(net: Net, line: BoardLine?, onOpen: (BoardLine) -> Unit) = androidx.compose.animation.AnimatedVisibility(
    line != null, enter = unfold, exit = fold,
) {
    var kept by remember { mutableStateOf(line) }
    if (line != null) kept = line
    kept?.let { l ->
        val skipped by remember(net, l) { derivedStateOf { l.skips(net, midnightSec()) } }
        val under = goesUnder(net, l)
        val rest: @Composable () -> Unit = {
            NotHere(skipped)
            l.bus?.let { BusSeen(it) }
        }
        Column(
            Modifier.padding(horizontal = K.gap4).padding(bottom = K.gap3).fillMaxWidth().panel(K.rCard)
                .then(if (l.opens) Modifier.clickable(onClickLabel = T("Show the line", "הצגת הקו")) { onOpen(l) } else Modifier)
                .padding(horizontal = K.gap4, vertical = K.gap3),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
                LineBadge(net, l.route, Modifier.alignByBaseline(), label = l.label, type = l.type, agency = l.agency)
                Column(Modifier.weight(1f).alignByBaseline()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
                        Text(if (under) "" else l.to.slashBreaks, style = K.type.body, modifier = Modifier.weight(1f).alignByBaseline())
                        BoardTime(l, l.time, K.type.body.tabular, 12.dp, Modifier.alignByBaseline(), Arrangement.End, skipped)
                    }
                    if (!under) rest()
                }
            }
            if (under) {
                Text(l.to.slashBreaks, style = K.type.body, modifier = Modifier.padding(top = K.gap1))
                rest()
            }
        }
    }
}

// As a line's page says it of a bus tapped there, counted by the second.
@Composable
private fun BusSeen(bus: LiveAt) {
    val now = rememberNow() / 1000
    val at = bus.spot?.let { KavLive.latest(bus.key, it).at } ?: return
    val (headline, ink) = locationHeadline(at, now)
    LiveText(headline, style = K.type.subhead.tabular, color = ink)
}

// Rows a tap never finds another one in: with a finger on them they stay as they are, and what came in meanwhile shows once it
// lifts. While they go to new places (order) they take no taps. A stop's first live times come a second or more after its
// page, just as a finger goes for a line.
@Composable
internal fun <T> StillUnderFinger(now: T, order: (T) -> Any, rows: @Composable (T, Modifier) -> Unit) {
    // Never read as this is composed, or every touch, a scroll's too, would have all the rows made again.
    val down = remember { mutableStateOf(false) }
    val held = remember { mutableStateOf(now) }
    val free = Snapshot.withoutReadObservation { !down.value }
    val shown = if (free) now else held.value
    if (free) SideEffect { held.value = now }
    else LaunchedEffect(now) { snapshotFlow { down.value }.first { !it }; held.value = now }
    val places = order(shown)
    val last = remember { arrayOf(places) }
    val moving = remember { longArrayOf(0) }
    if (last[0] != places) { last[0] = places; moving[0] = android.os.SystemClock.uptimeMillis() + ROWS_MOVE_MS }
    val touch = remember {
        Modifier.noTaps { android.os.SystemClock.uptimeMillis() < moving[0] }.pointerInput(Unit) {
            awaitPointerEventScope {
                try { while (true) down.value = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed } } finally { down.value = false }
            }
        }
    }
    rows(shown, touch)
}

// About as long as listMotion's glide takes.
private const val ROWS_MOVE_MS = 300L

// The board: a row for each line, and what extensions put around them.
@Composable
private fun BoardRows(
    model: KavModel, net: Net, stop: Int, groups: List<LineBoard>, lines: List<BoardGroup>, clock: State<Int>, shownAt: Int,
    about: () -> org.json.JSONObject, boardState: LazyListState, modifier: Modifier, bottom: Dp,
) {
    val code = net.code.getOrElse(stop) { 0 }
    // The midnight the rows' times count from, for what their parts are told.
    val base = remember(shownAt) { System.currentTimeMillis().let { it / 1000 - secOfDay(it) } }
    val columns = boardColumns(net, lines)
    // Each line keeps its row as the live times come: one whose bus gets nearer than another's glides to its new place,
    // one with nothing more fades out as the rest move up, and one that's new fades in.
    val keys = remember(lines) { lines.map { it.key } }
    val unfolded = rememberUnfolded(stop)
    // At the top, the board stays there as lines come in above its first row, so the soonest are always in
    // view; a list keyed by line would otherwise keep that row first and push the new ones off the top. "At the
    // top" can't be read off the list's first index alone: the item before the rows (the extensions' slot) is empty
    // for most riders, the list then counts the first row as its first visible item, and the board followed that
    // row down when its live time came in half an hour later. So also: the first item in view is the one the rows
    // began with (shownLead), with nothing of it scrolled off.
    val board = rememberPart("stop.board", stop, about)
    val shownKeys = remember { arrayOfNulls<List<String>>(1) }
    val shownLead = remember { arrayOfNulls<String>(1) }
    SideEffect {
        val atTop = boardState.firstVisibleItemScrollOffset == 0 && (boardState.firstVisibleItemIndex == 0 ||
            boardState.layoutInfo.visibleItemsInfo.firstOrNull()?.key.let { it != null && it == shownLead[0] })
        if (shownKeys[0] != keys && atTop) boardState.requestScrollToItem(0)
        shownKeys[0] = keys
        shownLead[0] = when {
            lines.isEmpty() -> null
            lines[0].tomorrow -> "tomorrow"
            else -> keys[0]
        }
    }
    LazyColumn(modifier, state = boardState, contentPadding = PaddingValues(start = K.gap1, end = K.gap1, bottom = bottom)) {
        // Keep extension controls above a departure list that can run into tomorrow.
        if (code > 0) item(key = "ext-slots") { StopSlots(model, "il.mot/gtfs/stop/$code", net.stopName(stop)) }
        // Extensions' views on the board (stop.board), after API 3's cards; Kav's rows unless one replaces them.
        partRows(board, "before")
        partRows(board, "replace")
        if (board?.replaced == null) lines.forEachIndexed { i, g ->
            if (g.tomorrow && (i == 0 || !lines[i - 1].tomorrow)) item(key = "tomorrow") {
                TomorrowLabel(Modifier.animateItem(boardFadeIn, unfolded.glide, boardFadeOut))
            }
            item(key = keys[i]) {
                val rows = groups[i].rows
                // Each line's row is a part of its own (stop.departure), told the stop, the line's next departure and
                // the two shown after it.
                KavPartRow("stop.departure", g.shown.map { it.key to it.live }, { departureArgs(net, stop, g.shown, rows, base) },
                    Modifier.animateItem(boardFadeIn, unfolded.glide, boardFadeOut)) { m ->
                    val routes = g.shown.map { it.route }.distinct()
                    val alert by remember(net, routes) { derivedStateOf { routesAlert(net, routes) } }
                    val named by remember(net, g, base) { derivedStateOf { alert?.let { namesStop(it, code, base + g.next.due) } == true } }
                    val skips by rememberSkips(net, g, base)
                    // The line's next departure, or the one of its next few that is followed already.
                    val follow by remember(net, model, rows, base) {
                        val buses = rows.take(FOLLOWED_AMONG).map { it.bus(base) }
                        derivedStateOf { toFollow(net, buses, model.activeJourney, base + clock.value) { skipsStop(net, net.tripRoute[net.tripOf(it.st)], stop, it.due) } }
                    }
                    // A detour that leaves this stop as it is stays off its board: in a big city nearly every line has one.
                    BoardLineRow(model, net, g, columns, unfolded, m, alert?.takeIf { it.category >= 4 || named }, skips, { it.skips(net, base) }, follow) {
                        // The line itself, open at this stop, as the Lines tab shows it.
                        openTimetableLine(model, g.next.route, stop)
                    }
                }
            }
        }
        partRows(board, "after")
    }
}

@Composable
private fun TomorrowLabel(modifier: Modifier) =
    Text(T("Tomorrow", "מחר"), style = K.type.caption, modifier = modifier.padding(start = K.gap3, end = K.gap3, top = K.gap4, bottom = K.gap1))

// An extension's stop: its own provider's times, and
// only its provider's, in Kav's own board rows, every 30 seconds while it's open, with whose they are said at the top.
// Its provider is the only one asked for its times; nothing about it goes to Kav's server, Google or anyone else.
@Composable
private fun ExtStopBoard(model: KavModel, net: Net, stop: Int, onBack: () -> Unit) {
    var t0 by remember(stop) { mutableIntStateOf(nowSec()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(stop, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { t0 = nowSec(); delay(30_000) }
        }
    }
    val ns = remember(stop) { RefTable.ref(stop)?.namespace }
    var entry by remember(stop) { mutableStateOf(Extensions.knownStop(stop)?.second) }
    var lines by remember(stop) { mutableStateOf<Map<String, uk.noammm.kav.ext.LineEntry>>(emptyMap()) }
    var answer by remember(stop) { mutableStateOf<Outcome<List<uk.noammm.kav.ext.BoardDeparture>>?>(null) }
    var shownAt by remember(stop) { mutableIntStateOf(t0) }
    var midnight by remember(stop) { mutableStateOf(0L) }
    LaunchedEffect(stop, t0) {
        val nowMs = System.currentTimeMillis()
        val got = withContext(Dispatchers.IO) {
            val e = Extensions.stopOf(stop)?.second
            val cat = ns?.let { Extensions.catalogue(it) }
            Triple(e, cat?.lines.orEmpty(), Extensions.departures(stop, nowMs / 1000 - 60, 60) ?: Outcome.Unavailable)
        }
        got.first?.let { entry = it }
        lines = got.second; answer = got.third
        midnight = nowMs / 1000 - secOfDay(nowMs); shownAt = t0
    }
    val name = ns?.let { Extensions.nameOf(it) }.orEmpty()
    val e = entry
    val a = answer
    val clock = rememberDayClock()
    val rows = remember(a, lines, shownAt, T.said) {
        // Each departure's time, and its line as said by the clock.
        val departures = ((a as? Outcome.Ok)?.value.orEmpty()).mapNotNull { d ->
            val at = if (d.estimatedS > 0) d.estimatedS else d.scheduledS
            val shown = (at - midnight).toInt()
            if (shown < shownAt - 60) return@mapNotNull null
            val line = lines[d.route]
            shown to { now: Int ->
                val soon = countdown(shown, shownAt, now)
                BoardLine(
                    -1, line?.number?.ifEmpty { null } ?: d.route.take(6), line?.mode ?: e?.mode ?: 3, -1,
                    d.headsign.ifEmpty { line?.name.orEmpty() }, d.platform, soon ?: hhmm(shown),
                    if (d.estimatedS > 0) uk.noammm.kav.data.Transit.Departure(-1, d.scheduledS, rtUtc = d.estimatedS, givenUtc = System.currentTimeMillis() / 1000) else null,
                    tomorrow = soon == null && shown >= 86_400, opens = false, key = "x:${d.route}:${d.trip}:${d.scheduledS}", clock = hhmm(shown),
                )
            }
        }
        // A row for each line and destination, as on Kav's own board.
        departures.sortedBy { it.first }.groupBy { (_, said) -> said(shownAt).let { stopLineKey(it.label.orEmpty(), it.type, it.to) } }.map { (key, all) ->
            BoardGroup(key, all.take(SHOWN_TIMES).map { it.first }, all.drop(SHOWN_TIMES).map { it.second(shownAt).key }, all.size > SHOWN_TIMES, shownAt, clock) { later, now ->
                (if (later) all.drop(SHOWN_TIMES) else all.take(SHOWN_TIMES)).map { it.second(now) }
            }
        }
    }
    val boardState = androidx.compose.foundation.lazy.rememberLazyListState()
    StopPage(
        model, net, stop, e?.let { it.lat to it.lon }, onBack, emptyList(), null, {}, boardState,
        top = {
            StopHeader(null, { StopGlyphOrPhoto(null, thumb = 56.dp, kind = modeOf(e?.mode ?: 3), photo = null) },
                e?.name ?: T("Stop", "תחנה"), e?.code?.takeIf { it.isNotEmpty() }?.let { T.ltr(it) }.orEmpty()) {
                val ctx = LocalContext.current
                ActionStrip {
                    val place = e?.let { uk.noammm.kav.data.Transit.Place(name = it.name, detail = "", lat = it.lat, lon = it.lon) }
                    ActionTile(T("From here", "מכאן"), T("Plan a trip from this stop", "תכנון נסיעה מהתחנה הזו"), onClick = {
                        if (place != null) planFromStop(model, stop, place, "from")
                    }) { ink, _ -> fromHereGlyph(ink) }
                    ActionDivider()
                    ActionTile(T("To here", "לכאן"), T("Plan a trip to this stop", "תכנון נסיעה לתחנה הזו"), onClick = {
                        if (place != null) planFromStop(model, stop, place, "to")
                    }) { ink, _ -> toHereGlyph(ink) }
                    ActionDivider()
                    // Saved with Kav's other stops by its reference, so it stays its publisher's (Extensions.savedKey).
                    val key = Extensions.savedKey(stop)
                    val saved = key != null && key in model.savedStops
                    SaveTile(saved) { key?.let { model.saveStops(ctx, if (saved) model.savedStops - it else model.savedStops + it) } }
                }
            }
            BoardNote(when (a) {
                null -> null
                is Outcome.Ok -> if (rows.isEmpty()) T("Nothing more today or tomorrow.", "אין עוד יציאות היום או מחר.") else null
                Outcome.Empty -> T("Nothing more today or tomorrow.", "אין עוד יציאות היום או מחר.")
                is Outcome.Unavailable -> if (ns != null && !Extensions.registered(ns, uk.noammm.kav.ext.Capabilities.BOARD))
                    T("The extension that gives this stop's times is off or not installed.", "התוסף שנותן את הזמנים של התחנה הזו כבוי או לא מותקן.")
                    else T("\u2068$name\u2069 isn't answering right now.", "\u2068$name\u2069 לא עונה כרגע.")
                is Outcome.Malformed -> T("\u2068$name\u2069 gave times Kav couldn't read.", "\u2068$name\u2069 נתן זמנים שKav לא הצליחה לקרוא.")
                else -> T("\u2068$name\u2069 couldn't give its times right now.", "\u2068$name\u2069 לא הצליח לתת את הזמנים שלו כרגע.")
            })
        },
        known = a != null,
    ) { modifier, bottom ->
        val columns = boardColumns(net, rows)
        val unfolded = rememberUnfolded(stop)
        LazyColumn(modifier, state = boardState, contentPadding = PaddingValues(start = K.gap1, end = K.gap1, bottom = bottom)) {
            if (a == null) item(key = "loading") {
                Box(listMotion(glide = false).fillMaxWidth().padding(vertical = K.gap8), contentAlignment = Alignment.Center) {
                    LoadingPulse(T("Loading the times", "טוענים את הזמנים"))
                }
            }
            rows.forEachIndexed { i, g ->
                if (g.tomorrow && (i == 0 || !rows[i - 1].tomorrow)) item(key = "tomorrow") { TomorrowLabel(Modifier) }
                item(key = g.key) { BoardLineRow(model, net, g, columns, unfolded, Modifier.animateItem(boardFadeIn, unfolded.glide, boardFadeOut)) {} }
            }
        }
    }
}

// A departure as a board shows it, worked out before it's drawn so every row can share one width per column. opens:
// whether a tap opens its line, which one of a live bus or train the timetable has no trip for does only when the stop
// has a line of its number (ownRoute). clock: its time as a clock says it, where time can be the minutes until it.
internal class BoardLine(
    val route: Int, val label: String?, val type: Int, val agency: Int, val to: String, val platform: String,
    val time: String, val live: Transit.Departure?, val tomorrow: Boolean,
    val opens: Boolean, val key: String, val clock: String, val bus: LiveAt? = null,
    // The stop it leaves, and when, in seconds of the day.
    val stop: Int = -1, val due: Int = 0,
)

// A row of the board: a line to one destination, with its next departures (shown), and the ones after them, worked out
// only once the rider unfolds the row. rest: what those are made from, for making them again only when it changes.
// The clock is read in here: each second only what the times say by it (words) is worked out again, and what shows them is
// drawn again only when that changed, a row about once a minute. times: when the shown ones are, in seconds of the day.
internal class BoardGroup(
    val key: String, times: List<Int>, val rest: Any, val more: Boolean, shownAt: Int, private val clock: State<Int>,
    private val lines: (later: Boolean, clock: Int) -> List<BoardLine>,
) {
    private val words by derivedStateOf(structuralEqualityPolicy()) { times.map { countdown(it, shownAt, clock.value) } }
    val shown: List<BoardLine> by derivedStateOf { words; lines(false, unseen()) }
    val next get() = shown.first()
    // Whether its next one is tomorrow's, for what changes only as that does.
    val tomorrow by derivedStateOf { next.tomorrow }
    fun later() = lines(true, unseen())
    private fun unseen() = androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { clock.value }
}

private fun boardGroup(net: Net, stop: Int, g: LineBoard, trains: TrainsToday, shownAt: Int, clock: State<Int>, more: Boolean = g.rows.size > SHOWN_TIMES) =
    BoardGroup(g.key, g.rows.take(SHOWN_TIMES).map { it.shown }, g, more, shownAt, clock) { later, now ->
        (if (later) g.rows.drop(SHOWN_TIMES) else g.rows.take(SHOWN_TIMES)).map { boardLine(net, stop, it, trains, shownAt, now) }
    }

// How many departures a line's row shows without unfolding it.
private const val SHOWN_TIMES = 3
// Among how many of its next departures one already followed is looked for.
private const val FOLLOWED_AMONG = 8

// Which rows of a board the rider unfolded, closed again the next time it opens. While one opens or closes, the rows
// under it move with it, as one, instead of gliding after it.
private class Unfolded {
    val keys = mutableStateMapOf<String, Boolean>()
    var moving by mutableIntStateOf(0)
    val glide get() = if (moving > 0) null else boardGlide
    fun toggle(key: String) { if (keys.remove(key) == null) keys[key] = true; moving++ }
}

@Composable
private fun rememberUnfolded(stop: Int): Unfolded {
    val unfolded = remember(stop) { Unfolded() }
    LaunchedEffect(unfolded, unfolded.moving) { if (unfolded.moving > 0) { delay(600); unfolded.moving = 0 } }
    return unfolded
}

// The time of day, every second: the clock a board's minutes count down by, as a trip's page does, so the same bus reads
// the same minutes on both. The rows themselves stay those of the last live refresh.
@Composable
internal fun rememberClockSec(): Int = rememberDayClock().value

// The same, to be read only where something is worked out by it.
@Composable
internal fun rememberDayClock(): State<Int> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(remember { secOfDay(System.currentTimeMillis()) }, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { value = secOfDay(System.currentTimeMillis()); delay(1000) }
        }
    }
}

internal fun secOfDay(ms: Long): Int {
    val c = java.util.Calendar.getInstance(ISRAEL).apply { timeInMillis = ms }
    return c.get(java.util.Calendar.HOUR_OF_DAY) * 3600 + c.get(java.util.Calendar.MINUTE) * 60 + c.get(java.util.Calendar.SECOND)
}

// A row's minutes by the clock now. Rows come from the refresh at shownAt, so one whose time passed since says "now"
// until the next refresh takes it off. A clock that went past midnight since goes on counting on the rows' day (a day
// further when it is half a day behind them; the second the clock can trail the refresh by is not midnight).
internal fun countdown(shown: Int, shownAt: Int, clock: Int): String? {
    val now = if (shownAt - clock > 43_200) clock + 86_400 else clock
    return relative(shown, now.coerceIn(shownAt, maxOf(shownAt, shown)))
}

internal fun boardLine(net: Net, stop: Int, row: BoardRow, trains: TrainsToday, t0: Int, clock: Int): BoardLine {
    val (c, dep, shown, own, at) = row
    val soon = countdown(shown, t0, clock)
    val time = soon ?: hhmm(shown)
    val tomorrow = soon == null && shown >= 86_400
    val to = net.shown(row.goesTo(net, trains))
    // A live bus the timetable has no trip for: it opens the stop's line of its number, where there is one.
    if (own != null) {
        val route = ownRoute(net, stop, own)
        return BoardLine(
            route, own.number, own.type, own.agency, to,
            own.platform, time, own.dep, tomorrow, opens = route >= 0,
            key = "own:${own.number}:${own.dep.tripId}:${own.static}", clock = hhmm(shown), bus = own, stop = stop, due = shown,
        )
    }
    val t = net.tripOf(c)
    val route = net.tripRoute[t]
    val train = if (net.rType[route] == 2) at?.let { TrainName.of(it.number, it.platform) } ?: trains.named[t] else null
    return BoardLine(
        route, train?.number, net.rType.getOrElse(route) { 3 }, -1, to, train?.platform.orEmpty(),
        time, at?.live, tomorrow, opens = true, key = "$c:$dep", clock = hhmm(shown), bus = at?.takeIf { !it.waits }, stop = stop, due = shown,
    )
}

// Whether the stop has lines or train stations to alert for: linesAt or stationsAfter not empty, told at the first
// departure that has one rather than by listing the week's.
private fun alertable(net: Net, stop: Int): Boolean {
    for (i in net.dStart[stop] until net.dStart[stop + 1]) {
        val t = net.tripOf(net.dConn[i])
        if (net.rShort[net.tripRoute[t]].isNotBlank() || net.name[net.tripLast(t)] != net.name[stop]) return true
    }
    return false
}

// The board's column widths, each its widest row's: the line plates and the next departures' times. A line with a name
// for its number (a train, Sababus) widens its own row only, or every destination on the board loses that room. least: a
// number the plates are at least as wide as, for boards one under the other.
private class BoardColumns(plate: State<Dp>, time: State<Dp>) {
    val plate by plate
    val time by time
}

@Composable
private fun boardColumns(net: Net, rows: List<BoardGroup>, least: String = ""): BoardColumns {
    // Big enough for a whole board, so a plate or time is measured once, and a refresh measures only what's new.
    val measurer = rememberTextMeasurer(cacheSize = 256)
    val density = LocalDensity.current
    val widths by remember(rows, density) { derivedStateOf(structuralEqualityPolicy()) {
        val lines = rows.map { it.next }
        fun width(text: String, style: TextStyle): Dp = with(density) { measurer.measure(text, style).size.width.toDp() }
        val plate = (lines.mapTo(LinkedHashSet()) { l -> l.label?.ifBlank { null } ?: net.rShort.getOrElse(l.route) { "" } } + listOf(least).filter { it.isNotEmpty() }).filter { it.length <= 4 }
            .maxOfOrNull { n -> linePlateWidth(if (n.isBlank()) 0.dp else width(n, K.type.bodyStrong.tabular)) + 2.dp } ?: 0.dp
        val time = lines.mapTo(LinkedHashSet()) { it.time }.maxOfOrNull { t -> width(t, K.type.body.tabular) + 2.dp + 16.dp } ?: 0.dp
        plate to time
    } }
    // A column that has to widen or narrow for a new time eases there, with everything in its rows.
    val plate = androidx.compose.animation.core.animateDpAsState(widths.first, boardSize, label = "plateColumn")
    val time = androidx.compose.animation.core.animateDpAsState(widths.second, boardSize, label = "timeColumn")
    return remember(plate, time) { BoardColumns(plate, time) }
}

private val boardSize = androidx.compose.animation.core.spring<Dp>(dampingRatio = 1f, stiffness = 500f)
private val boardGlide = androidx.compose.animation.core.spring(
    dampingRatio = 1f, stiffness = 500f, visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold,
)
private val boardFadeIn = androidx.compose.animation.core.tween<Float>(220, delayMillis = 60)
private val boardFadeOut = androidx.compose.animation.core.tween<Float>(150)

private fun platformLabel(platform: String) = T("Platform $platform", "רציף $platform")

// A line with a name for its number (Sababus) leaves its destination too little room in large text: it goes under both.
@Composable
private fun goesUnder(net: Net, l: BoardLine): Boolean =
    LocalDensity.current.fontScale > 1.15f && (l.label ?: net.rShort.getOrElse(l.route) { "" }).length > 4

// A line's row: its plate, where it goes and its next departure, all in one size; under them the platform and the two departures
// after it, quiet, and an arrow that unfolds the ones after those and the button that follows the next one.
@Composable
private fun BoardLineRow(
    model: KavModel, net: Net, g: BoardGroup, columns: BoardColumns, unfolded: Unfolded, modifier: Modifier = Modifier,
    // The line's alert, marked on its plate, and which of its departures skip this stop: of the ones shown, and of any.
    alert: RideAlerts.Alert? = null, skips: List<Boolean> = emptyList(), skipping: (BoardLine) -> Boolean = { false },
    // The departure its unfolded row offers to follow, over the later ones.
    follow: BusAt? = null, onOpen: () -> Unit,
) {
    val l = g.next
    // Kept while its button folds away.
    val lastFollow = remember { arrayOf(follow) }
    if (follow != null) lastFollow[0] = follow
    val open = g.key in unfolded.keys
    val under = goesUnder(net, l)
    val rest: @Composable () -> Unit = {
        NotHere(skips.firstOrNull() == true)
        val more = g.shown.size > 1 || l.platform.isNotEmpty() || follow != null
        // Kept while it closes, once a line has only its last departure left.
        var held by remember { mutableStateOf(g) }
        if (more) held = g
        androidx.compose.animation.AnimatedVisibility(more, enter = unfold, exit = fold) {
            // As high as the arrow, which is all there is on it where the next departure is the last.
            Row(Modifier.fillMaxWidth().padding(top = K.gap1).heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                SoonTimes(held, Modifier.weight(1f), skips)
                if (held.more || follow != null) MoreTimes(open) { unfolded.toggle(g.key) }
            }
        }
        Sometimes(open && (g.more || follow != null), enter = unfold, exit = fold) {
            Column {
                androidx.compose.animation.AnimatedVisibility(follow != null, enter = unfold, exit = fold) {
                    Box(Modifier.padding(top = K.gap3)) { lastFollow[0]?.let { FollowButton(model, net, it) } }
                }
                androidx.compose.animation.AnimatedVisibility(g.more, enter = unfold, exit = fold) {
                    LaterTimes(remember(g.rest) { g.later() }, startsTomorrow = l.tomorrow, skipping)
                }
            }
        }
    }
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            // Opaque, so a row gliding past another covers it instead of mixing their words.
            .background(K.bg)
            .then(if (l.opens) Modifier.clickable(onClickLabel = T("Show the line", "הצגת הקו"), onClick = onOpen) else Modifier)
            .padding(horizontal = K.gap3, vertical = 12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
            // The plate, the destination and the time stand on one line of text.
            Box(Modifier.alignByBaseline()) {
                LineBadge(net, l.route, Modifier.widthIn(min = columns.plate), label = l.label, type = l.type, agency = l.agency)
                // On the plate's corner, as on a trip's card.
                var raised by remember { mutableStateOf(alert) }
                if (alert != null) raised = alert
                Sometimes(
                    alert != null,
                    modifier = Modifier.align(Alignment.TopEnd).offset(x = 5.dp, y = (-5).dp).semantics { alert?.let { contentDescription = it.shown } },
                    enter = androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = .7f, stiffness = 500f)) +
                        androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(150)),
                    exit = androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(150)) +
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)),
                ) { AlertPip(raised?.category ?: 0) }
            }
            Column(Modifier.weight(1f).alignByBaseline()) {
                Row(horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
                    Text(if (under) "" else l.to.slashBreaks, style = K.type.body.even, color = K.text, modifier = Modifier.weight(1f).alignByBaseline())
                    BoardTime(l, l.time, K.type.body.tabular, 12.dp, Modifier.alignByBaseline().width(columns.time), Arrangement.End, skips.firstOrNull() == true)
                }
                if (!under) rest()
            }
        }
        if (under) {
            Text(l.to.slashBreaks, style = K.type.body.even, color = K.text, modifier = Modifier.padding(top = K.gap1))
            rest()
        }
    }
}

// Whether a notice in force at that time (seconds) surely has the way pass this stop, by its code. One that may mean other
// hours or lines doesn't count: the line's own alert mark tells of it.
internal fun skips(a: RideAlerts.Alert, notices: List<RideAlerts.Notice>, code: Int, at: Long): Boolean =
    code > 0 && notices.any { code in a.skips[it.id].orEmpty() && it.on(at) }

// Whether a notice in force then names the stop as one not served, if only for another of its lines or at some hours.
internal fun namesStop(a: RideAlerts.Alert, code: Int, at: Long): Boolean =
    code > 0 && RideAlerts.cachedNotices(a.ids, a.source).orEmpty().any { code in it.detour?.skipped.orEmpty() && it.on(at) }

// Whether a notice on the line surely has a departure pass the stop by. stop: its place in the timetable.
internal fun skipsStop(net: Net, route: Int, stop: Int, at: Long): Boolean {
    val code = net.code.getOrElse(stop) { 0 }
    val a = (if (code > 0) routesAlert(net, listOf(route)) else null) ?: return false
    return skips(a, RideAlerts.cachedNotices(a.ids, a.source).orEmpty(), code, at)
}

// base: the midnight its time counts from.
internal fun BoardLine.skips(net: Net, base: Long): Boolean = skipsStop(net, route, stop, base + due)

internal fun midnightSec(): Long = System.currentTimeMillis().let { it / 1000 - secOfDay(it) }

@Composable
private fun rememberSkips(net: Net, g: BoardGroup, base: Long): State<List<Boolean>> =
    remember(net, g, base) { derivedStateOf(structuralEqualityPolicy()) { g.shown.map { it.skips(net, base) } } }

@Composable
internal fun NotHere(skipped: Boolean) = Sometimes(skipped, enter = unfold, exit = fold) {
    Text(T("Doesn't stop here", "לא עוצר כאן"), style = K.type.subhead, color = K.problem, modifier = Modifier.padding(top = K.gap1))
}

// A departure's time after its mark: the live mark when a live one comes, else the signal struck through, grey, the one
// waking into the other as the time rolls. skipped: it passes the stop by, so nobody is to wait for it, live or not.
@Composable
internal fun BoardTime(
    l: BoardLine, words: String, style: TextStyle, mark: Dp, modifier: Modifier = Modifier, arrangement: Arrangement.Horizontal = Arrangement.Start,
    skipped: Boolean = false,
) {
    val live = l.live.takeIf { !skipped }
    Row(modifier, horizontalArrangement = arrangement, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(mark)) { DepMarkGlyph(live, mark) }
        Spacer(Modifier.width(4.dp))
        LiveText(words, style = style, maxLines = 1, color = if (live != null) depColour(live) else K.scheduled)
    }
}

// The platform the next departure leaves from, and the two departures after it, on more lines where they don't fit on
// one. A departure from another platform says its own, and the first one tomorrow says so in a row that starts today.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoonTimes(g: BoardGroup, modifier: Modifier, skips: List<Boolean>) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(K.gap3), verticalArrangement = Arrangement.spacedBy(K.gap1), itemVerticalAlignment = Alignment.CenterVertically) {
        if (g.next.platform.isNotEmpty()) Text(
            platformLabel(g.next.platform), style = K.type.caption, color = K.text, maxLines = 1,
            modifier = Modifier.clip(RoundedCornerShape(K.rBadge)).background(K.fill).padding(horizontal = 6.dp, vertical = 2.dp),
        )
        for (i in 1 until g.shown.size) key(i) {
            val l = g.shown[i]
            val time = if (l.tomorrow && !g.shown[i - 1].tomorrow) T("tomorrow ${l.time}", "מחר ${l.time}") else l.time
            BoardTime(l, if (l.platform.isEmpty() || l.platform == g.next.platform) time else time + " · " + platformLabel(l.platform), K.type.subhead.tabular, 11.dp,
                // Arabic's letters make a taller line, and its "48 د" stood higher than the "6:40 PM" beside it.
                Modifier.alignByBaseline(), skipped = skips.getOrElse(i) { false })
        }
    }
}

// The arrow that unfolds a row, its touch area whole without making the row taller.
@Composable
private fun MoreTimes(open: Boolean, onToggle: () -> Unit) {
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, androidx.compose.animation.core.tween(220), label = "moreTimes")
    val label = if (open) T("Show less", "הצגת פחות") else T("Show more", "הצגת עוד")
    Box(
        Modifier.overlapsHeight().offset(x = K.gap3).size(48.dp).clip(K.capsule)
            .semantics { contentDescription = label }
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = label, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = turn }) }
}

// A line's departures after those its row shows, by the clock, today's and then tomorrow's. A live one has its mark; the
// rest are the timetable's, in its grey.
@Composable
private fun LaterTimes(lines: List<BoardLine>, startsTomorrow: Boolean, skipping: (BoardLine) -> Boolean) {
    val (tomorrow, today) = lines.partition { it.tomorrow }
    Column(Modifier.fillMaxWidth().padding(top = K.gap3), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
        if (today.isNotEmpty()) TimesOfDay(today, skipping)
        if (tomorrow.isNotEmpty()) {
            if (!startsTomorrow) Text(T("Tomorrow", "מחר"), style = K.type.caption)
            TimesOfDay(tomorrow, skipping)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimesOfDay(lines: List<BoardLine>, skipping: (BoardLine) -> Boolean) {
    FlowRow(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(K.gap4), verticalArrangement = Arrangement.spacedBy(K.gap1),
    ) {
        for (l in lines) key(l.key) {
            Row(Modifier.glide(), verticalAlignment = Alignment.CenterVertically) {
                val skipped by remember(l) { derivedStateOf { l.live != null && skipping(l) } }
                val live = l.live.takeIf { !skipped }
                l.live?.let { DepMarkGlyph(live, 11.dp); Spacer(Modifier.width(4.dp)) }
                Text(
                    if (l.platform.isEmpty()) l.clock else l.clock + " · " + platformLabel(l.platform),
                    style = K.type.subhead.tabular, color = live?.let(::depColour) ?: K.scheduled, maxLines = 1,
                )
            }
        }
    }
}

// A live time at a stop: line number, scheduled and live seconds of the day, and the departure that colours and marks it
// like the search results; from Kav's server, also the timetable trip it is, for a train that ends somewhere else
// than the timetable says, where, and a train's platform. own: one the timetable has no trip for, on a row of its own
// with its line's mode (type), operator (agency, the ministry's id) and where it goes (to).
internal class LiveAt(
    val number: String, val static: Int, val rt: Int, val dep: Transit.Departure, val trip: Int = -1, val to: String? = null,
    val platform: String = "", val own: Boolean = false, val type: Int = 3, val agency: Int = -1,
    // The live source's key for the bus (as Kav.vehicles gives it), and where it last said it was, when it did.
    val key: String = "", val spot: KavLive.Spot? = null,
    // A bus that hasn't set out: its row is at Kav's time for it (rt) and is otherwise the timetable's, with no live mark (live).
    val waits: Boolean = false,
) {
    val live get() = dep.takeIf { !waits }

    // The same time once its source hasn't answered for a while: likely still, but not live (StopSaid.aged).
    fun asEstimate() = LiveAt(number, static, rt, if (dep.rtUtc > 0) dep.copy(rtUtc = 0, statisticalUtc = dep.rtUtc) else dep,
        trip, to, platform, own, type, agency, key, spot, waits)
}

// What a stop's live source last said (stopLive), kept for when it can't be asked again: at, when it answered (upSec).
internal class StopSaid(val live: List<LiveAt> = emptyList(), val trains: TrainsToday = TrainsToday(), val at: Long = 0) {
    // As a trip's live times age (Transit.Resolved.aged): live for two minutes, then for a while an estimate, not shown as
    // live, and then the timetable's times are all there is.
    fun aged(now: Long = upSec()): StopSaid = when {
        now - at <= Transit.STALE_LIVE_S -> this
        now - at <= Transit.ESTIMATE_S -> StopSaid(live.map { it.asEstimate() }, trains, at)
        else -> StopSaid()
    }
}

// What each stop's live source last said, while Kav runs: a page of the stop opens on it. It opened on the timetable's
// times, and the live ones, just seen on Home, took their place a moment later.
internal object StopsSaid {
    private var from: Pair<Net, String>? = null
    // Read as state: a page open already takes what the list it was opened from had asked for.
    private val kept = mutableStateMapOf<Int, StopSaid>()

    fun last(stop: Int): StopSaid? = kept[stop]
    @Synchronized fun of(net: Net, stop: Int): StopSaid = kept[stop]?.takeIf { from == net to KavLive.origin }?.aged() ?: StopSaid()

    fun heard(net: Net, stop: Int, board: KavLive.Board, now: Long, at: Long = upSec()): StopSaid {
        val live = liveAtStop(net, stop, board, now)
        val trains = if (net.stopType[stop] == 2) KavLive.trainsToday(net, stop, board, now) else TrainsToday()
        return keep(net, stop) { last -> StopSaid(live + leftSince(net, last, live, now), trains, at) }
    }

    @Synchronized private fun keep(net: Net, stop: Int, said: (List<LiveAt>) -> StopSaid): StopSaid {
        val source = net to KavLive.origin
        if (from != source) { from = source; kept.clear() }
        return said(kept[stop]?.live.orEmpty()).also { kept[stop] = it }
    }
}

// The buses that have left a stop before their timetabled time there, once its newer live times came (live): those off them
// now that were there and due by now or within LEFT_AHEAD_S, as a trip's are (Transit.Resolved.leftBy), each at a time gone
// by until that timetabled time. Without it their trips' rows came back by the timetable. Not a train: it doesn't leave early.
internal fun leftSince(net: Net, last: List<LiveAt>, live: List<LiveAt>, now: Long): List<LiveAt> {
    val midnight = now - KavLive.secondOfDay(now)
    return last.filter { a ->
        a.trip >= 0 && net.rType[net.tripRoute[a.trip]] != 2 && a.dep.rtUtc in 1..now + Transit.LEFT_AHEAD_S && a.dep.staticUtc > now &&
            live.none { it.trip == a.trip && it.dep.staticUtc == a.dep.staticUtc }
    }.map { a ->
        LiveAt(a.number, (a.dep.staticUtc - midnight).toInt(), (now - KavLive.GONE_S - midnight).toInt(), a.dep.copy(rtUtc = now - KavLive.GONE_S),
            a.trip, a.to, a.platform, type = a.type, agency = a.agency, key = a.key, spot = a.spot)
    }
}

// The seconds the phone has been on, which a change of its clock doesn't move.
internal fun upSec(): Long = android.os.SystemClock.elapsedRealtime() / 1000

// The clock a stop's times are drawn at moves on (move) with the live times asked for it, so a bus due now doesn't leave the
// board and come back with them; on a connection that brings none it doesn't wait for them long, and a bus that has
// left goes.
internal suspend fun movingOn(move: () -> Unit, wait: Long = CLOCK_WAIT_MS, ask: suspend () -> Unit) = kotlinx.coroutines.coroutineScope {
    val late = launch { delay(wait); move() }
    ask()
    late.cancel()
    move()
}

private const val CLOCK_WAIT_MS = 5_000L

// What the live source says at a stop: its live times and, at a station, what it says of the timetable's trains today:
// from Kav's server, the ministry's buses due there that are under way, each on the timetable trip it is. Null when it
// can't be asked.
internal suspend fun stopLive(net: Net, stop: Int, asked: KavLive.Board? = null): Pair<List<LiveAt>, TrainsToday>? {
    val code = net.code.getOrElse(stop) { 0 }
    if (code <= 0) return null
    return runCatching {
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis() / 1000
            val board = asked ?: KavLive.stops(listOf(code))
            StopsSaid.heard(net, stop, board, now).let { it.live to it.trains }
        }
    }.getOrNull()
}

internal fun liveAtStop(net: Net, stop: Int, board: KavLive.Board, now: Long): List<LiveAt> =
    KavLive.boardTimes(net, stop, board, now).map { b ->
        LiveAt(b.due.number, b.static, b.rt, Transit.Departure(
            KavLive.tripIdOf(b.due.key), now - KavLive.secondOfDay(now) + b.static, rtUtc = if (b.waits) 0 else b.due.expected,
        ), b.trip, b.to, b.due.platform, own = b.trip < 0, type = board.lines[b.due.route]?.type ?: 3,
            agency = board.lines[b.due.route]?.agency ?: -1, key = b.due.key, spot = b.due.spot, waits = b.waits)
    }

// A line's next departure at a stop as its line page lists it: when (seconds of the day) and, for a live one, the live
// departure that marks it; its stop time in the timetable and its time there; and whether it's a bus that hasn't set out at
// Kav's time (LiveAt.waits).
internal class LineNext(val at: Int, val live: Transit.Departure?, val st: Int = -1, val dep: Int = 0, val waits: Boolean = false) {
    fun bus(midnight: Long) = BusAt(st, midnight + dep, live, midnight + at)
}

// The line's rows of the stop's board (boardRows), so the two never give the same bus two times: today's trips, each
// at its live time where there is one, from t0 on, soonest first. routes: the week's routes that are
// the line; today: the day of the week, 0 Sunday.
internal fun lineNext(net: Net, stop: Int, routes: Set<Int>, t0: Int, live: List<LiveAt>, today: Int, limit: Int = 3): List<LineNext> {
    val yesterday = (today + 6) % 7
    val out = ArrayList<LineNext>()
    for (i in net.dStart[stop] until net.dStart[stop + 1]) {
        val st = net.dConn[i]
        val t = net.tripOf(st)
        if (net.tripRoute[t] !in routes) continue
        val dep = net.stDep[st]
        for (d in listOfNotNull(dep.takeIf { net.runsOn(t, today) }, (dep - 86_400).takeIf { dep >= 86_400 && net.runsOn(t, yesterday) })) {
            val at = live.at(net, t, d)
            if ((at?.rt ?: d) >= t0) out.add(LineNext(at?.rt ?: d, at?.live, st, d, at?.waits == true))
        }
    }
    return out.sortedBy { it.at }.take(limit)
}

// A row's live time: the trip itself where it's known, else the line's number, at about the same time (a train works
// have moved can be a few minutes off its row).
internal fun List<LiveAt>.at(net: Net, trip: Int, dep: Int): LiveAt? = firstOrNull {
    if (it.own) false
    else if (it.trip >= 0) it.trip == trip && kotlin.math.abs(it.static - dep) <= if (it.waits) 60 else 2 * uk.noammm.kav.data.MOVED_S
    else it.number == net.rShort[net.tripRoute[trip]] && kotlin.math.abs(it.static - dep) <= 120
}

// A row of a stop's board: the timetable's stop time c, its own time and the time shown, the live one where there is
// one (at); or (own) a live bus or train the timetable has no trip for, c -1, at its live time.
internal data class BoardRow(val c: Int, val dep: Int, val shown: Int, val own: LiveAt? = null, val at: LiveAt? = null) {
    fun bus(midnight: Long) = BusAt(c, midnight + dep, at?.live, midnight + shown)
}

// Where a row's bus or train goes, as the timetable names it: where the live source says it ends, else its trip's last stop.
private fun BoardRow.goesTo(net: Net, trains: TrainsToday): String {
    if (own != null) return own.to ?: own.trip.takeIf { it >= 0 }?.let { net.name[net.tripLast(it)] }.orEmpty()
    val t = net.tripOf(c)
    return at?.to ?: trains.ends[t] ?: net.name[net.tripLast(t)]
}

// What tells a board's rows apart: the line's number, its mode and where it goes. A train has no line number (what the live
// source names is the train itself), so a station's trains go by where they end, as its alerts do.
internal fun stopLineKey(number: String, type: Int, to: String): String = "${if (type == 2) "" else number}|$type|$to"

// A line at a stop, to one destination: its departures from there, soonest first.
internal class LineBoard(val key: String, val rows: List<BoardRow>)

// A stop's lines from t0 (seconds of the day), the one leaving soonest first, each with its departures of the next day and
// night, and with its next three however far they are. limit: how many departures to look through.
internal fun stopLines(
    net: Net, stop: Int, t0: Int, live: List<LiveAt>, trains: TrainsToday, today: Int = weekday(), limit: Int = Int.MAX_VALUE,
): List<LineBoard> = boardRows(net, stop, t0, live, limit, today).groupBy { row ->
    val route = if (row.own == null) net.tripRoute[net.tripOf(row.c)] else -1
    stopLineKey(row.own?.number ?: net.rShort[route], row.own?.type ?: net.rType[route], row.goesTo(net, trains))
}.map { (key, rows) -> LineBoard(key, rows.filterIndexed { i, row -> i < SHOWN_TIMES || row.shown < t0 + 86_400 }) }

// The day of the week in Israel, 0 Sunday.
private fun weekday(): Int = java.util.Calendar.getInstance(ISRAEL).get(java.util.Calendar.DAY_OF_WEEK) - 1

// The week's route a live bus on a row of its own is on, for the row to open: its trip's where it has one, else the
// stop's route of its number, the one ending where the bus goes first; -1 when the stop has no line of that number.
internal fun ownRoute(net: Net, stop: Int, at: LiveAt): Int {
    if (at.trip >= 0) return net.tripRoute[at.trip]
    var found = -1
    for (i in net.dStart[stop] until net.dStart[stop + 1]) {
        val t = net.tripOf(net.dConn[i])
        val route = net.tripRoute[t]
        if (at.number.isEmpty() || net.rShort[route] != at.number) continue
        if (net.name[net.tripLast(t)] == at.to) return route
        if (found < 0) found = route
    }
    return found
}

// The timetable's departures a stop's next ones are found among at t0 (seconds of the day): from half an hour back, as a
// late bus or train is still to come after its timetabled time, and from as far back as the live ones still to come were
// due (due). Line 706's buses were on Live's card and not on their stop's page: the city's timetable has them 36 stops on
// a minute after they set out, and they are there 35 minutes later.
internal fun departuresFrom(net: Net, stop: Int, t0: Int, today: Int, limit: Int, due: List<Int>): List<Pair<Int, Int>> {
    val from = t0 - 1800
    val late = due.minOrNull()?.takeIf { it < from }?.let { first ->
        net.departuresAt(stop, first - uk.noammm.kav.data.MOVED_S, today, limit = Int.MAX_VALUE).takeWhile { it.second < from }
    }
    return late.orEmpty() + net.departuresAt(stop, from, today, limit = limit)
}

// A stop's next departures from t0 (seconds of the day), soonest first by the time shown.
internal fun boardRows(net: Net, stop: Int, t0: Int, live: List<LiveAt>, limit: Int, today: Int = weekday()): List<BoardRow> =
    (departuresFrom(net, stop, t0, today, if (limit == Int.MAX_VALUE) limit else 120, live.filter { it.trip >= 0 && it.rt >= t0 }.map { it.static })
        .map { (c, dep) -> live.at(net, net.tripOf(c), dep).let { BoardRow(c, dep, it?.rt ?: dep, at = it) } } +
        live.filter { it.own }.map { BoardRow(-1, it.rt, it.rt, it) })
        .filter { it.shown >= t0 }.sortedBy { it.shown }.take(limit)

// A stop's next departures as its board shows them now, for an extension (Kav.departures, ext/KavData.kt): the
// week's, each at its live time where there is one. Each {"line", "to", "mode", "platform", "at", "live", "cancelled"}:
// at the timetable's time (Kav's for a bus that hasn't set out) and live the live one (null with none), in seconds since 1970. reached: told whether the live times' server answered. Off the main thread.
internal suspend fun boardJson(
    net: Net, stop: Int, limit: Int, reached: (Boolean) -> Unit = {},
): org.json.JSONArray {
    val nowMs = System.currentTimeMillis()
    val t0 = secOfDay(nowMs)
    val midnight = nowMs / 1000 - t0
    val (live, trains) = stopLive(net, stop).also { reached(it != null) } ?: (emptyList<LiveAt>() to TrainsToday())
    return org.json.JSONArray(boardRows(net, stop, t0, live, limit).map { row -> departureJson(net, boardLine(net, stop, row, trains, t0, t0), row, midnight) })
}

// A departure as an extension is told it: its line, where it goes, its mode and platform, its timetable time and live
// time (null with none) in seconds since 1970, "cancelled" (always false: no source of Kav's says it), and the live bus it
// is (null with none): its key, as Kav.vehicles gives it, and where it last said it was (lat, lon, bearing, speed, at),
// when it did.
private fun departureJson(net: Net, l: BoardLine, row: BoardRow, base: Long): org.json.JSONObject = org.json.JSONObject()
    .put("line", l.label?.ifBlank { null } ?: net.rShort.getOrElse(l.route) { "" }).put("to", l.to)
    .put("mode", l.type).put("platform", l.platform).put("at", base + if (row.at?.waits == true) row.shown else row.dep)
    .put("live", if (l.live?.live == true) base + row.shown else org.json.JSONObject.NULL).put("cancelled", false)
    .put("vehicle", l.bus?.takeIf { it.key.isNotEmpty() }?.let { b ->
        org.json.JSONObject().put("key", b.key).apply {
            b.spot?.let { put("lat", it.lat).put("lon", it.lon).put("bearing", it.bearing).put("speed", it.speed).put("at", it.at) }
        }
    } ?: org.json.JSONObject.NULL)

// And as a stop board's row part (stop.departure) is told a line's, with the stop: its next departure, and those the row
// shows after it.
private fun departureArgs(net: Net, stop: Int, shown: List<BoardLine>, rows: List<BoardRow>, base: Long): org.json.JSONObject {
    val told = shown.zip(rows).map { (l, row) -> departureJson(net, l, row, base) }
    return stopArgs(net, stop).put("departure", told.firstOrNull() ?: org.json.JSONObject()).put("later", org.json.JSONArray(told.drop(1)))
}

// How many of its lines a saved stop shows, and among how many of its next departures they are looked for.
private const val SAVED_LINES = 3
private const val SAVED_AMONG = 120

// A saved stop: its name, or the one the rider gave it, and how far it is; its lines leaving soonest, each with its next
// departures as on its board; and its line alerts.
@Composable
private fun SavedStopCard(
    net: Net, stop: Int, given: String?, said: StopSaid, t0: Int, alerts: List<LineAlert>, distance: String?,
    way: String? = null, onClick: () -> Unit,
) {
    val boards = remember(stop, t0, said) { stopLines(net, stop, t0, said.live, said.trains, limit = SAVED_AMONG).take(SAVED_LINES) }
    val clock = rememberDayClock()
    val lines = remember(boards, T.said) { boards.map { boardGroup(net, stop, it, said.trains, t0, clock, more = false) } }
    val columns = boardColumns(net, lines, least = "000")
    val base = remember(t0) { midnightSec() }
    Column(
        Modifier.fillMaxWidth().panel(K.rCard)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = K.gap4, vertical = K.gap3),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
            StationThumb(net, stop)
            Column(Modifier.weight(1f)) {
                Text(T.iso(given ?: net.stopName(stop)), style = K.type.headline)
                Text(ownDetail(net, stop, given, way = way), style = K.type.subhead)
            }
            if (distance != null) Text(distance, style = K.type.subhead.tabular, maxLines = 1)
        }
        Spacer(Modifier.height(K.gap3))
        // The same lines keep their rows, which glide as their order changes; other lines fade in, in their place.
        androidx.compose.animation.AnimatedContent(lines, contentKey = { l -> l.map { it.key }.toSet() }, transitionSpec = { inPlace() }, label = "savedLines") { shown ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(K.gap3)) {
                if (shown.isEmpty()) Text(T("Nothing more today or tomorrow", "אין עוד יציאות היום או מחר"), style = K.type.subhead)
                shown.forEachIndexed { i, g ->
                    if (g.tomorrow && (i == 0 || !shown[i - 1].tomorrow)) Text(T("Tomorrow", "מחר"), style = K.type.caption)
                    key(g.key) { SavedLineRow(net, g, columns, base, Modifier.glide()) }
                }
            }
        }
        alerts.forEach { a ->
            Text(T("Alert: ", "התראה: ") + alertSummary(a), style = K.type.caption, color = K.textTertiary, modifier = Modifier.padding(top = K.gap2))
        }
    }
}

// A saved stop's line, as BoardLineRow has it: its plate, where it goes and its next departure, over the two after it.
@Composable
private fun SavedLineRow(net: Net, g: BoardGroup, columns: BoardColumns, base: Long, modifier: Modifier) {
    val l = g.next
    val skips by rememberSkips(net, g, base)
    val under = goesUnder(net, l)
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Row(horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
            LineBadge(net, l.route, Modifier.alignByBaseline().widthIn(min = columns.plate), label = l.label, type = l.type, agency = l.agency)
            Column(Modifier.weight(1f).alignByBaseline()) {
                Row(horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
                    Text(if (under) "" else l.to.slashBreaks, style = K.type.body, modifier = Modifier.weight(1f).alignByBaseline())
                    BoardTime(l, l.time, K.type.body.tabular, 12.dp, Modifier.alignByBaseline().width(columns.time), Arrangement.End, skips[0])
                }
                if (!under) SavedSoon(g, skips)
            }
        }
        if (under) {
            Text(l.to.slashBreaks, style = K.type.body, modifier = Modifier.padding(top = K.gap1))
            SavedSoon(g, skips)
        }
    }
}

@Composable
private fun SavedSoon(g: BoardGroup, skips: List<Boolean>) {
    NotHere(skips[0])
    if (g.shown.size > 1 || g.next.platform.isNotEmpty()) SoonTimes(g, Modifier.padding(top = K.gap1), skips)
}

// A stop in a list: its photo, its name over its platform, code and town, and how far it is. The rows of a section
// share one card, the hairlines between them starting where the text does.
@Composable
private fun StopListRow(net: Net, stop: Int, distance: String?, town: Boolean, first: Boolean, last: Boolean, given: String? = null, way: String? = null, onClick: () -> Unit) {
    ListRow(
        // The mark at a Hebrew name's end ("המלך ג'ורג'") went to its beginning with Kav in English.
        T.iso(given ?: net.stopName(stop)), Modifier.groupItem(first, last, inset = RowInset),
        subtitle = ownDetail(net, stop, given, town, way).ifBlank { null }, value = distance,
        leading = { StationThumb(net, stop) }, onClick = onClick,
        // A long name goes on to the next line rather than being cut, at any text size.
        titleMaxLines = Int.MAX_VALUE, subtitleMaxLines = Int.MAX_VALUE,
    )
}

// An extension's stop in a list: its name as its provider gives it. No photo is
// asked for it: its place goes to nobody.
@Composable
private fun ExtStopListRow(stop: Int, distance: String?, first: Boolean, last: Boolean, onClick: () -> Unit) {
    val entry = Extensions.knownStop(stop)
    ListRow(
        entry?.second?.name ?: T("Stop", "תחנה"), Modifier.groupItem(first, last, inset = RowInset),
        subtitle = entry?.second?.code?.ifEmpty { null }?.let { T.ltr(it) },
        value = distance,
        leading = { StopGlyphOrPhoto(null, kind = modeOf(entry?.second?.mode ?: 3), photo = null) }, onClick = onClick,
        titleMaxLines = Int.MAX_VALUE,
    )
}

// Where a row's text starts, past its 40 dp photo.
private val RowInset = 68.dp

@Composable
private fun StationThumb(net: Net, stop: Int) = StopGlyphOrPhoto(net, stop, null, kind = stopMode(net, stop))

// The mode a stop serves, for its glyph.
internal fun stopMode(net: Net, stop: Int): Mode = net.stopType.getOrElse(stop) { 3 }.let { if (it >= 0) modeOf(it) else Mode.BUS }



internal fun placeOf(net: Net, stop: Int) = uk.noammm.kav.data.Transit.Place(
    name = if (stop in net.name.indices) net.stopName(stop) else T("Stop", "תחנה"),
    detail = net.cityName(stop),
    lat = net.lat[stop].toDouble(),
    lon = net.lon[stop].toDouble(),
    type = 1,
    mode = net.stopType[stop],
)
