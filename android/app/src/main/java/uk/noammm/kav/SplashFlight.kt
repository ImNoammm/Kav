package uk.noammm.kav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import uk.noammm.kav.ui.SetupMotion
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// The launch screen's arrow and speed lines as splash_icon.xml moves them, for where Kav draws them itself: over the
// launch screen's hand-over, as the arrow takes off (SplashFlight) and in setup (SetupLogo). All of them, and Android's
// own icon, go by the one clock here, so they are in the same pose at any moment and none has to stop for the next.
// Times are ms into the icon's animation, places are in its 108 units. Keep this in step with splash_icon.xml.
internal object LaunchArrow {
    const val SHAKE = 200
    const val SHIFT = 0.5f
    const val SHIFT_FOR = 230
    const val TURN = 1.2f
    const val TURN_FOR = 310
    const val WAVE = 150
    const val WAVE_FOR = 120

    // When Android started the icon, by the clock of uptimeMillis.
    var start = 0L

    // As the launch screen says it, when it does.
    fun started(at: java.time.Instant?) {
        val ago = java.time.Duration.between(at ?: return, java.time.Instant.now()).toMillis()
        if (ago in 0..60_000) start = android.os.SystemClock.uptimeMillis() - ago
    }

    // Now, on the frame being drawn. Android's icon runs at the phone's animation speed (a developer setting).
    fun now(): Double {
        val speed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) android.animation.ValueAnimator.getDurationScale() else 1f
        return (AnimationUtils.currentAnimationTimeMillis() - start) / (if (speed > 0f) speed.toDouble() else 1.0)
    }

    private fun grown(at: Double, from: Int, length: Int) = SetupMotion.fastOutSlowIn(((at - from) / length).coerceIn(0.0, 1.0).toFloat())

    // How far the arrow has lifted, and how much of speed line i is there, 0 to 1.
    fun lift(at: Double) = 7 * grown(at, 100, 300)
    fun growth(i: Int, at: Double) = if (i == 1) grown(at, 150, 270) else grown(at, 190, 260)

    // The tremble: how far the arrow is to the side, and its turn, in degrees about (54, 60).
    fun shift(at: Double) = -SHIFT * swing(at, SHIFT_FOR)
    fun turn(at: Double) = TURN * swing(at, TURN_FOR)
    private fun swing(at: Double, length: Int) = if (at < SHAKE) 0f else sin(2 * PI * ((at - SHAKE) % length) / length).toFloat()

    // How the speed lines are bent: 1 as LINES has them, -1 the other way.
    fun bend(at: Double): Float {
        if (at < WAVE) return 1f
        val s = (at - WAVE) % (2 * WAVE_FOR) / WAVE_FOR
        return 1 - 2 * SetupMotion.fastOutSlowIn((if (s > 1) 2 - s else s).toFloat())
    }

    // How much of the tremble is left t ms into the take-off: it dies down as the arrow sets off, never standing still.
    fun left(t: Float): Float { val x = (t / 180f).coerceIn(0f, 1f); return 1 - x * x * (3 - 2 * x) }

    // The speed lines: where each is across, its top and its bottom.
    private val LINES = listOf(floatArrayOf(44f, 67f, 80f), floatArrayOf(54f, 64f, 81f), floatArrayOf(64f, 67f, 80f))
    const val LINE_COUNT = 3

    fun line(i: Int, bend: Float): Path {
        val (x, top, bottom) = LINES[i]
        val b = if (i == 1) -1.8f * bend else 1.8f * bend
        val s = (bottom - top) / 6
        return Path().apply {
            moveTo(x, top)
            cubicTo(x + b, top + s, x + b, top + 2 * s, x, top + 3 * s)
            cubicTo(x - b, top + 4 * s, x - b, top + 5 * s, x, bottom)
        }
    }
}

// The launch screen's exit (Android 12 and newer): the arrow dips and shoots up out of the pose it's in, leaning into an
// arc, with a trail in the rider's accent color behind it, as the launch screen's color (LaunchLook) fades and Kav shows
// through. Drawn here, in a view added to the SplashScreenView, because Android's own icon is a separate surface clipped
// to the icon's mask: it can't leave it.
// Until it takes off it trembles as that icon does, in the same pose at any moment (LaunchArrow), so nothing jumps. It
// never takes a touch: the screen under it is usable all along.
@SuppressLint("ViewConstructor")
class SplashFlight(context: Context, private val icon: View, private val accent: Int, ink: Int) : View(context) {
    private val fastOutSlowIn = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    // Time into the exit, ms (0 to TOTAL), set by MainActivity's animator.
    var t = 0f
        set(v) { field = v; invalidate() }

    // Until it takes off, Android's icon is over it and trembles on by itself however busy Kav is: only the arrow is here
    // then, a little smaller, or this one's speed lines stood still between that one's whenever Kav was held up.
    var beneath = false
        set(v) { if (v != field) { field = v; invalidate() } }

    // Whether it has drawn its arrow yet (it can't before the icon it takes over from is laid out).
    var drawn = false
        private set

    // How much of the launch screen's color is still there, 1 to 0.
    val backdrop get() = 1 - fastOutSlowIn.getInterpolation(((t - 60) / 240).coerceIn(0f, 1f))

    private val arrow = PathParser.createPathFromPathData(ARROW)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeWidth = 1.6f; color = if (ink == android.graphics.Color.WHITE) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 2.2f; color = ColorUtils.setAlphaComponent(ink, 0xD9)
    }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val light = ColorUtils.blendARGB(accent, android.graphics.Color.WHITE, 0.55f)
    private val part = Path()
    private val ribbon = Path()
    private val p = FloatArray(2)
    private val left = FloatArray(2 * (STEPS + 1))
    private val right = FloatArray(2 * (STEPS + 1))
    private val along = FloatArray(2 * (STEPS + 1))

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        // The icon's 72 visible units (18 to 90 of its 108) fill the icon view, centered on it.
        val unit = icon.width / 72f
        if (unit <= 0f) return
        drawn = true
        val at = LaunchArrow.now()
        val under = beneath && t == 0f
        // The next frame's pose; once it has taken off, `t` asks for each.
        if (t == 0f && !under) postInvalidateOnAnimation()
        val sx = icon.x + icon.width / 2f
        val sy = icon.y + icon.height / 2f - LaunchArrow.lift(at) * unit
        val d = min(width, height).toFloat()
        val k = if (under) 0.88f else scale(t)
        val arrowWidth = 45.5f * unit * k
        val u = progress(t)
        point(u, sx, sy, d, p)

        // The speed lines go with the arrow, still waving, and have faded by the time it shoots off.
        val lineAlpha = if (under) 0f else 1 - ((t - 30) / 110f).coerceIn(0f, 1f)
        if (lineAlpha > 0f) {
            canvas.save()
            canvas.translate(p[0] - 54 * unit, p[1] + (LaunchArrow.lift(at) - 54) * unit)
            canvas.scale(unit, unit)
            line.alpha = (0xD9 * lineAlpha).toInt()
            for (i in 0 until LaunchArrow.LINE_COUNT) {
                val path = LaunchArrow.line(i, LaunchArrow.bend(at))
                val grown = LaunchArrow.growth(i, at)
                if (grown >= 1f) canvas.drawPath(path, line)
                else if (grown > 0f) {
                    val m = PathMeasure(path, false)
                    part.reset()
                    m.getSegment(0f, m.length * grown, part, true)
                    canvas.drawPath(part, line)
                }
            }
            canvas.restore()
        }

        drawTrail(canvas, sx, sy, d, arrowWidth)

        if (t < TRAVEL) {
            // The trail took p for its own places.
            point(u, sx, sy, d, p)
            val outline = 1 - backdrop
            canvas.save()
            canvas.translate(p[0], p[1])
            canvas.rotate(heading(u, sx, sy, d))
            canvas.scale(unit * k, unit * k)
            canvas.translate(-54f, -54f)
            canvas.translate(LaunchArrow.shift(at) * LaunchArrow.left(t), 0f)
            canvas.rotate(LaunchArrow.turn(at) * LaunchArrow.left(t), 54f, 60f)
            // An edge in the other color keeps the arrow seen over a Kav of its own color as the launch screen's goes.
            if (outline > 0f) {
                edge.alpha = (0xD9 * outline).toInt()
                canvas.drawPath(arrow, edge)
            }
            // The glow comes on with the dip and keeps growing into the flight, over GLOW on the flight's own clock:
            // Android's icon has none, so at once it just appeared.
            val g = (t / GLOW).coerceIn(0f, 1f)
            val glow = g * g * (3 - 2 * g)
            if (glow > 0f) fill.setShadowLayer(6f, 0f, 0f, ColorUtils.setAlphaComponent(accent, (0xCC * glow).toInt())) else fill.clearShadowLayer()
            canvas.drawPath(arrow, fill)
            canvas.restore()
        }
    }

    // A tapering strip along the path the arrow just flew, faded toward its tail: the trailer's ribbon, short.
    private fun drawTrail(canvas: Canvas, sx: Float, sy: Float, d: Float, arrowWidth: Float) {
        val from = max(GO, t - TAIL)
        val to = min(t, TRAVEL)
        if (to - from < 1f) return
        for (i in 0..STEPS) {
            point(progress(from + (to - from) * i / STEPS), sx, sy, d, p)
            along[2 * i] = p[0]; along[2 * i + 1] = p[1]
        }
        for (i in 0..STEPS) {
            val a = max(0, i - 1); val c = min(STEPS, i + 1)
            var dx = along[2 * c] - along[2 * a]; var dy = along[2 * c + 1] - along[2 * a + 1]
            val len = kotlin.math.hypot(dx, dy).takeIf { it > 0f } ?: 1f
            dx /= len; dy /= len
            val age = (t - (from + (to - from) * i / STEPS)) / TAIL
            val w = max(0.5f, 0.36f * arrowWidth * (1 - age).coerceIn(0f, 1f).pow(0.6f)) / 2
            left[2 * i] = along[2 * i] - dy * w; left[2 * i + 1] = along[2 * i + 1] + dx * w
            right[2 * i] = along[2 * i] + dy * w; right[2 * i + 1] = along[2 * i + 1] - dx * w
        }
        val tx = along[0]; val ty = along[1]; val hx = along[2 * STEPS]; val hy = along[2 * STEPS + 1]
        ribbon.reset()
        ribbon.moveTo(left[0], left[1])
        for (i in 1..STEPS) ribbon.lineTo(left[2 * i], left[2 * i + 1])
        for (i in STEPS downTo 0) ribbon.lineTo(right[2 * i], right[2 * i + 1])
        ribbon.close()
        trail.shader = LinearGradient(tx, ty, hx, hy, intArrayOf(ColorUtils.setAlphaComponent(accent, 0), ColorUtils.setAlphaComponent(accent, 0x5C), ColorUtils.setAlphaComponent(accent, 0xA6)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(ribbon, trail)
        // A thinner, lighter core down its middle.
        core.style = Paint.Style.STROKE
        core.strokeCap = Paint.Cap.ROUND
        core.strokeWidth = 0.14f * arrowWidth
        core.shader = LinearGradient(tx, ty, hx, hy, ColorUtils.setAlphaComponent(light, 0), ColorUtils.setAlphaComponent(light, 0xC0), Shader.TileMode.CLAMP)
        ribbon.reset()
        ribbon.moveTo(tx, ty)
        for (i in 1..STEPS) ribbon.lineTo(along[2 * i], along[2 * i + 1])
        canvas.drawPath(ribbon, core)
    }

    companion object {
        // The exit's timeline, ms: the arrow dips a little below where it stands, passes it again at GO and is off the
        // screen at TRAVEL, faster all the way; its glow grows over GLOW; the trail drains TAIL after it, off screen.
        const val TRAVEL = 310f
        // How deep the dip is, as an overshoot's tension.
        private const val DIP = 0.8f
        const val GO = TRAVEL * DIP / (DIP + 1)
        const val GLOW = 240f
        const val TAIL = 90f
        const val TOTAL = TRAVEL + TAIL
        private const val STEPS = 20

        // Kav's arrow as splash_icon.xml draws it.
        private const val ARROW = "M52.47,33.55 A1.73,1.73 0 0,1 55.53,33.55 L76.76,74.34 A0.95,0.95 0 0,1 75.59,75.67 L54,67.68 L32.41,75.67 A0.95,0.95 0 0,1 31.24,74.34 Z"

        // How far along the curve the arrow is at time t, up to 1: a little back from its start, then speeding up.
        fun progress(t: Float): Float {
            val s = (t / TRAVEL).coerceIn(0f, 1f)
            return s * s * ((DIP + 1) * s - DIP)
        }

        // The arrow's size, 1 at take-off, smaller as it goes.
        fun scale(t: Float) = 1 - 0.38f * progress(t).coerceAtLeast(0f)

        // The flight's curve from the arrow's start (sx, sy) on a screen whose shorter side is d: straight up, the way it
        // points already, then leaning to the right and out past the top. Any other way to start had it turn on the spot.
        private fun controls(sx: Float, sy: Float, d: Float) = floatArrayOf(
            sx, sy,
            sx, sy - 0.42f * d,
            sx + 0.04f * d, sy - 0.95f * d,
            sx + 0.62f * d, sy - 1.5f * d,
        )

        fun point(u: Float, sx: Float, sy: Float, d: Float, out: FloatArray) {
            val c = controls(sx, sy, d)
            val v = 1 - u
            val a = v * v * v; val b = 3 * v * v * u; val e = 3 * v * u * u; val f = u * u * u
            out[0] = a * c[0] + b * c[2] + e * c[4] + f * c[6]
            out[1] = a * c[1] + b * c[3] + e * c[5] + f * c[7]
        }

        // Which way the curve goes at u, in degrees clockwise from straight up (the way the arrow points at rest).
        fun heading(u: Float, sx: Float, sy: Float, d: Float): Float {
            val c = controls(sx, sy, d)
            val v = 1 - u
            val dx = 3 * v * v * (c[2] - c[0]) + 6 * v * u * (c[4] - c[2]) + 3 * u * u * (c[6] - c[4])
            val dy = 3 * v * v * (c[3] - c[1]) + 6 * v * u * (c[5] - c[3]) + 3 * u * u * (c[7] - c[5])
            return Math.toDegrees(atan2(dx, -dy).toDouble()).toFloat()
        }
    }
}
