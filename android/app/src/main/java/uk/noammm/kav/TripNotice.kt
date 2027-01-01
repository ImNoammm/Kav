package uk.noammm.kav

import android.graphics.Bitmap
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.K
import uk.noammm.kav.ui.Mode
import uk.noammm.kav.ui.placeLabel
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.aboard
import uk.noammm.kav.ui.BUS_FASTEST
import uk.noammm.kav.ui.alightBy
import uk.noammm.kav.ui.RideAlong
import uk.noammm.kav.ui.WalkAlong
import uk.noammm.kav.ui.roadAlong
import uk.noammm.kav.ui.boardingChoice
import uk.noammm.kav.ui.boardingIndex
import uk.noammm.kav.ui.chosenLegs
import uk.noammm.kav.ui.clockFormat
import uk.noammm.kav.ui.distanceLabel
import uk.noammm.kav.ui.distanceTo
import uk.noammm.kav.ui.distanceToPath
import uk.noammm.kav.ui.drawModeMark
import uk.noammm.kav.ui.drawWalker
import uk.noammm.kav.ui.isFresh
import uk.noammm.kav.ui.feminine
import uk.noammm.kav.ui.goneTitle
import uk.noammm.kav.ui.rideGone
import uk.noammm.kav.ui.legMode
import uk.noammm.kav.ui.earlyLabel
import uk.noammm.kav.ui.lateLabel
import uk.noammm.kav.ui.nextTurn
import uk.noammm.kav.ui.turnText
import uk.noammm.kav.ui.nextBus
import uk.noammm.kav.ui.spareText
import uk.noammm.kav.ui.thenText
import uk.noammm.kav.ui.walkBus
import uk.noammm.kav.ui.Made
import uk.noammm.kav.ui.WalkBus
import uk.noammm.kav.ui.walkTo
import uk.noammm.kav.ui.busOn
import uk.noammm.kav.ui.minsLeft
import uk.noammm.kav.ui.minutesOff
import uk.noammm.kav.ui.minutesToAlight
import uk.noammm.kav.ui.leaveTime
import uk.noammm.kav.ui.liveArrival
import uk.noammm.kav.ui.leavesNow
import uk.noammm.kav.ui.platformChange
import uk.noammm.kav.ui.rideTimes
import uk.noammm.kav.ui.riddenTo
import uk.noammm.kav.ui.riderTrip
import uk.noammm.kav.ui.modeName
import uk.noammm.kav.ui.pathLength
import uk.noammm.kav.ui.routeTints
import uk.noammm.kav.ui.stopAlongs
import uk.noammm.kav.ui.stopsProgress
import uk.noammm.kav.ui.tripTook
import uk.noammm.kav.ui.whenLabel
import java.util.Date
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import uk.noammm.kav.ui.numberSaid
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.drawCar
import uk.noammm.kav.ui.daysAhead
import uk.noammm.kav.ui.endLabel
import uk.noammm.kav.ui.leaveLabel
import uk.noammm.kav.ui.steps

internal data class Glyph(val mode: Mode?, val here: Boolean = false, val car: Boolean = false)

internal data class TripNotice(
    val title: String,
    val text: String,
    val arrive: String,
    val chip: String,
    val parts: List<Pair<Int, Int>>,
    val progress: Int,
    val glyph: Glyph,
    val tint: Int,
    // The time the title and chip give (when the bus leaves your stop, or gets you to the one you get off at) as the
    // title writes it, and how live it is, for the picture-in-picture to colour it as the search results do.
    val dueText: String = "",
    val due: Transit.Departure? = null,
    // The rides' stops on the picture-in-picture's bar, where each is and its colour: grey once passed, like the road behind.
    val stops: List<Pair<Int, Int>> = emptyList(),
    // Shorter ways to write arrive, for when its words don't fit where Android puts them (arrivalLine): on a 12-hour
    // clock the words without AM or PM, then an arrow before the time (arriveTime). Never the time alone: after the
    // title's dot a bare time reads as when the notification came.
    val arriveShort: List<String> = emptyList(),
    val arriveTime: String = "",
    // text for the small picture-in-picture window, which has little room and a chip whose color already says how live
    // the time is: waiting, the stop and its platform; riding, only the stops left.
    val brief: String = text,
    // The line ridden or waited for, for the small window's plate, and the place the notice is about: the stop gone to or
    // waited at, or where the trip ends.
    val line: Transit.Leg? = null,
    val place: String = "",
    // The notification asks whether to end the trip (askingEnd), its buttons the answers.
    val asking: Boolean = false,
    // Of a bus followed with no trip (followNotice), which is stopped rather than ended.
    val follows: Boolean = false,
) {
    val max get() = parts.sumOf { it.first }
}

// The notice while the notification asks before End trip ends the trip, in the words navigation asks it with.
internal fun TripNotice.askingEnd(): TripNotice = copy(
    title = T("End the trip?", "לסיים את הנסיעה?"), text = T("The route won't be kept.", "המסלול לא יישמר."), asking = true,
)

internal val TRAVELLED get() = K.routeIdle.toArgb()
private val WALK get() = K.muted.toArgb()

private class Run(
    val step: Int,
    val shape: List<Pair<Double, Double>>,
    val metres: Double,
    val dep: Long,
    val arr: Long,
    val colour: Int,
    val walk: Boolean,
    val ride: Transit.Leg? = null,
    // Of metres, those walked before the walk was made anew from where the rider strayed.
    val behind: Double = 0.0,
)

private class Say(
    val title: String, val text: String, val chip: String, val glyph: Glyph, val tint: Int,
    val dueText: String = "", val due: Transit.Departure? = null, val brief: String = text,
    val line: Transit.Leg? = null, val place: String = "",
)

private fun lengthOf(leg: Transit.Leg): Double =
    pathLength(leg.shape).takeIf { it >= 1.0 }
        ?: leg.meters.toDouble().takeIf { it >= 1.0 }
        ?: max(1.0, (leg.arr - leg.dep) / 60.0 * 250.0)

private fun along(run: Run, r: Transit.Resolved, fix: Fix?, now: Long): Double {
    // On foot, as far along as they were last seen on the walk: off it, the bar went back to its start.
    // Never well placed on it, by the rough place there is.
    if (run.walk) {
        val walked = WalkAlong.of(run.shape, run.dep)
        fix?.let(walked::remaining)
        val at = if (walked.begun) walked.along
            else fix?.takeIf { distanceToPath(it.lat, it.lon, run.shape) < 150 }?.let { roadAlong(run.shape, run.dep, it) } ?: 0.0
        return (run.behind + at).coerceIn(0.0, run.metres)
    }
    // On board, once seen on the ride's road.
    val live = fix?.takeIf { it.isFresh(now) || it.aboard(run.shape) }
    if (live != null && run.shape.size >= 2 && distanceToPath(live.lat, live.lon, run.shape) < 150) {
        // On board, by their bus too once it's further on, as the stops left are: the one they were last seen on, with the
        // phone silent since. Not by a train's place, which is where its times put it and no report.
        return (if (run.ride != null) riddenTo(run.ride, if (r.isTrain(run.ride)) null else busOn(run.ride, r, riderTrip(run.ride, r, live, live.at)), live, live.at)
                ?.along ?: RideAlong.of(run.ride, live)
            else roadAlong(run.shape, run.dep, live)).coerceIn(0.0, run.metres)
    }
    // Not seen on it yet, the timetable moves the vehicle. It doesn't for a phone gone silent: a late bus's trip ran
    // kilometers ahead of it and came back with the next position.
    val span = run.arr - run.dep
    return if (span > 0) ((now - run.dep - (run.ride?.let(r::lateBy) ?: 0)).toDouble() / span).coerceIn(0.0, 1.0) * run.metres else 0.0
}

// When the trip gets there as Kav estimates it now, the notification's "Arrive", as the trip's top bar shows it
// (liveArrival). Extensions are told it too (TripEvents).
internal fun journeyArrival(journey: ActiveJourney, steps: List<Step>, step: Int, fix: Fix?, now: Long, gone: Long = TripService.goneNow): Long =
    liveArrival(journey.cutTrip(), steps, step, journey.resolved, journey.chosen, fix, now, gone)

// gone: the bus that left without the rider (rideGone), by its trip. What holds the trip keeps it, once seen, past that bus's
// last report.
internal fun tripNotice(
    journey: ActiveJourney, current: Int, fix: Fix?, now: Long, accent: Int,
    gone: Long = rideGone(0L, journey.steps(), current, journey.resolved, journey.chosen, fix, now),
): TripNotice? {
    if (journey.trip.followsBus) return followNotice(journey, now, gone)
    val steps = journey.steps()
    if (steps.isEmpty()) return null
    val index = current.coerceIn(0, steps.lastIndex)
    val r = journey.resolved
    val live = fix?.takeIf { it.isFresh(now) }
    val chosen = goesBy(steps, index, r, journey.chosen, now, gone)
    fun pick(ride: Transit.Leg, wait: Transit.Leg?, legIndex: Int) =
        boardingChoice(ride, wait, chosen[legIndex] ?: 0)
    val coloured = chosenLegs(journey.cutTrip(), chosen)
        .filter { it.shape.size >= 2 && it.kind != Transit.LegKind.WALK }
    val tints = routeTints(coloured, r)
    fun colourOf(leg: Transit.Leg) = coloured.indexOfFirst { it === leg }.let { if (it < 0) accent else tints[it].toArgb() }

    val runs = steps.mapIndexedNotNull { i, s ->
        val (leg, colour) = when (s) {
            is Step.Walk -> s.leg to WALK
            is Step.Ride -> pick(s.ride, s.wait, s.legIndex).first.let { it to colourOf(it) }
            is Step.Taxi -> s.leg to colourOf(s.leg)
            is Step.Cycle -> s.leg to colourOf(s.leg)
            is Step.Car -> s.leg to colourOf(s.leg)
            else -> return@mapIndexedNotNull null
        }
        val behind = pathLength(leg.behind.flatMap { it.way })
        Run(i, leg.shape, behind + lengthOf(leg), leg.dep, leg.arr, colour, s is Step.Walk, ride = leg.takeIf { s is Step.Ride }, behind = behind)
    }
    // Each part of the trip its length on the bar, a walk too: one plain grey stretch. A sixteenth of the way at least,
    // or a minute's walk between two buses is a speck.
    val least = runs.sumOf { it.metres } / 16
    val lens = runs.map { max(1, max(it.metres, least).roundToInt()) }
    val total = lens.sum().coerceAtLeast(1)
    val runAt = runs.indexOfFirst { it.step == index }
    val into = runs.getOrNull(runAt)?.let { along(it, r, fix, now) } ?: 0.0
    val done = runs.indices.filter { runs[it].step < index }.sumOf { lens[it] }
    val progress = when {
        steps[index] is Step.Arrive -> total
        runAt >= 0 -> (done + into / runs[runAt].metres * lens[runAt]).roundToInt()
        else -> done
    }.coerceIn(0, total)
    val left = runs.getOrNull(runAt)?.let { (it.metres - into).coerceAtLeast(0.0) } ?: 0.0

    val parts = ArrayList<Pair<Int, Int>>()
    fun add(length: Int, colour: Int) {
        if (length > 0) parts.add(length to colour)
    }
    var start = 0
    runs.forEachIndexed { i, run ->
        val end = start + lens[i]
        when {
            end <= progress -> add(lens[i], TRAVELLED)
            start >= progress -> add(lens[i], run.colour)
            else -> { add(progress - start, TRAVELLED); add(end - progress, run.colour) }
        }
        start = end
    }
    if (parts.isEmpty()) add(1, accent)
    val stops = ArrayList<Pair<Int, Int>>()
    var runStart = 0
    runs.forEachIndexed { i, run ->
        val ride = run.ride
        if (ride != null && ride.shape.size >= 2) for (a in stopAlongs(ride) { r.stop(it)?.point }.drop(1)) {
            if (a == null) continue
            val at = runStart + (a / run.metres * lens[i]).roundToInt().coerceIn(0, lens[i])
            stops += at to if (at <= progress) TRAVELLED else run.colour
        }
        runStart += lens[i]
    }

    val hm = clockFormat()
    fun time(utc: Long) = hm.format(Date(utc * 1000))
    fun lineName(ride: Transit.Leg, trip: Long = ride.tripId): String {
        val number = numberSaid(numberOf(ride, trip, r))
        val mode = modeName(legMode(ride, r))
        return if (number.isBlank()) mode else "$mode $number"
    }
    val lastRide = steps.indexOfLast { it is Step.Ride }
    fun place(stop: Int) = r.stopName(stop)?.takeIf { it.isNotBlank() }
        ?: if (index > lastRide) journey.endLabel() else T("your stop", "התחנה שלכם")
    val togo = distanceLabel(left)

    val say = when (val step = steps[index]) {
        // "Now" while leaving now still makes the first ride, as the card says it (leavesNow()), not a time just gone.
        is Step.Start -> {
            val leave = leaveTime(journey.trip, journey.resolved, journey.chosen, now)
            val at = leave?.at ?: step.time
            val glyph = Glyph(null, car = journey.trip.legs.firstOrNull()?.kind == Transit.LegKind.CAR)
            // The first bus and when it leaves, as the map shows it from setting out on.
            val bus = nextBus(steps, index, journey.resolved, journey.chosen, fix, now, gone)
            val first = bus?.let { listOfNotNull(lineName(it.ride, it.dep.tripId), whenLabel(it.dep.timeUtc, now), spareText(it), thenText(it, r, now)).joinToString(" · ") }
                ?: T("Start from ${placeLabel(step.label)}", "התחלה מ${placeLabel(step.label)}")
            if (leave?.now ?: leavesNow(journey.trip, now) || bus?.made == Made.HURRY) Say(
                T("Leave now", "יציאה עכשיו"),
                first,
                T("now", "עכשיו"), glyph, accent,
            ) else Say(
                if (daysAhead(at, now) == 0L) T("Leave at ${time(at)}", "יציאה ב-${time(at)}") else leaveLabel(at, now),
                first,
                time(at), glyph, accent,
            )
        }
        is Step.Walk -> {
            // The bus walked to and when it leaves, first, as at its stop: the walk is on the map, what a rider looks here
            // for is whether they make it. Then how far the stop is and the time to spare there, or to hurry and the bus after it,
            // as the walk's card has them.
            val next = walkBus(step, r, journey.chosen, fix, now, gone)
            val stop = place(step.toStop)
            // What is left of it as the card has it: the plan's whole until it's known, and nothing once it isn't any more.
            val walked = WalkAlong.of(step.leg)
            val togo = (if (walked.begun) live?.let(walked::remaining) else runs.getOrNull(runAt)?.let { it.metres - it.behind })?.let(::distanceLabel)
            if (next != null && next.due(now)) {
                goesByTrain(next.ride, next.dep.tripId, r, next.dep.timeUtc)
                val mins = minsLeft(next.dep.timeUtc - now)
                val leaves = if (mins == 0L) T("now", "עכשיו") else whenLabel(next.dep.timeUtc, now)
                val far = listOfNotNull(togo, spareText(next), thenText(next, r, now)).joinToString(" · ")
                Say(
                    "${lineName(next.ride, next.dep.tripId)} · $leaves", listOf(far, stop).filter { it.isNotEmpty() }.joinToString(" · "),
                    if (mins in 1L..59L) T("$mins min", "$mins דק׳") else leaves,
                    Glyph(null), accent, leaves, next.dep, brief = far, line = next.ride, place = stop,
                )
            } else Say(
                listOfNotNull(togo, stop).joinToString(" · "),
                next?.let { T("Walk, then ${lineName(it.ride, it.dep.tripId)}", "הליכה, ואז ${lineName(it.ride, it.dep.tripId)}") } ?: T("Walk to your destination", "הליכה אל היעד"),
                togo.orEmpty(), Glyph(null), accent, place = stop,
            )
        }
        is Step.Wait -> {
            val own = pick(step.ride, step.wait, step.legIndex)
            val lines = Transit.boardingOptions(step.ride, step.wait)
            val dep = nextWaited(step, journey, now, gone)
            val (ride, wait) = lineOf(dep, listOf(own) + lines, r, now) ?: own
            goesByTrain(ride, dep.tripId, r, dep.timeUtc)
            val glyph = Glyph(legMode(ride, r))
            if (dep.status == 3) Say(
                T("${lineName(ride)} is canceled", if (feminine(legMode(ride, r))) "${lineName(ride)} מבוטלת" else "${lineName(ride)} מבוטל"),
                // As the app's card says it: with a later bus there known, the route is updated.
                (uk.noammm.kav.ui.replanAlert(journey, index, fix, now)?.text ?: T("Tap for a new route from here", "הקישו למסלול חדש מכאן")) + ".",
                T("Canceled", "בוטל"), glyph, colourOf(ride),
            ) else if (gone != 0L && dep.tripId == gone) Say(
                // The last one known there: no next to count to.
                goneTitle(ride, r), T("Tap for a new route from here", "הקישו למסלול חדש מכאן") + ".",
                T("Left", if (feminine(legMode(ride, r))) "יצאה" else "יצא"), glyph, colourOf(ride),
            ) else {
                val mins = minsLeft(dep.timeUtc - now)
                val stands = dep.timeUtc < now - 60 && dep.tripId == ride.tripId && r.trainMayStand(ride, now)
                val leaves = if (stands) uk.noammm.kav.ui.wasDue(dep.timeUtc) else whenLabel(dep.timeUtc, now)
                // Another train of the line than the plan's can leave from another platform: its own, when known.
                val platform = if (dep.tripId == ride.tripId || !r.isTrain(ride)) r.platform(ride, wait)
                    else r.live[Transit.ArrivalKey(ride.fromStop, dep.tripId)]?.platform?.ifBlank { null } ?: dep.platform
                val where = listOfNotNull(
                    r.stopName(ride.fromStop)?.takeIf { it.isNotBlank() },
                    platform.takeIf { it.isNotBlank() }?.let { T("Platform $it", "רציף $it") },
                )
                val timed = if (dep.live) T("Live", "בזמן אמת") else T("Scheduled", "מתוזמן")
                Say(
                    "${lineName(ride, dep.tripId)} · $leaves",
                    (where + timed).joinToString(" · "),
                    if (stands) whenLabel(dep.timeUtc, now) else if (mins == 0L) T("now", "עכשיו") else if (mins < 60) T("$mins min", "$mins דק׳") else leaves,
                    glyph, if (ride === own.first) colourOf(ride) else routeTints(listOf(ride), r).first().toArgb(),
                    leaves, dep, brief = where.joinToString(" · "), line = ride, place = where.joinToString(" · "),
                )
            }
        }
        is Step.Ride -> {
            val ride = pick(step.ride, step.wait, step.legIndex).first
            // As live as the bus's own time at your stop, else at the ride's stop timed nearest it; with none, the
            // timetable's.
            val bus = riderTrip(ride, r, live, now)?.let { trip ->
                ride.stops.asReversed().firstNotNullOfOrNull { stop -> r.live[Transit.ArrivalKey(stop, trip)]?.takeIf { it.rtUtc > 0 } }
            }
            // With no word of any near them, the train they waited for.
            goesByTrain(ride, riderTrip(ride, r, live, now)?.takeIf { it != ride.tripId || busOn(ride, r, it) != null } ?: trainOf(ride), r)
            // Whether the time left goes by the bus's live times (or the rider aboard it) or by the timetable alone, as the
            // trip screen says it: the same stop times the minutes come from.
            val times = rideTimes(ride, r, riderTrip(ride, r, live, now), emptyMap(), live, now)
            val isLive = times.lastOrNull()?.live == true
            // Stops left up to and with the one you get off at, counted as the ride's card counts them down ("Get off in 3
            // stops"): by where the bus is, not by the clock, which a late bus with no live times would run ahead of. Not
            // yet known (before the first stop is passed), the distance.
            val passed = stopsProgress(ride, r.stops, busOn(ride, r, riderTrip(ride, r, live, now)), live, now)
            val stopsLeft = ride.stops.size - passed.toInt()
            // How long until getting off leads, as on the trip screen: a locked phone shows only this text.
            // With the phone silent, by where it last was, as the alert and the arrival have it.
            val mins = minutesOff(minutesToAlight(ride, r, fix, now), passed, ride.stops.size).let { if (live != null || canBeThere(ride, r, fix, now)) it else max(it, 1L) }
            val soon = if (mins <= 0L) T("now", "עכשיו") else T("$mins min", "$mins דק׳")
            val stopsText = when {
                // Nor the distance, once the phone has said nothing for a while and their bus neither: it isn't known any more.
                passed < 1f -> togo.takeIf { live != null || fix == null || !fix.aboard(ride.shape) }
                stopsLeft <= 1 -> T("1 stop left", "עוד תחנה אחת")
                else -> T("$stopsLeft stops left", "עוד $stopsLeft תחנות")
            }
            // How late or early the bus the rider is on runs against its own timetable, by its live time at the stop
            // nearest theirs that has one (bus). Not against the plan's time: the rider may be on another bus of the line
            // than the plan's, an earlier one running late. A delay already says the time is live, so it takes the live
            // word's place.
            val offMin = bus?.takeIf { it.staticUtc > 0 }?.let { ((it.rtUtc - it.staticUtc) / 60).toInt() } ?: 0
            val timed = when {
                !isLive -> T("Scheduled", "מתוזמן")
                offMin >= 1 -> lateLabel(offMin)
                offMin <= -1 -> earlyLabel(-offMin)
                else -> T("Live", "בזמן אמת")
            }
            Say(
                "$soon · ${place(ride.toStop)}",
                listOfNotNull(lineName(ride, trainOf(ride)).let { T("On $it", "ב$it") }, stopsText, timed).joinToString(" · "),
                soon, Glyph(legMode(ride, r)), colourOf(ride), soon,
                // As live as the minutes it stands by: the rider's own place on the ride makes them so with no word of the bus.
                bus?.departure()?.takeIf { it.live || !isLive } ?: Transit.Departure(ride.tripId, ride.arr, rtUtc = if (isLive) now + mins * 60 else 0),
                brief = stopsText ?: timed, line = ride, place = place(ride.toStop),
            )
        }
        is Step.Taxi -> Say(
            "$togo · ${place(step.leg.toStop)}", T("Take a taxi", "נסיעה במונית"),
            togo, Glyph(Mode.TAXI), colourOf(step.leg),
        )
        is Step.Cycle -> Say(
            "$togo · ${place(step.leg.toStop)}", T("Cycle", "רכיבה"),
            togo, Glyph(Mode.OTHER), colourOf(step.leg),
        )
        // In a car: the minutes left, by where it is on its road.
        is Step.Car -> {
            val mins = minsLeft(uk.noammm.kav.ui.carLeft(step.leg, live, now))
            val soon = if (mins <= 0L) T("now", "עכשיו") else T("$mins min", "$mins דק׳")
            Say(step.leg.car?.place?.ifBlank { null }?.let { "$soon · $it" } ?: soon, T("Ride in a car", "נסיעה ברכב"),
                soon, Glyph(null, car = true), colourOf(step.leg))
        }
        is Step.Arrive -> {
            val away = step.focus.lastOrNull()?.let { end -> live?.distanceTo(end) }
            val here = away == null || away < 40
            // There: since when, and the trip as its Arrive card sums it up, which stay as they were on arriving.
            if (journey.arrived > 0) Say(
                T("You're here", "הגעתם") + " · " + time(journey.arrived),
                listOf(step.label, tripTook(journey)).filter { it.isNotBlank() }.joinToString(" · "),
                T("Here", "כאן"), Glyph(null, here = true), accent, brief = tripTook(journey), place = step.label,
            ) else Say(
                if (here) T("Arrived · ${step.label}", "הגעתם · ${step.label}") else "${distanceLabel(away!!)} · ${step.label}",
                if (here) "" else T("Walk to your destination", "הליכה אל היעד"),
                if (here) T("Here", "כאן") else distanceLabel(away!!),
                Glyph(null, here = true), accent,
            )
        }
    }
    val arrive = journeyArrival(journey, steps, index, fix, now, gone)
    val twelve = uk.noammm.kav.ui.Shown.twelveHour
    val bare = if (!twelve) time(arrive)
        else java.text.SimpleDateFormat("h:mm", java.util.Locale.US).apply { timeZone = hm.timeZone }.format(Date(arrive * 1000))
    // Once there, the title has the time they got there, and no other is given beside it.
    val there = steps[index] is Step.Arrive && journey.arrived > 0
    return TripNotice(
        say.title, say.text, if (there) "" else T("Arrive ${time(arrive)}", "הגעה ב-${time(arrive)}"),
        say.chip, parts, progress, say.glyph, say.tint, dueText = say.dueText, due = say.due, stops = stops,
        arriveShort = if (twelve && !there) listOf(T("Arrive $bare", "הגעה ב-$bare")) else emptyList(), arriveTime = bare,
        brief = say.brief, line = say.line, place = say.place,
    )
}

// The arrival line the notification shows (its sub text). Collapsed to one row, beside the title, Android gives that text
// 72 dp at most and cuts what doesn't fit, before it shortens the title: so the longest of the notice's ways to write it
// that fits there whole, measured by width, and the arrow form if none does (Android may cut it; expanded it is whole).
// The arrow is the one Kav's route cards put between leaving and arriving, pointing the way the row reads: rtlRow when
// Android lays the row out right to left (the phone's own language, not Kav's). An arrow isn't mirrored by the bidi rules,
// so "→" in a right-to-left row would point back at the title.
internal fun arrivalLine(n: TripNotice, width: (String) -> Float, room: Float, rtlRow: Boolean = false): String {
    val arrow = (if (rtlRow) "← " else "→ ") + n.arriveTime
    return (listOf(n.arrive) + n.arriveShort).firstOrNull { width(it) <= room } ?: arrow
}

private val icons = HashMap<List<Any>, Bitmap>()

internal fun trackerIcon(glyph: Glyph, tint: Int): Bitmap = icon(glyph, tint, 96, round = true)

internal fun plateIcon(glyph: Glyph, tint: Int): Bitmap = icon(glyph, tint, 144, round = false)

// In Kav's language's direction, so the walker faces the way the trip's bar fills.
private fun icon(glyph: Glyph, tint: Int, px: Int, round: Boolean): Bitmap = icons.getOrPut(listOf(glyph, tint, px, T.rtl)) {
    val image = ImageBitmap(px, px)
    val ink = uk.noammm.kav.ui.inkOn(Color(tint))
    CanvasDrawScope().draw(
        Density(1f), if (T.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(image), Size(px.toFloat(), px.toFloat()),
    ) {
        val centre = Offset(size.width / 2, size.height / 2)
        if (round) {
            drawCircle(Color.White, size.minDimension / 2)
            drawCircle(Color(tint), size.minDimension / 2 * 0.84f)
        } else {
            drawRoundRect(Color(tint), cornerRadius = CornerRadius(size.width * 0.26f))
        }
        val span = size.width * if (round) 0.5f else 0.56f
        val mode = glyph.mode
        when {
            glyph.here -> {
                drawCircle(ink, span * 0.42f, centre, style = Stroke(span * 0.13f))
                drawCircle(ink, span * 0.17f, centre)
            }
            glyph.car -> inset((size.width - span) / 2) { drawCar(ink) }
            mode == null -> inset((size.width - span) / 2) { drawWalker(ink) }
            else -> drawModeMark(mode, centre, span, ink)
        }
    }
    image.asAndroidBitmap()
}

// until: the time a leave alert's bus leaves, as its text gives it; the alert is kept in the shade no longer (leaveStillDue).
// stop: the one a ride's "Get off" is for (toldOf).
internal class TripAlert(val key: String, val title: String, val text: String, val spoken: String = title, val until: Long = 0, val stop: Int = 0) {
    // A walk's turn, said out loud by its own setting (Prefs.spokenTurns).
    val turn get() = key.startsWith(TURN_KEY)
    // How it feels (AlertKind).
    val kind get() = when {
        turn -> AlertKind.TURN
        key.startsWith("wait-") -> AlertKind.COMING
        else -> AlertKind.ALERT
    }
}

internal const val TURN_KEY = "turn-"

// How long after its time a bus that hasn't been boarded counts as gone, and its "is arriving" with it.
private const val LEFT_AFTER_S = 60L

// The bus a wait is for, as the wait card lists it first: the soonest of its line still to come, which can be an earlier
// trip running late rather than the one the plan names. Never a later one than the plan's, which could miss a change
// after it, and never one canceled for the stop; with none, the plan's own, as it was. Once the plan's own is off the
// stop's board (offBoard), the next one on it.
internal fun waitedDeparture(ride: Transit.Leg, wait: Transit.Leg?, r: Transit.Resolved, now: Long): Transit.Departure {
    val deps = r.tripDepartures(ride, wait, now)
    val planned = deps.firstOrNull { it.tripId == ride.tripId }
        ?: deps.firstOrNull { it.timeUtc >= now - LEFT_AFTER_S && it.status != 3 && r.offBoard(ride, wait, now) }
        ?: Transit.Departure(ride.tripId, ride.dep)
    return deps.filter { it.timeUtc >= now - LEFT_AFTER_S && it.timeUtc <= planned.timeUtc && it.status != 3 }
        .minByOrNull { it.timeUtc } ?: planned
}

// The same for the notification: once the plan's own has gone, the next one of any line the wait offers (lines), as the
// wait card shows by then and the arrival goes by (liveArrival). picked: the rider chose the line themselves. Otherwise
// another line's bus is it when it leaves sooner and gets there no later, as the walk there names it (walkBus) and the wait
// card lists it first: on the platform the notice jumped from the train coming in to the one after it. A line the rider
// picked stays until the bus they picked it for has gone (lineTapped).
internal fun nextWaited(
    ride: Transit.Leg, wait: Transit.Leg?, r: Transit.Resolved, now: Long, gone: Long = 0,
    lines: List<Pair<Transit.Leg, Transit.Leg?>> = listOf(ride to wait), picked: Boolean = true, walking: Boolean = false,
): Transit.Departure {
    val dep = waitedDeparture(ride, wait, r, now)
    val left = gone != 0L && dep.tripId == gone || r.offBoard(ride, wait, now)
    if (!left && (dep.status == 3 || r.stillDue(ride, dep, now)))
        return if (picked || dep.status == 3) dep else marked(soonerLine(ride, dep, lines, r, now, gone) ?: (ride to dep), lines, r, now, gone, walking)
    if (picked) dueOf(ride to wait, r, now, gone).firstOrNull { it.tripId == tapped[ride.tripId] }?.let {
        marks[lines.first().first.tripId] = Mark(ride.tripId, it.tripId, null, now)
        return it
    }
    return lines.flatMap { line -> dueOf(line, r, now, gone).map { line.first to it } }.minByOrNull { it.second.timeUtc }?.let { marked(it, lines, r, now, gone, walking) } ?: dep
}

// A line's departures still to come at the stop.
private fun dueOf(line: Pair<Transit.Leg, Transit.Leg?>, r: Transit.Resolved, now: Long, gone: Long) =
    r.tripDepartures(line.first, line.second, now).filter { (gone == 0L || it.tripId != gone) && r.stillDue(line.first, it, now) && it.status != 3 }

// The bus a wait goes by when another of its lines is the better one now (best). The line it went by stays while its bus is
// about to come, as the rider may have an arm up for it, and until the other has been the better one for MARK_LASTS_S or is
// about to leave itself: the mark went there and back at every report of two buses close to each other. A rider still walking
// hears at once of one that leaves sooner, which they may have to hurry for.
private fun marked(
    best: Pair<Transit.Leg, Transit.Departure>, lines: List<Pair<Transit.Leg, Transit.Leg?>>, r: Transit.Resolved, now: Long, gone: Long, walking: Boolean,
): Transit.Departure {
    if (lines.size < 2) return best.second
    if (marks.size > 200) marks.clear()
    var bus = best.second
    marks.compute(lines.first().first.tripId) { _, last ->
        val was = last?.takeIf { abs(now - it.at) < MARK_KEPT_S && it.line != best.first.tripId }
        // Its bus gone, it's not kept for that line's next one.
        val kept = was?.let { lines.firstOrNull { (o, _) -> o.tripId == was.line } }?.let { dueOf(it, r, now, gone) }
            ?.takeIf { due -> due.any { it.tripId == was.bus } }?.minByOrNull { it.timeUtc }
        val since = was?.doubtSince ?: now
        if (kept == null || walking && best.second.timeUtc < kept.timeUtc ||
            kept.timeUtc - now > MARK_NEAR_S && (best.second.timeUtc - now <= MARK_NEAR_S || now - since >= MARK_LASTS_S)) Mark(best.first.tripId, best.second.tripId, null, now)
        else Mark(was.line, kept.tripId, since, now).also { bus = kept }
    }
    return bus
}

// line: by its ride's trip. bus: the one gone by of it. doubtSince: when another line began to be the better one, null while none is. at: when last asked.
internal class Mark(val line: Long, val bus: Long, val doubtSince: Long?, val at: Long)

internal val marks = java.util.concurrent.ConcurrentHashMap<Long, Mark>()
private const val MARK_NEAR_S = 120L
private const val MARK_LASTS_S = 75L
private const val MARK_KEPT_S = 300L

// The line a wait goes by now, by its ride's trip; null when nothing asked lately.
internal fun markOf(lines: List<Pair<Transit.Leg, Transit.Leg?>>, now: Long): Long? =
    lines.firstOrNull()?.let { marks[it.first.tripId] }?.takeIf { abs(now - it.at) < MARK_KEPT_S }?.line

// The rider picked a line at a stop: the bus they picked it for, its next one there.
internal fun lineTapped(steps: List<Step>, leg: Int, option: Int, r: Transit.Resolved, now: Long, gone: Long) {
    val wait = steps.firstOrNull { it is Step.Wait && it.legIndex == leg } as? Step.Wait ?: return
    val line = boardingChoice(wait.ride, wait.wait, option)
    dueOf(line, r, now, gone).minByOrNull { it.timeUtc }?.let { tapped[line.first.tripId] = it.tripId }
}

// By the picked line's ride's trip: kept in the trip's file too (JourneyFile).
internal val tapped = java.util.concurrent.ConcurrentHashMap<Long, Long>()

// The lines the trip goes by now, as the notification, the wait card's mark, the map's road and the arrival all have them:
// the rider's own picks (chosen), and where they wait or walk to with none, or with the picked one's bus gone, the line of
// the bus the notification counts to (nextWaited).
internal fun goesBy(steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, now: Long, gone: Long): Map<Int, Int> {
    val (leg, lines) = when (val step = steps.getOrNull(current)) {
        is Step.Wait -> step.legIndex to Transit.boardingOptions(step.ride, step.wait)
        is Step.Walk -> step.toLeg to (step.toRide?.let { Transit.boardingOptions(it, step.toWait) } ?: return chosen)
        else -> return chosen
    }
    if (lines.size < 2) return chosen
    val (ride, wait) = lines[boardingIndex(chosen[leg] ?: 0, lines.size)]
    val dep = nextWaited(ride, wait, r, now, gone, lines, leg in chosen, steps[current] is Step.Walk)
    val line = lineOf(dep, listOf(ride to wait) + lines, r, now)?.first
    return if (line == null || line === ride) chosen else chosen + (leg to lines.indexOfFirst { it.first === line })
}

// Of a stop's other lines, the soonest to leave before that departure of the ride's and get off no later than it does.
internal fun soonerLine(
    ride: Transit.Leg, dep: Transit.Departure, lines: List<Pair<Transit.Leg, Transit.Leg?>>, r: Transit.Resolved, now: Long, gone: Long, from: Long = 0,
): Pair<Transit.Leg, Transit.Departure>? = lines.filter { (o, _) -> o.lineId != ride.lineId }.flatMap { (o, w) ->
    r.tripDepartures(o, w, now).filter {
        it.status != 3 && (gone == 0L || it.tripId != gone) && r.stillDue(o, it, now) && it.timeUtc > from && it.timeUtc < dep.timeUtc &&
            it.timeUtc + (o.arr - o.dep) <= dep.timeUtc + (ride.arr - ride.dep)
    }.map { o to it }
}.minByOrNull { it.second.timeUtc }

// Which of a wait's lines a departure is of.
private fun lineOf(dep: Transit.Departure, lines: List<Pair<Transit.Leg, Transit.Leg?>>, r: Transit.Resolved, now: Long) =
    lines.firstOrNull { (o, w) -> o.tripId == dep.tripId || r.tripDepartures(o, w, now).any { it.tripId == dep.tripId } }

// The bus a wait step's notification counts to (nextWaited).
internal fun nextWaited(step: Step.Wait, journey: ActiveJourney, now: Long, gone: Long): Transit.Departure {
    val (ride, wait) = boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0)
    return nextWaited(ride, wait, journey.resolved, now, gone, Transit.boardingOptions(step.ride, step.wait), step.legIndex in journey.chosen)
}

// Whether the alert given under this key is still about where the trip is, or its step is over and it leaves the shade:
// "is arriving" while the rider waits for that ride and it hasn't left, "get off" while on that ride, a turn while
// walking, a missed bus until the trip sees the rider on that ride after all, being off the route until they are back on it.
// A plan that stopped working otherwise and a transfer running out aren't about one step, and stay.
internal fun alertStillDue(key: String, journey: ActiveJourney, current: Int, now: Long, until: Long = 0, fix: Fix? = null): Boolean {
    val leg = key.substringAfter('-').substringBefore('-').toIntOrNull()
    val steps = journey.steps()
    val step = steps.getOrNull(current.coerceIn(0, maxOf(steps.lastIndex, 0)))
    fun waiting() = step is Step.Wait && step.legIndex == leg && run {
        // "Is arriving" is about the plan's own line, whichever is picked by then, unless its key has a bus in it.
        val (ride, wait) = if (key == "wait-$leg") step.ride to step.wait else boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0)
        val next = key.substringAfter("wait-$leg-", "").toLongOrNull()
        val at = if (next == null) waitedDeparture(ride, wait, journey.resolved, now).timeUtc
            else Transit.boardingOptions(step.ride, step.wait).firstNotNullOfOrNull { (o, w) ->
                journey.resolved.tripDepartures(o, w, now).firstOrNull { it.tripId == next }
            }?.timeUtc ?: 0L
        now - at <= LEFT_AFTER_S && !(next == null && journey.resolved.offBoard(ride, wait, now))
    }
    // Told while still waiting too (stillWaiting).
    fun riding() = step is Step.Ride && step.legIndex == leg || step is Step.Wait && step.legIndex == leg
    return when {
        key.startsWith("wait-") -> waiting()
        // Until that bus has left, or the rider is at its stop; sooner once it can't be made (hurryLostAt).
        key.startsWith(HURRY_KEY) -> step is Step.Walk && step.toLeg == leg && Transit.boardingOptions(step.toRide!!, step.toWait).any { (o, w) ->
            journey.resolved.tripDepartures(o, w, now).any { "$HURRY_KEY$leg-${it.tripId}" == key && journey.resolved.stillDue(o, it, now) }
        }
        key.startsWith("ride-") -> riding() && (!getOffEarly(key) || now < until)
        key.startsWith("car-") -> step is Step.Car && step.legIndex == leg
        key.startsWith(TURN_KEY) -> step is Step.Walk
        key.startsWith("leave-") -> leaveStillDue(journey, current, now, until, fix)
        key.startsWith(GONE_KEY) -> key.removePrefix(GONE_KEY).substringBefore('-').toIntOrNull()?.let { gone ->
            val boarded = steps.indexOfFirst { it is Step.Ride && it.legIndex == gone }
            boarded < 0 || current < boarded
        } ?: true
        key.startsWith("replan-off-") -> fix?.isFresh(now) != true || uk.noammm.kav.ui.replanAlert(journey, current, fix, now) != null
        else -> true
    }
}

// The alert of a bus the rider missed (Replan's "gone" failure), followed by the ride's leg.
private const val GONE_KEY = "replan-gone-"

// How near a turn its alert comes: a few steps before it.
private const val TURN_AHEAD_M = 25.0
private const val LAST_STRETCH_M = 1_000.0
// A bus's or a tram's: a kilometre of a jammed street is five minutes, and its stops are a few hundred metres apart.
private const val LAST_STRETCH_BUS_M = 400.0
private const val LAST_STRETCH_S = 90.0
private const val SHORT_HOP_M = 250.0
private const val SILENT_S = 45L
private const val TRAIN_FASTEST = 50f

// How long before getting out of a car its alert comes, and on a drive shorter than that.
private const val CAR_OUT_S = 180L
private const val CAR_OUT_SHORT_S = 60L

// How near the bus after the one that left may be and still be told as arriving: nearer, it is at the stop already.
private const val AT_STOP_S = 30L

// "Is arriving" for the bus a wait goes on to once its own has left without the rider.
private fun nextAlert(step: Step.Wait, dep: Transit.Departure, r: Transit.Resolved, now: Long, gone: Long): TripAlert? {
    if (dep.tripId == gone || dep.timeUtc - now !in AT_STOP_S..90) return null
    val ride = lineOf(dep, Transit.boardingOptions(step.ride, step.wait), r, now)?.first ?: return null
    return arriving("wait-${step.legIndex}-${dep.tripId}", ride, dep.tripId, dep.timeUtc, r, now)
}

internal const val HURRY_KEY = "hurry-"

// The bus gone for at a step (nextBus), and the one after it where that one may be missed.
private fun busesOf(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long): List<WalkBus> =
    nextBus(journey.steps(), current, journey.resolved, journey.chosen, fix, now, gone)?.let { listOfNotNull(it, it.then) }.orEmpty()

// The bus the rider is in time for on the walk or before it, for hurryAlert to know it by among the alerts told
// ("made-<leg>-<trip>").
internal fun walkMade(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long): String? {
    val leg = when (val step = journey.steps().getOrNull(current)) {
        is Step.Start -> step.leave?.legIndex
        is Step.Walk -> step.toLeg
        else -> null
    } ?: return null
    return busesOf(journey, current, fix, now, gone).firstOrNull { it.made == Made.IN_TIME }?.let { "made-$leg-${it.dep.tripId}" }
}

// A bus the rider was in time for on the walk to it (walkMade) that only hurrying makes now, once each.
internal fun hurryAlert(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long, fired: Set<String>): TripAlert? {
    val leg = (journey.steps().getOrNull(current) as? Step.Walk)?.toLeg ?: return null
    val bus = busesOf(journey, current, fix, now, gone).firstOrNull { it.made == Made.HURRY && it.dep.live && "made-$leg-${it.dep.tripId}" in fired } ?: return null
    val r = journey.resolved
    val line = numberSaid(numberOf(bus.ride, bus.dep.tripId, r))
    val at = listOfNotNull(whenLabel(bus.dep.timeUtc, now), r.stopName(bus.ride.fromStop)).joinToString(" · ")
    if (line.isBlank()) return if (r.isTrain(bus.ride)) TripAlert("$HURRY_KEY$leg-${bus.dep.tripId}", T("Hurry to make the train", "מהרו כדי להספיק לרכבת"), at) else null
    val early = bus.dep.staticUtc - bus.dep.timeUtc >= 60
    return TripAlert("$HURRY_KEY$leg-${bus.dep.tripId}", if (early) T("$line is early, hurry", "$line מקדים, מהרו") else T("Hurry to make the $line", "מהרו כדי להספיק ל-$line"),
        at,
        if (early) T("Line $line is early, hurry", "קו $line מקדים, מהרו") else T("Hurry to make line $line", "מהרו כדי להספיק לקו $line"))
}

// Since when the walk's card has the bus of a "Hurry" alert as one that not even hurrying makes, 0 while it doesn't. was: as of the
// last look. The alert leaves the shade once it has lasted MADE_LASTS_S (TripService): it told to hurry for a bus the trip had gone on
// from, until that bus left.
internal fun hurryLostAt(key: String, journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long, was: Long): Long {
    val leg = (journey.steps().getOrNull(current) as? Step.Walk)?.toLeg?.takeIf { key.startsWith("$HURRY_KEY$it-") } ?: return 0
    val buses = busesOf(journey, current, fix, now, gone)
    val lost = buses.firstOrNull()?.made == Made.MISSED && buses.none { it.made != Made.MISSED && "$HURRY_KEY$leg-${it.dep.tripId}" == key }
    return if (!lost) 0 else if (was != 0L) was else now
}

// A line's number, and a train's, which is that train's own: a later one of its line went by the number of the one missed. Another
// train's is the end of its run's key while it reports, and then as it was; "" when it never did.
internal fun numberOf(ride: Transit.Leg, trip: Long, r: Transit.Resolved): String =
    if (trip == ride.tripId || !r.isTrain(ride)) ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
    else r.live.values.firstNotNullOfOrNull { a ->
        a.vehicleId.takeIf { a.tripId == trip && uk.noammm.kav.data.KavLive.routeOf(it) != null }?.substringAfterLast('_', "")?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    } ?: trains[ride.tripId]?.takeIf { it.trip == trip }?.number.orEmpty()

// The train or bus a ride goes by, the plan's or a later one, its number and how much later than the plan's it leaves. dep: when
// the plan's leaves, as its trip's id is the same every day: one missed yesterday had today's get there half an hour late.
internal class Train(val trip: Long, val number: String, val late: Long = 0, val dep: Long = 0) {
    fun of(ride: Transit.Leg) = dep == 0L || abs(dep - ride.dep) < 43_200
}

// By the plan's trip: the one waited for last, which the rider got on, or the one seen to carry them. The notification finds it
// (tripNotice), and all that names the ride asks here. Kept in the trip's file too (JourneyFile).
internal val trains = java.util.concurrent.ConcurrentHashMap<Long, Train>()
internal fun trainOf(ride: Transit.Leg): Long = laterTrain(ride)?.trip ?: ride.tripId
internal fun laterTrain(ride: Transit.Leg): Train? = trains[ride.tripId]?.takeIf { it.trip != ride.tripId && it.of(ride) }

// leaves: when that train does, known while it's waited for. A later bus is theirs only once the trip has put them on it (done), until
// they wait again or another is seen to carry them.
private fun goesByTrain(ride: Transit.Leg, trip: Long, r: Transit.Resolved, leaves: Long? = null) {
    if (!r.isTrain(ride)) { if (leaves != null || trip != trainOf(ride)) trains -= ride.tripId; return }
    if (trains.size > 200) trains.clear()
    trains[ride.tripId] = Train(trip, numberOf(ride, trip, r), leaves?.let { it - ride.dep } ?: trains[ride.tripId]?.takeIf { it.trip == trip && it.of(ride) }?.late ?: 0, ride.dep)
}

private fun arriving(key: String, ride: Transit.Leg, trip: Long, at: Long, r: Transit.Resolved, now: Long): TripAlert? {
    val line = numberSaid(numberOf(ride, trip, r))
    if (line.isBlank() && r.isTrain(ride)) return TripAlert(key, T("Train is arriving", "רכבת מגיעה"), listOfNotNull(r.stopName(ride.fromStop), whenLabel(at, now)).joinToString(" · "))
    if (line.isBlank()) return null
    return TripAlert(key, T("$line is arriving", "$line מגיע"),
        listOfNotNull(r.stopName(ride.fromStop), whenLabel(at, now)).joinToString(" · "), T("Line $line is arriving", "קו $line מגיע"))
}

// The last stretch of a ride, in meters. A GPS speed spike must not stretch it: no train here goes faster than 180 km/h.
private fun lastStretch(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Double =
    max(if (r.isTrain(ride)) LAST_STRETCH_M else LAST_STRETCH_BUS_M, (fix?.takeIf { it.isFresh(now) && it.aboard(ride.shape) }?.speed ?: 0f).coerceAtMost(TRAIN_FASTEST) * LAST_STRETCH_S)

// How far a rider can have come since, at twice the plan's pace, with the last stretch to spare.
private fun reachSince(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long, since: Long): Double = lastStretch(ride, r, fix, now) +
    (now - since) * (2 * pathLength(ride.shape) / (ride.arr - ride.dep).coerceAtLeast(60)).coerceIn(10.0, (if (r.isTrain(ride)) TRAIN_FASTEST else BUS_FASTEST).toDouble())

// Whether they can be about at their stop from the place they were last seen at: neither "get off" nor "now" before that.
private fun canBeThere(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Boolean = fix == null || ride.shape.size < 2 || reachSince(ride, r, fix, now, fix.at) >=
    if (distanceToPath(fix.lat, fix.lon, ride.shape) < 150) pathLength(ride.shape) - RideAlong.of(ride, fix) else fix.distanceTo(ride.shape.last())

internal fun tripAlert(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, gone: Long = 0): TripAlert? {
    // A followed bus is told of once (followAlert).
    if (journey.trip.followsBus) return null
    val steps = journey.steps()
    if (steps.isEmpty()) return null
    val r = journey.resolved
    return when (val step = steps[current.coerceIn(0, steps.lastIndex)]) {
        // Walking: each turn as the rider reaches it, once. Not at a vehicle's speed: the ride's step ends as the bus comes
        // up to the stop, and a bus driving where the walk goes passed its turns with the rider still aboard.
        is Step.Walk -> {
            val at = fix?.takeIf { it.isFresh(now) && it.speed <= 5f } ?: return null
            val (turn, metres) = nextTurn(step.leg, at) ?: return null
            if (metres > TURN_AHEAD_M) null
            else TripAlert("$TURN_KEY${turn.lat},${turn.lon}", turnText(turn, step.leg), walkTo(step, r))
        }
        // In a car: getting out, CAR_OUT_S before it (a minute before on a drive shorter than that). Not by the plan's time
        // while the phone says the car is elsewhere.
        is Step.Car -> {
            val left = uk.noammm.kav.ui.carLeft(step.leg, fix, now)
            val ahead = if (step.leg.arr - step.leg.dep < CAR_OUT_S) CAR_OUT_SHORT_S else CAR_OUT_S
            val elsewhere = fix?.takeIf { it.isFresh(now) }?.let { !uk.noammm.kav.ui.onCarRoad(step.leg, it) } == true
            if (left > ahead || elsewhere) null else {
                val mins = ((left + 30) / 60).coerceAtLeast(1)
                val title = T("Get out in $mins min", "יורדים בעוד ${T.heMin(mins)}")
                val place = step.leg.car?.place.orEmpty()
                if (place.isEmpty()) TripAlert("car-${step.legIndex}", title, T("Get out of the car", "ירידה מהרכב"))
                else TripAlert("car-${step.legIndex}", title, place,
                    if (T.voiceReadsHebrew || place.none { it in '\u0590'..'\u05FF' }) "$title${T.comma}$place" else title)
            }
        }
        is Step.Wait -> {
            // Said once, so not by the timetable while the live times are still asked for.
            if (r.unasked && uk.noammm.kav.data.KavPlan.refreshes(journey.trip)) return null
            val (ride, wait) = boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0)
            val dep = waitedDeparture(ride, wait, r, now)
            // Gone without the rider: the next one is told as it comes too, each once.
            val next = nextWaited(step, journey, now, gone)
            if (next.tripId != dep.tripId || gone != 0L && next.tripId == gone || r.offBoard(ride, wait, now)) return nextAlert(step, next, r, now, gone)
            val at = dep.timeUtc
            val line = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
            when {
                line.isBlank() || dep.status == 3 -> null
                // A line picked after the plan's own was told is told too.
                at - now in 0..90 -> arriving("wait-${step.legIndex}" + if (ride.tripId == step.ride.tripId) "" else "-${dep.tripId}", ride, dep.tripId, at, r, now)
                else -> null
            }
        }
        is Step.Ride -> {
            val ride = boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0).first
            val total = ride.stops.size
            // Their bus and their place on the road as when the phone last spoke, however long ago: another bus of the line, or
            // the clock alone, rang it with the phone still at the stop they got on at, nine stops away.
            val asOf = fix?.at ?: now
            val bus = busOn(ride, r, riderTrip(ride, r, fix, asOf))
            val progress = stopsProgress(ride, r.stops, bus, fix, asOf)
            // A train's next stop can be half an hour away, so the alert also waits for the last stretch: about 90
            // seconds at the current speed, at least a kilometre; 400 m on a bus, where a kilometre crawled along is
            // five minutes. Without every stop's position (saved trips often lack them), the route left must also be
            // shorter than an average gap between stops.
            val located = ride.stops.all { r.stops[it]?.point != null }
            val length = pathLength(ride.shape)
            val by = if (total >= 2) riddenTo(ride, bus, fix, asOf) else null
            val least = if (r.isTrain(ride)) LAST_STRETCH_M else LAST_STRETCH_BUS_M
            val stretch = lastStretch(ride, r, fix, now)
            fun reach(since: Long) = reachSince(ride, r, fix, now, since)
            val within = canBeThere(ride, r, fix, now)
            // By their bus's time, or in step with where they were last seen.
            val soon = alightBy(ride, r, fix, now) - now <= 60
            val nearEnd = within && when {
                // Neither the rider's place nor their vehicle's: by when the ride is due there. The plan's alone comes as early as
                // the ride runs late.
                by == null -> r.alightAt(ride) - now <= 120
                // Nothing heard for a while, as in a tunnel, and they can be there by now: by the time their bus gets there, or the
                // stop comes and goes with no word.
                now - by.at > SILENT_S && soon && length - by.along <= reach(by.at) -> true
                // Going by the vehicle without the rider's own position, the stop before theirs can be half an hour off on a
                // train, so it also waits for the expected arrival there (live, or the plan with its delay) within two minutes.
                fix == null -> total >= 2 && progress >= total - 1f && minutesToAlight(ride, r, null, now) <= 2
                else -> {
                    val left = length - by.along
                    // The stop before theirs behind them; or theirs a short hop away whatever is between, or a minute: told at that
                    // stop, it came ten seconds before theirs.
                    if (located) left <= stretch && progress >= total - 1f || left <= SHORT_HOP_M || left <= 2 * least && soon
                    else left <= min(stretch, length / (total - 1))
                }
            }
            val stop = r.stopName(ride.toStop) ?: journey.endLabel()
            // "The next stop" only when Kav counted every stop to the rider's. Without their positions it goes by
            // distance or time, and a city's last kilometre can hold two or three stops.
            val counted = located && progress >= total - 1f
            val title = if (counted) T("Get off at the next stop", "רדו בתחנה הבאה") else T("Your stop is coming up", "התחנה שלכם מתקרבת")
            // Changing trains there: which platform the next one leaves from, as the ride's card says it.
            val change = platformChange(step, ride, r, journey.chosen)
            when {
                // An English voice can't read the Hebrew most stop names are in. The rider at the door won't open Kav: what
                // comes next goes behind the stop's name, and is left out of the words said, which stay short.
                nearEnd -> TripAlert(
                    "ride-${step.legIndex}", title, listOfNotNull(stop, change ?: afterRide(journey, step, ride, fix, now)).joinToString(" · "),
                    (if (T.voiceReadsHebrew || stop.none { it in '\u0590'..'\u05FF' }) "$title${T.comma}$stop" else title) + (change?.let { ". $it" } ?: ""), stop = ride.toStop,
                )
                else -> null
            }
        }
        else -> null
    }
}
