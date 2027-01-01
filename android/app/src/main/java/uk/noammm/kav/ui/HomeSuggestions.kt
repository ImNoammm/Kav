package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.KavModel
import uk.noammm.kav.Loaded
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.Tab
import uk.noammm.kav.hasLocationPermission
import uk.noammm.kav.requestLocationOnce
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.Prefs
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.RecentRoutes
import uk.noammm.kav.data.RoutePredictor
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.departuresAt
import uk.noammm.kav.data.nearestStops
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

// The latest route as Home last read it, for the session. Kav reads it ahead as it starts (preload), with its end's photo
// from the phone, so the card opens with both from its first frame.
internal object LatestRoute {
    @Volatile var read = false
    @Volatile var route: ActiveJourney? = null

    fun preload(ctx: android.content.Context) {
        val latest = RecentRoutes.latest(ctx)
        latest?.trip?.legs?.lastOrNull()?.shape?.lastOrNull()?.let { (lat, lon) ->
            uk.noammm.kav.data.PlacePhotos.fromDisk(Transit.Place(latest.toLabel, "", lat, lon))
        }
        route = latest
        read = true
    }
}

private val ease = spring<Dp>(dampingRatio = 1f, stiffness = 500f)

@Composable
internal fun HomeSuggestions(model: KavModel, onLatest: (ActiveJourney) -> Unit, onTrip: (RecentTrip) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    // The card waits for the latest route, so it opens on its first page instead of switching to it a moment later.
    var read by remember { mutableStateOf(LatestRoute.read) }
    var latest by remember { mutableStateOf(LatestRoute.route) }
    LaunchedEffect(Unit) {
        val route = withContext(Dispatchers.IO) { RecentRoutes.latest(ctx) }
        LatestRoute.route = route
        LatestRoute.read = true
        latest = route
        read = true
    }
    // Only a fade: Home's list glides the cards under it down, and growing the card as well moved them twice.
    AnimatedVisibility(
        read,
        enter = fadeIn(tween(220)),
        exit = ExitTransition.None,
    ) {
        SuggestionsCard(model, latest, onLatest, onTrip, modifier)
    }
}

private enum class Near { ASK, FINDING, HELD_UP, NONE, STATION }

// What the station's page shows, with the station and timetable it was worked out from.
private data class NearPage(val near: Near, val found: Found?, val net: Net?, val heldUp: uk.noammm.kav.data.Timetable.Why?)

// The nearest station once worked out, with its lines from the timetable on the phone: null inside when there is no stop
// within 2.5 km.
private class Found(val station: Station?, val lines: List<StationLine>? = null)

// The nearest station's lines as last worked out, live where they were, so the page opens on them at once; their times
// are read against the clock as they show. Live for as long as a stop's board keeps them so (StopSaid.aged), then the
// timetable's until they're asked again.
internal object NearLines {
    private var last: Triple<List<Int>, List<StationLine>, Long>? = null
    fun of(stops: List<Int>, now: Long = upSec()) = last?.takeIf { (s, _, at) -> s == stops && now - at <= Transit.STALE_LIVE_S }?.second
    fun keep(stops: List<Int>, lines: List<StationLine>, now: Long = upSec()) { last = Triple(stops, lines, now) }

    // The live times last given for these stops' codes and when (upSec), so one question that got no answer doesn't
    // throw the card back to the timetable's times: live for as long as a stop's board keeps them so (StopSaid.aged).
    private var board: Triple<List<Int>, KavLive.Board, Long>? = null
    @Synchronized fun board(codes: List<Int>, got: KavLive.Board?): KavLive.Board? {
        if (got != null) board = Triple(codes, got, upSec())
        return got ?: board?.takeIf { (c, _, at) -> c == codes && upSec() - at <= Transit.STALE_LIVE_S }?.second
    }
}

@Composable
@android.annotation.SuppressLint("ProduceStateDoesNotAssignValue")
private fun SuggestionsCard(model: KavModel, latest: ActiveJourney?, onLatest: (ActiveJourney) -> Unit, onTrip: (RecentTrip) -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val net = model.net ?: Loaded.net
    val here = model.here
    val back = remember(latest, here, model.favourites) { if (latest == null || here == null) null else wayBack(latest, here, model.favourites) }
    // Null until worked out, so "No stops" never shows for the moment it takes.
    val found by produceState<Found?>(null, net, here) {
        if (net != null && here != null) value = withContext(Dispatchers.Default) {
            val station = nearestStation(net, here.first, here.second)
            Found(station, station?.let { NearLines.of(it.stops) ?: stationLines(net, it.stops, live = false) })
        }
    }
    val routePages = if (latest == null) 0 else 1
    val scope = rememberCoroutineScope()
    // Where the phone may be asked, the card asks it itself and shows it looking, rather than offering a button for the
    // moment the answer takes.
    var locating by remember { mutableStateOf(here == null && hasLocationPermission(ctx)) }
    fun locate() {
        locating = true
        requestLocationOnce(ctx, onFail = { locating = false }) { model.locate(it.first, it.second); locating = false }
    }
    LaunchedEffect(Unit) { if (model.here == null && hasLocationPermission(ctx)) locate() }
    val permission = rememberLocationTap({ locate() })
    // A week still on its way, until it's read: nothing shows for it here, and the station fades in once it's worked out.
    // Only what holds the week up is said.
    val arriving = uk.noammm.kav.data.Timetable.state != uk.noammm.kav.data.Timetable.State.Ready
    var arrived by remember { mutableStateOf(false) }
    SideEffect { if (arriving) arrived = true }
    if (arriving) WatchWeek()
    val heldUp = rememberHeldUp()
    val coming = net == null && (arriving || arrived) && heldUp == null
    val result = found
    val near = when {
        here == null -> if (locating) Near.FINDING else Near.ASK
        net == null && heldUp != null -> Near.HELD_UP
        net == null -> Near.FINDING
        result == null -> Near.FINDING
        result.station == null -> Near.NONE
        else -> Near.STATION
    }
    // The station's page never shows looking. What it last showed stays while it's worked out again (a timetable loading,
    // a new position), so a refresh never takes the page or its dot away; and Kav remembers it had the page, and how tall,
    // so the next start has the page and its dot from the first frame, empty out of sight until it's worked out.
    val shownNear = remember { mutableStateOf<NearPage?>(null) }
    if (near == Near.FINDING && coming) shownNear.value = null
    else if (near != Near.FINDING) shownNear.value = NearPage(near, result, net, heldUp)
    val shown = shownNear.value
    val kept = remember { Prefs.nearPage(ctx) }
    val count = routePages + if (shown != null || kept > 0 && !coming) 1 else 0
    val pager = rememberPagerState { count }
    val heights = remember { mutableStateMapOf<Int, Int>() }
    val ceiling = with(LocalDensity.current) { (440.dp * fontScale).roundToPx() }
    LaunchedEffect(shown != null, heights[routePages]) {
        val height = heights[routePages]
        if (shown != null && height != null && height > 0 && height != kept) Prefs.setNearPage(ctx, height)
    }
    // On a first start, with no page remembered, the card waits a moment for the station, so a route's card opens with
    // both its pages and dots rather than gaining one.
    var waited by remember { mutableStateOf(kept > 0) }
    LaunchedEffect(Unit) { if (!waited) { delay(1_200); waited = true } }
    // Nothing to show yet (no route, the station still being found): no card, until there is. A card that would open on
    // the station's page waits for it, as an empty page in sight would be one being loaded.
    androidx.compose.animation.AnimatedVisibility(count > 0 && (shown != null || routePages > 0 && waited), enter = fadeIn(tween(220)), exit = fadeOut(tween(150))) {
    Column(modifier.fillMaxWidth().panel(K.rCard)) {
        HorizontalPager(pager, Modifier.pageSized(pager, heights, ceiling, bottom = false),
            verticalAlignment = Alignment.Top, beyondViewportPageCount = 1, pageSpacing = K.gap4,
        ) { page ->
            val route = latest
            val waiting = page >= routePages && shown == null
            Column(Modifier.fillMaxWidth().onSizeChanged { heights[page] = it.height }
                .then(if (waiting) Modifier.heightIn(min = with(LocalDensity.current) { kept.toDp() }) else Modifier)) {
                if (page < routePages && route != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Caption(if (back != null) T("Way back", "הדרך חזרה") else T("My latest route", "המסלול האחרון שלי")) }
                        // When to leave for it, whole however long the caption is, while it is where the rider is likely going
                        // now (PredictedTrip).
                        AnimatedContent(LeaveSoon.latest?.takeIf { sameTrip(it.journey, route) }, contentKey = { it != null },
                            transitionSpec = { swap() }, contentAlignment = Alignment.CenterEnd, label = "leave") { next ->
                            Box(Modifier.padding(end = K.gap4, top = K.gap4, bottom = K.gap1)) {
                                if (next != null) LeaveWords(next, K.type.caption)
                            }
                        }
                    }
                    // A newer route eases in over the one before.
                    AnimatedContent(
                        route to back, contentKey = { (it, home) -> "${it.trip.guid}|${it.trip.dep}|${it.fromLabel}|${it.toLabel}|${home?.place}" },
                        transitionSpec = { swap() }, label = "latestRoute",
                    ) { (it, home) ->
                        if (home != null) WayBackRow(home) { onTrip(RecentTrip(null, home.place, System.currentTimeMillis())) }
                        else KavPart("home.latest", it, { org.json.JSONObject().put("trip", uk.noammm.kav.ext.Slots.trip(it.trip, it.resolved)) }) { LatestRouteRow(it, onLatest) }
                    }
                } else {
                    Caption(T("Nearest station", "התחנה הקרובה"))
                    if (shown != null) AnimatedContent(shown, contentKey = { it.near to it.heldUp }, transitionSpec = { swap() }, label = "nearest") { now ->
                        when (now.near) {
                            Near.ASK -> Column(Modifier.fillMaxWidth().padding(start = K.gap4, end = K.gap4, bottom = K.gap4),
                                verticalArrangement = Arrangement.spacedBy(K.gap3)) {
                                // The station is found on the phone; its live times are Kav's server's, asked by its stops.
                                Text(T("To show the station nearest you, with its live times.",
                                    "כדי להראות את התחנה הקרובה אליכם, עם הזמנים שלה בזמן אמת."), style = K.type.subhead, color = K.textSecondary)
                                KavButton(T("Use my location", "שימוש במיקום שלי"), {
                                    if (hasLocationPermission(ctx)) locate() else permission()
                                }, Modifier.fillMaxWidth(), busy = locating)
                            }
                            Near.FINDING -> {}
                            Near.HELD_UP -> now.heldUp?.let { WeekHeldUp(it, Modifier.padding(start = K.gap4, end = K.gap4, top = K.gap2, bottom = K.gap4)) }
                            Near.NONE -> ListRow(T("No stops within 2.5 km", "אין תחנות בטווח 2.5 ק״מ"),
                                onClick = { model.tab = Tab.Stations })
                            // Only while there is one: a page fading out can outlive the timetable or position it showed.
                            Near.STATION -> {
                                val station = now.found?.station
                                val shownNet = now.net
                                if (shownNet != null && station != null) {
                                    // Another station, as after a move, fades in over the last.
                                    AnimatedContent(station, contentKey = { it.stop }, transitionSpec = { swap() }, label = "station") {
                                        // The nearest station is a part (home.nearest), told the stop and how far it is.
                                        KavPart("home.nearest", it.stop, { stopArgs(shownNet, it.stop).put("metres", Math.round(it.metres)) }) {
                                            NearestStation(shownNet, it, now.found?.lines, page == pager.settledPage) { stop -> model.openStation(stop) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            count > 1,
            enter = fadeIn(tween(220, delayMillis = 60)) + androidx.compose.animation.expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top),
            exit = fadeOut(tween(150)) + androidx.compose.animation.shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top),
        ) { PageDots(maxOf(count, 2), pager, routePages, back != null) { page -> scope.launch { pager.animateScrollToPage(page) } } }
    }
    }
}

// One state of a page fading into the next while the card eases to its height.
internal fun swap() = ContentTransform(
    fadeIn(tween(220, delayMillis = 60)), fadeOut(tween(150)),
    sizeTransform = SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 1f, stiffness = 500f) },
)

@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, style = K.type.caption, color = K.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = K.gap4, end = K.gap4, top = K.gap4, bottom = K.gap1).fitWidth())
}

// The page dots, one tap target each (28 dp square). Each grows and takes the accent as its page slides in, with the
// finger, and sits midway between the last row and the card's edge.
@Composable
private fun PageDots(count: Int, pager: androidx.compose.foundation.pager.PagerState, routePages: Int, back: Boolean, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        repeat(count) { page ->
            val label = if (page < routePages && back) T("Way back", "הדרך חזרה") else if (page < routePages) T("My latest route", "המסלול האחרון שלי") else T("Nearest station", "התחנה הקרובה")
            Box(Modifier.size(28.dp).semantics { contentDescription = label }
                .selectable(page == pager.currentPage, role = Role.Tab) { onPick(page) }) {
                val accent = K.accent
                val idle = K.borderStrong
                Box(Modifier.fillMaxWidth().height(16.dp).drawBehind {
                    val near = (1f - abs(pager.currentPage + pager.currentPageOffsetFraction - page)).coerceIn(0f, 1f)
                    drawCircle(androidx.compose.ui.graphics.lerp(idle, accent, near), (3.dp + 1.dp * near).toPx())
                })
            }
        }
    }
}

// A row of the card, the same on both pages: a 40 dp tile, a title over one line (the route's steps on a shared
// baseline, or how far the station is) and a chevron. The line keeps gap1 under it as the title keeps room over
// its capitals, so both sit evenly between the hairlines, and the row is as tall as a list row with a subtitle.
@Composable
internal fun SuggestionRow(
    title: String,
    clickLabel: String,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    bell: ActiveJourney? = null,
    line: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = K.gap4, vertical = K.gap2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        leading()
        Column(Modifier.weight(1f).padding(bottom = K.gap1)) {
            Text(title, style = K.type.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(top = 2.dp).fillMaxWidth().heightIn(min = plateHeight()), contentAlignment = Alignment.CenterStart) { line() }
        }
        // The bell of a ride Kav can watch, as a saved trip's row has its own, in the chevron's place.
        AnimatedContent(bell, contentKey = { it != null }, transitionSpec = { swap() }, contentAlignment = Alignment.CenterEnd, label = "bell") {
            if (it != null) UsualRideBell(it)
            else Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp))
        }
    }
}

// The latest route: its tile where a stop's photo goes, where to, and its steps on one line. The row opens the route.
@Composable
private fun LatestRouteRow(route: ActiveJourney, onLatest: (ActiveJourney) -> Unit) {
    SuggestionRow(
        route.toLabel, T("Open the route", "פתיחת המסלול"), { onLatest(route) },
        leading = {
            // Where the route goes: a favourite by its icon, a place by Google Maps' photo of it, on the route's tile
            // until it comes or where there's none. The row opens the route, so the photo doesn't open on its own.
            val end = rememberTripEnd(route.toLabel, route.trip.legs.lastOrNull()?.shape?.lastOrNull())
            val glyph: @Composable () -> Unit = {
                Icon(Icons.Rounded.Route, contentDescription = null, tint = K.textSecondary, modifier = Modifier.size(20.dp))
            }
            if (end != null) TripEndTile(end, open = false, glyph = glyph)
            else Box(Modifier.size(40.dp).clip(RoundedCornerShape(K.rTile)).background(K.fill), contentAlignment = Alignment.Center) { glyph() }
        },
        bell = LeaveSoon.latest?.journey?.takeIf { sameTrip(it, route) && uk.noammm.kav.UsualRides.canWatch(it) },
    ) { RouteLine(route) }
}

// Where the latest route began, once the rider is where it ends: Home then offers the way back in place of the way they
// have just come. icon: the favorite there. One from "Current location" with no favorite there is named by its first stop.
// Null when they're elsewhere, and for a route that ends about where it began.
internal class WayBack(val place: Transit.Place, val icon: String?)

internal fun wayBack(latest: ActiveJourney, here: Pair<Double, Double>, favourites: List<Favourite>): WayBack? {
    val (from, to) = RecentRoutes.ends(latest) ?: return null
    if (metres(here.first, here.second, to.lat, to.lon) > THERE_M || metres(from.lat, from.lon, to.lat, to.lon) < 3 * THERE_M) return null
    val favourite = favourites.filter { f -> f.place?.let { RoutePredictor.samePlace(it, from) } == true }
        .minByOrNull { f -> f.place!!.let { metres(it.lat, it.lon, from.lat, from.lon) } }
    if (favourite != null) return WayBack(favourite.named(favourite.place!!), favourite.icon)
    val name = latest.fromLabel.takeIf { it.isNotBlank() && it !in HERE && it !in SAVED_STARTS }
        ?: latest.trip.rides.firstOrNull()?.let { latest.resolved.stopName(it.fromStop) }?.ifBlank { null }?.let { T("Near $it", "ליד $it") }
    return name?.let { WayBack(Transit.Place(it, "", from.lat, from.lon), null) }
}

private const val THERE_M = 300.0

@Composable
private fun WayBackRow(back: WayBack, onClick: () -> Unit) = SuggestionRow(
    back.place.name, T("Plan the trip", "תכנון הנסיעה"), onClick,
    // No photo, which would ask Google about a place nobody searched now.
    leading = {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(K.rTile)).background(K.fill), contentAlignment = Alignment.Center) {
            Icon(back.icon?.let(::favouriteIcon) ?: Icons.Rounded.Place, contentDescription = null, tint = K.textSecondary, modifier = Modifier.size(20.dp))
        }
    },
) { Text(T("From where you are now", "מהמקום שבו אתם נמצאים"), style = K.type.subhead, color = K.textSecondary) }

private class RouteStep(val kind: Transit.LegKind, val minutes: Int, val ride: Transit.Leg? = null)

// The route's steps as a result card's strip has them: walks run together, the rides, taxis and bikes between them.
private fun routeSteps(trip: Transit.Itinerary): List<RouteStep> {
    val out = ArrayList<RouteStep>()
    for (l in trip.legs) {
        if (l.pathway) continue
        when (l.kind) {
            Transit.LegKind.WALK -> {
                val last = out.lastOrNull()
                if (last != null && last.kind == Transit.LegKind.WALK) out[out.lastIndex] = RouteStep(Transit.LegKind.WALK, last.minutes + l.wholeMinutes)
                else out.add(RouteStep(Transit.LegKind.WALK, l.wholeMinutes))
            }
            Transit.LegKind.RIDE, Transit.LegKind.TAXI, Transit.LegKind.BIKE, Transit.LegKind.CAR -> out.add(RouteStep(l.kind, l.minutes, l))
            else -> {}
        }
    }
    return out.filter { it.kind != Transit.LegKind.WALK || it.minutes >= 1 }
}

// Every line that can take a ride, the soonest first, as a result card lists them.
internal fun rideNumbers(ride: Transit.Leg, r: Transit.Resolved): List<String> = ride.lineChoices.mapNotNull { id ->
    ride.options.firstOrNull { it.lineId == id }?.shortName?.ifBlank { null } ?: r.line(id)?.number?.ifBlank { null }
}.distinct()

internal fun rideType(ride: Transit.Leg, r: Transit.Resolved): Int = r.line(ride.lineId)?.let { r.routeType(it.agencyId) } ?: 3

// "33, 40 or 8".
internal fun orList(items: List<String>) =
    if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(T.comma) + T(" or ", " או ") + items.last()

private fun stepSaid(s: RouteStep, r: Transit.Resolved): String = when (s.kind) {
    Transit.LegKind.RIDE -> s.ride?.let { lineDescription(rideType(it, r), orList(rideNumbers(it, r))) }.orEmpty()
    Transit.LegKind.TAXI -> T("Taxi", "מונית")
    Transit.LegKind.CAR -> if (stripShowsMinutes(s.minutes)) T("Car ${s.minutes} min", "רכב ${s.minutes} דק׳") else T("Car", "רכב")
    Transit.LegKind.BIKE -> if (stripShowsMinutes(s.minutes)) T("Cycle ${s.minutes} min", "רכיבה ${s.minutes} דק׳") else T("Cycle", "רכיבה")
    else -> if (stripShowsMinutes(s.minutes)) T("Walk ${s.minutes} min", "הליכה ${s.minutes} דק׳") else T("Walk", "הליכה")
}

// The route at a glance, in the card's small plates: each ride by its first line, with how many others can take it; each
// walk as the trip card's strip draws it (StripWalk), its minutes only from five on; arrows between. Every step shows: on one line, closer together if that fits it, else on as many
// lines as it takes (StepFlow). It is said in full. Spaced by what shows, not by boxes: up to 7 dp either side of an arrow, 4 dp from a plate
// to its "+N", 3 dp from a walker to its minutes, all grown with the text as the glyphs are; and the first step's ink
// starts where the title's does. "+N" and the minutes don't change in place, so their figures take their own widths
// (pnum), not a column's: a 1 has no more room after it than a 4.
@Composable
internal fun RouteLine(route: ActiveJourney) {
    val r = route.resolved
    val steps = remember(route.trip) { routeSteps(route.trip) }
    val said = remember(steps, T.said) {
        T("from ${placeLabel(route.fromLabel)}: ", "${fromPlaceHe(route.fromLabel)}: ") + steps.joinToString(T.comma) { stepSaid(it, r) }
    }
    val shown = steps
    val middle = textMiddle(K.type.subhead)
    val tall = plateHeight()
    val scale = LocalDensity.current.fontScale
    // Spaced, and its walks and arrows drawn, as the trip card's strip (RouteStrip) has them.
    StepFlow(Modifier.clearAndSetSemantics { contentDescription = said }) {
        shown.forEachIndexed { i, s ->
            if (i > 0) StepArrow(Modifier.onTextLine(middle))
            Row {
                val ride = s.ride
                if (s.kind == Transit.LegKind.RIDE && ride != null) {
                    val numbers = rideNumbers(ride, r)
                    val type = rideType(ride, r)
                    val agency = r.line(ride.lineId)?.agencyId ?: -1
                    // The ride's own line, whose color the plate has.
                    LinePlateBadge(ride.shortName.ifBlank { null } ?: r.line(ride.lineId)?.number ?: numbers.firstOrNull(), modeOf(type),
                        linePlate(type, agency) { Operators.of(r, agency) },
                        Modifier.alignByBaseline().height(tall), dense = true)
                    // Isolated, so the sign stays before the number in Hebrew.
                    if (numbers.size > 1) Text("\u2066+${numbers.size - 1}\u2069", Modifier.alignByBaseline().padding(start = 4.dp * scale),
                        style = K.type.subhead.copy(fontFeatureSettings = "pnum"), color = K.textSecondary, maxLines = 1, softWrap = false)
                } else {
                    val glyph = Modifier.alignByBaseline().onTextLine(middle)
                    when (s.kind) {
                        Transit.LegKind.TAXI -> Box(glyph) { ModeGlyph(Mode.TAXI, K.textSecondary, 18.dp * scale) }
                        Transit.LegKind.BIKE -> Box(glyph) { CycleGlyph(ride, K.textSecondary, 18.dp * scale) }
                        Transit.LegKind.CAR -> Box(glyph) { CarGlyph(K.textSecondary, 18.dp * scale) }
                        // The trip card's own walk: its walker, and its minutes only where it shows them.
                        else -> Box(glyph) { StripWalk(s.minutes) }
                    }
                    if (s.kind != Transit.LegKind.WALK && stripShowsMinutes(s.minutes)) Text("${s.minutes}",
                        Modifier.alignByBaseline().padding(start = 3.dp * scale),
                        style = K.type.subhead.copy(fontFeatureSettings = "pnum"),
                        color = K.textSecondary, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

private val numberStyle get() = K.type.subhead.tabular.copy(fontWeight = FontWeight.Medium)

// A plate's height on the card: the small plate's 24 dp, grown with the text so its number keeps its room.
@Composable
internal fun plateHeight(): Dp = 24.dp * LocalDensity.current.fontScale

@Composable
internal fun plateMinimum(): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(density) { with(density) { linePlateWidth(measurer.measure("888", numberStyle).size.width.toDp(), dense = true) } }
}

// How far above its baseline the middle of a line of text in this style sits, in px: a glyph centred there stands level
// with the numbers beside it.
@Composable
private fun textMiddle(style: TextStyle): Int {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(style, density) { measurer.measure("8", style).let { (it.firstBaseline - it.size.height / 2f).roundToInt() } }
}

// A glyph's baseline, set where a line of text centred on it would have one, so it lines up with the numbers by it.
private fun Modifier.onTextLine(middle: Int) = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    layout(p.width, p.height, mapOf(FirstBaseline to p.height / 2 + middle)) { p.place(0, 0) }
}

// The station the card shows: of the stops within 400 m, the nearest with a departure in the next half hour, else the
// nearest stop of all; with its twins, the stops of its name within 60 m (across the street, or a station's other
// platforms). Their lines leave from the same place the other way, and a phone's fix can't tell which side it's on, so
// the card lists the lines of all of them, each saying where it goes.
internal class Station(val stop: Int, val metres: Double, val stops: List<Int>)

internal fun nearestStation(net: Net, lat: Double, lon: Double): Station? {
    val around = net.nearestStops(lat, lon)
    if (around.isEmpty()) return null
    val time = ZonedDateTime.now(ZoneId.of("Asia/Jerusalem"))
    val second = time.toLocalTime().toSecondOfDay()
    val day = time.dayOfWeek.value % 7
    fun soon(stop: Int) = net.departuresAt(stop, second, day, limit = 1).any { it.second <= second + 1800 }
    val (stop, away) = around.firstOrNull { (s, m) -> m <= 400 && soon(s) } ?: around.first()
    val twins = around.map { it.first }.filter { s ->
        s != stop && net.name[s] == net.name[stop] && (net.code[s] != net.code[stop] || net.code[s] <= 0) &&
            metres(net.lat[stop], net.lon[stop], net.lat[s], net.lon[s]) <= 60
    }
    return Station(stop, away, listOf(stop) + twins)
}

// A line leaving the station: the stop it leaves from, its plate, where it goes and when it next leaves (a second of
// the day, live or not). key: the same line from one look to the next.
// live: the time from Kav's server, as the stop's board has it, which marks and colours it as there.
internal class StationLine(
    val key: String, val stop: Int, val number: String, val route: Int, val type: Int, val agency: Int, val to: String,
    val at: Int, val live: Transit.Departure?,
)

private class StationDeparture(
    val stop: Int, val number: String, val route: Int, val type: Int, val agency: Int, val to: String, val at: Int,
    val live: Transit.Departure?,
)

// A live time as the stop's board makes it (Stations.kt stopLive).
private fun departureOf(b: KavLive.BoardTime) =
    Transit.Departure(KavLive.tripIdOf(b.due.key), b.due.expected - (b.rt - b.static), rtUtc = b.due.expected)

// The station's lines, soonest first, as its stops' boards have their departures: the timetable's, each at the live
// time of its bus where the live source has it, and the live source's buses the timetable hasn't.
// live: with Kav's server's times; else the timetable's alone, at once and with no network.
private fun stationLines(net: Net, stops: List<Int>, live: Boolean = true): List<StationLine> {
    val now = System.currentTimeMillis() / 1000
    val time = ZonedDateTime.now(ZoneId.of("Asia/Jerusalem"))
    val second = time.toLocalTime().toSecondOfDay()
    val day = time.dayOfWeek.value % 7
    val codes = stops.map { net.code[it] }.filter { it > 0 }
    // With the stop of the trip Home suggests, in the same request.
    val asked = (codes + LeaveSoon.stop).filter { it > 0 }.distinct()
    val board = if (!live || codes.isEmpty()) null
        else NearLines.board(codes, runCatching { KavLive.stops(asked) }.getOrNull()?.also { heard ->
            LeaveSoon.hear(asked, heard)
            stops.forEach { runCatching { StopsSaid.heard(net, it, heard, now) } }
        })
    val all = stops.flatMap { stop ->
        val live = board?.let { b -> runCatching { KavLive.boardTimes(net, stop, b, now) }.getOrNull() }.orEmpty()
        val said = StopsSaid.of(net, stop).live
        val used = HashSet<KavLive.BoardTime>()
        val planned = departuresFrom(net, stop, second, day, 120, live.filter { it.trip >= 0 && it.rt >= second }.map { it.static }).map { (c, dep) ->
            val trip = net.tripOf(c)
            val route = net.tripRoute[trip]
            val bus = live.firstOrNull { it !in used && it.on(trip, dep) }?.also { used.add(it) }
            StationDeparture(stop, net.rShort[route], route, net.rType[route], -1, bus?.to ?: net.name[net.tripLast(trip)],
                // One that has left before its time, as the stop's board has it (leftSince).
                bus?.rt ?: said.at(net, trip, dep)?.rt?.takeIf { it < second } ?: dep, bus?.takeIf { !it.waits }?.let(::departureOf))
        }
        val own = live.filter { it !in used && it.trip < 0 }.map { b ->
            val line = board?.lines?.get(b.due.route)
            StationDeparture(stop, b.due.number, -1, line?.type ?: 3, line?.agency ?: -1, b.to ?: line?.to.orEmpty(), b.rt, departureOf(b))
        }
        planned + own
    }.filter { it.at >= second }
    return all.groupBy { Triple(it.stop, it.number, it.to) }.map { (k, ds) ->
        val d = ds.minBy { it.at }
        StationLine("${k.first}|${k.second}|${k.third}", d.stop, d.number, d.route, d.type, d.agency, net.shown(d.to), d.at, d.live)
    }.sortedBy { it.at }
}

// Two lines, a time each: a glance at what leaves next, with few numbers, and room for where
// each goes. The station's board, a tap away, has the rest.
private const val SHOWN_LINES = 2

// Where the station's chevron ink ends, inside its 20 dp box: the line rows' times end there too.
private val TRAILING = K.gap4 + 7.dp

// The nearest station, as a stop's own card: its photo, name and how far, then the lines leaving it soonest, a row
// each under its name: plate, where to, when. A new set of lines fades in over the last; the same lines in a new order
// glide to their places; times roll.
@Composable
private fun NearestStation(net: Net, station: Station, planned: List<StationLine>?, active: Boolean, onOpen: (Int) -> Unit) {
    // The timetable's lines at once (or the last ones worked out); the live times roll in over them as they come, asked
    // whichever page shows while Kav is open: every 30 s on this page, every minute off it.
    var lines by remember(net, station.stops, KavLive.origin) { mutableStateOf(NearLines.of(station.stops)?.filter { it.at >= nowSec() } ?: planned) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val onPage by rememberUpdatedState(active)
    LaunchedEffect(net, station.stops, KavLive.origin, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val got = withContext(Dispatchers.IO) { stationLines(net, station.stops) }
                NearLines.keep(station.stops, got)
                lines = got
                delay(if (onPage) 30_000 else 60_000)
            }
        }
    }
    // When the lines were last worked out: each row counts down from it by the clock now (LineRow, countdown()).
    val second = remember(lines) { nowSec() }
    // Not one a detour takes past its stop: there's no room here to say so, as its board does. Its list is most of a
    // megabyte to read, so not while Kav opens.
    FreshAlerts(after = 4_000)
    val shown by remember(net, lines) { derivedStateOf { lines?.filterNot { skipsStop(net, it.route, it.stop, midnightSec() + it.at) }?.take(SHOWN_LINES) } }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minimum = plateMinimum()
    val tall = plateHeight()
    val widest = remember(shown, density) {
        with(density) { shown?.maxOfOrNull { linePlateWidth(measurer.measure(it.number, numberStyle).size.width.toDp(), dense = true) } } ?: 0.dp
    }
    val plate by animateDpAsState(maxOf(minimum, widest), ease, label = "plateColumn")
    // The times share one column, as wide as the widest a time can be ("88 min", "now", a clock time, with "tomorrow" while
    // a line's is), so the live mark before it stands at the same place in every row.
    val tomorrow = shown?.any { it.at >= 86_400 && relative(it.at, second) == null } == true
    val widestTime = remember(density, T.rtl, T.lang, Shown.twelveHour, tomorrow) {
        val clocks = listOf(hhmm(23 * 3600 + 59 * 60), hhmm(12 * 3600 + 59 * 60))
        with(density) {
            (listOf(T("88 min", "88 דק׳"), T("now", "עכשיו")) + if (tomorrow) clocks.map(::onTomorrow) else clocks)
                .maxOf { measurer.measure(it, K.type.subhead.tabular).size.width }.toDp()
        }
    }
    val timeColumn by animateDpAsState(widestTime, ease, label = "timeColumn")
    // On foot at the pace Kav shows walks at, 1.33 m/s.
    val walk = ceil(station.metres / 1.33 / 60).toInt().coerceAtLeast(1)
    val name = net.stopName(station.stop)
    Column(Modifier.fillMaxWidth()) {
        SuggestionRow(
            name, T("Departures from $name", "יציאות מ$name"), { onOpen(station.stop) },
            leading = { StopGlyphOrPhoto(net, station.stop, null, kind = stopMode(net, station.stop)) },
        ) {
            LiveText(distanceLabel(station.metres) + " · " + minWalk(walk), style = K.type.subhead, maxLines = 1)
        }
        AnimatedContent(shown, contentKey = { list -> list?.map { it.key }?.toSet() }, transitionSpec = { swap() }, label = "stationLines") { list ->
            Column(Modifier.fillMaxWidth()) {
                when {
                    list == null -> {}
                    list.isEmpty() -> NoteRow(T("No upcoming departures", "אין יציאות קרובות"), tall)
                    // The hairlines stay put, and the lines glide past them to their new places.
                    else -> list.forEach { line ->
                        Separator(inset = K.gap4)
                        key(line.key) {
                            Box(Modifier.glide()) { LineRow(net, line, plate, tall, timeColumn, second) { onOpen(line.stop) } }
                        }
                    }
                }
            }
        }
    }
}

private fun onTomorrow(time: String) = T("tomorrow $time", "מחר $time")

// A line leaving the station: its plate where the station's photo starts, where it goes, and when at the row's end, level
// with the station's chevron, green when live as on a stop's board. The row opens the board of the stop it leaves from,
// a twin's for a twin's line.
@Composable
private fun LineRow(net: Net, line: StationLine, plate: Dp, tall: Dp, timeColumn: Dp, second: Int, onClick: () -> Unit) {
    val clock = rememberClockSec()
    val from = net.stopName(line.stop)
    OnPlate(
        K.gap3,
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = T("Departures from $from", "יציאות מ$from"), onClick = onClick)
            .padding(start = K.gap4, end = TRAILING, top = K.gap3, bottom = K.gap3),
    ) {
        LineBadge(net, line.route, Modifier.widthIn(min = plate).height(tall), label = line.number, type = line.type,
            agency = line.agency, dense = true)
        Text(T("to ${line.to}", "אל ${line.to}").slashBreaks, style = K.type.body.even)
        // Every time has a mark before its column, at one place in every row: the board's live mark when it's live, the
        // signal struck through, grey, when it isn't; the one wakes into the other as a line turns live. The time
        // starts just after its mark, "now" as "12 min" does, in the board's colour; the column ends level with the
        // station's chevron.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp)) { DepMarkGlyph(line.live, 12.dp) }
            Spacer(Modifier.width(4.dp))
            Box(Modifier.width(timeColumn), contentAlignment = Alignment.CenterStart) {
                // Counted by the clock now, as the stop's board and the trip page are (countdown()).
                LiveText(countdown(maxOf(line.at, second), second, clock) ?: hhmm(line.at).let { if (line.at >= 86_400) onTomorrow(it) else it }, style = K.type.subhead.tabular,
                    color = line.live?.let(::depColour) ?: K.scheduled, maxLines = 1)
            }
        }
    }
}

// A line row's plate, words and time on the plate's baseline, the row as tall as the plate: words in a script set
// taller (Hebrew's are) reach into the row's padding rather than grow the row. The words take the room the plate and
// the time leave, and a destination too long for it wraps, the row growing by the lines it adds. Where they leave it less
// than a word's width (a Sababus's plate in large text), it goes under them.
@Composable
private fun OnPlate(gap: Dp, modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val space = gap.roundToPx()
        val plate = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val time = measurables[2].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val room = (constraints.maxWidth - plate.width - time.width - 2 * space).coerceAtLeast(0)
        val under = room < 60.dp.toPx() * fontScale
        val width = if (under) constraints.maxWidth else room
        val words = measurables[1].measure(constraints.copy(minWidth = width, maxWidth = width, minHeight = 0))
        val added = if (under) words.height else (words.height - measurables[1].minIntrinsicHeight(Constraints.Infinity)).coerceAtLeast(0)
        val base = plate[FirstBaseline]
        fun top(p: Placeable): Int {
            val b = p[FirstBaseline]
            return if (base == AlignmentLine.Unspecified || b == AlignmentLine.Unspecified) (plate.height - p.height) / 2 else base - b
        }
        layout(constraints.maxWidth, plate.height + added) {
            plate.placeRelative(0, 0)
            if (under) words.placeRelative(0, plate.height) else words.placeRelative(plate.width + space, top(words))
            time.placeRelative(constraints.maxWidth - time.width, top(time))
        }
    }
}

// A line row's place while there are no lines to put in it: as tall, its words where a line's plate would start.
@Composable
private fun NoteRow(text: String, tall: Dp) {
    Separator(inset = K.gap4)
    Box(
        Modifier.fillMaxWidth().padding(start = K.gap4, end = TRAILING, top = K.gap3, bottom = K.gap3).heightIn(min = tall),
        contentAlignment = Alignment.CenterStart,
    ) { Text(text, style = K.type.subhead, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

// The arrow between two steps of a route: as wide as its ink, so the room round it is StepFlow's alone.
@Composable
internal fun StepArrow(modifier: Modifier = Modifier) =
    Box(modifier.width(5.dp).wrapContentWidth(unbounded = true)) { Chevron(size = 11.dp) }

// Which steps stand on each line, and the room either side of every arrow. steps, arrow: their widths in px.
internal class StepLines(val lines: List<IntRange>, val gap: Int)

// As few lines as the steps fit in with the arrows close (tight); then the arrows get what room is left, the same on
// every line, up to roomy. A line that isn't the last ends with its arrow, so none starts with one.
internal fun stepLines(steps: List<Int>, arrow: Int, tight: Int, roomy: Int, most: Int): StepLines {
    // What a line takes without the room round its arrows, and how many sides of arrows it has.
    fun ink(l: IntRange) = l.sumOf { steps[it] } + arrow * (l.last - l.first + if (l.last < steps.lastIndex) 1 else 0)
    fun sides(l: IntRange) = 2 * (l.last - l.first) + if (l.last < steps.lastIndex) 1 else 0
    val lines = ArrayList<IntRange>()
    var from = 0
    while (from < steps.size) {
        val to = (steps.lastIndex downTo from + 1).firstOrNull { (from..it).let { l -> ink(l) + tight * sides(l) <= most } } ?: from
        lines.add(from..to)
        from = to + 1
    }
    val gap = lines.filter { sides(it) > 0 }.minOfOrNull { (most - ink(it)) / sides(it) } ?: roomy
    return StepLines(lines, gap.coerceIn(tight, roomy))
}

// A route's steps, every one of them, with an arrow between each two (stepLines): content is a step, a StepArrow, a
// step and so on. They stand on a baseline (an item without one by its middle), or centred on each other.
@Composable
internal fun StepFlow(modifier: Modifier = Modifier, centred: Boolean = false, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val most = constraints.maxWidth
        val tight = 3.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val arrows = measurables.filterIndexed { i, _ -> i % 2 == 1 }.map { it.measure(loose) }
        val arrow = arrows.firstOrNull()?.width ?: 0
        // A step as wide as the line (many numbers in large text) wraps early enough to leave its arrow room.
        val beside = loose.copy(maxWidth = (most - arrow - tight).coerceAtLeast(0))
        val steps = measurables.filterIndexed { i, _ -> i % 2 == 0 }.let { all -> all.mapIndexed { i, m -> m.measure(if (i < all.lastIndex) beside else loose) } }
        val plan = stepLines(steps.map { it.width }, arrow, tight, 7.dp.roundToPx(), most)
        val lines = plan.lines.map { l -> l.flatMap { listOfNotNull(steps[it], arrows.getOrNull(it)) } }
        fun base(p: Placeable) = p[FirstBaseline].takeIf { !centred && it != AlignmentLine.Unspecified } ?: (p.height / 2)
        val bands = lines.map { l -> l.maxOf { base(it) } to l.maxOf { it.height - base(it) } }
        val apart = 4.dp.roundToPx()
        val tall = bands.sumOf { it.first + it.second } + apart * (lines.size - 1).coerceAtLeast(0)
        layout(most, maxOf(tall, constraints.minHeight)) {
            var y = 0
            lines.forEachIndexed { k, l ->
                val (above, below) = bands[k]
                var x = 0
                l.forEach { it.placeRelative(x, y + above - base(it)); x += it.width + plan.gap }
                y += above + below + apart
            }
        }
    }
}
