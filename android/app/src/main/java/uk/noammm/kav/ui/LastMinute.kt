package uk.noammm.kav.ui

import uk.noammm.kav.data.Transit

// The seconds left until the bus waited for is at the stop, for its last minute on the wait card. Only where the time is
// that exact: the bus's own live time, worked out from where it was seconds ago, close to the stop. It only ever counts
// down. A time put off by a little holds the count where it is until the bus catches up with it; one put off by more, or a
// position gone old, ends it, and the card says the minutes or "now" as always. One for each line on the card.
internal class LastMinute {
    private var trip = 0L
    private var shown = 0L
    // The bus it's done with: come, or put off.
    private var over = 0L

    fun left(dep: Transit.Departure?, at: Transit.Arrival?, stop: Pair<Double, Double>?, now: Long): Long? {
        if (dep == null || dep.tripId == over) return null
        if (dep.tripId != trip) { trip = dep.tripId; shown = 0L }
        val left = if (at == null || at.rtUtc <= 0 || at.status == 3 || at.vehicleStatus == 2 || at.vehicleStatus == 3 || !at.hasLocation || stop == null) null
            else at.rtUtc - now
        val age = if (at == null) Long.MAX_VALUE else now - at.sampleUtc
        if (shown == 0L) {
            if (left == null || left !in 1..LAST_MINUTE_S || age > SECONDS_FRESH_S || metres(at!!.lat, at.lon, stop!!.first, stop.second) > SECONDS_NEAR_M) return null
            shown = left
            return left
        }
        if (left == null || left <= 0 || left > shown + SECONDS_OFF_S || age > SECONDS_OLD_S) { over = trip; return null }
        shown = minOf(shown, left)
        return shown
    }
}

private const val LAST_MINUTE_S = 59L
// How old the bus's position may be for its time to count in seconds, to begin with and while it counts.
private const val SECONDS_FRESH_S = 45L
private const val SECONDS_OLD_S = 75L
// A bus further than this isn't at the stop within a minute, whatever its time says.
private const val SECONDS_NEAR_M = 900.0
private const val SECONDS_OFF_S = 15L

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
internal const val MOVED_ON_M = 25.0
