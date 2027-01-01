package uk.noammm.kav

import androidx.compose.ui.graphics.toArgb
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.OnBoard
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ui.ARRIVED_END_S
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.LEAVE_MARGIN_S
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.arrivedAtEnd
import uk.noammm.kav.ui.bearingAt
import uk.noammm.kav.ui.clockFormat
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.feminine
import uk.noammm.kav.ui.goneTitle
import uk.noammm.kav.ui.legMode
import uk.noammm.kav.ui.metres
import uk.noammm.kav.ui.minsLeft
import uk.noammm.kav.ui.rideName
import uk.noammm.kav.ui.routeTints
import uk.noammm.kav.ui.whenLabel
import kotlin.math.abs

// One bus followed from its stop, with no trip planned (FollowButton): a trip of one step, the wait for that bus
// (OnBoard.follow), so everything that follows a trip follows it too. It goes by that bus alone, never by the line's next
// one, tells the rider once when to be at the stop, and ends by itself once the bus has gone.
internal val Transit.Itinerary.followsBus get() = provider.isEmpty() && guid.startsWith(OnBoard.FOLLOW)

// How long after the bus has gone it still says so, before it ends: longer than one answer without the bus takes to be
// followed by another.
private const val LEFT_END_S = 60L
// How long before its time a bus missing from its stop's live times can have left already.
private const val LEFT_EARLY_S = 120L

// Told this long before the bus comes, or as long as the way to the stop takes: about a second a metre, by a position no
// older than this and no farther than this, past which the rider isn't walking there.
private const val CLOSE_S = 180L
private const val WALK_MOST_M = 1_500.0
private const val WALK_FIX_S = 300L

// The farthest a bus can be from the straight way between two stops and still be placed there.
private const val OFF_WAY_M = 1_500.0
// How many of the stops before the rider's the notification's bar has.
private const val BAR_STOPS = 10

private fun Transit.Itinerary.followed(): Pair<Transit.Leg, Transit.Leg> = legs.first() to rides.first()

private fun listed(trip: Transit.Itinerary, r: Transit.Resolved, now: Long): Transit.Departure? {
    val (wait, ride) = trip.followed()
    return r.departures(ride, wait, now).firstOrNull { it.tripId == ride.tripId }
}

// When the followed bus leaves its stop: its live time there, else the timetable's.
internal fun busDue(trip: Transit.Itinerary, r: Transit.Resolved, now: Long): Transit.Departure =
    listed(trip, r, now) ?: trip.rides.first().let { Transit.Departure(it.tripId, it.dep) }

// Whether the followed bus has gone from its stop: seen past it, off the stop's live times once they had it due
// (Resolved.left) or around its timetabled time, or over a minute past its time. gone: the bus seen leaving without the
// rider (rideGone), by its trip.
internal fun busLeft(trip: Transit.Itinerary, r: Transit.Resolved, now: Long, gone: Long = 0): Boolean {
    val ride = trip.rides.first()
    if (gone == ride.tripId || r.hasLeft(ride) || !r.isTrain(ride) && r.arrival(ride)?.let { Transit.passedStop(it, ride, now) } == true) return true
    val due = listed(trip, r, now) ?: return now >= ride.dep - LEFT_EARLY_S
    return !r.stillDue(ride, due, now)
}

// Whether what is followed is over, and how long it still shows that before it ends by itself.
internal fun tripOver(journey: ActiveJourney, steps: List<Step>, step: Int, now: Long, fix: Fix?, gone: Long): Boolean =
    if (journey.trip.followsBus) busLeft(journey.trip, journey.resolved, now, gone)
    else arrivedAtEnd(steps, step, journey.resolved, journey.chosen, now, fix, journey.cutTrip().arr)

internal fun endsAfter(trip: Transit.Itinerary): Long = if (trip.followsBus) LEFT_END_S else ARRIVED_END_S

// How many stops the followed bus still is away, the rider's own counted, by where it last said it was among the stops
// before it (wait). Null when it isn't known: no place of it, an old one, or one off its way.
internal fun stopsAway(wait: Transit.Leg?, ride: Transit.Leg, r: Transit.Resolved, now: Long): Int? {
    val way = wait?.stops.orEmpty().map { r.stop(it)?.point ?: return null }
    if (way.size < 2) return null
    val bus = (r.arrival(ride)?.takeIf { it.hasLocation } ?: r.boarding[Transit.ArrivalKey(ride.fromStop, ride.tripId)])
        ?.takeIf { it.hasLocation && it.vehicleStatus == 0 && now - it.sampleUtc <= KavLive.STALE_S } ?: return null
    fun off(i: Int): Double {
        val (a, b) = way[i] to way[i + 1]
        return metres(bus.lat, bus.lon, a.first, a.second) + metres(bus.lat, bus.lon, b.first, b.second) - metres(a.first, a.second, b.first, b.second)
    }
    // Where the way comes back past the same stops, the stretch that goes as the bus does.
    fun along(i: Int): Boolean {
        val road = bearingAt(listOf(way[i], way[i + 1]), 0.0) ?: return true
        return abs(((bus.bearing - road) % 360f + 540f) % 360f - 180f) < 90f
    }
    val stretches = way.indices.toList().dropLast(1)
    val at = (stretches.filter { bus.bearing >= 0 && along(it) }.ifEmpty { stretches }).minBy(::off)
    return (way.lastIndex - at).takeIf { off(at) <= OFF_WAY_M }
}

internal fun awayText(stops: Int): String =
    if (stops == 1) T("1 stop away", "במרחק תחנה אחת") else T("$stops stops away", "במרחק $stops תחנות")

// "Following Bus 5", over what Kav shows of it.
internal fun followTitle(trip: Transit.Itinerary, r: Transit.Resolved): String {
    val ride = trip.rides.first()
    val name = rideName(ride, r)
    return T("Following $name", "מעקב אחרי $name")
}

internal fun stopFollowing() = T("Stop following", "הפסקת המעקב")

// The notification of a followed bus: its minutes, how many stops away it is and the stop, with those stops as the bar.
internal fun followNotice(journey: ActiveJourney, now: Long, gone: Long): TripNotice {
    val trip = journey.trip
    val r = journey.resolved
    val (wait, ride) = trip.followed()
    val name = rideName(ride, r)
    val she = feminine(legMode(ride, r))
    val due = busDue(trip, r, now)
    val left = busLeft(trip, r, now, gone)
    val stop = r.stopName(ride.fromStop).orEmpty()
    val away = if (left) null else stopsAway(wait, ride, r, now)
    val tint = routeTints(listOf(ride), r).first().toArgb()
    val total = (wait.stops.size - 1).coerceIn(1, BAR_STOPS)
    val passed = if (left) total else (total - (away ?: total)).coerceAtLeast(0)
    val parts = listOf(passed to TRAVELLED, total - passed to tint).filter { it.first > 0 }
    fun notice(title: String, text: String, chip: String) = TripNotice(title, text, "", chip, parts, passed, Glyph(legMode(ride, r)), tint, place = stop, follows = true)
    if (left) return notice(goneTitle(ride, r), stop, T("Left", if (she) "יצאה" else "יצא"))
    if (due.status == 3) return notice(canceledTitle(name, she), stop, T("Canceled", "בוטל"))
    val leaves = whenLabel(due.timeUtc, now)
    val mins = minsLeft(due.timeUtc - now)
    val platform = r.platform(ride, wait).takeIf { it.isNotBlank() }?.let { T("Platform $it", "רציף $it") }
    val timed = if (due.live) T("Live", "בזמן אמת") else T("Scheduled", "מתוזמן")
    return notice("$name · $leaves", listOfNotNull(away?.let(::awayText), timed, platform, stop.ifBlank { null }).joinToString(" · "),
        if (mins == 0L) T("now", "עכשיו") else if (mins < 60) T("$mins min", "$mins דק׳") else leaves,
    ).copy(dueText = leaves, due = due, brief = listOfNotNull(platform, away?.let(::awayText)).joinToString(" · "), line = ride)
}

private fun canceledTitle(name: String, she: Boolean) = T("$name is canceled", if (she) "$name מבוטלת" else "$name מבוטל")

// How long before the bus the rider is told: by how far from the stop they are.
private fun closeIn(journey: ActiveJourney, fix: Fix?, now: Long): Long {
    val stop = journey.resolved.stop(journey.trip.rides.first().fromStop)?.point
    val walk = if (stop == null || fix == null || now - fix.at > WALK_FIX_S) 0.0 else metres(fix.lat, fix.lon, stop.first, stop.second)
    return if (walk > WALK_MOST_M) CLOSE_S else maxOf(CLOSE_S, walk.toLong() + LEAVE_MARGIN_S)
}

// Told once, and once more if the bus is canceled: under the key of a trip's time to leave, so it sounds, is said and goes
// away as that alert does.
internal fun followAlert(journey: ActiveJourney, fix: Fix?, now: Long, fired: Set<String>): TripAlert? {
    val trip = journey.trip
    val r = journey.resolved
    val (_, ride) = trip.followed()
    val key = followKey(trip)
    val due = busDue(trip, r, now)
    if (due.status == 3) return "$key-canceled".takeIf { it !in fired && !busLeft(trip, r, now) }
        ?.let { TripAlert(it, canceledTitle(rideName(ride, r), feminine(legMode(ride, r))), r.stopName(ride.fromStop).orEmpty()) }
    if (key in fired || busLeft(trip, r, now) || due.timeUtc - now > closeIn(journey, fix, now)) return null
    val title = T("Time to be at the stop", "הגיע הזמן להיות בתחנה")
    val name = rideName(ride, r)
    // The hour, not minutes: it stays in the shade until the bus leaves.
    val time = clockFormat().format(java.util.Date(due.timeUtc * 1000))
    return TripAlert(key, title, listOfNotNull(name, time, r.stopName(ride.fromStop)).joinToString(" · "),
        "$title${T.comma}$name", due.timeUtc)
}

private fun followKey(trip: Transit.Itinerary) = "leave-${trip.legs.lastIndex}"

// How many seconds from now that alert is due, for the phone to be woken then; null once it was given.
internal fun followWake(journey: ActiveJourney, fix: Fix?, now: Long, fired: Set<String>): Long? =
    if (followKey(journey.trip) in fired) null
    else (busDue(journey.trip, journey.resolved, now).timeUtc - now - closeIn(journey, fix, now)).takeIf { it > 0 }

// A departure at a stop as the timetable has it: its stop time (-1 for a bus the timetable has no trip for), when it's
// timetabled, its live time, or null, and when it's due as its row says.
internal class BusAt(val st: Int, val dep: Long, val live: Transit.Departure?, val due: Long = live?.timeUtc ?: dep)

// How far ahead a bus can be followed: as far as a stop's live times go.
private const val FOLLOW_AHEAD_S = Transit.LIVE_AHEAD_S

internal fun follows(trip: Transit.Itinerary?, net: Net, bus: BusAt): Boolean = trip != null && trip.followsBus && bus.st >= 0 &&
    trip.guid == OnBoard.followId(net.tripOf(bus.st), bus.st) && abs(trip.dep - bus.dep) < 3600

// Of a line's departures at a stop, soonest first, the one its follow button is for: the one already followed, else the
// next one, unless it is hours away, passes the stop by (a detour) or the trip under way takes it already. Null for none.
internal fun toFollow(net: Net, buses: List<BusAt>, on: ActiveJourney?, now: Long, skips: (BusAt) -> Boolean = { false }): BusAt? =
    buses.firstOrNull { follows(on?.trip, net, it) }
        ?: buses.firstOrNull()?.takeIf { it.st >= 0 && it.due - now <= FOLLOW_AHEAD_S && (on == null || !takes(on, net, it)) && !skips(it) }

// Whether the trip under way boards this very bus at this stop.
private fun takes(on: ActiveJourney, net: Net, bus: BusAt): Boolean {
    val route = net.tripRoute[net.tripOf(bus.st)]
    val code = net.code[net.stStop[bus.st]]
    val times = on.trip.legs.flatMap { it.options }.flatMap { it.nextDeps }
    return !on.trip.followsBus && on.trip.rides.flatMap { it.options }.any { ride ->
        val at = times.firstOrNull { it.tripId == ride.tripId && it.staticUtc > 0 }?.staticUtc ?: ride.dep
        on.resolved.stop(ride.fromStop)?.ministryCode() == code && abs(at - bus.dep) <= 120 &&
            (net.rType[route] == 2 || ride.shortName.ifBlank { on.resolved.line(ride.lineId)?.number.orEmpty() } == net.rShort[route])
    }
}
