package uk.noammm.kav.ui

// What is left of a walk: its card, the notification, when the rider gets there and whether they make their bus all go by
// this (WalkAlong), so they say one distance. Off the walk or roughly placed it stays as it was for HOLD_S, then it isn't known.
//
// Estimate from the walk's own path, not the straight-line distance to the stop. A street can
// take the rider farther from the stop for a while even while every step brings arrival closer.
internal class WalkDistance(private val shape: List<Pair<Double, Double>>) {
    private val length = pathLength(shape)
    private var lastFix: Fix? = null
    private var lastRemaining: Double? = null

    // Where the rider was last seen on it: how far along, what was left from there, and when.
    @Volatile var along = 0.0; private set
    @Volatile var left = length; private set
    @Volatile var seenAt = 0L; private set

    // Whether it has known how much is left of this walk: from then on the plan's whole length isn't it.
    val begun get() = seenAt > 0

    @Synchronized fun remaining(fix: Fix): Double? {
        if (fix == lastFix) return lastRemaining
        // An older one: the card has rough places the notification hasn't, and a lost position is asked about again. Older by
        // far, the phone's clock was put back.
        val newest = lastFix?.at ?: Long.MIN_VALUE
        if (fix.at < newest && fix.at >= newest - CLOCK_BACK_S) return lastRemaining
        if (fix.at < newest) { lastRemaining = null; along = 0.0; left = length; seenAt = 0 }
        lastFix = fix
        // A rough fix soon after a sharp one: the distance stays, so the card doesn't go back to the plan's figures for
        // one fix and to this again on the next.
        val held = lastRemaining?.takeIf { fix.at - seenAt <= HOLD_S }
        if (fix.accuracy !in 0f..50f && held != null) return held
        lastRemaining = null
        if (length < 1.0 || !length.isFinite() || fix.accuracy !in 0f..50f) return null
        val off = distanceToPath(fix.lat, fix.lon, shape)
        // Near the path, count the short link back to it. Far away, don't claim to know the
        // remaining walking route before the existing detour logic has found one: it stays as it was for as long as that
        // takes it.
        if (off > ON_WALK_M || !off.isFinite()) return held.also { lastRemaining = it }
        along = alongNext(fix.lat to fix.lon, shape, along - 30.0, maxOf(15.0, fix.accuracy.toDouble()))
        left = (length - along).coerceAtLeast(0.0) + off
        seenAt = fix.at
        return left.also { lastRemaining = it }
    }
}

// How long a sharp fix's distance stays through rough fixes after it, and ones off the walk.
private const val HOLD_S = 30L
private const val CLOCK_BACK_S = 900L
