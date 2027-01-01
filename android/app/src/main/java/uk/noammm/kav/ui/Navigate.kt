@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.noammm.kav.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ShareLocation
import androidx.compose.material3.Icon
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.ConfirmationNumber
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.noammm.kav.KavModel
import uk.noammm.kav.Prefs
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.shownName
import java.util.Date
import kotlin.math.roundToInt
import androidx.compose.material.icons.rounded.OutlinedFlag
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.TripAlert
import uk.noammm.kav.awayText
import uk.noammm.kav.busDue
import uk.noammm.kav.followTitle
import uk.noammm.kav.followsBus
import uk.noammm.kav.goesBy
import uk.noammm.kav.lineTapped
import uk.noammm.kav.markOf
import uk.noammm.kav.stopFollowing
import uk.noammm.kav.stopsAway

private val hm get() = clockFormat()

internal sealed class Step {
    abstract val focus: List<Pair<Double, Double>>

    class Start(
        val label: String, val time: Long, override val focus: List<Pair<Double, Double>>,
        // The first ride, when the trip starts at its stop with no walk to it, with its wait and leg: the card then names
        // that stop, its number and platform, as a walk's card does.
        val board: Transit.Leg? = null, val boardWait: Transit.Leg? = null, val boardLeg: Int = -1,
        // The walk to the first ride and the ride, for the time to leave.
        val leave: LeavePlan? = null,
    ) : Step()
    class Walk(
        val leg: Transit.Leg, val toStop: Int, val toRide: Transit.Leg?,
        override val focus: List<Pair<Double, Double>>,
        // The wait before that ride and the ride's leg, for the option the rider chose there.
        val toWait: Transit.Leg? = null, val toLeg: Int = -1,
        // The place the trip ends at, for the walk that ends it.
        val toName: String? = null,
        // The trip's legs it is made of.
        val legs: IntRange = IntRange.EMPTY,
    ) : Step()
    class Wait(
        val ride: Transit.Leg, val wait: Transit.Leg?, val legIndex: Int,
        override val focus: List<Pair<Double, Double>>,
        // The ride before it, when the rider changes to this one straight off it.
        val after: Transit.Leg? = null,
    ) : Step()
    class Ride(
        val ride: Transit.Leg, val wait: Transit.Leg?, val legIndex: Int,
        override val focus: List<Pair<Double, Double>>,
        // The ride the rider changes to after this one, waiting for it as its own step would.
        val change: Wait? = null,
        // The walk to it in metres (0 with none); null with a stop on the way before it, or no change.
        val changeWalk: Int? = null,
    ) : Step()
    class Taxi(val leg: Transit.Leg, override val focus: List<Pair<Double, Double>>) : Step()
    class Cycle(val leg: Transit.Leg, override val focus: List<Pair<Double, Double>>) : Step()
    // A ride in someone's car (Transit.LegKind.CAR).
    class Car(val leg: Transit.Leg, val legIndex: Int, override val focus: List<Pair<Double, Double>>) : Step()
    class Arrive(
        val label: String, val time: Long, override val focus: List<Pair<Double, Double>>,
        // The walk the trip ends with, when it does: the way the place is seen in Street View.
        val walk: List<Pair<Double, Double>> = emptyList(),
    ) : Step()

    // Which place of the trip it's about: a walk followed anew after a detour makes every step again, each still about the same,
    // and a map the rider has moved by hand stays where they put it.
    val place: Any get() = when (this) {
        is Start -> "start"
        is Walk -> Triple("walk", legs.first, toRide ?: toName)
        is Wait -> "wait" to ride
        is Ride -> "ride" to ride
        is Taxi -> leg
        is Cycle -> leg
        is Car -> leg
        is Arrive -> "arrive"
    }
}

internal fun buildSteps(trip: Transit.Itinerary, fromLabel: String, toLabel: String): List<Step> {
    val all = trip.legs
    val whole = all.flatMap { it.shape }
    val out = ArrayList<Step>()
    out.add(Step.Start(fromLabel, trip.dep, all.firstOrNull { it.shape.isNotEmpty() }?.shape ?: whole, leave = leavePlan(trip)))

    all.forEachIndexed { i, l ->
        when (l.kind) {
            Transit.LegKind.WALK -> {
                val prev = all.getOrNull(i - 1)
                // Walks one after another are one walk, but for the one on from a stop on the way.
                if (prev?.kind == Transit.LegKind.WALK && l.visit == null) return@forEachIndexed
                var mins = 0; var metres = 0; var j = i
                while (j < all.size && all[j].kind == Transit.LegKind.WALK && (j == i || all[j].visit == null)) {
                    mins += all[j].minutes; metres += all[j].meters; j++
                }
                if (mins < 1 && metres <= 30) return@forEachIndexed
                val merged = Transit.Leg(
                    Transit.LegKind.WALK, dep = l.dep, arr = all[j - 1].arr,
                    fromStop = l.fromStop, toStop = all[j - 1].toStop,
                    meters = metres, shape = all.subList(i, j).flatMap { it.shape },
                    turns = all.subList(i, j).flatMap { it.turns }, behind = all.subList(i, j).flatMap { it.behind }, began = l.began,
                )
                val k = (j until all.size).firstOrNull { all[it].kind != Transit.LegKind.WAIT }
                    ?.takeIf { all[it].kind == Transit.LegKind.RIDE }
                // Kav's planner gives a walk no stops of its own: it ends where the next ride boards.
                val to = merged.toStop.takeIf { it >= 0 } ?: k?.let { all[it].fromStop } ?: -1
                out.add(Step.Walk(merged, to, k?.let { all[it] }, merged.shape.ifEmpty { whole },
                    k?.let { all.getOrNull(it - 1)?.takeIf { w -> w.kind == Transit.LegKind.WAIT } }, k ?: -1,
                    toLabel.takeIf { j == all.size }, i until j))
            }
            Transit.LegKind.RIDE -> {
                val wait = all.getOrNull(i - 1)?.takeIf { it.kind == Transit.LegKind.WAIT }
                val j = (i + 1 until all.size).firstOrNull { all[it].kind != Transit.LegKind.WAIT && all[it].kind != Transit.LegKind.WALK }
                val change = j?.takeIf { all[it].kind == Transit.LegKind.RIDE }?.let {
                    Step.Wait(all[it], all.getOrNull(it - 1)?.takeIf { w -> w.kind == Transit.LegKind.WAIT }, it, all[it].shape.take(1))
                }
                val between = change?.let { all.subList(i + 1, it.legIndex + 1) }?.takeIf { b -> b.none { it.visit != null } }
                // Straight off another ride: only waiting, or a step or two inside the station, between them.
                val before = (i - 1 downTo 0).firstOrNull { k ->
                    val b = all[k]
                    b.kind != Transit.LegKind.WAIT && !(b.kind == Transit.LegKind.WALK && (b.pathway || (b.minutes < 1 && b.meters <= 30)))
                }?.let(all::get)?.takeIf { it.kind == Transit.LegKind.RIDE }
                out.add(Step.Wait(l, wait, i, l.shape.take(1).ifEmpty { whole }, before))
                out.add(Step.Ride(l, wait, i, l.shape.ifEmpty { whole }, change,
                    between?.filter { it.kind == Transit.LegKind.WALK }?.sumOf { it.meters }))
            }
            Transit.LegKind.TAXI -> out.add(Step.Taxi(l, l.shape.ifEmpty {
                listOfNotNull(l.taxiPickup, l.taxiDropoff)
            }))
            Transit.LegKind.BIKE -> out.add(Step.Cycle(l, l.shape.ifEmpty { whole }))
            Transit.LegKind.CAR -> out.add(Step.Car(l, i, l.shape.ifEmpty { whole }))
            else -> {}
        }
    }
    // A followed bus: only the wait for it.
    if (trip.followsBus) return out.filterIsInstance<Step.Wait>()
    out.add(Step.Arrive(toLabel, trip.arr, all.lastOrNull { it.shape.isNotEmpty() }?.shape ?: whole,
        all.takeLastWhile { it.kind == Transit.LegKind.WALK }.flatMap { it.shape }))
    (out.getOrNull(1) as? Step.Wait)?.let { first ->
        out[0] = Step.Start(fromLabel, trip.dep, out[0].focus, first.ride, first.wait, first.legIndex, leavePlan(trip))
    }
    return out
}

// A destination changed on the way (the ride card's stop list, "Change destination to here"): the legs up to that
// ride, the ride itself ending at the stop picked. Its arrival there is the plan's, at the plan's pace (the ride card's
// times with nothing live), so the live times and delays that move a ride's plan move this one as they move any other;
// its route line ends at the stop, so what follows it, the camera's focus and where "arrived" is measured from
// (stepTarget) all mean the new end. A stop a line of the ride doesn't stop at leaves that line as it was.
internal fun Transit.Leg.cutAt(stop: Int, r: Transit.Resolved): Transit.Leg {
    val plan = Transit.Resolved(r.lines, r.stops, r.routeTypes)
    fun shorter(l: Transit.Leg): Transit.Leg {
        val i = l.stops.indexOf(stop)
        if (i < 1 || i == l.stops.lastIndex) return l
        val at = rideTimes(l, plan, null, r.stops, null, 0).getOrNull(i)?.utc ?: l.arr
        val point = r.stops[stop]?.point
        // The road up to the stop as the ride goes: a road that passes near it twice, round a loop, ends at its own pass.
        val along = if (point != null && l.shape.size >= 2) stopAlongs(l) { r.stops[it]?.point }.getOrNull(i) else null
        val line = if (point != null && along != null) roadTo(l.shape, along) + point else l.shape
        return l.copy(toStop = stop, stops = l.stops.subList(0, i + 1), arr = at, shape = line, alternatives = emptyList())
    }
    val own = shorter(this)
    return if (alternatives.isEmpty()) own else own.copy(alternatives = alternatives.map(::shorter))
}

// A road from its start to metres along it.
private fun roadTo(path: List<Pair<Double, Double>>, metresAlong: Double): List<Pair<Double, Double>> {
    val out = arrayListOf(path.first())
    var walked = 0.0
    for (i in 0 until path.lastIndex) {
        walked += metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        if (walked >= metresAlong) break
        out += path[i + 1]
    }
    pointAlong(path, metresAlong)?.let { out += it }
    return out
}

// The shortened trip and its steps, made once for a trip, its change and the line the rider is on: the trip's service,
// notice and alerts each ask for them on every location fix. Nothing in the trip is live, so a journey refreshed with new
// live times keeps it, the same trip object, as an unchanged trip keeps its own. The end's name is read each time (the
// stop's name in Kav's language can come only once the timetable is loaded, after a restart): the steps are made again
// when it changes.
private class CutCache(
    val trip: Transit.Itinerary, val cut: uk.noammm.kav.DestCut, val pick: Int,
    val out: Transit.Itinerary, val label: String, val steps: List<Step>,
)
@Volatile private var cutCache: CutCache? = null

private fun ActiveJourney.cacheCut(c: uk.noammm.kav.DestCut): CutCache {
    val pick = chosen[c.leg] ?: 0
    val kept = cutCache?.takeIf { it.trip === trip && it.cut == c && it.pick == pick }
    val out = kept?.out ?: run {
        val leg = trip.legs.getOrNull(c.leg)?.takeIf { it.kind == Transit.LegKind.RIDE } ?: return@run trip
        val ride = leg.cutAt(c.stop, resolved)
        // The line the rider is on, the one whose stops the stop was picked from, ends there; another line of the ride
        // may not stop there at all.
        val on = boardingChoice(ride, null, pick).first
        if (on.toStop != c.stop) return@run trip
        // When only that line stops there, it stands for the ride, its other lines kept in their places: where the trip
        // ends (Step.Arrive) is its road's end.
        val leg2 = if (ride.toStop == c.stop) ride else on.copy(alternatives = ride.alternatives)
        Transit.Itinerary(
            trip.guid, trip.group, trip.legs.subList(0, c.leg) + leg2, trip.dep, on.arr,
            trip.fare, trip.currency, trip.co2g, trip.accessible, trip.tags, trip.section, trip.sectionId,
            trip.singleFares, trip.provider, trip.policy,
        )
    }
    val label = if (out === trip) toLabel else resolved.stop(c.stop)?.shown() ?: toLabel
    if (kept != null && kept.label == label) return kept
    return CutCache(trip, c, pick, out, label, buildSteps(out, fromLabel, label)).also { cutCache = it }
}

// The trip as it is with its destination changed on the way, or as it was when there's no change (or the stop isn't
// on the ride any more, after the plan was refreshed: the change is left behind rather than cutting another leg).
internal fun ActiveJourney.cutTrip(): Transit.Itinerary = cut?.let { cacheCut(it).out } ?: trip

// Where the trip ends as the rider changed it: that stop's name, else the place it was planned to.
internal fun ActiveJourney.endLabel(): String = cut?.let { cacheCut(it).label } ?: toLabel

// The trip's steps with a destination change on the way applied. Everywhere the trip is followed (the navigation
// screen, its service and notification, alerts, paying, what extensions are told) sees the same shortened route.
internal fun ActiveJourney.steps(): List<Step> = cut?.let { cacheCut(it).steps } ?: buildSteps(trip, fromLabel, toLabel)

// The destination the rider changed to is gone from the plan as it was refreshed (the stop isn't on the ride any
// more), so the trip goes on to where it was planned: said once, rather than the change quietly doing nothing.
internal fun cutLostAlert(journey: ActiveJourney): TripAlert? {
    val c = journey.cut ?: return null
    if (journey.cutTrip() !== journey.trip) return null
    val stop = journey.resolved.stop(c.stop)?.shown()
    return TripAlert("cut-lost",
        T("Back to the planned destination", "חזרה ליעד המתוכנן"),
        if (stop != null) T("The updated route doesn't stop at $stop.", "המסלול המעודכן לא עוצר ב$stop.")
        else T("The updated route doesn't stop there.", "המסלול המעודכן לא עוצר שם."))
}

// Waiting for a train: paid at the station's gates, unless the rider is already inside, off another train.
// What the top bar offers of the trip's paying: the ride's ticket whenever Kav has read it, and Pay only where the card in
// sight has no pay control of its own. A train is paid at the gates by the start, walk and wait cards' own row, in sight,
// and a change between trains is already inside them: the bar never offers paying for one. A bus or a light rail ride has
// no such row before it's boarded, and aboard, the ride card's scrolls away with its stops.
internal fun barPay(pay: uk.noammm.kav.TripPay?): uk.noammm.kav.TripPay? =
    pay?.takeIf { it.ticket != null || it.section != RavPass.Section.TRAIN }

internal fun paysAtGates(step: Step.Wait, ride: Transit.Leg, r: Transit.Resolved): Boolean =
    RavPass.section(ride, r) == RavPass.Section.TRAIN && step.after?.let { RavPass.section(it, r) } != RavPass.Section.TRAIN

// Where a walk step goes: its stop, or the place the trip ends at.
internal fun walkTo(step: Step.Walk, r: Transit.Resolved): String =
    r.stop(step.toStop)?.shown() ?: step.toName ?: T("your stop", "התחנה שלכם")

// A boarding option's outline: the chosen line stands out (white on the dark looks, the strong grey on the light one)
// and the rest stay muted. K.border is white on the dark looks, so it can't be the muted one there.
internal fun choiceOutline(picked: Boolean): Color =
    if (picked) K.accentInk else K.borderStrong

// The option a stored choice means: that one while the leg still offers it, else the first (a refreshed plan can offer
// fewer lines). The card's outline and the planned ride both go by it, so they never disagree.
internal fun boardingIndex(pick: Int, count: Int): Int = if (pick in 0 until count) pick else 0

internal fun boardingChoice(
    ride: Transit.Leg,
    wait: Transit.Leg?,
    pick: Int,
): Pair<Transit.Leg, Transit.Leg?> {
    val options = Transit.boardingOptions(ride, wait)
    return options[boardingIndex(pick, options.size)]
}

internal fun chosenLegs(trip: Transit.Itinerary, chosen: Map<Int, Int>): List<Transit.Leg> =
    trip.legs.mapIndexed { i, l ->
        if (l.kind != Transit.LegKind.RIDE) l else boardingChoice(
            l, trip.legs.getOrNull(i - 1)?.takeIf { it.kind == Transit.LegKind.WAIT }, chosen[i] ?: 0,
        ).first
    }

// When the trip gets there as things stand. On board, the time left on the ride and the plan after it, by the same
// times the ride's card counts down; otherwise the plan, moved by how far its last ride runs from it.
internal fun tripArrival(
    trip: Transit.Itinerary, r: Transit.Resolved, chosen: Map<Int, Int>,
    riding: Transit.Leg? = null, fix: Fix? = null, now: Long = 0, boarding: Pair<Transit.Leg, Transit.Leg?>? = null,
    // Every line the wait for that bus offers, as its card lists them: boarding's alone when not given.
    lines: List<Pair<Transit.Leg, Transit.Leg?>> = listOfNotNull(boarding),
    // The bus that left without the rider (rideGone), by its trip; and how long the trip waits after the ride waited for
    // now, which a later bus there takes up before it makes the trip any longer.
    // reach: when a rider on the walk to that bus gets to its stop; 0 when not known, or there.
    gone: Long = 0, spare: Long = 0, reach: Long = 0,
): Long {
    if (riding != null) return now + secondsToAlight(riding, r, fix, now) + (trip.arr - planArr(trip, riding))
    val last = chosenLegs(trip, chosen).lastOrNull { it.kind == Transit.LegKind.RIDE }
    val planned = if (last == null) trip.arr else trip.arr + (r.alightAt(last) - planArr(trip, last))
    val next = boarding?.let { (ride, wait) -> waitedOn(ride, wait, lines, r, now, gone, reach) }?.takeUnless { it.own }
        ?.let { it.off(r) - planArr(trip, boarding.first) }
    // The last ride's own bus not the one taken any more, its times say nothing.
    if (next != null && boarding.first.tripId == last?.tripId) return trip.arr + next
    val later = ((next ?: 0L) - spare).coerceAtLeast(0)
    return if (later == 0L) planned else maxOf(planned, trip.arr + later)
}

// When the plan has the rider off a ride, which the trip's own arrival goes by: another of its lines, picked in its place, gets
// there at a time of its own. A ride the trip ends with ends when the trip does.
private fun planArr(trip: Transit.Itinerary, ride: Transit.Leg): Long =
    trip.legs.firstOrNull { it.kind == Transit.LegKind.RIDE && ride in it.options }?.let { if (it === trip.legs.last()) trip.arr else it.arr } ?: ride.arr

// When the trip gets there now, as the top bar shows it: from the bus ridden, else from the bus waited for next, and on
// the walk that ends it from what is left of that walk, whichever bus brought the rider there.
internal fun liveArrival(
    trip: Transit.Itinerary, steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>,
    fix: Fix?, now: Long, gone: Long = 0,
): Long {
    // A followed bus's is at the rider's stop.
    if (trip.followsBus) return busDue(trip, r, now).timeUtc
    val chosen = goesBy(steps, current, r, chosen, now, gone)
    val here = fix?.takeIf { it.isFresh(now) }
    val step = steps.getOrNull(current)
    if (step is Step.Walk && steps.drop(current + 1).all { it is Step.Arrive }) {
        if (here != null) return walkEnds(step.leg, here, now)
        // The position lost on the way, as indoors: as it was when last seen on that walk.
        fix?.takeIf { WalkAlong.of(step.leg).begun || distanceToPath(it.lat, it.lon, step.leg.shape) < ON_WALK_M + it.slack }
            ?.let { return maxOf(now, walkEnds(step.leg, it, it.at)) }
    }
    if (here != null && step is Step.Arrive && step.focus.lastOrNull()?.let { here.distanceTo(it) < THERE_M } == true) return now
    val riding = (step as? Step.Ride)
        ?.let { boardingChoice(it.ride, it.wait, chosen[it.legIndex] ?: 0).first }
    if (riding != null) changeArrival(trip, step as Step.Ride, riding, r, fix, now)?.let { return it }
    val next = awaited(trip, steps, current, r, chosen, fix, now)
    val arrive = tripArrival(trip, r, chosen, riding, fix, now, next?.boarding, next?.lines.orEmpty(), gone,
        next?.let { w -> trip.legs.drop(w.legIndex + 1).filter { it.kind == Transit.LegKind.WAIT }.sumOf { it.arr - it.dep } } ?: 0L, next?.reach ?: 0L)
    // Not set out yet, it goes with the time to leave.
    return if (step !is Step.Start) arrive
    else maxOf(arrive, tripEndAt(trip, r, laterThanPlanned(trip, r, chosen, now, left = byItsOwnBus(steps, current, r, chosen, now, gone))))
}

// The ride walked to or waited for next, before any ride: its leg, the line picked there and its wait, every line it offers, and
// when the rider gets to its stop (0 when not known, or there).
internal class Awaited(val legIndex: Int, val boarding: Pair<Transit.Leg, Transit.Leg?>, val lines: List<Pair<Transit.Leg, Transit.Leg?>>, val reach: Long)

internal fun awaited(
    trip: Transit.Itinerary, steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix?, now: Long,
): Awaited? {
    val here = fix?.takeIf { it.isFresh(now) }
    val step = steps.getOrNull(current)
    val waiting = steps.drop(current.coerceAtLeast(0)).takeWhile { it !is Step.Ride }.firstOrNull { it is Step.Wait } as? Step.Wait ?: return null
    val boarding = boardingChoice(waiting.ride, waiting.wait, chosen[waiting.legIndex] ?: 0)
    // On the way to it, on foot or in a car, when the rider gets to its stop: a bus gone by then isn't theirs. On foot by what
    // the walk's card says of it (walkMakes), one that hurrying makes theirs too, and once off the walk as last known; off a car
    // only by more than CHANGE_LATE_S (carFailure). Not known without a fix.
    val reach = if (here == null) 0L else when {
        step is Step.Car -> carOffAt(step.leg, here, now) + walkBetween(trip, step.legIndex, waiting.legIndex) - CHANGE_LATE_S
        step is Step.Walk && step.toLeg == waiting.legIndex ->
            (walkReach(step, here, now) ?: walkEnds(step.leg, here, now).takeIf { WalkAlong.of(step.leg).begun })
                ?.let { walkMakes(step, it, now, r.isTrain(boarding.first)) } ?: 0L
        else -> 0L
    }
    return Awaited(waiting.legIndex, boarding, Transit.boardingOptions(waiting.ride, waiting.wait), reach)
}

// Whether that time goes by a live one, for its color: the last ride's bus is reported, or the rider is on it. By the next bus
// (waitedOn, changeBus), that one's.
internal fun arrivalLive(
    trip: Transit.Itinerary, steps: List<Step>, current: Int, r: Transit.Resolved, chosen: Map<Int, Int>, fix: Fix?, now: Long, gone: Long = 0,
): Boolean {
    val last = chosenLegs(trip, chosen).lastOrNull { it.kind == Transit.LegKind.RIDE } ?: return false
    val step = steps.getOrNull(current)
    if (step is Step.Arrive || step is Step.Walk && step.toRide == null) return false
    if (step is Step.Ride && step.change == null) return rideTimes(last, r, riderTrip(last, r, fix, now), r.stops, fix, now).lastOrNull()?.live == true
    val (leg, bus) = if (step is Step.Ride) step.change!!.legIndex to changeBus(trip, step, boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first, r, fix, now)
        else awaited(trip, steps, current, r, chosen, fix, now)?.let { it.legIndex to waitedOn(it.boarding.first, it.boarding.second, it.lines, r, now, gone, it.reach) } ?: (0 to null)
    // A wait on the way that takes up what that bus is late by leaves the arrival to the last ride's.
    if (bus != null && !bus.own && (leg == trip.legs.indexOfLast { it.kind == Transit.LegKind.RIDE } ||
        liveArrival(trip, steps, current, r, chosen, fix, now, gone) != tripArrival(trip, r, chosen))) return bus.live
    return last.tripId != gone && (r.alightLiveAt(last) != null || last.tripId in r.delays)
}

// This near its end, the trip is there (as onStep() has it).
private const val THERE_M = 40.0

internal class WaitedBus(val line: Transit.Leg, val at: Long, val own: Boolean, val live: Boolean = false) {
    // When it gets to the stop the rider gets off at.
    fun off(r: Transit.Resolved): Long = if (own) r.alightAt(line) else at + (line.arr - line.dep)
}

// Waiting for a bus over a minute past its time with nothing saying it's still coming (its own live time at the stop,
// as busGone() reads it), the wait card has left it for the next one it shows, of any line it offers, as the missed
// ride's card counts its next one: its line and when it leaves (now when none is known); till then its own (WaitedBus.own). A
// bus seen leaving without the rider (gone), or off its stop's board (offBoard), is left at once, whatever time it still
// has, and so is one that leaves before the rider can be at the stop (reach). An earlier bus of the line that is still to come
// and that the rider makes goes before its own, as the card and the notification have it (waitedDeparture).
internal fun waitedOn(
    ride: Transit.Leg, wait: Transit.Leg?, lines: List<Pair<Transit.Leg, Transit.Leg?>>, r: Transit.Resolved, now: Long, gone: Long, reach: Long,
): WaitedBus {
    val left = gone != 0L && ride.tripId == gone || r.offBoard(ride, wait, now)
    val own = r.live[Transit.ArrivalKey(ride.fromStop, ride.tripId)]?.departure()
        ?: r.tripDepartures(ride, wait, now).firstOrNull { it.tripId == ride.tripId } ?: Transit.Departure(ride.tripId, ride.dep)
    fun made(d: Transit.Departure) = d.timeUtc >= reach
    // A train may still stand at the station after its time.
    if (!left && made(own) && (own.timeUtc >= now - 60 || r.trainMayStand(ride, now)))
        return r.tripDepartures(ride, wait, now).filter { (gone == 0L || it.tripId != gone) && it.timeUtc >= now - 60 && it.timeUtc < own.timeUtc && made(it) && it.status != 3 }
            .minByOrNull { it.timeUtc }?.let { WaitedBus(ride, it.timeUtc, false, it.live) } ?: WaitedBus(ride, own.timeUtc, true, own.live)
    val (line, next) = lines.flatMap { (o, w) -> r.tripDepartures(o, w, now).map { o to it } }
        .filter { (_, d) -> (!left || d.tripId != gone) && d.timeUtc >= now - 60 && made(d) && d.state != Transit.TimeState.CANCELED }
        // At the stop, of the line the trip goes by there (goesBy).
        .minWithOrNull(compareBy({ reach != 0L || it.first.tripId != markOf(lines, now) }, { it.second.timeUtc })) ?: return WaitedBus(ride, maxOf(now, reach), false)
    return WaitedBus(line, next.timeUtc, false, next.live)
}

@Composable
fun StartButton(onClick: () -> Unit) {
    // On a skin, its main button, with that button's ink.
    val piece = K.skin?.let { it["buttonPrimary"] ?: it["button"] }
    val ink = if (piece != null) piece.ink ?: K.text else K.onAccent
    Row(
        Modifier.heightIn(min = 48.dp).clip(K.capsule)
            .then(if (piece != null) Modifier.skin(piece) else Modifier.background(K.live))
            .clickable(onClick = onClick).padding(horizontal = K.gap5),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.size(13.dp)) {
            val w = size.width; val h = size.height
            drawPath(
                Path().apply {
                    moveTo(w * .18f, h * .12f); lineTo(w * .90f, h * .50f)
                    lineTo(w * .18f, h * .88f); close()
                },
                ink,
            )
        }
        Spacer(Modifier.width(9.dp))
        Text(T("Start", "התחלה"), fontSize = 14.sp, color = ink, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun NavigateScreen(
    model: KavModel,
    trip: Transit.Itinerary,
    r: Transit.Resolved,
    fromLabel: String,
    toLabel: String,
    onStop: () -> Unit,
    onExit: () -> Unit = onStop,
    onPlan: () -> Unit = onExit,
    onShare: () -> Unit = {},
    // The trip's plan open over it: navigation stays as it is underneath, but no card of it is on screen.
    covered: Boolean = false,
) {
    // With Kav away it doesn't tick, and each new position still has the time as it is then: what follows the rider (a
    // detour on a walk) goes by it with the screen off too. Under the trip's plan or the small window's card nobody sees
    // the seconds, and what else goes by it here looks every five.
    val unseen = covered || uk.noammm.kav.Pip.active
    val now = maxOf(rememberNow(if (unseen) 5_000L else 1_000L), System.currentTimeMillis()) / 1000
    val journey = model.activeJourney?.takeIf { it.trip === trip }
    val steps = remember(trip, fromLabel, toLabel, journey?.cut) { journey?.steps() ?: buildSteps(trip, fromLabel, toLabel) }
    // The route with a destination changed on the way: what the map draws, the arrival counted down and the bus
    // followed all mean the shortened trip.
    val shown = remember(trip, journey?.cut) { journey?.cutTrip() ?: trip }
    // Once there, the page says so until it's gone, also as the trip ends and takes the journey with it.
    val there = remember(trip) { arrayOfNulls<ActiveJourney>(1) }
    if (journey != null) there[0] = journey.takeIf { it.arrived > 0 }
    val arrived = there[0]
    val chosen: Map<Int, Int> = journey?.chosen ?: emptyMap()
    fun choose(leg: Int, option: Int) {
        lineTapped(steps, leg, option, r, now, uk.noammm.kav.TripService.goneNow)
        model.activeJourney?.takeIf { it.trip === trip }?.let { model.activeJourney = it.copy(chosen = it.chosen + (leg to option)) }
    }
    val here = model.here
    val fix = model.fix
    // Where the map shows and follows you: the last sharp fix, or a rough one that came well after it.
    val seen = model.roughFix?.takeIf { rough -> fix == null || rough.at > fix.at + 10 } ?: fix
    val currentStep = model.journeyStep.coerceIn(0, steps.lastIndex)
    // The top bar's pay button, for the ride the trip notification pays for (tripPay): its ticket once Kav has read one for
    // it, else the pay app where the card has no pay control of its own (barPay).
    val liveNow = liveTickets()
    val payNow = remember(journey, currentStep, liveNow, Shown.payments, fix) {
        if (journey == null || !Shown.payments) null else barPay(uk.noammm.kav.tripPay(journey, currentStep, liveNow, System.currentTimeMillis(), fix))
    }
    // The current step's ride card has its own pay or ticket button in sight (StepCard onPayInSight).
    var cardPay by remember(currentStep) { mutableStateOf(false) }
    // The ride waited for once seen gone stays so while the trip waits for it (rideGone).
    var goneBefore by remember(trip) { mutableLongStateOf(uk.noammm.kav.TripService.goneNow) }
    val gone = remember(trip, r, chosen, currentStep, fix, now / 5, goneBefore) {
        if (journey == null) 0L else rideGone(goneBefore, steps, currentStep, r, chosen, fix, now)
    }
    SideEffect { goneBefore = gone }
    // The lines it goes by, which the cards, the map and the arrival name (goesBy).
    val goes = remember(trip, steps, r, chosen, currentStep, now, gone) { if (journey == null) chosen else goesBy(steps, currentStep, r, chosen, now, gone) }
    // How much later or sooner than planned its rides ahead go, as the trip's page has them.
    val later = remember(trip, steps, r, chosen, currentStep, fix, now / 5, gone) {
        if (journey == null) null else laterUnderWay(shown, steps, currentStep, r, chosen, goes, fix, now, gone)
    }
    // The ride waited for now, or next before any ride (walking to the stop counts), whichever page is looked at: on the
    // map its bus is the soonest of its line to come. A followed bus is that very one.
    val waitingFor = if (trip.followsBus) null else steps.drop(currentStep).takeWhile { it !is Step.Ride }.firstOrNull { it is Step.Wait }
        ?.let { it as Step.Wait }?.let { boardingChoice(it.ride, it.wait, goes[it.legIndex] ?: 0) }
    KeepPlatforms(shown, r)
    // The vehicle tapped on the map: its card takes the step cards' place until closed.
    var tappedBus by remember(trip) { mutableStateOf<Long?>(null) }
    val noPlaceOn = rideWithNoPlace(steps.getOrNull(currentStep), goes, seen, now)
    val bus = chosenLegs(shown, goes).firstOrNull { it.kind == Transit.LegKind.RIDE && shownArrival(it, waitingFor, r, now, noPlaceOn)?.tripId == tappedBus }
        ?.let { leg -> shownArrival(leg, waitingFor, r, now, noPlaceOn)?.takeIf { it.hasLocation }?.let { leg to it } }
    // The screen stays on while the rider needs it (keepsScreenOn), only with this guidance in front.
    var movedAt by remember(trip, currentStep) { mutableLongStateOf(now) }
    val movedFrom = remember(trip, currentStep) { arrayOf(seen) }
    LaunchedEffect(seen, currentStep) {
        val at = seen ?: return@LaunchedEffect
        val from = movedFrom[0]
        if (from != null && metres(from.lat, from.lon, at.lat, at.lon) < MOVED_ON_M) return@LaunchedEffect
        movedFrom[0] = at
        movedAt = at.at
    }
    val pager = rememberPagerState(initialPage = currentStep) { steps.size }
    // The step's card the trip is leaving, until the cards have gone on: Current step and its room only come to it then, or
    // the button flashed on it and pushed it down as it slid away.
    var leaving by remember { mutableIntStateOf(currentStep) }
    LaunchedEffect(currentStep) { try { pager.animateScrollToPage(currentStep) } finally { leaving = currentStep } }
    // The card on screen, for extensions following the trip: the page the cards settled on, -1 once navigation leaves or
    // while the trip's plan covers it.
    LaunchedEffect(pager, journey != null, covered) {
        if (journey == null || covered) { model.journeyShown = -1; return@LaunchedEffect }
        snapshotFlow { pager.settledPage }.collect { model.journeyShown = it }
    }
    DisposableEffect(pager) { onDispose { model.journeyShown = -1 } }
    // The card the map goes to: the one the cards are on their way to once no finger holds them, so the map sets off with
    // them, not half a second later when they have come to rest.
    val cardHeld by pager.interactionSource.collectIsDraggedAsState()
    var looked by remember { mutableIntStateOf(currentStep) }
    LaunchedEffect(pager) { snapshotFlow { pager.targetPage.takeUnless { cardHeld } }.collect { if (it != null) looked = it } }
    val following = looked == currentStep || steps.getOrNull(currentStep) is Step.Start && looked == currentStep + 1
    val scope = rememberCoroutineScope()
    // Keep timetable failures for this step. An off-route warning clears when the rider returns.
    val needed = remember(trip, r, chosen, currentStep, fix, now / 5, gone, movedAt) {
        val step = steps.getOrNull(currentStep)
        journey != null && keepsScreenOn(step, now, movedAt, due = when (step) {
            is Step.Wait -> uk.noammm.kav.nextWaited(step, journey, now, gone).timeUtc
            is Step.Ride -> now + secondsToAlight(boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first, r, fix, now)
            else -> 0L
        })
    }
    val screenOn = needed && !unseen && model.navigationShown && !model.settingsOpen
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, screenOn) {
        view.keepScreenOn = screenOn
        onDispose { view.keepScreenOn = false }
    }
    val failing = remember(trip, r, chosen, currentStep, fix, now / 5, gone) {
        if (journey == null) null else planFailure(steps, currentStep, trip, r, chosen, fix, now, gone)
    }
    // A missed ride the plan goes on without: a line on its wait card, not the problem card. Not while a problem shows.
    val missed = remember(trip, r, currentStep, fix, now / 5, gone) {
        if (journey == null) null else missedKept(steps, currentStep, trip, r, fix, now, gone)
    }
    // A failure held for its step (retainedFailure) goes once the next bus is there after all.
    var held by remember(trip) { mutableStateOf<Pair<Int, Failure>?>(null) }
    SideEffect { held = if (missed != null) null else retainedFailure(held, currentStep, failing) }
    // By its rides: a walk followed anew is another trip, and asked again about what the rider had said no to.
    var kept by remember(trip.guid, trip.rides) { mutableStateOf(emptySet<String>()) }
    // A walk whose ride can't be made from where the rider went (detour()): asked about as being off the route is.
    var asked by remember(trip, currentStep) { mutableStateOf<Failure?>(null) }
    val failure = (failing ?: held?.takeIf { it.first == currentStep && missed == null }?.second ?: asked)?.takeIf { it.key !in kept }
    var replanning by remember(trip) { mutableStateOf(false) }
    var replanFailed by remember(trip) { mutableStateOf(false) }
    // On a walk, the sharp fixes in a row off the route (offWalk), and off the walk's own path (aside). Far off the
    // route, the card asks; keeping the route there, or where the walk's ride can't be made, keeps it until the rider is
    // back on the route and off it again.
    val walking = steps.getOrNull(currentStep) is Step.Walk
    var offWalk by remember(trip, currentStep) { mutableStateOf(OffWalk()) }
    var aside by remember(trip, currentStep) { mutableStateOf(OffWalk()) }
    if (walking) SideEffect {
        val w = offWalk(offWalk, fix, failing?.kind == Broken.OFF_ROUTE, now)
        if (w != offWalk && w.fixes == 0 && "off-$currentStep" in kept) kept = kept - "off-$currentStep"
        offWalk = w
        val a = offWalk(aside, fix, fix != null && offWalkPath(steps[currentStep], fix), now)
        if (a != aside && a.fixes == 0) { kept = kept - "aside-$currentStep"; asked = null }
        aside = a
    }
    // A small detour on the walk (offWalkPath): the walk follows the rider by itself, with nothing to tap, its ride and
    // the rest of the trip as they were (detour()). Not while a card is up, nor while a vehicle's card is open, whose
    // trip would close it, nor over the trip's plan, which it would close too; one new walk at most every DETOUR_EVERY_S, a failed one included.
    var lastDetour by remember { mutableLongStateOf(0L) }
    var detouring by remember { mutableStateOf(false) }
    val detourDue = walking && journey != null && aside.sure && failing == null && failure == null && "aside-$currentStep" !in kept &&
        !replanning && !detouring && !covered && tappedBus == null && now - lastDetour >= DETOUR_EVERY_S
    LaunchedEffect(detourDue) {
        if (!detourDue) return@LaunchedEffect
        val current = journey ?: return@LaunchedEffect
        val at = fix ?: return@LaunchedEffect
        val step = currentStep
        val own = model.ownWay.points()
        val to = (steps[step] as? Step.Walk)?.let { detourTarget(it, trip) } ?: return@LaunchedEffect
        detouring = true; lastDetour = now
        scope.launch {
            val here = at.lat to at.lon
            val walk = withContext(Dispatchers.IO) { runCatching { walkFromHere(trip, here, to, routeTypesFor(model.filters)) }.getOrNull() }
            detouring = false
            // The trip moved on, or was planned again or ended, while it asked: the walk was for a step no longer there.
            if (model.activeJourney !== current || model.journeyStep != step || walk == null) return@launch
            when (val d = detour(trip, steps, step, walk, here, r, chosen, System.currentTimeMillis() / 1000, own, current.setOut)) {
                is Detour.Follow -> model.activeJourney = current.copy(trip = d.trip, before = current.before + trip, cut = null)
                is Detour.Ask -> asked = d.failure
                null -> {}
            }
        }
    }
    // One tap: the planner's first route from where the failure says, and the trip goes on with it.
    fun replan(f: Failure) {
        val current = model.activeJourney?.takeIf { it.trip === trip } ?: return
        val step = currentStep
        val own = model.ownWay.points()
        replanning = true; replanFailed = false
        scope.launch {
            val next = withContext(Dispatchers.IO) { runCatching { replanned(current, f.from, routeTypesFor(model.filters), step, own = own) }.getOrNull() }
            replanning = false
            // The trip moved on, or was ended, while it planned: the new route was planned for a trip no longer there.
            if (model.activeJourney?.trip !== trip) return@launch
            // Kept while it planned: the rider stays on this route.
            if (f.key in kept) return@launch
            if (next == null) { replanFailed = true; return@launch }
            model.journeyStep = next.second
            model.activeJourney = next.first
            // To its card also from another one looked at, when it's the step the trip was on already.
            pager.animateScrollToPage(next.second)
        }
    }
    // The rider's taps here by name (ext/Actions.kt), and Kav's own of each for Kav.kavAction, set again as the screen
    // changes so they act on the step and the problem shown now.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun tripArgs() = org.json.JSONObject().put("trip", uk.noammm.kav.ext.Slots.trip(shown, r))
    // A problem's times as Kav's warning says them (null when not known): when the rider gets to the change, when the
    // bus they can't take leaves and the next one they can; and that bus, the one the rider chose there.
    fun failureArgs(f: Failure) = tripArgs().put("reason", f.kind.name.lowercase()).put("key", f.key)
        .put("arrive", f.arrive.takeIf { it > 0 } ?: org.json.JSONObject.NULL)
        .put("leaves", f.leaves.takeIf { it > 0 } ?: org.json.JSONObject.NULL)
        .put("next", f.next.takeIf { it > 0 } ?: org.json.JSONObject.NULL)
        .put("missed", f.missed?.let { uk.noammm.kav.ext.Pipeline.legJson(it, r) } ?: org.json.JSONObject.NULL)
    // Under the step dots (nav.banner): the step the rider is on, its kind, and its leg with the leg's index when it has
    // one; and the step card the rider swiped to (shown).
    fun bannerArgs(): org.json.JSONObject {
        val s = steps.getOrNull(currentStep)
        val leg = uk.noammm.kav.ext.TripEvents.legOf(s, chosen)
        return tripArgs().put("step", currentStep).put("kind", uk.noammm.kav.ext.TripEvents.kind(s))
            .put("leg", leg?.let { uk.noammm.kav.ext.Pipeline.legJson(it, r) } ?: org.json.JSONObject.NULL)
            .put("index", uk.noammm.kav.ext.TripEvents.legIndex(s, trip)).put("shown", pager.settledPage)
            // When the trip gets there as its header says: on a later bus than the plan's when the rider can't make that one.
            .put("eta", liveArrival(shown, steps, currentStep, r, chosen, fix, now, gone))
    }
    // The card the rider was on before they tapped a step's dot or the bar over the map: Back goes to it before it leaves the
    // trip. Forgotten once they're on it again, and as the trip goes on to its next step.
    var cardBefore by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(currentStep) { cardBefore = null }
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage.takeIf { !pager.isScrollInProgress } }.collect { if (it == cardBefore) cardBefore = null } }
    fun showStep(step: Int) {
        if (step != pager.targetPage && cardBefore == null) cardBefore = pager.targetPage
        // A bus's card over the steps' makes room for the one asked for.
        tappedBus = null
        scope.launch { pager.animateScrollToPage(step) }
    }
    androidx.activity.compose.BackHandler(!covered && (bus != null || cardBefore != null)) {
        val card = cardBefore
        if (bus != null) tappedBus = null
        else if (card != null) { cardBefore = null; scope.launch { pager.animateScrollToPage(card.coerceIn(steps.indices)) } }
    }
    fun keep(f: Failure) { kept = kept + f.key; replanFailed = false }
    fun stepTapped(step: Int) {
        if (step !in steps.indices) return
        if (!uk.noammm.kav.ext.Actions.take(ctx, "nav.step") { tripArgs().put("step", step).put("current", currentStep).put("steps", steps.size) }) showStep(step)
    }
    fun busTapped(leg: Int, option: Int) {
        if (!uk.noammm.kav.ext.Actions.take(ctx, "nav.board.select") { tripArgs().put("leg", leg).put("option", option) }) choose(leg, option)
    }
    SideEffect {
        uk.noammm.kav.ext.Actions.own("nav.step") { _, a -> a.optInt("step", -1).takeIf { it in steps.indices }?.let(::showStep) }
        uk.noammm.kav.ext.Actions.own("nav.board.select") { _, a -> a.optInt("leg", -1).takeIf { it >= 0 }?.let { choose(it, a.optInt("option", 0)) } }
        uk.noammm.kav.ext.Actions.own("nav.replan") { _, _ -> failure?.let(::replan) }
        uk.noammm.kav.ext.Actions.own("nav.replan.keep") { _, _ -> failure?.let(::keep) }
    }
    fun replanTapped(f: Failure) { if (!uk.noammm.kav.ext.Actions.take(ctx, "nav.replan") { failureArgs(f) }) replan(f) }
    fun keepTapped(f: Failure) { if (!uk.noammm.kav.ext.Actions.take(ctx, "nav.replan.keep") { failureArgs(f) }) keep(f) }

    // The trip's voice (OnTheWayChoices), in a sheet from the header.
    var tripSettings by remember { mutableStateOf(false) }
    var confirmEnd by remember { mutableStateOf(false) }
    // A stop tapped on the ride being ridden, to change the destination to (StepCard's pickStop), awaiting its confirm.
    var cutAsk by remember(trip) { mutableStateOf<uk.noammm.kav.DestCut?>(null) }
    val stopNow = onStop
    val onStop: () -> Unit = { if (Prefs.confirmEndTrip(ctx) && currentStep < steps.lastIndex) confirmEnd = true else stopNow() }
    var voiceChanged by remember { mutableIntStateOf(0) }
    val speaks = remember(voiceChanged) { Prefs.spokenAlerts(ctx) || Prefs.spokenTurns(ctx) }
    val liquid = rememberLiquidBackdrop(mapOnly = true)
    val bottomInset = LocalBottomBarInset.current
    CompositionLocalProvider(LocalLiquidBackdrop provides liquid, LocalMapGlass provides remember { MapGlassArea() }) {
        BoxWithConstraints(Modifier.fillMaxSize().background(K.bg)) {
            val contentHeight = (maxHeight - bottomInset).coerceAtLeast(0.dp)
            val compact = contentHeight < 480.dp
            val narrow = maxWidth < 340.dp
            val panelWidth = (maxWidth * .46f).coerceIn(240.dp, 340.dp).coerceAtMost(maxWidth * .60f)
            // Room for the ride's fixed rows, its stop and the next line, and some of its stops under them on a small screen too.
            val cardHeight = (contentHeight * .30f).coerceIn(200.dp, 240.dp)
            var headerHeight by remember { mutableIntStateOf(0) }
            val mapTop = with(LocalDensity.current) { headerHeight.toDp() }.coerceAtLeast(if (compact) 96.dp else 138.dp)
            // The map goes on up behind the status bar.
            val up = statusBarHeight()
            // Unseen, the map goes on with the rider every five seconds, not at each fix: every step had it drawn again.
            val held = if (unseen) remember(now / 5) { Triple(here, seen, model.heading) } else null
            // Before setting out the map is the first walk's already, going with the rider where they stand by it.
            val mapStep = steps.getOrNull(looked).let { s -> (steps.getOrNull(1) as? Step.Walk)?.takeIf { s is Step.Start } ?: s }
            // Start just tapped, not a trip come back to: the map comes down to the rider from the whole way.
            val flyFrom = remember {
                if (android.os.SystemClock.uptimeMillis() - model.startedAt > START_MS) null
                else shown.legs.flatMap { it.shape }.takeIf { it.size >= 2 }
            }
            NavigateMap(shown, r, mapStep, goes, waitingFor, held?.first ?: here, held?.second ?: seen,
                if (held != null) held.third else model.heading, if (held != null) now / 5 * 5 else now,
                following = following, tapped = tappedBus, onTap = { tappedBus = it },
                on = steps.getOrNull(currentStep),
                begun = journey?.begunBy(steps, currentStep) == true,
                flyFrom = flyFrom, arrived = arrived != null && currentStep == steps.lastIndex,
                modifier = Modifier.behindStatusBar().fillMaxSize().glassBackdrop(liquid),
                contentPadding = if (compact) PaddingValues(top = up + mapTop, end = panelWidth, bottom = bottomInset + 12.dp)
                    else PaddingValues(top = up + mapTop, bottom = cardHeight + 88.dp + bottomInset),
                attribution = compact)
            MapBehindStatusBar()

            val between = if (compact) K.gap2 else K.gap3
            // On a phone on its side a problem in large text can be taller than the screen: it scrolls to its button.
            Column(Modifier.align(Alignment.TopStart).onSizeChanged { headerHeight = it.height }
                .then(if (compact) Modifier.width(maxWidth - panelWidth).heightIn(max = contentHeight).verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth())) {
                KavPart("nav.header", trip, ::tripArgs) { Row(
                    Modifier.fillMaxWidth().padding(horizontal = K.gap4, vertical = K.gap3).glassSurface()
                        .padding(K.gap2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KavIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, T("Back to home", "חזרה לבית"), onExit,
                        tint = K.text)
                    Spacer(Modifier.width(between))
                    Column(Modifier.weight(1f).padding(end = K.gap2)) {
                        val arrive = liveArrival(shown, steps, currentStep, r, chosen, fix, now, gone)
                        // Where it goes; of an address, its street. A bus followed with no trip: its line.
                        val to = placeLabel(journey?.endLabel() ?: toLabel).substringBefore(',')
                        Text(if (trip.followsBus) followTitle(trip, r) else T("To $to", "אל $to"), style = K.type.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        // Not "now" with stops still to go, as the ride's card (minutesOff); and once there, when that was.
                        val riding = steps.getOrNull(currentStep) as? Step.Ride
                        val mins = minsLeft(arrive - now).let { m ->
                            if (m > 0 || riding == null) m else {
                                val ride = boardingChoice(riding.ride, riding.wait, chosen[riding.legIndex] ?: 0).first
                                minutesOff(m, stopsProgress(ride, r.stops, busOn(ride, r, riderTrip(ride, r, fix, now)), fix, now), ride.stops.size)
                            }
                        }
                        val at = arrived?.arrived?.takeIf { currentStep == steps.lastIndex }
                        val live = arrivalLive(shown, steps, currentStep, r, goes, fix, now, gone)
                        LiveText(buildAnnotatedString {
                            if (at == null) append("${leftText(mins)} · ")
                            withStyle(SpanStyle(color = if (at == null && live) K.realtime else K.textSecondary)) { append(hm.format(Date((at ?: arrive) * 1000)).replace(' ', '\u00a0')) }
                        }, style = K.type.subhead.tabular)
                    }
                    // Paid: the ticket and its code in one tap, for an inspector, by the ticket mark Kav's live tickets have. Not yet: the
                    // pay app, as Home's pay button. Never beside the current ride card's own button in sight: one at a
                    // time (Noam, 15 Dec 2026).
                    val barPayNow = payNow?.takeUnless { cardPay && pager.settledPage == currentStep }
                    val lastBarPay = remember { arrayOfNulls<uk.noammm.kav.TripPay>(1) }
                    if (barPayNow != null) lastBarPay[0] = barPayNow
                    androidx.compose.animation.AnimatedVisibility(barPayNow != null,
                        enter = androidx.compose.animation.fadeIn(tween(150)) + androidx.compose.animation.expandHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
                        exit = androidx.compose.animation.fadeOut(tween(120)) + androidx.compose.animation.shrinkHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
                    ) { lastBarPay[0]?.let { pay -> Row {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        val ticket = pay.ticket
                        if (ticket != null) KavIconButton(Icons.Rounded.ConfirmationNumber, T("Show ticket", "הצגת הכרטיס"), { openTicket(null, ticket) }, tint = K.text)
                        else KavIconButton(Icons.Rounded.QrCodeScanner, when (pay.section) {
                            RavPass.Section.TRAIN -> T("Pay at the train station", "תשלום בתחנת הרכבת")
                            RavPass.Section.LIGHT_RAIL -> T("Pay at the light rail station", "תשלום בתחנת הרכבת הקלה")
                            else -> T("Pay for this ride", "תשלום על הנסיעה")
                        }, { RavPass.open(ctx, pay.section, pay.ride) }, tint = K.text)
                        Spacer(Modifier.width(between))
                    } } }
                    // Whether Kav speaks on this trip, at a glance; it opens the trip's voice. The speaker faces the
                    // same way in Hebrew as the one in that sheet. On a very narrow screen it makes room for paying: with
                    // both, where the trip goes had no room to be read.
                    if (!narrow || barPayNow == null) CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                        KavIconButton(if (speaks) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                            T("Voice", "הקראה"), { tripSettings = true }, tint = K.text)
                    }
                    if (!trip.followsBus) {
                        Spacer(Modifier.width(between))
                        KavIconButton(Icons.AutoMirrored.Rounded.FormatListBulleted, T("Show trip plan", "הצגת המסלול"), onPlan,
                            tint = K.text)
                    }
                } }
                if (!compact) {
                    if (steps.size > 1) StepStrip(pager, steps.size, currentStep, ::stepTapped)
                    KavPart("nav.banner", listOf(trip, currentStep, chosen, pager.settledPage), ::bannerArgs, inset = K.gap4,
                        surface = Modifier.padding(top = K.gap2).glassSurface(K.rCard)) {}
                }
                // At the top: the step cards' pager reaches up over what's just above it, and would take its taps.
                // The card unfolds under the dots and folds away when the route is kept or a new one is taken, saying
                // what it said to the end; a problem in another's place changes its words, not the card.
                val problem = failure?.let { ShownProblem(it, replanning, replanFailed) }
                val lastProblem = remember { arrayOfNulls<ShownProblem>(1) }
                if (problem != null) lastProblem[0] = problem
                androidx.compose.animation.AnimatedVisibility(problem != null, enter = problemIn, exit = problemOut) {
                    val shown = problem ?: lastProblem[0] ?: return@AnimatedVisibility
                    KavPart("nav.problem", shown.failure.key, { failureArgs(shown.failure) }) {
                        ReplanCard(shown.failure, r, now, shown.planning, shown.failed,
                            onReplan = { if (problem != null) replanTapped(shown.failure) },
                            onKeep = { if (problem != null) keepTapped(shown.failure) },
                            onReport = { model.openReport(it) })
                    }
                }
            }
            Box((if (compact) Modifier.width(maxWidth - panelWidth) else Modifier.fillMaxWidth())
                // Level with the map's own button at the end, whose room it keeps.
                .padding(top = mapTop + K.gap3, start = K.gap4, end = K.gap4 + 48.dp + K.gap3)) {
                val next = nextBus(steps, currentStep, r, chosen, fix, now, gone).takeIf { failure == null && headerHeight > 0 }
                WalkBusChip(next, r, now) { stepTapped(steps.withIndex().firstOrNull { (i, s) -> i > currentStep && (s is Step.Wait || s is Step.Ride) }?.index ?: currentStep) }
            }

            Column(
                if (compact) Modifier.align(Alignment.CenterEnd).width(panelWidth).fillMaxHeight()
                    .padding(top = K.gap3, bottom = bottomInset)
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = bottomInset),
            ) {
                if (compact) {
                    if (steps.size > 1) StepStrip(pager, steps.size, currentStep, ::stepTapped)
                    KavPart("nav.banner", listOf(trip, currentStep, chosen, pager.settledPage), ::bannerArgs, inset = K.gap4,
                        surface = Modifier.padding(top = K.gap2).glassSurface(K.rCard)) {}
                    Spacer(Modifier.height(K.gap2))
                } else {
                    // The map's credit sits in the right corner just above the card, whatever the card's height or the
                    // language's direction.
                    MapAttribution(Modifier.align(AbsoluteAlignment.Right).absolutePadding(right = K.gap3 + 6.dp, bottom = 3.dp))
                }
                androidx.compose.animation.AnimatedContent(
                    targetState = bus,
                    contentKey = { it != null },
                    transitionSpec = {
                        (androidx.compose.animation.slideInVertically(tween(260)) { it } + androidx.compose.animation.fadeIn(tween(200))) togetherWith
                            (androidx.compose.animation.slideOutVertically(tween(220)) { it } + androidx.compose.animation.fadeOut(tween(160)))
                    },
                    modifier = if (compact) Modifier.weight(1f) else Modifier,
                    contentAlignment = Alignment.BottomCenter,
                    label = "busCard",
                ) { showing ->
                if (showing != null) {
                    VehicleCard(showing.second, showing.first, r, now, Modifier.padding(horizontal = K.gap4).padding(bottom = K.gap3)
                        .heightIn(max = if (compact) contentHeight else (contentHeight - mapTop - K.gap6).coerceAtLeast(cardHeight)).wrapContentHeight(Alignment.Bottom),
                        onReport = { model.openReport(it) }) { tappedBus = null }
                } else Column(if (compact) Modifier.fillMaxHeight() else Modifier) {
                // Lower while a problem's card at the top leaves less room, rather than over its button.
                val ceiling = with(LocalDensity.current) { (contentHeight - mapTop - 88.dp - K.gap6).coerceIn(80.dp, cardHeight).roundToPx() }
                val pageHeights = remember(steps) { mutableStateMapOf<Int, Int>() }
                val cards = remember { TouchedCards() }
                cards.Settle(pager)
                val stretch = androidx.compose.foundation.rememberOverscrollEffect()
                val rests = atRest(pager, stretch)
                val area = LocalMapGlass.current
                CompositionLocalProvider(LocalMapGlass provides remember(area, rests) { area?.let { MapGlassArea(it.maps, rests) } }) { HorizontalPager(
                    state = pager,
                    overscrollEffect = stretch,
                    modifier = (if (compact) Modifier.weight(1f)
                        else Modifier.pageSized(pager, pageHeights, ceiling, bottom = true)).then(cards.only),
                    contentPadding = PaddingValues(horizontal = K.gap4),
                    pageSpacing = K.gap2,
                    verticalAlignment = Alignment.Bottom,
                    beyondViewportPageCount = 1,
                ) { page ->
                    Column(Modifier.fillMaxWidth().onSizeChanged { pageHeights[page] = it.height }.animateContentSize(spring(dampingRatio = 1f, stiffness = 500f))) {
                        if (page != leaving) CurrentStepButton(page, currentStep, shown = page == pager.targetPage, modifier = Modifier.touched(cards, page to 0)) { stepTapped(currentStep); cardBefore = null }
                        Box(Modifier.touched(cards, page to 1)) {
                            KavPart("nav.card", page to (page == currentStep), { tripArgs().put("step", page).put("current", currentStep) }) {
                                StepCard(
                                    steps[page], r, active = page == currentStep, now = now,
                                    chosen = goes, picks = chosen, fix = fix,
                                    walkFix = seen.takeIf { journey != null },
                                    onChoose = ::busTapped,
                                    pickStop = { leg, stop -> cutAsk = uk.noammm.kav.DestCut(leg, stop) },
                                    pay = Shown.payments,
                                    report = { model.openReport(it) },
                                    tripArgs = ::tripArgs,
                                    waitNote = if (failure != null) null else missed?.takeIf { it.step == page }?.line,
                                    gone = gone,
                                    later = later.takeIf { page > currentStep },
                                    ready = if (page > currentStep) changeReady(shown, steps[page], later) else 0,
                                    arrive = liveArrival(shown, steps, currentStep, r, chosen, fix, now, gone),
                                    arriveLive = arrivalLive(shown, steps, currentStep, r, goes, fix, now, gone),
                                    arrived = arrived,
                                    onPayInSight = if (page == currentStep) ({ cardPay = it }) else null,
                                    busOnMap = true,
                                )
                            }
                        }
                    }
                } }
                Row(Modifier.padding(horizontal = K.gap4, vertical = K.gap3), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                    if (!trip.followsBus) ShareTripButton(uk.noammm.kav.LiveShare.on, onShare)
                    Row(
                        Modifier.weight(1f).heightIn(min = 52.dp).glassSurface(K.pill(26.dp))
                            .clickable(role = Role.Button, onClick = onStop),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, tint = K.critical, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(K.gap2))
                        Text(if (trip.followsBus) stopFollowing() else T("End trip", "סיום נסיעה"), style = K.type.bodyStrong, color = K.critical)
                    }
                }
                }
                }
            }
            if (confirmEnd) AskPopup(T("End the trip?", "לסיים את הנסיעה?"), T("The route won't be kept.", "המסלול לא יישמר."),
                T("End trip", "סיום נסיעה"), { confirmEnd = false; stopNow() }, T("Keep going", "להמשיך"), { confirmEnd = false }, ends = true)
            // "Change destination to here" (the ride's stop list): confirming ends the trip at the stop picked; keeping
            // the route (dismiss, Cancel) leaves the trip exactly as it was.
            cutAsk?.let { asked ->
                val stop = r.stop(asked.stop)?.shown().orEmpty()
                AskPopup(T("End the trip at $stop?", "לסיים את הנסיעה ב$stop?"), T("The rest of the route won't be kept.", "שאר המסלול לא יישמר."),
                    T("End there", "לסיים שם"), {
                        cutAsk = null
                        model.activeJourney?.takeIf { it.trip === trip }?.let { model.activeJourney = it.copy(cut = asked) }
                    }, T("Cancel", "ביטול"), { cutAsk = null }, ends = true)
            }
            if (tripSettings) BottomSheet({ tripSettings = false }, scrolls = true) { close ->
                SheetHeader(T("Voice", "הקראה"), { close { tripSettings = false } })
                OnTheWayChoices { voiceChanged++ }
            }
        }
    }
}

// The trip's sharing beside End trip: a round button, and while the trip is shared live (LiveShare) a filled one that says
// so for as long as someone can see where the rider is.
@Composable
private fun ShareTripButton(live: Boolean, onClick: () -> Unit) {
    val fill by animateColorAsState(if (live) K.accent else K.accent.copy(alpha = 0f), tween(220), label = "shareFill")
    val ink by animateColorAsState(if (live) K.onAccent else K.text, tween(220), label = "shareInk")
    val label = if (live) T("Sharing live", "משותפת בזמן אמת") else T("Share trip", "שיתוף נסיעה")
    Row(
        Modifier.heightIn(min = 52.dp).widthIn(min = 52.dp).glassSurface(K.pill(26.dp)).clip(K.capsule).background(fill)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label }
            .animateContentSize(spring(dampingRatio = 1f, stiffness = 500f)).padding(horizontal = K.gap4),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        androidx.compose.animation.Crossfade(live, animationSpec = tween(200), label = "shareIcon") {
            Icon(if (it) Icons.Rounded.ShareLocation else Icons.Rounded.Share, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        }
        if (live) Text(T("Sharing", "בשיתוף"), Modifier.padding(start = K.gap2), style = K.type.bodyStrong, color = ink, maxLines = 1)
    }
}

// The problem the card shows, as it was when last shown: a card that leaves still says it.
private class ShownProblem(val failure: Failure, val planning: Boolean, val failed: Boolean)

// The card and its lines come and go as anything does in place (docs/DESIGN.md, 4.1), unfolding from their top edge.
internal val problemIn = androidx.compose.animation.expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top) +
    androidx.compose.animation.fadeIn(tween(200, delayMillis = 60))
internal val problemOut = androidx.compose.animation.shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top) +
    androidx.compose.animation.fadeOut(tween(120))

// The plan stopped working: why, and a new route from here in one tap; the close button keeps the route. A bus gone may
// have driven past the rider: the flag reports it, the ride filled in as Kav knew it when it went.
@Composable
private fun ReplanCard(
    failure: Failure, r: Transit.Resolved, now: Long, planning: Boolean, failed: Boolean,
    onReplan: () -> Unit, onKeep: () -> Unit, onReport: (ReportFor) -> Unit,
) {
    val report = remember(failure.key) {
        failure.missed?.takeIf { failure.kind == Broken.GONE }?.let { rideReport(it, r, busOn(it, r, it.tripId), failure.leaves) }
    }
    Column(Modifier.padding(horizontal = K.gap4).padding(top = K.gap2).fillMaxWidth().glassSurface(K.rCard).padding(K.gap3)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = K.critical, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(K.gap2))
            ChangingText(failureTitle(failure, r), Modifier.weight(1f)) { Text(it, style = K.type.bodyStrong, color = K.text) }
            if (report != null) {
                ReportButton { onReport(report) }
                Spacer(Modifier.width(K.gap2))
            }
            KavIconButton(Icons.Rounded.Close, T("Keep this route", "להישאר במסלול הזה"), onKeep, size = 36.dp)
        }
        // A problem in another's place may have this line where the other had none, or none where it had one.
        val text = failureText(failure, r, now)
        val lastText = remember { arrayOfNulls<String>(1) }
        if (text != null) lastText[0] = text
        androidx.compose.animation.AnimatedVisibility(text != null, enter = problemIn, exit = problemOut) {
            LiveText(text ?: lastText[0].orEmpty(), style = K.type.subhead, color = K.textSecondary)
        }
        Spacer(Modifier.height(K.gap2))
        // As the asking ends, so the line under the button stays the same while it goes.
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val offline = remember(planning) { !uk.noammm.kav.hasNetwork(ctx) }
        val words = replanWords(failure, offline)
        Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(K.capsule).background(K.live)
                    .clickable(enabled = !planning, role = Role.Button, onClick = onReplan).padding(horizontal = K.gap3),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                // While the planner is asked, the words stay and a spinner opens beside them, as on Kav's own buttons.
                androidx.compose.animation.AnimatedVisibility(
                    planning,
                    enter = androidx.compose.animation.fadeIn(tween(150)) + androidx.compose.animation.expandHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
                    exit = androidx.compose.animation.fadeOut(tween(120)) + androidx.compose.animation.shrinkHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spinner(16.dp, track = K.onAccent.copy(alpha = .25f), arc = K.onAccent)
                        Spacer(Modifier.width(K.gap2))
                    }
                }
                ChangingText(words.button) { Text(it, style = K.type.bodyStrong.tabular, color = K.onAccent, maxLines = 1) }
            }
        }
        androidx.compose.animation.AnimatedVisibility(failed, enter = problemIn, exit = problemOut) {
            Text(words.failed, style = K.type.subhead, color = K.critical, modifier = Modifier.padding(top = K.gap1))
        }
    }
}

// shown: the page is the one the pager is going to. The button keeps its room while it fades: the
// page is anchored to the bottom, so a height that came and went with the swipe made the card jump up and down.
@Composable
internal fun CurrentStepButton(page: Int, current: Int, shown: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var back by remember { mutableStateOf(page > current) }
    if (page != current) back = page > current
    if (page == current) return
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) 200 else 150), label = "currentStepButton")
    Row(Modifier.fillMaxWidth().padding(bottom = K.gap2).graphicsLayer { this.alpha = alpha }
        .then(if (shown) Modifier else Modifier.clearAndSetSemantics { }),
        horizontalArrangement = if (back) Arrangement.Start else Arrangement.End) {
        Row(
            modifier.heightIn(min = 48.dp).glassSurface(K.pill(24.dp), glass = { if (alpha > 0f) 1f else 0f })
                .clickable(enabled = shown, role = Role.Button, onClick = onClick)
                .padding(horizontal = K.gap3, vertical = K.gap2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(K.gap2),
        ) {
            if (back) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = null, tint = K.text, modifier = Modifier.size(20.dp))
            Text(T("Current step", "השלב הנוכחי"), style = K.type.subhead, color = K.text, fontWeight = FontWeight.Medium)
            if (!back) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.text, modifier = Modifier.size(20.dp))
        }
    }
}

// The step cards' pager takes touches on its cards and its Current step button only: the room around them (above a card
// shorter than the one beside it, beside the button) is the map's, for a drag to move the map. A layer clipped to
// where the cards are is what a touch misses the pager by, made again in the same layout pass whenever a card moves or
// changes size, so it's right the moment a card is switched to. While the cards slide it's off, and the pager takes its
// whole box as before. (Once it waited for the cards to rest a moment, and a drag right after switching cards still
// moved them.)
private class TouchedCards {
    val placed = HashMap<Any, LayoutCoordinates>()
    val rects = HashMap<Any, Rect>()
    var host: LayoutCoordinates? = null
    var sliding = true
    var region by mutableStateOf<Shape?>(null)

    val only = Modifier.onGloballyPositioned { val first = host == null; host = it; if (first) rebuild() }
        .graphicsLayer { region.let { s -> clip = s != null; shape = s ?: RectangleShape } }

    fun rebuild() {
        val h = host?.takeIf { it.isAttached }
        if (sliding || h == null) { region = null; return }
        val path = Path()
        for (at in placed.values) if (at.isAttached) path.addRect(h.localBoundingBoxOf(at, clipBounds = false).inflate(1f))
        region = GenericShape { _, _ -> addPath(path) }
    }

    // One laid out again in the same place (its text changing as the rider moves, every second) changes nothing.
    fun put(key: Any, at: LayoutCoordinates) {
        placed[key] = at
        val r = host?.takeIf { it.isAttached && at.isAttached }?.localBoundingBoxOf(at, clipBounds = false)
        if (r != null && rects[key] == r) return
        if (r != null) rects[key] = r
        rebuild()
    }

    fun drop(key: Any) { rects.remove(key); if (placed.remove(key) != null) rebuild() }

    @Composable
    fun Settle(pager: PagerState) {
        LaunchedEffect(pager) {
            snapshotFlow { pager.isScrollInProgress || kotlin.math.abs(pager.currentPageOffsetFraction) > 0.001f }.collect {
                sliding = it
                rebuild()
            }
        }
    }
}

private fun Modifier.touched(cards: TouchedCards, key: Any): Modifier = composed {
    DisposableEffect(cards, key) { onDispose { cards.drop(key) } }
    onGloballyPositioned { cards.put(key, it) }
}

@Composable
// The pager's page is read here, so only the strip is composed again as a slide passes from one page to the next.
private fun StepStrip(pager: PagerState, count: Int, live: Int, goTo: (Int) -> Unit) {
    val current = pager.currentPage
    Row(
        Modifier.fillMaxWidth().padding(horizontal = K.gap4).height(48.dp).glassSurface(K.pill(24.dp))
            .padding(horizontal = K.gap1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // From the card it is going to: each of a few quick taps goes on by one.
        Arrow(back = true, enabled = current > 0) { goTo(pager.targetPage - 1) }
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (i in 0 until count) {
                val on = i == current
                Box(
                    Modifier.weight(1f).height(44.dp)
                        .semantics { contentDescription = T("Step ${i + 1} of $count", "שלב ${i + 1} מתוך $count"); selected = on }
                        .clickable(role = Role.Button) { goTo(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    StepDot(looked = on, now = i == live)
                }
            }
        }
        Arrow(back = false, enabled = current < count - 1) { goTo(pager.targetPage + 1) }
    }
}

// A step's dot: wider for the step looked at, the accent for the step the rider is on.
@Composable
internal fun StepDot(looked: Boolean, now: Boolean) {
    val width by animateDpAsState(if (looked) 16.dp else 6.dp, spring(dampingRatio = 1f, stiffness = 500f), label = "dot")
    val tint by androidx.compose.animation.animateColorAsState(if (now) K.accent else if (looked) K.text else K.fillStrong, tween(200), label = "dotTint")
    Box(Modifier.padding(horizontal = 3.dp).size(width, 6.dp).clip(K.capsule).background(tint))
}

@Composable
private fun Arrow(back: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .semantics { contentDescription = if (back) T("Previous step", "השלב הקודם") else T("Next step", "השלב הבא") }
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (back) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null, tint = if (enabled) K.text else K.textTertiary, modifier = Modifier.size(24.dp),
        )
    }
}

// A car ride's step card on the way: the minutes left by where the car is on its road, and when the rider gets out.
@Composable
private fun CarCard(step: Step.Car, active: Boolean, fix: Fix?, now: Long) {
    val left = carLeft(step.leg, fix?.takeIf { active }, now)
    Card(T("Ride in a car", "נסיעה ברכב"), active, trailing = durMinutes(if (active) minsLeft(left).toInt() else step.leg.minutes)) {
        Text(carOffWords(step.leg), style = K.type.body)
        LiveText(hm.format(Date((if (active) now + left else step.leg.arr) * 1000)), style = K.type.subhead.tabular)
    }
}

// When the rider is at the stop a step ahead waits at, off the ride before it as late as that runs now (readyAt).
internal fun changeReady(trip: Transit.Itinerary, step: Step, later: Later?): Long =
    if (step !is Step.Wait) 0 else readyAt(trip, step.legIndex) { trip.legs[it].arr + (later?.arr(it) ?: 0) }

@Composable
internal fun StepCard(
    step: Step,
    r: Transit.Resolved,
    active: Boolean,
    now: Long,
    chosen: Map<Int, Int> = emptyMap(),
    // The rider's own of these, without the line the trip goes by before they pick one (goesBy).
    picks: Map<Int, Int> = chosen,
    fix: Fix? = null,
    walkFix: Fix? = fix,
    onChoose: (leg: Int, option: Int) -> Unit = { _, _ -> },
    // The ride's paying in Rav-Pass, or its ticket once Kav has one, on its riding card; a train's on the way to its
    // station too.
    pay: Boolean = false,
    // Reporting the bus ridden to the ministry.
    report: ((ReportFor) -> Unit)? = null,
    // The trip under way as its parts are told it (tripArgs): with it, the pay row is the ride.pay part and, on the
    // navigation screen (navParts), extensions' views go in the wait and ride cards (nav.wait.details, nav.ride.details).
    tripArgs: (() -> org.json.JSONObject)? = null,
    navParts: Boolean = true,
    // A missed ride the plan goes on without: the wait card's line about it (missedKept).
    waitNote: String? = null,
    // The bus that left without the rider (rideGone), by its trip: not among the wait card's departures.
    gone: Long = 0,
    // How much later than planned a ride ahead leaves and gets off.
    later: Later? = null,
    // When the rider is at the stop of a change ahead (changeReady): what leaves before that isn't on its wait card.
    ready: Long = 0,
    // When the trip gets there now (liveArrival), for the Arrive card, and whether by a live time; 0 for the plan's time.
    arrive: Long = 0,
    arriveLive: Boolean = false,
    // "Change destination to here": a stop on the ride being ridden tapped, to confirm ending the trip at (StopRail).
    pickStop: ((leg: Int, stop: Int) -> Unit)? = null,
    // Whether the ride card's own pay or ticket button is in sight, as the card scrolls down its stops: the top bar
    // shows its own only while it isn't.
    onPayInSight: ((Boolean) -> Unit)? = null,
    // The trip once the rider is at its end, for the Arrive card to say since when and how the trip went.
    arrived: ActiveJourney? = null,
    // The bus walked to is on the map over the card (WalkBusChip), not a row of the walk's card too.
    busOnMap: Boolean = false,
) {
    when (step) {
        // When to leave, and from where under it.
        is Step.Start -> {
            val leave = step.leave
            val at = if (leave != null) leaveAt(leave, r, chosen, now) else step.time
            val clock = hm.format(Date(at * 1000))
            val mins = minsLeft(at - now)
            // Its own bus still there to hurry to, as the bar on the map has it, is no time to wait for the next one's.
            val due = leave != null && (leaveNowDue(leave, r, chosen, now) || active && startBus(leave, r, chosen, now, gone).made == Made.HURRY) || active && at - now in 0..59
            val soon = active && !due && mins in 1..59
            Card(when {
                due -> T("Leave now", "יציאה עכשיו")
                soon -> T("Leave in $mins min", "יציאה בעוד ${T.heMin(mins)}")
                else -> leaveLabel(at, now)
            }, active, trailing = clock.takeIf { soon }) {
                val board = step.board
                val stop = board?.let { r.stop(it.fromStop) }
                if (board != null && stop != null) {
                    StopLine(
                        stop.shown(), stop.code, legMode(board, r),
                        platform = boardingChoice(board, step.boardWait, chosen[step.boardLeg] ?: 0).let { (ride, wait) -> r.platform(ride, wait) },
                        stopId = board.fromStop,
                        streetView = stop.point?.let { lookAt(it, board, r, stop) },
                    )
                } else Text(placeLabel(step.label), style = K.type.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                // A trip starting at its station: the train is paid at the gates, before its waiting card.
                if (pay && board != null && step.boardLeg >= 0 && RavPass.section(board, r) == RavPass.Section.TRAIN) {
                    val ride = boardingChoice(board, step.boardWait, chosen[step.boardLeg] ?: 0).first
                    RidePay(ride, r, tripArgs?.let { args -> { args().put("leg", uk.noammm.kav.ext.Pipeline.legJson(ride, r)).put("index", step.boardLeg) } })
                }
            }
        }

        // Once there: since when, and how long it took and the stops ridden in place of the time to come.
        is Step.Arrive -> {
            val took = arrived?.takeIf { active }?.let(::tripTook)
            Card(if (took == null) T("Arrive", "הגעה") else T("You're here", "הגעתם"), active,
                trailing = arrived?.takeIf { active }?.let { hm.format(Date(it.arrived * 1000)) }) {
                // The place itself, as a stop's photo shows the stop: a favourite's icon, a place's photo from Google Maps.
                TripEndRow(rememberTripEnd(step.label, step.focus.lastOrNull())) {
                    Text(step.label, style = K.type.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val line = took ?: hm.format(Date((arrive.takeIf { it > 0 } ?: step.time) * 1000))
                    if (line.isNotEmpty()) LiveText(line, style = K.type.subhead.tabular, color = if (took == null && arriveLive) K.realtime else K.textSecondary)
                }
            }
        }

        is Step.Walk -> {
            val stop = r.stop(step.toStop)
            val distance = remember(step) { WalkAlong.of(step.leg) }
            val liveWalkFix = walkFix?.takeIf { active && it.isFresh(now) }
            // Keep the plan's time and distance on preview cards. On the current walk, show
            // what is left instead, so the planned time isn't mistaken for a live estimate.
            var remaining by remember(distance) { mutableStateOf(liveWalkFix?.let(distance::remaining)) }
            LaunchedEffect(distance, liveWalkFix) { remaining = liveWalkFix?.let(distance::remaining) }
            val left = remaining.takeIf { liveWalkFix != null }?.let {
                val label = distanceLabel(it)
                T("$label left", "נותרו $label")
            }
            val ride = step.toRide
            val bus = if (active && !busOnMap) walkBus(step, r, picks, fix, now, gone)?.takeIf { it.due(now) } else null
            var lastBus by remember(step) { mutableStateOf(bus) }
            if (bus != null) lastBus = bus
            Card(
                T("Walk", "הליכה"),
                active,
                // Off the walk for long, or not located: no figure, until there's one that's true.
                trailing = if (active && distance.begun) left
                else (if (active) step.leg.minutes to step.leg.meters else step.leg.wholeMinutes to step.leg.wholeMeters).let { (mins, length) -> listOfNotNull(
                    durMinutes(mins).takeIf { mins >= 1 },
                    distanceLabel(length.toDouble()).takeIf { length > 0 },
                ).joinToString(" · ").ifEmpty { null } },
            ) {
                // Whether they'll make it: the bus, when it leaves, and how much sooner they're at its stop.
                androidx.compose.animation.AnimatedVisibility(bus != null, enter = problemIn, exit = problemOut) {
                    (bus ?: lastBus)?.let { WalkBusRow(it, r, now, Modifier.padding(bottom = K.gap2)) }
                }
                // The walk that ends the trip shows the place it ends at, as the Arrive card does.
                val end = step.toName?.takeIf { step.toStop <= 0 && step.toRide == null }
                if (end != null) TripEndRow(rememberTripEnd(end, step.focus.lastOrNull())) {
                    Text(end, style = K.type.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else StopLine(
                    walkTo(step, r), stop?.code,
                    step.toRide?.let { legMode(it, r) },
                    // The chosen line's platform, from the plan's departures too, as the wait and trip details show it.
                    platform = step.toRide?.let { boardingChoice(it, step.toWait, chosen[step.toLeg] ?: 0) }
                        ?.let { (ride, wait) -> r.platform(ride, wait) }.orEmpty(),
                    stopId = step.toStop,
                    streetView = step.toRide?.let { ride -> stop?.point?.let { lookAt(it, ride, r, stop) } },
                )
                // The walk's next turn, from where the rider is on it, rolling on as they pass each one; only where the
                // rider asked for it (Settings › Trips).
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val turns = remember { Prefs.walkTurnsOnCards(ctx) }
                if (turns) nextTurn(step.leg, fix?.takeIf { active })?.let { (turn, metres) ->
                    Spacer(Modifier.height(K.gap2))
                    // A walk that ends at a train's stop says the platform the train leaves from on its last turn, where
                    // that turn is onto a way named for a platform of the station's own.
                    val train = step.toRide?.takeIf { r.isTrain(it) }
                    val platform = train?.let { boardingChoice(it, step.toWait, chosen[step.toLeg] ?: 0) }
                        ?.let { (ride, wait) -> r.platform(ride, wait) }.orEmpty()
                    LiveText(
                        turnText(turn, step.leg, platform = platform, last = turn == step.leg.turns.lastOrNull()) +
                            if (metres >= 10) " · " + distanceLabel(metres) else "",
                        style = K.type.subhead, color = K.textSecondary,
                    )
                }
                // A train is paid at the station's gates, reached on the way to it: its paying is on this card too.
                if (pay && ride != null && step.toLeg >= 0 && RavPass.section(ride, r) == RavPass.Section.TRAIN) {
                    val chosenRide = boardingChoice(ride, step.toWait, chosen[step.toLeg] ?: 0).first
                    RidePay(chosenRide, r, tripArgs?.let { args -> { args().put("leg", uk.noammm.kav.ext.Pipeline.legJson(chosenRide, r)).put("index", step.toLeg) } })
                }
            }
        }

        is Step.Taxi -> Card(T("Take a taxi", "נסיעה במונית"), active, trailing = durMinutes(step.leg.minutes)) {
            Text(T("Continue with Gett", "המשיכו עם Gett"), style = K.type.body)
            Spacer(Modifier.height(K.gap2))
            GettButton(step.leg)
        }

        is Step.Car -> CarCard(step, active, fix, now)

        is Step.Cycle -> Card(cycleLabel(step.leg), active) {
            Text(T("Follow the route to your next stop", "המשיכו במסלול אל התחנה הבאה"), style = K.type.body)
        }

        is Step.Wait -> {
            val options = Transit.boardingOptions(step.ride, step.wait)
            // Each line's next departures, in boardingOrder: the soonest first, again as live times come. The line taken
            // stays the plan's, or the rider's pick.
            val depsOf = options.map { (o, b) ->
                androidx.compose.runtime.key(o.lineId) { rememberLineDepartures(o, b, r, now, onTrip = true, ready = ready).filter { (gone == 0L || it.tripId != gone) && r.stillDue(o, it, now) } }
            }
            val pick = boardingIndex(chosen[step.legIndex] ?: 0, options.size)
            val order = boardingOrder(depsOf)
            val choice = order.size > 1
            // The stop's number, as on its sign: the walk's card that has it is gone once the rider is there. A train's is on no sign.
            val code = options[pick].first.takeUnless { r.isTrain(it) }?.let { r.stop(it.fromStop)?.code }?.ifBlank { null }
            Card(
                if (choice) T("Select a line", "בחרו קו") else T("Wait for", "ממתינים"), active,
                trailing = code?.let { T("Stop $it", "תחנה $it") },
            ) {
                // A missed ride the plan goes on without, said first: under the lines it sat below the card's edge when
                // there were two lines to choose from, or one with a notice. It opens and closes in its place, saying
                // what it said to the end.
                var note by remember { mutableStateOf(waitNote) }
                if (waitNote != null) note = waitNote
                androidx.compose.animation.AnimatedVisibility(waitNote != null, enter = problemIn, exit = problemOut) {
                    Text(note.orEmpty(), style = K.type.subhead, color = K.textSecondary, modifier = Modifier.padding(bottom = K.gap2))
                }
                // The rider can reach the station's gates once this card is up, and the train is paid there before it is
                // picked: its paying first, in sight above the trains.
                val payFor = options[pick].first
                if (pay && paysAtGates(step, payFor, r)) {
                    RidePay(payFor, r, tripArgs?.let { args -> { args().put("leg", uk.noammm.kav.ext.Pipeline.legJson(payFor, r)).put("index", step.legIndex) } }, first = true)
                }
                // Changing trains here: where the next one leaves from, on the card for waiting for it.
                step.after?.let { trainChange(it, options[pick].first, options[pick].second, r) }?.let {
                    ChangeBlock(it)
                    Spacer(Modifier.height(K.gap3))
                }
                // By its line: as two change places, one's times rolled over to the other's under a number that was already the other's.
                // They slide past each other, in a column of their own: a note opening above them moves them by itself.
                Column { order.forEachIndexed { place, index -> androidx.compose.runtime.key(index) {
                    val (ride, wait) = options[index]
                    if (place > 0) Spacer(Modifier.height(K.gap2))
                    val picked = index == pick
                    // The pick moves from one line to the other as the map's roads fade. Its colours are read only where
                    // they're drawn, and the card's content is a layer of its own: read here, each frame of the fade
                    // composed both cards again and drew all their text anew.
                    val fill = androidx.compose.animation.animateColorAsState(
                        if (picked) K.plate else K.plate.copy(alpha = 0f), androidx.compose.animation.core.tween(240), label = "pickFill",
                    )
                    val outline = androidx.compose.animation.animateColorAsState(
                        choiceOutline(picked), androidx.compose.animation.core.tween(240), label = "pickOutline",
                    )
                    Column(
                        Modifier.fillMaxWidth().glide(passing = .7f)
                            .then(
                                if (choice) Modifier
                                    .clip(RoundedCornerShape(K.rTile))
                                    .drawBehind {
                                        val corner = androidx.compose.ui.geometry.CornerRadius(K.rTile.toPx())
                                        val line = 1.dp.toPx()
                                        drawRoundRect(fill.value, cornerRadius = corner)
                                        drawRoundRect(
                                            outline.value, topLeft = Offset(line / 2, line / 2),
                                            size = androidx.compose.ui.geometry.Size(size.width - line, size.height - line),
                                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(K.rTile.toPx() - line / 2),
                                            style = androidx.compose.ui.graphics.drawscope.Stroke(line),
                                        )
                                    }
                                    .semantics { selected = picked }
                                    .clickable(role = Role.RadioButton) {
                                        onChoose(step.legIndex, index)
                                    }
                                    .graphicsLayer()
                                    .padding(K.gap2)
                                else Modifier,
                            ),
                    ) {
                        // When it comes right after the line's number; its stops and minutes, and where it goes, under them.
                        val lineDeps = depsOf[index]
                        Row(horizontalArrangement = Arrangement.spacedBy(K.gap3), verticalAlignment = Alignment.CenterVertically) {
                            LineBadge(ride, r, lineDeps.firstOrNull()?.tripId ?: ride.tripId)
                            Column(Modifier.weight(1f)) { DepartureTimes(lineDeps, now, waited = ride.tripId) }
                        }
                        Spacer(Modifier.height(K.gap2))
                        // A bus followed with no trip: how many stops away it still is, in their place.
                        if (step.wait?.stops.isNullOrEmpty()) RideDetails(ride, r, opens = picked || !choice)
                        else {
                            val away = stopsAway(step.wait, ride, r, now)?.let(::awayText)
                            var lastAway by remember { mutableStateOf(away) }
                            if (away != null) lastAway = away
                            androidx.compose.animation.AnimatedVisibility(away != null, enter = problemIn, exit = problemOut) {
                                LiveText(lastAway.orEmpty(), style = K.type.subhead)
                            }
                        }
                        Headsign(ride, r, Modifier.padding(top = K.gap1))
                        val platform = r.platform(ride, wait)
                        // A train late by the railway's forecast shows the time it leaves beside its platform (LateTag).
                        val late = if (!r.isTrain(ride)) null
                            else r.tripDepartures(ride, wait).firstOrNull { it.tripId == ride.tripId }?.let { d -> lateBy(d)?.let { d to it } }
                        if (platform.isNotBlank() || late != null) {
                            Spacer(Modifier.height(K.gap2))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PlatformTag(platform)
                                late?.let { (d, m) -> LateTag(m, d.rtUtc, d.staticUtc) }
                            }
                        }
                        CompositionLocalProvider(LocalOnFill provides choice) {
                            CrowdMeter(ride, r, lineDeps.firstOrNull())
                            if (tripArgs != null && navParts) KavPart("nav.wait.details", Triple(step.legIndex, index, ride.tripId), {
                                tripArgs().put("leg", uk.noammm.kav.ext.Pipeline.legJson(ride, r)).put("index", step.legIndex).put("option", index)
                            }, ownGap = true) {}
                            AlertRow(lineAlert(r, ride, wait))
                        }
                    }
                } } }
            }
        }

        is Step.Ride -> {
            val (ride, _) = boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0)
            val stops = ride.stops
            val names = r.stops
            val alight = r.stop(ride.toStop) ?: names[ride.toStop]
            // The bus the rider is on, where it is along the ride and when it reaches each stop.
            val trip = riderTrip(ride, r, fix, now)
            val progress = stopsProgress(ride, names, busOn(ride, r, trip), fix, now)
            val times = rideTimes(ride, r, trip, names, fix, now).let {
                if (later == null) it else it.between(step.ride.dep + later.dep(step.legIndex), step.ride.arr + later.arr(step.legIndex))
            }
            // On board, the time left until the rider's stop; before, how long the ride takes.
            val mins = if (active) minutesOff(minsLeft((times.lastOrNull()?.utc ?: r.alightAt(ride)) - now), progress, stops.size)
                else ride.minutes.toLong()
            // On board, the stops left to the rider's own, counted down as the bus passes them.
            val left = stops.size - progress.toInt()
            val header = when {
                active && progress >= 1f && left <= 1 -> T("Get off at the next stop", "רדו בתחנה הבאה")
                active && progress >= 1f -> T("Get off in $left stops", "ירידה בעוד $left תחנות")
                stops.size == 2 -> T("Ride 1 stop to", "נסיעה תחנה אחת")
                stops.size > 2 -> T("Ride ${stops.size - 1} stops to", "נסיעה ${stops.size - 1} תחנות")
                else -> T("Ride to", "נסיעה")
            }
            val scroll = rememberScrollState()
            var railTop by remember { mutableIntStateOf(0) }
            // Room after the last stop, made only when the stop just passed has to reach the card's top on a ride whose
            // stops end too soon for it: the scroll then stops at a whole row, not short of it with a row cut at the top.
            var tail by remember { mutableIntStateOf(0) }
            val pad = with(LocalDensity.current) { K.gap3.roundToPx() }
            // On board, beside the time left, whether it goes by the bus's live times (or the rider aboard it) or by the
            // timetable alone, as the stops' times below are colored: in the header, which stays as the card follows the bus
            // down its stops.
            val timed = if (times.any { it.live }) T("Live", "בזמן אמת") else T("Scheduled", "מתוזמן")
            // On board, the bus they change to after this one.
            val change = if (active) nextChange(step, r, now, times.lastOrNull()?.utc ?: r.alightAt(ride)) { dep, ready -> changeMade(ride, dep, ready, now) } else null
            var lastChange by remember(step) { mutableStateOf(change) }
            if (change != null) lastChange = change
            Card(header, active, trailing = if (active) "${leftText(mins)} · $timed" else durMinutes(mins.toInt()), scroll = scroll) {
                StopLine(alight?.shown() ?: T("your stop", "התחנה שלכם"), alight?.code, legMode(ride, r), stopId = ride.toStop,
                    streetView = alight?.point?.let { lookAt(it, ride, r, alight) })
                androidx.compose.animation.AnimatedVisibility(change != null, enter = problemIn, exit = problemOut) {
                    (change ?: lastChange)?.let { NextChangeRow(it, r, now) }
                }
                nextBusStop(step, ride, r, chosen)?.let {
                    Text(it, style = K.type.subhead, color = K.textSecondary, modifier = Modifier.padding(top = K.gap2))
                }
                Box(Modifier.padding(top = K.gap2, bottom = K.gap3).height(1.dp).fillMaxWidth().background(K.border))
                // A bus is paid by a button beside its line; what else its paying has (a ticket, a station's words,
                // extensions' views of ride.pay) stays under the line.
                val payAbout = tripArgs?.let { args -> { args().put("leg", uk.noammm.kav.ext.Pipeline.legJson(ride, r)).put("index", step.legIndex) } }
                val payPart = if (pay && payAbout != null) rememberPart("ride.pay", ride, payAbout) else null
                // Its ticket goes by the bus the rider is on, which can be another of the line than the planned one.
                val plate = ridePlate(ride, r, trip)
                val payButton = pay && ridePayButton(ride, r, payPart, plate)
                // A bus paid for: its ticket beside its line where its pay button was, not a card of its own repeating the
                // line under it (Noam, 15 Dec 2026: the ride's card stacked too much).
                val section = RavPass.section(ride, r)
                val ticket = if (pay && Shown.payments && paidOnBoard(section))
                    rideTicket(section, r.line(ride.lineId)?.number, ride.dep * 1000, plate, rideStop(ride, r)) else null
                // In sight while at least half the line's row is above the card's scrolled top.
                var payRowMid by remember { mutableIntStateOf(Int.MAX_VALUE) }
                val rowInSight by remember { derivedStateOf { scroll.value < payRowMid } }
                val payInSight = (payButton || ticket != null) && rowInSight
                if (onPayInSight != null) DisposableEffect(payInSight) { onPayInSight(payInSight); onDispose { onPayInSight(false) } }
                Row(Modifier.onGloballyPositioned { payRowMid = it.positionInParent().y.toInt() + it.size.height / 2 },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                    Box(Modifier.weight(1f)) { LineRow(ride, r) }
                    if (payButton || ticket != null) RidePayOrTicket(ride, r, ticket)
                    if (report != null) rideReport(ride, r, busOn(ride, r, trip), now, uk.noammm.kav.trainOf(ride))?.let { ReportButton { report(it) } }
                }
                if (tripArgs != null && navParts) KavPart("nav.ride.details", step.legIndex to ride.tripId, {
                    tripArgs().put("leg", uk.noammm.kav.ext.Pipeline.legJson(ride, r)).put("index", step.legIndex)
                }, ownGap = true) {}
                // A change with little time to spare: how much later the next bus there leaves, if this one is missed.
                androidx.compose.animation.AnimatedVisibility(change?.tight == true && change.nextLater != null, enter = problemIn, exit = problemOut) {
                    val it = lastChange?.nextLater ?: 0L
                    LiveText(T("If you miss your change, the next one is ${durMinutes(it.toInt())} later", "אם תפספסו את ההחלפה, היציאה הבאה ${heDur(it.toInt())} אחריה"),
                        style = K.type.subhead, color = K.textSecondary, modifier = Modifier.padding(top = K.gap2))
                }
                // Above the stops, so a long ride's paying is in sight without scrolling.
                if (pay && ticket == null) RidePay(ride, r, payAbout, part = payPart, button = payButton, exit = true, plate = plate)
                if (stops.size > 1) {
                    // The rail draws its first stop 5 dp into its row, hence the 5 dp less above it.
                    if (pay && ticket == null && !(payButton && payPart == null)) {
                        // The pay card already parts the line from the stops: the same gap below it as above.
                        Spacer(Modifier.height(K.gap3 - 5.dp))
                    } else {
                        Spacer(Modifier.height(K.gap2))
                        Box(Modifier.height(1.dp).fillMaxWidth().background(K.border))
                        Spacer(Modifier.height(K.gap2 - 5.dp))
                    }
                    StopRail(
                        stops, names, progress, ride.arr, times,
                        Modifier.onGloballyPositioned {
                            val top = it.positionInParent().y.toInt()
                            // What opens above the stops once the card has gone to one (the bus changed to) moved them down, and
                            // left a row cut in half at its top: the card goes with them.
                            railMoved(railTop, top, scroll.value, scroll.maxValue, scroll.isScrollInProgress)?.let { by -> scroll.dispatchRawDelta(by.toFloat()) }
                            railTop = top
                        },
                        // Rows in the scrolled body's own pixels, its top padding included; the line's row at its top.
                        follow = if (active) { top, bottom, tops ->
                            val rows = listOf(0) + tops.filter { it >= 0 }.map { pad + railTop + it }
                            rideScrollTo(scroll.value, scroll.viewportSize, scroll.maxValue - tail, rows,
                                pad + railTop + top, pad + railTop + bottom)?.let { to ->
                                tail = maxOf(0, to - (scroll.maxValue - tail))
                                // The room is there from the next layout on.
                                kotlinx.coroutines.withTimeoutOrNull(1000) {
                                    snapshotFlow { scroll.maxValue }.first { it >= to }
                                }
                                scroll.animateScrollTo(to)
                            }
                        } else null,
                        pickStop = if (active && pickStop != null) ({ stop -> pickStop(step.legIndex, stop) }) else null,
                    )
                }
                if (tail > 0) Spacer(Modifier.height(with(LocalDensity.current) { tail.toDp() }))
            }
        }
    }
}

// Where the trip ends beside its lines: a favourite's icon, a place's photo from Google Maps.
@Composable
private fun TripEndRow(end: TripEnd?, lines: @Composable ColumnScope.() -> Unit) {
    // The 12 dp a stop's photo keeps from its name.
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
        if (end != null) TripEndTile(end)
        Column(Modifier.weight(1f), content = lines)
    }
}

@Composable
private fun StopLine(
    name: String, code: String?, mode: Mode?, platform: String = "", stopId: Int = -1,
    streetView: StreetLook? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val lines: @Composable () -> Unit = {
            Column {
                Text(name, style = K.type.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!code.isNullOrBlank()) Text(T("Stop $code", "תחנה $code"), fontSize = 12.sp, color = K.dim)
            }
        }
        if (mode != null || stopId > 0) MarkedLines(
            mode, lines, Modifier.weight(1f), photo = streetView?.let { StopLook(it, name) },
        ) {
            if (platform.isNotBlank()) PlatformTag(platform)
        } else Column(Modifier.weight(1f)) {
            lines()
            if (platform.isNotBlank()) {
                Spacer(Modifier.height(K.gap1))
                PlatformTag(platform)
            }
        }
    }
}

// A stop's mark beside its name and number: as tall as those two lines together and centred on them, but never more
// than a one-line name and its number make, so a long name doesn't blow it up. below: the platform, under the lines.
@Composable
private fun MarkedLines(
    mode: Mode?, lines: @Composable () -> Unit, modifier: Modifier = Modifier,
    photo: StopLook? = null,
    below: @Composable () -> Unit,
) {
    SubcomposeLayout(modifier) { c ->
        val gap = K.gap3.roundToPx()
        val most = 40.dp.roundToPx()
        fun measureLines(mark: Int, key: String) = subcompose(key, lines).first()
            .measure(Constraints(maxWidth = (c.maxWidth - mark - gap).coerceAtLeast(0)))
        // Measured once with a guess at the mark, then again with room for the mark it really gets.
        val first = measureLines(most, "guess")
        val text = measureLines(minOf(first.height, most), "lines")
        val size = minOf(text.height, most)
        val mark = subcompose("mark") {
            StopGlyphOrPhoto(
                mode?.takeUnless { it == Mode.BUS }, thumb = size.toDp(), mark = size.toDp(),
                photo = photo,
            )
        }.map { it.measure(Constraints.fixed(size, size)) }
        val under = subcompose("below", below).map { it.measure(Constraints(maxWidth = (c.maxWidth - size - gap).coerceAtLeast(0))) }
        val underHeight = under.maxOfOrNull { it.height }?.takeIf { it > 0 }?.let { it + K.gap1.roundToPx() } ?: 0
        layout(c.maxWidth, text.height + underHeight) {
            mark.forEach { it.placeRelative(0, (text.height - size) / 2) }
            text.placeRelative(size + gap, 0)
            under.forEach { it.placeRelative(size + gap, text.height + K.gap1.roundToPx()) }
        }
    }
}

// Where the ride card's body scrolls as a stop is passed, or null to stay, always to a whole row's top (rows: their tops,
// in order): the stop just passed at the top, unless it and the stop the bus is at now are already fully in sight. Where
// the body ends too soon for that (end: its furthest scroll), the last row that still shows the bus's stop, or else the
// first one that does, with room made after the last stop. All in the body's scrolled pixels.
internal fun rideScrollTo(value: Int, viewport: Int, end: Int, rows: List<Int>, passedTop: Int, nowBottom: Int): Int? {
    if (viewport <= 0 || (passedTop >= value && nowBottom <= value + viewport)) return null
    if (passedTop <= end) return passedTop
    val last = rows.lastOrNull { it <= end }
    return if (last != null && nowBottom <= last + viewport) last else rows.firstOrNull { it >= nowBottom - viewport } ?: passedTop
}

// How far the ride card scrolls with its stops as they move from one place to another in it, or null to stay: at its own top,
// and where it ended with its content, which has taken it along as that got shorter.
internal fun railMoved(from: Int, to: Int, value: Int, end: Int, going: Boolean): Int? =
    (to - from).takeIf { it != 0 && from > 0 && (value > 0 || going) && !(it < 0 && value >= end) }

// A rail's stops made in each frame while it's made a few at a time: more than its window in a Live card shows.
private const val RAIL_FEW = 8
// How far on, in stops, a rail still moves instead of being there at once, and how long a passed stop's dot takes to fill.
private const val RAIL_JUMP = 1.5f
private const val DOT_MS = 240

// How soon after Start is tapped navigation opening is that start's.
private const val START_MS = 2_000L

@Composable
internal fun StopRail(
    stops: List<Int>,
    names: Map<Int, Transit.StopInfo>,
    progress: Float,
    arriveUtc: Long,
    times: List<StopTime> = emptyList(),
    modifier: Modifier = Modifier,
    // Given the passed stop's row top, the foot of the name after it (the stop the bus is at now) and every row's top
    // (-1 for one not laid out yet), in rail pixels.
    follow: (suspend (Int, Int, List<Int>) -> Unit)? = null,
    // Its stops made a few a frame, for a rail in a card that's opening: all of them in its first frame take 36 to 50 ms.
    byFew: Boolean = false,
    // "Change destination to here" on the ride being ridden: the stops still ahead, but where it's boarded and its own
    // end, are tappable; one's tap asks to end the trip there (the active ride card's confirm).
    pickStop: ((Int) -> Unit)? = null,
) {
    var made by remember(stops) { mutableIntStateOf(if (byFew) minOf(stops.size, RAIL_FEW) else stops.size) }
    if (made < stops.size) LaunchedEffect(stops) {
        while (made < stops.size) { withFrameNanos { }; made = minOf(stops.size, made + RAIL_FEW) }
    }
    val centres = remember(stops) { mutableStateListOf<Float>().also { c -> repeat(stops.size) { c.add(Float.NaN) } } }
    val tops = remember(stops) { mutableStateListOf<Int>().also { c -> repeat(stops.size) { c.add(-1) } } }
    val heights = remember(stops) { mutableStateListOf<Int>().also { c -> repeat(stops.size) { c.add(-1) } } }
    val density = LocalDensity.current
    val cap = with(density) { 11.dp.toPx() }
    val passed = (progress.toInt() - 1).coerceIn(0, (stops.size - 1).coerceAtLeast(0))
    val passedTop = tops.getOrElse(passed) { -1 }
    // Once there are rows enough under it: before that the rail can't scroll as far as the bus.
    val laidOut = tops.getOrElse(minOf(passed + 2 * RAIL_FEW, stops.lastIndex)) { -1 } >= 0
    if (follow != null) LaunchedEffect(passed, laidOut) {
        if (progress >= 1f && laidOut) {
            // The foot of the name of the stop the bus is at now: its row less the 3 dp under the name.
            val now = (passed + 1).coerceAtMost(stops.lastIndex)
            val foot = with(density) { 3.dp.roundToPx() }
            val bottom = (if (tops[now] >= 0 && heights[now] >= 0) tops[now] + heights[now] else passedTop + heights[passed]) - foot
            follow(passedTop, bottom, tops.toList())
        }
    }
    // The arrow where the ride has got to, pointing the way it goes: about the rail's 20 dp across on any screen, and
    // made again when the look changes, since its colours are drawn into it.
    val bg = K.bg
    val ink = K.text
    val stopArrowImageBitmap = remember(bg, ink, density.density) {
        val up = getArrowBitmap(density.density * .55f)
        Bitmap.createBitmap(up, 0, 0, up.width, up.height, Matrix().apply { postRotate(180f) }, true).asImageBitmap()
    }
    // The rail moves on to a stop it passes rather than jumping there; its names and times ease with it. The dots fill
    // after it one by one (filled, how many have). A place found only now, or stops further on than a look apart, is
    // simply there: those were passed with nobody looking.
    val rail = remember(stops) { Animatable(progress) }
    val filled = remember(stops) { Animatable(progress.toInt().coerceAtLeast(0).toFloat()) }
    val told = remember(stops) { floatArrayOf(progress) }
    LaunchedEffect(stops, progress) {
        val from = told[0]
        told[0] = progress
        if (from < 0f || kotlin.math.abs(progress - from) > RAIL_JUMP) {
            rail.snapTo(progress)
            filled.snapTo(progress.toInt().coerceAtLeast(0).toFloat())
        } else rail.animateTo(progress, tween(400))
    }
    val behind by remember(stops) { derivedStateOf { rail.value.toInt().coerceAtLeast(0) } }
    LaunchedEffect(stops, behind) {
        val more = behind - filled.value
        if (more <= 0f) filled.snapTo(behind.toFloat()) else filled.animateTo(behind.toFloat(), tween((DOT_MS * more).roundToInt()))
    }
    val eased by rail.asState()
    Box(modifier.fillMaxWidth()) {
        Canvas(Modifier.matchParentSize()) {
            val progress = eased
            // Deepened in the light look, where the pale accent was fainter than the part already passed.
            val ahead = K.accentInk
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - 10.dp.toPx() else 10.dp.toPx()
            val wide = 3.dp.toPx()
            var decidedSplit = Float.NaN
            for (i in 0 until stops.lastIndex) {
                val y0 = centres.getOrElse(i) { Float.NaN }
                val y1 = centres.getOrElse(i + 1) { Float.NaN }
                if (y0.isNaN() || y1.isNaN() || y1 <= y0) continue
                val f = (progress - (i + 1)).coerceIn(0f, 1f)
                val split = y0 + (y1 - y0) * f
                if (f > 0f) drawLine(K.routeIdle, Offset(x, y0), Offset(x, split), wide)
                if (f < 1f) drawLine(ahead, Offset(x, split), Offset(x, y1), wide)
                if (f > 0f && f < 1f) decidedSplit = split
            }
            stops.forEachIndexed { i, _ ->
                val cy = centres.getOrElse(i) { Float.NaN }
                if (cy.isNaN()) return@forEachIndexed
                val full = (filled.value - i).coerceIn(0f, 1f)
                val rad = if (i == 0 || i == stops.lastIndex) 5.dp.toPx() else 3.5.dp.toPx()
                drawCircle(K.bg, rad + 2.dp.toPx(), Offset(x, cy))
                if (full < 1f) drawCircle(ahead, rad, Offset(x, cy), alpha = 1f - full, style = Stroke(2.dp.toPx()))
                if (full > 0f) drawCircle(K.routeIdle, rad * full, Offset(x, cy))
            }
            if (!decidedSplit.isNaN()) {
                val r = stopArrowImageBitmap.width / 2f + .1f
                drawCircle(K.bg, radius = r, center = Offset(x, decidedSplit), alpha = .5f)
                drawCircle(K.text, radius = r, center = Offset(x, decidedSplit), style = Stroke(2.dp.toPx()))
                drawImage(stopArrowImageBitmap, topLeft = Offset(x - stopArrowImageBitmap.width / 2, decidedSplit - stopArrowImageBitmap.height / 2))
            }
        }
        // The room of those not made yet is kept, so what the rail is in is as tall as it'll be.
        val yet = if (made < stops.size) with(density) { 20.sp.toDp() + 6.dp } * (stops.size - made) else 0.dp
        Column(Modifier.fillMaxWidth().padding(bottom = yet)) {
            stops.forEachIndexed { i, id ->
                if (i >= made) return@forEachIndexed
                val last = i == stops.lastIndex
                val done = progress >= i + 1
                val pick = if (pickStop != null && !done && !last && i > 0) id else null
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (pick != null) Modifier.clickable(onClickLabel = T("End the trip here", "לסיים כאן את הנסיעה")) { pickStop?.invoke(pick) } else Modifier)
                        .onGloballyPositioned {
                            centres[i] = it.positionInParent().y + cap.coerceAtMost(it.size.height * .5f)
                            tops[i] = it.positionInParent().y.toInt()
                            heights[i] = it.size.height
                        },
                ) {
                    Spacer(Modifier.width(20.dp + K.gap2))
                    val ink by androidx.compose.animation.animateColorAsState(if (done) K.dim else K.text, tween(240), label = "stopName")
                    Text(
                        names[id]?.shown() ?: "…",
                        style = K.type.subhead,
                        color = ink,
                        modifier = Modifier.weight(1f).padding(vertical = 3.dp),
                    )
                    val time = times.getOrNull(i)
                    if (time != null) androidx.compose.animation.AnimatedVisibility(
                        !done, enter = androidx.compose.animation.fadeIn(tween(240)), exit = androidx.compose.animation.fadeOut(tween(240)),
                    ) {
                        LiveText(
                            hm.format(Date(time.utc * 1000)), style = androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 12.sp),
                            color = if (time.live) K.realtime else K.dim, modifier = Modifier.padding(vertical = 3.dp),
                        )
                    }
                    else if (times.isEmpty() && last && arriveUtc > 0) Text(
                        hm.format(Date(arriveUtc * 1000)),
                        fontSize = 12.sp, color = K.dim, modifier = Modifier.padding(vertical = 3.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LineRow(ride: Transit.Leg, r: Transit.Resolved) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LineBadge(ride, r, uk.noammm.kav.trainOf(ride))
        Spacer(Modifier.width(K.gap3))
        Headsign(ride, r, Modifier.weight(1f))
    }
}

// Where the line goes, as its sign says: an arrow and the name alone, quieter than the line's number.
@Composable
private fun Headsign(ride: Transit.Leg, r: Transit.Resolved, modifier: Modifier = Modifier) {
    val to = r.line(ride.lineId)?.destination?.ifBlank { null }?.let(::shownName) ?: return
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, T("Towards", "לכיוון"), tint = K.textTertiary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(K.gap1))
        Text("\u2068$to\u2069", style = K.type.subhead, color = K.textSecondary)
    }
}

// What a badge calls the ride by: its line's number or, for a later train than the plan's, whose own isn't known, its kind.
internal fun badgeName(ride: Transit.Leg, trip: Long, r: Transit.Resolved): String =
    uk.noammm.kav.numberOf(ride, trip, r).ifBlank { if (r.isTrain(ride)) modeName(Mode.TRAIN) else "…" }

// trip: the one it stands beside, when that isn't the ride's own.
@Composable
private fun LineBadge(ride: Transit.Leg, r: Transit.Resolved, trip: Long = ride.tripId) {
    val info = r.line(ride.lineId)
    val agency = info?.agencyId ?: -1
    val rt = if (info != null) r.routeType(agency) else 3
    val number = badgeName(ride, trip, r)
    val plate = linePlate(rt, agency) { sababusColor(number) ?: Operators.of(r, agency) }
    // The strip look for buses, when chosen in Settings.
    BadgeLookSwitch(K.lineBadgeAppearance == LineBadgeAppearance.STRIP && modeOf(rt) == Mode.BUS) { strip ->
        if (strip) {
            LinePlateBadge(number, Mode.BUS, plate, look = LineBadgeAppearance.STRIP)
        } else Column(
            Modifier.clip(RoundedCornerShape(K.rBadge)).background(plate?.fill ?: K.plate)
                .border(1.dp, plate?.edge ?: Color.Transparent, RoundedCornerShape(K.rBadge)),
        ) {
            Row(
                Modifier.padding(start = 6.dp, end = 8.dp, top = 3.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AgencyMark(rt, agency, plate?.ink ?: K.muted, 15.dp)
                Spacer(Modifier.width(5.dp))
                LiveText(
                    sababusLabel(number) ?: number, Modifier.widthIn(max = 160.dp),
                    androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 16.sp), plate?.ink ?: K.text, FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// How much sooner than its bus the rider is at the stop, where that's sure, or that only hurrying makes it.
internal fun spareText(bus: WalkBus): String? =
    if (bus.made == Made.HURRY) T("Hurry", "מהרו")
    else bus.spare?.let { if (bus.tight) T("Cutting it close", "זמן דחוק") else (it / 60).toInt().let { m -> T("${durMinutes(m)} to spare", "רזרבה של ${heDur(m)}") } }

// The bus after one that may be missed, with its line when it's another one, and whether that one takes hurrying too.
internal fun thenText(bus: WalkBus, r: Transit.Resolved, now: Long): String? = bus.then?.let { next ->
    val other = uk.noammm.kav.numberOf(next.ride, next.dep.tripId, r).takeIf { it.isNotEmpty() && next.ride.lineId != bus.ride.lineId }?.let { sababusLabel(it) ?: it }
    val mins = minsLeft(next.dep.timeUtc - now)
    val at = if (mins < 60) leftText(mins) else clockLabel(next.dep.timeUtc, daysAhead(next.dep.timeUtc, now))
    val atHe = if (mins < 1) at else if (mins < 60) "בעוד ${heDur(mins.toInt())}" else "ב-$at"
    val said = if (other == null) T("then $at", "אחריו $atHe") else T("then the $other, $at", "אחריו $other $atHe")
    listOfNotNull(said, spareText(next)).joinToString(" · ")
}

// The bus walked to: its line, when it leaves, how much sooner the rider is at its stop, where that's sure, and with one
// that may be missed the one after it (WalkBus).
@Composable
private fun WalkBusRow(bus: WalkBus, r: Transit.Resolved, now: Long, modifier: Modifier = Modifier) {
    val mins = minsLeft(bus.dep.timeUtc - now)
    val time = if (mins < 60) leftText(mins) else clockLabel(bus.dep.timeUtc, daysAhead(bus.dep.timeUtc, now))
    val spare = spareText(bus)
    val then = thenText(bus, r, now)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
        LineBadge(bus.ride, r, bus.dep.tripId)
        Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
            if (depMark(bus.dep) != DepMark.NONE) { DepMarkGlyph(bus.dep, 12.dp); Spacer(Modifier.width(4.dp)) }
            LiveText(buildAnnotatedString {
                withStyle(SpanStyle(color = depColour(bus.dep), fontWeight = FontWeight.Medium)) { append(time) }
                if (spare != null) withStyle(SpanStyle(color = if (bus.tight || bus.made == Made.HURRY) K.problem else K.textSecondary, fontWeight = FontWeight.Medium)) { append(" · $spare") }
                if (then != null) withStyle(SpanStyle(color = if (bus.then?.made == Made.HURRY) K.problem else K.textSecondary, fontSize = K.type.caption.fontSize)) { append(" · $then") }
            }, style = K.type.subhead.tabular)
        }
    }
}

// The same on the map under the step dots, whichever step's card is open (Noam, 25 Dec 2026); a tap opens its stop's card.
@Composable
private fun WalkBusChip(bus: WalkBus?, r: Transit.Resolved, now: Long, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val last = remember { arrayOfNulls<WalkBus>(1) }
    if (bus != null) last[0] = bus
    androidx.compose.animation.AnimatedVisibility(bus != null, modifier,
        enter = androidx.compose.animation.fadeIn(tween(200)) + androidx.compose.animation.scaleIn(spring(dampingRatio = 1f, stiffness = 500f), initialScale = .9f),
        exit = androidx.compose.animation.fadeOut(tween(120)) + androidx.compose.animation.scaleOut(tween(120), targetScale = .9f),
    ) {
        val shown = bus ?: last[0] ?: return@AnimatedVisibility
        Box(Modifier.heightIn(min = 48.dp).glassSurface(K.pill(24.dp))
            .clickable(role = Role.Button, onClickLabel = T("Show stop", "הצגת התחנה"), onClick = onClick)
            .animateContentSize(spring(dampingRatio = 1f, stiffness = 500f))
            .padding(horizontal = K.gap3, vertical = K.gap2), contentAlignment = Alignment.Center) {
            WalkBusRow(shown, r, now)
        }
    }
}

// The bus changed to after this ride: its line, when it leaves, and the time there is to change to it, in the warning color
// when that is tight.
@Composable
private fun NextChangeRow(change: NextChange, r: Transit.Resolved, now: Long) {
    val room = if (change.minutes < 1) T("Cutting it close", "זמן דחוק") else change.minutes.toInt().let { T("${durMinutes(it)} to change", "${heDur(it)} להחלפה") }
    Row(Modifier.padding(top = K.gap2), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
        Text(T("Then", "ואז"), style = K.type.subhead)
        LineBadge(change.ride, r, change.dep.tripId)
        LiveText(buildAnnotatedString {
            withStyle(SpanStyle(color = depColour(change.dep))) { append(clockLabel(change.dep.timeUtc, daysAhead(change.dep.timeUtc, now))) }
            withStyle(SpanStyle(color = if (change.tight) K.problem else K.textSecondary)) { append(" · $room") }
        }, Modifier.weight(1f), style = K.type.subhead.tabular)
    }
}

@Composable
private fun Card(
    header: String,
    active: Boolean,
    trailing: String? = null,
    scroll: ScrollState = rememberScrollState(),
    body: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().glassSurface(K.rCard),
    ) {
        // The step coming up takes the accent as the trip reaches it, easing in rather than switching.
        val wash by androidx.compose.animation.animateColorAsState(if (active) K.live.copy(alpha = .18f) else K.live.copy(alpha = 0f), androidx.compose.animation.core.tween(300), label = "stepWash")
        // Its words in the accent, deepened in the light look until they read on that wash, not only on a plain card.
        val bandInk = if (K.light) readable(K.accent, K.live.copy(alpha = .18f).compositeOver(K.surface)) else K.accent
        val side by androidx.compose.animation.animateColorAsState(if (active) bandInk else K.muted, androidx.compose.animation.core.tween(300), label = "stepSide")
        // One item for TalkBack: the step and its time, distance or distance left.
        // The time goes under the step's words where one line can't hold both, rather than squeezing them.
        FlowRow(
            Modifier.fillMaxWidth().background(wash).semantics(mergeDescendants = true) {}
                .padding(horizontal = K.gap3, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // One small size, its times too (Noam, 25 Dec 2026). Its color eases in with its words (LiveText).
            LiveText(header, Modifier.padding(end = K.gap3), style = K.type.subhead.tabular, color = if (active) bandInk else K.text, fontWeight = FontWeight.Medium)
            if (trailing != null) LiveText(
                trailing, style = K.type.subhead.tabular, fontWeight = FontWeight.Medium,
                color = side,
            )
        }
        // A long card stops scrolling at its ends instead of dragging the page.
        val atEnds = remember(scroll) {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
                    if (scroll.maxValue > 0) available.copy(x = 0f) else Offset.Zero
                override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
                    if (scroll.maxValue > 0) available.copy(x = 0f) else Velocity.Zero
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .weight(1f, fill = false).nestedScroll(atEnds).verticalScroll(scroll)
                .padding(K.gap3),
            content = body,
        )
    }
}

private const val CAMERA_FIX_S = 15 * 60L

// The rider began the trip at its start, or has ridden on it: the walk it's on is one they're on, not one looked at from elsewhere.
internal fun ActiveJourney.begunBy(steps: List<Step>, current: Int) = fromHere || steps.take(current).any { it is Step.Ride }

// Whether a rider has left the stop they wait at, or walked on past it: watched as a walk left is (offWalk), so a rough place or one
// that jumps decides nothing. Back at it once within half as far, so the map doesn't go to and fro with one who stands at the edge.
internal fun offStop(w: OffWalk, fix: Fix?, step: Step.Wait, r: Transit.Resolved, now: Long): OffWalk {
    val stop = step.ride.shape.firstOrNull() ?: return w
    val room = if (r.isTrain(step.ride)) LEFT_STATION_M else LEFT_STOP_M
    return offWalk(w, fix, fix != null && fix.distanceTo(stop) - fix.slack > if (w.sure) room / 2 else room, now)
}

// The last sharp place was at it.
internal val OffWalk.atIt get() = last > 0 && fixes == 0

// Across the street or at the shop beside a stop they are still there.
private const val LEFT_STOP_M = 120.0
private const val LEFT_STATION_M = 250.0

internal fun followFor(
    step: Step?, chosenRide: Transit.Leg?, fix: Fix?, heading: Float?, now: Long,
    heldWalk: Boolean = false, astray: Boolean = false,
): Follow? {
    val recent = fix?.takeIf { now - it.at <= CAMERA_FIX_S }
    return when (step) {
        is Step.Walk -> {
            val at = recent ?: return null
            val path = step.leg.shape
            if (!heldWalk && !onWalkNow(at.lat, at.lon, path)) return null
            Follow(at.lat, at.lon, heading ?: bearingAlong(at.lat, at.lon, path) ?: 0f, zoom = walkZoom(at.lat, at.lon, path))
        }
        // At the stop the map shows it with the bus on its way; with a rider who left it, the way back to it, as off a walk.
        is Step.Wait -> {
            val at = recent?.takeIf { astray } ?: return null
            Follow(at.lat, at.lon, heading ?: 0f, zoom = walkZoom(at.lat, at.lon, chosenRide?.shape.orEmpty().take(1)))
        }
        // On board the map turns with the ride, not the phone: a seat facing backwards would point it the wrong way.
        is Step.Ride -> {
            val ride = chosenRide ?: return null
            val at = recent?.takeIf { it.isFresh(now) && it.aboard(ride.shape) } ?: return null
            Follow(at.lat, at.lon, RoadWay.of(ride.shape)?.heading(RideAlong.of(ride, at)) ?: heading ?: 0f, zoom = 18.3f)
        }
        else -> null
    }
}

// The bus shown for a ride: while it's being waited for, the soonest of its line still to come at the stop that reports
// where it is, which can be an earlier trip running late rather than the one the plan names; else the ride's own.
// noPlaceOn: the ride the rider is on with the phone not saying where (rideWithNoPlace). Their bus is shown along it: known by the stop they
// got on at alone, it went from the map as it left there, and nothing moved on it from then on.
internal fun shownArrival(
    ride: Transit.Leg, waitingFor: Pair<Transit.Leg, Transit.Leg?>?, r: Transit.Resolved, now: Long, noPlaceOn: Transit.Leg? = null,
): Transit.Arrival? {
    if (ride == noPlaceOn) busOn(ride, r, uk.noammm.kav.trainOf(ride))?.let { return it }
    if (waitingFor?.first != ride) return r.arrival(ride)
    val soonest = r.tripDepartures(ride, waitingFor.second, now)
        .filter { d ->
            val live = r.live[Transit.ArrivalKey(ride.fromStop, d.tripId)]
            // Not one canceled for this stop: it won't stop for the rider.
            d.timeUtc >= now - 60 && d.state != Transit.TimeState.CANCELED && live?.hasLocation == true && live.status != 3
        }
        .minByOrNull { it.timeUtc }
    // Not the ride's own bus once it has left the stop behind (Transit.passedStop): the rider isn't waiting for it.
    return soonest?.let { r.live[Transit.ArrivalKey(ride.fromStop, it.tripId)] } ?: r.arrival(ride)?.takeUnless { Transit.passedStop(it, ride, now) }
}

// With a place of the phone's own the rider's arrow is there, and their bus beside it would be a second one.
internal fun rideWithNoPlace(on: Step?, chosen: Map<Int, Int>, fix: Fix?, now: Long): Transit.Leg? =
    (on as? Step.Ride)?.takeIf { fix?.isFresh(now) != true }?.let { boardingChoice(it.ride, it.wait, chosen[it.legIndex] ?: 0).first }

// What's behind the rider on the trip's step now, gray on its maps (here and on its page, RouteMap): how many of its legs, and of
// the ride they are on its stops passed, and those where the map has them.
internal fun legsBehind(on: Step?, legs: List<Transit.Leg>): Int = when (on) {
    is Step.Walk -> if (on.legs.isEmpty()) 0 else on.legs.first
    is Step.Wait -> on.legIndex
    is Step.Ride -> on.legIndex
    is Step.Car -> on.legIndex
    is Step.Taxi -> legs.indexOf(on.leg)
    is Step.Cycle -> legs.indexOf(on.leg)
    is Step.Arrive -> legs.size
    else -> 0
}

internal fun stopsBehind(ride: Transit.Leg, r: Transit.Resolved, fix: Fix?, now: Long): Int =
    stopsProgress(ride, r.stops, busOn(ride, r, riderTrip(ride, r, fix, now)), fix, now).toInt().coerceAtLeast(0)

internal fun pointsBehind(ride: Transit.Leg, count: Int, r: Transit.Resolved): Set<Pair<Double, Double>> =
    ride.stops.take(count).mapNotNull { r.stops[it]?.point }.map { onRoute(it, ride.shape) }.toSet()

@Composable
internal fun NavigateMap(
    trip: Transit.Itinerary,
    r: Transit.Resolved,
    step: Step?,
    chosen: Map<Int, Int>,
    waitingFor: Pair<Transit.Leg, Transit.Leg?>?,
    here: Pair<Double, Double>?,
    fix: Fix?,
    heading: Float?,
    now: Long,
    following: Boolean = true,
    tapped: Long? = null,
    onTap: (Long?) -> Unit = {},
    // The trip's step now, whichever card is shown (step): what's behind the rider is gray by it, and stays so as the
    // cards are looked through.
    on: Step? = null,
    // The rider is on their way with the trip (begunBy).
    begun: Boolean = false,
    // The trip's whole way, when it was just started: the map comes down to the rider from it (TileMap).
    flyFrom: List<Pair<Double, Double>>? = null,
    // The rider is at the trip's end: the map shows the whole way and draws it once, from its start.
    arrived: Boolean = false,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    attribution: Boolean = true,
    // Only shown, as Home shows the step on now (MapPicture.kt): no buttons, no taps, and no halos, whose pulse would
    // have the map drawn thirty times a second for as long as Home is open.
    still: Boolean = false,
    onDrawn: (() -> Unit)? = null,
    onFailing: ((Boolean) -> Unit)? = null,
    firstFrame: Boolean = false,
) {
    val picked = remember(trip, chosen, r.stops) { chosenLegs(trip, chosen).let { if (trip.followsBus) it.map { l -> upToStop(l, r) } else it } }
    val legs = picked.filter { it.shape.size >= 2 }
    if (legs.isEmpty() && !still) return
    val rideLegs = picked.filter { it.kind == Transit.LegKind.RIDE }
    val rideLegsShapes = legs.filter { it.kind != Transit.LegKind.WALK }
    // The legs as they're drawn, joined at the stops (tripWays); how the rider is followed goes by the legs' own.
    val ways = remember(picked, r.stops) { tripWays(picked, r.stops) }
    fun wayOf(leg: Transit.Leg) = ways.getOrNull(picked.indexOfFirst { it === leg }) ?: leg.shape
    val rideWays = remember(rideLegsShapes, ways) { rideLegsShapes.map { wayOf(it) } }
    val tints = routeTints(rideLegsShapes, r, MapInk.light, MapInk.route)
    val noPlaceOn = rideWithNoPlace(on, chosen, fix, now)
    val arrivals = rideLegs.map { shownArrival(it, waitingFor, r, now, noPlaceOn) }
    // Each line's road and its stops before the rider boards, grey around the ride (rememberGreyRoad).
    val greys = rideLegs.indices.map { i -> androidx.compose.runtime.key(i) { rememberGreyRoad(rideLegs[i], shownArrival(rideLegs[i], waitingFor, r, now), r) } }
    val lineRoutes = greys.map { it.road }.filter { it.size >= 2 }
    val lineStopPoints = greys.flatMap { it.stops }
    val vehicles = arrivals.mapNotNull { it?.takeIf { a -> a.hasLocation } }
    val vehicleModes = remember(rideLegs, r, vehicles.map { it.tripId }) {
        rideLegs.mapNotNull { leg ->
            shownArrival(leg, waitingFor, r, now, noPlaceOn)?.takeIf { it.hasLocation }
                ?.let { it.tripId to modeOf(r.routeType(r.line(leg.lineId)?.agencyId ?: -1)) }
        }.toMap()
    }
    val stopPoints = remember(rideLegsShapes, r.stops) { rideStopPoints(rideLegsShapes, r.stops) }

    val chosenRide = when (step) {
        is Step.Wait -> boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first
        is Step.Ride -> boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first
        else -> null
    }
    val focusedVehicle = chosenRide?.let { shownArrival(it, waitingFor, r, now) }?.takeIf { it.hasLocation }
    val chosenFocus = when (step) {
        is Step.Wait -> chosenRide?.shape?.take(1)
        is Step.Ride -> chosenRide?.shape
        is Step.Arrive -> if (arrived) legs.flatMap { it.way } else step.focus.takeLast(1)
        else -> null
    }.orEmpty()
    val focus = chosenFocus.ifEmpty { step?.focus.orEmpty() }
        .ifEmpty { legs.flatMap { it.shape } }
    val framedPoints = remember(focus, focusedVehicle?.lat, focusedVehicle?.lon) { focus + listOfNotNull(focusedVehicle?.let { it.lat to it.lon }) }
    val mePulse = animateFloatAsState(if (here == null) 0f else 1f, tween(350), label = "meReveal")
    val vehicleAlpha = animateFloatAsState(if (vehicles.isEmpty()) 0f else 1f, tween(350), label = "vehicleReveal")
    // The rider has been on the walk the trip is on, or at the stop it waits at: the map goes with them from then on, however far off
    // they are.
    val heldWalk = remember(on, begun) { mutableStateOf(begun) }
    // Riding, the rider and the camera keep to the ride's road (RideRoad).
    // Only while the trip is on that ride: a rider looking at a ride's card from home stays where they are.
    val riddenRide = (on as? Step.Ride)?.let { boardingChoice(it.ride, it.wait, chosen[it.legIndex] ?: 0).first }
    val onRoad = riddenRide?.let { ride -> fix?.takeIf { it.isFresh(now) }?.let { RideRoad.place(ride, it) } }
    val shownHere = onRoad?.let { it.lat to it.lon } ?: here
    // A ride's card follows the rider whenever they are on it, even before the trip has moved on to it.
    val followFix = onRoad ?: fix
    var strayed by remember(on) { mutableStateOf(OffWalk()) }
    LaunchedEffect(on, fix) { (on as? Step.Wait)?.let { strayed = offStop(strayed, fix, it, r, now) } }
    val astray = strayed.sure && heldWalk.value
    val onFoot = step is Step.Walk || step is Step.Wait && astray
    val walkHeading = onFoot && heading != null
    val baseFollow = remember(step, chosenRide, followFix, now, following, heldWalk.value, astray, walkHeading, if (step is Step.Ride) heading else null) {
        if (following || step is Step.Ride) followFor(step, chosenRide, followFix, if (walkHeading) 0f else heading, now, heldWalk.value, astray) else null
    }
    val followed = if (onFoot && heading != null) baseFollow?.copy(bearing = heading) else baseFollow
    // Only shown (Home), it stays north up with the rider in the middle: a picture of where they are, not navigation.
    val follow = if (still) shownHere?.let { Follow(it.first, it.second, 0f, HOME_Z, centered = true) } else followed
    SideEffect { if (followed != null && step is Step.Walk || strayed.atIt) heldWalk.value = true }
    val ridingLeg = (step as? Step.Ride)?.let { chosenRide }
    // TileMap draws the driven part from the same glide as the rider's arrow itself.
    val riddenWay = rideWays.getOrNull(rideLegsShapes.indexOfFirst { it == riddenRide })
    val track = riddenWay?.takeIf { onRoad != null }
    // Lighten the gray road from the bus to the boarding stop, under every colored ride.
    // Only while the trip waits for a bus whose position is fresh and on its route, whichever card is shown: on the wait's
    // card alone, the road changed as the map zoomed from one card to the next (Noam, 27 Dec 2026).
    val awaited = if (trip.followsBus) chosenRide else waitingFor?.first
    val waitIndex = awaited
        ?.let { ride -> rideLegs.indexOfFirst { it.lineId == ride.lineId && it.fromStop == ride.fromStop && it.toStop == ride.toStop } } ?: -1
    val approach = remember(awaited, arrivals, greys, now / 5) {
        val none = emptyList<Pair<Double, Double>>()
        val ride = awaited ?: return@remember none
        // Not yet departed (3), it is not on the line's road yet.
        val bus = arrivals.getOrNull(waitIndex)?.takeIf { it.hasLocation && it.vehicleStatus != 3 } ?: return@remember none
        if (freshnessOf(bus.sampleUtc, now) == Freshness.OFF) return@remember none
        val stop = r.stop(ride.fromStop)?.point ?: ride.shape.firstOrNull() ?: return@remember none
        approachWay(greys.getOrNull(waitIndex)?.road.orEmpty(), bus.lat to bus.lon, stop)
    }
    // The stops it passes before the rider's stay as the road's other stops are: a white ring on them read as the stops
    // changing. Words about it (stops, minutes) are the wait card's: the map has none of its own.
    // Not seen through: drawn twice as the bus moves and one way fades into the next, it would be brighter.
    val approachInk = androidx.compose.ui.graphics.lerp(MapInk.routeIdle, MapInk.text, 0.38f)

    // The ride's stops already passed, grey as its card's stop list has them (StopRail).
    // Unknown progress is -1: none passed then.
    val passedCount = remember(riddenRide, r, fix, now) {
        riddenRide?.let { stopsBehind(it, r, fix, now) } ?: 0
    }
    val passedPoints = remember(riddenRide, passedCount, r.stops) {
        riddenRide?.let { pointsBehind(it, passedCount, r) }.orEmpty()
    }

    val current = when (step) {
        is Step.Walk -> picked.getOrNull(step.toLeg)
        is Step.Taxi -> step.leg
        is Step.Cycle -> step.leg
        is Step.Car -> step.leg
        is Step.Arrive -> rideLegsShapes.lastOrNull()
        else -> chosenRide
    }
    val order = rideOrder(rideLegsShapes.size, rideLegsShapes.indexOf(current))
    val over = arrived && step is Step.Arrive
    val riding = rideLegsShapes.indexOfFirst { it == riddenRide }
    // The rides the trip is past, gray whole.
    val firstLeg = legsBehind(on, picked)
    val done = remember(rideLegsShapes, firstLeg) {
        rideLegsShapes.indices.filterTo(HashSet()) { i -> picked.indexOfFirst { it === rideLegsShapes[i] } in 0 until firstLeg }
    }
    val walkLegs = legs.filter { it.kind == Transit.LegKind.WALK }
    val walks = remember(legs, ways, lineRoutes) { walksOver(walkLegs.map { wayOf(it) }, rideLegsShapes.map { it.shape } + lineRoutes) }
    val behind = remember(legs, lineRoutes) { walksOver(walkLegs.flatMap { leg -> leg.behind.map { it.way } }, rideLegsShapes.map { it.shape } + lineRoutes) }
    val inks = tints.mapIndexed { i, tint -> if (!over && i in done) MapInk.routeIdle else tint }
    val marks = remember(picked, inks, r, MapInk.light) { stationMarks(picked, rideLegsShapes, inks, r) }
    val entrance = rememberVectorPainter(Icons.AutoMirrored.Rounded.Login)
    val exit = rememberVectorPainter(Icons.AutoMirrored.Rounded.Logout)
    val density = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val drawn = rememberArrivalDraw(trip, over)
    val base = remember(over, lineRoutes, lineStopPoints, legs, rideWays, walks, behind, order, approach, approachInk, stopPoints, riding, passedPoints, done, tints, marks, MapInk.bg, MapInk.text, MapInk.icons, K.accent, dir) {
        val station = tripMarks(marks, if (trip.followsBus) null else legs.lastOrNull()?.shape?.lastOrNull(), entrance, exit, density, dir)
        MapGeometry(
            // Another line picked on the card: its road and stops fade in as the last one's fade out.
            // There, only the trip's own way: its rides in the passed part's grey, for the drawing to go over.
            lines = (if (over) emptyList() else lineRoutes.map { MapLine(it, MapInk.routeIdle, 3f, casing = 6f, fades = true, underRides = true) }) +
                // A followed bus's way to the stop is all there is to look at: in its line's color, as a ride is.
                listOfNotNull(if (trip.followsBus) approachLine(approach, tints.firstOrNull() ?: approachInk)?.copy(width = 4f, casing = 8f) else approachLine(approach, approachInk)) +
                // What the rider has walked before they strayed, gray under the way ahead, which fades over it into its new one.
                behind.clear.map { MapLine(it, MapInk.routeIdle, 2f, dashed = true) } +
                walks.clear.map { MapLine(it, MapInk.muted, 2f, dashed = true, fades = true) } +
                order.filter { !trip.followsBus }.asReversed().map { i -> MapLine(rideWays[i], if (over) MapInk.routeIdle else inks[i], 4f, casing = 8f, fades = true) },
            overRides = behind.over.map { MapLine(it, MapInk.routeIdle, 2.5f, dashed = true) } + walks.over.map { MapLine(it, MapInk.text, 2.5f, dashed = true) },
            dots = tripStops(rideLegsShapes, order, tints, r.stops, lineStopPoints,
                listOfNotNull(legs.firstOrNull()?.way?.firstOrNull()), stopPoints,
                riding, passedPoints, if (over) emptySet() else done),
            markers = station.markers,
            images = station.images,
        )
    }
    val geometry = if (!over) base else remember(base, drawn) {
        base.copy(lines = base.lines + drawRoute(rideWays.mapIndexed { i, way -> MapLine(way, tints[i], 4f, casing = 8f) }, drawn))
    }

    // Walking, the arrow is the way the phone faces; riding, the way the vehicle goes.
    val arrow = if (still && ridingLeg != null) {
        remember(ridingLeg, shownHere, focusedVehicle?.bearing) {
            shownHere?.let { bearingAlong(it.first, it.second, ridingLeg.shape) }
                ?: focusedVehicle?.bearing?.takeIf { it >= 0 }?.toFloat()
        }
    } else if (still) heading else when (step) {
        is Step.Walk -> heading
        is Step.Ride -> followed?.bearing
        else -> null
    }
    val nowSec = System.currentTimeMillis() / 1000
    fun tintOf(v: Transit.Arrival) = mapFreshColour(freshnessOf(v.sampleUtc, nowSec))
    val vehicleMarks = vehicles.map { v -> v to ringedMark(vehicleModes[v.tripId] ?: Mode.BUS, tintOf(v), 12f, 10f, density) }
    val headings = vehicles.filter { it.bearing >= 0 }.map { v -> v to headingMark(tintOf(v), 12f, density) }
    // The rider gliding from fix to fix, as the vehicles do (riderArrowGeometry).
    val me = riderArrowGeometry(shownHere, arrow?.let { 0f }, density, mePulse.value)
    // Each vehicle by its id, as RouteMap names them: the map sends this layer as one, and only what has an id.
    fun idOf(v: Transit.Arrival) = "v" + v.vehicleId.ifEmpty { v.tripId.toString() }.replace(':', '.')
    val live = MapGeometry(
        markers = vehicleMarks.map { (v, mark) -> MapMarker(v.lat, v.lon, mark.first, alpha = vehicleAlpha.value, id = idOf(v)) } +
            headings.map { (v, mark) ->
                MapMarker(v.lat, v.lon, mark.first, v.bearing.toFloat(), vehicleAlpha.value, turns = true, id = "${idOf(v)}:turn")
            },
        halos = me.halos + vehicles.map { v -> MapDot(v.lat, v.lon, tintOf(v).copy(alpha = 0.20f * vehicleAlpha.value), 20f, id = "${idOf(v)}:halo") },
        images = vehicleMarks.associate { it.second } + headings.associate { it.second } + me.images,
        buses = arrivals.mapIndexedNotNull { i, a ->
            if (still || a == null || !a.hasLocation || vehicleModes[a.tripId] != Mode.BUS) null
            else idOf(a) to MapBus(a, r.line(rideLegs[i].lineId)?.routeName.orEmpty())
        }.toMap(),
        tracks = vehicles.mapNotNull { a ->
            val path = KavLive.routeOf(a.vehicleId)?.let(KavLive::shapeNow).orEmpty()
            if (path.size >= 2 && vehicleModes[a.tripId] == Mode.BUS) idOf(a) to path else null
        }.toMap() + (if (track == null) emptyMap() else mapOf("me" to track)),
        // All in one source as they glide, so the rider's glow is never in two at once, drawn twice and brighter.
        together = true,
    )

    val reach = with(LocalDensity.current) { 36.dp.toPx() }
    Box(Modifier.fillMaxSize()) {
        TileMap(framedPoints, modifier, focusKey = Triple(step?.place, chosenRide?.tripId, over), name = "trip view",
            // Extensions' "trip" shapes (KavMap) show here too, as on the trip page; not on Home's still picture of it.
            extOn = if (still) null else "trip",
            fitMaxZoom = if (step is Step.Walk || step is Step.Arrive) 18.4f else Geo.MAX_Z.toFloat(),
            recenterOn = if (step is Step.Ride) null else remember(shownHere, legs) { recentreOn(shownHere, legs.map { it.shape }) },
            showRouteControl = !still && step is Step.Ride && follow == null,
            recenterControl = !still, touch = !still,
            contentPadding = contentPadding, follow = follow, flyFrom = flyFrom,
            rider = me.markers.firstOrNull(), riderHeading = if (still) arrow else arrow ?: heading, headingUpOn = shownHere.takeIf { !still && following && on !is Step.Ride && onFoot },
            geometry = geometry, live = if (still) live.copy(halos = emptyList()) else live, attribution = attribution, onDrawn = onDrawn,
            onFailing = onFailing, firstFrame = firstFrame, carryStill = still, stillOf = trip.takeIf { still },
            tripStill = if (still) null else Triple(trip, step?.place, chosenRide?.tripId),
            onTap = { at, proj ->
                onTap(vehicles.map { it to (proj.point(it.lat, it.lon) - at).getDistance() }
                    .filter { it.second <= reach }.minByOrNull { it.second }?.first?.tripId
                    ?.takeIf { it != tapped })
            },
        )
    }
}

// How much of the trip's way is drawn once the rider is at its end (0 to 1): from its start, once, as they arrive with the
// map in sight, and one soft tick as it gets there. All of it at once on a map opened after, or under something.
@Composable
private fun rememberArrivalDraw(trip: Transit.Itinerary, arrived: Boolean): Float {
    val way = remember(trip) { Animatable(if (arrived) 1f else 0f) }
    val hidden by rememberUpdatedState(LocalMapCovered.current || uk.noammm.kav.Pip.active)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(way, arrived) {
        if (!arrived || way.value >= 1f) return@LaunchedEffect
        if (hidden || currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) { way.snapTo(1f); return@LaunchedEffect }
        // The map comes back over the whole way, and its lines go grey, first.
        kotlinx.coroutines.delay(DRAW_AFTER_MS)
        way.animateTo(1f, tween(DRAW_MS))
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
    }
    // In steps: each one has the map take the lines in again.
    val step by remember(way) { derivedStateOf { (way.value * DRAW_STEPS).toInt() / DRAW_STEPS.toFloat() } }
    return step
}

private const val DRAW_AFTER_MS = 1_100L
private const val DRAW_MS = 1_200
private const val DRAW_STEPS = 40

@Composable
private fun VehicleCard(
    a: Transit.Arrival, leg: Transit.Leg, r: Transit.Resolved, now: Long, modifier: Modifier,
    onReport: (ReportFor) -> Unit, onClose: () -> Unit,
) {
    Column(
        // Taller than its room in large text or on a phone on its side, it scrolls.
        modifier.fillMaxWidth().glassSurface(K.rCard).verticalScroll(rememberScrollState()).padding(K.gap4),
        verticalArrangement = Arrangement.spacedBy(K.gap1),
    ) {
        val line = r.line(leg.lineId)
        val number = uk.noammm.kav.numberOf(leg, a.tripId, r)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(number.ifBlank { null }, line?.destination?.ifBlank { null }?.let { T("to ${shownName(it)}", "אל ${shownName(it)}") })
                    .joinToString(" · "),
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            KavIconButton(Icons.Rounded.Close, T("Close", "סגירה"), onClose, size = 36.dp)
        }
        val (headline, tint) = when {
            a.vehicleStatus == 3 -> T("Not departed yet", "טרם יצא") to K.dim
            else -> locationHeadline(a.sampleUtc, now)
        }
        // How fresh its position is ticks each second: only the number rolls (LiveText), the words stay put, and a new
        // state eases to its colour (LiveText eases it). A crossfade faded the whole line out and in every second.
        LiveText(headline, style = K.type.subhead.copy(fontSize = 14.sp), color = tint)
        if (a.sampleUtc > 0) updatedLine(a, headline, now)?.let { line -> LiveText(
            line,
            style = K.type.subhead,
        ) }
        val eta = a.rtUtc.takeIf { it > 0 } ?: a.staticUtc
        r.stopName(a.stopId)?.takeIf { it.isNotBlank() && eta > 0 }?.let {
            // Marked and coloured like the search results' departures.
            val d = a.departure()
            FlowRow {
                val upcoming = eta > now && d.state != Transit.TimeState.CANCELED
                val label = if (upcoming) T("Arrives at $it: ", "הגעה ל$it: ") else T("At $it: ", "ב$it: ")
                Text(label, style = K.type.subhead)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DepMarkGlyph(d, 12.dp); Spacer(Modifier.width(4.dp))
                    LiveText(whenLabel(eta, now), style = K.type.subhead, color = depColour(d))
                }
            }
        }
        if (a.platform.isNotBlank()) Text(T("Platform ${a.platform}", "רציף ${a.platform}"), style = K.type.subhead)
        KavLive.plateOf(a.vehicleId)?.let { Text(T("Number plate $it", "מספר רישוי $it"), style = K.type.subhead) }
        rememberBusKind(a.vehicleId)?.let { Text(it, style = K.type.subhead) }
        rideReport(leg, r, a, now, a.tripId)?.let { report ->
            Text(if (report.lightRail) T("Report this light rail", "דיווח על הרכבת הקלה") else if (report.train) T("Report this train", "דיווח על הרכבת הזו")
                else T("Report this bus", "דיווח על האוטובוס הזה"),
                fontSize = 14.sp, color = K.accentInk,
                modifier = Modifier.clickable(role = Role.Button) { onReport(report) }.padding(vertical = K.gap1))
        }
    }
}

// Reporting a problem on a ride to the ministry: a flag at the end of the ride's line.
@Composable
internal fun ReportButton(onClick: () -> Unit) =
    KavIconButton(Icons.Rounded.OutlinedFlag, T("Report a problem on this ride", "דיווח על בעיה בנסיעה הזו"), onClick, size = 36.dp)

// Changing from a train: the platform it comes in at, once it is known (the live times where the rider gets off have it,
// often not yet). On to a train at that station: whether it leaves from the same platform, and which, as the trip's details
// show it. On to a light rail, which has no platform numbers, the way it goes; on to a bus, its platform where the station
// numbers them. Null when none of it is known, for a ride that isn't a train, and where the platform it comes in at would be
// all there is to say to a rider leaving the trains: the trip ends there, or nothing is known of the bus or light rail.
internal fun platformChange(step: Step.Ride, ride: Transit.Leg, r: Transit.Resolved, chosen: Map<Int, Int>): String? {
    if (!r.isTrain(ride)) return null
    val inAt = r.alightPlatform(ride)
    val arrives = inAt.takeIf { it.isNotBlank() }?.let { T("You arrive on platform $it", "מגיעים לרציף $it") }
    val (next, nextWait) = step.change?.let { boardingChoice(it.ride, it.wait, chosen[it.legIndex] ?: 0) } ?: return null
    if (!r.isTrain(next)) return onwardFromTrain(next, nextWait, r)?.let { listOfNotNull(arrives, it).joinToString(" · ") }
    // The same station by the ministry's code; an extension's stops only by their own ids.
    val code = r.stop(next.fromStop)?.ministryCode()?.toString()
    val alight = r.stop(ride.toStop)?.ministryCode()?.toString()
    val there = next.fromStop == ride.toStop || !code.isNullOrBlank() && code == alight
    val out = if (there) r.platform(next, nextWait) else ""
    if (out.isBlank()) return arrives
    return when {
        inAt.isBlank() -> T("Your next train leaves from platform $out", "הרכבת הבאה יוצאת מרציף $out")
        inAt == out -> T("Your next train leaves from the same platform", "הרכבת הבאה יוצאת מאותו רציף")
        else -> T("You arrive on platform $inAt · your next train leaves from platform $out",
            "מגיעים לרציף $inAt · הרכבת הבאה יוצאת מרציף $out")
    }
}

// Changing from a bus to a bus: whether the next one leaves from the stop the rider gets off at, or from another stop with
// the same name, which its number and the walk to it tell apart (stops far apart can share one).
// Null for any other change: a stop with another name is on the walk's card, and a bus station's platforms on the wait's.
internal fun nextBusStop(step: Step.Ride, ride: Transit.Leg, r: Transit.Resolved, chosen: Map<Int, Int>): String? {
    val walk = step.changeWalk ?: return null
    val (next, nextWait) = step.change?.let { boardingChoice(it.ride, it.wait, chosen[it.legIndex] ?: 0) } ?: return null
    if (legMode(ride, r) != Mode.BUS || legMode(next, r) != Mode.BUS) return null
    val off = r.stop(ride.toStop)
    val on = r.stop(next.fromStop)
    val code = off?.ministryCode()
    if (next.fromStop == ride.toStop || code != null && code == on?.ministryCode())
        return if (r.platform(next, nextWait).isBlank()) T("Your next bus leaves from this same stop", "האוטובוס הבא יוצא מאותה תחנה") else null
    if (off == null || on == null || on.code.isBlank() || on.name.isBlank() || on.name.trim() != off.name.trim()) return null
    val far = if (walk > 0) walk.toDouble() else {
        val (a, b) = (off.point ?: return null) to (on.point ?: return null)
        metres(a.first, a.second, b.first, b.second)
    }
    return T("Your next bus leaves from another stop with this name: ${on.code}, ${distanceLabel(far)} away",
        "האוטובוס הבא יוצא מתחנה אחרת באותו שם: ${on.code}, במרחק ${distanceLabel(far)}")
}

// Where Street View stands and which way it looks, in degrees clockwise from north; without a heading Google picks one,
// which tends to be down the road. target: what it looks at, so a panorama Google took a few metres off still faces it.
// stop: the stop it shows, when Kav knows it, for extensions' stop photos (stop.photo).
internal class StreetLook(
    val at: Pair<Double, Double>, val heading: Int? = null, val target: Pair<Double, Double>? = at.takeIf { heading == null },
    val stop: Transit.StopInfo? = null,
)

// How far from the middle of the road a stop on it has its kerb, roughly.
private const val KERB_M = 6.0

// A stop as seen from the road its line takes: from the road's nearest point, facing the stop. One the road runs right
// over is on its right, where traffic drives here. Without the road, the stop itself, facing wherever Google likes.
internal fun lookAt(stop: Pair<Double, Double>, road: List<Pair<Double, Double>>): StreetLook {
    if (road.size < 2) return StreetLook(stop)
    val at = onRoute(stop, road)
    if (metres(at.first, at.second, stop.first, stop.second) >= 3) {
        return StreetLook(at, Math.floorMod(bearing(at.first, at.second, stop.first, stop.second).roundToInt(), 360), stop)
    }
    val heading = bearingAlong(at.first, at.second, road)?.plus(90f) ?: return StreetLook(stop)
    return StreetLook(at, Math.floorMod(heading.roundToInt(), 360), offsetBy(stop, heading, KERB_M))
}

// A stop of Kav's timetable, seen from the road its buses take there: all the timetable knows of that road is the stops
// before and after it on a trip that calls there. From the middle of the road, beside the stop, facing it on the right,
// where traffic drives here. A stop no trip leaves from, the stop itself.
internal fun lookAt(net: uk.noammm.kav.data.Net, stop: Int): StreetLook {
    val at = net.lat[stop].toDouble() to net.lon[stop].toDouble()
    for (i in net.dStart[stop] until net.dStart[stop + 1]) {
        val k = net.dConn[i]
        val t = net.tripOf(k)
        val before = (k - 1).takeIf { it >= net.tripStart[t] }?.let { net.stStop[it] } ?: stop
        val after = (k + 1).takeIf { it < net.tripStart[t + 1] }?.let { net.stStop[it] } ?: stop
        if (before == after) continue
        val way = bearing(net.lat[before].toDouble(), net.lon[before].toDouble(), net.lat[after].toDouble(), net.lon[after].toDouble())
        return StreetLook(offsetBy(at, way - 90f, KERB_M), Math.floorMod((way + 90f).roundToInt(), 360), at)
    }
    return StreetLook(at)
}

// A stop of a ride, seen from the road the ride takes. A train's line, or a cable car's, is no road to stand on: the
// station itself then.
internal fun lookAt(stop: Pair<Double, Double>, ride: Transit.Leg, r: Transit.Resolved, of: Transit.StopInfo? = null): StreetLook =
    lookAt(stop, if (legMode(ride, r) in OFF_ROAD) emptyList() else ride.shape).let { if (of == null) it else StreetLook(it.at, it.heading, it.target, of) }

private val OFF_ROAD = setOf(Mode.SUBWAY, Mode.TRAIN, Mode.FERRY, Mode.CABLE, Mode.GONDOLA, Mode.FUNICULAR)

internal fun rideStopPoints(legs: List<Transit.Leg>, stops: Map<Int, Transit.StopInfo>): List<Pair<Int, Pair<Double, Double>>> =
    legs.indices.flatMap { i ->
        val leg = legs[i]
        (leg.stops.mapNotNull { stops[it]?.point }.map { onRoute(it, leg.shape) } + listOfNotNull(
            leg.shape.firstOrNull().takeIf { stops[leg.fromStop]?.point == null && stops[leg.stops.firstOrNull()]?.point == null },
            leg.shape.lastOrNull().takeIf { stops[leg.toStop]?.point == null && stops[leg.stops.lastOrNull()]?.point == null },
        )).map { i to it }
    }.distinct()

// A followed bus's ride as the map has it: only the stop it's followed to. The rest of its way isn't the rider's, and the
// timetable knows it stop to stop, off the roads.
internal fun upToStop(leg: Transit.Leg, r: Transit.Resolved): Transit.Leg {
    val at = r.stop(leg.fromStop)?.point ?: leg.shape.firstOrNull()
    return if (leg.kind != Transit.LegKind.RIDE || at == null) leg else leg.copy(shape = listOf(at, at), stops = listOf(leg.fromStop))
}

// How far a timetable's stop can be from the grey road and still be drawn on it.
private const val APPROACH_STOP_M = 40.0

// A ride's line before it, grey: the road its bus takes up to the ring where the rider boards (the provider's shape for the
// bus; for a bus from Kav's server, which has none, the road of the route its id names), and the stops on that road
// before the rider boards (approachStops). From the ring on, the ride's own line is that road: the two come from two
// sources a few metres apart, and drawn both they were two roads side by side (Noam, 27 Dec 2026). Worked out again only
// when the bus's road changes, not at each tick: a road can be thousands of points.
internal class GreyRoad(val road: List<Pair<Double, Double>>, val stops: List<Pair<Double, Double>>)

@Composable
internal fun rememberGreyRoad(ride: Transit.Leg, arrival: Transit.Arrival?, r: Transit.Resolved): GreyRoad {
    val kav = rememberKavShape(arrival?.let { KavLive.routeOf(it.vehicleId) } ?: -1)
    val road = remember(ride, kav) {
        val on = r.stop(ride.fromStop)?.point ?: ride.shape.firstOrNull()
        val ring = on?.let { onRoute(it, ride.shape) }
        if (kav.size < 2 || ring == null) kav else upTo(kav, ring, ride.shape.lastOrNull())
    }
    val net = uk.noammm.kav.Loaded.net
    val stops by produceState(emptyList<Pair<Double, Double>>(), ride, road, net) {
        val number = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
        val from = r.stop(ride.fromStop)?.ministryCode()
        val to = r.stop(ride.toStop)?.ministryCode()
        value = if (road.size < 2 || number.isEmpty() || from == null || to == null) emptyList()
        else withContext(Dispatchers.IO) {
            approachStops(net, number, from, to)
                .filter { (lat, lon) -> distanceToPath(lat, lon, road) <= APPROACH_STOP_M }
                .map { onRoute(it, road) }
        }
    }
    return remember(road, stops) { GreyRoad(road, stops) }
}

// A line's road up to a stop's ring, joined to it. off: where the rider gets off, further on: a road that passes the ring
// again after that is cut at the earlier pass.
internal fun upTo(road: List<Pair<Double, Double>>, ring: Pair<Double, Double>, off: Pair<Double, Double>?): List<Pair<Double, Double>> {
    val before = off?.let { splitRoute(road, alongRoute(it, road)).first }
        ?.takeIf { distanceToPath(ring.first, ring.second, it) <= JOIN_M } ?: road
    return joined(splitRoute(before, alongRoute(ring, before)).first, null, ring)
}

// The same road on from where the rider gets off.
internal fun onFrom(road: List<Pair<Double, Double>>, off: Pair<Double, Double>): List<Pair<Double, Double>> =
    joined(splitRoute(road, alongRoute(off, road)).second, off, null)

// A grey road's stops as the map draws them: rings in the road's grey.
internal fun greyStopDots(stops: List<Pair<Double, Double>>): List<MapDot> = stops.flatMap { (lat, lon) ->
    listOf(MapDot(lat, lon, MapInk.bg, 5f), MapDot(lat, lon, Color.Transparent, 3f, MapInk.routeIdle, 1.6f))
}

// The stops a ride's line calls at before the rider boards, from the week on the phone: the line's trip that stops at the
// boarding stop and later where the rider gets off, its stops before the boarding one.
internal fun approachStops(net: uk.noammm.kav.data.Net?, number: String, from: Int, to: Int): List<Pair<Double, Double>> {
    val n = net ?: return emptyList()
    for (t in n.tripsOf(n.rShort.indices.filter { n.rShort[it] == number })) {
        val first = n.tripStart[t]
        val end = n.tripStart[t + 1]
        val board = (first until end).firstOrNull { n.code[n.stStop[it]] == from } ?: continue
        if (board > first && (board + 1 until end).any { n.code[n.stStop[it]] == to })
            return (first until board).map { k -> n.stStop[k].let { n.lat[it] to n.lon[it] } }
    }
    return emptyList()
}

// The stretch of a line's road from its bus to the rider's stop, lit while waiting. None when the
// bus is more than 80 m off that road or the stop more than 60 m, or the bus is already at or past the stop.
internal fun approachWay(road: List<Pair<Double, Double>>, bus: Pair<Double, Double>, stop: Pair<Double, Double>): List<Pair<Double, Double>> {
    if (road.size < 2) return emptyList()
    if (distanceToPath(bus.first, bus.second, road) > 80.0 || distanceToPath(stop.first, stop.second, road) > 60.0) return emptyList()
    val busAt = alongRoute(bus, road)
    val stopAt = alongRoute(stop, road)
    if (stopAt <= busAt + 15.0) return emptyList()
    return splitRoute(splitRoute(road, stopAt).first, busAt).second
}

internal fun approachLine(path: List<Pair<Double, Double>>, ink: Color): MapLine? =
    path.takeIf { it.size >= 2 }?.let { MapLine(it, ink, 3f, fades = true, underRides = true) }

// Whether the screen stays on for the step the trip is on, with its guidance in front: on a walk while the rider moves on
// (movedAt: when they last did), and in the last minutes before the bus comes and before getting off, a little past them
// for one that's late. For the rest of a ride and a long wait the phone does as it always does. due: when the bus waited
// for comes, or the ride gets to the rider's stop.
internal fun keepsScreenOn(step: Step?, now: Long, movedAt: Long, due: Long): Boolean = when (step) {
    is Step.Walk -> now - movedAt < SCREEN_S
    is Step.Wait, is Step.Ride -> due - now in -SCREEN_S..SCREEN_S
    else -> false
}

private const val SCREEN_S = 180L
// How far the phone has to go for a walking rider to count as moving on: further than a position wanders standing still.
private const val MOVED_ON_M = 25.0
