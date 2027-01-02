@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.*
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.rememberTransition
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.KavModel
import uk.noammm.kav.Prefs
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.followsBus
import uk.noammm.kav.requestLocationOnce
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.KavPlan
import uk.noammm.kav.data.Source
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.Transit.Place
import uk.noammm.kav.data.TripLink
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.SentimentDissatisfied
import uk.noammm.kav.data.RailTrip
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.Tab
import uk.noammm.kav.ext.Actions
import uk.noammm.kav.ext.ResultsButtons
import uk.noammm.kav.ext.SafeMode

// How many times extensions may have the search on screen asked again ("results.refresh") before the rider asks for it
// again or for another: one that asks after every answer it's given would otherwise keep Kav's server searching for as
// long as the results are open.
internal class RefreshLimit {
    private var search: Any? = null
    private var asked = 0
    fun allows(search: Any): Boolean {
        if (search != this.search) { this.search = search; asked = 0 }
        return asked++ < MOST
    }
    fun clear() { asked = 0 }
    companion object { const val MOST = 3 }
}

// Whether the results show, and the planner's tab picked on them. The tab is for that search: the next one opens
// on the rider's own choice (KavPlan.opensOn). It's forgotten as they open, not as they close, so the tabs don't move on
// their way out; a search started elsewhere while they're open (a stop's board, a recent trip) forgets it itself.
internal class ResultsShown {
    var tab by mutableStateOf<String?>(null)
    private var shown by mutableStateOf(false)
    operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>) = shown
    operator fun setValue(owner: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) {
        if (value && !shown) tab = null
        shown = value
    }
}

// A route an extension pinned on top of its tab: its title, and the route as Kav read it.
private class PinnedRoute(val title: String, val trip: Transit.Itinerary, val resolved: Transit.Resolved)

private data class OpenTrip(
    val trip: Transit.Itinerary,
    val resolved: Transit.Resolved,
    val fromLabel: String,
    val toLabel: String,
    val resume: Boolean = false,
    val backHome: Boolean = false,
    // The stops on the way it was planned through, kept with the trip so it's planned through them again.
    val stopovers: List<Transit.Place> = emptyList(),
    // Opened from a list leaving at a time: that time, whose minute its boarding times start from as the card's; else 0.
    val asked: Long = 0,
    // Home fades into it (HomePull) rather than it coming in from the side.
    val fades: Boolean = false,
    // With the trip's page over navigation.
    val page: Boolean = false,
)

private enum class Sort(val labelText: () -> String) {
    RECOMMENDED({ T("Recommended", "מומלץ") }),
    FASTEST({ T("Fastest", "המהיר ביותר") }),
    EARLIEST_DEPARTURE({ T("Departs first", "יציאה מוקדמת") }),
    EARLIEST_ARRIVAL({ T("Arrives first", "הגעה מוקדמת") }),
    LEAST_TRANSFERS({ T("Fewest transfers", "פחות החלפות") }),
    LEAST_WALKING({ T("Least walking", "פחות הליכה") }),
    CHEAPEST({ T("Cheapest", "הזול ביותר") }),
    LOWEST_CO2({ T("Lowest CO2", "פליטת CO2 נמוכה") }),
}

private const val TOO_CLOSE_M = 120.0
// Marks a search between two places too close to plan; the card it shows says its own words.
private val TOO_CLOSE: () -> String = { "too-close" }

internal val HERE = listOf("Current location", "המיקום הנוכחי")

private fun timeWay(type: Int) = when (type) {
    Transit.TIME_ARRIVAL -> "arrive"
    Transit.TIME_LAST -> "last"
    else -> "depart"
}

private fun hereName() = T(HERE[0], HERE[1])

// The same as it's kept with a trip: always one of HERE, whatever language is added, so it's known again later (placeLabel).
private fun hereKept() = T.own(HERE[0], HERE[1])

// A trip's start as shown: where the rider was or is, in Kav's language now, whichever language it was named in when the
// trip was made.
internal fun placeLabel(label: String): String = when (label) {
    in HERE -> hereName()
    in SAVED_STARTS -> T("Saved start", "נקודת ההתחלה השמורה")
    else -> label
}

// "From" a trip's start in Hebrew. Kav's own words for it take the prefix straight on, as any Hebrew word does
// ("מהמיקום הנוכחי"); a place's name takes it after a maqaf, and a Latin one straight on (heJoin).
internal fun fromPlaceHe(label: String): String = when (label) {
    in HERE -> "מ" + HERE[1]
    in SAVED_STARTS -> "מנקודת ההתחלה השמורה"
    else -> heJoin("מ", label, "־")
}

private fun herePlace(at: Pair<Double, Double>) = Place(hereKept(), "", at.first, at.second)

private fun isHere(p: Place?) = p != null && p.name in HERE

// How long after its first bus left a kept route (the latest one, a saved trip) is planned again when opened, rather
// than shown as it was.
private const val LEFT_S = 120L

internal fun departed(trip: Transit.Itinerary, now: Long = System.currentTimeMillis() / 1000): Boolean =
    trip.rides.firstOrNull()?.let { it.dep + LEFT_S < now } == true

// A trip with nothing on a timetable, a walk, sets out when it's started. The latest route opens as it was, so one
// planned hours before kept its times, and its arrival long past ended the trip as soon as it began.
internal fun startedNow(trip: Transit.Itinerary, now: Long): Transit.Itinerary {
    val late = now - trip.dep
    if (trip.rides.isNotEmpty() || late <= LEFT_S) return trip
    return Transit.Itinerary(
        trip.guid, trip.group, trip.legs.map { it.copy(dep = it.dep + late, arr = it.arr + late) }, trip.dep + late, trip.arr + late,
        trip.fare, trip.currency, trip.co2g, trip.accessible, trip.tags, trip.section, trip.sectionId, trip.singleFares, trip.provider,
    )
}

// A trip's end as it's kept: where the rider was as they planned it is a point like any other once they're on their way.
private fun endName(p: Place?): String = if (p == null) T("Destination", "יעד") else if (isHere(p)) pointName(p.lat, p.lon) else p.name

private fun endpointName(p: Place?) = p?.let { placeLabel(it.name) }

// Whether the rider is where the trip starts as they begin it: by a fresh position when there is one, else by the trip
// being planned from where they are.
private fun startsHere(trip: Transit.Itinerary, model: KavModel, plannedHere: Boolean): Boolean {
    val start = trip.start
    val here = model.here?.takeIf { model.hereFresh }
    return if (start != null && here != null) metres(here.first, here.second, start.first, start.second) < 150 else plannedHere
}

// A shared trip's end by the name it came with. The sender's own location isn't the rider's: it shows as a pinned
// location. A point shared without a name goes by what's near it (nameOf).
internal fun sharedPlace(name: String?, lat: Double, lon: Double) = Place(
    if (name in HERE) T("Pinned location", "מיקום מסומן") else nameOf(name, lat, lon),
    "", lat, lon,
)

// A search as the action "plan" is told: its ends, when it leaves or arrives (0 for now) and which way.
private fun planArgs(from: Place?, to: Place?, fromLL: Pair<Double, Double>?, toLL: Pair<Double, Double>?, at: Long, type: Int): org.json.JSONObject {
    fun end(p: Place?, ll: Pair<Double, Double>?) = org.json.JSONObject().put("name", p?.name ?: hereName()).put("lat", ll?.first).put("lon", ll?.second)
    return org.json.JSONObject().put("from", end(from, fromLL)).put("to", end(to, toLL)).put("at", at / 1000)
        .put("way", timeWay(type))
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun DirectionsOnline(model: KavModel) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val here = model.here?.takeIf { model.hereFresh }
    var fromPlace by remember { mutableStateOf<Place?>(null) }
    var toPlace by remember { mutableStateOf<Place?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }
    // Places the rider wants to pass on the way, planned in one request.
    var stopovers by remember { mutableStateOf<List<Transit.Place>>(emptyList()) }
    val results = remember { ResultsShown() }
    var showResults by results
    var hereOrigin by remember { mutableStateOf<Pair<Double, Double>?>(null) }

    var plan by remember { mutableStateOf(Transit.Plan()) }
    var raw by remember { mutableStateOf<List<Transit.Itinerary>>(emptyList()) }
    // A new search's old cards go with a short fade (their items) and slide down a little (this, 0 to 1).
    val leaving = remember { androidx.compose.animation.core.Animatable(0f) }
    var planning by remember { mutableStateOf(false) }
    // What went wrong, and the line on the rules below, are made into words where they're shown, so they follow the
    // language Kav shows then rather than the one at the search.
    var error by remember { mutableStateOf<(() -> String)?>(null) }
    // What the phone alone can offer for a trip whose planner didn't answer (OfflineOffer.kt), under that error.
    var offer by remember { mutableStateOf<OfflineOffer?>(null) }
    // The rider's route rules (extensions, ext/Pipeline.kt): a line on what they did to the routes, a required one that
    // failed, Kav's routes kept unchecked for the one fallback the rider may ask for, and whether they're still judging.
    var ruleNote by remember { mutableStateOf<(() -> String?)?>(null) }
    // The routes the rider's rules left out of this search (Pipeline.Checked.hiddenRoutes), and whether the rider asked
    // to see them this once (Pipeline.showOnce). What the notice says and how it looks is drawn from
    // Pipeline.hiddenNotice(hiddenRoutes); setting showHidden is its one tap. Both go with the next search.
    var hiddenRoutes by remember { mutableStateOf<List<uk.noammm.kav.ext.Pipeline.Hidden>>(emptyList()) }
    var showHidden by remember { mutableStateOf(false) }
    var ruleFailure by remember { mutableStateOf<uk.noammm.kav.ext.Pipeline.Failure?>(null) }
    var unchecked by remember { mutableStateOf<List<Transit.Itinerary>>(emptyList()) }
    var checking by remember { mutableStateOf(false) }
    // Bumped by Try again after a plan failed, to plan the same trip again.
    var planAgain by remember { mutableIntStateOf(0) }
    // A pull on the results asking for the same trip again (the routes stay until it answers), and, when it couldn't,
    // what is said above them.
    var refreshing by remember { mutableStateOf(false) }
    // Asked by an extension (Kav's own "results.refresh"): the routes asked for again, as a pull does.
    var refreshAsked by remember { mutableStateOf(false) }
    val refreshLimit = remember { RefreshLimit() }
    // Whether it was a pull that asked: only then does the list hold the room the pull opened. Asked by an extension it
    // stays where it is, so a second tap on its round button can't land on the swap button.
    var pulledDown by remember { mutableStateOf(false) }
    var refreshFailed by remember { mutableStateOf<(() -> String)?>(null) }
    // What the route cards' coming in follows (popIn): the routes, except those a pull brought in place of others, where
    // only a new card comes in and the rest stay as they are.
    var popKey by remember { mutableStateOf<Any?>(null) }
    var resolved by remember { mutableStateOf(Transit.Resolved()) }

    // The trip under way, to open as it was left.
    fun underWay() = model.activeJourney?.let { j ->
        OpenTrip(j.trip, j.resolved, j.fromLabel, j.toLabel, resume = true, stopovers = j.stopovers, page = model.openTripPage)
    }.also { model.openTripPage = false }
    var open by remember { mutableStateOf(if (model.tripWasOpen) underWay() else null) }
    SideEffect { model.tripWasOpen = false }
    // Routes extensions pinned on top of their own tabs (results.route.pin), by tab.
    var pinned by remember { mutableStateOf<Map<String, PinnedRoute>>(emptyMap()) }
    // A trip page opened by a tap: an extension holding "trip.open" goes first (ext/Actions.kt).
    var asking by remember { mutableStateOf<OpenTrip?>(null) }
    fun openTrip(o: OpenTrip) {
        asking = o
        if (!uk.noammm.kav.ext.Actions.take(ctx, "trip.open") { org.json.JSONObject().put("trip", uk.noammm.kav.ext.Slots.trip(o.trip, o.resolved)) }) open = o
    }
    LaunchedEffect(model.openJourney) {
        if (!model.openJourney) return@LaunchedEffect
        model.openJourney = false
        underWay()?.let(::openTrip)
    }
    // Kav's own search for Kav.kavAction("plan"): this search planned again, no extension asked.
    var planOwn by remember { mutableStateOf(false) }
    // Kav's own, for Kav.kavAction: the trip last tapped opens; the search on screen is planned.
    DisposableEffect(Unit) {
        uk.noammm.kav.ext.Actions.own("trip.open") { _, _ -> asking?.let { open = it } }
        uk.noammm.kav.ext.Actions.own("plan") { _, _ -> planOwn = true; planAgain++; showResults = true }
        // A route an extension pins on top of its own tab (a route someone shared, say), given as a plan with that one route
        // and a title: read as its planner's answers are, in its namespace, and drawn as Kav's own route card, which opens
        // it. No plan takes its pin away.
        uk.noammm.kav.ext.Actions.own("results.route.pin") { _, a ->
            val ns = uk.noammm.kav.ext.Namespace.of(a.optString("caller")) ?: return@own
            val key = "ext:" + ns.key
            val plan = a.optJSONObject("plan")
            val parsed = plan?.let { p ->
                runCatching { uk.noammm.kav.ext.PlanChecks.check(KavPlan.parse(p.toString(), emptyList(), ns)).planned }.getOrNull()
            }
            val trip = parsed?.plan?.itineraries?.firstOrNull()
            pinned = if (parsed == null || trip == null) pinned - key
                else pinned + (key to PinnedRoute(a.optString("title").trim().take(80), trip, parsed.resolved))
        }
        onDispose { }
    }
    var sort by remember { mutableStateOf(Sort.RECOMMENDED) }
    var departAt by remember { mutableLongStateOf(0L) }
    var timeType by remember { mutableIntStateOf(Transit.TIME_DEPARTURE) }
    var whenOpen by remember { mutableStateOf(false) }
    var orderOpen by remember { mutableStateOf(false) }
    var linkTrip by remember { mutableStateOf<List<TripLink.Ride>?>(null) }
    // The recent trip opened, whose planner plans it again when it was an extension.
    var recent by remember { mutableStateOf<RecentTrip?>(null) }
    // The latest route or a saved trip, when it's opened after its first bus left: planned again for now on the planner chosen,
    // it opens on the soonest departure of the same lines, else on the list of routes.
    var againTrip by remember { mutableStateOf<Transit.Itinerary?>(null) }
    var openingLink by remember { mutableStateOf(false) }
    var linkError by remember { mutableStateOf<(() -> String)?>(null) }
    // The link's trip is gone: trying again brings nothing.
    var linkGone by remember { mutableStateOf(false) }
    var lastLink by remember { mutableStateOf<TripLink.Plan?>(null) }
    val filters = model.filters
    // Whose routes show, by its tab's key (KavPlan.plannerTabs): the tab picked, else the one results open on.
    val tabs = KavPlan.plannerTabs()
    val planner = results.tab?.takeIf { it in tabs } ?: KavPlan.opensOn(tabs) ?: KavPlan.source.key
    fun openSearch() {
        hereOrigin = null; stopovers = emptyList(); linkError = null; fromPlace = null
        departAt = 0L; timeType = Transit.TIME_DEPARTURE; picking = "to"
    }
    fun pickPlace(which: String, index: Int = -1) {
        when (which) {
            "from", "to" -> picking = which
            "stop" -> if (index < 0) picking = "stop" else if (index in stopovers.indices) picking = "stop:$index"
        }
    }
    fun swapEnds() {
        val a = fromPlace
        fromPlace = toPlace
        toPlace = a ?: hereOrigin?.let(::herePlace)
    }
    fun removeStop(index: Int) { stopovers = stopovers.filterIndexed { i, _ -> i != index } }
    fun stayAtStop(index: Int, minutes: Int) {
        if (minutes in 0..60) stopovers = stopovers.mapIndexed { i, s -> if (i == index) s.staying(minutes) else s }
    }
    fun chooseTime(ms: Long, type: Int) {
        departAt = ms; timeType = type; whenOpen = false; showResults = true
    }
    fun chooseOrder(order: Sort) { sort = order; orderOpen = false }
    fun resultAction(name: String, args: () -> JSONObject = { JSONObject() }, own: () -> Unit) {
        if (!Actions.take(ctx, name, args)) own()
    }
    fun pickResultPlace(which: String, index: Int = -1) {
        resultAction("results.place.pick", {
            JSONObject().put("end", which).put("index", index.takeIf { it >= 0 })
        }) { pickPlace(which, index) }
    }
    fun selectTime(ms: Long, type: Int) {
        resultAction("results.time.select", {
            JSONObject().put("at", ms / 1000).put("way", timeWay(type))
        }) { chooseTime(ms, type) }
    }
    DisposableEffect(model) {
        Actions.own("search.open") { _, _ ->
            if (model.tab == Tab.Directions && !model.settingsOpen && !showResults && open == null) openSearch()
        }
        fun onResults(name: String, own: (JSONObject) -> Unit) {
            Actions.own(name) { _, a ->
                if (model.tab == Tab.Directions && !model.settingsOpen && showResults && open == null) own(a)
            }
        }
        onResults("results.place.pick") { pickPlace(it.optString("end"), it.optInt("index", -1)) }
        onResults("results.endpoints.swap") { swapEnds() }
        onResults("results.refresh") { refreshAsked = true }
        onResults("results.stop.remove") { removeStop(it.optInt("index", -1)) }
        onResults("results.stop.stay") { stayAtStop(it.optInt("index", -1), it.optInt("minutes", -1)) }
        onResults("results.time.select") { a ->
            val seconds = a.optLong("at", -1)
            val type = when (a.optString("way")) {
                "depart" -> Transit.TIME_DEPARTURE
                "arrive" -> Transit.TIME_ARRIVAL
                "last" -> Transit.TIME_LAST
                else -> null
            }
            if (type != null && seconds in 0..4_102_444_800L) chooseTime(seconds * 1000, type)
        }
        onResults("results.order.select") { a ->
            Sort.entries.firstOrNull { it.name.lowercase() == a.optString("order") && (it != Sort.LOWEST_CO2 || Shown.co2) }
                ?.let(::chooseOrder)
        }
        // A tab picked on the results; with "default": true, also the one results open on from now (Settings has it),
        // whether results are showing or not (kavActions has that before this screen opens).
        Actions.own("results.planner.select") { c, a ->
            val key = a.optString("source")
            if (a.optBoolean("default")) chooseOpensOn(c, key)
            if (model.tab == Tab.Directions && !model.settingsOpen && showResults && open == null)
                KavPlan.plannerTabs().firstOrNull { it == key }?.let { results.tab = it }
        }
        onDispose { }
    }
    val everyScope = rememberCoroutineScope()
    val every = remember { EveryPlanner(everyScope) }
    // The routes' live times are still to be asked for: a search shows its routes without them, and a tab's are from when it was left.
    var kept by remember { mutableStateOf(false) }
    // Each tab's routes as they were shown for the search on screen, so picking a tab again shows them as they were.
    val shownTabs = remember { TabsShown() }

    LaunchedEffect(model.returnHome) {
        if (model.returnHome) {
            // With nothing open over Home, Home itself goes to its top.
            if (open == null && picking == null && !showResults) model.goToTop(uk.noammm.kav.Tab.Directions)
            open = null; picking = null; showResults = false; linkTrip = null
            model.pendingLink = null; linkError = null
            model.returnHome = false
        }
    }

    // Planning opened from a stop's board (From here, To here) goes back to that board, not Home.
    var backToBoard by remember { mutableStateOf(false) }
    fun leaveResults() {
        showResults = false
        if (backToBoard) { backToBoard = false; model.tab = uk.noammm.kav.Tab.Stations }
    }
    // Only for that search: with its trip started and ended, Back from the next one, on Home, went to the stop's board.
    LaunchedEffect(showResults) { if (!showResults) backToBoard = false }
    fun planRecent(t: RecentTrip) {
        recent = t
        results.tab = null
        hereOrigin = null; stopovers = t.stopovers; linkError = null; fromPlace = recentStart(t); toPlace = t.to
        departAt = 0L; timeType = Transit.TIME_DEPARTURE
        linkTrip = null; lastLink = null
        planAgain++
        showResults = true
    }
    // A route kept as it was, the latest one or a saved trip, opens as it was while its first bus is still ahead. leaving: the
    // time it's planned for after that, 0 for now.
    fun openKept(journey: ActiveJourney, leaving: Long = 0L) {
        val start = journey.trip.start
        val end = journey.trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull()
        if (!departed(journey.trip) || start == null || end == null) {
            openTrip(OpenTrip(journey.trip, journey.resolved, journey.fromLabel, journey.toLabel, backHome = true, stopovers = journey.stopovers))
        } else {
            // Its first bus has left: the route as it can be ridden now, through the same stops on the way. A route
            // from where the rider was is planned from where they are.
            hereOrigin = null; stopovers = journey.stopovers; linkTrip = null
            val from = if (journey.fromLabel in HERE) null else Place(journey.fromLabel, "", start.first, start.second)
            val to = Place(journey.toLabel, "", end.first, end.second)
            fromPlace = from; toPlace = to
            // Planned again by the planner that planned it, when that was an extension (as a recent trip is).
            recent = RecentTrip(from, to, 0L, journey.stopovers, journey.trip.provider)
            departAt = leaving; timeType = Transit.TIME_DEPARTURE
            againTrip = journey.trip
            results.tab = null
            showResults = true
        }
    }
    LaunchedEffect(uk.noammm.kav.PendingSavedTrip.id) {
        val id = uk.noammm.kav.PendingSavedTrip.id ?: return@LaunchedEffect
        val entry = withContext(Dispatchers.IO) { uk.noammm.kav.data.SavedTrips.read(uk.noammm.kav.data.SavedTrips.dir(ctx), id) }
        if (uk.noammm.kav.PendingSavedTrip.id == id) {
            uk.noammm.kav.PendingSavedTrip.id = null
            if (entry != null) openKept(entry.journey,
                uk.noammm.kav.SavedTripReminders.planFor(uk.noammm.kav.PendingSavedTrip.departure, System.currentTimeMillis() / 1000))
        }
    }
    LaunchedEffect(model.pendingRecent) { model.pendingRecent?.let { model.pendingRecent = null; planRecent(it) } }
    LaunchedEffect(model.pendingFrom, model.pendingTo) {
        if (model.pendingFrom != null || model.pendingTo != null) {
            hereOrigin = null; stopovers = emptyList(); results.tab = null; showResults = true
            backToBoard = model.stationStop >= 0
            // Leaving now, as any new search: one after a search for tomorrow morning planned for tomorrow morning too.
            departAt = 0L; timeType = Transit.TIME_DEPARTURE
        }
        model.pendingFrom?.let { fromPlace = it; model.pendingFrom = null }
        model.pendingTo?.let { toPlace = it; model.pendingTo = null }
    }

    // The link this run was started for, not the one pending when it gets to run: opened with Kav closed, this screen is
    // first made before the link is handed over, and a run started then would take the link up, be cancelled as the
    // link's own run starts, and on its way out clear the link from under that run, leaving an empty planner.
    val pendingLink = model.pendingLink
    LaunchedEffect(pendingLink) {
        val incoming = pendingLink ?: return@LaunchedEffect
        // A place shared while one is being picked (a favourite's, say) goes into that search instead of starting a trip.
        if (picking != null && incoming.rides.isEmpty() && incoming.fromLat == null) {
            val point = if (incoming.toLat != null && incoming.toLon != null)
                "%.6f, %.6f".format(java.util.Locale.US, incoming.toLat, incoming.toLon) else null
            (point ?: incoming.toName?.takeIf { it.isNotBlank() })?.let {
                model.placeQuery = it
                model.pendingLink = null
                return@LaunchedEffect
            }
        }
        lastLink = incoming; openingLink = true; linkError = null
        hereOrigin = null; stopovers = emptyList()
        open = null; picking = null; linkTrip = null
        fromPlace = null; toPlace = null; results.tab = null; showResults = true
        try {
            // A trip shared from another app by its id: that app's servers have its ends.
            val link = incoming.shared?.let { withContext(Dispatchers.IO) { TripLink.resolve(it) } } ?: incoming
            if (noName(link.toName) || link.fromLat != null && noName(link.fromName)) netToName(ctx)
            val exact = link.exact
            if (exact != null) {
                val trip = exact.plan.itineraries.first()
                val start = if (link.fromLat != null && link.fromLon != null)
                    sharedPlace(link.fromName, link.fromLat, link.fromLon)
                else trip.legs.firstOrNull { it.shape.isNotEmpty() }?.shape?.firstOrNull()
                    ?.let { sharedPlace(null, it.first, it.second) }
                val end = if (link.toLat != null && link.toLon != null)
                    sharedPlace(link.toName, link.toLat, link.toLon)
                else trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull()
                    ?.let { sharedPlace(null, it.first, it.second) }
                fromPlace = start; toPlace = end; showResults = false
                open = OpenTrip(trip, exact.resolved, start?.name ?: T("Start", "התחלה"),
                    end?.name ?: T("Destination", "יעד"), backHome = true)
            } else {
                // A geo: link may name a place without a point: the place search finds it.
                val found = if (link.toLat == null && link.toName != null) withContext(Dispatchers.IO) {
                    uk.noammm.kav.data.Addresses.named(link.toName, model.here)
                } else null
                val toLat = found?.lat ?: link.toLat ?: throw NoSuchElementException()
                val toLon = found?.lon ?: link.toLon ?: throw NoSuchElementException()
                fromPlace = if (link.fromLat != null && link.fromLon != null) sharedPlace(link.fromName, link.fromLat, link.fromLon) else null
                toPlace = found ?: sharedPlace(link.toName, toLat, toLon)
                // A link that names its rides plans from a little before its time, so the planner still reaches that very
                // departure and the trip opens as it was shared.
                departAt = if (link.rides.isNotEmpty() && link.departMs > 0) link.departMs - 5 * 60_000 else link.departMs
                timeType = Transit.TIME_DEPARTURE
                linkTrip = link.rides.takeIf { it.isNotEmpty() && link.autoRun }
                showResults = link.autoRun
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            linkGone = e is TripLink.Expired
            linkError = { linkFailedWords(incoming, e) }
        } finally {
            openingLink = false
            if (model.pendingLink === incoming) model.pendingLink = null
        }
    }

    // A route pins the fresh position accepted for this search, never the map's cached preview.
    val fromLL = fromPlace?.let { it.lat to it.lon } ?: hereOrigin
    val toLL = toPlace?.let { it.lat to it.lon }
    val fromIsHere = fromPlace == null || isHere(fromPlace)
    // The search as an extension's round button is told it (ResultsButtons): its start where the rider is once Kav knows.
    fun buttonSearch(): JSONObject {
        fun place(p: Place) = JSONObject().put("name", p.name).put("lat", p.lat).put("lon", p.lon)
        return JSONObject()
            .put("from", fromPlace?.let(::place) ?: hereOrigin?.let { place(herePlace(it)) } ?: JSONObject.NULL)
            .put("to", toPlace?.let(::place) ?: JSONObject.NULL)
            .put("stops", JSONArray(stopovers.map(::place)))
            .put("at", departAt / 1000).put("way", timeWay(timeType))
    }
    // Asked again when the search changes, the extension says its look changed, or one is switched on or off.
    val buttonSet = ResultsButtons.set
    val resultsButton = if (SafeMode.active) null else
        remember(fromPlace, toPlace, stopovers, hereOrigin, departAt, timeType, buttonSet, ExtNative.ready, ExtUi.tick) { ResultsButtons.look(buttonSearch()) }

    var findingHere by remember { mutableStateOf(false) }
    var findHereFailed by remember { mutableStateOf(false) }
    var hereRetry by remember { mutableIntStateOf(0) }
    DisposableEffect(showResults, fromPlace, hereOrigin, picking, hereRetry, openingLink, linkError) {
        if (showResults && fromPlace == null && hereOrigin == null && picking == null && !openingLink && linkError == null) {
            findingHere = true; findHereFailed = false
            val stop = requestLocationOnce(ctx, requireFresh = true, onFail = {
                findingHere = false; findHereFailed = true
                linkTrip = null
            }) {
                hereOrigin = it
                model.locate(it.first, it.second)
                findingHere = false
            }
            onDispose { stop(); findingHere = false }
        } else {
            onDispose { }
        }
    }

    // The inputs the results on screen were planned for: anything else is still being planned, never "no routes". The
    // planner settings too, so routes planned for other settings are planned again, never shown for these.
    val settings = KavPlan.settings
    val planKey = listOf(fromLL, toLL, departAt, timeType, filters, stopovers, planner, settings)
    var plannedFor by remember { mutableStateOf<List<Any?>?>(null) }
    LaunchedEffect(showResults, fromLL, toLL, departAt, timeType, filters, stopovers, openingLink, planAgain, planner, settings) {
        // A pull asks again for the trip on screen; anything else changed since makes it a search.
        val refresh = refreshing && showResults && !openingLink && plannedFor == planKey && raw.isNotEmpty()
        refreshing = refresh
        if (!showResults) againTrip = null
        if (!showResults || openingLink) { planning = false; return@LaunchedEffect }
        if (departAt != 0L && departAt < System.currentTimeMillis() && timeType != Transit.TIME_LAST) {
            departAt = 0L; timeType = Transit.TIME_DEPARTURE
            return@LaunchedEffect
        }
        val search = listOf(fromLL, toLL, departAt, timeType, filters, stopovers, planAgain, settings)
        // A recent trip an extension planned is planned again by that extension only: if it's gone, it says so.
        val pinned = recent?.takeIf { it.to === toPlace && recentStart(it) === fromPlace && it.planner.isNotEmpty() }
            ?.let { uk.noammm.kav.ext.Extensions.address(it.planner) }
        // A tab picked again shows the routes it showed, while its planner's routes are kept (EveryPlanner): picking a tab
        // asks nothing again. A pull, another search, or a search leaving now that's older than it keeps does.
        if (!refresh && linkTrip == null && againTrip == null && pinned == null && tabs.size > 1 &&
            every.keeps(search, if (departAt == 0L) LEAVE_NOW_KEPT_MS else Long.MAX_VALUE)) {
            shownTabs.get(search, planner)?.let { s ->
                plan = s.plan; raw = s.raw; resolved = s.resolved
                ruleNote = s.note; hiddenRoutes = s.hidden; ruleFailure = s.failure; unchecked = s.unchecked
                error = null; refreshFailed = null; popKey = null; checking = false; showHidden = false
                kept = true; planning = false; plannedFor = planKey
                return@LaunchedEffect
            }
        }
        if (!refresh) {
            raw = emptyList(); resolved = Transit.Resolved(); error = null; offer = null; refreshFailed = null; popKey = null
            ruleNote = null; ruleFailure = null; unchecked = emptyList(); checking = false; hiddenRoutes = emptyList(); showHidden = false
            launch { leaving.snapTo(0f); leaving.animateTo(1f, androidx.compose.animation.core.tween(150)) }
        }
        if (fromLL == null || toLL == null) { planning = false; return@LaunchedEffect }
        if (metres(fromLL.first, fromLL.second, toLL.first, toLL.second) < TOO_CLOSE_M) {
            error = TOO_CLOSE; planning = false; linkTrip = null; againTrip = null; return@LaunchedEffect
        }
        // An extension holding "plan" goes first: one that takes the search closes the results, and Kav plans nothing.
        val own = planOwn.also { planOwn = false }
        if (!own && !refresh && uk.noammm.kav.ext.Actions.take(ctx, "plan") { planArgs(fromPlace, toPlace, fromLL, toLL, departAt, timeType) }) {
            planning = false; showResults = false; return@LaunchedEffect
        }
        if (!refresh) planning = true
        if (departAt != 0L) delay(250)
        try {
            // The server chosen to plan, Kav's or the rider's own, plans the trip; when it can't, the rider is told and
            // can try again. A shared trip Kav planned only a Kav planner can find again, whichever plans now. With a
            // tab for each planner, the tab's planner plans, and the others are asked at the same time, or only once their
            // tab is picked (KavPlan.askOnOpen).
            val link = linkTrip
            val types = routeTypesFor(filters)
            val taxi = ResultFilter.TAXI in filters
            val byTab = link == null && tabs.size > 1 && pinned == null
            val kav = if (byTab) {
                val others = if (KavPlan.askOnOpen) emptyList() else tabs
                every.routes(search, planner, others,
                    if (departAt == 0L) LEAVE_NOW_KEPT_MS else Long.MAX_VALUE) { by ->
                    val at = KavPlan.plannerOf(by) ?: throw java.io.IOException("no planner answering")
                    KavPlan.plan(fromLL, toLL, departAt, timeType, types, taxi, stopovers, at, settings, withLive = false)
                }.await().getOrThrow()
            } else {
                val at = pinned ?: (if (link != null) KavPlan.linkPlanner() else KavPlan.planner())
                    ?: throw java.io.IOException("no planner answering")
                withContext(Dispatchers.IO) { KavPlan.plan(fromLL, toLL, departAt, timeType, types, taxi, stopovers, at, settings, withLive = false) }
            }
            val res = kav.plan
            var planned = res.laidOut()
            linkTrip?.let { named ->
                if (planned.none { exactTrip(it, named) }) {
                    res.itineraries.firstOrNull { exactTrip(it, named) }
                        ?.let { planned = listOf(it) + planned }
                }
            }
            // The routes a pull finds keep the live times on screen until their own come: they went and came back.
            var known = if (refresh) kav.resolved.liveOf(resolved) else kav.resolved
            var note: (() -> String?)? = null
            var hidden = emptyList<uk.noammm.kav.ext.Pipeline.Hidden>()
            var failure: uk.noammm.kav.ext.Pipeline.Failure? = null
            var notChecked = emptyList<Transit.Itinerary>()
            // A search shows its routes as they come; a pull keeps the ones on screen, and tappable, until the new ones
            // are all in, and they come together.
            fun show() {
                // Once an extension answered it shows them again, and their live times may have come before that.
                plan = res; raw = planned; resolved = if (refresh) known else known.liveOf(resolved); kept = true
                ruleNote = note; hiddenRoutes = hidden; ruleFailure = failure; unchecked = notChecked
            }
            if (!refresh) show()
            val q = uk.noammm.kav.ext.Pipeline.Query(
                way = when (timeType) { Transit.TIME_ARRIVAL -> 'a'; Transit.TIME_LAST -> 'l'; else -> 'd' },
                atS = (if (departAt > 0) departAt else System.currentTimeMillis()) / 1000, nowS = System.currentTimeMillis() / 1000,
                settings = settings.letters, locale = T.lang.code, stays = stopovers.map { it.stayMin * 60L },
            )
            // The rider's route rules judge the routes once Kav's are on screen, so a slow extension never holds them
            // up; their changes come within the pipeline's deadline.
            if (uk.noammm.kav.ext.Hooks.hasRules() && planned.isNotEmpty()) {
                if (!refresh) { planning = false; plannedFor = planKey; checking = true }
                val kavRoutes = planned
                val checked = withContext(Dispatchers.IO) { uk.noammm.kav.ext.Hooks.check(kavRoutes, known, q) }
                checking = false
                if (checked.failure != null) { notChecked = kavRoutes; planned = emptyList(); failure = checked.failure }
                else { planned = checked.routes; note = { rulesSaid(checked) }; hidden = checked.hiddenRoutes }
                if (!refresh) show()
            }
            // Extensions that add routes (ext/KavPlans.kt) are asked once Kav's own planner's routes are on screen; theirs go
            // first, judged by the rider's route rules too. When Kav's planner found none, they're asked all the same (a car
            // ride part of the way can reach a bus that still runs), and Kav's searching shows until they answer.
            if (link == null && pinned == null && planner == KavPlan.source.key &&
                failure == null && uk.noammm.kav.ext.KavPlans.wanted(stopovers.isNotEmpty())) {
                if (!refresh && planned.isNotEmpty()) { planning = false; plannedFor = planKey }
                val kavRoutes = planned
                // "at" is 0 for a search for now, as in Kav.plan, so an extension can tell it from one for a time picked.
                val asked = uk.noammm.kav.ext.KavPlans.Query(fromLL, toLL, departAt / 1000, q.way, settings, types, stopovers)
                val added = withContext(Dispatchers.IO) {
                    runCatching { uk.noammm.kav.ext.KavPlans.ask("search", asked, q.nowS, kavRoutes.filterNot(res::isTaxiCard), known) }.getOrNull()
                        ?.let { a ->
                            val routes = if (!uk.noammm.kav.ext.Hooks.hasRules()) a.routes
                                else uk.noammm.kav.ext.Hooks.check(a.routes, a.resolved, q).takeIf { it.failure == null }?.routes.orEmpty()
                            uk.noammm.kav.ext.KavPlans.Added(routes, a.resolved)
                        }
                }
                if (added != null && added.routes.isNotEmpty()) {
                    known = added.resolved
                    planned = uk.noammm.kav.ext.Pipeline.retag(added.routes + kavRoutes)
                    if (!refresh) show()
                }
            }
            if (refresh) {
                // The cards already on screen stay as they are; only a route that wasn't there comes in.
                popKey = popKey ?: raw
                refreshFailed = null
                show()
            }
            if (byTab) shownTabs.put(search, planner, TabRoutes(plan, raw, resolved, ruleNote, hiddenRoutes, ruleFailure, unchecked))
            model.activeJourney?.takeIf { active -> raw.any { it === active.trip } }?.let {
                model.activeJourney = it.copy(resolved = Transit.Resolved(
                    it.resolved.lines + resolved.lines, it.resolved.stops + resolved.stops,
                    it.resolved.routeTypes + resolved.routeTypes,
                    resolved.live + it.resolved.live,
                    it.resolved.pollSecs, it.resolved.patterns + resolved.patterns,
                    it.resolved.delays + resolved.delays, left = it.resolved.left,
                ))
            }
            // Every search that found routes becomes a recent trip with them,
            // which leave out the taxi card.
            val dest = toPlace
            val found = raw.filterNot(res::isTaxiCard)
            if (dest != null && !isHere(dest) && found.isNotEmpty()) {
                val start = fromPlace?.takeUnless(::isHere)
                    ?: Place(T.own("Saved start", "נקודת ההתחלה השמורה"), "", fromLL.first, fromLL.second)
                val trip = RecentTrip(start, dest, System.currentTimeMillis(), stopovers, found.first().provider)
                withContext(Dispatchers.IO) {
                    // Where it started, as the planner had it: the rider's own position for a trip from here. At the hour the
                    // trip is for: one planned at night for the morning says nothing of nights. Someone else's trip,
                    // opened from its link, isn't the rider's habit.
                    if (link == null) runCatching { uk.noammm.kav.data.SearchLog.add(ctx, uk.noammm.kav.data.RoutePredictor.Searched(
                        if (departAt > 0) found.first().dep * 1000L else trip.at, fromLL.first, fromLL.second, dest)) }
                    runCatching { Prefs.rememberTrip(ctx, trip) }
                }
            }
            // Open only after this search and its stop/line details have arrived. A separate effect
            // can otherwise see the previous search before this one has started.
            val named = linkTrip
            val again = againTrip
            val match = named?.let { raw.firstOrNull { exactTrip(it, named) } ?: raw.firstOrNull { sameLines(it, named) } }
                ?: again?.let { raw.filter { sharesLines(it, again) }.minByOrNull { it.dep } }
            val fromName = fromPlace?.name ?: hereKept()
            val toName = endName(toPlace)
            if (match != null) {
                open = OpenTrip(match, resolved, fromName, toName, stopovers = stopovers)
            }
            planning = false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: uk.noammm.kav.ext.ProviderProblem) {
            android.util.Log.i("KavPlan", "extension planner: ${e.message}")
            if (refresh) { refreshFailed = couldntRefresh(ctx); refreshing = false; return@LaunchedEffect }
            error = { if (e.off) T(
                "Extensions are off in safe mode, so your planner extension wasn't asked.",
                "התוספים כבויים במצב בטוח, ולכן תוסף התכנון שלכם לא נשאל.",
            ) else if (e.missing) T(
                "The extension that planned this trip isn't installed, so it wasn't planned again.",
                "התוסף שתכנן את הנסיעה הזו לא מותקן, ולכן היא לא תוכננה שוב.",
            ) else plannerProblemWords(ctx, e) }
            planning = false
        } catch (e: Exception) {
            android.util.Log.e("KavPlan", "online plan failed", e)
            if (refresh) { refreshFailed = couldntRefresh(ctx); refreshing = false; return@LaunchedEffect }
            // What failed is settled now; only its words wait for where they're shown.
            val offline = !uk.noammm.kav.hasNetwork(ctx)
            val asked = planner
            val ownServer = Source.of(asked)?.let(KavLive::serverOf) != KavLive.KAV_SERVER
            // Found while the search still shows, so the error and what comes under it show as one.
            if (e !is KavPlan.NoTimetable && timeType == Transit.TIME_DEPARTURE)
                offer = offlineOffer(ctx, model.savedTrips.map { it.journey }, fromLL, toLL, departAt, through = stopovers.isNotEmpty())
            error = { when {
                offline -> T(
                    "No connection. The selected planner needs one.",
                    "אין חיבור. המתכנן שנבחר זקוק לחיבור.",
                )
                e is KavPlan.NoTimetable -> T(
                    "Kav's planner has no timetable for that day yet. Try a nearer date.",
                    "לתכנון של Kav עוד אין לוח זמנים ליום הזה. נסו תאריך קרוב יותר.",
                )
                uk.noammm.kav.ext.Extensions.isAddress(asked) ->
                    KavPlan.tabName(asked).let { T("$it didn't answer.", "$it לא ענה.") }
                else -> serverFailedWords(ownServer, e)
            } }
            planning = false
        }
        plannedFor = planKey
        linkTrip = null
        againTrip = null
        refreshing = false
    }

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(showResults, raw, resolved.pollSecs, open?.trip, model.activeJourney?.trip, lifecycle, KavLive.source) {
        val active = model.activeJourney?.trip
        if (!showResults || raw.isEmpty() || (active != null && open?.trip === active)) return@LaunchedEffect
        val otherTrips = raw.filterNot { it === active }
        if (otherTrips.isEmpty()) return@LaunchedEffect
        // A search's routes, and a tab's kept ones, get their live times at once, then every poll.
        var wait = !kept
        var back = false
        // Only while Home is in front: behind another tab, or with Kav away, they wait, and come at once on coming back.
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            if (back) wait = false
            back = true
            while (true) {
                if (wait) kotlinx.coroutines.delay(resolved.pollSecs.coerceIn(15, 120) * 1000L)
                wait = true
                // From the server live locations come from; any other routes stay as they were kept.
                if (!otherTrips.all { KavPlan.refreshes(it) }) break
                val refreshed = withContext(Dispatchers.IO) { KavPlan.live(otherTrips, resolved) }
                // The poll they bring begins this anew: not to ask again at once.
                kept = false
                resolved = Transit.Resolved(
                    refreshed.lines + resolved.lines, refreshed.stops + resolved.stops,
                    refreshed.routeTypes + resolved.routeTypes, refreshed.live,
                    refreshed.pollSecs, refreshed.patterns + resolved.patterns,
                    resolved.delays + refreshed.delays, left = refreshed.left,
                )
            }
        }
    }

    // A trip opened on its own (the latest route, a link, one resumed) has its live times kept fresh as search results'
    // are, from the moment it opens: without, it showed what was known when it was saved.
    var openLive by remember { mutableStateOf<Pair<Transit.Itinerary, Transit.Resolved>?>(null) }
    LaunchedEffect(open?.trip, model.activeJourney?.trip, lifecycle, KavLive.source) {
        val chosen = open ?: return@LaunchedEffect
        if (model.activeJourney?.let { it.trip === chosen.trip || chosen.trip in it.before } == true || raw.any { it === chosen.trip } || !KavPlan.refreshes(chosen.trip)) return@LaunchedEffect
        var known = openLive?.takeIf { it.first === chosen.trip }?.second ?: chosen.resolved
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                known = withContext(Dispatchers.IO) { KavPlan.live(listOf(chosen.trip), known) }
                openLive = chosen.trip to known
                kotlinx.coroutines.delay(known.pollSecs.coerceIn(15, 120) * 1000L)
            }
        }
    }

    // On Shabbat and the holidays, or the afternoon before: which, when nothing to ride was found at all (Shabbat.kt).
    val daysOff = remember(raw, plan, fromLL, departAt, timeType) {
        if (timeType != Transit.TIME_DEPARTURE || fromLL == null) null
        else nothingOnDaysOff(if (departAt > 0) departAt / 1000 else System.currentTimeMillis() / 1000, fromLL, raw)
    }
    val shown = remember(raw, plan, sort, filters, resolved, showHidden, hiddenRoutes, Shown.fareProfile) {
        val kept = filterResults(if (showHidden) uk.noammm.kav.ext.Pipeline.showOnce(raw, hiddenRoutes) else raw, filters, resolved)
        // By the times and lengths the cards show.
        val now = System.currentTimeMillis() / 1000
        val times = kept.associateWith { tripTimes(it, resolved, now, if (timeType == Transit.TIME_DEPARTURE) departAt / 1000 else 0L) }
        fun length(it: Transit.Itinerary) = times.getValue(it).minutes
        when (sort) {
            Sort.RECOMMENDED -> hoursLaterLast(kept, plan::heading) { times.getValue(it).hoursLater }
            Sort.FASTEST -> kept.sortedBy(::length)
            Sort.EARLIEST_DEPARTURE -> kept.sortedBy { times.getValue(it).start }
            Sort.EARLIEST_ARRIVAL -> kept.sortedBy { times.getValue(it).end }
            Sort.LEAST_TRANSFERS -> kept.sortedWith(compareBy({ it.transfers }, ::length))
            Sort.LEAST_WALKING -> kept.sortedWith(
                compareBy({ i -> i.legs.filter { it.kind == Transit.LegKind.WALK }.sumOf { it.minutes } }, ::length),
            )
            Sort.CHEAPEST -> kept.sortedWith(compareBy({ Shown.fareProfile.price(it).let { fare -> if (fare < 0) Int.MAX_VALUE else fare } }, ::length))
            Sort.LOWEST_CO2 -> kept.sortedWith(compareBy({ uk.noammm.kav.data.Emissions.grams(it, resolved).let { g -> if (g < 0) Int.MAX_VALUE else g } }, ::length))
        }
    }
    val first = remember(shown, plan, resolved, departAt, timeType) {
        { now: Long -> soonest(shown.filterNot(plan::isTaxiCard), plan::heading, resolved, now, if (timeType == Transit.TIME_DEPARTURE) departAt / 1000 else 0L) }
    }
    // Its map drawn before it's asked for (MapWarmUp).
    val ahead = open?.trip ?: if (showResults) shown.firstOrNull(::onMap) else null
    DisposableEffect(ahead) { MapAhead.route = ahead; onDispose { MapAhead.route = null } }
    // The first route's time to leave, as its card has it, which extensions' views by Earlier and Later are told once routes
    // show; before that, the time they are for (loadingTime()).
    val firstTime = shown.firstOrNull()?.let {
        val leave = leaveTime(it, resolved, emptyMap(), System.currentTimeMillis() / 1000, if (timeType == Transit.TIME_DEPARTURE) departAt / 1000 else 0L)
        clockFormat().format(java.util.Date((leave?.at ?: it.dep) * 1000))
    }

    fun closeTrip(trip: OpenTrip) { open = null; if (trip.resume || trip.backHome) showResults = false }
    fun closeSearch() { picking = null; model.settingFavourite = null }
    fun closeLink() { linkTrip = null; model.pendingLink = null; openingLink = false; showResults = false }
    // The trip, the search and a link's page have their own Back, over this one, once they're made. Until then, a moment
    // after the tap, Back asked whether to leave Kav.
    androidx.activity.compose.BackHandler(enabled = showResults || open != null || picking != null || linkTrip != null || openingLink) {
        val trip = open
        when {
            picking != null -> closeSearch()
            trip != null -> closeTrip(trip)
            linkTrip != null || openingLink -> closeLink()
            else -> leaveResults()
        }
    }

    TabPage(model, uk.noammm.kav.Tab.Directions, open != null || showResults || picking != null)
    // Search is made in pieces, and Home fades under it and it comes in only then: made in one go, it held the tap's first
    // frame.
    val searches = remember { SeekableTransitionState(picking) }
    val search = rememberTransition(searches, "placePicker")
    val coming = remember { ComingPage() }
    if (picking != null && searches.currentState == null && searches.targetState == null) coming.page = picking
    val under by underSearch(picking != null && coming.page == ComingPage.NONE)
    VeilMaps { under > 0f && under < 1f }
    val follow = rememberBackFollow()
    val homeList = androidx.compose.foundation.lazy.rememberLazyListState()
    FollowedContent(
        targetState = Triple(open, showResults, linkTrip != null || openingLink), follow,
        modifier = Modifier.behindStatusBar().fillMaxSize().graphicsLayer { alpha = under },
        transitionSpec = {
            // Back on Home from a trip as well: Home's first frame is a long one, and it came with nothing on the screen.
            if (targetState.first?.fades == true && initialState.first == null ||
                initialState.first != null && targetState == Triple(null, false, false)) fading()
            else if (targetState.first != null || (targetState.second && !initialState.second)) forward()
            else backward()
        },
        label = "directions",
        // The routes found stay under the trip opened from them.
        stays = Staying({ (trip, results, link) -> trip == null && results && !link }, before = { (trip, results) -> trip == null && !results }),
    ) { (chosen, displayingResults, opening) -> CompositionLocalProvider(LocalSoonest provides first) { PageRoom(chosen != null || displayingResults) page@{
        if (chosen != null) {
            // A trip under way planned again on the way (Replan) shows its new route in the old one's place.
            var trip by remember(chosen) { mutableStateOf(chosen.trip) }
            // One kept from before (the last route, a saved trip, a link's) is soon on its lines' roads of now.
            var onRoads by remember(chosen) { mutableStateOf(chosen.trip) }
            if (chosen.backHome) LaunchedEffect(chosen) { onRoads = withContext(Dispatchers.IO) { uk.noammm.kav.data.roadsNow(chosen.trip, chosen.resolved).trip } }
            val on = model.activeJourney.takeIf { open == chosen }
            // One that ended keeps it: back on the trip as it was opened, the page never knew it had ended (NavigateScreen).
            if (on != null) trip = on.takeIf { it.trip === chosen.trip || chosen.trip in it.before }?.trip ?: onRoads
            else if (trip === chosen.trip) trip = onRoads
            val active = model.activeJourney?.takeIf { it.trip === trip }
            val detailResolved = active?.resolved
                ?: if (!chosen.resume && raw.any { it === chosen.trip }) resolved
                else openLive?.takeIf { it.first === chosen.trip }?.second ?: chosen.resolved
            LaunchedEffect(trip) {
                if (!trip.followsBus) {
                    val latest = ActiveJourney(trip, detailResolved, active?.fromLabel ?: chosen.fromLabel, chosen.toLabel, stopovers = active?.stopovers ?: chosen.stopovers)
                    // Home's card opens on it at once: read from the file, it came after the cards under it and moved them.
                    LatestRoute.route = latest
                    withContext(Dispatchers.IO) { uk.noammm.kav.data.RecentRoutes.saveLatest(ctx, latest) }
                }
            }
            // Another trip has opened: this page, on its way out, neither closes the new one nor speaks for it.
            fun replaced() = open != null && open != chosen
            TripDetailScreen(
                model,
                trip, detailResolved,
                fromLabel = active?.fromLabel ?: chosen.fromLabel,
                toLabel = chosen.toLabel,
                stopovers = active?.stopovers ?: chosen.stopovers,
                // Once started, the trip's times are the journey's, not the search's.
                asked = if (active == null) chosen.asked else 0L,
                onBack = { closeTrip(chosen) },
                follow = follow,
                // What onBack leaves, as targetState has it.
                before = { BackFollow.Under(Triple(null, showResults && !chosen.resume && !chosen.backHome, linkTrip != null || openingLink)) },
                startInNavigation = chosen.resume || trip.first !== chosen.trip.first,
                startOnPage = chosen.page && trip.first === chosen.trip.first,
                onStart = {
                    if (active == null) {
                        model.journeyStep = 0
                        val leaving = startedNow(onRoads, System.currentTimeMillis() / 1000)
                        model.activeJourney = ActiveJourney(
                            leaving, detailResolved, chosen.fromLabel, chosen.toLabel,
                            fromHere = startsHere(chosen.trip, model, fromIsHere), stopovers = chosen.stopovers,
                            // Shown in the place of the trip as it was opened, as a trip planned again is.
                            before = if (leaving === chosen.trip) emptyList() else listOf(chosen.trip),
                        )
                    }
                },
                onNavigating = { if (!replaced()) model.navigating = it },
                // Said here too: the page says it only once it has faded out, and the tab bar came that much after Home.
                onHome = { model.navigating = false; open = null; showResults = false },
                onEnd = {
                    if (model.activeJourney?.trip === trip) model.activeJourney = null
                    if (!replaced()) { model.navigating = false; open = null; showResults = false }
                },
            )
            return@page
        }

    // A trip's map goes on up behind the status bar; the rest starts under it.
    Box(Modifier.fillMaxSize().padding(top = statusBarHeight())) {
    if (!displayingResults) {
        HomeScreen(
            model = model, listState = homeList,
            recentTrips = Prefs.trips(ctx).let { all -> remember(all) { all.distinctBy(Prefs::tripKey) } },
            onSearch = { resultAction("search.open") { openSearch() } },
            onFavourite = { p ->
                hereOrigin = null; stopovers = emptyList(); linkError = null; fromPlace = null; toPlace = p
                departAt = 0L; timeType = Transit.TIME_DEPARTURE
                showResults = true
            },
            onSetFavourite = { f -> model.settingFavourite = f },
            onTrip = ::planRecent,
            onSavedTrip = { openKept(it.journey) },
            onResume = { pulled ->
                model.activeJourney?.let { journey ->
                    openTrip(OpenTrip(journey.trip, journey.resolved, journey.fromLabel, journey.toLabel, resume = true, stopovers = journey.stopovers, fades = pulled))
                }
            },
            onLatest = { openKept(it) },
        )
        return@Box
    }

    if (opening) {
        LoadingScreen(T("Finding your route", "מוצאים לכם מסלול"), ::closeLink)
        return@Box
    }

    if (linkError != null) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(lastLink?.takeIf { it.shared == null }?.toName ?: T("Shared trip", "נסיעה משותפת"), back = { linkError = null; showResults = false })
            PlanFailed(linkError?.invoke().orEmpty(), Modifier.weight(1f).padding(K.gap4), if (linkGone) null else ({ model.pendingLink = lastLink }))
        }
        return@Box
    }

    val resultsState = androidx.compose.foundation.lazy.rememberLazyListState()
    FreshAlerts()
    // Pulled down, routes listed for what's asked are asked for again, as of now, or for the time picked. Not while
    // they are being found or judged, and a second pull while one asks does nothing.
    val canRefresh = error == null && ruleFailure == null && toLL != null && fromLL != null && !planning && !checking &&
        plannedFor == planKey
    fun refresh() { if (canRefresh && !refreshing) { refreshing = true; planAgain++ } }
    // Asked while the routes are being found, it waits for them: they may hold what the extension has changed since.
    val finding = refreshing || planning || checking
    LaunchedEffect(refreshAsked, finding) {
        if (!refreshAsked || finding) return@LaunchedEffect
        refreshAsked = false
        if (canRefresh && refreshLimit.allows(planKey)) { pulledDown = false; refresh() }
    }
    // A pull, or TalkBack's action: an extension holding "results.refresh" goes first.
    fun pulled() { pulledDown = true; refreshLimit.clear(); resultAction("results.refresh") { refresh() } }
    val pull = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    val refreshWords = T("Refresh", "רענון")
    Box(Modifier.fillMaxSize().clipToBounds().pullToRefresh(refreshing && pulledDown, pull, canRefresh, PULL_REACH) { pulled() }) {
        val came = remember((popKey ?: raw) to sort) { Came() }
        LazyColumn(
            // The list follows the finger down, and holds the room for Kav's track while it asks.
            Modifier.fillMaxSize().graphicsLayer { translationY = pull.distanceFraction * PULL_REACH.toPx() }
                .semantics { if (canRefresh) customActions = listOf(CustomAccessibilityAction(refreshWords) { pulled(); true }) },
            state = resultsState,
            contentPadding = PaddingValues(bottom = K.gap6 + LocalBottomBarInset.current),
            verticalArrangement = Arrangement.spacedBy(K.gap3),
        ) {
            item(key = "trip") {
                KavPart("results.endpoints", Triple(fromPlace, toPlace, stopovers), {
                    JSONObject().put("from", endpointName(fromPlace) ?: hereName()).put("to", endpointName(toPlace))
                        .put("stops", JSONArray(stopovers.map { JSONObject().put("name", it.name).put("minutes", it.stayMin) }))
                }) {
                    PlanHeader(
                        // With no start picked the trip starts where you are, so it says so even before the fix arrives.
                        from = endpointName(fromPlace) ?: hereName(),
                        to = endpointName(toPlace),
                        fromIsHere = fromIsHere,
                        toIsHere = isHere(toPlace),
                        onFrom = { pickResultPlace("from") },
                        onTo = { pickResultPlace("to") },
                        stops = stopovers.map { it.name },
                        stays = stopovers.map { it.stayMin },
                        onStay = { i, minutes ->
                            resultAction("results.stop.stay", { JSONObject().put("index", i).put("minutes", minutes) }) { stayAtStop(i, minutes) }
                        },
                        onAddStop = { pickResultPlace("stop") },
                        onStop = { i -> pickResultPlace("stop", i) },
                        onRemoveStop = { i -> resultAction("results.stop.remove", { JSONObject().put("index", i) }) { removeStop(i) } },
                        // Places counted from the start, 0. The start moved away takes where you are as a place like the
                        // others, and a place moved to the start becomes it.
                        onMove = { a, b ->
                            val dest = toPlace
                            val start = fromPlace ?: (hereOrigin ?: here)?.let(::herePlace)
                            if (dest != null && (a > 0 && b > 0 || start != null)) {
                                val way = (listOfNotNull(start.takeIf { a == 0 || b == 0 }) + stopovers + dest).toMutableList()
                                val shift = if (a == 0 || b == 0) 0 else 1
                                way.add(b - shift, way.removeAt(a - shift))
                                if (shift == 0) { hereOrigin = null; fromPlace = way.removeAt(0) }
                                toPlace = way.last(); stopovers = way.dropLast(1)
                            }
                        },
                        onSwap = { resultAction("results.endpoints.swap") { swapEnds() } },
                        onBack = { leaveResults() },
                        button = resultsButton,
                        onButton = { refreshLimit.clear(); resultsButton?.let { ResultsButtons.tap(ctx, it.identity, buttonSearch()) } },
                    )
                }
            }
            val listed = error == null && ruleFailure == null && toLL != null && fromLL != null && !planning && plannedFor == planKey
            // The time, with Earlier and Later at its ends, and the order, on one line. Earlier has nothing to do for a search
            // that leaves now, and neither has either arrow with no trip to plan yet or for the day's last.
            item(key = "when") {
                val shiftable = timeType != Transit.TIME_LAST && fromLL != null && toLL != null && error != TOO_CLOSE
                val shift = if (timeType == Transit.TIME_LAST) null else (firstTime?.takeIf { listed } ?: loadingTime(departAt)).let { time ->
                    rememberPart("results.time.shift", time) { JSONObject().put("firstDeparture", time) }
                }
                Column {
                    KavPart("results.options", Triple(departAt, timeType, sort), {
                        JSONObject().put("at", departAt / 1000).put("way", timeWay(timeType)).put("order", sort.name.lowercase())
                    }) {
                        TimeAndOrder(
                            whenLabel(departAt, timeType), onWhen = { whenOpen = true },
                            onEarlier = if (!shiftable || departAt == 0L) null else ({
                                val next = departAt - STEP_MS
                                if (next < System.currentTimeMillis() + 60_000L) selectTime(0L, Transit.TIME_DEPARTURE) else selectTime(next, timeType)
                            }),
                            onLater = if (!shiftable) null else ({
                                val base = if (departAt == 0L) System.currentTimeMillis() else departAt
                                selectTime(if (timeType == Transit.TIME_DEPARTURE && listed) laterThan(base, shown) else base + STEP_MS, timeType)
                            }),
                            arrows = shift?.replaced == null,
                            order = sort.labelText(), ordered = sort != Sort.RECOMMENDED, onOrder = { orderOpen = true },
                        )
                    }
                    // Extensions' views around Earlier and Later, or in their place.
                    if (shift != null) KavPart(shift) {}
                    PreciseLocationNudge()
                }
            }
            // A tab for each planner under the time and the order, when every planner's routes show; over a planner's error
            // or empty answer too, so another can be picked.
            fun androidx.compose.foundation.lazy.LazyListScope.tabsRow() {
                if (tabs.size > 1) item(key = "planners") {
                    KavPart("results.planners", tabs to planner, { JSONObject().put("source", planner).put("sources", JSONArray(tabs)) }) {
                        PlannerTabs(tabs, planner, { picked ->
                            resultAction("results.planner.select", { JSONObject().put("source", picked) }) { results.tab = picked }
                        }, listMotion().padding(horizontal = K.gap4, vertical = K.gap2))
                    }
                }
                // The route the tab's extension pinned, under its title, on top of whatever the tab shows (its routes in any
                // order, while they're found, or none): Kav's own card, with the lines extensions add, opening as any route.
                pinned[planner]?.let { p ->
                    item(key = "pinned") {
                        Column(listMotion().padding(horizontal = K.gap4)) {
                            ItineraryCard(p.trip, p.resolved, footer = resultFooter(model, null, p.trip, p.resolved),
                                pinned = p.title.ifEmpty { T("Pinned route", "מסלול מוצמד") }) {
                                openTrip(OpenTrip(p.trip, p.resolved, fromPlace?.name ?: hereKept(), endName(toPlace)))
                            }
                            Spacer(Modifier.height(K.gap3))
                        }
                    }
                }
            }
            when {
                error == TOO_CLOSE -> item(key = "too-close") {
                    KavPartRow("results.empty", "too_close", { emptyArgs("too_close") }, listMotion().padding(K.gap4)) { m ->
                    NoteCard(
                        if (fromLL == toLL) T("You're already there.", "אתם כבר שם.")
                        else T(
                            "You're too close to your destination to plan a route.",
                            "אתם קרובים מדי ליעד כדי לתכנן מסלול.",
                        ),
                        m,
                    )
                    }
                }
                ruleFailure != null && error == null -> {
                    tabsRow()
                    item(key = "rule-failed") {
                        // The one fallback, asked for by the rider: Kav's routes, said not to be checked.
                        PlanFailed(ruleFailed(ruleFailure!!), listMotion().fillParentMaxHeight(.6f).padding(K.gap4), { planAgain++ },
                            T("Show routes without this check", "הצגת המסלולים בלי הבדיקה הזו") to {
                                val failed = ruleFailure!!
                                ruleNote = { notChecked(failed) }; raw = unchecked; ruleFailure = null
                            })
                    }
                }
                error != null -> {
                    tabsRow()
                    item(key = "error") {
                        val left = offer
                        KavPartRow("results.empty", "error" to error?.invoke(), { emptyArgs("error") },
                            listMotion().then(if (left == null) Modifier.fillParentMaxHeight(.6f) else Modifier).padding(K.gap4)) { m ->
                            val said = error?.invoke().orEmpty()
                            if (left == null) PlanFailed(said, m, { planAgain++ })
                            else Column(m.fillMaxWidth(), Arrangement.spacedBy(K.gap4), Alignment.CenterHorizontally) {
                                Text(said, style = K.type.subhead, color = K.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                OfflineCard(left) { model.openStation(it) }
                                KavButton(T("Try again", "נסו שוב"), { planAgain++ }, style = ButtonStyle.Secondary)
                            }
                        }
                    }
                }
                toLL == null -> item(key = "no-destination") {
                    NoteCard(
                        if (fromLL == null) T(
                            "Choose where you are starting from, and where you are going.",
                            "בחרו מהיכן אתם יוצאים ולאן אתם רוצים להגיע.",
                        )
                        else T("Where do you want to go?", "לאן תרצו להגיע?"),
                        listMotion().padding(K.gap4),
                    )
                }
                fromLL == null && !findHereFailed -> item(key = "finding") { LoadingBlock(T("Finding routes", "מחפשים מסלולים"), Modifier.animateItem(
                    fadeInSpec = androidx.compose.animation.core.tween(200, delayMillis = 60),
                    fadeOutSpec = androidx.compose.animation.core.tween(120), placementSpec = null,
                ).fillParentMaxHeight(.6f)) }
                fromLL == null -> item(key = "no-start") {
                    if (findHereFailed) PlanFailed(T("Couldn't get an accurate location. Try again or choose a start.",
                        "לא התקבל מיקום מדויק. נסו שוב או בחרו נקודת התחלה."), listMotion().fillParentMaxHeight(.6f).padding(K.gap4),
                        { if (!findingHere) hereRetry++ }, icon = Icons.Rounded.LocationOff)
                    else NoteCard(T("Choose a start to find routes.", "בחרו נקודת התחלה כדי למצוא מסלולים."), listMotion().padding(K.gap4))
                }
                planning || plannedFor != planKey -> {
                    tabsRow()
                    item(key = "finding") { LoadingBlock(T("Finding routes", "מחפשים מסלולים"), Modifier.animateItem(
                        fadeInSpec = androidx.compose.animation.core.tween(200, delayMillis = 60),
                        fadeOutSpec = androidx.compose.animation.core.tween(120), placementSpec = null,
                    ).fillParentMaxHeight(.6f)) }
                }
                shown.isEmpty() -> {
                    tabsRow()
                    val hid = uk.noammm.kav.ext.Pipeline.hiddenNotice(hiddenRoutes)
                        .takeIf { raw.isEmpty() && (daysOff == null || hiddenRoutes.any { it.route.rides.isNotEmpty() }) }
                    // Every route found was left out by the rider's own rules: that, not "none found", nor Shabbat's reason
                    // with a ride among them.
                    if (hid != null) {
                        item(key = "hidden-routes") {
                            KavPartRow("results.hidden", hid.count to showHidden, { hiddenArgs(hiddenRoutes) }, listMotion().padding(K.gap4)) { m ->
                                HiddenRoutesNotice(hid.count, hid.by, hiddenReasons(hiddenRoutes), showing = showHidden, modifier = m) { showHidden = true }
                            }
                        }
                        ruleNote?.invoke()?.let { note -> item(key = "rules") { NoteCard(note, listMotion().padding(horizontal = K.gap4, vertical = K.gap2)) } }
                    } else item(key = "empty") {
                        val reason = if (raw.isEmpty() && daysOff != null) "shabbat" else if (raw.isEmpty()) "none" else "filtered"
                        KavPartRow("results.empty", reason, { emptyArgs(reason) }, listMotion().padding(K.gap4)) { m ->
                        if (reason == "filtered") Row(
                            m.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(K.rTile)).background(K.fill).padding(start = K.gap4, end = K.gap1),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
                        ) {
                            Text(T("Every route found is switched off in your filters.", "כל המסלולים שנמצאו הוסתרו על ידי המסננים שלכם."),
                                style = K.type.subhead, color = K.textSecondary, modifier = Modifier.weight(1f).padding(vertical = K.gap3))
                            KavButton(T("Turn on", "הפעלה"), { hidingFilters(raw, filters, resolved).forEach { model.setFilter(ctx, it, true) } }, style = ButtonStyle.Plain)
                        } else NoteCard(
                            if (raw.isEmpty() && daysOff != null) daysOff.note
                            else if (raw.isEmpty() && settings.marked) noMarkedRoutes()
                            else T("No routes found for this trip.", "לא נמצאו מסלולים לנסיעה הזו."),
                            m,
                        )
                        }
                    }
                }
                else -> {
                    tabsRow()
                    refreshFailed?.let { said ->
                        item(key = "refresh-failed") { NoteCard(said(), listMotion().padding(horizontal = K.gap4, vertical = K.gap2)) }
                    }
                    ruleNote?.invoke()?.let { note ->
                        item(key = "rules") { NoteCard(note, listMotion().padding(horizontal = K.gap4, vertical = K.gap2)) }
                    }
                    // Late at night or on Shabbat there may only be walking and cycling. Routes the planner found after
                    // Shabbat or a holiday ends say so on their own cards. Beside a short walk there is nothing to explain.
                    if (raw.none { t -> t.legs.any { it.kind == Transit.LegKind.RIDE } } && !shortWalk(raw)) item(key = "no-transit") {
                        NoteCard(
                            if (daysOff != null) daysOff.note
                            else if (settings.marked) noMarkedRoutes()
                            else T("No public transport found for this time.", "לא נמצאה תחבורה ציבורית לשעה הזו."),
                            listMotion().padding(horizontal = K.gap4, vertical = K.gap2),
                        )
                    }
                    // Israel Railways' own trains, under the first route that takes the train.
                    fun androidx.compose.foundation.lazy.LazyListScope.railRow(rail: RailPair) {
                        item(key = "rail") {
                            val scope = rememberCoroutineScope()
                            // A train journey opens as a trip of its own, like any route, in the railway's name and colours.
                            val railway = shown.firstNotNullOfOrNull { t ->
                                t.rides.firstOrNull(resolved::isTrain)?.let { resolved.line(it.lineId)?.agencyId }
                            } ?: KavPlan.agencyId(2, 2)
                            Box(Modifier.animateItem(
                                fadeInSpec = null, fadeOutSpec = androidx.compose.animation.core.tween(150),
                                placementSpec = androidx.compose.animation.core.spring(
                                    dampingRatio = 1f, stiffness = 500f,
                                    visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold,
                                ),
                            ).popIn(rail.index + 1, (popKey ?: raw) to sort) { came.before("rail") }) {
                                // A train route opens from the timetable: tapped once the week is on the phone.
                                val week = uk.noammm.kav.data.Timetable.state == uk.noammm.kav.data.Timetable.State.Ready
                                RailCard(model.net, rail, Modifier.padding(horizontal = K.gap4), onJourney = if (!week) null else { journey ->
                                    scope.launch {
                                        // Kav's timetable, loaded now if nothing has needed it yet.
                                        val net = model.net ?: runCatching { uk.noammm.kav.loadNet(ctx) }.getOrNull()?.also { model.net = it }
                                            ?: return@launch
                                        val (trip, r) = withContext(Dispatchers.Default) { RailTrip.of(net, journey, railway) }
                                            ?: return@launch
                                        openTrip(OpenTrip(
                                            trip, r, r.stopName(trip.legs.first().fromStop).orEmpty(),
                                            r.stopName(trip.legs.last().toStop).orEmpty(),
                                        ))
                                    }
                                })
                            }
                        }
                    }
                    // Gett is another app: a favourite goes to it as the place itself.
                    val pickupName = fromPlace?.let { model.favourites.realName(it.name, it.lat to it.lon) }
                    val dropoffName = toPlace?.let { model.favourites.realName(it.name, it.lat to it.lon) }
                    // A plain Taxi row where the plan brought no taxi card, in the taxi section's place: Gett for the
                    // search's own From and To.
                    val taxiLink = if (sort == Sort.RECOMMENDED && ResultFilter.TAXI in filters && shown.none(plan::isTaxiCard)) {
                        fromLL?.let { f -> toLL?.let { t -> gettLink(f, t, pickupName, dropoffName) } }
                    } else null
                    val taxiAt = if (taxiLink != null) taxiSlot(plan, shown) else -1
                    // Each route keeps its row through live updates, and a row that moves glides to its new place.
                    val keys = uniqueKeys(shown.map { "route:${it.guid}" })
                    fun androidx.compose.foundation.lazy.LazyListScope.routes(first: Int, count: Int) = items(count, key = { keys[first + it] }) { n ->
                        val i = first + n
                        val mine = raw
                        Column(
                            Modifier.animateItem(
                                fadeInSpec = null, fadeOutSpec = androidx.compose.animation.core.tween(150),
                                placementSpec = androidx.compose.animation.core.spring(
                                    dampingRatio = 1f, stiffness = 500f,
                                    visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold,
                                ),
                            ).graphicsLayer { if (raw !== mine) translationY = leaving.value * 16.dp.toPx() }
                                .padding(horizontal = K.gap4),
                        ) {
                            // The taxi row and a section's header come and go with the order and the plan, opening in
                            // their place rather than pushing the card down in one jump.
                            var taxiShown by remember { mutableStateOf(taxiLink) }
                            if (taxiLink != null) taxiShown = taxiLink
                            AnimatedVisibility(
                                i == taxiAt && taxiLink != null,
                                enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), expandFrom = androidx.compose.ui.Alignment.Top) +
                                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
                                exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = androidx.compose.ui.Alignment.Top) +
                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
                            ) {
                                Column {
                                    taxiShown?.let { TaxiRow(it) }
                                    Spacer(Modifier.height(K.gap3))
                                }
                            }
                            val heading = plan.heading(shown[i])
                            var headed by remember { mutableStateOf(heading) }
                            val heads = sort == Sort.RECOMMENDED && heading.isNotBlank() && (i == 0 || plan.heading(shown[i - 1]) != heading)
                            if (heads) headed = heading
                            AnimatedVisibility(
                                heads,
                                enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), expandFrom = androidx.compose.ui.Alignment.Top) +
                                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200, delayMillis = 60)),
                                exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = androidx.compose.ui.Alignment.Top) +
                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
                            ) { SectionHeader(sentenceCase(headed)) }
                            // The taxi card orders its ride with Gett, between the search's own From and To.
                            val taxi = shown[i].legs.firstOrNull { it.kind == Transit.LegKind.TAXI }?.takeIf { plan.isTaxiCard(shown[i]) }
                            Box(Modifier.popIn(i, (popKey ?: raw) to sort) { came.before(keys[i]) }) {
                                KavPart("results.route", shown[i], { org.json.JSONObject().put("trip", uk.noammm.kav.ext.Slots.trip(shown[i], resolved)).put("index", i) }) {
                                // Leaving at a time, a card lists no bus from before it: the rider didn't ask about those.
                                ItineraryCard(shown[i], resolved, if (timeType == Transit.TIME_DEPARTURE) departAt / 1000 else 0L, footer = resultFooter(model, taxi?.let { leg ->
                                    { OrderGett(gettLink(leg, pickupName, dropoffName), Modifier.fillMaxWidth()) }
                                }, shown[i], resolved)) {
                                    // Not before the rider's required rules have judged it.
                                    if (checking) return@ItineraryCard
                                    openTrip(OpenTrip(
                                        shown[i], resolved, fromPlace?.name ?: hereKept(),
                                        endName(toPlace), stopovers = stopovers,
                                        asked = if (timeType == Transit.TIME_DEPARTURE) departAt / 1000 else 0L,
                                    ))
                                }
                                }
                            }
                        }
                    }
                    val rail = railPair(shown, resolved, timeType, departAt / 1000, settings.spare).takeIf { sort == Sort.RECOMMENDED }
                    came.now(if (rail != null) keys + "rail" else keys)
                    val above = if (rail != null) rail.index + 1 else shown.size
                    routes(0, above)
                    if (rail != null) railRow(rail)
                    routes(above, shown.size - above)
                    if (taxiLink != null && taxiAt == shown.size) item(key = "taxi") {
                        Column(listMotion().padding(horizontal = K.gap4)) { TaxiRow(taxiLink) }
                    }
                    // Routes the rider's extensions left out: said under the routes, with the tap that shows them once.
                    uk.noammm.kav.ext.Pipeline.hiddenNotice(hiddenRoutes)?.let { n ->
                        item(key = "hidden-routes") {
                            KavPartRow("results.hidden", n.count to showHidden, { hiddenArgs(hiddenRoutes) },
                                listMotion().padding(horizontal = K.gap4, vertical = K.gap2)) { m ->
                            HiddenRoutesNotice(n.count, n.by, hiddenReasons(hiddenRoutes), showing = showHidden,
                                modifier = m) { showHidden = true }
                            }
                        }
                    }
                }
            }
        }
        PullArrow({ pull.distanceFraction }, refreshing && pulledDown, PULL_REACH, Modifier.align(Alignment.TopCenter))
        // Asked again with no pull: over the way card's top edge, on a round of its own.
        AnimatedVisibility(
            refreshing && !pulledDown, Modifier.align(Alignment.TopCenter).padding(top = K.gap1),
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)),
        ) { Box(Modifier.size(44.dp).glassSurface(22.dp), contentAlignment = Alignment.Center) { LoadingArrow(size = 26.dp) } }
        ScrollEdge(resultsState.canScrollBackward)
    }

    }
    } } }

    val settingFav = model.settingFavourite
    LaunchedEffect(settingFav) { if (settingFav != null) picking = "fav" }

    val rise = with(androidx.compose.ui.platform.LocalDensity.current) { 76.dp.roundToPx() }
    LaunchedEffect(picking) {
        coming.page = ComingPage.NONE
        if (picking != null && searches.currentState == null && searches.targetState == null && !animationsOff()) coming.leave(searches, picking, search, away = 0, STRIPS)
        searches.animateTo(picking)
    }
    search.AnimatedContent(
        // Nothing of it lies over the page under it while no search is open: that page takes its touches. It goes on up
        // behind the status bar for the map in it (StopMapPicker), which its fade would cut there.
        Modifier.behindStatusBar().fillMaxSize().then(if (picking == null && search.currentState == null) Modifier else Modifier.noTaps { search.currentState != search.targetState }),
        transitionSpec = { if (targetState != null) searchIn(rise) else searchOut(rise) },
    ) { which ->
        if (which != null) {
        // A pick clears the words for the next search at once: the search fading out keeps the ones it showed, so its
        // results stay under the finger instead of its empty page flashing up.
        val leaving = transition.targetState != androidx.compose.animation.EnterExitState.Visible
        val shownQuery = remember { arrayOf(model.placeQuery) }
        if (!leaving) shownQuery[0] = model.placeQuery
        coming.Room(which) { PageRoom { Box(Modifier.fillMaxSize().padding(top = statusBarHeight())) { PlacePicker(
            // "stop" adds a stop on the way, "stop:1" changes the second.
            title = when {
                which == "from" -> T("Start", "התחלה")
                which.startsWith("stop") -> T("Stop on the way", "עצירה בדרך")
                else -> T("Where to?", "לאן?")
            },
            here = here,
            allowMyLocation = which != "fav" && !which.startsWith("stop"),
            initialSetting = if (which == "fav") settingFav else null,
            onMyLocation = { at ->
                if (which == "from") { fromPlace = null; hereOrigin = at }
                else { toPlace = herePlace(at); if (fromPlace == null) hereOrigin = at }
                picking = null
                if (which != "from" || toPlace != null) showResults = true
                model.placeQuery = ""
            },
            onPick = { p ->
                if (which.startsWith("stop:")) {
                    val i = which.substringAfter(':').toIntOrNull()
                    stopovers = stopovers.mapIndexed { j, s -> if (j == i) p.staying(s.stayMin) else s }
                    picking = null; model.placeQuery = ""
                    return@PlacePicker
                }
                if (which == "stop") {
                    stopovers = stopovers + p
                    picking = null; model.placeQuery = ""
                    return@PlacePicker
                }
                hereOrigin = null
                if (which == "from") fromPlace = p else toPlace = p
                picking = null
                if (which != "from" || toPlace != null) showResults = true
                model.placeQuery = ""
            },
            onDismiss = ::closeSearch,
            net = model.net,
            favourites = model.favourites,
            onSaveFavourites = { model.saveFavourites(ctx, it) },
            query = shownQuery[0],
            onQuery = { model.placeQuery = it },
            onLocate = { model.locate(it.first, it.second) },
        ) } } }
        }
    }

    if (orderOpen) {
        val orders = Sort.entries.filter { it != Sort.LOWEST_CO2 || Shown.co2 }
        ChoiceSheet(
            T("Order routes by", "סדר המסלולים"), orders.map { it.labelText() }, orders.indexOf(sort),
            onPick = { i ->
                val order = orders[i]
                orderOpen = false
                resultAction("results.order.select", { JSONObject().put("order", order.name.lowercase()) }) { chooseOrder(order) }
            },
            onDismiss = { orderOpen = false },
        )
    }

    if (whenOpen) WhenSheet(
        departAt = departAt,
        timeType = timeType,
        // The sheet closes whoever takes the time.
        onPick = { ms, type -> whenOpen = false; selectTime(ms, type) },
        onNow = { whenOpen = false; selectTime(0L, Transit.TIME_DEPARTURE) },
        onDismiss = { whenOpen = false },
    )
}

// When each route card came, to tell one that comes in from one only now scrolled to (popIn).
private class Came {
    private val at = HashMap<String, Long>()
    fun now(keys: List<String>) = android.os.SystemClock.uptimeMillis().let { now -> keys.forEach { at.getOrPut(it) { now } } }
    fun before(key: String) = android.os.SystemClock.uptimeMillis() - (at[key] ?: Long.MAX_VALUE) > 300
}

internal fun exactTrip(candidate: Transit.Itinerary, named: List<TripLink.Ride>): Boolean {
    val rides = candidate.rides
    if (named.isEmpty() || rides.size != named.size) return false
    return named.indices.all { i ->
        val want = named[i]
        val leg = rides[i]
        if (want.lineId !in leg.lineChoices) return@all false
        val byTrip = want.tripId != 0L &&
            (leg.tripId == want.tripId || leg.options.any { it.tripId == want.tripId })
        byTrip || kotlin.math.abs(leg.dep - want.depSec) <= 60
    }
}

internal fun sameLines(candidate: Transit.Itinerary, named: List<TripLink.Ride>): Boolean {
    val rides = candidate.rides
    if (named.isEmpty() || rides.size != named.size) return false
    return named.indices.all { i -> named[i].lineId in rides[i].lineChoices }
}

// The same route as a kept one: each ride by a line both can take. The planner makes whichever line leaves first a
// ride's own, so the kept ride's own line is often missing from the same ride an hour later.
internal fun sharesLines(candidate: Transit.Itinerary, kept: Transit.Itinerary): Boolean {
    val rides = candidate.rides
    val old = kept.rides
    if (old.isEmpty() || rides.size != old.size) return false
    return old.indices.all { i -> old[i].lineChoices.any { it != -1 && it in rides[i].lineChoices } }
}

// English section names come in Title Case; Kav writes sentence case. Hebrew has no case to change.
private fun sentenceCase(name: String): String =
    if (name.any { it in 'א'..'ת' }) name else name.lowercase(java.util.Locale.US).replaceFirstChar { it.titlecase(java.util.Locale.US) }


private fun whenLabel(departAt: Long, timeType: Int): String {
    if (timeType == Transit.TIME_LAST) return T("Latest departure", "יציאה אחרונה")
    if (departAt <= 0L) return T("Depart now", "יציאה עכשיו")
    // The time and its day as the cards below say theirs.
    val stamp = clockLabel(departAt / 1000, daysAhead(departAt / 1000, System.currentTimeMillis() / 1000))
    return when (timeType) {
        Transit.TIME_ARRIVAL -> T("Arrive by $stamp", "הגעה עד $stamp")
        else -> T("Depart $stamp", "יציאה $stamp")
    }
}

// How far Earlier and Later move the time asked.
private const val STEP_MS = 15 * 60_000L

// The time Later asks for: a quarter of an hour on or, where the first ride of the routes shown leaves after that, a minute
// after the rider could last set out for it, so a tap always brings new routes. By the walk to it alone: the time to spare
// the planner sets out with is cut short when it's asked just before.
internal fun laterThan(baseMs: Long, routes: List<Transit.Itinerary>): Long {
    val legs = routes.firstOrNull { it.rides.isNotEmpty() }?.legs ?: return baseMs + STEP_MS
    val ride = legs.first { it.kind == Transit.LegKind.RIDE }
    val walk = legs.takeWhile { it !== ride }.filter { it.kind == Transit.LegKind.WALK }.sumOf { it.arr - it.dep }
    return maxOf(baseMs + STEP_MS, (ride.dep - walk + 60) * 1000)
}

// The time extensions are told while new routes load: the one they are asked for, now when leaving now, not the last
// list's.
internal fun loadingTime(departAt: Long, nowMs: Long = System.currentTimeMillis()): String =
    clockFormat().format(java.util.Date(if (departAt > 0L) departAt else nowMs))

// What the rider's route rules did to a search, in a line; null when they changed nothing worth saying.
// What the results' notes are told (results.empty): why there are no routes to show, "none", "filtered" (the rider's
// filters hide them all), "shabbat" (or a holiday, or the afternoon before either), "error" or "too_close".
// How far the results are pulled down before letting go asks for them again, and the room Kav's track holds meanwhile.
private val PULL_REACH = 64.dp

// A pull on the results that got no answer: said above the routes it kept, in Kav's words for what didn't update.
private fun couldntRefresh(ctx: android.content.Context): () -> String {
    val offline = !uk.noammm.kav.hasNetwork(ctx)
    return { if (offline) T("Couldn't update the routes: no connection", "המסלולים לא עודכנו: אין חיבור לאינטרנט")
        else T("Couldn't update the routes", "המסלולים לא עודכנו") }
}

// Why a search on a server, Kav's or the rider's own, failed: never reached is not the same as not answering.
internal fun serverFailedWords(own: Boolean, e: Throwable): String = when {
    KavLive.unreached(e) -> if (own) T("Your server can't be reached right now.", "אין כרגע גישה לשרת שלכם.")
        else T("Kav's server can't be reached right now.", "אין כרגע גישה לשרת של Kav.")
    own -> T("Your server didn't answer.", "השרת שלכם לא ענה.")
    else -> T("Kav's server didn't answer.", "השרת של Kav לא ענה.")
}

// Why a link opened in Kav came to nothing: a place its search doesn't know, or can't look for now, or a shared trip.
internal fun linkFailedWords(link: TripLink.Plan, e: Exception): String = when {
    e is TripLink.Expired -> T("This shared trip is no longer available. Ask for a new link.", "הנסיעה המשותפת כבר לא זמינה. בקשו קישור חדש.")
    e is NoSuchElementException -> T("Nothing found.", "לא נמצאו תוצאות.")
    link.shared == null -> T("The search didn't load. Check your connection and try again.", "החיפוש לא נטען. בדקו את החיבור לאינטרנט ונסו שוב.")
    e is java.io.IOException -> serverFailedWords(link.shared.host != TripLink.HOST && link.shared.host != TripLink.OLD_HOST, e)
        .let { T("Couldn't open this shared trip. $it", "לא ניתן לפתוח את הנסיעה המשותפת. $it") }
    else -> T("Couldn't open this shared trip.", "לא ניתן לפתוח את הנסיעה המשותפת.")
}

private fun emptyArgs(reason: String) = org.json.JSONObject().put("reason", reason)

// And the row of hidden routes (results.hidden): how many the rules left out, and why, each reason once.
private fun hiddenArgs(hidden: List<uk.noammm.kav.ext.Pipeline.Hidden>) = org.json.JSONObject().put("count", hidden.size)
    .put("reasons", org.json.JSONArray(hiddenReasons(hidden)))

// Why the hidden routes were left out, as their extensions said it, each reason once.
private fun hiddenReasons(hidden: List<uk.noammm.kav.ext.Pipeline.Hidden>): List<String> = hidden.mapNotNull { it.reason }.distinct()

private fun rulesSaid(c: uk.noammm.kav.ext.Pipeline.Checked): String? {
    val walkOnly = c.snapshot.transfer == null
    val lines = listOfNotNull(
        c.notCatchable.takeIf { it > 0 }?.let { n ->
            if (walkOnly) T.count(n, "1 route isn't catchable with your walking settings", "מסלול אחד לא אפשרי לפי הגדרות ההליכה שלכם",
                "routes aren't catchable with your walking settings", "מסלולים לא אפשריים לפי הגדרות ההליכה שלכם")
            else T.count(n, "1 route isn't catchable with your walking and transfer rules", "מסלול אחד לא אפשרי לפי כללי ההליכה וההחלפות שלכם",
                "routes aren't catchable with your walking and transfer rules", "מסלולים לא אפשריים לפי כללי ההליכה וההחלפות שלכם")
        },
        c.hidden.takeIf { it > 0 && c.hiddenRoutes.isEmpty() }?.let { n ->
            T.count(n, "1 route hidden by your extensions' rules", "מסלול אחד הוסתר לפי הכללים של התוספים שלכם",
                "routes hidden by your extensions' rules", "מסלולים הוסתרו לפי הכללים של התוספים שלכם") +
                // The reasons as the extensions gave them, each set apart as theirs, as their route tags are.
                c.reasons.takeIf { it.isNotEmpty() }?.joinToString("; ", prefix = ": ") { (by, why) ->
                    T("\u2068$why\u2069 · by \u2068$by\u2069", "\u2068$why\u2069 · מאת \u2068$by\u2069")
                }.orEmpty()
        },
        c.skipped.filter { it !in c.unsent }.takeIf { it.isNotEmpty() }?.let { s ->
            val it = s.joinToString(T.comma) { x -> x.label }
            if (s.size == 1) T("Shown without \u2068$it\u2069: it didn't answer in time.", "המסלולים מוצגים בלי \u2068$it\u2069, כי הוא לא ענה בזמן.")
            else T("Shown without \u2068$it\u2069: they didn't answer in time.", "המסלולים מוצגים בלי \u2068$it\u2069, כי הם לא ענו בזמן.")
        },
        // Not theirs to answer: Kav's message about these routes was too large to send.
        c.unsent.takeIf { it.isNotEmpty() }?.let { s ->
            val it = s.joinToString(T.comma) { x -> x.label }
            if (s.size == 1) T("Shown without \u2068$it\u2069: Kav couldn't ask it about these routes.", "המסלולים מוצגים בלי \u2068$it\u2069, כי Kav לא הצליחה לשאול אותו על המסלולים האלה.")
            else T("Shown without \u2068$it\u2069: Kav couldn't ask them about these routes.", "המסלולים מוצגים בלי \u2068$it\u2069, כי Kav לא הצליחה לשאול אותם על המסלולים האלה.")
        },
    )
    return lines.takeIf { it.isNotEmpty() }?.joinToString(". ")
}

private fun ruleName(f: uk.noammm.kav.ext.Pipeline.Failure): String = when (f.slot) {
    uk.noammm.kav.ext.Pipeline.WALK -> T("Your walking rules", "כללי ההליכה שלכם")
    uk.noammm.kav.ext.Pipeline.TRANSFER -> T("Your transfer rules", "כללי ההחלפות שלכם")
    else -> T("Your route filter", "מסנן המסלולים שלכם")
}

// A required rule that failed: the search says so, and never shows routes judged without it by itself.
private fun ruleFailed(f: uk.noammm.kav.ext.Pipeline.Failure): String =
    if (f.why == "missing") T("Can't use ${ruleName(f).replaceFirstChar { it.lowercase() }} (\u2068${f.pinned.label}\u2069): the extension isn't installed or is off, so no routes are shown.",
        "אי אפשר להשתמש ב${ruleName(f)} (\u2068${f.pinned.label}\u2069): התוסף לא מותקן או כבוי, ולכן לא מוצגים מסלולים.")
    else if (f.why == "undeliverable") T("Can't use ${ruleName(f).replaceFirstChar { it.lowercase() }} (\u2068${f.pinned.label}\u2069): Kav couldn't ask it about these routes, so no routes are shown.",
        "אי אפשר להשתמש ב${ruleName(f)} (\u2068${f.pinned.label}\u2069): Kav לא הצליחה לשאול אותו על המסלולים האלה, ולכן לא מוצגים מסלולים.")
    else T("Can't use ${ruleName(f).replaceFirstChar { it.lowercase() }} (\u2068${f.pinned.label}\u2069) right now, so no routes are shown.",
        "אי אפשר להשתמש כרגע ב${ruleName(f)} (\u2068${f.pinned.label}\u2069), ולכן לא מוצגים מסלולים.")

private fun notChecked(f: uk.noammm.kav.ext.Pipeline.Failure): String =
    T("Not checked with ${ruleName(f).replaceFirstChar { it.lowercase() }} (\u2068${f.pinned.label}\u2069).", "המסלולים לא נבדקו לפי ${ruleName(f)} (\u2068${f.pinned.label}\u2069).")

// A plan that failed: a sad face, what went wrong, and Try again as a button, centered where Finding routes was. Another
// way out, when there is one, sits under it as a plain button.
@Composable
private fun PlanFailed(
    text: String, modifier: Modifier, onRetry: (() -> Unit)?, other: Pair<String, () -> Unit>? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.SentimentDissatisfied,
) {
    Column(
        modifier.fillMaxWidth().padding(bottom = LocalBottomBarInset.current),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).clip(androidx.compose.foundation.shape.CircleShape).background(K.fill), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(
                icon,
                contentDescription = null, tint = K.textSecondary, modifier = Modifier.size(40.dp),
            )
        }
        Spacer(Modifier.height(K.gap4))
        Text(text, style = K.type.subhead, color = K.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(K.gap4))
        onRetry?.let { KavButton(T("Try again", "נסו שוב"), it, style = ButtonStyle.Secondary) }
        other?.let { (label, go) -> KavButton(label, go, Modifier.padding(top = K.gap2), style = ButtonStyle.Plain) }
    }
}

// Nothing found for a rider who takes only lines marked wheelchair accessible (PlanSettings.marked).
private fun noMarkedRoutes() = T(
    "No routes found with only wheelchair accessible lines.",
    "לא נמצאו מסלולים שכל הקווים בהם נגישים לכיסא גלגלים.",
)
