package uk.noammm.kav.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.noammm.kav.KavModel
import uk.noammm.kav.Tab
import uk.noammm.kav.LOCATION_PERMISSIONS
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.MapFile
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.departuresAt
import uk.noammm.kav.data.nearestStops
import uk.noammm.kav.data.shownName
import uk.noammm.kav.hasLocationPermission
import uk.noammm.kav.locationAskedThisRun
import uk.noammm.kav.loadNet
import uk.noammm.kav.requestLocationOnce
import uk.noammm.kav.trackLocation
import kotlin.math.roundToInt
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.OutlinedFlag
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.VisibilityThreshold
import uk.noammm.kav.data.Net
import androidx.compose.animation.animateContentSize

// Stops are on while the map reaches at most this far from its middle to a corner, and off past it: one
// state that what's looked up and what's shown both follow (zoomedOut). Off, the stops on the map all fade out at once;
// back on under LOOK_BACK_KM (so it doesn't flicker at the edge), they all fade in and are looked up wherever the map is.
// On a phone's screen, over the list at its lowest, that is the zoom it was with the map in a square card (2.5 and 2.1).
internal const val LOOK_REACH_KM = 3.2
internal const val LOOK_BACK_KM = 2.7
// Both as many times further on a tablet or an open foldable as it is wider than a phone, 2.5 at most: the zoom Live opens
// at shows more than 3.2 km there, so a small pan turned every stop off. 1 on a phone, on its side too.
internal fun lookWider(widthDp: Int, narrowestDp: Int): Double = if (narrowestDp < 600) 1.0 else (widthDp / 411.0).coerceIn(1.0, 2.5)
// Vehicles are looked up this far around the rider before the map is moved: as far as it shows then.
private const val START_REACH_KM = 2.0
// Stops are looked up this many metres further than the map reaches: a pan short of a new look-up (150 m) still finds them.
private const val LOOK_MARGIN_M = 200.0
// Whether the map, reaching reach km from its middle to a corner (null: following the rider), is too far out for stops,
// as it was (wasOff) or not: the one state what's looked up and what's shown both follow.
internal fun stopsOff(reach: Double?, wasOff: Boolean): Boolean = reach != null && reach > if (wasOff) LOOK_BACK_KM else LOOK_REACH_KM

// Vehicles are on from further out than stops: there are fewer of them, and those close together are one mark. At 5 km a weekday
// morning in Tel Aviv has about 970 of them in an answer, 700 at the stops' 3.2.
internal const val BUSES_REACH_KM = 5.0
internal const val BUSES_BACK_KM = 4.3
internal fun vehiclesOff(reach: Double?, wasOff: Boolean): Boolean = reach != null && reach > if (wasOff) BUSES_BACK_KM else BUSES_REACH_KM

// A map leaning back shows places further off at its top than the reach it is told by, which is the flat map's: what's looked up
// reaches as much further.
internal fun leantReach(seen: MapSeen?): Double = if (seen?.leant == true) 1.3 else 1.0

// What the list is for: what the map shows at rest. It shows other vehicles as it moves, and the list waits for it, but one with
// none in it goes along, and the first that comes into sight is listed at once: that there are none would stand over it.
internal fun listsIn(was: MapSeen?, now: MapSeen, rests: Boolean, none: Boolean): MapSeen? = if (rests || none) now else was

// The stops around are on (shown and looked up) unless the map is zoomed out past where they're looked up, or a line is
// picked, when only its own road and stops show: off, the ones on the map all fade out at once, and back on, in.
internal fun liveStopsOn(zoomedOut: Boolean, linePicked: Boolean): Boolean = !zoomedOut && !linePicked

// Of those, the nearest this many have their live times asked for, and frame the map around the rider.
private const val BOARD_STOPS = 120
// How long the map rests after a move before what's there is asked for.
private const val LOOK_DELAY_MS = 250L
// What the sheet shows at its lowest, under its handle: two of the vehicles' rows, to the pixel, or it stood at another height for
// two of them than for the rest. far: how far each is from the rider is said under it.
@Composable
private fun twoRows(far: Boolean): Dp {
    val of = androidx.compose.ui.text.rememberTextMeasurer()
    return with(LocalDensity.current) {
        val words = listOfNotNull(K.type.body, K.type.subhead.takeIf { far }).sumOf { of.measure("0", it).size.height }
        ((K.gap3.roundToPx() * 2 + words) * 2 + K.gap1.roundToPx() + K.gap4.roundToPx()).toDp()
    }
}

// How tall the sheet stands for its list. The vehicles in view are others each time the map rests, and with the sheet as tall as
// they are it went up and down with every pan and zoom (Noam, 2 Jan 2027). It grows at once to what has to fit, while the map
// moves straight to where it stands for a long list, so only once. It comes down to less when that has stayed for a while with the
// map at rest.
internal class ListStands(private val sheet: MapSheet) {
    // What the list takes now, and LONG for the note.
    var takes by mutableFloatStateOf(LONG)
        private set
    private var stands = 0f

    fun takes(px: Float, still: Boolean) {
        takes = px
        if (stands == 0f) stands = px else if (px > stands) stands = if (still) px else LONG
        hold()
    }

    suspend fun settle() {
        if (takes == stands) return
        delay(STAYS_MS)
        stands = takes
        hold()
    }

    private fun hold() = sheet.holds(if (stands == LONG) 0f else stands, rows = true)

    companion object { const val LONG = Float.MAX_VALUE; const val STAYS_MS = 1_000L }
}

// The lower edge of the list's card, which glides to the last row as rows come and go, as the sheet does with them: one that comes
// at the end is uncovered by it. Drawn at once at its new place, the card went down behind the tab bar, half empty, until the sheet
// had risen.
internal class CardEdge(private val scope: kotlinx.coroutines.CoroutineScope) {
    private var of: List<Long>? = null
    private var end = 0f
    private var going: kotlinx.coroutines.Job? = null
    private var pace = 0f
    // How far short of the last row it is.
    var short by mutableFloatStateOf(0f)
        private set

    // end: where the last row ends now, of these rows, or the screen if they go on below it: from far down the edge was a while on
    // its way before it was seen.
    fun goes(end: Float, rows: List<Long>) {
        val from = short + end - this.end
        val glides = of != null && of != rows && end != this.end
        of = rows
        this.end = end
        if (!glides) return
        short = from
        going?.cancel()
        going = scope.launch {
            AnimationState(from, pace).animateTo(0f, spring(dampingRatio = 1f, stiffness = 500f)) { short = value; pace = velocity }
            pace = 0f
        }
    }
}

// The map's part of a vehicle's or a stop's card opening or closing: its new frame and the stops' fade take this long,
// with one easing.
private const val LIVE_MOTION_MS = 450
// How long the rest of the vehicles take to fade as one is picked: gone before the camera's move has gone far.
private const val OTHERS_OUT_MS = 120
// The one that was open fading out on its own (LiveMap's leaving): the map's own fade of a mark's alpha (TileMap's
// Flight: REGROUP_MS when only it changes, GLIDE_MS when it moves too) and a little after, and the alpha it fades to,
// just above where vehicleGeometry leaves a mark out.
private const val LEAVE_MS = 900L
private const val LEAVE_ALPHA = .02f
private val liveMotion = tween<Float>(LIVE_MOTION_MS, easing = FastOutSlowInEasing)

internal fun liveSnapshotFresh(saved: Long, now: Long) = saved > 0 && now - saved in 0L..15L

// Whether the vehicles shown still stand while the map is moved: fresh, or still the server's latest, its next snapshot
// not yet 15 s overdue. Only a return after that starts again from nothing.
internal fun liveAreaCurrent(fetched: Long, next: Long, now: Long) =
    liveSnapshotFresh(fetched, now) || fetched > 0 && now in fetched..next + 15

// Whether vehicles that are no longer current stay on the map while the server is asked again: seen under two minutes
// ago, they glide from there to where they are now, as on any round. Cleared first, they went out and came in again.
// Older than that they'd slide across the map from where they were, so the map starts again from nothing.
internal fun liveAreaStays(fetched: Long, now: Long) = fetched > 0 && now - fetched in 0L..120L

// An answer's vehicles and those of the ones before it that it says nothing of, for as long after their last report as a bus is
// estimated (GHOST_S, till the next one would have come): one missing from a single answer, or outside the box asked for now,
// else went off the map and came back with the next. A vehicle it has on another trip is that one.
internal fun withKept(said: Collection<KavLive.Bus>, before: Collection<KavLive.Bus>, now: Long): List<KavLive.Bus> {
    fun KavLive.Bus.vehicle() = key.substringAfterLast('_').ifEmpty { key }
    val here = said.mapTo(HashSet()) { it.vehicle() }
    return said + before.filter { now - it.spot.at < GHOST_S && it.vehicle() !in here }
}

// Whether a map that reaches reach km about a place is somewhere new to look up, for one looked up at was: 150 m away, closer in,
// or out past what was asked for (LOOK_MARGIN_M more than it reached then). A nudge isn't.
internal fun looksElsewhere(movedM: Double, reach: Double, was: Double): Boolean = movedM > 150 || reach > was * 1.05 || reach < was * .75

// What the Live tab showed last, so opening it again shows the buses at once while they refresh.
internal object LiveMemory {
    // Every bus around, as last asked.
    var area: KavLive.Area? = null
    var areaAt = 0L
    var areaCentre = 0.0 to 0.0
    var source = ""

    fun recentArea(here: Pair<Double, Double>) = area?.takeIf {
        source == KavLive.origin && liveAreaStays(areaAt, System.currentTimeMillis() / 1000) && metres(here.first, here.second, areaCentre.first, areaCentre.second) < 500
    }

    // Once after Kav's start, for Live's first opening, when Home hasn't asked: with a trip on it Home shows no buses, and Live
    // stood with its stops and "Connecting…" until its own answer came.
    suspend fun askAhead(here: Pair<Double, Double>) {
        if (recentArea(here) != null) return
        val answer = runCatching { withContext(Dispatchers.IO) { KavLive.area(KavLive.box(here.first, here.second, START_REACH_KM)) } }.getOrNull() ?: return
        if (recentArea(here) != null) return
        area = answer; areaCentre = here; areaAt = System.currentTimeMillis() / 1000; source = KavLive.origin
    }
}

// Every stop of a map that reaches reach km from a place, most at most, nearest first, as Live's map draws them.
private fun stopsInView(net: Net, at: Pair<Double, Double>, reach: Double, most: Double): List<Transit.Stop> =
    net.nearestStops(at.first, at.second, k = 5000, radius = reach.coerceIn(0.6, most) * 1000 + LOOK_MARGIN_M).map { (g, _) -> Transit.Stop(-(g + 1), net.lat[g], net.lon[g], net.name[g]) }

private fun busCount(n: Int) =
    if (n == 0) T("No tracked vehicles right now", "אין כרגע כלי רכב במעקב")
    else T.count(n, "1 live vehicle", "כלי רכב אחד בזמן אמת", "live vehicles", "כלי רכב בזמן אמת")

private sealed interface LiveFocus {
    data class Vehicle(val tripId: Long, val from: Int? = null) : LiveFocus
    data class Stop(val id: Int) : LiveFocus
}

// Whether what was tapped opens now. A stop, or nothing, at once. A vehicle once its road and stops are in (or at once
// from an open card) and the map has its vehicles split around it, or after waiting for them.
internal fun opensNow(vehicle: Boolean, cardOpen: Boolean, ready: Boolean, inMap: Boolean, waited: Boolean) =
    !vehicle || ((cardOpen || ready) && inMap) || waited

internal fun keptLiveVehicle(keep: Long?, chosen: Long?, last: Long?, coming: Boolean): Long? =
    keep ?: chosen ?: last.takeIf { coming }

// Whether Live's map is sent the rest of the vehicles, not only the one picked (tapped or open). Stops never has them.
// With one picked they stay until the map draws that one as itself (solid), then go; with none they're back once the
// last one's line has gone from view (coming), by when the camera is back where it was.
internal fun restWanted(stopsOnly: Boolean, pick: Long?, solid: Long?, coming: Boolean): Boolean =
    !stopsOnly && if (pick != null) solid != pick else !coming

// A vehicle's name on its plate: its line's number. A train's line has none: it goes by its run number, which the
// ministry names its vehicle by (route_first_641), as the trip pages show it. Else "..." while its line is looked up, or
// its line's id.
internal fun plateNumber(number: String?, vehicleId: String, routeType: Int, pending: Boolean, lineId: Int): String =
    number?.ifBlank { null }
        ?: vehicleId.substringAfterLast('_', "").takeIf { routeType == 2 && it.isNotEmpty() && it.all(Char::isDigit) }
        ?: if (pending) "…" else "#$lineId"

// How near the stop a vehicle was opened from is to its stop in Kav's timetable, for that stop's code.
private const val CROWD_STOP_M = 100.0

private class Tracked(
    val arrival: Transit.Arrival,
    val stop: Transit.Stop?,
    val line: Transit.LineInfo?,
    val looked: Boolean,
    val routeType: Int,
    // The line as Kav's server has it, from the ministry's own data.
    val kav: KavLive.Line? = null,
) {
    val tripId get() = arrival.tripId
    val number get() = plateNumber(line?.number, arrival.vehicleId, routeType, pending, arrival.lineId)
    val pending get() = line == null && !looked
    val eta get() = arrival.rtUtc.takeIf { it > 0 } ?: arrival.staticUtc

    // A bus's operator colour, by the ministry's id from Kav's server.
    fun operator(): Color? = busOperator(routeType, line?.agencyId ?: -1) { kav?.agency?.let(Operators::ofGtfs) }
}

@Composable
fun LiveScreen(model: KavModel) {
    androidx.compose.runtime.key(KavLive.source, KavLive.server) { LiveScreenForSource(model) }
}

@Composable
@android.annotation.SuppressLint("ProduceStateDoesNotAssignValue")
private fun LiveScreenForSource(model: KavModel) {
    val ctx = LocalContext.current
    val active = model.tab == Tab.Live
    // Made ahead of its first tap (TabStack), it holds still and asks for nothing until then, and begins with what is known by
    // that time: where the rider is, the stops there and the vehicles Home had.
    val opened = remember { booleanArrayOf(active) }.also { if (active) it[0] = true }[0]
    val riderAt = if (opened) model.here else remember { Snapshot.withoutReadObservation { model.here } }
    val here = riderAt ?: (32.0759 to 34.7745)
    val located = riderAt != null
    var locGranted by remember { mutableStateOf(hasLocationPermission(ctx)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) {
            locGranted = true
            requestLocationOnce(ctx) { model.locate(it.first, it.second) }
        }
    }
    val tap = rememberLocationTap({ locGranted = true; requestLocationOnce(ctx) { model.locate(it.first, it.second) } })
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(opened) {
        if (!opened) return@LaunchedEffect
        locGranted = hasLocationPermission(ctx)
        if (!locGranted && model.here == null && !locationAskedThisRun) ask.launch(LOCATION_PERMISSIONS)
    }
    // Where you are at once, from what the phone already knows, then every fix while the map is on screen: one fix
    // every two minutes left you where you had been as you walked or rode. A trip under way follows you already.
    val tripTracks = model.activeJourney != null
    LaunchedEffect(locGranted, lifecycle, tripTracks) {
        if (!locGranted) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // After the tab's first frame: asking for the location is a few calls to the system on the main thread.
            androidx.compose.runtime.withFrameNanos { }
            val first = requestLocationOnce(ctx) { model.locate(it.first, it.second) }
            val follow = if (tripTracks) ({}) else trackLocation(
                ctx, onFix = { model.locate(it.latitude, it.longitude) }, onRough = { model.locate(it.latitude, it.longitude) },
            )
            try { kotlinx.coroutines.awaitCancellation() } finally { first(); follow() }
        }
    }
    var look by remember { mutableStateOf<Pair<Pair<Double, Double>, Double>?>(null) }
    var zoomedOut by remember { mutableStateOf(false) }
    // The same for the vehicles (vehiclesOff), and what the map shows: those out of it aren't listed or counted.
    var busesAway by remember { mutableStateOf(false) }
    // Whether the server has answered for where the map looks now. Until then it isn't said that there are no vehicles there.
    var asked by remember { mutableStateOf(true) }
    fun lookAt(to: Pair<Pair<Double, Double>, Double>?) { if (to != look) { asked = false; look = to } }
    var seen by remember { mutableStateOf<MapSeen?>(null) }
    // No finger and no flight moves the map, and seen is what it shows now (listsIn).
    var still by remember { mutableStateOf(true) }
    var moved by remember { mutableStateOf(false) }
    // Recentred on the rider: the map goes with them as they move, until it's moved by hand.
    var withMe by remember { mutableStateOf(false) }
    var area by remember(opened) { mutableStateOf(LiveMemory.recentArea(here)) }
    var areaAt by remember(opened) { mutableLongStateOf(if (area != null) LiveMemory.areaAt else 0L) }
    var areaNext by remember { mutableLongStateOf(0L) }
    var stopBuses by remember { mutableStateOf<Map<String, KavLive.Bus>>(emptyMap()) }
    var stopLines by remember { mutableStateOf<Map<Int, KavLive.Line>>(emptyMap()) }
    var board by remember { mutableStateOf<Pair<Int, KavLive.Board>?>(null) }
    // When it came (upSec), and whether the stop open now was asked about since with no answer.
    var boardAt by remember { mutableStateOf(0L) }
    var boardMissed by remember { mutableStateOf(false) }
    // Made into words where it's shown, so it follows the language Kav shows then.
    var status by remember(opened) { mutableStateOf<() -> String>({ T("Connecting…", "מתחברים…") }) }
    var loading by remember(opened) { mutableStateOf(area == null) }
    // The last round couldn't reach the server: no vehicles then means none known, not none there.
    var unreached by remember { mutableStateOf(false) }
    // The stops around you from the first frame when the timetable is loaded (a quick pass over it): looked up a moment
    // later, the map first framed you alone, closer in, and jumped out to them as the tab opened.
    val madeAt = remember { here }
    val far = remember(opened) { metres(here.first, here.second, madeAt.first, madeAt.second) > 300 }
    val wider = androidx.compose.ui.platform.LocalConfiguration.current.let { lookWider(it.screenWidthDp, it.smallestScreenWidthDp) }
    val most = LOOK_REACH_KM * wider
    // No further than 8 km on any screen, as the stops' widest.
    val busesWider = wider.coerceAtMost(1.6)
    var near by remember(far) { mutableStateOf(model.net?.let { net -> stopsInView(net, here, most, most) }.orEmpty()) }
    var focus by remember { mutableStateOf<LiveFocus?>(null) }
    // Whether the stops around show and are looked up: one state for both (liveStopsOn).
    val stopsOn = liveStopsOn(zoomedOut, linePicked = focus is LiveFocus.Vehicle)
    // The vehicles of a merged mark that no zoom can split (buses at one spot), listed alone until the map moves.
    var gathered by remember { mutableStateOf<Set<Long>?>(null) }
    var picked by remember { mutableStateOf<Tracked?>(null) }
    var farStop by remember { mutableStateOf<Transit.Stop?>(null) }
    var now by remember(opened) { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(lifecycle, opened) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { now = System.currentTimeMillis() / 1000; delay(1000) }
        }
    }

    // Where the stops around were last looked up. A trip's tracking moves `here` every second; they're looked up again
    // once you're 300 m away.
    var stopsAt by remember(opened) { mutableStateOf(here) }
    LaunchedEffect(here) { if (metres(here.first, here.second, stopsAt.first, stopsAt.second) > 300) stopsAt = here }

    // The stops around come from the timetable, by their place in it: nothing to look up anywhere. A week arriving
    // brings them in.
    LaunchedEffect(look?.first ?: stopsAt, look?.second, stopsOn, uk.noammm.kav.data.Timetable.state == uk.noammm.kav.data.Timetable.State.Ready) {
        if (!stopsOn) return@LaunchedEffect
        val net = model.net ?: runCatching { loadNet(ctx) }.getOrNull()?.also { model.net = it }
            ?: return@LaunchedEffect
        // Every stop the map shows, around you too: the nearest hundred and twenty filled its middle and left the rest of
        // it with none until it was moved.
        val (at, reach) = look ?: (stopsAt to most)
        near = withContext(Dispatchers.Default) { stopsInView(net, at, reach * leantReach(seen), most * leantReach(seen)) }
    }

    // Every bus in the box around where the map looks, asked again when the server has a newer snapshot.
    val dataLifecycle = (ctx as? androidx.lifecycle.LifecycleOwner)?.lifecycle ?: lifecycle
    // Whether the map has been out of sight since it was last asked about, not only moved.
    val away = remember { arrayOf(true) }
    LaunchedEffect(dataLifecycle, active, look?.first ?: stopsAt, look?.second) {
        if (!active) { away[0] = true; return@LaunchedEffect }
        val (at, reach) = look ?: (stopsAt to START_REACH_KM)
        val km = reach.coerceIn(0.6, BUSES_REACH_KM * busesWider) + LOOK_MARGIN_M / 1000
        dataLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val back = System.currentTimeMillis() / 1000
            val returned = away[0]
            away[0] = false
            if (returned && !liveAreaCurrent(areaAt, areaNext, back) && !liveAreaStays(areaAt, back)) {
                area = null; stopBuses = emptyMap(); stopLines = emptyMap(); picked = null
                loading = true
                status = { T("Connecting…", "מתחברים…") }
            }
            try { while (true) {
                val wait = try {
                    val answer = withContext(Dispatchers.IO) { KavLive.area(KavLive.box(at.first, at.second, km * leantReach(seen))) }.let { said ->
                        val near = area?.buses.orEmpty().filter { metres(at.first, at.second, it.spot.lat, it.spot.lon) < 2000 * km }
                        KavLive.Area(withKept(said.buses, near, System.currentTimeMillis() / 1000), area?.lines.orEmpty() + said.lines, said.next)
                    }
                    area = answer; asked = true; loading = false; unreached = false; KavLive.feedDown = false
                    areaAt = System.currentTimeMillis() / 1000; areaNext = answer.next
                    if (look == null) {
                        LiveMemory.area = answer; LiveMemory.areaCentre = stopsAt
                        LiveMemory.areaAt = System.currentTimeMillis() / 1000
                        LiveMemory.source = KavLive.origin
                    }
                    answer.next - System.currentTimeMillis() / 1000
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: KavLive.Refused) {
                    // Kav's server answered: it's the ministry's feed that's down or stale, not the connection.
                    asked = true; loading = false; unreached = true; KavLive.feedDown = true
                    status = { T("The ministry's live feed isn't working · trying again", "המידע בזמן אמת של משרד התחבורה לא פועל · מנסים שוב") }
                    15L
                } catch (e: Exception) {
                    asked = true; loading = false; unreached = true
                    status = { T("Could not refresh · retrying shortly", "לא ניתן היה לרענן · ננסה שוב בקרוב") }
                    15L
                }
                MapFile.pause(wait.coerceIn(5, 30) * 1000L)
            } } finally { if (!dataLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) away[0] = true }
        }
    }
    // The stops in view are asked about every round. The ministry answers for them live, a minute
    // or so fresher than its snapshot of every bus, which fills in the rest.
    LaunchedEffect(dataLifecycle, active, near) {
        if (!active) return@LaunchedEffect
        val net = model.net ?: return@LaunchedEffect
        val codes = near.take(BOARD_STOPS).mapNotNull { s -> net.code.getOrNull(-s.id - 1)?.takeIf { it > 0 } }.distinct()
        if (codes.isEmpty()) return@LaunchedEffect
        dataLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val boards = withContext(Dispatchers.IO) {
                    codes.chunked(KavLive.STOPS_MAX).map { part -> async { runCatching { KavLive.stops(part) }.getOrNull() } }
                        .awaitAll().filterNotNull()
                }
                if (boards.isNotEmpty()) {
                    val said = boards.flatMap { it.due }.mapNotNull { d -> d.spot?.let { KavLive.Bus(d.key, d.route, it) } }
                        .groupBy { it.key }.values.map { same -> same.maxBy { it.spot.at } }
                    stopBuses = withKept(said, stopBuses.values, System.currentTimeMillis() / 1000).associateBy { it.key }
                    stopLines = boards.fold(stopLines) { all, b -> all + b.lines }
                }
                delay(15_000)
            }
        }
    }
    // The arrivals at the stop that's open, from the ministry.
    val boardStop = (focus as? LiveFocus.Stop)?.id?.takeIf { it < 0 }
    if (boardStop != null) LaunchedEffect(boardStop, lifecycle) {
        val net = model.net ?: return@LaunchedEffect
        val code = net.code.getOrElse(-boardStop - 1) { 0 }
        boardMissed = false
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // It was asked about a moment ago with the stops in view, or by its own page the rider is back from: that shows
            // while it's asked about again.
            if (board?.first != boardStop) KavLive.stopSaid(code)?.let { board = boardStop to it; boardAt = upSec() }
            while (true) {
                runCatching { withContext(Dispatchers.IO) { KavLive.stops(listOf(code)) } }
                    .onSuccess { board = boardStop to it; boardAt = upSec(); boardMissed = false }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; boardMissed = true }
                delay(15_000)
            }
        }
    }

    // The bus being followed is asked about on its own, straight from the ministry, fresher than the rest.
    val followedRoute = (focus as? LiveFocus.Vehicle)?.let { f ->
        area?.buses?.firstOrNull { KavLive.tripIdOf(it.key) == f.tripId }?.route
            ?: board?.second?.due?.firstOrNull { KavLive.tripIdOf(it.key) == f.tripId }?.route
    }
    val followed = rememberKavSpots(listOfNotNull(followedRoute))

    val stopsById = remember(near, farStop) { (near + listOfNotNull(farStop)).associateBy { it.id } }
    // A vehicle or a stop opened, on the map, the list or a stop's card: an extension holding live.vehicle.open or
    // live.stop.open is asked first.
    fun openVehicle(v: Tracked, from: Int? = null) {
        if (!uk.noammm.kav.ext.Actions.take(ctx, "live.vehicle.open") { liveVehicleArgs(v) }) focus = LiveFocus.Vehicle(v.tripId, from)
    }
    fun openStop(s: Transit.Stop) {
        if (uk.noammm.kav.ext.Actions.take(ctx, "live.stop.open") { liveStopArgs(model.net, s, s.id) }) return
        // Kept while it's open: the map moving to it, or Recenter, looks up other stops around, without this one.
        farStop = s
        focus = LiveFocus.Stop(s.id)
    }
    val vehicles = remember(area, stopBuses, stopLines, followed) {
        // Each bus where it was seen last, from the snapshot or the stops in view. Nearest first: there's no stop of
        // yours to time them at.
        val known = area?.lines.orEmpty() + stopLines
        (area?.buses.orEmpty() + stopBuses.values).groupBy { it.key }.values.map { same -> same.maxBy { it.spot.at } }
            .map { bus ->
                val line = known[bus.route]
                Tracked(KavLive.fresher(KavLive.busArrival(bus), followed), null, KavLive.lineInfo(line, ""), true, line?.type ?: 3, line)
            }.let { all ->
                // Each one's distance worked out once, not at every comparison of the sort (it held the main thread).
                val from = stopsAt
                all.map { it to metres(from.first, from.second, it.arrival.lat, it.arrival.lon) }.sortedBy { it.second }.map { it.first }
            }
    }
    val inView = remember(vehicles, seen, busesAway) {
        val box = seen
        if (busesAway) emptyList() else if (box == null) vehicles else vehicles.filter { box.has(it.arrival.lat, it.arrival.lon) }
    }
    // None known there yet, and not that there are none: the list and the line over the map stay as they were. The list is for
    // where the map last rested, so as it moves on it can be empty over a vehicle in plain sight.
    val waits = (!asked || !still) && !busesAway && inView.isEmpty()
    val chip = remember { arrayOfNulls<Pair<Int, String>>(1) }
    // Kav's own opening of a vehicle or stop of those around, for an extension's Kav.kavAction.
    SideEffect {
        uk.noammm.kav.ext.Actions.own("live.vehicle.open") { _, a ->
            vehicles.firstOrNull { it.arrival.vehicleId == a.optString("key") }?.let { focus = LiveFocus.Vehicle(it.tripId) }
        }
        uk.noammm.kav.ext.Actions.own("live.stop.open") { _, a ->
            near.firstOrNull { liveStopArgs(model.net, it, it.id).optString("stop") == a.optString("stop") }?.let { farStop = it; focus = LiveFocus.Stop(it.id) }
        }
    }
    // The roads of the nearest vehicles asked ahead from Kav's server, so one tapped opens at once with its road; each is
    // kept.
    val nearRoutes = remember(vehicles) { vehicles.mapNotNull { KavLive.routeOf(it.arrival.vehicleId)?.takeIf { r -> r > 0 } }.distinct().take(24) }
    if (opened) LaunchedEffect(nearRoutes) { withContext(Dispatchers.Default) { KavLive.shapesAhead(nearRoutes) } }
    val counted = !unreached && (area != null || stopBuses.isNotEmpty())

    androidx.activity.compose.BackHandler(focus != null) {
        focus = when (val f = focus) {
            is LiveFocus.Vehicle -> f.from?.let { LiveFocus.Stop(it) }
            else -> null
        }
    }
    LaunchedEffect(focus) { if (focus == null) farStop = null }
    // A card closed: the camera goes back to where it was before it, so a place the map was moved to meanwhile isn't where
    // it looks anymore. Where a hand had put it before the card, the map tells that again itself (onLook).
    val before = remember { arrayOf(false, false) }
    LaunchedEffect(focus == null) {
        if (focus != null) { before[0] = moved; before[1] = withMe }
        else if (moved && !before[0]) { moved = false; withMe = before[1]; lookAt(null); zoomedOut = false; busesAway = false }
    }
    // Once nothing lists the vehicle that is open anymore (its reports stopped, it ended its run), it stays as last seen:
    // its card goes on showing it with how old its position is, so its road, its stops and the map's frame stay too.
    var lastOpen by remember { mutableStateOf<Tracked?>(null) }
    val focusVehicle = (focus as? LiveFocus.Vehicle)?.let { f ->
        vehicles.firstOrNull { it.tripId == f.tripId } ?: picked?.takeIf { it.tripId == f.tripId } ?: lastOpen?.takeIf { it.tripId == f.tripId }
    }
    SideEffect { lastOpen = focusVehicle }
    // A bus's stops are those of its trip in Kav's own timetable, looked up again as soon as what it takes is in: the
    // timetable, and the bus's line from the snapshot, the stops in view or the stop that's open.
    val tripKey = focusVehicle?.arrival?.vehicleId.orEmpty()
    val tripLine = KavLive.routeOf(tripKey)?.let { route ->
        focusVehicle?.kav ?: area?.lines?.get(route) ?: stopLines[route] ?: board?.second?.lines?.get(route)
    }
    // The road comes from the ministry's timetable, by the bus's route.
    val kavRoad = rememberKavRoad(focusVehicle?.arrival?.vehicleId?.let(KavLive::routeOf) ?: -1)
    val route = kavRoad.road
    val tripNet = model.net ?: uk.noammm.kav.Loaded.net
    val boarding = (focus as? LiveFocus.Vehicle)?.from?.let { stopsById[it] ?: picked?.stop?.takeIf { stop -> stop.id == it } }
    val focusBus = focusVehicle?.arrival?.takeIf { it.hasLocation }
    val offRoute = remember(route, focusBus?.lat, focusBus?.lon) {
        focusBus != null && route.size >= 2 && distanceToPath(focusBus.lat, focusBus.lon, route) > 1_500.0
    }
    val tripHere = androidx.compose.runtime.key(tripKey) {
        produceState(TripHere.NONE, tripLine?.name, tripNet, boarding?.id, route, offRoute) {
            val first = KavLive.firstOf(tripKey) ?: return@produceState
            val net = tripNet ?: return@produceState
            val line = tripLine ?: return@produceState
            value = withContext(Dispatchers.Default) {
                val trip = KavLive.mapTrip(net, line, first, boarding?.let { it.lat to it.lon },
                    focusBus?.takeUnless { offRoute }?.let { it.lat to it.lon }, route.firstOrNull())
                if (trip < 0) TripHere.NONE
                else (net.tripStart[trip] until net.tripStart[trip + 1]).let { ks ->
                    TripHere(net.tripRoute[trip], ks.map { k ->
                        val g = net.stStop[k]
                        Transit.Stop(-(g + 1), net.lat[g], net.lon[g], net.name[g])
                    }, LongArray(ks.count()) { first + net.stDep[ks.first + it] - net.stDep[ks.first] })
                }
            }
        }.value
    }
    val lineStops = tripHere.stops
    // Its line's page, at the stop it was opened from when it calls there.
    val openLine: (() -> Unit)? = tripHere.route.takeIf { it >= 0 }?.let { r ->
        { openTimetableLine(model, r, boarding?.id?.takeIf { id -> lineStops.any { it.id == id } }?.let { -it - 1 } ?: -1) }
    }
    // The bus's stops for a report: from Kav's timetable, with the codes on their signs.
    val reportStops = remember(lineStops, tripNet) {
        lineStops.map { s ->
            ReportStop(s.id, s.name, if (s.id < 0) tripNet?.code?.getOrNull(-s.id - 1)?.takeIf { it > 0 }?.toString() else null)
        }
    }
    // How far along its stops the focused bus is, for the rail on its card.
    // Where its stops are along its road, worked out once and off the main thread: on a long road, for each stop again
    // at each of the bus's moves, it would take the frames its card opens with.
    val placing by produceState<StopsOnRoute?>(null, route, lineStops) {
        value = if (route.size < 2 || lineStops.isEmpty()) null else withContext(Dispatchers.Default) { StopsOnRoute(route, lineStops, tripHere.due) }
    }
    val onRoad = placing?.of(route, lineStops)
    val progress = remember(lineStops, route, onRoad, focusBus?.lat, focusBus?.lon) {
        if (offRoute) -1f else busProgress(lineStops, route, focusBus, onRoad)
    }
    // How busy the bus usually is (GoogleCrowd), as the trip cards have it: at the stop it was opened from, else at the
    // stop ahead of it, by the code on that stop's sign in Kav's timetable.
    val fromStop = boarding
    val ahead = if (progress >= 0f) progress.toInt() else -1
    val crowdAt = remember(lineStops, tripNet, fromStop, ahead) {
        val net = tripNet ?: return@remember null
        val mine = fromStop?.let { f ->
            lineStops.indices.minByOrNull { metres(f.lat, f.lon, lineStops[it].lat, lineStops[it].lon) }
                ?.takeIf { metres(f.lat, f.lon, lineStops[it].lat, lineStops[it].lon) <= CROWD_STOP_M }
        }
        val i = mine ?: ahead.takeIf { it in lineStops.indices } ?: return@remember null
        val s = lineStops[i]
        // Toward the line's end, as Lines asks: between two stops next to each other Google gives a walk, which names no
        // stop.
        val toward = lineStops.lastOrNull()?.takeIf { i < lineStops.lastIndex } ?: lineStops.getOrNull(i - 1) ?: return@remember null
        val code = net.code.getOrNull(-s.id - 1)?.takeIf { it > 0 } ?: return@remember null
        uk.noammm.kav.data.GoogleCrowd.Stop("$code", s.lat to s.lon, toward.lat to toward.lon) to (mine != null)
    }
    if (uk.noammm.kav.data.GoogleCrowd.enabled && crowdAt != null) LaunchedEffect(crowdAt.first.code) {
        while (true) {
            uk.noammm.kav.data.GoogleCrowd.refreshStops(listOf(crowdAt.first))
            delay(60_000)
        }
    }
    // Or, from Kav's server, how the hour it's due at the stop it was opened from (else now) compares with its line's own
    // hours (KavCrowd), by the route in its vehicle id.
    val kavRoute = focusVehicle?.let { KavLive.routeOf(it.arrival.vehicleId) ?: uk.noammm.kav.data.KavPlan.routeOf(it.arrival.lineId) }
    // Asked at the tap, and the card waits for the answer as it does for the bus's details (ready), so it opens whole.
    var crowdIn by remember(kavRoute) { mutableStateOf(!uk.noammm.kav.data.KavCrowd.enabled || kavRoute == null) }
    if (uk.noammm.kav.data.KavCrowd.enabled && kavRoute != null) LaunchedEffect(kavRoute) {
        uk.noammm.kav.data.KavCrowd.refresh(listOf(kavRoute))
        crowdIn = true
    }
    val crowd = focusVehicle?.let { v ->
        uk.noammm.kav.data.KavCrowd.at(kavRoute, if (v.arrival.stopId == fromStop?.id) v.eta else System.currentTimeMillis() / 1000)
    } ?: crowdAt?.let { (stop, opened) ->
        val v = focusVehicle ?: return@let null
        // At the stop it was opened from, when it's due there; at the stop ahead, about now.
        val at = if (opened && v.arrival.stopId == fromStop?.id) v.eta else System.currentTimeMillis() / 1000
        uk.noammm.kav.data.GoogleCrowd.displayed(uk.noammm.kav.data.GoogleCrowd.levelOf(stop.code, v.number, at), v.routeType == 2)
    }
    // A vehicle tapped on the map opens once its road and stops are in and placed (0.7 s at most), so its card, the
    // map's frame and the fades start together from what they end on; another one while a card is open, or a stop, at once.
    var waited by remember(focus) { mutableStateOf(focus !is LiveFocus.Vehicle) }
    var open by remember { mutableStateOf(focus) }
    // Opened by then, there's nothing left to wait for: said all the same, it made this whole screen again 700 ms after
    // the tap, in the middle of the camera's move when the card had opened late.
    LaunchedEffect(focus) { if (!waited) { delay(700); if (open != focus) waited = true } }
    // Its bus's details (the Bus row, BusKind), asked for at the tap so they're in the card as it opens.
    var fleetIn by remember(tripKey) { mutableStateOf(false) }
    LaunchedEffect(tripKey) { if (tripKey.isNotEmpty()) uk.noammm.kav.data.KavFleet.ask(tripKey); fleetIn = true }
    val ready = route.isNotEmpty() && lineStops.isNotEmpty() && (onRoad != null || route.size < 2) && fleetIn && crowdIn
    // The vehicle the map draws alone (the one kept, the rest faded and gone from it), as the map has it. It waits for
    // the tapped one, or that one would fade out with the rest and come back at once, and the one picked last would
    // stay until it went at once, as if it jumped to the new one; and for the rest to be gone, so the camera's move
    // isn't spent laying a city's vehicles out again on its way.
    var mapKept by remember { mutableStateOf<Long?>(null) }
    val inMap = (focus as? LiveFocus.Vehicle)?.tripId == mapKept
    val openStop = (open as? LiveFocus.Stop)?.let { f -> stopsById[f.id] ?: farStop?.takeIf { it.id == f.id } }
    val openVehicle = if (open is LiveFocus.Vehicle) focusVehicle else null
    // The sheet over the map comes up to half the page for a card, from wherever the list was, and goes back there with
    // the list. Both change at once, and the map is framed over where the sheet ends, so the camera makes one move.
    val sheet = rememberMapSheet(Unit, "live", SheetAt.LOW)
    val listAt = remember { arrayOf(SheetAt.LOW) }
    // The vehicles' glides wait until the camera is there.
    var settling by remember { mutableStateOf(false) }
    val opens = open != focus && opensNow(focus is LiveFocus.Vehicle, open != null, ready, inMap, waited)
    SideEffect {
        if (!opens) return@SideEffect
        if (open == null) listAt[0] = sheet.at
        // One closed where no vehicle shows goes with its line, not once the camera is back: it stayed there alone.
        if ((open == null) != (focus == null)) settling = open !is LiveFocus.Vehicle || model.liveShow != LiveShow.STOPS && !busesAway
        open = focus
        val to = if (focus != null) SheetAt.REST else listAt[0]
        if (sheet.at != to) sheet.to(to)
    }
    LaunchedEffect(open != null) { if (settling) { delay(LIVE_MOTION_MS + 100L); settling = false } }
    val density = LocalDensity.current
    // Where the live data comes from, under an info button instead of on every visit.
    var about by rememberSaveable { mutableStateOf(false) }
    val headerPart = rememberPart("live.header", about) { org.json.JSONObject().put("showingInfo", about) }
    // What the map shows: words, one control, over the map.
    val filters = @Composable {
        val shows = listOf(LiveShow.ALL, LiveShow.TRAFFIC, LiveShow.STOPS)
        KavPart("live.filters", model.liveShow, { org.json.JSONObject().put("show", liveShowKey(model.liveShow)) }, surface = Modifier.glassSurface(K.rCard)) {
            KavSegmented(
                listOf(T("All", "הכול"), T("Vehicles", "כלי רכב"), T("Stops", "תחנות")),
                selected = shows.indexOf(model.liveShow),
                onSelect = { i ->
                    val show = shows[i]
                    if (!uk.noammm.kav.ext.Actions.take(ctx, "live.show") { org.json.JSONObject().put("show", liveShowKey(show)) }) {
                        model.liveShow = show
                    }
                },
                floating = true,
            )
        }
    }
    val two = twoRows(model.here != null)
    val heading = heldWhileHidden { model.heading }
    val up = screenEdges.getTop(LocalDensity.current)
    Box(Modifier.behindStatusBar().fillMaxSize()) { CompositionLocalProvider(LocalPageRoom provides LocalPageRoom.current?.let { IntSize(it.width, it.height + up) }) { MapPage(
        sheet,
        map = { modifier, room ->
            LiveMap(
                here, riderAt, heading, near, vehicles, open, openStop, openVehicle, lineStops, route, kavRoad.missed, onRoad, offRoute, model.liveShow,
                stopsAway = !stopsOn,
                busesAway = busesAway,
                onSeen = { box, rests ->
                    still = rests
                    if (focus !is LiveFocus.Vehicle) seen = listsIn(seen, box, rests, inView.isEmpty())
                },
                asks = opened,
                keep = (focus as? LiveFocus.Vehicle)?.tripId,
                onKept = { mapKept = it },
                following = !moved,
                withMe = withMe,
                onLook = onLook@{ centre, reach ->
                    // A line open shows none of the stops around: where it's looked at isn't where they're looked up.
                    if (centre != null && focus is LiveFocus.Vehicle) return@onLook
                    if (centre != null) gathered = null
                    moved = centre != null
                    // Out past LOOK_REACH_KM, and back in only under LOOK_BACK_KM, so it doesn't flicker at the edge.
                    val busesOut = busesAway
                    busesAway = vehiclesOff(centre?.let { reach / busesWider }, busesAway)
                    zoomedOut = stopsOff(centre?.let { reach / wider }, zoomedOut)
                    // Recentred (no centre), the map goes with the rider; moved by hand, it stays.
                    withMe = centre == null
                    val was = look
                    when {
                        centre == null -> lookAt(null)
                        busesAway -> Unit
                        // Back on, the stops are looked up where the map is now, wherever it was moved meanwhile.
                        busesOut || was == null || looksElsewhere(metres(was.first.first, was.first.second, centre.first, centre.second), reach, was.second) ->
                            lookAt(centre to reach)
                    }
                },
                contentPadding = room,
                // What's around is looked up for the map over the sheet at its lowest, so moving the sheet asks for nothing.
                lookBottom = minOf(room.calculateBottomPadding(), with(density) { sheet.lowest.toDp() }),
                settling = settling,
                modifier = modifier,
                onVehicle = { openVehicle(it) },
                // Listed on the sheet, up enough to see them.
                onGroup = {
                    gathered = it.mapTo(HashSet()) { v -> v.tripId }
                    if (sheet.at == SheetAt.LOW && sheet.rises) sheet.to(SheetAt.REST)
                },
                onStop = { s -> openStop(s) },
                station = { s -> model.net?.let { stationLook(it, -s.id - 1) } },
                stopRef = { s -> model.net?.code?.getOrNull(-s.id - 1)?.takeIf { it > 0 }?.let { "il.mot/gtfs/stop/$it" } },
                recenters = !about,
                // Away while what the (i) opened lies there.
                status = {
                    androidx.compose.animation.AnimatedVisibility(!about, enter = fadeIn(tween(200, delayMillis = 60)), exit = fadeOut(tween(120))) {
                    Column(verticalArrangement = Arrangement.spacedBy(K.gap2)) {
                    // Not while the list on the sheet says the same: that nothing live can be reached.
                    androidx.compose.animation.AnimatedVisibility(
                        busesAway || zoomedOut && model.liveShow != LiveShow.TRAFFIC || !unreached || inView.isNotEmpty() || open != null,
                        enter = fadeIn(tween(200, delayMillis = 60)), exit = fadeOut(tween(120)),
                    ) {
                    // A capsule while it's one line; a wrapped one keeps the tile's corners.
                    var wrapped by remember { mutableStateOf(false) }
                    Column(
                        Modifier.onSizeChanged { wrapped = it.height > with(density) { 36.dp.roundToPx() } }
                            .glassSurface(if (wrapped) K.rTile else K.pill(14.dp)).padding(horizontal = K.gap3, vertical = 6.dp),
                    ) {
                        // One message fades into the next as the chip eases to its size; a count in the same one rolls.
                        val said = when {
                            zoomedOut && (model.liveShow == LiveShow.STOPS || model.liveShow == LiveShow.ALL && !busesAway) -> 4 to T("Zoom in to load stops here", "התקרבו כדי לטעון כאן תחנות")
                            busesAway && model.liveShow == LiveShow.TRAFFIC ->
                                1 to T("Zoom in to see the vehicles here", "התקרבו כדי לראות את כלי הרכב כאן")
                            busesAway -> 2 to T("Zoom in to load stops and vehicles here", "התקרבו כדי לטעון כאן תחנות וכלי רכב")
                            else -> chip[0]?.takeIf { waits } ?: (3 to if (counted) busCount(inView.size) else status())
                        }.also { chip[0] = it }
                        androidx.compose.animation.AnimatedContent(
                            said, contentKey = { it.first },
                            transitionSpec = {
                                (fadeIn(tween(200, delayMillis = 60)) togetherWith fadeOut(tween(120)))
                                    .using(androidx.compose.animation.SizeTransform(clip = false) { _, _ ->
                                        androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)
                                    })
                            },
                            label = "liveStatus",
                        ) { (_, text) -> LiveText(text, style = K.type.caption.tabular) }
                    }
                    }
                    // Until you're found. The map's own button brings it back to you from then on.
                    androidx.compose.animation.AnimatedVisibility(
                        !located,
                        enter = fadeIn(tween(200, delayMillis = 60)) + androidx.compose.animation.expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top),
                        exit = fadeOut(tween(120)) + androidx.compose.animation.shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top),
                    ) {
                        ListRow(
                            T("Use my location", "שימוש במיקום שלי"), Modifier.glassSurface(K.rCard),
                            subtitle = T("Showing central Tel Aviv", "מוצג מרכז תל אביב"),
                            leading = { Icon(Icons.Rounded.MyLocation, contentDescription = null, tint = K.text, modifier = Modifier.size(24.dp)) },
                            onClick = {
                                if (hasLocationPermission(ctx)) { locGranted = true; requestLocationOnce(ctx) { model.locate(it.first, it.second) } }
                                else tap()
                            },
                            chevron = false,
                        )
                    }
                    }
                    }
                },
            )
        },
        header = {
            Column {
                Column(Modifier.padding(horizontal = K.gap4, vertical = K.gap3)) {
                    KavPart(headerPart, surface = Modifier.glassSurface(K.rCard)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(K.gap3), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { filters() }
                            KavIconButton(Icons.Rounded.Info, T("Where live data comes from", "מאיפה המידע בזמן אמת"), { about = !about },
                                floating = true, tint = androidx.compose.animation.animateColorAsState(if (about) K.accentInk else K.text, tween(200), label = "aboutTint").value)
                        }
                    }
                    // An extension's own header in place of Kav's leaves the choice under it.
                    if (headerPart?.replaced != null) Box(Modifier.padding(top = K.gap2)) { filters() }
                }
                // Over the map, taking no room of it: opening it moves nothing.
                Box(Modifier.layout { measurable, constraints ->
                    val p = measurable.measure(constraints)
                    layout(p.width, 0) { p.place(0, 0) }
                }) { LiveAbout(about) }
            }
        },
        least = 250.dp * density.fontScale,
        low = GRABBER + two,
        // The list or the card says so below, whichever is open.
        known = false,
    ) { room ->
        var kept by remember { mutableIntStateOf(3) }
        val below = when {
            open != null -> 0
            // Made ahead, the list is what's made: with Home's vehicles by the time it opens, nothing has to fade.
            !opened -> 3
            loading -> 1
            waits -> kept
            inView.isEmpty() -> 2
            else -> 3
        }
        // Each side of the fade keeps its own: the empty note fades out as the list fades in, and back.
        var listed by remember { mutableStateOf(inView) }
        if (inView.isNotEmpty()) listed = gathered?.let { g -> vehicles.filter { it.tripId in g } }?.takeIf { it.isNotEmpty() } ?: inView
        // While a card is open the list stays made, faded out under it, not touched or read out: made again as the card
        // closes, its rows would take the close's first frames (50 to 70 ms on a phone).
        if (below != 0) kept = below
        val folded = below == 0
        val shown = animateFloatAsState(if (folded) 0f else 1f, if (folded) tween(120) else tween(200, delayMillis = 60), label = "live-list-fade")
        val stands = remember(sheet) { ListStands(sheet) }
        if (below != 0 && (below != 3 || listed.isEmpty())) SideEffect { stands.takes(ListStands.LONG, still) }
        LaunchedEffect(stands.takes, still, folded) { if (still && !folded) stands.settle() }
        Box(Modifier.fillMaxWidth().height(room)) {
            AnimatedContent(
                targetState = kept,
                modifier = Modifier.fillMaxSize()
                    .then(if (folded) Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    } else Modifier)
                    .graphicsLayer { alpha = shown.value },
                transitionSpec = { fadeIn(tween(200, delayMillis = 60)) togetherWith fadeOut(tween(120)) },
                label = "live-list",
            ) { state ->
                // The note goes with the words it had: others came up in it as it faded.
                val said = remember { arrayOf(unreached, busesAway) }
                if (state == kept && !waits) { said[0] = unreached; said[1] = busesAway }
                Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top)
                    .then(if (state == below && state == 3 && listed.isNotEmpty()) with(sheet) { Modifier.sized { px ->
                        // Two shorter than usual stand as any two do.
                        Snapshot.withoutReadObservation { stands.takes(if (listed.size > 1) maxOf(px.toFloat(), sheet.lowest) else px.toFloat(), still) }
                    } } else Modifier)
                    .padding(bottom = if (state == 2) LocalBottomBarInset.current else 0.dp)) {
                    if (state == 1) Box(Modifier.fillMaxWidth().height(two), contentAlignment = Alignment.Center) { LoadingPulse(T("Finding vehicles", "מאתרים כלי רכב")) }
                    else KavPart("live.list", state, { org.json.JSONObject().put("vehicles", if (state == 2) 0 else listed.size) }, inset = K.gap4) {
                        BoxWithConstraints {
                            LiveList(model, sheet, if (state == 2) emptyList() else listed, now, stopsAt.takeIf { model.here != null }, said[0], said[1], narrowRow(maxWidth - K.gap4 * 2),
                                if (state == 2) Modifier else Modifier.fillMaxWidth().padding(horizontal = K.gap4)) { openVehicle(it) }
                        }
                    }
                }
            }
            // The card of what is open, in the list's place. Another stop, or a line picked on the card: one fades to the
            // other. What it lists has the whole sheet when it's pulled up.
            val inset = LocalBottomBarInset.current
            AnimatedContent(
                open, Modifier.fillMaxSize(),
                transitionSpec = { (fadeIn(tween(200, delayMillis = 60)) togetherWith fadeOut(tween(120))).using(null) },
                contentKey = { f ->
                    when (f) {
                        is LiveFocus.Stop -> "stop ${f.id}"
                        is LiveFocus.Vehicle -> "vehicle ${f.tripId}"
                        else -> "none"
                    }
                },
                label = "liveCard",
            ) { f ->
                // Its stops, for a vehicle: how far they go on under what shows.
                val rail = rememberScrollState()
                if (f != null) Box(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).wrapContentHeight(Alignment.Top)
                        .then(if (f == open) with(sheet) { Modifier.holding { rail.maxValue.takeIf { it != Int.MAX_VALUE } ?: 0 } } else Modifier)
                        .padding(bottom = inset + K.gap4),
                ) {
                    Box(Modifier.padding(horizontal = K.gap4).panel(K.rCard)
                        .then(if (f is LiveFocus.Stop) Modifier.animateContentSize(spring(dampingRatio = 1f, stiffness = 500f)) else Modifier)) {
                        when (f) {
                            is LiveFocus.Stop -> {
                                // The ministry's arrivals at the stop, in the shape the card takes.
                                val b = board?.takeIf { it.first == f.id && upSec() - boardAt <= Transit.ESTIMATE_S }?.second
                                val due = remember(b) {
                                    b?.due.orEmpty().associate { d -> Transit.ArrivalKey(f.id, KavLive.tripIdOf(d.key)) to KavLive.dueArrival(d, f.id) }
                                }
                                val dueLines = remember(b) {
                                    b?.due.orEmpty().associate { d -> -d.route to KavLive.lineInfo(b?.lines?.get(d.route), d.number) }
                                }
                                val kinds = remember(b) {
                                    (b?.lines?.values.orEmpty().map { it.type } + 3).associateBy { KavLive.agencyOf(it) }
                                }
                                KavPart("live.stop", f.id, { liveStopArgs(model.net, stopsById[f.id], f.id) }) {
                                LiveStopCard(
                                    stopsById[f.id], f.id, KavLive.fresher(due, followed), dueLines, kinds, b?.lines.orEmpty(), now, b != null, boardMissed,
                                    onStop = (-f.id - 1).takeIf { it in 0 until (model.net?.nStops ?: 0) }?.let { at -> { model.openStation(at) } },
                                    onLine = { r -> openTimetableLine(model, r, -f.id - 1) },
                                    onVehicle = { v -> picked = v; openVehicle(v, from = f.id) },
                                    onClose = { focus = null },
                                    tall = (room - inset - 120.dp * density.fontScale).coerceAtLeast(160.dp),
                                )
                                }
                            }
                            is LiveFocus.Vehicle -> {
                                val v = focusVehicle?.takeIf { it.tripId == f.tripId }
                                KavPart("live.vehicle", f.tripId, { v?.let(::liveVehicleArgs) ?: org.json.JSONObject() }) {
                                    LiveVehicleCard(
                                        v, now, lineStops, progress, reportStops, crowd, offRoute, onLine = openLine, onReport = { model.openReport(it) },
                                        rail, full = sheet.at == SheetAt.FULL,
                                        // Down to the tab bar, however far the sheet is up.
                                        most = { sheet.shows - with(density) { (GRABBER + inset + K.gap4).toPx() } },
                                    ) {
                                        focus = f.from?.let { LiveFocus.Stop(it) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    } } }
}

// Where the live locations come from and what their colors say, opened by the (i) over the map, in the place of the map's
// own chip and button. No glass: with large text it reaches down over the sheet, whose rows showed through its words. It
// scrolls where there isn't room for it between the filters and the tab bar.
@Composable
private fun LiveAbout(open: Boolean) = androidx.compose.animation.AnimatedVisibility(
    open,
    enter = androidx.compose.animation.expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top) + fadeIn(tween(200, delayMillis = 60)),
    exit = androidx.compose.animation.shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
) {
    Row(
        Modifier.padding(horizontal = K.gap4).fillMaxWidth()
            .heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp - 200).coerceAtLeast(120).dp)
            .panel(K.rCard, solid = true).pointerInput(Unit) {}.verticalScroll(rememberScrollState()).padding(K.gap4),
        horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        LiveGlyph(K.realtime, 16.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
            // Where they come from: the live locations' choice in Settings.
            Text(
                when {
                    KavLive.own -> T(
                        "From the Ministry of Transport through your server, about every 15 seconds. A bus shows once it reports where it is.",
                        "ממשרד התחבורה דרך השרת שלכם, בערך כל 15 שניות. אוטובוס מופיע ברגע שהוא מדווח איפה הוא.",
                    )
                    else -> T(
                        "From the Ministry of Transport through Kav's server, about every 15 seconds. A bus shows once it reports where it is.",
                        "ממשרד התחבורה דרך השרת של Kav, בערך כל 15 שניות. אוטובוס מופיע ברגע שהוא מדווח איפה הוא.",
                    )
                },
                style = K.type.subhead,
            )
            FreshnessKey()
        }
    }
}

// What the Live tab's spots are told of a vehicle (live.vehicle, live.vehicle.open): its key as Kav.vehicles gives it,
// its plate, line, mode and where it goes, where it was last and when (seconds since 1970).
private fun liveVehicleArgs(v: Tracked): org.json.JSONObject = org.json.JSONObject().put("key", v.arrival.vehicleId)
    .put("plate", KavLive.plateOf(v.arrival.vehicleId) ?: org.json.JSONObject.NULL).put("line", v.number)
    .put("to", v.line?.destination?.ifBlank { null } ?: org.json.JSONObject.NULL).put("mode", v.routeType)
    .put("lat", v.arrival.lat).put("lon", v.arrival.lon).put("at", v.arrival.sampleUtc)

// And of a stop (live.stop, live.stop.open): its reference, when it is one of the timetable's, and its name.
private fun liveStopArgs(net: uk.noammm.kav.data.Net?, s: Transit.Stop?, id: Int): org.json.JSONObject = org.json.JSONObject()
    .put("stop", net?.code?.getOrNull(-id - 1)?.takeIf { it > 0 }?.let { "il.mot/gtfs/stop/$it" } ?: org.json.JSONObject.NULL)
    .put("name", s?.name ?: org.json.JSONObject.NULL)

// A fade that is seen however slow a frame is: coming in, a frame moves it on by two frames at most, as the stops' (TileMap).
// A city's vehicles come back as a card closes, which has frames of its own to make: by the clock, one slow one among them was
// the whole fade, and they were all there at once.
@Composable
private fun fadeByFrames(on: Boolean, ms: Int): androidx.compose.runtime.State<Float> {
    val to = if (on) 1f else 0f
    val shown = remember { androidx.compose.runtime.mutableFloatStateOf(to) }
    val within by rememberUpdatedState(ms)
    LaunchedEffect(to) {
        val scale = coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor ?: 1f
        var last = 0L
        while (shown.floatValue != to) {
            val at = androidx.compose.runtime.withFrameMillis { it }
            val gone = if (last == 0L) 0L else at - last
            last = at
            shown.floatValue = fadeStep(shown.floatValue, to, gone, within * scale)
        }
    }
    return shown
}

internal fun fadeStep(from: Float, to: Float, goneMs: Long, ms: Float): Float = when {
    ms <= 0f -> to
    to > from -> (from + goneMs.coerceAtMost(32L) / ms).coerceAtMost(to)
    else -> (from - goneMs / ms).coerceAtLeast(to)
}

// The open bus's trip in the timetable: its route there (-1 when it isn't found), its stops, and when it's due at each, in
// seconds since 1970.
private class TripHere(val route: Int, val stops: List<Transit.Stop>, val due: LongArray) {
    companion object { val NONE = TripHere(-1, emptyList(), LongArray(0)) }
}

// Where each stop of a line is along its road, and the road's place by it, worked out once for the road and stops. In their
// order: on a street the road passes twice, each is on its own pass.
internal class StopsOnRoute(val route: List<Pair<Double, Double>>, val stops: List<Transit.Stop>, private val due: LongArray) {
    val along = callsAlong(stops.map { it.lat to it.lon }, route)

    // How far along the road the bus is: where the road passes it more than once, on the pass the timetable has nearest to it by
    // then. On the nearest one, a bus starting out on a round line was often shown near its end.
    fun busAlong(bus: Transit.Arrival): Double {
        val at = bus.lat to bus.lon
        val passes = arrayListOf(alongNext(at, route))
        while (true) { val from = passes.last() + NEXT_PASS_M; passes += alongNext(at, route, from).takeIf { it >= from - 5 } ?: break }
        if (passes.size < 2) return alongRoute(at, route)
        // Not another street beside it that the line takes as well.
        val off = passes.map { a -> pointOnRoute(route, a).let { metres(at.first, at.second, it.first, it.second) } }
        val next = due.indexOfFirst { it > bus.sampleUtc }
        val then = if (next == 0) along.first() else if (next < 0) along.last()
            else along[next - 1] + (along[next] - along[next - 1]) * (bus.sampleUtc - due[next - 1]) / (due[next] - due[next - 1])
        return passes.filterIndexed { i, _ -> off[i] <= off.min() + 15 }.minBy { kotlin.math.abs(it - then) }
    }

    val points = List(stops.size) { pointOnRoute(route, along[it]) }
    fun of(route: List<Pair<Double, Double>>, stops: List<Transit.Stop>) = takeIf { it.route === route && it.stops === stops }
}

private class LineLook(
    val tripId: Long,
    val tint: Color,
    val ahead: List<Pair<Double, Double>>,
    val driven: List<Pair<Double, Double>>,
    // Its whole road; empty while that hasn't come.
    val road: List<Pair<Double, Double>>,
    val stops: List<Pair<Pair<Double, Double>, Boolean>>,
    val from: Pair<Double, Double>?,
)

private fun lineLook(
    tripId: Long, route: List<Pair<Double, Double>>, stops: List<Transit.Stop>, tint: Color,
    bus: Transit.Arrival?, from: Transit.Stop?, onRoad: StopsOnRoute?,
): LineLook {
    val shaped = route.size >= 2
    // The road measured once (alongRoute), the bus placed on it once, and the stops as placed already (onRoad).
    val busAlong = if (bus != null && shaped) onRoad?.busAlong(bus) ?: alongRoute(bus.lat to bus.lon, route) else -1.0
    val (driven, ahead) = if (bus != null && shaped) splitRoute(route, busAlong)
        else emptyList<Pair<Double, Double>>() to route
    val placed = stops.mapIndexed { i, st ->
        if (onRoad == null) (st.lat to st.lon) to false
        else onRoad.points[i] to (busAlong >= 0 && onRoad.along[i] < busAlong)
    }
    return LineLook(tripId, tint, ahead, driven, if (shaped) route else emptyList(), placed, from?.let { onRoute(it.lat to it.lon, route) })
}

@Composable
private fun LiveMap(
    center: Pair<Double, Double>,
    riderAt: Pair<Double, Double>?,
    heading: Float?,
    stops: List<Transit.Stop>,
    vehicles: List<Tracked>,
    focus: LiveFocus?,
    focusStop: Transit.Stop?,
    focusVehicle: Tracked?,
    lineStops: List<Transit.Stop>,
    route: List<Pair<Double, Double>>,
    // Asked for, the road didn't come.
    roadMissed: Boolean,
    onRoad: StopsOnRoute?,
    offRoute: Boolean,
    show: LiveShow,
    // The stops around are off (liveStopsOn): zoomed out too far, or a line picked. Those on the map go too.
    stopsAway: Boolean,
    // Too far out for the vehicles: all but one picked fade out, as with Stops.
    busesAway: Boolean,
    onSeen: (MapSeen, Boolean) -> Unit,
    // Whether it may ask Kav's server for anything yet.
    asks: Boolean,
    // The vehicle tapped, kept in from the tap on while the rest wait to fade, and told once the map has it so.
    keep: Long?,
    onKept: (Long?) -> Unit,
    following: Boolean,
    withMe: Boolean,
    onLook: (Pair<Double, Double>?, Double) -> Unit,
    // What of it the page's buttons and sheet cover.
    contentPadding: PaddingValues,
    lookBottom: Dp,
    settling: Boolean,
    modifier: Modifier,
    onVehicle: (Tracked) -> Unit,
    onStop: (Transit.Stop) -> Unit,
    // A merged mark tapped whose vehicles no zoom can split.
    onGroup: (List<Tracked>) -> Unit,
    // A stop's own mark, for a station or a Metronit stop.
    station: (Transit.Stop) -> StationLook?,
    // A stop's reference, for a native extension's stop look (ext/NativeMap.kt).
    stopRef: (Transit.Stop) -> String?,
    // Whether the map's own button may show.
    recenters: Boolean,
    status: @Composable () -> Unit,
) {
    val reach = with(LocalDensity.current) { 22.dp.toPx() }
    // Marks closer than this on screen merge, and part again past the farther (LiveGroups).
    val mergeAt = with(LocalDensity.current) { GROUP_MERGE_DP.dp.toPx().toDouble() }
    val splitAt = with(LocalDensity.current) { GROUP_SPLIT_DP.dp.toPx().toDouble() }
    // A lone vehicle's mark under a group's (closer than their two rings' reach) goes in that group, and groups whose
    // marks would lie on one another are one.
    val coverAt = with(LocalDensity.current) { (GROUP_MARK_R + VEHICLE_MARK_R).dp.toPx().toDouble() }
    val groupAt = with(LocalDensity.current) { (2 * GROUP_MARK_R).dp.toPx().toDouble() }
    val groupReach = with(LocalDensity.current) { (GROUP_MARK_R + 4f).dp.toPx() }
    // How wide a tapped group's vehicles may spread once zoomed in on it: well inside the map's box.
    val groupFit = with(LocalDensity.current) { 200.dp.toPx().toDouble() }
    var mapZoom by remember { mutableStateOf<Float?>(null) }
    var zoomTo by remember { mutableStateOf<MapZoomTo?>(null) }
    // The groups drawn and their members' places, for taps; the last membership, so groups hold at their edge.
    val grouping = remember { GroupsDrawn() }
    val stopReach = with(LocalDensity.current) { 20.dp.toPx() }
    val from = (focus as? LiveFocus.Vehicle)?.from?.let { id ->
        stops.firstOrNull { it.id == id } ?: lineStops.firstOrNull { it.id == id }
    }
    val spot = (center.first * 300).roundToInt() to (center.second * 300).roundToInt()
    // Once moved by hand the map keeps its key, so nothing reframes it until Reset.
    val pinned = remember { arrayOf(spot) }
    if (following) pinned[0] = spot
    val where = pinned[0]
    // Going with the rider, the map frames the nearest stops around where they are now:
    // back in Kav far from where it was left, the old place's stops were framed with the rider until looked up again,
    // which left the rider at the map's edge, zoomed out, and the map stayed so (Noam, 15 Dec 2026).
    val stopsHere = if (!following) stops else stops.take(BOARD_STOPS).filter { metres(it.lat, it.lon, center.first, center.second) <= 1_500.0 }
    val points = remember(focus, route.isNotEmpty(), lineStops.isNotEmpty(), stopsHere.isEmpty(), following, where, show, offRoute) {
        when {
            focusVehicle != null -> listOfNotNull(focusVehicle.arrival.takeIf { it.hasLocation && !offRoute }?.let { it.lat to it.lon }) +
                listOfNotNull(from?.let { it.lat to it.lon }) + route.ifEmpty { lineStops.map { it.lat to it.lon } }
            focusStop != null && show == LiveShow.STOPS -> listOf(focusStop.lat to focusStop.lon)
            focusStop != null -> listOf(focusStop.lat to focusStop.lon) + vehicles
                .filter { it.arrival.stopId == focusStop.id && it.arrival.hasLocation }
                .map { it.arrival.lat to it.arrival.lon }
            // Each stop and its mirror across the rider: whichever stops are listed, the rider is in the middle.
            following -> stopsHere.flatMap { listOf(it.lat to it.lon, 2 * center.first - it.lat to 2 * center.second - it.lon) } + center
            else -> stops.map { it.lat to it.lon }
        }
    }
    val chosen = focusVehicle?.tripId
    // Stops only still draws a vehicle picked from the list.
    val none = show == LiveShow.STOPS || busesAway
    val shown = if (none) vehicles.filter { it.tripId == chosen } else vehicles
    // What All, Vehicles and Stops leave out fades (TileMap's outStops and outVehicles); only what's shown is tapped.
    // The stops stay sent while hidden (a circle layer at no opacity isn't drawn), so they fade in from the first frame
    // instead of a few frames late; the vehicles are drawn until they're gone and back from where they were.
    // Zoomed out past where stops are looked up (stopsAway), the ones on the map fade out too.
    val stopsShown = animateFloatAsState(if (show != LiveShow.TRAFFIC && !stopsAway) 1f else 0f, tween(240), label = "liveStops")
    val tint = focusVehicle?.let { v ->
        plateFor(v.routeType, v.line?.agencyId ?: -1)?.fill ?: v.operator()?.takeIf(::hued)?.let { onScreen(it, MapInk.light) } ?: MapInk.route
    }
    val bus = focusVehicle?.arrival?.takeIf { it.hasLocation && !offRoute }
    // Its stops wait for its road, and come in as the line gets to them: alone, they read as loose circles (Noam, 31 Dec 2026).
    val waits = route.size < 2 && !roadMissed
    val current = remember(chosen, route, lineStops, onRoad, tint, bus, from, waits) {
        if (chosen == null || tint == null) null
        else lineLook(chosen, route, lineStops.takeUnless { waits }.orEmpty(), tint, bus, from.takeUnless { waits }, onRoad?.of(route, lineStops))
    }
    var last by remember { mutableStateOf<LineLook?>(null) }
    SideEffect { if (current != null) last = current }
    val look = current ?: last
    val lineShown = animateFloatAsState(if (chosen != null) 1f else 0f, liveMotion, label = "lineView")
    // The fade itself is the map's (TileMap focus, read at each frame with the camera's move); what's drawn only
    // changes where it starts and ends: the picked vehicle's road and stops while it's coming or there. What goes
    // stays sent, its layers not drawn while hidden, so it's there at once when it comes back.
    val coming by remember { derivedStateOf { lineShown.value > 0f } }
    // A road that wasn't here when its vehicle's line came into view draws itself along its way, as on a trip's page.
    val roadless = remember { arrayOfNulls<Long>(1) }
    if (look != null && look.road.isEmpty() && coming) roadless[0] = look.tripId
    val routeDraw = rememberRouteDraw(look?.tripId to (look?.road?.isEmpty() != false))
        .takeIf { look != null && look.road.isNotEmpty() && roadless[0] == look.tripId }
    // A vehicle picked is drawn alone, as Stops draws one picked from the list. Once the map has it drawn as itself
    // (solid: out of its group and of the rest's fade) the rest fade quickly and are sent no more, and its card opens
    // and the camera leaves for its line only when the map has it alone (onKept); they're sent again once the camera is
    // back and the line's view has gone (coming). Left on the map unseen, a city's vehicles were laid out again at
    // each zoom level the camera crossed on its way there and back, which took the frames of the move, and they showed
    // for a moment grouped for the zoom it had left.
    val pick = keep ?: chosen
    var solid by remember { mutableStateOf<Long?>(null) }
    // Kav's own engine lays nothing out at a zoom: they're sent as the card begins to close and come back in with the camera's
    // move, where the map had no vehicle on it until the move was over.
    val own = MapEngine.draws(LocalContext.current, uk.noammm.kav.data.MapFile.type)
    val wanted = restWanted(none, pick, solid, coming && !own)
    // Whether the map has the rest (onLiveTaken): they fade in from then, not from when they were sent. On a phone too slow
    // to have the picked one alone by the time its card opens (opensNow's waited), they fade all the same: they lay in one
    // heap over the line's road.
    var othersTaken by remember { mutableStateOf(true) }
    // Out for one picked, they stay unseen as another is picked in its place, though the map has them again until that one is
    // drawn as itself: all of them flashed up between the two.
    val restOut = remember { booleanArrayOf(false) }
    if (pick == null) restOut[0] = false else if (!wanted) restOut[0] = true
    val othersShown = fadeByFrames(wanted && (if (pick != null) pick != chosen && !restOut[0] else othersTaken), if (pick != null) OTHERS_OUT_MS else 240)
    val othersBack by remember { derivedStateOf { othersShown.value >= 1f } }
    val othersGone by remember { derivedStateOf { othersShown.value <= 0f } }
    // The one that was open, held on its own while the rest come back (kept), as Stops is picked before any of them
    // shows: handed to the rest, drawn at no opacity yet, it went in one frame. It fades out where it is instead, drawn
    // alone at an alpha of almost none, which the map steps it down to, and is let go once that's done.
    val held = keptLiveVehicle(keep, chosen, look?.tripId, !none && (coming || (pick == null && wanted && !othersBack)))
    val heldBefore = remember { arrayOfNulls<Long>(1) }
    var leaving by remember { mutableStateOf<Long?>(null) }
    if (wanted || pick != null) { if (leaving != null) leaving = null }
    else if (held == null && heldBefore[0] != null && othersGone) leaving = heldBefore[0]
    heldBefore[0] = held
    LaunchedEffect(leaving) { if (leaving != null) { delay(LEAVE_MS); leaving = null } }
    // Filtering to Stops changes opacity only. Keep the grouped marks in place for the return fade.
    val alone = !wanted && othersGone && (pick != null || coming || leaving != null)
    SideEffect { if (alone) othersTaken = false; if (pick == null) solid = null }
    // The camera goes back to where it was as a vehicle's card closes (TileMap's away), so the rest are grouped again
    // for the zoom they had then from that moment: the picked line's is still the last one told when they return.
    val zoomAtPick = remember { arrayOfNulls<Float>(1) }
    LaunchedEffect(chosen != null) { if (chosen != null) zoomAtPick[0] = mapZoom else zoomAtPick[0]?.let { mapZoom = it } }
    val extLook = uk.noammm.kav.ext.NativeMap.version.collectAsState().value
    // Every stop is drawn, none thinned out as the map zooms: they all stay and go together (stopsAway).
    val density = LocalDensity.current
    val geometry = remember(stops, center, MapInk.bg, MapInk.muted, MapInk.routeIdle, MapInk.accent, MapInk.icons, look, coming, extLook, density) {
        val lines = ArrayList<MapLine>()
        val dots = ArrayList<MapDot>()
        val marks = ArrayList<MapMarker>()
        val images = HashMap<String, androidx.compose.ui.graphics.ImageBitmap>()
        val styled = uk.noammm.kav.ext.NativeMap.hasStopLook
        stops.forEach { st ->
            // A native extension's look for Kav's stops: its icon in the dot's place, or the dot in its colours.
            val x = if (styled) stopRef(st)?.let { uk.noammm.kav.ext.NativeMap.stopLook(it, st.name, st.lat, st.lon) } else null
            val icon = x?.icon
            if (icon != null) {
                val name = "kav-ext-stop-${System.identityHashCode(icon)}"
                images.getOrPut(name) { icon.asImageBitmap() }
                marks += MapMarker(st.lat, st.lon, name)
                return@forEach
            }
            if (x == null) station(st)?.let { look ->
                val (name, image) = stationMark(look, density.density)
                images[name] = image
                marks += MapMarker(st.lat, st.lon, name)
                return@forEach
            }
            dots += MapDot(st.lat, st.lon, x?.let { Color(it.fill) } ?: MapInk.bg, 6f, fade = FOCUS_OUT)
            dots += MapDot(st.lat, st.lon, Color.Transparent, 4.2f, x?.let { Color(it.ring) } ?: MapInk.muted, 1.6f, fade = FOCUS_OUT)
        }
        if (look != null && coming) {
            look.ahead.takeIf { it.size >= 2 }?.let { lines += MapLine(it, look.tint, 5f, casing = 9f, leg = 0) }
            look.driven.takeIf { it.size >= 2 }?.let { lines += MapLine(it, MapInk.routeIdle, 5f, casing = 9f, leg = 0) }
            look.stops.forEach { (at, passed) ->
                dots += MapDot(at.first, at.second, MapInk.bg, 6f, fade = FOCUS_IN)
                dots += MapDot(at.first, at.second, Color.Transparent, 3.5f, if (passed) MapInk.routeIdle else look.tint, 2f, fade = FOCUS_IN)
            }
            look.from?.let { f -> dots += boardingDots(f, look.tint).map { it.copy(fade = FOCUS_IN) } }
        }
        MapGeometry(lines = lines, dots = dots, markers = marks, images = images, route = if (look != null && coming) listOf(look.road) else emptyList())
    }
    // Rebuild when positions, selection or displayed colours change; ticking ages alone need no source upload.
    // The one that was picked stays as it is until the rest are back around it, or it would fade in again with them.
    val kept = held ?: leaving
    val drawnVehicles = if (alone) vehicles.filter { it.tripId == kept } else vehicles
    val second = rememberAging(drawnVehicles to asks)
    val freshness = remember(drawnVehicles, second) {
        drawnVehicles.map { freshnessOf(it.arrival.sampleUtc, second) }
    }
    // Keep the first distance for each bus: live updates and glides must never swap which overlapping bus is on top.
    val distances = remember { HashMap<Long, Double>() }
    // Keyed on the vehicles drawn, not on the switch: sent again as the fade began, the map placed their marks anew and
    // most of them blinked out instead of fading.
    // The vehicles on their own first: grouped again for another zoom, only what the groups are is worked out again.
    val lots = remember(drawnVehicles, kept, leaving, density, freshness, MapInk.icons) {
        val ordered = drawnVehicles.sortedWith(compareByDescending<Tracked> { v ->
            distances.getOrPut(v.tripId) { metres(center.first, center.second, v.arrival.lat, v.arrival.lon) }
        }.thenBy { it.tripId })
        val names = ordered.associate { it.tripId to it.kav?.name.orEmpty() }
        val g = vehicleGeometry(ordered.map { it.arrival to modeOf(it.routeType) }, density,
            routeName = { names[it.tripId].orEmpty() },
            alpha = { a -> if (a.tripId == leaving) LEAVE_ALPHA else 1f }, fade = { a -> if (a.tripId == kept) 0 else FOCUS_OUT })
        val images = HashMap<String, androidx.compose.ui.graphics.ImageBitmap>()
        // Placement matches by image key and position. Neighbouring buses must not borrow each other's identity. The look
        // is in the name too: the map kept drawing an image added again under the same name, so a bus whose report went
        // fresh kept its old colour under a glow of the new one.
        val markers = g.markers.map { m ->
            val name = "kav-live-${m.id}~${m.icon}"
            images[name] = g.images.getValue(m.icon)
            m.copy(icon = name)
        }
        val points = ordered.associate { vehicleMarkId(it.arrival) to GroupPoint(vehicleMarkId(it.arrival), it.arrival.lat, it.arrival.lon) }
        LiveLot(g.copy(markers = markers, images = images), points, ordered.associate { vehicleMarkId(it.arrival) to it.arrival.sampleUtc }, second)
    }
    // Where marks would lie on one another, one mark for them all: never the vehicle followed or opened.
    val keepOut = remember(drawnVehicles, kept, chosen) {
        drawnVehicles.filter { it.tripId == kept || it.tripId == chosen }.mapTo(HashSet()) { vehicleMarkId(it.arrival) }
    }
    val groupsAt = { lot: LiveLot, z: Float, keep: Set<String>, membership: Map<String, String>, cores: Map<String, String> ->
        groupVehicles(lot.points.values.toList(), z.toDouble(), mergeAt, splitAt, keep, membership, coverPx = coverAt, groupPx = groupAt, cores = cores)
    }
    // Grouped off the main thread for each zoom the fingers pass, the newest first: a city's vehicles take several ms. What
    // has changed by the time it's done is worked out where it's drawn, as with new places.
    val lotNow by rememberUpdatedState(lots)
    val keepNow by rememberUpdatedState(keepOut)
    val groupsNow by rememberUpdatedState(groupsAt)
    val zooms = remember { kotlinx.coroutines.channels.Channel<Float>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    LaunchedEffect(Unit) {
        for (z in zooms) {
            val was = mapZoom
            if (z == was) continue
            val lot = lotNow; val keep = keepNow; val from = grouping.membership; val cores = grouping.cores; val group = groupsNow
            val made = System.nanoTime()
            val groups = withContext(Dispatchers.Default) { group(lot, z, keep, from, cores) }
            if (android.util.Log.isLoggable("KavMap", android.util.Log.DEBUG)) android.util.Log.d("KavMap", String.format(java.util.Locale.US,
                "grouped %d vehicles for zoom %.2f off the main thread in %.1f ms", lot.points.size, z, (System.nanoTime() - made) / 1e6))
            // Meanwhile a group was tapped, or a card closed: grouped for where that goes.
            if (mapZoom != was) continue
            grouping.ahead = GroupsAhead(lot, z, keep, from, groups)
            mapZoom = z
            // Its new marks are whole before they're grouped again (crossing): the zoom the fingers have got to by then.
            delay(COME_MS.toLong() + 20)
        }
    }
    val moving = remember(lots, mapZoom) {
        val points = lots.points
        val groups = grouping.ahead?.takeIf { it.lot === lots && it.zoom == mapZoom && it.keep == keepOut && it.from === grouping.membership }?.groups
            ?: mapZoom?.let { z -> groupsAt(lots, z, keepOut, grouping.membership, grouping.cores) }.orEmpty()
        grouping.ahead = null
        grouping.groups = groups; grouping.places = points; grouping.membership = groups.membership(); grouping.cores = groups.cores()
        if (android.util.Log.isLoggable("KavMap", android.util.Log.DEBUG)) mapZoom?.let { z ->
            val k = Geo.SIZE * Math.pow(2.0, z.toDouble())
            var closest = Double.MAX_VALUE
            for (a in groups.indices) for (b in a + 1 until groups.size) closest = minOf(closest,
                kotlin.math.hypot(Geo.x(groups[a].lon) - Geo.x(groups[b].lon), Geo.y(groups[a].lat) - Geo.y(groups[b].lat)) * k)
            android.util.Log.d("KavMap", String.format(java.util.Locale.US, "groups: %d at zoom %.2f, closest two marks %.0f px (%.0f apart at least)", groups.size, z, closest, groupAt))
        }
        val images = HashMap(lots.g.images)
        lots.g.merged(groups) { group ->
            val tint = mapFreshColour(freshnessOf(group.ids.maxOf { lots.samples[it] ?: 0L }, lots.second))
            val (name, image) = groupMark(group.ids.size, tint, density)
            images[name] = image
            name to tint.copy(alpha = .2f)
        }.let { it.copy(images = images) }
    }
    // The roads of the vehicles alone on the map asked ahead before the others', from the middle of where it looks: those are
    // the ones a tap opens.
    var looksAt by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val lone = remember(moving, looksAt) {
        val grouped = grouping.groups.flatMapTo(HashSet()) { it.ids }
        val (lat, lon) = looksAt ?: center
        drawnVehicles.filter { vehicleMarkId(it.arrival) !in grouped }.sortedBy { metres(lat, lon, it.arrival.lat, it.arrival.lon) }
            .mapNotNull { KavLive.routeOf(it.arrival.vehicleId)?.takeIf { r -> r > 0 } }.distinct().take(48)
    }
    if (asks) LaunchedEffect(lone) { if (chosen == null) withContext(Dispatchers.Default) { KavLive.shapesAhead(onMap = lone) } }
    // The rider as navigation draws them, an arrow the way the phone faces, gliding from fix to fix as the vehicles do.
    val me = remember(riderAt, heading != null, density, K.look, MapInk.icons) {
        riderArrowGeometry(riderAt, heading?.let { 0f }, density)
    }
    // Selection updates independently of vehicle positions and group animations.
    val selection = remember(focusStop, extLook, MapInk.bg, MapInk.accent, MapInk.icons, density) {
        focusStop?.let { st ->
            val x = if (uk.noammm.kav.ext.NativeMap.hasStopLook) stopRef(st)?.let { uk.noammm.kav.ext.NativeMap.stopLook(it, st.name, st.lat, st.lon) } else null
            val (name, image) = (if (x == null) station(st) else null)?.let { stationMark(it, density.density, picked = true) } ?: pickedStopMark(x, density)
            MapMarker(st.lat, st.lon, name) to image
        }
    }
    val restImages = remember { arrayOf<Map<String, androidx.compose.ui.graphics.ImageBitmap>>(emptyMap()) }
    val live = remember(moving, me) {
        val meHalos = me.halos.map { it.copy(radius = VEHICLE_HALO_R) }
        // The rest's images stay named while one is drawn alone: the map lets go of images no update names, and has
        // every tile of every source laid out again when it does, then takes each one in again as they return.
        if (!alone) restImages[0] = moving.images
        moving.copy(halos = meHalos,
            images = (if (alone) restImages[0] else emptyMap()) + moving.images + me.images, together = true)
            .also { grouping.byLive[it] = GroupsDrawn.Shown(grouping.groups, grouping.places, grouping.membership) }
    }
    // A merged mark tapped: in as far as it opens (into smaller groups or its vehicles), but never past where they all
    // still fit on the map; a group no zoom would open is listed instead.
    fun openGroup(group: VehicleGroup, places: Map<String, GroupPoint>) {
        val members = group.ids.mapNotNull { places[it] }
        val deepest = (Geo.MAX_Z + Geo.OVER).toDouble()
        val opens = openZoom(members, (mapZoom ?: 0f).toDouble(), mergeAt, splitAt, deepest, coverAt, groupAt,
            group.ids.zip(group.cores).toMap())
        val z = minOf(opens ?: deepest, fitZoom(members, groupFit))
        if ((opens != null || z < deepest) && z >= (mapZoom ?: 0f) + 0.25) {
            zoomTo = MapZoomTo(group.lat, group.lon, z.toFloat())
            // Grouped at once for where the camera's going, so its marks part as it zooms in, not once it has rested.
            mapZoom = z.toFloat()
        } else onGroup(drawnVehicles.filter { vehicleMarkId(it.arrival) in group.ids })
    }
    // Not drawn while one vehicle is picked or only the stops show, so a tap there is for what is.
    val noGroups = chosen != null || none
    TileMap(
        points, modifier, focusKey = focus ?: where,
        recenterOn = center,
        contentPadding = contentPadding,
        lookBottom = lookBottom,
        settling = settling,
        moveMs = LIVE_MOTION_MS,
        geometry = geometry,
        draw = routeDraw,
        focus = { lineShown.value },
        outStops = { stopsShown.value },
        outVehicles = { othersShown.value },
        onLook = { centre, reach -> looksAt = centre; onLook(centre, reach) },
        lookDelayMs = LOOK_DELAY_MS,
        onSeen = onSeen,
        // The first at once, or they come in ungrouped.
        onZoom = { if (mapZoom == null) mapZoom = it else zooms.trySend(it) },
        zoomTo = zoomTo,
        away = focus,
        moved = !following,
        live = live,
        selection = selection,
        rider = me.markers.firstOrNull(),
        riderHeading = heading,
        // Taps go by the groups the map shows: those of the geometry it has taken, not ones worked out since.
        onLiveTaken = { g ->
            grouping.byLive[g]?.let { grouping.shown = it }
            if (g === live) {
                solid = kept
                if (alone || kept == null) onKept(kept)
                if (!alone) othersTaken = true
            }
        },
        followRider = withMe && following && focus == null,
        // The marks drawn under the finger: the nearest that's a vehicle shown or a group (none while a vehicle's
        // picked) is opened. Anything else (a picked stop's ring, the rider) goes on to the taps by place below.
        onLiveMarks = marks@{ ids ->
            for (raw in ids) {
                val id = raw.substringBefore(':')
                if (id.startsWith(GROUP_ID)) {
                    if (noGroups) continue
                    val key = id.removePrefix(GROUP_ID)
                    val drawn = grouping.shown
                    drawn.groups.firstOrNull { it.key == key }?.let { openGroup(it, drawn.places); return@marks true }
                    grouping.groups.firstOrNull { it.key == key }?.let { openGroup(it, grouping.places); return@marks true }
                    continue
                }
                val vehicle = (if (chosen == null) shown else shown.filter { it.tripId == chosen }).firstOrNull { vehicleMarkId(it.arrival) == id }
                if (vehicle != null) { onVehicle(vehicle); return@marks true }
            }
            false
        },
        onTap = tap@{ at, proj ->
            // A merged mark: zoomed in about it until it splits, or its vehicles listed where none can.
            val drawn = grouping.shown
            val group = if (noGroups) null else groupTapped(drawn.groups, at, groupReach) { la, lo -> proj.point(la, lo) }
            if (group != null) {
                openGroup(group, drawn.places)
                return@tap
            }
            // Not a vehicle merged into a group: its own mark isn't drawn.
            val merged = drawn.membership.keys
            val tappable = if (chosen == null) shown.filter { vehicleMarkId(it.arrival) !in merged } else shown.filter { it.tripId == chosen }
            val vehicle = tappable.map { it to (proj.point(it.arrival.lat, it.arrival.lon) - at).getDistance() }
                .filter { it.second <= reach }.minByOrNull { it.second }?.first
            if (vehicle != null) onVehicle(vehicle)
            else (if (chosen != null) lineStops.takeUnless { waits }.orEmpty() else if (show == LiveShow.TRAFFIC || stopsAway) emptyList() else stops)
                .map { it to (proj.point(it.lat, it.lon) - at).getDistance() }
                .filter { it.second <= stopReach }.minByOrNull { it.second }?.first
                ?.let(onStop)
        },
        keepZoom = show == LiveShow.STOPS && focusStop != null,
        refitOnResize = false,
        recenterControl = recenters,
        extOn = "live", name = "Live",
        status = status,
    )
}

enum class LiveShow { STOPS, TRAFFIC, ALL }

// A picked stop's mark: Kav's own, a ring of the accent on the map's ground, larger than the rings around it;
// an extension's dot, the same in its colour; an extension's icon (a pin, a square), the icon half again as big with the map's ground
// round its outline, so the mark keeps the shape it has on the map.
internal fun pickedStopMark(x: kav.kavapp.api.KavMap.Look?, density: androidx.compose.ui.unit.Density): Pair<String, androidx.compose.ui.graphics.ImageBitmap> {
    val d = density.density
    val bg = MapInk.bg.toArgb()
    val icon = x?.icon
    if (icon != null) {
        val name = "kav-stop-picked-${System.identityHashCode(icon)}-$bg"
        val w = (icon.width * 1.5f).toInt().coerceAtLeast(1); val h = (icon.height * 1.5f).toInt().coerceAtLeast(1)
        val edge = 2.5f * d
        val out = android.graphics.Bitmap.createBitmap(w + 2 * edge.toInt() + 2, h + 2 * edge.toInt() + 2, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val big = android.graphics.Bitmap.createScaledBitmap(icon, w, h, true)
        val left = (out.width - w) / 2f; val top = (out.height - h) / 2f
        // The outline: the icon's own shape in the ground's colour, stamped round it.
        val shape = big.extractAlpha()
        val ground = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = bg }
        for (k in 0 until 16) {
            val a = k * Math.PI / 8
            c.drawBitmap(shape, left + (edge * kotlin.math.cos(a)).toFloat(), top + (edge * kotlin.math.sin(a)).toFloat(), ground)
        }
        c.drawBitmap(big, left, top, null)
        return name to out.asImageBitmap()
    }
    val fill = x?.let { Color(it.fill) } ?: MapInk.accent
    val name = "kav-stop-picked-dot-${fill.toArgb()}-$bg"
    val r = 10.5f * d
    val out = android.graphics.Bitmap.createBitmap((2 * r).toInt() + 2, (2 * r).toInt() + 2, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(out)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val mid = out.width / 2f
    p.color = bg; c.drawCircle(mid, mid, r, p)
    p.color = fill.toArgb(); c.drawCircle(mid, mid, 8.5f * d, p)
    p.color = bg; c.drawCircle(mid, mid, 5.5f * d, p)
    return name to out.asImageBitmap()
}

// Live's vehicles as marks of their own, before any are grouped: their picture, places, reports' times and when it was made.
private class LiveLot(val g: MapGeometry, val points: Map<String, GroupPoint>, val samples: Map<String, Long>, val second: Long)

// The groups of a lot at a zoom, worked out before it's drawn, and what they were worked out from.
private class GroupsAhead(val lot: LiveLot, val zoom: Float, val keep: Set<String>, val from: Map<String, String>, val groups: List<VehicleGroup>)

// The Live map's merged marks as last drawn, their vehicles' places (for taps) and who was with whom (so a group holds at
// its edge, LiveGroups).
private class GroupsDrawn {
    var ahead: GroupsAhead? = null
    var groups = emptyList<VehicleGroup>()
    var places = emptyMap<String, GroupPoint>()
    var membership = emptyMap<String, String>()
    var cores = emptyMap<String, String>()
    class Shown(val groups: List<VehicleGroup>, val places: Map<String, GroupPoint>, val membership: Map<String, String>)
    // Each live geometry's groups, and those of the one the map last took in (what it draws, and taps go by).
    val byLive = java.util.WeakHashMap<MapGeometry, Shown>()
    var shown = Shown(emptyList(), emptyMap(), emptyMap())
}

@Composable
private fun LinePlate(v: Tracked, min: Dp = 0.dp) {
    val agency = v.line?.agencyId ?: -1
    val plate = plateFor(v.routeType, agency) ?: operatorPlate(sababusColor(v.number) ?: v.operator())
    // The strip look for buses, when chosen in Settings.
    BadgeLookSwitch(K.lineBadgeAppearance == LineBadgeAppearance.STRIP && plateFor(v.routeType, agency) == null) { strip ->
        if (strip) {
            LinePlateBadge(v.number, Mode.BUS, plate, Modifier.widthIn(min = min, max = 160.dp), glyph = { ink, size -> AgencyMark(v.routeType, agency, ink, size) },
                look = LineBadgeAppearance.STRIP)
        } else Row(
            Modifier.widthIn(min = min).clip(RoundedCornerShape(K.rBadge)).background(plate?.fill ?: K.plate)
                .border(1.dp, plate?.edge ?: Color.Transparent, RoundedCornerShape(K.rBadge))
                .padding(start = 6.dp, end = 8.dp, top = 3.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            AgencyMark(v.routeType, agency, plate?.ink ?: K.muted, 15.dp)
            Spacer(Modifier.width(5.dp))
            Text(
                sababusLabel(v.number) ?: v.number, fontSize = 16.sp, color = plate?.ink ?: K.text, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp),
            )
        }
    }
}

private fun stopName(name: String?) = name?.ifBlank { null }?.let(::shownName) ?: "…"

@Composable
private fun LiveList(
    model: KavModel, sheet: MapSheet, vehicles: List<Tracked>, now: Long, from: Pair<Double, Double>?, unreached: Boolean, away: Boolean, narrow: Boolean, modifier: Modifier, onSelect: (Tracked) -> Unit,
) {
    if (vehicles.isEmpty()) {
        // Nothing near: a quiet line in the middle of the space, the why behind the (i) at the top.
        Column(
            modifier.fillMaxWidth().then(if (K.skin?.background != null) Modifier.background(K.surface) else Modifier).padding(K.gap6),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(K.gap2),
        ) {
            LiveGlyph(K.textTertiary, 28.dp)
            ChangingText(
                if (unreached && KavLive.feedDown) T(
                    "The Ministry of Transport's live feed is down. Times are from the timetable.",
                    "המידע בזמן אמת של משרד התחבורה לא פועל. הזמנים הם לפי לוח הזמנים.",
                )
                else if (unreached) T("Live locations can't be reached right now", "אין כרגע גישה למיקומים בזמן אמת")
                else if (away) T("Zoom in to see the vehicles here", "התקרבו כדי לראות את כלי הרכב כאן")
                else T("No vehicles nearby right now", "אין כרגע כלי רכב בסביבה"),
            ) { Text(it, style = K.type.body, color = K.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
        return
    }
    // The freshest positions first: green, then yellow, then red, each kept in its own order. Put in order again only
    // when a report comes or one turns, not at every second's count.
    val fresh = vehicles.map { freshnessOf(it.arrival.sampleUtc, now) }
    val sorted = remember(vehicles, fresh) { vehicles.indices.sortedBy { fresh[it].ordinal }.map(vehicles::get) }
    // The list keeps its place as vehicles change order. Kept by vehicle, it would follow the first one down the list
    // as its position aged, and scroll on by itself.
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    TopOnTap(model, uk.noammm.kav.Tab.Live) {
        if (sheet.at == SheetAt.FULL) sheet.lower()
        state.animateScrollToItem(0)
    }
    val order = remember(sorted) { sorted.map { it.tripId } }
    // Those that came last of all: uncovered by the card's edge, they are there at once.
    val were = remember { arrayOf(emptyList<Long>()) }
    val added = remember(order) { (order.indexOfLast { it in were[0] } + 1).also { were[0] = order } }
    val shownOrder = remember { arrayOfNulls<List<Long>>(1) }
    SideEffect {
        if (shownOrder[0] != order && !state.isScrollInProgress) {
            state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        }
        shownOrder[0] = order
    }
    // The rows share one card, each drawing its own part of it: as they glide past each other to new places (one coming
    // in from below the list the furthest), the page would show between them. The card is drawn whole behind them, from
    // the first row to the last as laid out, so the rows move over it.
    val surface = K.surface
    val radius = K.rCard
    val scope = rememberCoroutineScope()
    val edge = remember { CardEdge(scope) }
    fun androidx.compose.ui.unit.Density.end(height: Int) = state.layoutInfo.run {
        val last = visibleItemsInfo.lastOrNull() ?: return@run 0f
        if (last.index == totalItemsCount - 1) (last.offset + last.size - viewportStartOffset).toFloat() else height + radius.toPx()
    }
    fun androidx.compose.ui.unit.Density.under() = sheet.fills - GRABBER.toPx() + radius.toPx()
    val backed = modifier.layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        Snapshot.withoutReadObservation { edge.goes(minOf(end(p.height), under()), order) }
        layout(p.width, p.height) { p.place(0, 0) }
    }.drawWithContent {
        val first = state.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@drawWithContent drawContent()
        val r = radius.toPx()
        val top = if (first.index == 0) (first.offset - state.layoutInfo.viewportStartOffset).toFloat() else -r
        val bottom = end(size.height.toInt()).let { if (edge.short == 0f) it else minOf(it, under()) - edge.short }
        val card = androidx.compose.ui.geometry.RoundRect(0f, top, size.width, maxOf(top, bottom), androidx.compose.ui.geometry.CornerRadius(r))
        clipRect { drawRoundRect(surface, androidx.compose.ui.geometry.Offset(0f, top), androidx.compose.ui.geometry.Size(card.width, card.height), card.topLeftCornerRadius) }
        // Within it: rows that change places have the corners of their new ones from the start, and it had none meanwhile.
        clipPath(androidx.compose.ui.graphics.Path().apply { addRoundRect(card) }) { this@drawWithContent.drawContent() }
    }
    LazyColumn(backed, state = state, contentPadding = PaddingValues(
        top = K.gap1, bottom = K.gap4 + LocalBottomBarInset.current,
    )) {
        itemsIndexed(sorted, key = { _, it -> it.tripId }) { i, v ->
            val a = v.arrival
            val ageS = (now - a.sampleUtc).coerceAtLeast(0)
            val tint = androidx.compose.animation.animateColorAsState(
                freshColour(freshnessOf(a.sampleUtc, now)), tween(300), label = "fresh",
            )
            // A vehicle that comes into the list fades in, one that leaves fades out, and the rest glide to their places.
            // Its counters roll every second, and that redraw stays in the row rather than the whole tab and its glass.
            Row(
                Modifier.animateItem(
                    fadeInSpec = if (i < added) tween(220, delayMillis = 60) else null,
                    placementSpec = spring(
                        dampingRatio = 1f, stiffness = 500f,
                        visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold,
                    ),
                    fadeOutSpec = tween(150),
                ).ownDamage(fades = true).fillMaxWidth().groupItem(i == 0, i == sorted.lastIndex)
                    .clickable(role = Role.Button) { onSelect(v) }
                    .padding(horizontal = K.gap4, vertical = K.gap3),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(K.gap3),
            ) {
                val words: @Composable ColumnScope.() -> Unit = {
                    Text(
                        v.line?.destination?.ifBlank { null }?.let { T("to ${shownName(it)}", "אל ${shownName(it)}") }
                            ?: if (v.pending) T("Looking up the line…", "מאתרים את הקו…") else T("Line ${numberSaid(v.number)}", "קו ${numberSaid(v.number)}"),
                        style = K.type.body,
                    )
                    // Where it is rolls to the new distance or time at each refresh. How far from the rider, only when Kav knows
                    // where they are and not the place it shows meanwhile.
                    val atStop = a.stopId >= 0 || v.stop != null
                    if (atStop || from != null) LiveText(
                        if (!atStop && from != null) {
                            val far = distanceLabel(metres(from.first, from.second, a.lat, a.lon))
                            T("$far from you", "$far מכם")
                        } else "${stopName(v.stop?.name)} · ${whenLabel(v.eta, now)}",
                        style = K.type.subhead, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                val age: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap1)) {
                        LiveGlyph(tint, 12.dp)
                        TickText(ageShown(ageS), K.type.caption.tabular, K.textSecondary, said = ageSaid(ageS))
                    }
                }
                if (narrow) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(K.gap1)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
                        LinePlate(v)
                        age()
                    }
                    Column(content = words)
                } else {
                    LinePlate(v, listPlateWidth() + 4.dp)
                    Column(Modifier.weight(1f), content = words)
                    age()
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

// Whether a card is too narrow for a line's number, its name and what stands at the row's end side by side, as in large
// text or in the panel of a phone on its side: the name then goes under them, rather than breaking to a few letters a line.
@Composable
private fun narrowRow(card: Dp) = card < 250.dp * LocalDensity.current.fontScale

@Composable
private fun CardClose(onClose: () -> Unit) {
    KavIconButton(Icons.Rounded.Close, T("Close", "סגירה"), onClose, size = 36.dp)
}

// The part of a card's top that leads on to a page of its own, with a chevron at its end; plain with nowhere to go. The
// chevron keeps its place until then, so nothing moves as it fades in.
@Composable
private fun CardLink(label: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.tapRoom(RoundedCornerShape(K.rTile),
            if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = onClick) else Modifier)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        val shown by animateFloatAsState(if (onClick != null) 1f else 0f, tween(200), label = "cardLink")
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.textTertiary,
            modifier = Modifier.size(20.dp).graphicsLayer { alpha = shown },
        )
    }
}

@Composable
private fun LiveVehicleCard(
    v: Tracked?, now: Long, stops: List<Transit.Stop>, progress: Float, reportStops: List<ReportStop>, crowd: uk.noammm.kav.data.GoogleCrowd.Crowd?,
    offRoute: Boolean,
    // Its line's page, once its trip is found in the timetable.
    onLine: (() -> Unit)?,
    onReport: (ReportFor) -> Unit,
    // Its stops' scroll, whether the sheet is all the way up, and how tall the card is at most, in px.
    rail: androidx.compose.foundation.ScrollState,
    full: Boolean,
    most: () -> Float,
    onClose: () -> Unit,
) {
    var last by remember { mutableStateOf(v) }
    if (v != null) last = v
    val shown = v ?: last
    HeadAndRail(most, { Column(Modifier.fillMaxWidth().animateContentSize(spring(dampingRatio = 1f, stiffness = 500f))) {
        if (shown == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Note(T("This vehicle is no longer reporting.", "כלי הרכב הזה כבר לא משדר מיקום."), Modifier.weight(1f))
                CardClose(onClose)
            }
            return@Column
        }
        val a = shown.arrival
        // Reporting it to the ministry: a flag beside the close, as on a ride and a line. A train on the form's own
        // questions for trains (ReportFor.train), a light rail on the same as Jerusalem's or Gush Dan's by where it is.
        val mode = modeOf(shown.routeType)
        val report: Pair<String, () -> ReportFor>? = shown.line?.let { line ->
            when (mode) {
                Mode.TRAIN -> T("Report this train", "דיווח על הרכבת הזו") to {
                    ReportFor(
                        line = shown.number, agency = "",
                        origin = line.origin, destination = line.destination, stops = reportStops, at = now, train = true,
                    )
                }
                Mode.TRAM, Mode.SUBWAY -> T("Report this light rail", "דיווח על הרכבת הקלה") to {
                    ReportFor(
                        line = shown.number, agency = "",
                        origin = line.origin, destination = line.destination, stops = reportStops, at = now, train = true,
                        trainType = lightRailType(if (a.hasLocation) a.lat to a.lon else null),
                    )
                }
                Mode.BUS -> T("Report this bus", "דיווח על האוטובוס הזה") to {
                    val kav = shown.kav
                    ReportFor(
                        line = shown.number, agency = "",
                        origin = line.origin, destination = line.destination,
                        stops = reportStops,
                        plate = KavLive.plateOf(a.vehicleId), at = now,
                        near = if (a.hasLocation) a.lat to a.lon else null,
                        towns = kav?.let { it.fromCity to it.toCity },
                        operatorId = kav?.agency, direction = kav?.name?.let(::ministryDirection),
                    )
                }
                else -> null
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = K.gap3)) {
            val narrow = narrowRow(maxWidth + K.gap4 * 2)
            val ends: @Composable RowScope.() -> Unit = {
                Column(Modifier.weight(1f)) {
                    shown.line?.destination?.ifBlank { null }?.let(::shownName)?.let {
                        Text(T("to $it", "אל $it"), fontSize = 14.sp, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    shown.line?.origin?.ifBlank { null }?.let(::shownName)?.let {
                        Text(T("from $it", heJoin("מ", it)), fontSize = 12.sp, color = K.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(K.gap1)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                    if (narrow) Box(Modifier.weight(1f)) { LinePlate(shown) }
                    else CardLink(T("Show the line", "הצגת הקו"), onLine, Modifier.weight(1f)) {
                        LinePlate(shown)
                        Spacer(Modifier.width(K.gap3))
                        ends()
                    }
                    report?.let { (label, form) -> KavIconButton(Icons.Rounded.OutlinedFlag, label, { onReport(form()) }, size = 36.dp) }
                    CardClose(onClose)
                }
                if (narrow) CardLink(T("Show the line", "הצגת הקו"), onLine, Modifier.fillMaxWidth()) { ends() }
            }
        }
        val (headline, shade) = when {
            a.vehicleStatus == 3 -> T("Not departed yet", "טרם יצא") to K.dim
            !a.hasLocation -> T("No live location right now", "אין כרגע מיקום בזמן אמת") to K.dim
            offRoute -> T("Reported location is off this route", "המיקום שדווח נמצא מחוץ למסלול הזה") to K.problem
            else -> locationHeadline(a.sampleUtc, now)
        }
        // A new state eases to its colour.
        val tint = androidx.compose.animation.animateColorAsState(shade, tween(300), label = "headline")
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (a.hasLocation) { LiveGlyph(tint, 13.dp); Spacer(Modifier.width(6.dp)) }
            // Its seconds roll as they tick; the words stay still (LiveText).
            LiveText(headline, style = K.type.subhead, color = shade, modifier = Modifier.weight(1f))
        }
        if (a.sampleUtc > 0) updatedLine(a, headline, now)?.let { line -> LiveText(
            line,
            style = androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 14.sp), color = K.dim, modifier = Modifier.padding(top = K.gap1),
        ) }
        // It comes from Google a moment after the card: it opens in place, as on the trip cards (CrowdMeter).
        var shownCrowd by remember { mutableStateOf(crowd) }
        if (crowd != null) shownCrowd = crowd
        androidx.compose.animation.AnimatedVisibility(
            crowd != null,
            enter = androidx.compose.animation.expandVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeIn(tween(200, delayMillis = 60)),
            exit = androidx.compose.animation.shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f)) + fadeOut(tween(120)),
        ) { shownCrowd?.let { Box(Modifier.padding(top = K.gap2)) { CrowdLevel(it) } } }
        Spacer(Modifier.height(K.gap3))
        KavLive.plateOf(a.vehicleId)?.let { LiveFact(T("Number plate", "מספר רישוי"), it) }
        rememberBusKind(a.vehicleId)?.let { LiveFact(T("Bus", "אוטובוס"), it) }
        if (a.platform.isNotBlank()) LiveFact(T("Platform", "רציף"), a.platform)
    } }) {
        // Only once it's known where the bus is, so the rail opens on it. The card closing keeps it: its stops are gone at once.
        val on = remember { arrayOf(stops to progress) }
        val known = stops.size > 1 && progress >= 0f
        if (known) on[0] = stops to progress
        androidx.compose.animation.AnimatedVisibility(
            known || v == null && on[0].first.size > 1,
            enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)) + fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
            exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)) + fadeOut(androidx.compose.animation.core.tween(120)),
        ) { BusRail(on[0].first, on[0].second, rail, full) }
    }
}

// The least of it that shows at a time, under the line over it.
private val RAIL_HEIGHT = 132.dp

// A vehicle's card: its facts, and its stops in what's left down to the tab bar, so the sheet has no empty strip under the card.
@Composable
private fun HeadAndRail(most: () -> Float, head: @Composable () -> Unit, rail: @Composable () -> Unit) =
    androidx.compose.ui.layout.Layout({ Box { head() }; Box { rail() } }, Modifier.fillMaxWidth().padding(K.gap4)) { (top, under), c ->
        val facts = top.measure(c.copy(minHeight = 0))
        val left = (most() - (K.gap4 * 2).toPx()).toInt() - facts.height
        val stops = under.measure(c.copy(minHeight = 0, maxHeight = maxOf(left, RAIL_HEIGHT.roundToPx())))
        layout(c.maxWidth, facts.height + stops.height) {
            facts.placeRelative(0, 0)
            stops.placeRelative(0, facts.height)
        }
    }

// The bus's stops on a rail, as the card for the bus you're on draws them, from the last one it passed. At each refresh
// the bus glides along the rail to where it is now, and as it passes a stop the rail scrolls on to it rather than
// dropping the stop behind.
@Composable
private fun BusRail(stops: List<Transit.Stop>, progress: Float, scroll: androidx.compose.foundation.ScrollState, full: Boolean) {
    val ids = remember(stops) { stops.map { it.id } }
    val names = remember(stops) { stops.associate { it.id to Transit.StopInfo(it.id, it.name, "") } }
    val eased by animateFloatAsState(progress, tween(900, easing = FastOutSlowInEasing), label = "busRail")
    // Opened on the bus at once; from then on the rail glides with it.
    var placed by remember { mutableStateOf(false) }
    // Back from all the way up it is on the bus again.
    var busAt by remember { mutableIntStateOf(0) }
    LaunchedEffect(full) { if (placed) scroll.animateScrollTo(busAt, tween(400, easing = FastOutSlowInEasing)) }
    Column {
        Spacer(Modifier.height(K.gap2))
        Box(Modifier.height(1.dp).fillMaxWidth().background(K.border))
        Spacer(Modifier.height(K.gap2 - 5.dp))
        // Unseen until it's on the bus, some frames after it's laid out: it showed the line's first stops, then jumped.
        val seen = animateFloatAsState(if (placed || progress < 1f) 1f else 0f, tween(120), label = "railSeen")
        Box(Modifier.weight(1f, fill = false).fillMaxWidth().graphicsLayer { alpha = seen.value }.verticalScroll(scroll)) {
            StopRail(ids, names, eased, 0, follow = { top, _, _ ->
                busAt = top
                if (placed) scroll.animateScrollTo(top, tween(600, easing = FastOutSlowInEasing)) else { scroll.scrollTo(top); placed = true }
            }, byFew = true)
        }
    }
}

// A count that ticks once a second (a position's age): only the digits that changed roll, briefly, each its own layer
// moved and faded in the draw phase, so a roll draws no text again and the frames between ticks do nothing. Every
// number in it rolls (the minutes and the seconds of "1m 5s"), each keeping its digits left to right in Hebrew too.
// said: what a screen reader is told, one phrase that changes far less often than the digits roll.
@Composable
private fun TickText(text: String, style: androidx.compose.ui.text.TextStyle, color: Color, said: String) {
    val parts = remember(text) { tickParts(text) }
    // A digit place that comes in later (9 to 10, or the minutes at 1m) rolls in too; on the first look nothing rolls.
    var seen by remember { mutableStateOf(false) }
    SideEffect { seen = true }
    Row(Modifier.clearAndSetSemantics { contentDescription = said }) {
        // Each part is known by its place from the end, so the seconds stay the seconds when the minutes come in.
        parts.forEachIndexed { i, part ->
            key(parts.size - i) {
                if (!part[0].isDigit()) Text(part, style = style, color = color, maxLines = 1)
                else CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                    Row {
                        // Each digit is known by its place from the right, so the ones stay the ones when the number grows.
                        part.forEachIndexed { j, d -> key(part.length - j) { RollingDigit(d, style, color, seen) } }
                    }
                }
            }
        }
    }
}

// A ticking text in its numbers and the words between them, in order: "1m 5s" is 1, "m ", 5 and "s".
internal fun tickParts(text: String): List<String> = Regex("\\d+|\\D+").findAll(text).map { it.value }.toList()

// How long ago a vehicle reported, as the row shows it: seconds under a minute, minutes and seconds from there
// ("8m 55s", not "535s"). Just the time, no "ago" (Noam, 27 Nov 2026); a screen reader still says it whole (ageSaid).
internal fun ageShown(s: Long): String =
    if (s < 60) T("${s}s", "$s שנ׳") else T("${s / 60}m ${s % 60}s", "${s / 60} דק׳ ${s % 60} שנ׳")

// How long ago a vehicle reported, as a screen reader says it: a ticking count of seconds, said each second, would have
// every accessibility service told of a change every second for each vehicle listed.
private fun ageSaid(s: Long): String = when {
    s < 10 -> T("Updated just now", "עודכן הרגע")
    s < 60 -> T("Updated about ${s / 10 * 10} seconds ago", "עודכן לפני כ-${s / 10 * 10} שניות")
    s < 120 -> T("Updated about a minute ago", "עודכן לפני כדקה")
    else -> T("Updated about ${s / 60} minutes ago", "עודכן לפני כ-${s / 60} דקות")
}

@Composable
private fun RollingDigit(d: Char, style: androidx.compose.ui.text.TextStyle, color: Color, late: Boolean) {
    var last by remember { mutableStateOf(if (late) ' ' else d) }
    val roll = remember(d) { Animatable(if (last == d) 1f else 0f) }
    val ctx = LocalContext.current
    LaunchedEffect(d) {
        if (savingPower(ctx)) roll.snapTo(1f) else roll.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
        last = d
    }
    val old = last
    // One glyph each, so its fade is the glyph's own alpha, without a layer drawn offscreen for it.
    val fade = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    Box(contentAlignment = Alignment.Center) {
        if (old != d) Text(old.toString(), style = style, color = color, maxLines = 1, modifier = Modifier.graphicsLayer {
            val t = roll.value
            alpha = 1f - t; translationY = -t * size.height * .45f
            compositingStrategy = fade
        })
        Text(d.toString(), style = style, color = color, maxLines = 1, modifier = Modifier.graphicsLayer {
            val t = roll.value
            alpha = t; translationY = (1f - t) * size.height * .45f
            compositingStrategy = fade
        })
    }
}

// How far along its stops the bus is, as the rail counts it: the stops it passed and the part of the way to the next,
// measured along its road. -1 without one.
internal fun busProgress(stops: List<Transit.Stop>, route: List<Pair<Double, Double>>, bus: Transit.Arrival?, onRoad: StopsOnRoute?): Float {
    if (bus == null || route.size < 2 || stops.isEmpty() || onRoad == null) return -1f
    val along = onRoad.busAlong(bus)
    var passed = 0
    var prev = 0.0
    var next = Double.NaN
    for (a in onRoad.along) {
        if (a <= along) { passed++; prev = a } else { next = a; break }
    }
    val frac = if (!next.isNaN() && next > prev) ((along - prev) / (next - prev)).toFloat().coerceIn(0f, 1f) else 0f
    return (passed + frac).coerceAtMost(stops.size.toFloat())
}

@Composable
@android.annotation.SuppressLint("ProduceStateDoesNotAssignValue")
private fun LiveStopCard(
    stop: Transit.Stop?,
    stopId: Int,
    arrivals: Map<Transit.ArrivalKey, Transit.Arrival>,
    lines: Map<Int, Transit.LineInfo?>,
    modes: Map<Int, Int>,
    // The lines as Kav's server has them, by its own ids: their operators' colors.
    served: Map<Int, KavLive.Line>,
    now: Long,
    // The stop's board has come; asked about with no answer.
    answered: Boolean,
    missed: Boolean,
    // The stop's page, when it's the timetable's, and the page of one of its lines.
    onStop: (() -> Unit)?,
    onLine: (Int) -> Unit,
    onVehicle: (Tracked) -> Unit,
    onClose: () -> Unit,
    // How much of what's due shows at a time.
    tall: Dp,
) {
    val due = remember(arrivals, stopId) {
        arrivals.values.filter { it.stopId == stopId }
            .sortedBy { a -> a.rtUtc.takeIf { it > 0 } ?: a.staticUtc }
    }
    val rows = remember(due, lines, modes, served, stop) {
        due.map { a ->
            val line = lines[a.lineId]
            Tracked(a, stop, line, a.lineId in lines, modes[line?.agencyId ?: -1] ?: 3, served[-a.lineId])
        }
    }
    val liveCount = remember(due) { due.count { it.departure().live } }
    val ctx = LocalContext.current
    // The board lists nothing at a stop where every line ends, which is not the same as nothing due.
    val endsHere by produceState(false, stop?.id, rows.isEmpty(), uk.noammm.kav.data.Timetable.state == uk.noammm.kav.data.Timetable.State.Ready) {
        value = false
        val st = stop ?: return@produceState
        if (rows.isNotEmpty()) return@produceState
        val net = runCatching { loadNet(ctx) }.getOrNull() ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val same = net.nearestStops(st.lat, st.lon, k = 6, radius = 60.0).map { it.first }
                .filter { net.name[it] == st.name }.toHashSet()
            same.isNotEmpty() && same.none { net.dStart[it + 1] > net.dStart[it] } &&
                net.tripRoute.indices.any { net.tripLast(it) in same }
        }
    }
    // With no answer about it, what the timetable on the phone has leave it next.
    val unanswered = missed && !answered && rows.isEmpty()
    val next by produceState(emptyList<Planned>(), stopId, unanswered, now / 60) {
        val net = if (unanswered && stopId < 0) uk.noammm.kav.Loaded.net else null
        value = if (net == null || -stopId - 1 >= net.nStops) emptyList() else withContext(Dispatchers.Default) { plannedAt(net, -stopId - 1, now) }
    }
    val planned = if (unanswered) next else emptyList()
    Column(Modifier.fillMaxWidth().padding(vertical = K.gap3)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = K.gap4).padding(bottom = K.gap2),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
        ) {
            val name = stop?.name
            // The timetable's own stop here.
            val inNet by produceState<Pair<Net, Int>?>(null, stop?.id, stopId, uk.noammm.kav.data.Timetable.state == uk.noammm.kav.data.Timetable.State.Ready) {
                val st = stop ?: return@produceState
                val net = runCatching { loadNet(ctx) }.getOrNull() ?: return@produceState
                value = withContext(Dispatchers.Default) {
                    net.nearestStops(st.lat, st.lon, k = 6, radius = 60.0).map { it.first }.firstOrNull { net.name[it] == st.name }
                }?.let { net to it }
            }
            // Street View faces the stop from its road where the timetable has it, else from wherever Google stands.
            val look = inNet?.let { (net, at) -> StopLook(lookAt(net, at), stopName(name)) }
                ?: stop?.let { StopLook(StreetLook(it.lat to it.lon), stopName(name)) }
            inNet?.let { (net, at) -> StopGlyphOrPhoto(net, at, null, thumb = 44.dp, look = look) }
                ?: StopGlyphOrPhoto(null, thumb = 44.dp, look = look)
            CardLink(T("View departures", "לוח יציאות"), onStop, Modifier.weight(1f)) { Column(Modifier.weight(1f)) {
                Text(
                    stopName(name), style = K.type.headline,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                // The counts roll as buses come and go.
                LiveText(
                    if (planned.isNotEmpty()) T("Timetable", "לוח זמנים")
                    else if (rows.isEmpty() && endsHere) T("No departures · every line ends here", "אין יציאות · כל הקווים מסתיימים כאן")
                    // Held blank until the first answer, never "Nothing due" for a stop that wasn't answered about.
                    else if (rows.isEmpty() && !answered) if (missed) T("Live locations can't be reached right now", "אין כרגע גישה למיקומים בזמן אמת") else ""
                    else if (rows.isEmpty()) T("Nothing due right now", "אין יציאות כרגע")
                    else T.count(rows.size, "1 departure", "יציאה אחת", "departures", "יציאות") +
                        if (liveCount == 0) "" else " · " + T.count(liveCount, "1 live", "אחת בזמן אמת", "live", "בזמן אמת"),
                    style = K.type.subhead.tabular,
                )
            } }
            CardClose(onClose)
        }
        if (planned.isNotEmpty()) uk.noammm.kav.Loaded.net?.let { net -> PlannedRows(net, planned, now, tall, onLine) }
        if (rows.isNotEmpty()) LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = tall),
            contentPadding = PaddingValues(horizontal = K.gap1),
        ) {
            items(rows, key = { it.tripId }) { v ->
                val live = v.arrival.hasLocation
                // A bus coming due fades in, one gone fades out, and the rest glide to their new places.
                Row(
                    Modifier.animateItem(
                        fadeInSpec = androidx.compose.animation.core.tween(220, delayMillis = 60),
                        fadeOutSpec = androidx.compose.animation.core.tween(150),
                        placementSpec = androidx.compose.animation.core.spring(
                            dampingRatio = 1f, stiffness = 500f, visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold,
                        ),
                    ).fillMaxWidth().clip(RoundedCornerShape(K.rTile))
                        .clickable(
                            role = Role.Button,
                            onClickLabel = if (live) T("Follow this vehicle", "מעקב אחר כלי הרכב")
                            else T("See where line ${numberSaid(v.number)} goes", "המסלול של קו ${numberSaid(v.number)}"),
                        ) { onVehicle(v) }
                        .padding(horizontal = K.gap3, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(K.gap3),
                ) {
                    LinePlate(v, listPlateWidth() + 4.dp)
                    Column(Modifier.weight(1f)) {
                        Text(
                            // Its last stop, as the stop's page has it, and not the town (lineInfo).
                            dueEnd(v.kav, v.line)?.let(::shownName)?.slashBreaks
                                ?: if (v.pending) T("Looking up the line…", "מאתרים את הקו…") else T("Line ${numberSaid(v.number)}", "קו ${numberSaid(v.number)}"),
                            fontSize = 14.sp, color = K.text,
                        )
                        if (v.arrival.platform.isNotBlank()) {
                            Spacer(Modifier.height(K.gap1))
                            PlatformTag(v.arrival.platform)
                        }
                        if (timeUnder()) DueTime(onBoard(v.arrival), v.eta, now)
                    }
                    if (!timeUnder()) DueTime(onBoard(v.arrival), v.eta, now)
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.textTertiary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

// Where a departure goes: its last stop, as the stop's page has it. The weekend's lines have only their town from Kav's server.
internal fun dueEnd(kav: KavLive.Line?, line: Transit.LineInfo?): String? = (kav?.to?.ifBlank { null } ?: line?.destination)?.ifBlank { null }

// A departure as the stop's page has it (liveAtStop): live is green, however old its bus's position is.
internal fun onBoard(a: Transit.Arrival): Transit.Departure = a.departure().copy(certainty = 0)

// In large text a departure's time goes under where it goes, as on Lines: beside "tomorrow 6:38 PM" that ran down the card a
// letter a line.
@Composable
private fun timeUnder(): Boolean = LocalDensity.current.fontScale > 1.15f

// A departure's time as the stop's page has it (BoardTime): after its mark, in the mark's color. dep null is the timetable's.
@Composable
private fun DueTime(dep: Transit.Departure?, at: Long, now: Long) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DepMarkGlyph(dep)
        val m = (at - now) / 60
        LiveText(
            if (m in 1..59) T("$m min", "$m דק׳") else whenLabel(at, now), style = K.type.subhead.tabular,
            color = dep?.let(::depColour) ?: K.scheduled,
        )
    }
}

// A departure of the timetable's, for a stop's card with nothing live: its line, where it goes and when it leaves.
private class Planned(val key: String, val route: Int, val to: String, val at: Long)

private fun plannedAt(net: Net, stop: Int, now: Long): List<Planned> {
    val t0 = secOfDay(now * 1000)
    val today = java.util.Calendar.getInstance(ISRAEL).get(java.util.Calendar.DAY_OF_WEEK) - 1
    return net.departuresAt(stop, t0, today, limit = 8).map { (st, dep) ->
        val trip = net.tripOf(st)
        Planned("$st:$dep", net.tripRoute[trip], net.name[net.tripLast(trip)], now - t0 + dep)
    }
}

// Gray, as every time of the timetable's is; a tap opens the line's page.
@Composable
private fun PlannedRows(net: Net, rows: List<Planned>, now: Long, tall: Dp, onLine: (Int) -> Unit) {
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = tall), contentPadding = PaddingValues(horizontal = K.gap1)) {
        items(rows, key = { it.key }) { p ->
            Row(
                Modifier.animateItem(fadeInSpec = tween(220, delayMillis = 60), fadeOutSpec = tween(150)).fillMaxWidth().clip(RoundedCornerShape(K.rTile))
                    .clickable(role = Role.Button, onClickLabel = T("Show the line", "הצגת הקו")) { onLine(p.route) }
                    .padding(horizontal = K.gap3, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(K.gap3),
            ) {
                LineBadge(net, p.route, Modifier.widthIn(min = listPlateWidth()))
                Column(Modifier.weight(1f)) {
                    Text(shownName(p.to).slashBreaks, fontSize = 14.sp, color = K.text)
                    if (timeUnder()) DueTime(null, p.at, now)
                }
                if (!timeUnder()) DueTime(null, p.at, now)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun LiveFact(label: String, value: String) {
    // Under its label where the line can't hold both.
    FlowRow(Modifier.fillMaxWidth().padding(vertical = K.gap2)) {
        Text(label, fontSize = 14.sp, color = K.dim, modifier = Modifier.widthIn(min = 130.dp).padding(end = K.gap2))
        Text(value, fontSize = 14.sp, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// What a vehicle's colour on the map says (freshColour): how old its position is.
@Composable
private fun FreshnessKey() {
    Column(verticalArrangement = Arrangement.spacedBy(K.gap1)) {
        for ((f, label) in listOf(
            Freshness.LIVE to T("Position from the last 1.5 min", "מיקום מהדקה וחצי האחרונה"),
            Freshness.ESTIMATED to T("Position 1.5 to 3.5 min old", "מיקום בן דקה וחצי עד שלוש וחצי דקות"),
            Freshness.OFF to T("Older: it may be off", "ישן יותר: ייתכן שאינו מדויק"),
        )) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(freshColour(f)))
            Text(label, style = K.type.subhead)
        }
    }
}
