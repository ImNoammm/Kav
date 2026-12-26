package uk.noammm.kav.pay

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import uk.noammm.kav.data.PayCalls
import uk.noammm.kav.data.TicketScreens
import uk.noammm.kav.data.Tickets

// The button back to Kav over the payment app, after a Pay tap in Kav: Kav's icon and where it goes, one tap back. It is
// the ticket reader's own window (an accessibility overlay), so neither app needs Android's "Display over other apps".
// It only draws: it reads nothing of the payment app's screen but where its codes and top bar are, to stay off them.
//
// Kav arms it on a Pay tap (PayCalls.K_ARMED) and disarms it when it is back in front. Kav payments sees the payment app
// come up through the reader's events and shows the button while that app's own window is the one in front.
internal object BackButton {
    // How long after the Pay tap the payment app may take to come up; how long the button keeps watching once that app
    // is gone from the front (Android's camera permission, a payment sheet) or the phone is locked while paying.
    const val WAIT_MS = 15_000L
    const val AWAY_MS = 60_000L
    const val GIVE_UP_MS = 5 * 60_000L
    // How long "Got it" stays as Kav comes back in front with the ticket: read before it's gone.
    const val GOT_MS = 500L

    // What Kav payments can see at one look.
    data class Seen(
        val armed: Boolean, val chosen: Boolean, val front: Boolean, val screenOn: Boolean, val locked: Boolean,
        // Kav shares the screen with another app (split screen): the button, placed by the whole screen, could sit over the
        // other app, so it isn't shown.
        val split: Boolean = false,
    )

    fun shows(s: Seen) = s.armed && s.chosen && s.front && s.screenOn && !s.locked && !s.split

    // Whether to go on watching after a Pay tap: until the payment app has come up, then for as long as it stays, unless
    // hidden for so long that the rider has plainly moved on.
    fun watches(s: Seen, sinceArmMs: Long, seenApp: Boolean, hiddenMs: Long): Boolean = when {
        !s.armed || !s.chosen -> false
        !seenApp -> sinceArmMs < WAIT_MS
        !s.front -> hiddenMs < AWAY_MS
        else -> hiddenMs < GIVE_UP_MS
    }

    // What the button says while the reader has a purchase Kav saw (TicketReader.seenDone): reading its ticket, then got it
    // (Kav comes back by itself), or back to Back to Kav when the code doesn't come. A tap goes back to Kav in every one.
    enum class Reading { NO, READING, GOT }
    var reading by mutableStateOf(Reading.NO)

    // Where the button sits: against the left or right edge, at a fraction of the height between the bars.
    data class Spot(val right: Boolean, val y: Float)

    // Where the rider dragged it; null until they do.
    fun spot(text: String?): Spot? {
        val parts = text?.split(',')
        val y = parts?.getOrNull(1)?.toFloatOrNull()
        if (parts?.size != 2 || y == null || y.isNaN() || parts[0] !in setOf("L", "R")) return null
        return Spot(parts[0] == "R", y.coerceIn(0f, 1f))
    }

    // At first on the end side, TOP_DP under the status bar, where Android's keyboard never comes. From Rav-Pass 10.2.30's
    // layouts: its toolbars (ipsdk_toolbar_pay, ipsdk_toolbar_profile) are about 58 dp, with the route card in the middle and
    // Cancel or search at the end, and the scan screen has none; the bus scanner's frame, the drawer's ticket list and the
    // train and light rail screens' codes all start 130 dp or more below it. So only a title is under it.
    const val TOP_DP = 64
    fun first(rtl: Boolean, topPx: Int, room: Int) = Spot(right = !rtl, y = if (room > 0) (topPx.toFloat() / room).coerceIn(0f, 1f) else 0f)

    fun text(s: Spot) = (if (s.right) "R," else "L,") + "%.3f".format(java.util.Locale.US, s.y)

    // The window's corner for a spot, kept inside the screen and off the system bars.
    fun corner(s: Spot, screenW: Int, screenH: Int, w: Int, h: Int, top: Int, bottom: Int, margin: Int): Pair<Int, Int> {
        val x = if (s.right) screenW - w - margin else margin
        val room = (screenH - top - bottom - h).coerceAtLeast(0)
        return x.coerceAtLeast(0) to top + (s.y * room).toInt()
    }

    // Let go after a drag: to the nearer edge, at the height it was left.
    fun settle(x: Int, y: Int, screenW: Int, screenH: Int, w: Int, h: Int, top: Int, bottom: Int): Spot {
        val room = (screenH - top - bottom - h).coerceAtLeast(1)
        return Spot(right = x + w / 2 > screenW / 2, y = ((y - top).toFloat() / room).coerceIn(0f, 1f))
    }

    // A height for the button (at x, w by h) clear of every no-go place (left, top, right, bottom) it would cover: its own
    // if it covers none, else the nearest just above or below one, between minY and maxY. Its own when none is clear.
    fun clearY(x: Int, y: Int, w: Int, h: Int, noGo: List<IntArray>, minY: Int, maxY: Int, gap: Int): Int {
        val across = noGo.filter { it[0] < x + w && it[2] > x }
        fun clear(at: Int) = across.none { it[1] < at + h && it[3] > at }
        if (clear(y)) return y
        return across.flatMap { listOf(it[1] - h - gap, it[3] + gap) }.map { it.coerceIn(minY, maxY.coerceAtLeast(minY)) }
            .filter(::clear).minByOrNull { kotlin.math.abs(it - y) } ?: y
    }

    fun clampY(y: Int, screenH: Int, h: Int, top: Int, bottom: Int) = y.coerceIn(top, (screenH - bottom - h).coerceAtLeast(top))

    // ---- On the phone ----

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var service: TicketReader? = null
    // The Pay tap being watched for (Kav's time of it), and the last one done with: one button per tap.
    private var armedAt = 0L
    private var doneWith = 0L
    private var seenApp = false
    private var hiddenSince = 0L
    private var window: Shown? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("button", Context.MODE_PRIVATE)

    // An event from the payment app: a Pay tap in Kav not yet watched starts the watching.
    fun watch(reader: TicketReader) {
        if (armedAt != 0L) return
        val at = Bridge.state(reader).armedAt
        if (at == 0L || at == doneWith || System.currentTimeMillis() - at > WAIT_MS) return
        service = reader
        armedAt = at
        reading = Reading.NO
        seenApp = false
        hiddenSince = System.currentTimeMillis()
        main.removeCallbacks(look)
        main.post(look)
    }

    // Kav back in front, paying turned off, or the reader gone: gone at once, and no more watching until the next Pay tap.
    fun disarm() {
        main.removeCallbacks(look)
        if (armedAt != 0L) doneWith = armedAt
        armedAt = 0L
        // Its last word stays as it was while it fades (watch() starts the next one afresh).
        hide(if (reading == Reading.GOT) GOT_MS else 0)
        service = null
    }

    private val look = object : Runnable {
        override fun run() {
            val reader = service ?: return
            val state = Bridge.state(reader)
            val s = seen(reader, state.armedAt == armedAt, state.button, state.split)
            val now = System.currentTimeMillis()
            if (s.front) seenApp = true
            if (shows(s)) { show(reader); hiddenSince = now; window?.keepClear() } else hide()
            if (!watches(s, now - armedAt, seenApp, if (window != null) 0 else now - hiddenSince)) { disarm(); return }
            main.postDelayed(this, if (window != null) 250 else if (seenApp) 500 else 100)
        }
    }

    private fun seen(reader: TicketReader, armed: Boolean, chosen: Boolean, split: Boolean): Seen {
        // The payment app's own window the one in front: the active window's root is the payment app's and that window
        // is focused. While another app (Kav among them) is in front, the active window's root is that app's.
        val front = runCatching {
            val root = reader.rootInActiveWindow
            root?.packageName == TicketScreens.PACKAGE && root.window.let { Tickets.frontApp(it?.isFocused, it?.type) }
        }.getOrDefault(false)
        return Seen(
            armed = armed, chosen = chosen, front = front,
            screenOn = reader.getSystemService(PowerManager::class.java)?.isInteractive == true,
            locked = reader.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false,
            split = split,
        )
    }

    private fun show(reader: TicketReader) {
        if (window != null) return
        window = runCatching { Shown(reader) }.getOrNull()
    }

    // stay: how long it's still there first, over what comes in front.
    private fun hide(stay: Long = 0) {
        window?.leave(stay)
        window = null
    }

    // How Kav looks and says it, from Kav itself (PayCalls.PILL): its colors, the rider's language and the trip's line.
    class Look(b: Bundle?) {
        private val colors = b?.getIntArray(PayCalls.K_COLORS)?.takeIf { it.size == 7 }
            ?: intArrayOf(0xFF2C2C2E.toInt(), 0xFF48484A.toInt(), -1, 0xFFAEAEB2.toInt(), 0xFF8AB4F8.toInt(), 0xFF8AB4F8.toInt(), 0xFF3A3A3C.toInt())
        val surface = Color(colors[0]); val border = Color(colors[1]); val text = Color(colors[2]); val textSecondary = Color(colors[3])
        val accentInk = Color(colors[4]); val accent = Color(colors[5]); val track = Color(colors[6])
        val rtl = b?.getBoolean(PayCalls.K_RTL) ?: false
        val back = b?.getString(PayCalls.K_BACK) ?: "Back to Kav"
        val readingText = b?.getString(PayCalls.K_READING) ?: back
        val got = b?.getString(PayCalls.K_GOT) ?: back
        val line = b?.getString(PayCalls.K_LINE)?.takeIf { it.isNotBlank() }
    }

    // The button's window: just the size of the button, so every touch beside it goes to the payment app.
    private class Shown(val reader: TicketReader) {
        val wm: WindowManager = reader.getSystemService(WindowManager::class.java)
        val owner = Owner()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // In the screen's own coordinates (corner() adds the status bar itself; without it Android added it again), and
            // untouchable until it's in its place and showing.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.LEFT or Gravity.TOP; title = "Kav payments: back to Kav" }
        val icon: ImageBitmap? = runCatching {
            reader.packageManager.getApplicationIcon(BuildConfig.KAV_PACKAGE).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
        var look by mutableStateOf(Look(Bridge.pill(reader)))
        val frame = Drag(reader)
        val margin = (8 * reader.resources.displayMetrics.density).toInt()
        val tick: Runnable = object : Runnable {
            override fun run() { look = Look(Bridge.pill(reader)); describe(); main.postDelayed(this, 15_000) }
        }

        fun describe() {
            frame.contentDescription = look.back + (look.line?.let { ", $it" } ?: "")
        }

        init {
            val content = ComposeView(reader).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                setContent { Pill(icon, look, reading) }
            }
            frame.addView(content)
            // TalkBack reads the button by its own words and can press it.
            describe()
            frame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            frame.setViewTreeLifecycleOwner(owner)
            frame.setViewTreeSavedStateRegistryOwner(owner)
            owner.up()
            // Added unseen, placed once it has its size, then faded in: never a frame anywhere else.
            frame.alpha = 0f
            place(Spot(true, 0f), first = true)
            wm.addView(frame, params)
            frame.post {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                place(saved())
                frame.animate().alpha(1f).setDuration(180).start()
            }
            // The button's words change (Reading your ticket, Got it): kept against its edge as it grows or shrinks.
            frame.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ -> if (r - l != or_ - ol) at?.let { place(it) } }
            main.postDelayed(tick, 15_000)
        }

        // Where the rider dragged it, else the first spot under the status bar.
        fun saved(): Spot = spot(prefs(reader).getString("spot", null)) ?: screen().let { (_, h, top, bottom) ->
            first(look.rtl, (TOP_DP * reader.resources.displayMetrics.density).toInt(), h - top - bottom - frame.height)
        }

        fun screen(): IntArray {
            val m = wm.currentWindowMetrics
            val bars = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return intArrayOf(m.bounds.width(), m.bounds.height(), bars.top, bars.bottom)
        }

        var at: Spot? = null

        fun place(s: Spot, first: Boolean = false) {
            if (!first) at = s
            val (w, h, top, bottom) = screen().toList()
            val (x, y) = corner(s, w, h, frame.width, frame.height, top, bottom, margin)
            params.x = x; params.y = y
            if (!first) runCatching { wm.updateViewLayout(frame, params) }
        }

        // Never resting over a code, the scanner or the payment app's top bar buttons (TicketReader.noGo): it glides to the
        // nearest clear height when what's under it changes, and after a drop.
        private var gliding: android.animation.ValueAnimator? = null

        fun clearOf(x: Int, y: Int): Int {
            val noGo = runCatching { reader.noGo() }.getOrNull().orEmpty()
            val (_, h, top, bottom) = screen().toList()
            return clearY(x, y, frame.width, frame.height, noGo, top, h - bottom - frame.height, margin)
        }

        fun keepClear() {
            if (frame.dragging || gliding?.isRunning == true || frame.alpha == 0f) return
            val to = clearOf(params.x, params.y)
            if (to != params.y) glide(to)
        }

        fun glide(to: Int) {
            gliding?.cancel()
            gliding = android.animation.ValueAnimator.ofInt(params.y, to).setDuration(220).apply {
                addUpdateListener { params.y = it.animatedValue as Int; runCatching { wm.updateViewLayout(frame, params) } }
                start()
            }
        }

        // Fades out, and lets every touch through from now on.
        fun leave(stay: Long) {
            gliding?.cancel()
            main.removeCallbacks(tick)
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm.updateViewLayout(frame, params) }
            frame.animate().alpha(0f).setStartDelay(stay).setDuration(150).withEndAction(::remove).start()
        }

        private fun remove() {
            owner.down()
            runCatching { wm.removeViewImmediate(frame) }
        }

        // Moves with the finger past the touch slop; a touch that doesn't move is the tap. Let go, it goes to the nearer edge
        // and is remembered there.
        inner class Drag(ctx: Context) : FrameLayout(ctx) {
            private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
            private var downX = 0f; private var downY = 0f; private var fromX = 0; private var fromY = 0
            var dragging = false
                private set

            init {
                isClickable = true
                setOnClickListener { TicketReader.back(reader, null) }
            }

            override fun onInterceptTouchEvent(ev: MotionEvent) = true

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; fromX = params.x; fromY = params.y; dragging = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - downX; val dy = ev.rawY - downY
                        if (!dragging && dx * dx + dy * dy > slop * slop) dragging = true
                        if (dragging) {
                            val (w, h, top, bottom) = screen().toList()
                            params.x = (fromX + dx.toInt()).coerceIn(0, (w - width).coerceAtLeast(0))
                            params.y = clampY(fromY + dy.toInt(), h, height, top, bottom)
                            runCatching { wm.updateViewLayout(this, params) }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (dragging) {
                            dragging = false
                            val (w, h, top, bottom) = screen().toList()
                            // Dropped over a code or the scanner: the nearest clear height there, remembered.
                            val dropped = settle(params.x, params.y, w, h, width, height, top, bottom)
                            val (x, _) = corner(dropped, w, h, width, height, top, bottom, margin)
                            val s = settle(x, clearOf(x, params.y), w, h, width, height, top, bottom)
                            prefs(reader).edit().putString("spot", text(s)).apply()
                            place(s)
                        } else performClick()
                    }
                    MotionEvent.ACTION_CANCEL -> if (dragging) { dragging = false; place(saved()) }
                }
                return true
            }
        }
    }

    // A window has no activity to give Compose its lifecycle and saved state, so the button carries its own.
    private class Owner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        init { saved.performRestore(null) }
        fun up() { registry.currentState = Lifecycle.State.RESUMED }
        fun down() { registry.currentState = Lifecycle.State.DESTROYED }
    }
}

// The button itself: Kav's icon and where it goes, on Kav's raised surface with a firm edge, readable over anything. As
// it was inside Kav: Kav's type sizes, its capsule, its spinner.
@Composable
private fun Pill(icon: ImageBitmap?, look: BackButton.Look, reading: BackButton.Reading) {
    val strong = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = look.text)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = .2.sp, color = look.textSecondary)
    val capsule = RoundedCornerShape(50)
    CompositionLocalProvider(LocalLayoutDirection provides if (look.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        Row(
            // Measured by its words alone: a window is measured again within the size it still has, which cut them as it grew.
            Modifier.wrapContentSize(unbounded = true).clip(capsule).background(look.surface).border(1.dp, look.border, capsule)
                .heightIn(min = 44.dp).padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp)
                .animateContentSize(spring(dampingRatio = 1f, stiffness = 500f)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Kav's icon, or while it reads the ticket a small spinner in its place, then a check.
            AnimatedContent(reading, transitionSpec = {
                (fadeIn(tween(200)) + scaleIn(initialScale = .7f)) togetherWith fadeOut(tween(120))
            }, label = "pillMark") { r ->
                Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                    when (r) {
                        BackButton.Reading.NO -> icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(30.dp).clip(CircleShape)) }
                        BackButton.Reading.READING -> Spinner(20.dp, look.track, look.accent)
                        BackButton.Reading.GOT -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = look.accentInk, modifier = Modifier.size(26.dp))
                    }
                }
            }
            Column {
                val words = when (reading) {
                    BackButton.Reading.NO -> look.back
                    BackButton.Reading.READING -> look.readingText
                    BackButton.Reading.GOT -> look.got
                }
                // The old words fade out as the new fade in, and the button (alone: animateContentSize) eases to its new size.
                // The side is told by name: AnimatedContent takes "start" for the left in Hebrew too, and put the old words over the mark.
                AnimatedContent(words, contentAlignment = if (look.rtl) AbsoluteAlignment.TopRight else AbsoluteAlignment.TopLeft, transitionSpec = {
                    (fadeIn(tween(220)) togetherWith fadeOut(tween(150))).using(SizeTransform(clip = false) { _, _ -> snap() })
                }, label = "pillText") { Text(it, style = strong, maxLines = 1) }
                if (reading == BackButton.Reading.NO) look.line?.let {
                    // The ride and the stop to get off at: a long stop name takes a second line rather than being cut.
                    Text(it, style = caption, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 260.dp))
                }
            }
        }
    }
}

// A small turning arc, as Kav's own.
@Composable
private fun Spinner(size: Dp, track: Color, arc: Color) {
    val turn by rememberInfiniteTransition(label = "spinner").animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn",
    )
    Canvas(Modifier.size(size)) {
        val w = 2.5.dp.toPx()
        val box = Size(this.size.width - w, this.size.height - w)
        drawArc(track, 0f, 360f, false, Offset(w / 2, w / 2), box, style = Stroke(w))
        drawArc(arc, turn, 100f, false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
    }
}
