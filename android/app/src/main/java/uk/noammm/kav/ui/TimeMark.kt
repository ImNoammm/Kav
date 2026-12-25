package uk.noammm.kav.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import uk.noammm.kav.data.Transit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

// The mark before a time: the signal in the time's color while it's live, struck through and gray while it isn't (d null
// is a time from the timetable alone), and the marks a live source adds (a delay, a bus off its route). A time that turns
// live while it's on the screen wakes its signal (SignalMark); any other new mark fades in over the old.
@Composable
fun DepMarkGlyph(d: Transit.Departure?, size: Dp = 11.dp) {
    val mark = d?.let(::depMark) ?: DepMark.LIVE_OFF
    val live = mark == DepMark.LIVE || mark == DepMark.LIVE_STILL
    val signal = live || mark == DepMark.LIVE_OFF
    // The signal as it was last, for while another mark comes over it, and its live color while it goes quiet.
    var awake by remember { mutableStateOf(live) }
    var tint by remember { mutableStateOf(K.realtime) }
    var quiet by remember { mutableStateOf(K.scheduled) }
    if (signal) awake = live
    if (live && d != null) tint = depColour(d)
    if (mark == DepMark.LIVE_OFF) quiet = if (d != null) depColour(d) else K.scheduled
    // The other marks ease to a new color too.
    val other = animateColorAsState(d?.let { depColour(it) } ?: K.scheduled, tween(220), label = "markTint")
    val shown = remember { booleanArrayOf(false) }
    Crossfade(if (signal) DepMark.LIVE else mark, animationSpec = tween(220), label = "mark") { kind ->
        when (kind) {
            DepMark.LIVE, DepMark.LIVE_STILL, DepMark.LIVE_OFF -> SignalMark(awake, tint, quiet, size, joins = remember { shown[0] })
            DepMark.WARNING -> WarnGlyph(other.value, size)
            DepMark.DELAY -> ClockGlyph(other.value, size)
            DepMark.CLOCK -> ClockGlyph(K.muted, size)
            DepMark.NONE -> Unit
        }
    }
    SideEffect { shown[0] = true }
}

// The signal waking and going quiet, one drawing with one progress: the strike draws back along its own line into the
// dot, then the dot and its waves light one after the other, out toward the time, while the time beside them rolls
// (LiveText takes as long); going quiet is the same way back. A change on the way turns it around from where it is. Only a
// change wakes it: opened, scrolled back to or on the phone's power saver, it's simply as it should be. joins: it comes in
// place of another mark, so it lights as it fades in, with no strike to draw back.
@Composable
private fun SignalMark(live: Boolean, tint: Color, quiet: Color, size: Dp, joins: Boolean) {
    val woken = remember { Animatable(if (!live) 0f else if (joins) STRIKE_PART else 1f) }
    val ctx = LocalContext.current
    LaunchedEffect(live) {
        val to = if (live) 1f else 0f
        if (woken.value == to) return@LaunchedEffect
        if (savingPower(ctx)) woken.snapTo(to)
        else woken.animateTo(to, tween((MORPH_MS * abs(to - woken.value)).roundToInt(), easing = LinearEasing))
    }
    // Asleep, a new live color isn't seen: it's there before the first part lights.
    val asleep by remember { derivedStateOf { woken.value == 0f } }
    val lit = animateColorAsState(tint, if (asleep) snap() else tween(220), label = "signalTint")
    val gray = animateColorAsState(quiet, tween(220), label = "signalQuiet")
    Canvas(Modifier.size(size)) { drawSignal(woken.value, lit.value, gray.value) }
}

// The share of the progress the strike takes to draw back.
internal const val STRIKE_PART = .4f

// How much of the strike is left, of 1.
internal fun strikeLeft(woken: Float): Float = 1f - FastOutSlowInEasing.transform((woken / STRIKE_PART).coerceIn(0f, 1f))

// How far a part of the signal has lit: the dot (0), the near wave (1), the far wave (2). The dot starts as the strike's
// last bit reaches it.
internal fun partLit(woken: Float, part: Int): Float = ((woken - .3f - part * .2f) / .3f).coerceIn(0f, 1f)

// The signal: a dot and two waves, out to the end side, toward the time it marks. A part swells a little as it lights.
internal fun DrawScope.drawSignal(woken: Float, live: Color, quiet: Color) = mirrorInRtl {
    val w = size.width
    val h = size.height
    val foot = Offset(w * .24f, h * .80f)
    val line = w * .11f
    fun color(part: Int) = lerp(quiet, live, partLit(woken, part))
    fun swell(part: Int) = 1f + .3f * sin(PI.toFloat() * partLit(woken, part))
    drawCircle(color(0), w * .13f * swell(0), foot)
    for (part in 1..2) {
        val r = w * if (part == 1) .42f else .70f
        drawArc(
            color(part), startAngle = -90f, sweepAngle = 60f, useCenter = false,
            topLeft = Offset(foot.x - r, foot.y - r), size = Size(r * 2, r * 2),
            style = Stroke(line * swell(part), cap = StrokeCap.Round),
        )
    }
    // Across the waves, from beside the dot.
    val left = strikeLeft(woken) * .72f
    if (left > 0f) drawLine(quiet, Offset(w * .14f, h * .86f), Offset(w * (.14f + left), h * (.86f - left)), line, StrokeCap.Round)
}
