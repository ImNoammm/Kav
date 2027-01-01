package uk.noammm.kav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// The launch screen's flying arrow as splash_icon.xml moves it, for where Kav draws it itself: over the launch screen's
// hand-over, as the arrow takes off (SplashFlight) and in setup (SetupLogo). All of them, and Android's own icon, go by
// the one clock here, so they are in the same pose at any moment and none has to stop for the next.
// Times are ms into the icon's animation, places are in its 108 units. Keep this in step with splash_icon.xml.
internal object LaunchArrow {
    // The arrow's size, of the app icon's: it leaves room for what passes it.
    const val SIZE = 0.8f

    // It rises this far above the middle, from LOW, and is there at IN.
    const val LIFT = 8f
    const val LOW = -12f
    const val IN = 420
    // From here on, nine tenths of the way up, it may take off: it goes on rising into its flight.
    const val UP = 220

    // The slow surge: how far forward, for how long each way, and how much longer the slipstream gets with it.
    const val SURGE = 1.6f
    const val SURGE_FOR = 1300
    const val STRETCH = 0.18f

    // What passes it: each streak runs down its lane x, once a lap, starting at `from` of it. Their laps and starts are
    // chosen so that some always pass, from soon after the start on, and no two keep time.
    class Streak(val x: Float, val length: Float, val width: Float, val alpha: Float, val lap: Int, val from: Float)
    val STREAKS = listOf(
        Streak(23.5f, 24f, 2.2f, 0.85f, 570, 0.98f), Streak(85f, 21f, 2.2f, 0.85f, 730, 0.01f),
        Streak(28.5f, 17f, 1.7f, 0.6f, 840, 0.88f), Streak(80f, 19f, 1.7f, 0.6f, 790, 0.04f),
        Streak(34f, 15f, 1.7f, 0.6f, 1020, 0.88f), Streak(74.5f, 16f, 1.7f, 0.6f, 930, 0.96f),
        Streak(42f, 13f, 1.3f, 0.45f, 1320, 0f), Streak(65f, 12f, 1.3f, 0.45f, 1170, 0.82f),
    )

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

    private fun arriving(at: Double, from: Int) = 1 - (1 - ((at - from) / (IN - from)).coerceIn(0.0, 1.0)).pow(3).toFloat()

    // How far above the middle it has risen, how far it is into its surge (0 to 1), and how long its slipstream is.
    fun lift(at: Double) = LOW + (LIFT - LOW) * arriving(at, 0)
    fun surge(at: Double) = if (at < IN) 0f else ((1 - cos(PI * (at - IN) / SURGE_FOR)) / 2).toFloat()
    fun slipstream(at: Double) = arriving(at, 100) * (1 + STRETCH * surge(at))

    // Where the top of a streak is in its lane, 0 to 108.
    fun top(s: Streak, at: Double) = ((at / s.lap + s.from) % 1 * 108).toFloat()

    // t ms into a take-off: how much of the surge and of the slipstream is left, and how far ahead of the clock the
    // streaks are, which speed up from the pace they have.
    fun left(t: Float) = 1 - smooth(t / 180)
    fun slipLeft(t: Float) = 1 - smooth((t - 40) / 200)
    fun rush(t: Float) = t * t / 150

    private fun smooth(u: Float): Float { val x = u.coerceIn(0f, 1f); return x * x * (3 - 2 * x) }
}

// Draws what makes the arrow fly, in the icon's 108 units.
internal class LaunchWind(ink: Int) {
    private val clear = ColorUtils.setAlphaComponent(ink, 0)
    // launch_streak.xml's: the streaks come and go softly inside the icon's round mask.
    private val round = RadialGradient(54f, 54f, 35.5f, intArrayOf(ink, ink, clear), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
    private val wider = Matrix()
    private val streak = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; shader = round }
    private val slip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(54f, 68f, 54f, 102f, ColorUtils.setAlphaComponent(ink, 0x99), clear, Shader.TileMode.CLAMP)
    }
    private val slipPath = PathParser.createPathFromPathData("M48,62 H60 L54.3,102 H53.7 Z")

    // The streaks passing it, t ms into a take-off: faster, longer and over more of the screen as it goes.
    fun streaks(canvas: Canvas, at: Double, t: Float = 0f, alpha: Float = 1f) {
        val go = (t / SplashFlight.TRAVEL).coerceIn(0f, 1f)
        val size = 1 + 1.3f * go
        wider.setScale(size, size, 54f, 54f)
        round.setLocalMatrix(wider)
        for (s in LaunchArrow.STREAKS) {
            streak.strokeWidth = s.width
            streak.alpha = (255 * s.alpha * alpha).toInt()
            // The laps before and after it too: past the mask, where they show only in a take-off.
            val top = LaunchArrow.top(s, at + LaunchArrow.rush(t))
            for (lap in -1..1) canvas.drawLine(s.x, top + 108 * lap, s.x, top + 108 * lap + s.length * size, streak)
        }
    }

    // The slipstream behind it, in the arrow's own place and size.
    fun slipstream(canvas: Canvas, at: Double, t: Float = 0f) {
        val left = LaunchArrow.slipLeft(t)
        if (left <= 0f) return
        slip.alpha = (255 * left).toInt()
        canvas.save()
        canvas.scale(1f, LaunchArrow.slipstream(at), 54f, 62f)
        canvas.drawPath(slipPath, slip)
        canvas.restore()
    }
}

// The launch screen's exit (Android 12 and newer): the arrow speeds up out of the pose it's in, leaning into an arc, as
// the streaks rush past it, with a trail in the rider's accent color behind it, as the launch screen's color (LaunchLook) fades and Kav shows
// through. Drawn here, in a view added to the SplashScreenView, because Android's own icon is a separate surface clipped
// to the icon's mask: it can't leave it.
// Until it takes off it flies on as that icon does, in the same pose at any moment (LaunchArrow), so nothing jumps. It
// never takes a touch: the screen under it is usable all along.
@SuppressLint("ViewConstructor")
class SplashFlight(context: Context, private val icon: View, private val accent: Int, ink: Int) : View(context) {
    private val fastOutSlowIn = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    // Time into the exit, ms of its own (0 to TOTAL), set by MainActivity's animator, which runs it at SPEED.
    var t = 0f
        set(v) { field = v; invalidate() }

    // Until it takes off, Android's icon is over it and flies on by itself however busy Kav is: only the arrow is here
    // then, a little smaller, or this one's streaks stood still between that one's whenever Kav was held up.
    var beneath = false
        set(v) { if (v != field) { field = v; invalidate() } }

    // Whether it has drawn its arrow yet (it can't before the icon it takes over from is laid out).
    var drawn = false
        private set

    // How much of the launch screen's color is still there, 1 to 0.
    val backdrop get() = 1 - fastOutSlowIn.getInterpolation((t / 240).coerceIn(0f, 1f))

    private val arrow = PathParser.createPathFromPathData(ARROW)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeWidth = 1.6f; color = if (ink == android.graphics.Color.WHITE) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    private val wind = LaunchWind(ink)
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val light = ColorUtils.blendARGB(accent, android.graphics.Color.WHITE, 0.55f)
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
        val sy = icon.y + icon.height / 2f - (LaunchArrow.lift(at) + LaunchArrow.SURGE * LaunchArrow.surge(at) * LaunchArrow.left(t)) * unit
        val d = min(width, height).toFloat()
        val k = LaunchArrow.SIZE * if (under) 0.88f else scale(t)
        val arrowWidth = 45.5f * unit * k
        val u = progress(t)
        point(u, sx, sy, d, p)

        // The streaks pass where the icon is, and go with the launch screen's color.
        if (!under && backdrop > 0f) {
            canvas.save()
            canvas.translate(icon.x + icon.width / 2f, icon.y + icon.height / 2f)
            canvas.scale(unit, unit)
            canvas.translate(-54f, -54f)
            wind.streaks(canvas, at, t, backdrop)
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
            if (!under) wind.slipstream(canvas, at, t)
            // An edge in the other color keeps the arrow seen over a Kav of its own color as the launch screen's goes.
            if (outline > 0f) {
                edge.alpha = (0xD9 * outline).toInt()
                canvas.drawPath(arrow, edge)
            }
            // The glow grows into the flight, over GLOW on the flight's own clock:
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
        val from = max(0f, t - TAIL)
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
        // The exit's timeline, ms at SPEED 1: the arrow speeds up all the way and is off the screen at TRAVEL; its glow grows over
        // GLOW; the trail drains TAIL after it, off screen.
        const val TRAVEL = 330f
        const val GLOW = 240f
        const val TAIL = 90f
        const val TOTAL = TRAVEL + TAIL
        // How fast that runs: 0.25 s to the edge of the screen, and Home is whole under it in 0.18 s.
        const val SPEED = 4f / 3
        private const val STEPS = 20

        // Kav's arrow as splash_icon.xml draws it.
        private const val ARROW = "M52.47,33.55 A1.73,1.73 0 0,1 55.53,33.55 L76.76,74.34 A0.95,0.95 0 0,1 75.59,75.67 L54,67.68 L32.41,75.67 A0.95,0.95 0 0,1 31.24,74.34 Z"

        // How far along the curve the arrow is at time t, up to 1.
        fun progress(t: Float) = (t / TRAVEL).coerceIn(0f, 1f).pow(2.4f)

        // The arrow's size, 1 at take-off, smaller as it goes.
        fun scale(t: Float) = 1 - 0.38f * progress(t)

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
