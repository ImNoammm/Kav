package uk.noammm.kav

import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.ON_WALK_M
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.WalkAlong
import uk.noammm.kav.ui.boarding
import uk.noammm.kav.ui.boardsAt
import uk.noammm.kav.ui.clockFormat
import uk.noammm.kav.ui.distanceTo
import uk.noammm.kav.ui.distanceToPath
import uk.noammm.kav.ui.isFresh
import uk.noammm.kav.ui.leaveAt
import uk.noammm.kav.ui.leavePlan
import uk.noammm.kav.ui.numberSaid
import uk.noammm.kav.ui.slack
import java.util.Date
import uk.noammm.kav.ui.steps

// Whether it is time to set off: the bus can still be made (the time left to its stop less the walk is not below
// nothing) and the margin is down to what was left for it. Once the bus can't be made it stays quiet: the plan has
// stopped working, which its own alert says.
internal fun leaveDue(slackS: Long, marginS: Int): Boolean = slackS in 0..marginS

// The trip's alert to set off for the first stop, from the walk's length and the bus's live time (key leave-<leg>).
internal fun leaveAlert(journey: ActiveJourney, current: Int, fix: Fix?, now: Long, fired: Set<String>): TripAlert? {
    if (journey.trip.followsBus) return followAlert(journey, fix, now, fired)
    val p = leavePlan(journey.trip)?.takeUnless { it.atStop } ?: return null
    val key = "leave-${p.legIndex}"
    if (key in fired) return null
    val steps = journey.steps()
    val step = steps.getOrNull(current) ?: return null
    val walking = step as? Step.Walk
    if (step !is Step.Start && (walking == null || walking.toLeg != p.legIndex)) return null
    // Told to hurry for its bus already (hurryAlert), or on their way: only that one is for them.
    if (fired.any { it.startsWith("$HURRY_KEY${p.legIndex}-") } || walking != null && hasLeft(journey, walking, fix, now)) return null
    val r = journey.resolved
    // The bus the trip's Leave at is for, which may be another of the card's lines than the plan's (boarding).
    val (ride, board) = boarding(p, r, journey.chosen, now)
    val line = numberSaid(ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() })
    if (line.isBlank()) return null
    if (board <= now) return null
    val stop = r.stops[ride.fromStop]
    if (!leaveDue(board - now - p.walkS, p.marginS)) return null
    val name = stop?.shown() ?: uk.noammm.kav.ui.placeLabel(journey.fromLabel)
    val time = clockFormat().format(Date(board * 1000))
    return TripAlert(
        key, T("Time to leave", "הגיע הזמן לצאת"),
        T("Line $line leaves at $time from $name", "קו $line יוצא ב-$time מ$name"),
        T("Time to leave for line $line", "הגיע הזמן לצאת לקו $line"), board,
    )
}

// How many seconds from now that alert comes, for the phone to be woken then, as for getting off (getOffWake): asleep, it was told only
// by the next place that came, and a phone lying still at home gets none. The bus was past making by then. Null with none to come.
internal fun leaveWake(journey: ActiveJourney, current: Int, now: Long, fired: Set<String>): Long? {
    val p = leavePlan(journey.trip) ?: return null
    val at = leaveAt(p, journey.resolved, journey.chosen, now)
    return (at - now).takeIf { it > 0 && leaveAlert(journey, current, null, at, fired) != null }
}

// Whether a rider on the trip's first walk has set out. The step alone doesn't say it: trips can be set to go on to that walk at
// once (Settings), with the rider still at home. As the trip itself sets out (done): away from where it starts, for a trip from
// elsewhere on the walk itself; or seen on along the walk before.
private fun hasLeft(journey: ActiveJourney, walk: Step.Walk, fix: Fix?, now: Long): Boolean {
    val leg = walk.leg
    val start = journey.trip.start ?: return false
    if (leg.behind.isNotEmpty() || WalkAlong.of(leg).along > LEFT_M) return true
    val live = fix?.takeIf { it.isFresh(now) } ?: return false
    return live.distanceTo(start) > LEFT_M + 3 * live.slack &&
        (journey.fromHere || distanceToPath(live.lat, live.lon, leg.shape) < ON_WALK_M + live.slack)
}

private const val LEFT_M = 60.0

// Whether the leave alert (key leave-<leg>) still applies: the trip is at its start or on the walk to the first stop, and
// the bus hasn't left: the plan's own, or the one the alert named (until, the time it gave; boarding). Past that the
// alert is taken down, as a replan alert is once the route is switched.
internal fun leaveStillDue(journey: ActiveJourney, current: Int, now: Long, until: Long = 0, fix: Fix? = null): Boolean {
    if (journey.trip.followsBus) return !busLeft(journey.trip, journey.resolved, now)
    val p = leavePlan(journey.trip) ?: return false
    val step = journey.steps().getOrNull(current) ?: return false
    if (step !is Step.Start && !(step is Step.Walk && step.toLeg == p.legIndex && !hasLeft(journey, step, fix, now))) return false
    return boardsAt(p, journey.resolved, journey.chosen) > now || until > now
}
