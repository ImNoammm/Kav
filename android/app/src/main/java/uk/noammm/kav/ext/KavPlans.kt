package uk.noammm.kav.ext

import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.data.KavPlan
import uk.noammm.kav.data.PlanSettings
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ui.steps
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.cutAt
import uk.noammm.kav.ui.isFresh

// Kav's own planner for an extension (Kav.plan), and its routes put first in Kav's own results (the hook "results.add").
//
// Kav.plan asks Kav's planner as Kav's search does, through the stops on the way it's given, and answers each route as
// route rules get it with a "ref". Kav keeps the route by it for KEEP_S, the last MOST of each extension, so the extension
// can give it back (results.add, Kav.switchTrip); a ref of another extension's is unknown to it.
//
// results.add: once Kav's own planner has answered a search (not an extension's planner, a recent trip an extension
// planned or a shared trip) and its routes are on screen, or it found none, each extension that provides it is asked, on a search or trip
// with stops on the way only one whose contribution says "stops": true (one made before Kav gave them would answer routes
// that skip them):
//   asked:    {"query": {"from": [lat, lon], "to", "at", "way", "now", "settings", "modes", "stops", "reason"}, "routes":
//              [Kav's], "trip"}: reason "search", or "replan" for Kav's New route from here, which also gives the trip under
//              way; at 0 for a search for now; stops the stops on the way still ahead, as the rider set them
//   answered: [{"ref", "start", "walks": [seconds, ...], "car"}]
// car (optional): a ride in someone's car the route starts with, from where the search does to where the route starts,
// {"shape", "dep", "arr", "name"}: shape its road as an encoded polyline (five decimals), from within SAME_PLACE_M of the
// search's start to within SAME_PLACE_M of the route's; dep and arr when it leaves and lets the rider out, in seconds; name
// what to call that place (optional). The route then leaves no sooner than the car lets the rider out (start, by default).
// Each route it answers goes first in the results, at most MOST_ADDED of each: start is when the rider leaves (the route's
// own by default), walks how long each walk before its first ride takes (the route's own by default). Kav lays the walks and
// waits out from start, and takes the route only when they reach the first ride by when it leaves. likely_missed, worked
// out at the route's own walking pace, goes, and Kav's own tags are worked out again. For New route from here the first
// one is the new route.
object KavPlans {
    const val ADD = "results.add"
    private const val KEEP_S = 15 * 60L
    private const val MOST = 60
    private const val MOST_ADDED = 3
    private const val ASK_MS = 20_000L

    // stops: the stops on the way it was planned through, so a trip goes on with it only through the same ones.
    class Kept(val route: Transit.Itinerary, val resolved: Transit.Resolved, val at: Long, val stops: List<Transit.Place> = emptyList())

    private val kept = java.util.concurrent.ConcurrentHashMap<String, LinkedHashMap<String, Kept>>()
    private val next = java.util.concurrent.atomic.AtomicLong()

    internal fun keep(identity: String, route: Transit.Itinerary, r: Transit.Resolved, now: Long, stops: List<Transit.Place> = emptyList()): String {
        val ref = "r${next.incrementAndGet()}"
        val mine = kept.getOrPut(identity) { LinkedHashMap() }
        synchronized(mine) {
            mine.entries.removeAll { now - it.value.at > KEEP_S }
            mine[ref] = Kept(route, r, now, stops)
            while (mine.size > MOST) mine.remove(mine.keys.first())
        }
        return ref
    }

    internal fun kept(identity: String, ref: String, now: Long): Kept? =
        kept[identity]?.let { synchronized(it) { it[ref]?.takeIf { k -> now - k.at <= KEEP_S } } }

    internal fun forget() = kept.clear()

    // starts: several places to plan from at once, each with the soonest the rider can set out from it, in place of from.
    class Query(
        val from: Pair<Double, Double>, val to: Pair<Double, Double>, val atS: Long, val way: Char, val settings: PlanSettings,
        val modes: List<Int>, val stops: List<Transit.Place> = emptyList(), val starts: List<Triple<Double, Double, Long>> = emptyList(),
    )

    // The most places a query's starts may have.
    const val STARTS_MOST = 8
    // How far apart their times may be with stops on the way, as the server has it (live.py FROM_APART).
    private const val STARTS_APART_S = 4 * 3600L

    // Its query: {"from": [lat, lon], "to": [lat, lon], "at", "way", "settings", "modes", "stops"}, stops the stops on the
    // way, each {"name", "lat", "lon", "stay"}: stay the minutes there, 0 to 60, 0 to pass by. A query that isn't right
    // throws.
    // Or, with "starts" in place of "from", several places at once: each {"from": [lat, lon], "at"}, at the soonest the
    // rider can set out from it, 1 to STARTS_MOST of them; way "d", "a" or "l" (the last way there that night); stops as
    // with from.
    internal fun query(o: JSONObject): Query {
        if (o.has("starts")) return startsQuery(o)
        fun place(name: String): Pair<Double, Double> {
            val a = o.optJSONArray(name) ?: throw IllegalArgumentException("$name is [lat, lon]")
            val p = a.optDouble(0) to a.optDouble(1)
            require(p.first in -90.0..90.0 && p.second in -180.0..180.0) { "$name is [lat, lon]" }
            return p
        }
        val way = o.optString("way", "d").ifEmpty { "d" }
        require(way == "d" || way == "a" || way == "l") { "way is \"d\", \"a\" or \"l\"" }
        val modes = o.optJSONArray("modes")?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: ALL_MODES
        val letters = o.optString("settings").takeIf { it.isNotEmpty() }
        val stops = stops(o)
        return Query(place("from"), place("to"), o.optLong("at", 0).coerceAtLeast(0), way[0],
            // Only lines marked wheelchair accessible is the rider's to change, not an extension's.
            letters?.let(PlanSettings::of)?.copy(marked = KavPlan.settings.marked) ?: KavPlan.settings, modes, stops)
    }

    // A query's stops on the way, each {"name", "lat", "lon", "stay"}.
    private fun stops(o: JSONObject): List<Transit.Place> {
        return (if (o.isNull("stops")) null else o.optJSONArray("stops") ?: throw IllegalArgumentException("stops is a list"))?.let { a ->
            require(a.length() <= uk.noammm.kav.data.LegByLeg.MAX_STOPS) { "stops has at most ${uk.noammm.kav.data.LegByLeg.MAX_STOPS}" }
            (0 until a.length()).map { i ->
                val s = a.optJSONObject(i) ?: throw IllegalArgumentException("each stop is {\"name\", \"lat\", \"lon\", \"stay\"}")
                val lat = s.optDouble("lat", Double.NaN)
                val lon = s.optDouble("lon", Double.NaN)
                require(lat in -90.0..90.0 && lon in -180.0..180.0) { "a stop's lat and lon are degrees" }
                val stay = s.optInt("stay", 0)
                require(stay in 0..60) { "a stop's stay is 0 to 60 minutes" }
                Transit.Place(s.optString("name"), "", lat, lon, stayMin = stay)
            }
        }.orEmpty()
    }

    private fun startsQuery(o: JSONObject): Query {
        fun point(a: JSONArray?, name: String): Pair<Double, Double> {
            val p = a?.let { it.optDouble(0) to it.optDouble(1) }
            require(p != null && p.first in -90.0..90.0 && p.second in -180.0..180.0) { "$name is [lat, lon]" }
            return p
        }
        val a = o.optJSONArray("starts") ?: throw IllegalArgumentException("starts is a list")
        require(a.length() in 1..STARTS_MOST) { "starts has 1 to $STARTS_MOST" }
        require(!o.has("from")) { "starts or from, not both" }
        val starts = (0 until a.length()).map { i ->
            val s = a.optJSONObject(i) ?: throw IllegalArgumentException("each start is {\"from\": [lat, lon], \"at\"}")
            val p = point(s.optJSONArray("from"), "a start's from")
            val at = s.optLong("at", 0)
            require(at > 0) { "a start's at is seconds since 1970" }
            Triple(p.first, p.second, at)
        }
        val way = o.optString("way", "d").ifEmpty { "d" }
        require(way == "d" || way == "a" || way == "l") { "way is \"d\", \"a\" or \"l\"" }
        val atS = o.optLong("at", 0)
        require(way == "d" || atS > 0) { "at is the time to get there by" }
        val stops = stops(o)
        require(stops.isEmpty() || way != "d" || starts.maxOf { it.third } - starts.minOf { it.third } <= STARTS_APART_S) {
            "with stops, the starts are at most 4 hours apart"
        }
        val modes = o.optJSONArray("modes")?.let { m -> (0 until m.length()).map { m.getInt(it) } } ?: ALL_MODES
        val letters = o.optString("settings").takeIf { it.isNotEmpty() }
        return Query(starts[0].first to starts[0].second, point(o.optJSONArray("to"), "to"),
            if (way == "d") starts.minOf { it.third } else atS, way[0],
            letters?.let(PlanSettings::of)?.copy(marked = KavPlan.settings.marked) ?: KavPlan.settings, modes, stops, starts)
    }

    // A query's stops on the way as JSON, as Kav.plan takes them.
    internal fun stopsJson(stops: List<Transit.Place>) = JSONArray(stops.map {
        JSONObject().put("name", it.name).put("lat", it.lat).put("lon", it.lon).put("stay", it.stayMin)
    })

    // Whether a route was planned through the same stops on the way, in the same order and for the same stays.
    internal fun sameStops(a: List<Transit.Place>, b: List<Transit.Place>): Boolean = a.size == b.size && a.indices.all { i ->
        a[i].stayMin == b[i].stayMin && uk.noammm.kav.ui.metres(a[i].lat, a[i].lon, b[i].lat, b[i].lon) <= SAME_STOP_M
    }

    // The same spot, give or take rounding.
    private const val SAME_STOP_M = 10.0

    // A route an extension gives back, for a trip from one place to another through these stops on the way: null unless it
    // was planned through those same stops and starts and ends there. The stops keep the names the rider sees.
    internal fun fitting(k: Kept, from: Pair<Double, Double>?, to: Pair<Double, Double>?, stops: List<Transit.Place>): Kept? {
        val legs = k.route.legs
        if (!sameStops(k.stops, stops) || legs.count { it.visit != null } != stops.size) return null
        fun near(a: Pair<Double, Double>?, b: Pair<Double, Double>?) =
            a == null || b == null || uk.noammm.kav.ui.metres(a.first, a.second, b.first, b.second) <= SAME_PLACE_M
        if (!near(startOf(k.route, k.resolved), from) || !near(endOf(k.route, k.resolved), to)) return null
        if (stops.isEmpty()) return k
        var n = 0
        val named = legs.map { l -> l.visit?.let { v -> l.copy(visit = v.copy(place = stops[n++].name)) } ?: l }
        return Kept(k.route.with(legs = named), k.resolved, k.at, k.stops)
    }

    // How far from where the trip goes on, or ends, a route may start or end and still be for that trip: the other side of a
    // station or a junction.
    private const val SAME_PLACE_M = 500.0

    // Where a route starts and ends, as far as it says.
    private fun startOf(t: Transit.Itinerary, r: Transit.Resolved) =
        t.legs.firstNotNullOfOrNull { it.shape.firstOrNull() ?: r.stop(it.fromStop)?.point }
    private fun endOf(t: Transit.Itinerary, r: Transit.Resolved) =
        t.legs.asReversed().firstNotNullOfOrNull { it.shape.lastOrNull() ?: r.stop(it.toStop)?.point }

    private val ALL_MODES = listOf(0, 1, 2, 3, 4, 5, 6, 7)

    // Kav.plan: null when Kav's planner can't be reached; no routes when it found none.
    fun plan(identity: String, q: Query): JSONObject? {
        val at = KavPlan.plannerOf(KavPlan.source) ?: return null
        if (q.starts.isNotEmpty()) return planFrom(identity, q, at)
        val planned = try {
            KavPlan.plan(q.from, q.to, q.atS * 1000, when (q.way) { 'a' -> Transit.TIME_ARRIVAL; 'l' -> Transit.TIME_LAST; else -> Transit.TIME_DEPARTURE }, q.modes, false,
                q.stops, at, q.settings)
        } catch (e: Transit.PlannerRefusal) {
            return JSONObject().put("routes", JSONArray())
        } catch (e: KavPlan.NoTimetable) {
            return JSONObject().put("routes", JSONArray())
        } catch (e: java.io.IOException) {
            return null
        }
        return answer(identity, planned.plan.laidOut().filterNot(planned.plan::isTaxiCard), planned.resolved, System.currentTimeMillis() / 1000, q.stops)
    }

    // From several places at once: each place's best route, with "start" its place's index in starts. A place with none
    // has no route. null when the server can't be reached, or is from before it.
    private fun planFrom(identity: String, q: Query, at: String): JSONObject? {
        val planned = try {
            KavPlan.planFrom(q.starts, q.to, q.atS, q.way, q.modes, at, q.settings, q.stops)
        } catch (e: java.io.IOException) {
            return null
        } catch (e: org.json.JSONException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null
        }
        val now = System.currentTimeMillis() / 1000
        return JSONObject().put("routes", JSONArray(planned.flatMapIndexed { i, p ->
            p?.plan?.laidOut()?.filterNot(p.plan::isTaxiCard).orEmpty().take(1).map { route ->
                Pipeline.routeJson(route, p!!.resolved).put("ref", keep(identity, route, p.resolved, now, q.stops)).put("start", i)
            }
        }))
    }

    internal fun answer(identity: String, routes: List<Transit.Itinerary>, r: Transit.Resolved, now: Long, stops: List<Transit.Place> = emptyList()): JSONObject =
        JSONObject().put("routes", JSONArray(routes.map { Pipeline.routeJson(it, r).put("ref", keep(identity, it, r, now, stops)) }))

    // A route given back: its walks before its first ride from start, at the times walks gives them. Null when it can't
    // be laid out so: no ride, something other than walking or waiting before it, walks that don't match, a start before
    // now, or walks that don't reach the ride by when it leaves (its live time when Kav has one).
    internal fun laidOut(k: Kept, start: Long?, walks: List<Long>?, nowS: Long): Transit.Itinerary? {
        val legs = k.route.legs.toMutableList()
        val first = legs.indexOfFirst { it.kind == Transit.LegKind.RIDE }
        if (first < 0) return null
        // Through a stop on the way before its first ride: only as it was planned, as nothing says how the stay would move.
        if (start == null && walks == null && (0 until first).any { legs[it].visit != null }) return k.route.takeIf { it.dep >= nowS - 60 }
        if ((0 until first).any { (legs[it].kind != Transit.LegKind.WALK && legs[it].kind != Transit.LegKind.WAIT) || legs[it].visit != null }) return null
        val access = (0 until first).filter { legs[it].kind == Transit.LegKind.WALK }
        if (walks != null && (walks.size != access.size || walks.any { it !in 0..DAY_S })) return null
        fun walkS(j: Int): Long = walks?.get(access.indexOf(j)) ?: (legs[j].arr - legs[j].dep).coerceAtLeast(0)
        val at0 = start ?: k.route.dep
        val boards = Pipeline.liveDep(legs[first], k.resolved) ?: legs[first].dep
        if (at0 < nowS - 60 || access.sumOf(::walkS) > boards - at0) return null
        Pipeline.place(legs, 0, first, at0, legs[first].dep, ::walkS)
        return k.route.with(legs = legs, dep = legs.first().dep, tags = k.route.tags - KavPlan.LIKELY_MISSED)
    }

    // No walk to a ride is longer than a day.
    private const val DAY_S = 86_400L

    // An extension's answer read: its routes laid out, at most MOST_ADDED, and the details they need. Only routes for the
    // search asked (fitting): one that skips a stop the rider asked for, or goes elsewhere, is left out. Null for one Kav
    // can't read.
    internal fun read(
        identity: String, text: String, nowS: Long, from: Pair<Double, Double>? = null, to: Pair<Double, Double>? = null,
        stops: List<Transit.Place> = emptyList(),
    ): List<Kept>? = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val car = o.optJSONObject("car")
            if (car == null) kept(identity, o.optString("ref"), nowS)?.let { fitting(it, from, to, stops) }?.let { given(it, o, nowS) }
            else carFirst(identity, car, from, nowS)?.let { leg ->
                kept(identity, o.optString("ref"), nowS)?.let { fitting(it, leg.shape.last(), to, stops) }
                    ?.let { given(it, o, nowS, leg) }
            }
        }.take(MOST_ADDED)
    }.getOrNull()

    // A kept route laid out by an answer's start and walks; null when it can't be laid out so.
    internal fun given(k: Kept, o: JSONObject, nowS: Long, car: Transit.Leg? = null): Kept? {
        val start = if (o.has("start") && !o.isNull("start")) o.getLong("start") else null
        val walks = o.optJSONArray("walks")?.let { w -> (0 until w.length()).map { w.getLong(it) } }
        if (car == null) return laidOut(k, start, walks, nowS)?.let { Kept(it, k.resolved, k.at, k.stops) }
        // After a car: no sooner than it lets the rider out, and through no stop on the way before its first ride, as the
        // car would have to stop there.
        if (start != null && start < car.arr) return null
        val first = k.route.legs.indexOfFirst { it.kind == Transit.LegKind.RIDE }
        if (first < 0 || (0 until first).any { k.route.legs[it].visit != null }) return null
        val laid = laidOut(k, start ?: car.arr, walks, nowS) ?: return null
        return Kept(laid.with(legs = listOf(car) + laid.legs, dep = car.dep), k.resolved, k.at, k.stops)
    }

    // A car ride an extension's answer starts a route with ("car"), from where the search starts; null when it isn't right:
    // no road, a road that doesn't start there, times that aren't, or one that has left already.
    internal fun carFirst(identity: String, o: JSONObject, from: Pair<Double, Double>?, nowS: Long): Transit.Leg? {
        val road = o.optString("shape").takeIf { it.length <= ROAD_MOST } ?: return null
        val shape = runCatching { uk.noammm.kav.data.KavLive.decodePolyline(road) }.getOrNull()
            ?.filter { it.first in -90.0..90.0 && it.second in -180.0..180.0 } ?: return null
        val dep = o.optLong("dep"); val arr = o.optLong("arr")
        if (shape.size < 2 || dep < nowS - 60 || arr <= dep || arr - dep > DAY_S) return null
        if (from != null && uk.noammm.kav.ui.metres(from.first, from.second, shape[0].first, shape[0].second) > SAME_PLACE_M) return null
        val name = uk.noammm.kav.ext.Names.clean(o.optString("name")).take(NAME_MOST)
        return Transit.Leg(Transit.LegKind.CAR, dep = dep, arr = arr, meters = uk.noammm.kav.ui.pathLength(shape).toInt(), shape = shape,
            car = Transit.Car(identity, name))
    }

    // How much of a car ride's place name is kept, and the longest road taken (in characters of its polyline).
    private const val NAME_MOST = 64
    private const val ROAD_MOST = 100_000

    // Whether any extension switched on would add routes: only then is the question put together. stops: the search has stops
    // on the way.
    fun wanted(stops: Boolean): Boolean = holders(stops).isNotEmpty()

    // Of those that provide it, the extensions switched on, the one switched on last first; with stops on the way, only
    // those that know of them.
    private fun holders(stops: Boolean): List<String> {
        val on = Hooks.offered(ADD).filter { !stops || it.second.stops }.map { it.first.identity }.toSet()
        return Native.providing(ADD).filter { it.first in on }.sortedByDescending { it.second }.map { it.first }
    }

    class Added(val routes: List<Transit.Itinerary>, val resolved: Transit.Resolved)

    // Each extension that adds routes asked, all at once, within ASK_MS; their routes, in that order, and what they need of
    // the timetable and live times beside r. Null when none adds one. Network: off the main thread.
    fun ask(
        reason: String, q: Query, nowS: Long, routes: List<Transit.Itinerary>, r: Transit.Resolved, trip: JSONObject? = null,
    ): Added? {
        val who = holders(q.stops.isNotEmpty())
        if (who.isEmpty()) return null
        val asked = JSONObject()
            .put("query", JSONObject().put("from", JSONArray().put(q.from.first).put(q.from.second))
                .put("to", JSONArray().put(q.to.first).put(q.to.second)).put("at", q.atS).put("way", q.way.toString()).put("now", nowS)
                .put("settings", q.settings.letters).put("modes", JSONArray(q.modes)).put("stops", stopsJson(q.stops)).put("reason", reason))
            .put("routes", JSONArray(routes.map { Pipeline.routeJson(it, r) }))
            .apply { if (trip != null) put("trip", trip) }
            .toString()
        val answers = arrayOfNulls<List<Kept>>(who.size)
        who.mapIndexed { n, id ->
            Thread({ answers[n] = Native.hook(id, ADD, asked, ASK_MS)?.getOrNull()?.let { read(id, it, nowS, q.from, q.to, q.stops) } }, "kav-results-add").apply { isDaemon = true; start() }
        }.forEach { it.join(ASK_MS + 1_000) }
        val all = answers.filterNotNull().flatten()
        if (all.isEmpty()) return null
        return Added(all.map { it.route }, all.fold(r) { a, k -> merged(a, k.resolved) })
    }

    // Kav.switchTrip: {"ref", "after", "dep", "arr", "start", "walks", "off"}. The trip under way goes on with the route, from where
    // its ride at leg index after ends: the legs up to that ride kept, the route after them, as Kav's own New route from here
    // does. With start or walks, the route is laid out by them first, as for results.add.
    // dep and arr are the trip's own as trip events give them, so a trip changed since is left as it is. False when it
    // wasn't switched: no such route of this extension's, no trip under way or another one, a ride the rider is past, a
    // route for another trip (from or to elsewhere, or through other stops on the way than the ones still ahead), one whose
    // first ride the rider can't make from there, or Kav's screen isn't running.
    fun switchTrip(identity: String, o: JSONObject, nowS: Long): Boolean {
        if (o.has("car")) return switchCar(identity, o, nowS)
        val k = kept(identity, o.optString("ref"), nowS)?.let { if (o.has("start") || o.has("walks")) given(it, o, nowS) else it }
            ?: return false
        val (journey, step) = uk.noammm.kav.TripBridge.journey?.invoke() ?: return false
        val fix = uk.noammm.kav.TripBridge.fixNow?.invoke()
        // With "off", the ride is left at that earlier stop of it, and the route goes on from there.
        val off = if (o.isNull("off")) null else o.getString("off")
        val from = if (off == null) journey else gettingOffAt(journey, step, o.optInt("after", -1), off, fix, nowS) ?: return false
        val (next, at) = switched(from, step, k, o.optInt("after", -1), o.optLong("dep"), o.optLong("arr"), fix, nowS) ?: return false
        // The trip as it was kept, not the copy with the shorter ride, opens the journey it became.
        val kept = if (off == null) next else next.copy(before = journey.before + journey.trip)
        return onMain { uk.noammm.kav.TripBridge.switchTo?.invoke(journey, kept, at) == true }
    }

    // From a car ride, the rider in it: the car going on to another place ("car", as results.add's, from where the rider
    // is now to where the route starts), then the route. The car ride keeps its own start and time.
    private fun switchCar(identity: String, o: JSONObject, nowS: Long): Boolean {
        val (journey, step) = uk.noammm.kav.TripBridge.journey?.invoke() ?: return false
        val fix = uk.noammm.kav.TripBridge.fixNow?.invoke()?.takeIf { it.isFresh(nowS) }
        val (next, at) = carSwitched(identity, journey, step, o, fix, nowS) ?: return false
        return onMain { uk.noammm.kav.TripBridge.switchTo?.invoke(journey, next, at) == true }
    }

    internal fun carSwitched(
        identity: String, journey: uk.noammm.kav.ActiveJourney, step: Int, o: JSONObject, fix: uk.noammm.kav.ui.Fix?, nowS: Long,
    ): Pair<uk.noammm.kav.ActiveJourney, Int>? {
        val trip = journey.cutTrip()
        if (trip.dep != o.optLong("dep") || trip.arr != o.optLong("arr")) return null
        val after = o.optInt("after", -1)
        val was = trip.legs.getOrNull(after)?.takeIf { it.kind == Transit.LegKind.CAR } ?: return null
        // Only while the rider is in that car, or about to set out in it.
        val steps = journey.steps()
        val now = steps.getOrNull(step)
        if (!(now is uk.noammm.kav.ui.Step.Car && now.legIndex == after) && !(now is uk.noammm.kav.ui.Step.Start && step + 1 < steps.size &&
                (steps[step + 1] as? uk.noammm.kav.ui.Step.Car)?.legIndex == after)) return null
        // The new road starts where the rider is, or where the car ride did without a fresh fix.
        val here = fix?.let { it.lat to it.lon } ?: was.shape.firstOrNull() ?: return null
        val car = carFirst(identity, o.getJSONObject("car"), here, nowS) ?: return null
        val visits = trip.legs.count { it.visit != null }
        if (visits > 0) return null
        val k = kept(identity, o.optString("ref"), nowS)?.let { fitting(it, car.shape.last(), endOf(trip, journey.resolved), emptyList()) }
            ?.let { given(it, o, nowS, car) } ?: return null
        val going = k.route.with(legs = listOf(uk.noammm.kav.ui.carGoingOn(was, car, here)) + k.route.legs.drop(1), dep = was.dep)
        val from = uk.noammm.kav.ui.ReplanFrom(here, 0, after, after)
        val next = uk.noammm.kav.ui.switched(journey, from, going, k.resolved, journey.stopovers)
        return next to uk.noammm.kav.ui.stepAfterSwitch(next, from, step)
    }

    internal fun switched(
        journey: uk.noammm.kav.ActiveJourney, step: Int, given: Kept, after: Int, dep: Long, arr: Long,
        fix: uk.noammm.kav.ui.Fix? = null, nowS: Long = 0,
    ): Pair<uk.noammm.kav.ActiveJourney, Int>? {
        // The trip as its events tell it, with a destination changed on the way.
        val trip = journey.cutTrip()
        if (trip.dep != dep || trip.arr != arr) return null
        val ride = trip.legs.getOrNull(after)?.takeIf { it.kind == Transit.LegKind.RIDE } ?: return null
        val steps = journey.steps()
        // Past that ride already (on a walk or ride after it, or there): the rider isn't where the route starts.
        fun leg(s: uk.noammm.kav.ui.Step): Int = when (s) {
            is uk.noammm.kav.ui.Step.Walk -> if (!s.legs.isEmpty()) s.legs.first else trip.legs.indexOf(s.leg)
            is uk.noammm.kav.ui.Step.Arrive -> trip.legs.size
            else -> TripEvents.legIndex(s, trip)
        }
        if (steps.take(step + 1).any { leg(it) > after }) return null
        val at = ride.shape.lastOrNull() ?: journey.resolved.stop(ride.toStop)?.point ?: return null
        // The stops on the way still ahead, as New route from here counts them: the route must go through those, as the rider
        // set them, or the trip would lose one. The ones already passed stay the trip's. A trip whose list doesn't match its
        // legs is left as it is.
        val done = trip.legs.take(after + 1).count { it.visit != null }
        val visits = trip.legs.count { it.visit != null }
        if (if (journey.cut == null) journey.stopovers.size != visits else journey.stopovers.size < visits) return null
        val ahead = journey.stopovers.take(visits).drop(done)
        val k = fitting(given, at, endOf(trip, journey.resolved), ahead) ?: return null
        if (!makes(journey, steps, step, after, k, fix, nowS)) return null
        val from = uk.noammm.kav.ui.ReplanFrom(at, k.route.dep.coerceAtLeast(1), after + 1, after + 1)
        val next = uk.noammm.kav.ui.switched(journey, from, k.route, k.resolved, journey.stopovers.take(done) + ahead)
        return next to uk.noammm.kav.ui.stepAfterSwitch(next, from, step)
    }

    // Whether the rider can still make the route's first ride from where the trip's ride at leg index after ends, by Kav's
    // estimate of getting there now and the route's own walks: as Kav judges a change (CHANGE_LATE_S), so it never goes on
    // with a route it would at once warn about. False for a route with no ride.
    private fun makes(
        journey: uk.noammm.kav.ActiveJourney, steps: List<uk.noammm.kav.ui.Step>, step: Int, after: Int, k: Kept, fix: uk.noammm.kav.ui.Fix?, nowS: Long,
    ): Boolean {
        val first = k.route.legs.firstOrNull { it.kind == Transit.LegKind.RIDE } ?: return false
        val before = k.route.legs.takeWhile { it !== first }.filter { it.kind != Transit.LegKind.WAIT }.sumOf { (it.arr - it.dep).coerceAtLeast(0) }
        val riding = steps.firstOrNull { it is uk.noammm.kav.ui.Step.Ride && it.legIndex == after } ?: return false
        val there = TripEvents.alightAt(riding, journey, fix.takeIf { steps.getOrNull(step) === riding }, nowS) ?: return false
        val leaves = Pipeline.liveDep(first, k.resolved) ?: first.dep
        return leaves + uk.noammm.kav.ui.CHANGE_LATE_S >= maxOf(there, nowS) + before
    }

    private fun onMain(run: () -> Boolean): Boolean {
        val main = android.os.Looper.getMainLooper()
        if (android.os.Looper.myLooper() == main) return run()
        val done = java.util.concurrent.CountDownLatch(1)
        var ok = false
        android.os.Handler(main).post { ok = runCatching(run).getOrDefault(false); done.countDown() }
        return done.await(3, java.util.concurrent.TimeUnit.SECONDS) && ok
    }

    // The trip with its ride at leg index after left at an earlier stop of it, off ("il.mot/gtfs/stop/<code>"), as Kav's
    // own change of destination to a stop along the ride shortens it (cutAt); the legs after it stay, for switched() to
    // put the route in their place. Null when that stop isn't on the line the rider is on before the ride's own last stop,
    // is its first, or the ride gets there in less than OFF_AHEAD_S by Kav's estimate now (aboard, by where the rider is):
    // too late to tell the rider and for them to ask the bus to stop.
    internal fun gettingOffAt(
        journey: uk.noammm.kav.ActiveJourney, step: Int, after: Int, off: String, fix: uk.noammm.kav.ui.Fix?, nowS: Long,
    ): uk.noammm.kav.ActiveJourney? {
        val trip = journey.cutTrip()
        val r = journey.resolved
        val ride = trip.legs.getOrNull(after)?.takeIf { it.kind == Transit.LegKind.RIDE } ?: return null
        val pick = journey.chosen[after] ?: 0
        val on = uk.noammm.kav.ui.boardingChoice(ride, null, pick).first
        val i = on.stops.indexOfFirst { Pipeline.stopRef(it, r) == off }
        if (i < 1 || i >= on.stops.lastIndex) return null
        val aboard = journey.steps().getOrNull(step).let { it is uk.noammm.kav.ui.Step.Ride && TripEvents.legIndex(it, trip) == after }
        val live = fix?.takeIf { aboard && it.isFresh(nowS) }
        val bus = if (aboard) uk.noammm.kav.ui.riderTrip(on, r, live, nowS) else on.tripId
        val there = uk.noammm.kav.ui.rideTimes(on, r, bus, r.stops, live, nowS).getOrNull(i)?.utc ?: return null
        if (there - nowS < OFF_AHEAD_S) return null
        // As Kav's own change of destination does: the line the rider is on ends there, standing for the ride when only it
        // stops there.
        val cut = ride.cutAt(on.stops[i], r)
        val line = uk.noammm.kav.ui.boardingChoice(cut, null, pick).first
        if (line.toStop != on.stops[i]) return null
        val leg = if (cut.toStop == on.stops[i]) cut else line.copy(alternatives = cut.alternatives)
        return journey.copy(trip = trip.with(legs = trip.legs.toMutableList().also { it[after] = leg }),
            stopovers = journey.stopovers.take(trip.legs.count { it.visit != null }), cut = null)
    }

    // How long before the bus gets to the stop the rider is to get off at instead it may still be asked for: time to see it
    // and press the stop button. Aboard, Kav knows where the bus is from the rider's own phone.
    private const val OFF_AHEAD_S = 60L

    // Two searches' details as one: the second's live times over the first's.
    internal fun merged(a: Transit.Resolved, b: Transit.Resolved) = Transit.Resolved(a.lines + b.lines, a.stops + b.stops,
        a.routeTypes + b.routeTypes, a.live + b.live, a.shapes + b.shapes, a.pollSecs, a.patterns + b.patterns, a.delays + b.delays)
}
