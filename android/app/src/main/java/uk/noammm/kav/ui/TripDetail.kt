@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import uk.noammm.kav.ActiveJourney
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import uk.noammm.kav.ext.Actions
import uk.noammm.kav.followsBus
import uk.noammm.kav.ext.Slots
import uk.noammm.kav.KavModel
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.KavPlan
import uk.noammm.kav.data.RailTrip
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.departureOf
import uk.noammm.kav.data.shownName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date
import java.util.Locale
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.text.font.FontWeight

// The message a shared trip goes out as with Kav's own link: the trip's page on Kav's server. The Share sheet sends it. card: the picture chats show with the link,
// asked for only when one is made.
internal suspend fun shareText(
    ctx: android.content.Context, trip: Transit.Itinerary, r: Transit.Resolved, fromLabel: String, toLabel: String,
    card: suspend () -> ByteArray? = { null },
): String {
    val style = uk.noammm.kav.Prefs.linkStyle(ctx).resolved(uk.noammm.kav.Prefs.lang(ctx).code,
        uk.noammm.kav.Prefs.stopNamesEnglish(ctx), uk.noammm.kav.Prefs.look(ctx).name.lowercase(Locale.US))
    val favourites = uk.noammm.kav.Prefs.favourites(ctx)
    val (fromName, toName) = sharedNames(trip, fromLabel, toLabel, favourites)
    return if (RailTrip.owns(trip)) {
        val picture = card()
        val link = withContext(Dispatchers.IO) {
            uk.noammm.kav.data.TripShare.create(checkNotNull(KavPlan.sharePayload(trip, fromName, toName, r, rides = false, style = style) { favourites.realName(it, null) }), style.expiryDays, picture)
        }
        railShare(trip, r, fromName, toName, link)
    } else {
        val colors = routeTints(trip.legs.filter { it.shape.size >= 2 && it.kind != Transit.LegKind.WALK }, r)
            .map { "#%06x".format(Locale.US, it.toArgb() and 0xffffff) }
        val picture = card()
        val url = withContext(Dispatchers.IO) {
            uk.noammm.kav.data.TripShare.create(checkNotNull(KavPlan.sharePayload(trip, fromName, toName, r, rides = KavPlan.owns(trip),
                colors = colors, style = style) { favourites.realName(it, null) }), style.expiryDays, picture)
        }
        "$fromName ${T.arrow} $toName\n$url"
    }
}

// The names a shared trip's ends go by in its message and links, which other people and apps see: the places
// themselves, never a favourite's own name, and the sender's own location as a pinned one.
// Like the page they come on, in Kav's own two languages only.
internal fun sharedNames(trip: Transit.Itinerary, fromLabel: String, toLabel: String, favourites: List<Favourite>): Pair<String, String> {
    fun shared(label: String, at: Pair<Double, Double>?) =
        favourites.realName(label, at).let { if (it in HERE || it in SAVED_STARTS) T.own("Pinned location", "מיקום מסומן") else it }
    return shared(fromLabel, trip.start) to
        shared(toLabel, trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull())
}

// An Israel Railways journey is shared in words: each with its times and platforms,
// and a link preserving the selected trip.
internal fun railShare(trip: Transit.Itinerary, r: Transit.Resolved, fromLabel: String, toLabel: String,
    link: String): String {
    fun at(stop: Int, platform: String) = r.stopName(stop).orEmpty() +
        if (platform.isNotBlank()) T(" (platform $platform)", " (רציף $platform)") else ""
    val trains = trip.rides.map { ride ->
        val number = r.line(ride.lineId)?.number.orEmpty()
        val leaves = hm.format(Date(ride.dep * 1000))
        val reaches = hm.format(Date(ride.arr * 1000))
        T("$leaves train $number, ${at(ride.fromStop, r.platform(ride))} → $reaches ${at(ride.toStop, r.alightPlatform(ride))}",
            "$leaves רכבת $number, ${at(ride.fromStop, r.platform(ride))} ← $reaches ${at(ride.toStop, r.alightPlatform(ride))}")
    }
    return (listOf("$fromLabel ${T.arrow} $toLabel") + trains + link).joinToString("\n")
}

private val hm get() = clockFormat()

// A stop on the trip page, named as navigation names it: as the setting has stop names shown (StopNames), whoever
// planned the trip.
internal fun stopRowName(r: Transit.Resolved, stopId: Int, fallback: String): String = r.stopName(stopId) ?: fallback


@Composable
internal fun TripDetailScreen(
    model: KavModel,
    trip: Transit.Itinerary,
    resolved: Transit.Resolved,
    fromLabel: String,
    toLabel: String,
    onBack: () -> Unit,
    // The page follows the back gesture over what onBack goes to (before).
    follow: BackFollow,
    before: () -> BackFollow.Under,
    startInNavigation: Boolean = false,
    // With this page open over it.
    startOnPage: Boolean = false,
    onStart: () -> Unit = {},
    onEnd: () -> Unit = {},
    onNavigating: (Boolean) -> Unit = {},
    onHome: () -> Unit = onBack,
    // The time a search leaving at a time was for, when opened from its list: no boarding time before its minute.
    asked: Long = 0,
    // The stops on the way it was planned through, kept with it when the rider saves it.
    stopovers: List<Transit.Place> = emptyList(),
) {
    val r = rememberFresher(trip, resolved)
    PlannedPlatforms(trip, r)
    var tracking by remember { mutableStateOf<Pair<Transit.Leg, Int>?>(null) }
    var navigating by remember(trip.first) { mutableStateOf(startInNavigation && !startOnPage) }
    var planFromNavigation by remember(trip.first) { mutableStateOf(startOnPage) }
    // Open on as the walk is followed anew (NavigateScreen's detour): the same trip to whoever shares it.
    var sharingOpen by remember { mutableStateOf(false) }
    LaunchedEffect(navigating) { onNavigating(navigating) }
    LaunchedEffect(planFromNavigation) { model.tripPageOver = planFromNavigation }
    DisposableEffect(Unit) { onDispose { onNavigating(false); model.tripPageOver = false } }
    fun leavePlan() {
        if (planFromNavigation) { planFromNavigation = false; navigating = true } else onBack()
    }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Leaving navigation for Home, by its back button or Back, and its trip plan shown over it: each by name.
    fun navArgs() = JSONObject().put("trip", Slots.trip(trip, r))
    fun shareTapped() { if (!Actions.take(ctx, "share") { JSONObject().put("trip", Slots.trip(trip, r)) }) sharingOpen = true }
    fun planShown() { if (navigating) { navigating = false; planFromNavigation = true } }
    val exitNavigation = { if (!Actions.take(ctx, "nav.exit", ::navArgs)) onHome() }
    // Navigation, Live location and the plan over navigation change as ever.
    PageBack(follow, under = { if (navigating || tracking != null || planFromNavigation) null else before() }) {
        when {
            navigating -> exitNavigation()
            tracking != null -> tracking = null
            else -> leavePlan()
        }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // The timetable's line of this ride, at the stop it boards at.
    val openLine: (Transit.Leg, Transit.Resolved) -> Unit = { ride, res ->
        scope.launch {
            res.stop(ride.fromStop)?.ministryCode() ?: return@launch
            val number = ride.shortName.ifBlank { res.line(ride.lineId)?.number.orEmpty() }
            val net = model.net ?: runCatching { withContext(Dispatchers.Default) { uk.noammm.kav.loadNet(ctx) } }.getOrNull()?.also { model.net = it }
            if (net == null) {
                // The week still on its way: the line by its number on the Lines tab, which shows it arriving.
                model.rememberReturn(uk.noammm.kav.Tab.Lines)
                model.lineRoute = -1; model.lineFocusStop = -1
                model.lineQuery = number; model.tab = uk.noammm.kav.Tab.Lines
                return@launch
            }
            val st = withContext(Dispatchers.Default) { net.departureOf(ride, res) } ?: return@launch
            openTimetableLine(model, net.tripRoute[net.tripOf(st)], net.stStop[st])
        }
    }
    val askStart = askBeforeStart(model)
    var starting by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun start() = askStart(trip) {
        if (starting?.isActive != true) starting = scope.launch {
            // The trip begins on the picture of this page's map (MapStills.start): one of now, its road whole.
            withTimeoutOrNull(80) { MapStills.shown.toList().forEach { it.again() } }
            if (model.activeJourney?.trip !== trip) model.startedAt = android.os.SystemClock.uptimeMillis()
            navigating = true; planFromNavigation = false; onStart()
        }
    }
    fun end() { onEnd() }
    fun endTapped() { if (!Actions.take(ctx, "trip.end") { JSONObject().put("trip", Slots.trip(trip, r)) }) end() }
    // Kav's own, for Kav.kavAction: on the trip on this page.
    DisposableEffect(trip) {
        Actions.own("trip.start") { _, _ -> start() }
        Actions.own("trip.end") { _, _ -> end() }
        Actions.own("share") { _, _ -> sharingOpen = true }
        Actions.own("nav.exit") { _, _ -> onHome() }
        Actions.own("nav.plan") { _, _ -> planShown() }
        Actions.own("trip.track") { _, a ->
            trip.legs.getOrNull(a.optInt("leg", -1))?.takeIf { it.kind == Transit.LegKind.RIDE }?.let { l ->
                tracking = l.copy(tripId = a.optLong("tripId", l.tripId), shortName = a.optString("line").ifEmpty { l.shortName }) to l.fromStop
            }
        }
        onDispose { }
    }
    FreshAlerts(trip.rides.map { it to r })
    FreshCrowd(trip.rides.map { it to r })
    val savedEntry = model.savedTrip(trip, fromLabel, toLabel)
    // Where the page's sheet and scroll are, and that its route has drawn itself, kept while Live location is open over
    // it; the page shown over navigation has its own.
    val sheet = rememberMapSheet(trip.first, "trip ${trip.guid}")
    val sheetOver = rememberMapSheet(trip.first, "trip under way ${trip.guid}")
    val draw = rememberRouteDraw(trip.first)
    // Under way, the trip as it's followed, a destination changed on the way too, and its steps, by which it gets there when
    // its own screen says (liveArrival).
    val journey = model.activeJourney?.takeIf { it.trip === trip }
    // Ended elsewhere (arrived, or the notification's End trip), its screen leaves as its own End trip does, also from the bus's
    // page over it: Back from there came to the ended trip, which looked under way and told nothing more.
    val wasActive = remember(trip.first) { booleanArrayOf(false) }
    if (journey != null) wasActive[0] = true
    LaunchedEffect(journey == null) { if (journey == null && wasActive[0] && (navigating || planFromNavigation)) endTapped() }
    val going = journey?.cutTrip() ?: trip
    val steps = remember(going, journey?.fromLabel, journey?.endLabel()) { journey?.steps() }
    val step = model.journeyStep.coerceIn(0, maxOf(steps.orEmpty().lastIndex, 0))
    val out = steps != null && steps.getOrNull(step) !is Step.Start
    fun gone(now: Long) = if (journey == null || steps == null) 0L
        else rideGone(uk.noammm.kav.TripService.goneNow, steps, step, r, journey.chosen, model.fix, now)
    fun goes(now: Long) = if (journey == null || steps == null) emptyMap()
        else uk.noammm.kav.goesBy(steps, step, r, journey.chosen, now, gone(now))
    CompositionLocalProvider(LocalLineOpener provides openLine) {
    Box(Modifier.fillMaxSize()) {
    // underWay: shown over the trip's navigation, which Back returns to, so with no Start.
    val plan: @Composable (underWay: Boolean) -> Unit = { underWay ->
        TripDetailBody(going, r, fromLabel, journey?.endLabel() ?: toLabel, if (underWay) sheetOver else sheet, draw, onBack = ::leavePlan,
            // Extensions' parts at the end of the page (ExtSlots.kt), only those the rider switched on.
            extra = { TripSlots(model, trip, r) },
            me = model.here?.takeIf { model.hereFresh }, heading = model.heading,
            onMapShown = { model.tripMapShown = it },
            onTrack = { leg, stopId ->
                // The ride by its place in the trip, and the bus that Live location follows on it.
                val i = going.legs.indexOfFirst { it.kind == Transit.LegKind.RIDE && it.fromStop == leg.fromStop && it.toStop == leg.toStop }
                if (!Actions.take(ctx, "trip.track") { navArgs().put("leg", i).put("tripId", leg.tripId).put("line", leg.shortName) }) tracking = leg to stopId
            },
            onStart = if (underWay) null else ({ if (!Actions.take(ctx, "trip.start") { JSONObject().put("trip", Slots.trip(trip, r)) }) start() }),
            onReport = { model.openReport(it) },
            saved = savedEntry != null,
            onSave = {
                val kept = savedEntry
                if (kept != null) model.removeSavedTrip(ctx, kept.id)
                else model.saveTrip(ctx, ActiveJourney(trip, r, fromLabel, toLabel, stopovers = stopovers))
            },
            onShare = ::shareTapped, asked = asked,
            chosen = journey?.chosen.orEmpty(),
            // Once the rider has set out, every row by the bus the arrival goes by.
            later = { now, arrive ->
                if (out && steps != null) laterOnTheWay(going, steps, step, r, goes(now), model.fix, now, gone(now), arrive)
                else laterThanPlanned(going, r, goes(now), now, asked, journey != null && steps != null && byItsOwnBus(steps, step, r, journey.chosen, now, gone(now)))
            },
            out = out, setOut = journey?.setOut ?: 0L,
            left = { now -> journey != null && steps != null && byItsOwnBus(steps, step, r, journey.chosen, now, gone(now)) },
            arrival = if (journey == null || steps == null) null else ({ now ->
                liveArrival(going, steps, step, r, journey.chosen, model.fix, now, gone(now))
            }),
            live = { now -> arrivalLive(going, steps.orEmpty(), step, r, goes(now), model.fix, now, gone(now)) },
            on = if (journey == null) null else OnTrip(steps?.getOrNull(step), model.fix))
    }
    val pages = androidx.compose.animation.core.updateTransition(Triple(tracking != null, navigating || planFromNavigation, tracking), "trip")
    pages.AnimatedContent(
        Modifier.noTaps { pages.currentState != pages.targetState },
        transitionSpec = {
            val goingDeeper = (targetState.first || targetState.second) &&
                !(initialState.first || initialState.second)
            if (goingDeeper) forward() else backward()
        },
    ) { (isTracking, underWay, target) ->
        VeilMaps()
        // The page's map goes on up behind the status bar; the other screens start under it.
        val up = Modifier.padding(top = statusBarHeight())
        when {
            isTracking && target != null -> Box(up) {
                LiveLocationScreen(target.first, target.second, r) { tracking = null }
            }
            // Under way, navigation stays as it is under the trip's plan, its map just where it was, and the plan slides
            // over it and away as any screen does.
            underWay -> Box(Modifier.fillMaxSize()) {
                // The plan has come in whole and isn't leaving yet: navigation under it isn't seen.
                var covered by remember { mutableStateOf(false) }
                CompositionLocalProvider(LocalBottomBarInset provides screenEdges.asPaddingValues().calculateBottomPadding(),
                    LocalMapCovered provides covered) {
                Box(up) { NavigateScreen(
                    model, trip, r, fromLabel, toLabel,
                    onStop = ::endTapped,
                    onExit = exitNavigation,
                    onPlan = { if (!Actions.take(ctx, "nav.plan", ::navArgs)) planShown() },
                    onShare = ::shareTapped,
                    covered = planFromNavigation,
                ) }
                }
                androidx.compose.animation.AnimatedVisibility(
                    planFromNavigation,
                    enter = forwardOver(),
                    exit = backward().initialContentExit,
                ) {
                    VeilMaps()
                    val still = transition.currentState == transition.targetState
                    DisposableEffect(still) { covered = still; onDispose { covered = false } }
                    Box(Modifier.fillMaxSize().background(K.bg)) { plan(true) }
                }
            }
            else -> plan(false)
        }
    }
    // The trip's sharing is made ready while its page shows, so the sheet opens on it done; the Link customization is
    // read again as the sheet opens.
    val shared = remember(going, steps, sharingOpen) {
        // As it stands when Share is tapped; it doesn't change under an open sheet, whose link is made by then.
        Snapshot.withoutReadObservation {
            val now = System.currentTimeMillis() / 1000
            if (journey == null || steps == null) asItStands(going, r, emptyMap(), now,
                arrivalAhead(going, r, emptyMap(), laterThanPlanned(going, r, emptyMap(), now, asked)), asked)
            else gone(now).let { gone ->
                asItStands(going, r, journey.chosen, now, liveArrival(going, steps, step, r, journey.chosen, model.fix, now, gone), 0, steps, step, model.fix, gone, journey.setOut)
            }
        }
    }
    val share = rememberSharePrep(shared, r, fromLabel, journey?.endLabel() ?: toLabel, active = (!navigating || sharingOpen) && tracking == null, open = sharingOpen)
    SharePicture(share, r)
    // The trip under way (this one, or one it was planned again from) can be shared live too (LiveShare), where the server
    // its links are made on follows trips. A bus followed with no trip goes nowhere to follow it to.
    val underWay = model.activeJourney?.takeIf { (it.trip === trip || it.before.any { b -> b === trip }) && !it.trip.followsBus }
    if (underWay != null) LaunchedEffect(uk.noammm.kav.data.TripShare.server) { withContext(Dispatchers.IO) { uk.noammm.kav.LiveShare.look() } }
    if (sharingOpen) ShareSheet(share, r, model.takeIf { underWay != null && uk.noammm.kav.LiveShare.offered }, liveFirst = navigating) { sharingOpen = false }
    }
    }
}

@Composable
private fun SaveTripButton(saved: Boolean, onClick: () -> Unit) =
    StarButton(saved, if (saved) T("Saved, tap to remove", "שמורה, הקישו להסרה") else T("Save this trip", "שמירת הנסיעה"), onClick)

@Composable
private fun TripDetailBody(
    trip: Transit.Itinerary,
    r: Transit.Resolved,
    fromLabel: String,
    toLabel: String,
    sheet: MapSheet,
    draw: RouteDraw,
    onBack: () -> Unit,
    me: Pair<Double, Double>?,
    heading: Float?,
    onMapShown: (Boolean) -> Unit,
    onTrack: (Transit.Leg, Int) -> Unit,
    // Null while the page is shown over the trip's own navigation.
    onStart: (() -> Unit)?,
    onReport: (ReportFor) -> Unit,
    onShare: () -> Unit,
    saved: Boolean,
    onSave: () -> Unit,
    asked: Long = 0,
    // The line the rider picked for a ride of the trip under way (ActiveJourney), which its time to leave goes by.
    chosen: Map<Int, Int> = emptyMap(),
    // How much later than planned its rows' times are, by the time given and when it arrives then.
    later: (Long, Long) -> Later?,
    // Whether the rider has set out (laterOnTheWay), and when (ActiveJourney.setOut).
    out: Boolean = false,
    setOut: Long = 0,
    // Whether the trip under way goes by its own bus (byItsOwnBus), and its times with it.
    left: (Long) -> Boolean = { false },
    // When the trip under way gets there now, by the time given; null before it starts.
    arrival: ((Long) -> Long)? = null,
    // Whether that goes by a live time (arrivalLive).
    live: (Long) -> Boolean = { false },
    on: OnTrip? = null,
    extra: @Composable () -> Unit = {},
) {
    // What the trip's parts are told (ExtParts.kt): the trip, as route rules get it.
    val about = { JSONObject().put("trip", Slots.trip(trip, r)) }
    val now = rememberNow(10_000) / 1000
    val left = left(now)
    val arriving = arrival?.invoke(now)
    val later = later(now, arriving ?: 0L)
    val arrive = arriving ?: arrivalAhead(trip, r, chosen, later)
    // On a later bus than the plan's, the last ride's own live time isn't the one it gets there by. The plan's own running late still is.
    val arriveLive = (later == null || left || later.own) && live(now)
    val mapPart = rememberPart("trip.map", trip, about)
    val mapped = onMap(trip) && mapPart?.replaced == null
    val taxiOnly = trip.legs.any { it.kind == Transit.LegKind.TAXI } && trip.legs.none { it.kind == Transit.LegKind.RIDE }
    MapPage(
        sheet,
        // Where you are and which way you face before a trip starts, as while it's under way.
        map = if (!mapped) null else ({ modifier, room -> RouteMap(trip, r, modifier, room, draw, me, heading, onMapShown, on) }),
        header = {
            KavPart("trip.header", trip, about) {
                MapPageHeader(if (mapped) null else T("Trip", "נסיעה"), onBack) {
                    ShareButton(onShare)
                    SaveTripButton(saved, onSave)
                    if (!taxiOnly && onStart != null) StartButton(onStart)
                }
            }
        },
    ) {
        Column(with(sheet) { Modifier.peek().lead() }) {
            KavPart("trip.summary", trip, about) { Summary(trip, r, later, leaveAtShown(trip, now, r, asked, chosen, left, setOut), arrive, arriveLive, left) }
            Spacer(Modifier.height(K.gap3))
        }
        // What extensions put round the map, or in its place.
        if (mapPart != null) {
            KavPart(mapPart) {}
            Spacer(Modifier.height(K.gap3))
        }
        KavPart("trip.timeline", trip, about) { Timeline(trip, r, fromLabel, toLabel, onTrack, onReport, arrive, asked, chosen, later, left, arriveLive, out, setOut) }
        Spacer(Modifier.height(K.gap4))
        extra()
        Spacer(Modifier.height(K.gap4 + LocalBottomBarInset.current))
    }
}

@Composable
private fun Summary(trip: Transit.Itinerary, r: Transit.Resolved, later: Later?, start: Long, end: Long, live: Boolean, underWay: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = K.gap4)
            .glassSurface(K.rCard).padding(K.gap4),
    ) {
        val (length, arrives) = summaryTimes(trip, r, later, start, end)
        LiveText(length, style = K.type.largeTitle.tabular)
        // When it arrives, what it costs and the rest of what's true of it, in one line: facts, not buttons.
        val facts = ArrayList<String>()
        val amount = Shown.fareProfile.price(trip)
        if (amount >= 0) facts.add(T.price("%s%.2f".format(Locale.US, trip.currency, amount / 100.0)))
        accessWord(trip, r)?.let(facts::add)
        if (Shown.co2) uk.noammm.kav.data.Emissions.grams(trip, r).takeIf { it >= 0 }?.let { facts.add(co2(it).replace(' ', '\u00A0')) }
        LiveText(androidx.compose.ui.text.buildAnnotatedString {
            append(arrives)
            addStyle(androidx.compose.ui.text.SpanStyle(color = if (live) K.realtime else K.textSecondary), 0, arrives.length)
            facts.forEach { append(" · $it") }
        }, style = K.type.subhead.tabular)
        Spacer(Modifier.height(K.gap3))
        RouteStrip(trip, r, underWay)
        RouteTags(trip, Modifier.padding(top = K.gap3), few = fewLeftTags(trip, r), end = end, hoursLater = later != null && later.end >= 3_600)
    }
}

// What a route is best at, as small ovals on its card and its page: a late train's in red, and a route likely missed.
// end: when it arrives (stillFirst). hoursLater: it goes by a much later bus than the plan's (TripTimes), and isn't the first
// to arrive any more.
@Composable
internal fun RouteTags(trip: Transit.Itinerary, modifier: Modifier = Modifier, few: List<String> = emptyList(),
    end: Long = trip.arr, hoursLater: Boolean = false) {
    val first = "early_arrival" in trip.tags && !hoursLater && stillFirst(end, LocalSoonest.current(rememberNow(10_000) / 1000))
    // The lines with few departures left come after the rest: they're read from the timetable a moment after the
    // card shows, and a tag at the end moves no other.
    val tags = trip.tags.filterNot { !first && it == "early_arrival" }.mapNotNull { tag -> KavPlan.tagWord(tag)?.let { it to (KavPlan.isLate(tag) || tag == KavPlan.LIKELY_MISSED) } } +
        few.map { it to false }
    // Tags that come with a later answer open in place, and go the same way.
    var tagged by remember { mutableStateOf(tags) }
    if (tags.isNotEmpty()) tagged = tags
    androidx.compose.animation.AnimatedVisibility(
        tags.isNotEmpty(), modifier,
        enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), expandFrom = androidx.compose.ui.Alignment.Top) +
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
        exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = androidx.compose.ui.Alignment.Top) +
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(K.gap1), verticalArrangement = Arrangement.spacedBy(K.gap1)) {
            tagged.forEach { (word, late) ->
                Text(
                    word, style = K.type.caption, color = if (late) K.critical else K.textSecondary, maxLines = 1,
                    modifier = Modifier.clip(K.capsule).background(K.fill).padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

// train: a late one says by how much, as the railway's own list does. mode: the ride's kind, for the Hebrew of a canceled one.
internal fun depNote(deps: List<Transit.Departure>, train: Boolean, mode: Mode): String? {
    val d = deps.firstOrNull() ?: return null
    val state = when (d.state) {
        Transit.TimeState.CANCELED -> T("Canceled for this station", if (feminine(mode)) "מבוטלת לתחנה זו" else "מבוטל לתחנה זו")
        Transit.TimeState.REAL_TIME -> null
        Transit.TimeState.REAL_TIME_HIGH -> T("Arrival time is accurate", "זמן ההגעה מדויק")
        Transit.TimeState.REAL_TIME_MEDIUM -> T("Arrival time is fairly accurate", "זמן ההגעה מדויק למדי")
        Transit.TimeState.REAL_TIME_LOW -> T("Arrival time may not be accurate", "ייתכן שזמן ההגעה אינו מדויק")
        Transit.TimeState.STATISTICAL -> T("Based on previous arrivals", "מבוסס על הגעות קודמות")
        Transit.TimeState.STATIC -> T("Scheduled time", "לפי לוח זמנים")
    }
    val alert = when {
        d.alert == 4 -> T("Service alert on this line", "התרעת שירות בקו זה")
        d.alert == 3 -> T("Service change on this line", "שינוי שירות בקו זה")
        d.status == 2 -> (if (train) lateBy(d)?.let(::lateLabel) else null) ?: T("Running late", "באיחור")
        d.status == 4 -> T("Running ahead of schedule", "מקדים את הלוח")
        else -> null
    }
    return listOfNotNull(state, alert).joinToString(" · ").ifBlank { null }
}

fun co2(g: Int): String = if (g < 1000) T("$g g CO2e", "$g גרם CO2e") else T("%.2f kg CO2e", "%.2f ק\"ג CO2e").format(T.decimals, g / 1000.0)

@Composable
private fun Timeline(
    trip: Transit.Itinerary,
    r: Transit.Resolved,
    fromLabel: String,
    toLabel: String,
    onTrack: (Transit.Leg, Int) -> Unit,
    onReport: (ReportFor) -> Unit,
    // When the trip gets there, as the summary says it.
    arrive: Long,
    asked: Long = 0,
    chosen: Map<Int, Int> = emptyMap(),
    later: Later? = null,
    left: Boolean = false,
    live: Boolean = false,
    out: Boolean = false,
    setOut: Long = 0,
) {
    val shaped = trip.legs.filter { it.shape.size >= 2 && it.kind != Transit.LegKind.WALK }
    val fares = remember(trip) { rideFares(trip) }
    // What missing a change costs, for a rider still to set out: on the way, the ride's card says it.
    val missed = remember(trip, r.lines, later, left) {
        if (left) emptyMap<Int, Long>() else longMissedChanges(trip, r, System.currentTimeMillis() / 1000, later)
    }
    fun missedNote(ride: Int) = missed[ride]?.toInt()?.let {
        T("Next one is ${durMinutes(it).replace(' ', '\u00A0')} later", "היציאה הבאה ${heDur(it).replace(' ', '\u00A0')} אחריה")
    }
    val tints = routeTints(shaped, r)
    fun tintOf(l: Transit.Leg) = tints.getOrNull(shaped.indexOf(l)) ?: K.route
    val walk = Seg(K.dim, walk = true)
    val lastRide = trip.legs.lastOrNull { it.kind == Transit.LegKind.RIDE }
    // When a ride gets to the stop it's left at: on the way, by its bus; before, a train as the railway expects it in, a bus as planned.
    fun offAt(l: Transit.Leg, i: Int): Long = (if (r.isTrain(l) && !out) r.alightAt(l) else l.arr) + (later?.arr(i) ?: 0)
    fun ready(i: Int): Long = readyAt(trip, i) { offAt(trip.legs[it], it) }
    fun nextFromSameStop(i: Int): Int {
        var j = i + 1
        while (j < trip.legs.size) {
            val l = trip.legs[j]
            when {
                // Not across a stop on the way: the ride on from it is boarded on its own, under the stop's row.
                l.visit != null -> return -1
                l.kind == Transit.LegKind.RIDE -> return if (l.fromStop > 0 && l.fromStop == trip.legs[i].toStop) j else -1
                l.kind == Transit.LegKind.WAIT -> j++
                l.kind == Transit.LegKind.WALK && (l.pathway || (l.minutes < 1 && l.meters <= 30)) -> j++
                else -> return -1
            }
        }
        return -1
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = K.gap4)
            .panel(K.rCard).padding(vertical = K.gap2),
    ) {
        val start = rememberTripEnd(fromLabel, trip.legs.firstOrNull()?.way?.firstOrNull())
        Rail(Mark.START, null, walk, node = endNode(start)) {
            val (time, label) = leaveEndpoint(trip, rememberNow(10_000) / 1000, r, asked, chosen, left, setOut)
            Endpoint(placeLabel(fromLabel), time, label, start)
        }
        var boarded = -1
        trip.legs.forEachIndexed { i, l ->
            // A stop on the way, before the leg on from it: its name and when the rider is there, as a trip page
            // has its extra stop; how long and until when, where they asked to stay.
            l.visit?.let { at ->
                Rail(Mark.STOP, walk, walk, K.textSecondary) {
                    val name = at.place.ifBlank { T("Stop on the way", "עצירה בדרך") }
                    val until = hm.format(Date((at.until + (later?.dep(i) ?: 0)) * 1000))
                    if (at.stay) Step("$name · ${durMinutes(at.minutes)}", T("until $until", "עד $until"))
                    else Step(name, hm.format(Date((at.from + (later?.dep(i) ?: 0)) * 1000)))
                }
            }
            when (l.kind) {
                Transit.LegKind.WALK -> {
                    val prev = trip.legs.getOrNull(i - 1)
                    // Walks one after another are one walk, but for the one on from a stop on the way.
                    if (prev?.kind != Transit.LegKind.WALK || l.visit != null) {
                        var mins = 0; var metres = 0; var j = i
                        while (j < trip.legs.size && trip.legs[j].kind == Transit.LegKind.WALK && (j == i || trip.legs[j].visit == null)) {
                            mins += trip.legs[j].wholeMinutes; metres += trip.legs[j].wholeMeters; j++
                        }
                        // All of the trip: as long as the summary says, which goes by when the walk under way gets there.
                        if (left && i == 0 && j == trip.legs.size) mins = (arrive / 60 - (if (setOut > 0) setOut else trip.dep) / 60).toInt()
                        if (mins >= 1 || metres > 30) Rail(Mark.NONE, walk, walk) {
                            KavPart("trip.walk", l, { leg(trip, r, i).put("metres", metres).put("minutes", mins) }) { Step(walkLabel(metres, mins), null) }
                        }
                    }
                }
                Transit.LegKind.TAXI -> Rail(Mark.NONE, Seg(K.muted), Seg(K.muted)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                        GettPill(l)
                        Text(durMinutes(l.minutes), style = K.type.subhead)
                    }
                }
                Transit.LegKind.BIKE -> Rail(Mark.NONE, Seg(K.muted), Seg(K.muted)) {
                    Step(cycleLabel(l), null)
                }
                // A ride in someone's car: how long, then where it lets the rider out and when.
                Transit.LegKind.CAR -> {
                    val car = Seg(tintOf(l))
                    Rail(Mark.NONE, car, car) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                            CarGlyph()
                            Text(T("Ride in a car · ${durMinutes(l.minutes)}", "נסיעה ברכב · ${durMinutes(l.minutes)}"), style = K.type.subhead)
                        }
                    }
                    Rail(Mark.STOP, car, walk, tintOf(l)) { Step(carOffWords(l), hm.format(Date((l.arr + (later?.arr(i) ?: 0)) * 1000))) }
                }
                Transit.LegKind.RIDE -> {
                    val wait = trip.legs.getOrNull(i - 1)?.takeIf { w -> w.kind == Transit.LegKind.WAIT }
                    val tint = tintOf(l)
                    val ride = Seg(tint)
                    val mode = legMode(l, r)
                    if (boarded != i) {
                        val board = r.stop(l.fromStop)
                        Rail(Mark.STOP, walk, ride, tint) {
                            StopRowDetail(
                                stopRowName(r, l.fromStop, T("Board here", "עלייה כאן")), board?.code,
                                hm.format(Date((l.dep + (later?.dep(i) ?: 0)) * 1000)), mode,
                                platform = r.platform(l, wait),
                                streetView = (board?.point ?: l.shape.firstOrNull())?.let { lookAt(it, l, r, board) },
                                note = missedNote(i),
                            )
                            Spacer(Modifier.height(K.gap2))
                            KavPart("trip.ride", l, { leg(trip, r, i) }) { BoardCard(l, wait, r, onTrack, onReport, fares[i], asked, left, ready(i)) { leg(trip, r, i) } }
                        }
                    }
                    val alight = r.stop(l.toStop)
                    val n = nextFromSameStop(i)
                    if (n >= 0) {
                        val next = trip.legs[n]
                        val nextWait = trip.legs.getOrNull(n - 1)?.takeIf { w -> w.kind == Transit.LegKind.WAIT }
                        val arrive = hm.format(Date(offAt(l, i) * 1000))
                        // From train to train: where the next one leaves from, against where this one comes in.
                        val change = trainChange(l, next, nextWait, r)
                        Rail(Mark.STOP, ride, Seg(tintOf(next)), tintOf(next)) {
                            StopRowDetail(
                                stopRowName(r, l.toStop, T("Change here", "החלפה כאן")), alight?.code,
                                hm.format(Date((next.dep + (later?.dep(n) ?: 0)) * 1000)), legMode(next, r),
                                platform = r.platform(next, nextWait),
                                streetView = alight?.point?.let { lookAt(it, l, r, alight) },
                                note = listOfNotNull(T("Change here · you arrive $arrive", "החלפה כאן · מגיעים ב-$arrive"), missedNote(n)).joinToString("\n"),
                            )
                            change?.let {
                                Spacer(Modifier.height(K.gap2))
                                ChangeBlock(it)
                            }
                            Spacer(Modifier.height(K.gap2))
                            KavPart("trip.ride", next, { leg(trip, r, n) }) { BoardCard(next, nextWait, r, onTrack, onReport, fares[n], asked, left, ready(n)) { leg(trip, r, n) } }
                        }
                        boarded = n
                    } else {
                        // Getting off one train to walk to another: the platform it comes in at.
                        Rail(Mark.STOP, ride, walk, tint) {
                            StopRowDetail(
                                stopRowName(r, l.toStop, T("Get off here", "ירידה כאן")), alight?.code,
                                hm.format(Date((if (l === lastRide && !out) lastOffAt(l, r, later?.arr(i) ?: 0, arrive) else offAt(l, i)) * 1000)), mode,
                                platform = if (r.isTrain(l)) r.alightPlatform(l) else "",
                                streetView = alight?.point?.let { lookAt(it, l, r, alight) },
                            )
                        }
                    }
                }
                else -> {}
            }
        }
        val end = rememberTripEnd(toLabel, trip.legs.lastOrNull()?.shape?.lastOrNull())
        Rail(Mark.END, walk, null, node = endNode(end)) {
            Endpoint(toLabel, hm.format(Date(arrive * 1000)), T("Arrive", "הגעה"), end, live)
        }
    }
}

// What a ride's or walk's part is told: the trip, the leg as route rules get it, and its index in the trip's legs.
private fun leg(trip: Transit.Itinerary, r: Transit.Resolved, i: Int): JSONObject =
    JSONObject().put("trip", Slots.trip(trip, r)).put("leg", uk.noammm.kav.ext.Pipeline.legJson(trip.legs[i], r)).put("index", i)

// Under a ride's line: how many stops and minutes it rides, and its own fare (rideFares).
@Composable
private fun RideSummary(l: Transit.Leg, r: Transit.Resolved, fare: Int?) {
    val price = fare?.let { T.price("%s%.2f".format(Locale.US, l.currency, Shown.fareProfile.price(it, l.currency) / 100.0)) }
    if (l.options.size != 1 && price == null) return
    Separator(0.dp)
    Box(Modifier.padding(vertical = K.gap1)) {
        if (l.options.size == 1) RideStops(l, r) { Step(rideLabel(l), price) }
        else Step(T("Fare", "מחיר"), price)
    }
}

// Each ride's own fare, by leg index. A plan gives every ride of a stretch one ticket covers the whole ticket's price
// (three rides of 42.00 on a 42.00 trip), so a price goes on the first ride of each such stretch only; and none goes on
// any ride when the prices don't add up to the trip's, as a wrong price is worse than none.
internal fun rideFares(trip: Transit.Itinerary): Map<Int, Int> {
    val rides = trip.legs.withIndex().filter { it.value.kind == Transit.LegKind.RIDE && it.value.fare >= 0 }
    if (rides.isEmpty()) return emptyMap()
    if (rides.sumOf { it.value.fare } == trip.fare) return rides.associate { it.index to it.value.fare }
    val stretches = rides.filterIndexed { n, ride -> n == 0 || rides[n - 1].value.fare != ride.value.fare }
    if (trip.fare >= 0 && stretches.sumOf { it.value.fare } != trip.fare) return emptyMap()
    return stretches.associate { it.index to it.value.fare }
}

private fun walkLabel(metres: Int, mins: Int): String {
    val d = if (metres > 0) distanceLabel(metres.toDouble()) else null
    val m = if (mins >= 1) durMinutes(mins) else null
    val walk = T("Walk", "הליכה")
    return listOfNotNull(walk, d, m).let {
        if (it.size == 3) "$walk ${it[1]} · ${it[2]}" else it.joinToString(" ")
    }
}

// The ride's step opens to every stop it passes on the way.
@Composable
private fun RideStops(l: Transit.Leg, r: Transit.Resolved, opens: Boolean = true, label: @Composable () -> Unit) {
    var open by remember(l) { mutableStateOf(false) }
    LaunchedEffect(opens) { if (!opens) open = false }
    val between = l.stops.drop(1).dropLast(1)
    Column(Modifier.fillMaxWidth()
        .then(if (between.isEmpty() || !opens) Modifier else Modifier.clickable(role = Role.Button,
            onClickLabel = if (open) T("Hide the stops", "הסתרת התחנות") else T("Show the stops", "הצגת התחנות")) { open = !open })) {
        label()
        // The stops on the way unfold downwards under the ride and fold back into it.
        androidx.compose.animation.AnimatedVisibility(
            open,
            enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top) +
                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
            exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top) +
                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
        ) {
            Column(Modifier.padding(start = 23.dp, top = K.gap2), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                between.forEach { id ->
                    Text(r.stopName(id) ?: "…", fontSize = 14.sp, color = K.dim)
                }
            }
        }
    }
}

@Composable
// opens: whether a tap on it opens its stops. Where it doesn't, the tap is the card's around it, and stops it showed fold
// away: navigation's Select a line picks a line by it, and only the line picked opens (Noam, 14 Dec 2026).
internal fun RideDetails(ride: Transit.Leg, r: Transit.Resolved, opens: Boolean = true, lead: (@Composable () -> Unit)? = null) {
    val own = remember(ride) { ride.copy(alternatives = emptyList()) }
    RideStops(own, r, opens) { Step(rideLabel(own), null, lead) }
}

// The ride's stops and time; for a ride several lines can take, from the least to the most of them when they differ.
internal fun rideLabel(l: Transit.Leg): String {
    val counts = l.options.map { it.stops.size - 1 }.filter { it > 0 }
    val fewest = counts.minOrNull() ?: 0
    val most = counts.maxOrNull() ?: 0
    val stops = when {
        fewest != most -> T("$fewest-$most stops", "$fewest-$most תחנות")
        most == 1 -> T("1 stop", "תחנה אחת")
        else -> T("$most stops", "$most תחנות")
    }
    val minutes = l.options.filter { it.arr > it.dep }.map { it.minutes }.ifEmpty { listOf(l.minutes) }
    val quickest = minutes.min()
    val slowest = minutes.max()
    val time = when {
        quickest == slowest -> durMinutes(quickest)
        slowest < 60 -> listOf(quickest, slowest).joinToString("-").let { T("$it min", "$it דק׳") }
        else -> durMinutes(quickest) + T(" to ", " עד ") + durMinutes(slowest)
    }
    return if (most > 0) T("Ride $stops · $time", "נסיעה $stops · $time") else T("Ride $time", "נסיעה $time")
}

private class Seg(val tint: Color, val walk: Boolean = false)

private enum class Mark { START, END, STOP, NONE }

@Composable
private fun Rail(
    mark: Mark,
    above: Seg?,
    below: Seg?,
    tint: Color = K.text,
    // How far down the row its mark is: level with the row's name.
    node: Dp = 21.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    // The rail is drawn behind the row as tall as it is now. A canvas filling the row's intrinsic height would make the
    // row as tall as a step still unfolding, and what's under it would jump.
    Row(Modifier.fillMaxWidth().drawBehind {
            val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - 22.dp.toPx() else 22.dp.toPx()
            val nodeY = node.toPx().coerceAtMost(size.height * .5f)
            val ring = 7.dp.toPx()
            fun stretch(s: Seg?, from: Float, to: Float) {
                if (s == null || to <= from) return
                if (!s.walk) {
                    drawLine(s.tint, Offset(x, from), Offset(x, to), 5.dp.toPx(), StrokeCap.Butt)
                    return
                }
                val step = 6.dp.toPx()
                var y = from + step / 2
                while (y < to) { drawCircle(s.tint, 1.7.dp.toPx(), Offset(x, y)); y += step }
            }
            val gap = if (mark == Mark.NONE) 0f else ring
            stretch(above, 0f, nodeY - gap)
            stretch(below, nodeY + gap, size.height)
            val at = Offset(x, nodeY)
            when (mark) {
                Mark.START -> drawCircle(K.text, ring - 1.5.dp.toPx(), at, style = Stroke(2.5.dp.toPx()))
                Mark.END -> drawCircle(K.text, ring - 1.dp.toPx(), at)
                Mark.STOP -> drawCircle(tint, ring - 1.5.dp.toPx(), at, style = Stroke(3.dp.toPx()))
                Mark.NONE -> {}
            }
        }) {
        Spacer(Modifier.width(44.dp))
        Column(
            Modifier.weight(1f).padding(end = K.gap4, top = K.gap2, bottom = K.gap2),
            content = content,
        )
    }
}

// A trip ending on a train, or on the walk from one, arrives when the train does, as the railway expects it in, and
// the walk after it as long as planned: else a late train's trip arrived before its train. Past a stop on the way,
// the plan. later: how much later its times are when it leaves on a later bus than the plan's.
internal fun tripEndAt(trip: Transit.Itinerary, r: Transit.Resolved, later: Later? = null): Long {
    val planned = trip.arr + (later?.end ?: 0L)
    val i = trip.legs.indexOfLast { it.kind == Transit.LegKind.RIDE }
    val ride = trip.legs.getOrNull(i)?.takeIf(r::isTrain) ?: return planned
    if (trip.legs.drop(i + 1).any { it.kind != Transit.LegKind.WALK || it.visit != null }) return planned
    return planned + (r.alightAt(ride) - ride.arr)
}

// When the trip's last ride gets to its stop, a late or an early bus too, beside the time the trip ends by: never after
// it. later: how much later than planned it leaves on a later bus.
internal fun lastOffAt(ride: Transit.Leg, r: Transit.Resolved, later: Long, end: Long): Long {
    val live = r.alightAt(ride)
    return when {
        r.isTrain(ride) -> live + later
        later > 0 -> maxOf(ride.arr + later, live)
        else -> live
    }.coerceAtMost(end)
}

// The summary's length of the trip and when it arrives, by the same start and end as the trip's first and last rows
// (leaveAtShown, arrivalAhead), as its card says them (TripTimes).
internal fun summaryTimes(
    trip: Transit.Itinerary, r: Transit.Resolved, later: Later? = null, start: Long = trip.dep, end: Long = arrivalAhead(trip, r, emptyMap(), later),
): Pair<String, String> {
    return durMinutes((end / 60 - start / 60).toInt()) to T("Arrives ${hm.format(Date(end * 1000))}", "הגעה ב-${hm.format(Date(end * 1000))}")
}

// The time to leave the trip's first row says: once the rider has set out, when they did (setOut); told to hurry (left), the time
// they had to leave at.
internal fun leaveAtShown(trip: Transit.Itinerary, now: Long, r: Transit.Resolved, asked: Long, chosen: Map<Int, Int>, left: Boolean, setOut: Long = 0): Long =
    (if (setOut > 0) setOut else if (left) leavePlan(trip)?.let { leaveAtFor(boardsAt(it, r, chosen), it.walkS, it.marginS) } else leaveTime(trip, r, chosen, now, asked)?.at) ?: trip.dep

// end: the place's tile, as a stop has its photo: a favourite's icon, a place's photo from Google Maps; none for where
// you are or a pinned spot.
// The trip's leave time and what it is, as its card says it: "Now" while leaving now still makes the first ride
// (leavesNow()), else the time to leave at. left, setOut: as leaveAtShown has them.
internal fun leaveEndpoint(
    trip: Transit.Itinerary, now: Long, r: Transit.Resolved? = null, asked: Long = 0, chosen: Map<Int, Int> = emptyMap(),
    left: Boolean = false, setOut: Long = 0,
): Pair<String, String> {
    if (setOut > 0) return hm.format(Date(setOut * 1000)) to T("Left at", "יצאתם בשעה")
    if (left && r != null) {
        return hm.format(Date(leaveAtShown(trip, now, r, asked, chosen, true) * 1000)) to T("Leave at", "יציאה בשעה")
    }
    // A route that begins with a walk goes by the bus's live time less the walk and a margin.
    val leave = if (r != null) leaveTime(trip, r, chosen, now, asked) else null
    if (leave != null) {
        return if (leave.now) T("Now", "עכשיו") to T("Leave", "יציאה")
        else hm.format(Date(leave.at * 1000)) to T("Leave at", "יציאה בשעה")
    }
    return if (leavesNow(trip, now)) T("Now", "עכשיו") to T("Leave", "יציאה")
    else hm.format(Date(trip.dep * 1000)) to T("Leave at", "יציאה בשעה")
}

@Composable
private fun Endpoint(label: String, time: String, when_: String, end: TripEnd? = null, live: Boolean = false) {
    // The name, with nothing under it, centred on the tile (two lines of it as one block), and the time's first line
    // level with the name's, as a stop's row has its time beside its name.
    Layout(
        {
            if (end != null) TripEndTile(end)
            Text(label, style = K.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            TimeColumn(time, live)
            Text(when_, style = K.type.caption, color = K.textTertiary)
        },
        Modifier.fillMaxWidth(),
    ) { parts, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val tile = if (end != null) parts[0].measure(loose) else null
        val times = parts[parts.size - 2].measure(loose)
        val what = parts[parts.size - 1].measure(loose)
        val start = if (tile != null) tile.width + K.gap3.roundToPx() else 0
        val room = (constraints.maxWidth - start - K.gap2.roundToPx() - maxOf(times.width, what.width)).coerceAtLeast(0)
        val under = room < NAME_ROOM.toPx() * fontScale
        val name = parts[parts.size - 3].measure(loose.copy(maxWidth = if (under) (constraints.maxWidth - start).coerceAtLeast(0) else room))
        val top = ((tile?.height ?: 0) - name.height).coerceAtLeast(0) / 2
        val timesTop = if (under) top + name.height else top
        layout(constraints.maxWidth, maxOf(tile?.height ?: 0, top + name.height, timesTop + times.height + what.height)) {
            tile?.placeRelative(0, 0)
            name.placeRelative(start, top)
            // With what it means under it, each from the name's side under the name, and from the row's end beside it.
            times.placeRelative(if (under) start else constraints.maxWidth - times.width, timesTop)
            what.placeRelative(if (under) start else constraints.maxWidth - what.width, timesTop + times.height)
        }
    }
}

// The least room, at the usual text size, that a name keeps beside its time. With less, in large text or in the panel of
// a phone on its side, the time goes under it instead of leaving it a few letters.
private val NAME_ROOM = 88.dp

@Composable
private fun NameAndTime(modifier: Modifier, time: @Composable () -> Unit, name: @Composable ColumnScope.() -> Unit) = Layout(
    { Column(content = name); time() }, modifier,
) { parts, constraints ->
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val times = parts[1].measure(loose)
    val room = constraints.maxWidth - K.gap2.roundToPx() - times.width
    val under = room < NAME_ROOM.toPx() * fontScale
    val names = parts[0].measure(loose.copy(maxWidth = if (under) constraints.maxWidth else room))
    layout(constraints.maxWidth, if (under) names.height + times.height else maxOf(names.height, times.height)) {
        names.placeRelative(0, 0)
        times.placeRelative(if (under) 0 else constraints.maxWidth - times.width, if (under) names.height else 0)
    }
}

// Where an end's rail mark goes: level with its name, centred on its tile where it has one.
private fun endNode(end: TripEnd?): Dp = if (end != null) K.gap2 + 20.dp else 21.dp

internal fun legMode(ride: Transit.Leg, r: Transit.Resolved): Mode =
    modeOf(r.routeType(r.line(ride.lineId)?.agencyId ?: -1))

@Composable
private fun StopRowDetail(
    name: String,
    code: String?,
    time: String,
    mode: Mode? = null,
    platform: String = "",
    note: String? = null,
    // Where the stop is, for a look at it in Street View: one that's hidden or has no sign is easier to find.
    streetView: StreetLook? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        if (mode == Mode.BUS && streetView != null) {
            StopGlyphOrPhoto(null, photo = StopLook(streetView, name))
            Spacer(Modifier.width(K.gap3))
        }
        NameAndTime(Modifier.weight(1f), { TimeColumn(time) }) {
            Text(name, style = K.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!code.isNullOrBlank()) Text(T("Stop $code", "תחנה $code"), style = K.type.subhead)
            // A note that comes with live times opens under the name instead of pushing the timeline down at once.
            var noted by remember { mutableStateOf(note) }
            if (note != null) noted = note
            androidx.compose.animation.AnimatedVisibility(
                note != null,
                enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), expandFrom = androidx.compose.ui.Alignment.Top) +
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
                exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = androidx.compose.ui.Alignment.Top) +
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
            ) { Text(noted.orEmpty(), style = K.type.subhead) }
            if (platform.isNotBlank()) {
                Spacer(Modifier.height(K.gap1))
                PlatformTag(platform)
            }
        }
    }
}

@Composable
private fun Step(label: String, trailing: String?, glyph: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (glyph != null) { glyph(); Spacer(Modifier.width(K.gap2)) }
        Text(label, style = K.type.subhead, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = K.type.subhead.tabular)
    }
}

@Composable
private fun BoardCard(
    ride: Transit.Leg,
    wait: Transit.Leg?,
    r: Transit.Resolved,
    onTrack: (Transit.Leg, Int) -> Unit,
    onReport: (ReportFor) -> Unit,
    fare: Int?,
    asked: Long = 0,
    left: Boolean = false,
    // When the rider is there, changing to it (readyAt).
    ready: Long = 0,
    // What its paying's part (ride.pay) is told.
    about: () -> JSONObject,
) {
    val now = rememberNow(10_000) / 1000
    val all = Transit.boardingOptions(ride, wait)
    // Each line's next departures, which its row shows, and by which the lines are ordered (boardingOrder).
    val depsOf = all.map { (option, boarding) ->
        androidx.compose.runtime.key(option.lineId) { boardingShown(rememberLineDepartures(option, boarding, r, now, ready = ready), ride, now, asked) {
            left && r.stillDue(option, it, now)
        } }
    }
    val order = boardingOrder(depsOf)
    val options = order.map { all[it] to depsOf[it] }
    // Only then do the rows slide: pushed down by one that opens its stops, they go with it.
    var placed by remember { mutableStateOf(order) }
    LaunchedEffect(order) { placed = order }
    val payPart = if (Shown.payments) rememberPart("ride.pay", ride, about) else null
    androidx.compose.runtime.CompositionLocalProvider(LocalOnFill provides true) { Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(K.rTile)).background(K.fill).padding(horizontal = K.gap3, vertical = K.gap1)) {
        if (options.size > 1) Text(T("Take one of these lines", "בחרו אחד מהקווים האלה"), fontSize = 14.sp, color = K.dim)
        options.forEachIndexed { index, (pair, deps) ->
            val (option, boarding) = pair
            if (index > 0) Box(Modifier.fillMaxWidth().padding(vertical = K.gap2).height(1.dp).background(K.border))
            // Each row the line's own: as the first one left, the rows after it faded from the departure of the line before theirs.
            // They slide past each other, as on navigation's card.
            androidx.compose.runtime.key(option.lineId) { Box(Modifier.glide(enabled = placed != order, passing = .7f)) {
                BoardOption(option, boarding, r, deps, onTrack, onReport, pay = Shown.payments && payPart?.replaced == null, showPlatform = options.size > 1,
                    trip = if (left) uk.noammm.kav.trainOf(option) else option.tripId)
            } }
        }
        RideSummary(ride, r, fare)
        // Paying is a button beside the line, as on the trip's cards; what extensions add to it is here.
        if (payPart != null) Box(Modifier.padding(bottom = K.gap2)) { RidePay(ride, r, about, part = payPart, button = true) }
    } }
}

// A line's departures as its row shows them: none gone over a minute ago, and leaving at a time (asked), none before its
// minute but the ride's own bus, as the route's card lists them (Transit.cardDepartures()). waited: one still waited for on
// the way though its time is past, a train that may still stand at the station.
internal fun boardingShown(
    deps: List<Transit.Departure>, ride: Transit.Leg, now: Long, asked: Long, waited: (Transit.Departure) -> Boolean = { false },
): List<Transit.Departure> =
    deps.filter { (it.timeUtc >= now - 60 || waited(it)) && (it.tripId == ride.tripId || it.timeUtc >= asked - 60) }

// A leg's lines in the order they're shown, all of them, as the route's card names them all: each by its next
// departure, live where known, again as the times come, the soonest first and one with none left last. The line taken
// isn't changed by the order: the plan's, or the rider's pick.
internal fun boardingOrder(depsOf: List<List<Transit.Departure>>): List<Int> =
    depsOf.indices.sortedWith(compareBy({ depsOf[it].firstOrNull()?.timeUtc ?: Long.MAX_VALUE }, { it }))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoardOption(
    ride: Transit.Leg,
    wait: Transit.Leg?,
    r: Transit.Resolved,
    lineDeps: List<Transit.Departure>,
    onTrack: (Transit.Leg, Int) -> Unit,
    onReport: (ReportFor) -> Unit,
    pay: Boolean,
    showPlatform: Boolean = false,
    // The one it goes by on the way, which can be a later train than the plan's.
    trip: Long = ride.tripId,
) {
    val info = r.line(ride.lineId)
    val agency = info?.agencyId ?: -1
    val rt = if (info != null) r.routeType(agency) else 3
    val number = badgeName(ride, trip, r)
    val plate = linePlate(rt, agency) { sababusColor(number) ?: Operators.of(r, agency) }
    val now = System.currentTimeMillis() / 1000
    Column(Modifier.fillMaxWidth().padding(vertical = K.gap2)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val said = lineDescription(rt, uk.noammm.kav.numberOf(ride, trip, r).ifBlank { null })
            // The strip look for buses, when chosen in Settings.
            BadgeLookSwitch(K.lineBadgeAppearance == LineBadgeAppearance.STRIP && modeOf(rt) == Mode.BUS) { strip ->
                if (strip) Box(Modifier.clearAndSetSemantics { contentDescription = said }) {
                    LinePlateBadge(number, Mode.BUS, plate,
                        look = LineBadgeAppearance.STRIP)
                } else Row(
                    Modifier.clearAndSetSemantics { contentDescription = said }
                        .clip(RoundedCornerShape(K.rBadge)).background(plate?.fill ?: K.fill)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AgencyMark(rt, agency, plate?.ink ?: K.muted, 15.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        sababusLabel(number) ?: number,
                        style = K.type.bodyStrong, color = plate?.ink ?: K.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp),
                    )
                }
            }
            Spacer(Modifier.width(K.gap3))
            Column(Modifier.weight(1f)) {
                info?.destination?.ifBlank { null }?.let {
                    Text(T("to ${shownName(it)}", "לכיוון ${shownName(it)}"), fontSize = 14.sp, color = K.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(rideBy(rt, r.agencyName(agency)?.let(::operatorLabel)), fontSize = 12.sp, color = K.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                // A platform given once the operator names it opens under them: beside them it left the direction no room.
                val platform = if (showPlatform) r.platform(ride, wait) else ""
                var platformShown by remember { mutableStateOf(platform) }
                if (platform.isNotBlank()) platformShown = platform
                androidx.compose.animation.AnimatedVisibility(
                    platform.isNotBlank(),
                    enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)) +
                        androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
                    exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)) +
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
                ) {
                    Column {
                        Spacer(Modifier.height(K.gap1))
                        PlatformTag(platformShown)
                    }
                }
            }
            if (pay) {
                Spacer(Modifier.width(K.gap2))
                RidePayOrTicket(ride, r, rideTicket(RavPass.section(ride, r), info?.number, ride.dep * 1000, ridePlate(ride, r), rideStop(ride, r)))
            }
            // The report flag slides in at the row's end.
            val report = rideReport(ride, r, null, minOf(ride.dep, now))
            var reportShown by remember { mutableStateOf(report) }
            if (report != null) reportShown = report
            androidx.compose.animation.AnimatedVisibility(
                report != null,
                enter = androidx.compose.animation.expandHorizontally(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)) +
                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
            exit = androidx.compose.animation.shrinkHorizontally(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f)) +
                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
            ) {
                Row {
                    Spacer(Modifier.width(K.gap2))
                    ReportButton { reportShown?.let(onReport) }
                }
            }
        }
        if (showPlatform) {
            Spacer(Modifier.height(K.gap1))
            RideDetails(ride, r)
        }
        val deps = lineDeps.take(3)
        // The departures open under the line once they're in; what's known of them fades from one note to the next.
        var depsShown by remember { mutableStateOf(deps) }
        if (deps.isNotEmpty()) depsShown = deps
        androidx.compose.animation.AnimatedVisibility(
            deps.isNotEmpty(),
            enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), expandFrom = androidx.compose.ui.Alignment.Top) +
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
        exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = androidx.compose.ui.Alignment.Top) +
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
        ) {
            Column {
                Spacer(Modifier.height(K.gap2))
                Text(T("Departures", "יציאות"), fontSize = 14.sp, color = K.dim)
                Spacer(Modifier.height(K.gap1))
                DepartureTimes(depsShown, now, waited = ride.tripId)
                CrowdMeter(ride, r, depsShown.firstOrNull())
                androidx.compose.animation.AnimatedContent(
                    depNote(depsShown, r.isTrain(ride), modeOf(rt)),
                    transitionSpec = {
                        (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60)) togetherWith
                            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)))
                            .using(androidx.compose.animation.SizeTransform(clip = false) { _, _ -> androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f) })
                    },
                    label = "depNote",
                ) { said -> if (said != null) Text(said, fontSize = 14.sp, color = K.dim, modifier = Modifier.padding(top = K.gap1)) }
            }
        }
        AlertRow(lineAlert(r, ride, wait))
        // Not boarded yet, so the soonest bus of the line still to come, as on the trip's map.
        val bus = shownArrival(ride, ride to wait, r, now)?.takeIf { it.hasLocation }
        // With no position for any, the soonest timed live: Live location looks for it on Kav's server, or says it has none.
        val timed = deps.firstNotNullOfOrNull { d ->
            r.live[Transit.ArrivalKey(ride.fromStop, d.tripId)]?.takeIf { it.rtUtc > 0 && it.status != 3 }
        }
        Spacer(Modifier.height(K.gap2))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(K.gap2), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
            LiveLocationButton(bus != null, bus?.let { freshColour(freshnessOf(it.sampleUtc, now)) } ?: K.realtime) {
                onTrack((bus ?: timed)?.let { a ->
                    // Another train is another number: each run is a route of its own.
                    ride.copy(tripId = a.tripId, shortName = uk.noammm.kav.numberOf(ride, a.tripId, r).ifBlank { ride.shortName })
                } ?: ride, ride.fromStop)
            }
            lineOpener(ride)?.let { open ->
                CardButton(T("All departures", "כל היציאות")) { open(ride, r) }
            }
        }
    }
}

// The ministry timetable's line: not for an extension's ride, whose line isn't in it.
@Composable
internal fun lineOpener(ride: Transit.Leg): ((Transit.Leg, Transit.Resolved) -> Unit)? =
    LocalLineOpener.current?.takeIf { !uk.noammm.kav.data.RailTrip.owns(ride.lineId) && !uk.noammm.kav.ext.RefTable.isHandle(ride.lineId) }

// A small button inside a card: the secondary look at the size of the card's own lines, 40 high (48 to the touch).
@Composable
internal fun CardButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier.minimumInteractiveComponentSize().heightIn(min = 40.dp).clip(K.capsule).background(controlFill)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = K.gap4),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = K.type.subhead, color = K.text, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

// Every time down the timeline ends on one edge.
@Composable
private fun TimeColumn(time: String, live: Boolean = false) {
    Column(Modifier.widthIn(min = 56.dp), horizontalAlignment = Alignment.End) {
        LiveText(time, style = K.type.subhead.tabular, color = if (live) K.realtime else K.text)
    }
}
