package uk.noammm.kav

import androidx.core.app.NotificationManagerCompat
import uk.noammm.kav.data.Ticket
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ui.changeMade
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.RideAlong
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.aboard
import uk.noammm.kav.ui.alightBy
import uk.noammm.kav.ui.boardingChoice
import uk.noammm.kav.ui.cutLostAlert
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.distanceLabel
import uk.noammm.kav.ui.isFresh
import uk.noammm.kav.ui.legMode
import uk.noammm.kav.ui.modeName
import uk.noammm.kav.ui.numberSaid
import uk.noammm.kav.ui.pathLength
import uk.noammm.kav.ui.replanAlert
import uk.noammm.kav.ui.secondsToAlight
import uk.noammm.kav.ui.steps
import uk.noammm.kav.ui.stopAlongs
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

// Just started again by Android (up, in seconds), the phone is about to say where it is, and with no location the live times are
// about to come: "get off" and the ride's end don't go by the plan before that.
internal fun placeToCome(fix: Fix?, up: Long, canLocate: Boolean) = fix == null && up < if (canLocate) FIRST_FIX_S else FIRST_LIVE_S
private const val FIRST_FIX_S = 30L
private const val FIRST_LIVE_S = 10L
// The ride itself lasts this much longer then: ended in the same moment, it took "get off" back before it sounded.
internal const val GET_OFF_HEARD_S = 15L

// Android lets an app sound once a second. Two alerts due together came within one: the later made no sound and took the
// first's place in the shade, and a ride over at once took "get off" back before it was heard. So the trip's next alert, and
// taking one back, wait until the last sound was heard: the trip's own, or another of Kav's (others).
internal fun heard(now: Long, sounded: Long, others: Long) = now - maxOf(sounded, others) !in 0 until SOUND_S
private const val SOUND_S = 2L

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
    // With the get-off alerts off, the rider wants none of these either.
    { if (times.isEmpty()) null else hurryAlert(journey, current, fix, now, gone, fired) },
    { leaveAlert(journey, current, fix, now, fired) },
    {
        val ride = journey.steps().getOrNull(current) as? Step.Ride
        if (ride != null && (GET_OFF_CLOSE !in times || "ride-${ride.legIndex}" in fired)) null
        else tripAlert(journey, current, fix, now, gone)
    },
    { if (GET_OFF_CLOSE in times) stillWaiting(journey, current, fix, now, gone) else null },
    { getOffSoon(journey, current, fix, now, fired, times) },
    { transferAlert(journey, current, tickets, now * 1000) },
).firstNotNullOfOrNull { make -> make()?.takeIf { it.key !in fired && !justTold(it.stop, now, fired) }?.let { it to make } }

// A rider Kav still has waiting, on a bus that says nothing of itself (boardedLine): at a bus's speed along one of the
// wait's lines, they are told of its stop all the same.
private fun stillWaiting(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long): TripAlert? {
    val step = journey.steps().getOrNull(current) as? Step.Wait ?: return null
    if (journey.steps().getOrNull(current + 1) !is Step.Ride || fix == null || !fix.isFresh(now) || fix.speed <= RIDES) return null
    val on = Transit.boardingOptions(step.ride, step.wait).indexOfFirst { fix.aboard(it.first.shape) }.takeIf { it >= 0 } ?: return null
    return tripAlert(journey.copy(chosen = journey.chosen + (step.legIndex to on)), current + 1, fix, now, gone)
}

// Faster than anyone waits, in metres a second.
private const val RIDES = 3f

// "Get off" told by the time or the bus alone, with the phone back since and more than two stops still to go: told too early,
// and to be told again when they get there. Its key, else null. Only by a sharp place newer than the alert, and never what would
// ring now: an old one took back every 5 s what the bus said, a dozen times. Once a stop, and not within TOLD_APART_S.
internal fun toldTooEarly(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, fired: Set<String>): String? {
    val (step, ride) = rideOn(journey, current) ?: return null
    val key = "ride-${step.legIndex}"
    if (key !in fired || "back-${ride.toStop}" in fired || justTold(ride.toStop, now, fired)) return null
    if (fix == null || now - fix.at > NEW_PLACE_S || fix.at <= toldAt(ride.toStop, fired) || fix.accuracy !in 0f..SHARP_PLACE_M || !fix.aboard(ride.shape)) return null
    val along = RideAlong.of(ride, fix)
    val ahead = stopAlongs(ride) { journey.resolved.stops[it]?.point }.count { it != null && it > along }
    return key.takeIf { pathLength(ride.shape) - along > TOO_EARLY_M && ahead > 2 && tripAlert(journey, current, fix, now) == null }
}

internal fun takeBack(key: String, journey: ActiveJourney, current: Int, fired: MutableSet<String>) {
    fired.remove(key)
    rideOn(journey, current)?.let { (_, ride) -> fired.add("back-${ride.toStop}") }
}

// An alert given: a stop's "Get off" is kept with its stop and time, with the trip's other alerts, so that no new route, restart
// or second thought tells it again within TOLD_APART_S.
internal fun toldOf(alert: TripAlert, now: Long, fired: MutableSet<String>) {
    fired.add(alert.key)
    if (alert.stop == 0) return
    fired.removeAll { it.startsWith("told-${alert.stop}-") }
    fired.add("told-${alert.stop}-$now")
}

private fun toldAt(stop: Int, fired: Set<String>): Long = fired.firstOrNull { it.startsWith("told-$stop-") }?.substringAfterLast('-')?.toLongOrNull() ?: 0L
private fun justTold(stop: Int, now: Long, fired: Set<String>): Boolean = stop != 0 && now - toldAt(stop, fired) in 0 until TOLD_APART_S

private const val TOLD_APART_S = 120L
private const val NEW_PLACE_S = 30L
private const val SHARP_PLACE_M = 50f
private const val TOO_EARLY_M = 1_000.0

private val EARLY_KEY = Regex("ride-\\d+-\\d+")

// A get-off alert that gives minutes, by its key ("ride-<leg>-<minutes>"); the one near the stop is "ride-<leg>".
internal fun getOffEarly(key: String) = EARLY_KEY.matches(key)

private fun roomFor(minutes: Int, ride: Transit.Leg) = ride.arr - ride.dep >= minutes * 60 + GET_OFF_ROOM_S

// Seconds until the rider gets off. The rider's place counts from when the phone was there: far from the stop it asks only
// every two minutes, and taken as where they are now it would run that much late. Silent since, it still tells their bus from
// the one they missed.
private fun getOffIn(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Long = alightBy(ride, r, fix, now) - now

// Seconds until the rider gets off the ride they are on, by the plan or by its live times, whichever is sooner: a bus well
// ahead of the plan had the phone still asking where it is every two minutes as it came to their stop, and "get off" came
// when it was there. Never more than the whole ride takes: on an earlier bus than the plan's it counted to the plan's, and the
// phone slept past the stop of a short one. Null on no ride.
internal fun rideLeft(journey: ActiveJourney, current: Int, fix: Fix?, now: Long): Long? =
    rideOn(journey, current)?.let { (_, ride) -> minOf(ride.arr - now, ride.arr - ride.dep, getOffIn(ride, journey.resolved, fix, now)) }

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
    val title = T("Get off in $mins min", "ירידה בעוד ${T.heMin(mins)}")
    val stop = journey.resolved.stopName(ride.toStop) ?: journey.toLabel
    // An English voice can't read the Hebrew most stop names are in.
    val spoken = if (T.voiceReadsHebrew || stop.none { it in '\u0590'..'\u05FF' }) "$title${T.comma}$stop" else title
    return TripAlert("$close-$due", title, stop, spoken, until = now + GET_OFF_KEPT_S)
}

// How many seconds from now the next get-off alert may be due, or the one to set off, for the phone to be woken then; null with none left on
// this ride. Near the stop it's looked at twice, as its alert goes by the place until a minute before and by the time alone from then
// on (tripAlert), and then every WAKE_AGAIN_S until it's told: a sleeping phone with no place, as in a tunnel, told nothing.
internal fun getOffWake(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, fired: Set<String>, times: Set<Int>): Long? {
    if (journey.trip.followsBus) return followWake(journey, fix, now, fired)
    val (step, ride) = rideOn(journey, current) ?: return leaveWake(journey, current, now, fired)
    if ("ride-${step.legIndex}" in fired) return null
    val left = getOffIn(ride, journey.resolved, fix, now)
    return times.filter { it == GET_OFF_CLOSE || roomFor(it, ride) }
        .flatMap { if (it == GET_OFF_CLOSE) listOf(left - GET_OFF_LEAST_S, left - 60) else listOf(left - it * 60L) }
        .filter { it > GET_OFF_EARLY_S }.minOrNull() ?: WAKE_AGAIN_S.takeIf { GET_OFF_CLOSE in times && left > -WAKE_UNTIL_S }
}

// The alarm beside the wake (getOffWake) that goes through doze: what it is for and when to set it, in seconds from now.
internal class DozeWake(val due: Long, val at: Long)

// With leave for exact alarms it is the wake itself: Android gives those 72 an hour (AlarmManagerService). Without it there are 7, and
// each may come later by up to 0.75 of the time it is set ahead, which a phone asleep makes it do, as nothing else wakes it. So it is
// set at 4/7 of the time left: that and 0.75 of it again is all of it, and the latest it comes is when it is due. One that comes sooner
// sets the next. used: those of the last hour. They are kept for the stop, a minute before it: the alerts minutes before it have the
// first two alone, and the last one is set for when it is due, as is one too near for its window to matter (DOZE_NEAR_S).
internal fun dozeWake(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, fired: Set<String>, times: Set<Int>, exact: Boolean, used: Int): DozeWake? {
    val next = getOffWake(journey, current, fix, now, fired, times) ?: return null
    if (exact) return DozeWake(next, next)
    val ride = if (journey.trip.followsBus) null else rideOn(journey, current)?.second
    val stop = if (ride == null || GET_OFF_CLOSE !in times) next
        else (getOffIn(ride, journey.resolved, fix, now) - 60).takeIf { it > 0 } ?: WAKE_AGAIN_S
    val early = if (ride == null || used >= 2) null else getOffWake(journey, current, fix, now, fired, times - GET_OFF_CLOSE)
    val due = minOf(stop, early ?: stop)
    val at = (due * 4 + 6) / 7
    return DozeWake(due, if (used >= DOZE_WAKES - 1 || at < DOZE_NEAR_S) due else at)
}

private const val DOZE_WAKES = 7
private const val DOZE_NEAR_S = 10L
private const val WAKE_AGAIN_S = 30L
private const val WAKE_UNTIL_S = 300L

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
    val (next, dep) = Transit.boardingOptions(change.ride, change.wait).flatMap { (o, w) -> r.tripDepartures(o, w, now).map { o to it } }
        .filter { (_, d) -> changeMade(ride, d, ready, now) }.minByOrNull { it.second.timeUtc } ?: return null
    val number = if (r.isTrain(next)) "" else next.shortName.ifBlank { r.line(next.lineId)?.number.orEmpty() }
    val line = numberSaid(number).ifBlank { modeName(legMode(next, r)) }
    return T("then $line", "ואז $line") + " · " + whenLabel(dep.timeUtc, now)
}
