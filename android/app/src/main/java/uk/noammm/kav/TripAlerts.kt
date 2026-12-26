package uk.noammm.kav

import androidx.core.app.NotificationManagerCompat
import uk.noammm.kav.data.Ticket
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ui.CHANGE_LATE_S
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.aboard
import uk.noammm.kav.ui.boardingChoice
import uk.noammm.kav.ui.cutLostAlert
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.distanceLabel
import uk.noammm.kav.ui.isFresh
import uk.noammm.kav.ui.legMode
import uk.noammm.kav.ui.modeName
import uk.noammm.kav.ui.replanAlert
import uk.noammm.kav.ui.secondsToAlight
import uk.noammm.kav.ui.steps
import uk.noammm.kav.ui.walkBetween
import uk.noammm.kav.ui.whenLabel

// What a trip alert feels like in a pocket, each on a channel of its own: Android fixes a channel's vibration when it's
// made. The strong one is for getting off and a trip that broke, two light taps say the bus is coming, and one short tick
// a turn on a walk, which never drops over the screen either.
internal enum class AlertKind(val channel: String, val importance: Int, val buzz: LongArray) {
    ALERT("trip-alerts", NotificationManagerCompat.IMPORTANCE_HIGH, longArrayOf(0, 300, 150, 300)),
    COMING("trip-arriving", NotificationManagerCompat.IMPORTANCE_HIGH, longArrayOf(0, 60, 90, 60)),
    TURN("trip-turns", NotificationManagerCompat.IMPORTANCE_DEFAULT, longArrayOf(0, 50)),
}

// When a ride tells the rider to get off (Settings > Trips): minutes before their stop, and GET_OFF_CLOSE as it comes near,
// which is tripAlert's own.
internal const val GET_OFF_CLOSE = 0
internal val GET_OFF_TIMES = listOf(10, 5, GET_OFF_CLOSE)
internal val GET_OFF_DEFAULT = setOf(GET_OFF_CLOSE)

// A ride tells of a time only when it's longer than that by this much: told as the rider sits down, it says nothing.
private const val GET_OFF_ROOM_S = 180L
// Told this much before its time is reached, so a check a few seconds early isn't followed by one much later.
private const val GET_OFF_EARLY_S = 15L
// With less than this left it's too late for the minutes: the stop itself is about to be told.
private const val GET_OFF_LEAST_S = 120L
// How long a minutes alert stays in the shade: later its minutes are wrong.
private const val GET_OFF_KEPT_S = 120L

// The trip's next alert to give, the first not told yet by what matters most, and what makes it again (for its words in
// another language). Asked every few seconds with mostly nothing to tell, so each is worked out only once those before it
// have none, and a ride's stop, all tripAlert tells on a ride, only while it's wanted and not told.
internal fun nextAlertOf(
    journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long, fired: Set<String>, times: Set<Int>, tickets: List<Ticket>,
): Pair<TripAlert, () -> TripAlert?>? = sequenceOf(
    { cutLostAlert(journey) },
    { replanAlert(journey, current, fix, now, gone) },
    { leaveAlert(journey, current, fix, now, fired) },
    {
        val ride = journey.steps().getOrNull(current) as? Step.Ride
        if (ride != null && (GET_OFF_CLOSE !in times || "ride-${ride.legIndex}" in fired)) null
        else tripAlert(journey, current, fix, now, gone)
    },
    { getOffSoon(journey, current, fix, now, fired, times) },
    { transferAlert(journey, current, tickets, now * 1000) },
).firstNotNullOfOrNull { make -> make()?.takeIf { it.key !in fired }?.let { it to make } }

private val EARLY_KEY = Regex("ride-\\d+-\\d+")

// A get-off alert that gives minutes, by its key ("ride-<leg>-<minutes>"); the one near the stop is "ride-<leg>".
internal fun getOffEarly(key: String) = EARLY_KEY.matches(key)

private fun roomFor(minutes: Int, ride: Transit.Leg) = ride.arr - ride.dep >= minutes * 60 + GET_OFF_ROOM_S

// Seconds until the rider gets off. The rider's place counts from when the phone was there: far from the stop it asks only
// every two minutes, and taken as where they are now it would run that much late.
private fun getOffIn(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Long {
    val at = if (fix != null && fix.at < now && fix.isFresh(now) && fix.aboard(ride.shape)) fix.at else now
    return secondsToAlight(ride, r, fix, at) - (now - at)
}

private fun rideOn(journey: ActiveJourney, current: Int): Pair<Step.Ride, Transit.Leg>? {
    val step = journey.steps().getOrNull(current) as? Step.Ride ?: return null
    return step to boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0).first
}

// "Get off in 10 min", for the times the rider chose, each once a ride: the nearest one reached, never after a nearer one
// or the stop itself was told.
internal fun getOffSoon(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, fired: Set<String>, times: Set<Int>): TripAlert? {
    val minutes = times.filter { it != GET_OFF_CLOSE }.ifEmpty { return null }
    val (step, ride) = rideOn(journey, current) ?: return null
    val close = "ride-${step.legIndex}"
    if (close in fired) return null
    val left = getOffIn(ride, journey.resolved, fix, now)
    if (left <= GET_OFF_LEAST_S) return null
    val due = minutes.filter { roomFor(it, ride) && left <= it * 60 + GET_OFF_EARLY_S }.minOrNull() ?: return null
    if (GET_OFF_TIMES.any { it in 1 until due && "$close-$it" in fired }) return null
    val mins = (left + 30) / 60
    val title = T("Get off in $mins min", "ירידה בעוד $mins דק׳")
    val stop = journey.resolved.stopName(ride.toStop) ?: journey.toLabel
    // An English voice can't read the Hebrew most stop names are in.
    val spoken = if (T.voiceReadsHebrew || stop.none { it in '\u0590'..'\u05FF' }) "$title${T.comma}$stop" else title
    return TripAlert("$close-$due", title, stop, spoken, until = now + GET_OFF_KEPT_S)
}

// How many seconds from now the next get-off alert may be due, for the phone to be woken then; null with none left on
// this ride.
internal fun getOffWake(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, fired: Set<String>, times: Set<Int>): Long? {
    if (journey.trip.followsBus) return followWake(journey, fix, now, fired)
    val (step, ride) = rideOn(journey, current) ?: return null
    if ("ride-${step.legIndex}" in fired) return null
    val left = getOffIn(ride, journey.resolved, fix, now)
    return times.filter { it == GET_OFF_CLOSE || roomFor(it, ride) }
        .map { left - if (it == GET_OFF_CLOSE) GET_OFF_LEAST_S else it * 60L }
        .filter { it > GET_OFF_EARLY_S }.minOrNull()
}

// A walk shorter than this after a ride isn't told of.
private const val NEXT_WALK_M = 30

// What comes after getting off, in a few words for a rider already at the door: the line they change to and when it
// leaves, the first one they can still make (as changeArrival has it), or the walk the trip ends with.
internal fun afterRide(journey: ActiveJourney, step: Step.Ride, ride: Transit.Leg, fix: Fix?, now: Long): String? {
    val trip = journey.cutTrip()
    val change = step.change
    val after = trip.legs.drop(step.legIndex + 1).let { if (change == null) it else it.take(change.legIndex - step.legIndex) }
    // A stop on the way: the rider stays there as long as they asked.
    if (after.isEmpty() || after.any { it.visit != null }) return null
    if (change == null) {
        if (after.any { it.kind != Transit.LegKind.WALK }) return null
        val metres = after.sumOf { it.meters }
        if (metres < NEXT_WALK_M) return null
        return distanceLabel(metres.toDouble()).let { T("then walk $it", "ואז הליכה של $it") }
    }
    val r = journey.resolved
    val ready = now + secondsToAlight(ride, r, fix, now) + walkBetween(trip, step.legIndex, change.legIndex)
    val (next, dep) = Transit.boardingOptions(change.ride, change.wait).flatMap { (o, w) -> r.departures(o, w, now).map { o to it } }
        .filter { (_, d) -> d.status != 3 && d.timeUtc + CHANGE_LATE_S >= ready }.minByOrNull { it.second.timeUtc } ?: return null
    val number = if (r.isTrain(next)) "" else next.shortName.ifBlank { r.line(next.lineId)?.number.orEmpty() }
    val line = number.ifBlank { modeName(legMode(next, r)) }
    return T("then $line", "ואז $line") + " · " + whenLabel(dep.timeUtc, now)
}
