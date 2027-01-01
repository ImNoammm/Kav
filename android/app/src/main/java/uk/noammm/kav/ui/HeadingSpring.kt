package uk.noammm.kav.ui

import kotlin.math.abs
import kotlin.math.exp

// A continuous, critically damped heading. New sensor readings change its goal without restarting its motion.
internal class HeadingSpring(initial: Float) {
    var value = initial
        private set
    private var speed = 0.0

    // most: as fast as it may turn, in degrees a second.
    fun step(goal: Float, seconds: Double, most: Double = Double.MAX_VALUE): Boolean {
        val delta = ((goal - value + 540f) % 360f - 180f).toDouble()
        if (abs(delta) < .02 && abs(speed) < .1) {
            value = goal
            speed = 0.0
            return false
        }
        val dt = seconds.coerceIn(0.0, .05)
        val w = 18.0
        val error = -delta
        val c = speed + w * error
        val decay = exp(-w * dt)
        val turn = delta + (error + c * dt) * decay
        val held = turn.coerceIn(-most * dt, most * dt)
        value = (((value + held) % 360 + 360) % 360).toFloat()
        speed = if (held == turn) (speed - w * c * dt) * decay else held / dt
        return true
    }
}
