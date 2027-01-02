package uk.noammm.kav.ext

import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.data.Transit
import uk.noammm.kav.followsBus
import uk.noammm.kav.journeyArrival
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.isFresh
import java.io.File
import uk.noammm.kav.ui.steps
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.endLabel

// The rider's trips, for an extension only once the rider allows it, each on the extension's page and off until then:
// "trips.history", the trips Kav's Recent trips list has (Kav.trips), and "trips.follow", the trip the rider follows as
// it starts, moves from step to step and ends (Kav.onTrip, TripEvents). A package declares each as a contribution, and
// its page in Settings › Extensions lists it, so the rider knows before allowing it.
object TripAccess {
    const val HISTORY = "trips.history"
    const val FOLLOW = "trips.follow"
    val CAPABILITIES = listOf(HISTORY, FOLLOW)

    // -- The rider's switches: "<identity>|<capability>", in their own file ----------------------------------------------

    @Volatile private var file: File? = null
    @Volatile var allowed: Set<String> = emptySet()
        private set

    fun open(dir: File) {
        file = File(dir, "trips.json")
        allowed = runCatching { JSONObject(file!!.readText()).optJSONArray("allowed")?.strings()?.toSet() }.getOrNull().orEmpty()
    }

    fun allows(identity: String, capability: String) = "$identity|$capability" in allowed

    @Synchronized fun set(dir: File, identity: String, capability: String, on: Boolean) {
        val key = "$identity|$capability"
        // No longer allowed to follow trips: told the trip under way has ended for it, while it still may be told.
        if (!on && capability == FOLLOW && key in allowed) runCatching { notAllowed(identity) }
        allowed = if (on) allowed + key else allowed - key
        save(dir)
        // Its home screen widgets may show what it reads.
        Widgets.refresh(identity)
    }

    // The trip under way told once more to an extension the rider stops allowing to follow it, as an "end" with reason
    // "not allowed", so it lets go of what it showed for it. The same trip it was told, nothing new.
    private fun notAllowed(identity: String) {
        val (j, step) = uk.noammm.kav.TripBridge.journey?.invoke() ?: return
        val shown = uk.noammm.kav.TripBridge.shown?.invoke() ?: -1
        val fix = uk.noammm.kav.TripBridge.fixNow?.invoke()
        Native.tripEvent(TripEvents.json("end", j, step, j.steps(), reason = "not allowed", shown = shown, fix = fix).toString(), only = identity)
    }

    // Everything allowed to one extension, forgotten (it was uninstalled). Nothing written when it had nothing.
    @Synchronized fun drop(dir: File, identity: String) {
        val mine = allowed.filter { it.substringBeforeLast('|') == identity }
        if (mine.isEmpty()) return
        allowed = allowed - mine.toSet()
        save(dir)
    }

    private fun save(dir: File) {
        val f = file ?: File(dir, "trips.json").also { file = it }
        Files.replace(f, JSONObject().put("allowed", JSONArray(allowed.sorted())).toString().toByteArray())
    }

    internal fun forget() { allowed = emptySet(); file = null }

    // -- What an extension is told ----------------------------------------------------------------------------------------

    // The Recent trips list, newest first, as Kav.trips gives it. A trip from where the rider was is saved with a
    // placeholder start (DirectionsOnline): its from is null, as Kav.trips says.
    fun history(trips: List<RecentTrip>): JSONArray = JSONArray(trips.map { t ->
        val from = t.from?.takeUnless { it.name in uk.noammm.kav.ui.SAVED_STARTS }
        JSONObject().put("from", from?.let(::place) ?: JSONObject.NULL).put("to", place(t.to))
            .put("stopovers", JSONArray(t.stopovers.map(::place))).put("at", t.at / 1000)
            .put("planner", t.planner.takeIf { it.isNotEmpty() }?.let { "ext:$it" }.orEmpty())
    })

    private fun place(p: Transit.Place): JSONObject =
        JSONObject().put("name", p.name).put("detail", p.detail).put("lat", p.lat).put("lon", p.lon)
}

// The trip the rider follows, told to the extensions the rider allows (TripAccess.FOLLOW) as it changes: MainActivity
// passes each change of the journey and its step (seen), and a listener set during a trip is told it at once (catchUp).
object TripEvents {
    // A followed trip as far as its events go: the trip itself (a new one on the way is a replan), its step, the
    // index of its last step (Arrive), so an end there is an arrival, and the step card navigation shows (-1 while
    // navigation isn't open). The rider can swipe to another card than the trip's step to look at it. Its destination
    // changed on the way (cut) is a new trip on the way too.
    class Seen(val trip: Transit.Itinerary, val step: Int, val last: Int, val shown: Int = -1, val cut: uk.noammm.kav.DestCut? = null)

    // The events between what was seen and what is now, in order.
    internal fun changes(was: Seen?, now: Seen?): List<String> = when {
        was == null && now == null -> emptyList()
        was == null -> listOf("start")
        now == null -> listOf("end")
        was.trip.first !== now.trip.first || was.cut != now.cut -> listOf("replan")
        was.step != now.step -> listOf("step")
        was.shown != now.shown -> listOf("shown")
        else -> emptyList()
    }

    // An end at the trip's last step is an arrival; any other, the rider ending it. A bus followed from its stop takes the
    // rider nowhere, so it never ends as one.
    internal fun reason(was: Seen) = if (was.step >= was.last && !was.trip.followsBus) "arrived" else "ended"

    // An event as Kav.onTrip tells it: the trip in the shape slots and parts get it (Slots.trip), its places' names, the
    // step the rider is on (with when they get off its ride, alightAt) and the one navigation shows, every step of the
    // trip (stepList), and when it gets there as Kav estimates it now (eta, seconds since 1970, the trip notification's
    // "Arrive").
    internal fun json(
        event: String, j: ActiveJourney, step: Int, steps: List<Step>, reason: String? = null, shown: Int = -1,
        fix: Fix? = null, now: Long = System.currentTimeMillis() / 1000,
    ): JSONObject {
        val r = j.resolved
        val s = steps.getOrNull(step)
        val by = j.asItGoes(steps, step, now)
        val leg = legOf(s, by.chosen)
        val stepJson = JSONObject().put("index", step).put("count", steps.size).put("kind", kind(s))
            .put("leg", leg?.let { Pipeline.legJson(it, r) } ?: JSONObject.NULL).put("legIndex", legIndex(s, j.trip))
            .put("alightAt", alightAt(s, by, fix, now) ?: JSONObject.NULL).put("shown", shown)
            .put("reachAt", reachAt(s, fix, now) ?: JSONObject.NULL).put("boardAt", boardAt(s, j, now) ?: JSONObject.NULL)
        return JSONObject().put("event", event).put("trip", Slots.trip(j.cutTrip(), r)).put("from", j.fromLabel).put("to", j.endLabel())
            .put("step", stepJson).put("steps", stepList(by, steps)).put("eta", journeyArrival(j, steps, step, fix, now))
            .put("stops", stopsOf(j))
            .apply { if (reason != null) put("reason", reason) }
    }

    // The journey by the line it goes by now (goesBy), as "eta" does: the one the rider chose, or with none the marked one.
    internal fun ActiveJourney.asItGoes(steps: List<Step>, step: Int, now: Long): ActiveJourney =
        copy(chosen = uk.noammm.kav.goesBy(steps, step, resolved, chosen, now, uk.noammm.kav.TripService.goneNow))

    // When the ride of the step, the one the rider is on or waits for, gets to the stop they get off at, as Kav
    // estimates it now: as planFailure() counts it for its warning that a change won't work. Aboard, by the bus the
    // rider is on and where they are on its road; waiting, by the ride's live times. null for any other step.
    internal fun alightAt(s: Step?, j: ActiveJourney, fix: Fix?, now: Long): Long? {
        if (s is Step.Car) return uk.noammm.kav.ui.carOffAt(s.leg, fix?.takeIf { it.isFresh(now) }, now)
        if (s !is Step.Ride && s !is Step.Wait) return null
        val ride = legOf(s, j.chosen) ?: return null
        val r = j.resolved
        val live = fix?.takeIf { s is Step.Ride && it.isFresh(now) }
        val trip = if (s is Step.Ride) uk.noammm.kav.ui.riderTrip(ride, r, live, now) else ride.tripId
        return uk.noammm.kav.ui.rideTimes(ride, r, trip, r.stops, live, now).lastOrNull()?.utc ?: r.alightAt(ride)
    }

    // What was last told, with its trip and step, so "eta" is told only as Kav's estimate of the arrival moves to
    // another minute, "alight" as its estimate of getting off the step's ride does, and "reach" as its estimate of
    // getting to the end of the walk, or the time its bus leaves, does.
    private class Told(val trip: Transit.Itinerary, val step: Int, val eta: Long, val alight: Long?, val reach: Long?, val board: Long?)
    private var told: Told? = null

    // Kav working out the trip's arrival again (the trip service, every few seconds, with Kav in the background too):
    // an "eta" event when it moved to another minute, an "alight" event when getting off the step's ride did, and a
    // "reach" event when getting to the end of the walk or its bus leaving did (in that order when more did). A trip just
    // started or planned again on the way, or a step just begun, was told them with that event.
    fun arrival(j: ActiveJourney, step: Int, fix: Fix?) {
        if (!Native.listensToTrips()) return
        val steps = j.steps()
        val now = System.currentTimeMillis() / 1000
        val eta = journeyArrival(j, steps, step, fix, now)
        val alight = alightAt(steps.getOrNull(step), j.asItGoes(steps, step, now), fix, now)
        val reach = reachAt(steps.getOrNull(step), fix, now)
        val board = boardAt(steps.getOrNull(step), j, now)
        val was = synchronized(this) { told.also { told = Told(j.trip, step, eta, alight, reach, board) } }
        if (was == null || was.trip !== j.trip || was.step != step) return
        val events = listOfNotNull("eta".takeIf { was.eta / 60 != eta / 60 }, "alight".takeIf { was.alight?.div(60) != alight?.div(60) },
            "reach".takeIf { was.reach?.div(60) != reach?.div(60) || was.board?.div(60) != board?.div(60) })
        if (events.isEmpty()) return
        val shown = uk.noammm.kav.TripBridge.shown?.invoke() ?: -1
        val e = json(events.first(), j, step, steps, shown = shown, fix = fix, now = now)
        Native.tripEvent(*events.map { e.put("event", it).toString() }.toTypedArray())
    }

    // A trip the trip service moved on to another step with Kav's screen gone, when nothing sees it move (changes).
    fun moved(j: ActiveJourney, step: Int, fix: Fix?) {
        if (!Native.listensToTrips()) return
        Native.tripEvent(json("step", j, step, j.steps(), fix = fix).toString())
    }

    // A trip the trip service ended with Kav's screen gone, when nothing sees it go (changes).
    fun ended(j: ActiveJourney, step: Int, fix: Fix?) {
        if (!Native.listensToTrips()) return
        val steps = j.steps()
        Native.tripEvent(json("end", j, step, steps, reason(Seen(j.trip, step, steps.lastIndex)), fix = fix).toString())
    }

    // Each step of the trip, in navigation's order, so an extension knows what every one is: its kind, the index of its
    // leg in trip.legs (-1 for none), the line a wait or ride is for (the one the rider chose there), and the place it's
    // about: where it starts, the stop walked to, the stop boarded at, the stop got off at, or where the trip ends.
    internal fun stepList(j: ActiveJourney, steps: List<Step>): JSONArray = JSONArray(steps.map { s ->
        val r = j.resolved
        val leg = legOf(s, j.chosen)
        val line = if (s is Step.Wait || s is Step.Ride) leg?.let { uk.noammm.kav.numberOf(it, uk.noammm.kav.trainOf(it), r).ifBlank { null } } else null
        val place = when (s) {
            is Step.Start -> s.label
            is Step.Walk -> r.stop(s.toStop)?.shown() ?: s.toName
            is Step.Wait -> leg?.let { r.stop(it.fromStop)?.shown() }
            is Step.Ride, is Step.Taxi, is Step.Cycle -> leg?.let { r.stop(it.toStop)?.shown() }
            is Step.Car -> s.leg.car?.place?.ifBlank { null }
            is Step.Arrive -> s.label
        }
        JSONObject().put("kind", kind(s)).put("legIndex", legIndex(s, j.trip))
            .put("line", line ?: JSONObject.NULL).put("place", place ?: JSONObject.NULL)
    })

    // A step's leg's index in trip.legs, -1 for a step with none of its own (a walk is made of one or more walks).
    internal fun legIndex(s: Step?, trip: Transit.Itinerary): Int = when (s) {
        is Step.Wait -> s.legIndex
        is Step.Ride -> s.legIndex
        is Step.Taxi -> trip.legs.indexOf(s.leg)
        is Step.Cycle -> trip.legs.indexOf(s.leg)
        is Step.Car -> s.legIndex
        else -> -1
    }

    // A step's leg, a wait's and a ride's the bus the rider chose there.
    internal fun legOf(s: Step?, chosen: Map<Int, Int>): Transit.Leg? = when (s) {
        is Step.Wait -> uk.noammm.kav.ui.boardingChoice(s.ride, s.wait, chosen[s.legIndex] ?: 0).first
        is Step.Ride -> uk.noammm.kav.ui.boardingChoice(s.ride, s.wait, chosen[s.legIndex] ?: 0).first
        is Step.Walk -> s.leg
        is Step.Taxi -> s.leg
        is Step.Cycle -> s.leg
        is Step.Car -> s.leg
        else -> null
    }

    internal fun kind(s: Step?): String = when (s) {
        is Step.Start -> "start"
        is Step.Walk -> "walk"
        is Step.Wait -> "wait"
        is Step.Ride -> "ride"
        is Step.Taxi -> "taxi"
        is Step.Cycle -> "cycle"
        is Step.Car -> "car"
        is Step.Arrive -> "arrive"
        null -> "none"
    }

    // When the rider gets to the end of the walk they are on (the stop they walk to, or where the trip ends), as Kav
    // estimates it now: at the plan's pace over what is left of the walk, by where they are (all of it with no fresh
    // fix), as its warning that a ride can't be made counts it (walkEnds()). null for any other step.
    internal fun reachAt(s: Step?, fix: Fix?, now: Long): Long? =
        (s as? Step.Walk)?.let { uk.noammm.kav.ui.walkEnds(it.leg, fix?.takeIf { f -> f.isFresh(now) }, now) }

    // When the bus the rider walks to, or waits for, leaves its stop, by its live time when Kav has one: the one the
    // notification counts to (nextWaited). null for any other step, a walk with no ride after it, and a bus canceled at the stop.
    internal fun boardAt(s: Step?, j: ActiveJourney, now: Long): Long? {
        val (first, firstWait, leg) = when (s) {
            is Step.Walk -> Triple(s.toRide ?: return null, s.toWait, s.toLeg)
            is Step.Wait -> Triple(s.ride, s.wait, s.legIndex)
            else -> return null
        }
        val (ride, wait) = uk.noammm.kav.ui.boardingChoice(first, firstWait, j.chosen[leg] ?: 0)
        val d = uk.noammm.kav.nextWaited(ride, wait, j.resolved, now, uk.noammm.kav.TripService.goneNow,
            Transit.boardingOptions(first, firstWait), leg in j.chosen, s is Step.Walk)
        return if (d.status == 3) null else d.timeUtc
    }

    // A listener set while a trip is under way: told it at once, as its start.
    fun catchUp(identity: String) {
        val (j, step) = uk.noammm.kav.TripBridge.journey?.invoke() ?: return
        val steps = j.steps()
        val shown = uk.noammm.kav.TripBridge.shown?.invoke() ?: -1
        val fix = uk.noammm.kav.TripBridge.fixNow?.invoke()
        Native.tripEvent(json("start", j, step, steps, shown = shown, fix = fix).toString(), only = identity)
    }

    // A trip the trip service goes on with after Android closed Kav and started it again, with Kav's screen gone.
    fun started(j: ActiveJourney, step: Int, fix: Fix?) {
        if (!Native.listensToTrips()) return
        Native.tripEvent(json("start", j, step, j.steps(), fix = fix).toString())
    }

    // The trip's stops on the way, as the rider set them, in order: {"name", "lat", "lon", "stay", "legIndex"}, stay the
    // minutes there (0 to pass by), legIndex the leg in trip.legs that leaves it, so the ones after a ride are the ones
    // still ahead of it. Only those the trip still goes to, when its destination changed on the way.
    internal fun stopsOf(j: ActiveJourney): JSONArray {
        val trip = j.cutTrip()
        val visits = trip.legs.indices.filter { trip.legs[it].visit != null }
        return JSONArray(j.stopovers.take(visits.size).mapIndexed { n, p ->
            JSONObject().put("name", p.name).put("lat", p.lat).put("lon", p.lon).put("stay", p.stayMin).put("legIndex", visits[n])
        })
    }
}
