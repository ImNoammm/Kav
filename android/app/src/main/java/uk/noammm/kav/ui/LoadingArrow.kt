package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

// Kav's one sign that something is on its way, a download or an answer: its own arrow flies around a circle and draws it
// behind it, as it flies into the logo in setup. How far around it is, is how much has come (share). With nothing to
// measure (share null or 0: an answer awaited, before the first bytes, or all of them here and being opened) it flies on
// around with a short tail; with all of it here (share 1) the circle closes and the arrow lands in the middle. It goes only
// forward, from any of these to any other. label: what TalkBack says; null where words beside it say it.
@Composable
internal fun LoadingArrow(
    share: Float? = null, modifier: Modifier = Modifier, size: Dp = 24.dp,
    ink: Color = K.accentInk, track: Color = K.fillStrong, label: String? = null,
) {
    val flight = remember { ArrowFlight() }
    Fly(flight, share)
    ArrowCanvas(flight, modifier.clearAndSetSemantics {
        if (label == null) return@clearAndSetSemantics
        contentDescription = label
        progressBarRangeInfo = share?.takeIf { it > 0f }?.let { ProgressBarRangeInfo(it.coerceAtMost(1f), 0f..1f) } ?: ProgressBarRangeInfo.Indeterminate
    }, size, ink, track)
}

@Composable
internal fun Fly(flight: ArrowFlight, share: Float?) {
    val now by rememberUpdatedState(share)
    LaunchedEffect(flight) {
        // Animations off: each state as it stands, with no way between.
        val still = (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) <= 0f
        var last = withFrameNanos { it }
        while (true) {
            val at = withFrameNanos { it }
            flight.step(now, if (still) 60f else ((at - last) / 1e9f).coerceIn(0f, .05f), still)
            last = at
        }
    }
}

@Composable
internal fun ArrowCanvas(flight: ArrowFlight, modifier: Modifier = Modifier, size: Dp, ink: Color = K.accentInk, track: Color = K.fillStrong) {
    val small = size < 40.dp
    Canvas(modifier.size(size)) {
        val d = this.size.minDimension
        val w = max(2.25.dp.toPx(), d * .055f)
        // The arrow's length: large enough to be Kav's arrow in a row's icon, quieter by its circle's size when large.
        val arrow = d * (if (small) .42f else .26f)
        val r = d / 2 - arrow * .5f
        val c = center
        val box = Size(2 * r, 2 * r)
        val corner = Offset(c.x - r, c.y - r)
        val landed = FastOutSlowInEasing.transform(flight.landing)
        // Room for the arrow between what it has drawn and what's ahead, closing as it leaves the circle to land.
        val room = Math.toDegrees((arrow * .62f / r).toDouble()).toFloat() * (1 - landed)
        val drawn = (flight.head - flight.tail).coerceAtMost(360f)
        drawArc(track, flight.head + room - 90f, (360f - 2 * room).coerceAtLeast(0f), false, corner, box, style = Stroke(w, cap = StrokeCap.Round))
        val line = drawn - room
        // The line's own light, from its start (0) to the arrow (1): see ArrowFlight.light.
        if (line > .5f) rotate(flight.tail - 90f, c) {
            val lit = Array(LIGHTS + 2) { i ->
                if (i > LIGHTS) 1f to ink.copy(alpha = ink.alpha * flight.light(0f, landed))
                else (line / 360f * i / LIGHTS) to ink.copy(alpha = ink.alpha * flight.light(i / LIGHTS.toFloat(), landed))
            }
            drawArc(Brush.sweepGradient(*lit, center = c), 0f, line, false, corner, box, style = Stroke(w, cap = StrokeCap.Round))
        }
        val turn = (flight.head - 90f) * PI.toFloat() / 180f
        val x = c.x + r * cos(turn) * (1 - landed)
        val y = c.y + r * sin(turn) * (1 - landed)
        // Along its way, and up as in the logo once it has landed.
        val tilt = (flight.head + 90f) % 360f
        val lean = tilt + ((if (tilt > 180f) 360f else 0f) - tilt) * landed
        val unit = arrow / ARROW_UNITS * (1 + .25f * landed)
        withTransform({
            translate(x, y)
            rotate(lean, Offset.Zero)
            scale(unit, unit, Offset.Zero)
            translate(-54f, -54.6f)
        }) { drawPath(ARROW, ink) }
    }
}

private const val LIGHTS = 24

// Kav's arrow as its icon draws it (ic_launcher_foreground), in the icon's 108 units.
private const val ARROW_UNITS = 43f
private val ARROW by lazy {
    PathParser().parsePathString("M52.47,33.55 A1.73,1.73 0 0,1 55.53,33.55 L76.76,74.34 A0.95,0.95 0 0,1 75.59,75.67 L54,67.68 L32.41,75.67 A0.95,0.95 0 0,1 31.24,74.34 Z").toPath()
}

// Where the arrow is and where its line begins, in degrees from the top, counted on through each lap so neither ever
// goes back; and how far it has landed.
internal class ArrowFlight {
    var head by mutableFloatStateOf(0f); private set
    var tail by mutableFloatStateOf(0f); private set
    var landing by mutableFloatStateOf(0f); private set
    private var known = 0f
    private var clock by mutableFloatStateOf(0f)
    // The lap the share is measured on, once there's one to measure.
    private var lap = Float.NaN

    // How bright the line is at a place along it, 0 its start and 1 the arrow. Flying with nothing to measure, a tail
    // that fades out behind the arrow. Measured, a light runs along it into the arrow over and over, so it's never still
    // while a slow download stands. Landed, all of it is lit.
    fun light(at: Float, landed: Float): Float {
        val run = (clock % PULSE_S) / PULSE_S * 1.5f - .25f
        val near = (1 - kotlin.math.abs(at - run) / .25f).coerceAtLeast(0f)
        val measured = .6f + .4f * near * near * (3 - 2 * near)
        val flown = known * measured + (1 - known) * at
        return flown + (1 - flown) * landed
    }

    // As far around as a finger has pulled it, from the top.
    fun pull(share: Float) {
        head = 360f * share; tail = 0f; landing = 0f; known = 1f; lap = 0f
    }

    fun step(share: Float?, dt: Float, still: Boolean = false) {
        clock += dt
        val target = if (share == null || share <= 0f) 0f else 1f
        known += (target - known) * ease(dt, .2f)
        fly(share, dt, still)
    }

    private fun fly(share: Float?, dt: Float, still: Boolean) {
        if (share == null || share <= 0f) {
            lap = Float.NaN
            landing = 0f
            if (still) { head = TAIL; tail = 0f; return }
            head += LAP_SPEED * dt
            tail = max(tail, tail + (head - TAIL - tail) * ease(dt, .18f))
            return
        }
        // The first top it hasn't passed, or the one it's on: what has come is drawn from there.
        if (lap.isNaN()) lap = floor(head / 360f) * 360f
        val goal = lap + 360f * share.coerceAtMost(1f)
        // It's past that already, on the lap it flew while there was nothing to measure: on to the next.
        if (goal < head - 1f && landing == 0f) { lap += 360f; return fly(share, dt, still) }
        val pace = ease(dt, .3f)
        // Never faster than it flies when it doesn't know, so a jump in what has come is still a flight.
        head += ((goal - head) * pace).coerceIn(0f, if (still) Float.MAX_VALUE else LAP_SPEED * 1.6f * dt)
        tail = max(tail, tail + (lap - tail) * pace).coerceAtMost(head)
        landing = if (share >= 1f && goal - head < 4f) (landing + dt / LAND_S).coerceAtMost(1f) else 0f
    }

    private fun ease(dt: Float, over: Float) = 1 - exp(-dt / over)

    companion object {
        const val LAP_SPEED = 260f
        const val TAIL = 80f
        const val LAND_S = .35f
        const val PULSE_S = 1.6f
    }
}

// A row's icon, with the download in its place while there is one: the arrow lands before the icon comes back, when the
// download came whole (ready).
@Composable
internal fun DownloadIcon(share: Float?, downloading: Boolean, ready: Boolean, size: Dp = 24.dp, label: String, icon: @Composable () -> Unit) {
    var showing by remember { mutableStateOf(downloading) }
    if (downloading) showing = true
    LaunchedEffect(downloading) {
        if (downloading || !showing) return@LaunchedEffect
        if (ready) kotlinx.coroutines.delay(900)
        showing = false
    }
    AnimatedContent(showing, transitionSpec = { fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(150)) },
        contentAlignment = Alignment.Center, label = "downloadIcon") { on ->
        Box(contentAlignment = Alignment.Center) { if (on) LoadingArrow(if (downloading) share else 1f, size = size, label = label) else icon() }
    }
}
