package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.KavModel
import uk.noammm.kav.Loaded
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.UsualRides
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.RecentRoutes
import uk.noammm.kav.data.RoutePredictor
import uk.noammm.kav.data.SearchLog
import uk.noammm.kav.data.Transit

// Long enough for a first fix of where the rider is.
private const val OPENING_MS = 3_000L

// Whether the latest route already takes the rider there from where they are: opened, it is planned again once it has left
// (departed), so it does what the suggestion would.
internal fun goesThere(latest: ActiveJourney?, place: Transit.Place, here: Pair<Double, Double>): Boolean {
    fun at(p: Pair<Double, Double>) = Transit.Place("", "", p.first, p.second)
    val start = latest?.trip?.legs?.firstOrNull()?.way?.firstOrNull() ?: return false
    val end = latest.trip.legs.lastOrNull()?.shape?.lastOrNull() ?: return false
    return RoutePredictor.samePlace(at(end), place) && RoutePredictor.samePlace(at(start), at(here))
}

// The next bus of a route kept from before, for a rider standing where it starts: the bus's plate, when it leaves the stop,
// live or not, and the walk there, by which the time to leave goes.
internal class LeaveNext(
    val journey: ActiveJourney, private val plan: LeavePlan, val route: Int, val number: String, val type: Int,
    val boards: Long, val live: Transit.Departure?,
) {
    fun said(now: Long): String {
        if (plan.atStop) return leftText(minsLeft(boards - now))
        val left = leaveAtFor(boards, plan.walkS, plan.marginS) - now
        val m = minsLeft(left)
        return if (left <= 30 || m < 1) T("Leave now", "יציאה עכשיו") else T("Leave in $m min", "יציאה בעוד ${T.heMin(m)}")
    }
}

// How far from a route's start the rider can be and still be setting out from it: about what a phone's fix is off by.
private const val AT_START_M = 200.0
// A bus further ahead than this says nothing of now.
private const val SOON_S = 3_600L

// A kept route's first ride as the timetable and a stop's board have it: its stops' codes, its kind and every line it can be
// taken by.
internal data class FirstRide(val from: Int, val to: Int, val type: Int, val numbers: List<String>) {
    // Whether the row's bus is one of the ride's: to its stop, and not one that ends today before it.
    fun takenBy(net: Net, row: BoardRow): Boolean {
        if (row.own != null) return false
        val trip = net.tripOf(row.c)
        val route = net.tripRoute[trip]
        if (net.rType[route] != type || type != 2 && net.rShort[route] !in numbers || !net.takesOn(row.c)) return false
        val off = (row.c + 1 until net.tripStart[trip + 1]).firstOrNull { net.code[net.stStop[it]] == to && net.letsOff(it) }
        return off != null && (row.c + 1 until off).none { net.name[net.stStop[it]] == row.at?.to }
    }
}

// Null for a ride whose stops have no code to find them by.
internal fun firstRide(plan: LeavePlan, r: Transit.Resolved): FirstRide? {
    val from = r.stop(plan.ride.fromStop)?.ministryCode()?.takeIf { it > 0 } ?: return null
    val to = r.stop(plan.ride.toStop)?.ministryCode()?.takeIf { it > 0 } ?: return null
    return FirstRide(from, to, rideType(plan.ride, r), rideNumbers(plan.ride, r))
}

// The soonest bus the walk still makes, of the lines the route's first ride can be taken by; null when Kav can't tell.
// now: epoch seconds; board: the live times last heard at the stop.
internal fun leaveNext(net: Net, journey: ActiveJourney, here: Pair<Double, Double>, now: Long, board: KavLive.Board?): LeaveNext? {
    val start = journey.trip.legs.firstOrNull()?.way?.firstOrNull() ?: return null
    if (metres(start.first, start.second, here.first, here.second) > AT_START_M) return null
    val plan = leavePlan(journey.trip) ?: return null
    // Kept from a search for later: a tap would open that trip, not one for now.
    if (plan.ride.dep - now > SOON_S) return null
    val ride = firstRide(plan, journey.resolved) ?: return null
    val second = KavLive.secondOfDay(now)
    // The boards of the stop, or of a station's platforms, which share its code.
    return net.stopsWith(ride.from).mapNotNull { stop ->
        val live = board?.let { liveAtStop(net, stop, it, now) }.orEmpty()
        boardRows(net, stop, second, live, Int.MAX_VALUE, KavLive.dayOf(now)).firstOrNull { row ->
            now < lastLeaveFor(now - second + row.shown, plan.walkS) && ride.takenBy(net, row)
        }?.let { row ->
            val route = net.tripRoute[net.tripOf(row.c)]
            LeaveNext(journey, plan, route, net.rShort[route], ride.type, now - second + row.shown, row.at?.live)
        }
    }.minByOrNull { it.boards }?.takeIf { it.boards - plan.walkS - now <= SOON_S }
}

// What the suggestion and the card under it tell each other. The live times of the suggested route's stop come with the
// nearest station's, in the one request that card sends (stationLines); and where the suggestion would be the latest
// route, that route's own card says when to leave instead.
internal object LeaveSoon {
    // The code of the stop to ask about too, 0 for none.
    @Volatile var stop = 0
    private class Heard(val codes: List<Int>, val board: KavLive.Board, val at: Long, val origin: String)
    private var heard by mutableStateOf<Heard?>(null)
    var latest by mutableStateOf<LeaveNext?>(null)

    fun hear(codes: List<Int>, board: KavLive.Board) { heard = Heard(codes, board, upSec(), KavLive.origin) }

    // Live for as long as a stop's board keeps its times so (StopSaid.aged).
    fun board(): KavLive.Board? = heard?.takeIf { stop in it.codes && it.origin == KavLive.origin && upSec() - it.at <= Transit.STALE_LIVE_S }?.board
}

internal fun sameTrip(a: ActiveJourney, b: ActiveJourney) = a.trip.guid == b.trip.guid && a.trip.dep == b.trip.dep

// "Leave in 6 min" with the board's mark before it, counted by the clock now.
@Composable
internal fun LeaveWords(next: LeaveNext, style: TextStyle, modifier: Modifier = Modifier) {
    val now = rememberNow() / 1000
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp)) { DepMarkGlyph(next.live, 12.dp) }
        Spacer(Modifier.width(4.dp))
        LiveText(next.said(now), Modifier.weight(1f, fill = false).fitWidth(), style = style.tabular,
            color = next.live?.let(::depColour) ?: K.scheduled, maxLines = 1)
    }
}

// Where the rider is likely going: the place, its icon when it's a favorite, the route they last took there from here, and
// whether that is their latest route, whose card is right below.
private class Likely(val place: Transit.Place, val icon: String?, val route: ActiveJourney?, val latest: Boolean)

// Where the rider is likely going now, from their past searches (RoutePredictor), with when to leave for the bus of the
// route they last took there: a tap opens that route, or plans one from where they are when Kav isn't sure of the bus.
// Nothing at all until the searches say something, nor until Kav knows where the rider is: without that it would suggest
// the place they are at.
@Composable
internal fun PredictedTrip(model: KavModel, onTrip: (RecentTrip) -> Unit, onRoute: (ActiveJourney) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val log = SearchLog.read
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { SearchLog.load(ctx) } } }
    // Looked at again every few minutes, as the hour moves on, and as the rider moves some 100 m.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    val favourites = model.favourites
    val here = model.here?.let { Math.round(it.first * 1000) / 1000.0 to Math.round(it.second * 1000) / 1000.0 }
    val likely by produceState<Likely?>(null, log, now / 300_000, here, favourites) {
        val searched = log
        value = if (searched == null || here == null) null else withContext(Dispatchers.Default) {
            RoutePredictor.predict(searched, now, here)?.let { p ->
                val favourite = favourites.firstOrNull { f -> f.place?.let { RoutePredictor.samePlace(it, p) } == true }
                val latest = RecentRoutes.latest(ctx)?.takeIf { goesThere(it, p, here) }
                Likely(favourite?.let { f -> f.place?.let { f.named(it) } } ?: p, favourite?.icon,
                    latest ?: RecentRoutes.places(ctx).firstOrNull { goesThere(it, p, here) }, latest != null)
            }
        }
    }
    var held by remember { mutableStateOf<Likely?>(null) }
    var shown by remember { mutableStateOf<Likely?>(null) }
    // The next bus of the route in sight, or of the one about to be.
    val route = (held ?: likely)?.route
    val net = model.net ?: Loaded.net
    val spot = model.here
    val board = LeaveSoon.board()
    val tick = rememberNow(10_000) / 1000
    val next by produceState<LeaveNext?>(null, net, route, spot, board, tick) {
        LeaveSoon.stop = route?.let { r -> leavePlan(r.trip)?.let { r.resolved.stop(it.ride.fromStop)?.ministryCode() } } ?: 0
        value = if (net == null || route == null || spot == null) null else withContext(Dispatchers.Default) {
            runCatching { leaveNext(net, route, spot, tick, board) }.getOrNull()
        }
    }
    fun due(l: Likely?) = next?.takeIf { n -> l?.route?.let { sameTrip(it, n.journey) } == true }
    // Not where the latest route takes them from here: its card, right below, says when to leave (LeaveSoon). A favorite only
    // with its bus: its own button is right above.
    val dueLatest = likely?.takeIf { it.latest }?.let { due(it) }
    LaunchedEffect(dueLatest) { LeaveSoon.latest = dueLatest }
    DisposableEffect(Unit) { onDispose { LeaveSoon.latest = null; LeaveSoon.stop = 0 } }
    val offered = likely?.takeIf { !it.latest && (it.icon == null || due(it) != null) }
    // It comes or changes only as Home comes up, never later under a finger on its way to a card below: only the bus's
    // words do, in place. One whose searches were deleted goes at once. The last one shown stays through its fade out.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var opening by remember { mutableStateOf(true) }
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { opening = true; delay(OPENING_MS); opening = false } }
    LaunchedEffect(offered, opening, log) {
        if (opening || log.isNullOrEmpty()) held = offered
        held?.let { shown = it }
    }
    AnimatedVisibility(held != null, enter = fadeIn(tween(220)), exit = fadeOut(tween(150))) {
        val l = shown ?: return@AnimatedVisibility
        val p = l.place
        val bus = due(l)
        Column(modifier.fillMaxWidth().panel(K.rCard)) {
            Caption(T("Suggested for now", "מוצע לעכשיו"))
            SuggestionRow(
                p.name, if (bus != null) T("Open the route", "פתיחת המסלול") else T("Plan the trip", "תכנון הנסיעה"),
                { if (bus != null) onRoute(bus.journey.copy(toLabel = p.name)) else onTrip(RecentTrip(null, p, System.currentTimeMillis())) },
                // No photo, which would ask Google about a place nobody searched now.
                leading = {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(K.rTile)).background(K.fill), contentAlignment = Alignment.Center) {
                        Icon(l.icon?.let(::favouriteIcon) ?: Icons.Rounded.Place, contentDescription = null, tint = K.textSecondary, modifier = Modifier.size(20.dp))
                    }
                },
                bell = bus?.journey?.copy(toLabel = p.name)?.takeIf(UsualRides::canWatch),
            ) {
                // Another bus fades in over the last; the same one's words count down in place.
                AnimatedContent(bus, contentKey = { it?.number }, transitionSpec = { swap() }, contentAlignment = Alignment.CenterStart, label = "leave") { b ->
                    if (b == null || net == null) Text(T("Often around this time", "לרוב בשעה הזו"), style = K.type.subhead, color = K.textSecondary)
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        LineBadge(net, b.route, Modifier.widthIn(min = plateMinimum()).height(plateHeight()), label = b.number, type = b.type, dense = true)
                        Spacer(Modifier.width(K.gap2))
                        LeaveWords(b, K.type.subhead)
                    }
                }
            }
        }
    }
}
