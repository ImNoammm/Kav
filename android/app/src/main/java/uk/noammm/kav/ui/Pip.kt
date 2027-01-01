package uk.noammm.kav.ui

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.KavModel
import uk.noammm.kav.TripNotice
import uk.noammm.kav.data.Transit
import uk.noammm.kav.plateIcon
import uk.noammm.kav.trackerIcon
import uk.noammm.kav.tripNotice
import kotlin.math.roundToInt

// What lies over Kav's own screen, unseen while the small window shows the trip, and back as it was when Kav is opened
// again: a page an extension put on Kav's window itself, which showed there instead of the trip, and the windows of their
// own that sheets and dialogs are (which Android 10 and later can list).
internal class OverKav(private val activity: Activity) {
    private val hidden = mutableListOf<View>()

    fun hide(on: Boolean) {
        // One put away by its owner meanwhile stays away.
        hidden.forEach { if (it.visibility == View.INVISIBLE) it.visibility = View.VISIBLE }
        hidden.clear()
        if (!on) return
        var v: View = activity.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) ?: return
        while (true) {
            val p = v.parent as? ViewGroup ?: break
            for (i in p.indexOfChild(v) + 1 until p.childCount) hidden += p.getChildAt(i)
            v = p
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WindowInspector.getGlobalWindowViews().filterTo(hidden) {
            (it.layoutParams as? WindowManager.LayoutParams)?.type in WindowManager.LayoutParams.TYPE_APPLICATION..WindowManager.LayoutParams.LAST_SUB_WINDOW
        }
        // The bars' backgrounds are the window's own to show and hide.
        hidden.removeAll { it.visibility != View.VISIBLE || it.id == android.R.id.statusBarBackground || it.id == android.R.id.navigationBarBackground }
        hidden.forEach { it.visibility = View.INVISIBLE }
    }
}

// The same card the trip notification shows: what to do now, and the trip as one bar.
@Composable
fun PipOverlay(model: KavModel) {
    val journey = model.activeJourney
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis() / 1000; kotlinx.coroutines.delay(15_000) }
    }
    Box(Modifier.fillMaxSize().background(K.bg), contentAlignment = Alignment.CenterStart) {
        val accent = K.accent.toArgb()
        // Once seen gone, the bus stays so (rideGone), as on the trip's own screen.
        var goneBefore by remember(journey?.trip) { mutableLongStateOf(uk.noammm.kav.TripService.goneNow) }
        val gone = journey?.let { remember(it, model.journeyStep, model.fix, now, goneBefore) {
            rideGone(goneBefore, it.steps(), model.journeyStep, it.resolved, it.chosen, model.fix, now)
        } } ?: 0L
        SideEffect { goneBefore = gone }
        val n = journey?.let { remember(it, model.journeyStep, model.fix, now, accent, gone) {
            tripNotice(it, model.journeyStep, model.fix, now, accent, gone)
        } }
        if (n == null) {
            Text(T("Trip ended", "הנסיעה הסתיימה"), style = K.type.body, color = K.dim, modifier = Modifier.padding(K.gap4))
            return@Box
        }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            // The bar keeps its place under the words however tall the phone's text size makes them.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // How long or how far first: what the window is glanced at for. When the bus leaves your stop, or
                // gets you to yours, in the search results' colours for that time.
                val chip = pipChip(n)
                Column(horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (chip.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                        // Live, or by the timetable, as before every other time.
                        n.due?.takeIf { depMark(it) != DepMark.NONE }?.let { DepMarkGlyph(it, 12.dp); Spacer(Modifier.width(4.dp)) }
                        LiveText(
                            chip, style = K.type.subhead.tabular,
                            color = n.due?.let { depColour(it) } ?: K.text, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        )
                    }
                    val ride = n.line
                    if (ride != null) PipLine(ride, journey.resolved)
                    else {
                        val plate = remember(n.glyph, n.tint) { plateIcon(n.glyph, n.tint).asImageBitmap() }
                        Image(plate, contentDescription = null, modifier = Modifier.size(if (chip.isBlank()) 34.dp else 24.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(pipName(n), style = K.type.subhead.copy(color = K.text, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // The arrival time gives way first: half a time says nothing.
                    val more = n.brief.takeUnless { it in pipName(n) }.orEmpty()
                    FitText(listOf(listOf(more, n.arrive), listOf(more)).map { it.filter(String::isNotBlank).joinToString(" · ") }
                        .filter { it.isNotEmpty() }.distinct().ifEmpty { listOf(n.arrive) }, K.type.subhead)
                }
            }
            TripBar(n)
        }
    }
}

// The line ridden or waited for, on its plate as on the trip's cards.
@Composable
private fun PipLine(ride: Transit.Leg, r: Transit.Resolved) {
    val info = r.line(ride.lineId)
    val agency = info?.agencyId ?: -1
    LinePlateBadge(badgeName(ride, uk.noammm.kav.trainOf(ride), r), legMode(ride, r),
        linePlate(r.routeType(agency), agency) { Operators.of(r, agency) }, dense = true)
}

@Composable
private fun TripBar(n: TripNotice) {
    val tracker = remember(n.glyph, n.tint) { trackerIcon(n.glyph, n.tint).asImageBitmap() }
    val bg = K.bg
    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        val rtl = layoutDirection == LayoutDirection.Rtl
        fun at(x: Float) = if (rtl) size.width - x else x
        val bar = 6.dp.toPx()
        val gap = 2.dp.toPx()
        val total = n.max.coerceAtLeast(1).toFloat()
        val y = size.height / 2
        var x = 0f
        for ((length, colour) in n.parts) {
            val w = length / total * size.width
            val a = at(x + gap / 2); val b = at(x + w - gap / 2)
            drawRoundRect(
                Color(colour), topLeft = Offset(minOf(a, b), y - bar / 2),
                size = Size(kotlin.math.abs(b - a).coerceAtLeast(bar), bar), cornerRadius = CornerRadius(bar / 2),
            )
            x += w
        }
        // The rides' stops, as the map draws them: a ring in the line's colour, grey once passed. One too close to the
        // last ring drawn is left out, so stops close together (a loop's) don't run into a smudge; the last always shows.
        var lastRing = Float.NEGATIVE_INFINITY
        n.stops.forEachIndexed { i, (place, colour) ->
            val x = place / total * size.width
            val last = i == n.stops.lastIndex
            if (x - lastRing < bar * 2.4f && !last) return@forEachIndexed
            lastRing = x
            val c = Offset(at(x), y)
            drawCircle(bg, bar * 0.95f, c)
            drawCircle(Color(colour), bar * 0.6f, c, style = Stroke(1.5.dp.toPx()))
        }
        val t = size.height
        val cx = at((n.progress / total * size.width).coerceAtMost(size.width - t / 2).coerceAtLeast(t / 2))
        drawImage(
            tracker, dstOffset = IntOffset((cx - t / 2).roundToInt(), 0),
            dstSize = IntSize(t.roundToInt(), t.roundToInt()),
        )
    }
}

// The notice's title without what its chip says: the time a ride leaves or arrives at ("Bus 7 · 3 min", "3 min · Savidor"),
// or how far a walk still is ("350 m · Savidor").
internal fun pipTitle(n: TripNotice): String = when {
    n.dueText.isNotEmpty() && n.title.endsWith(" · ${n.dueText}") -> n.title.removeSuffix(" · ${n.dueText}")
    n.chip.isNotEmpty() && n.title.startsWith("${n.chip} · ") -> n.title.removePrefix("${n.chip} · ")
    else -> n.title
}

// The small window's first words: the stop or place gone to, or waited at, as the figure beside them is about it; else the
// title.
internal fun pipName(n: TripNotice): String = n.place.ifEmpty { pipTitle(n) }

// The chip, left off where the title still says its time ("Leave at 2:47 PM" beside a "2:47 PM" chip said it twice).
internal fun pipChip(n: TripNotice): String = n.chip.takeUnless { it.isNotEmpty() && it in pipTitle(n) }.orEmpty()

// The smallest a line of the small window gets, and the smallest at which a fuller way to say it is still chosen
// over a shorter one.
private const val FIT_MIN_SP = 11f
private const val FIT_FULL_MIN_SP = 12f

// One line of the small window: the first of its ways to say it, the fullest first, that fits at a size from the
// style's own down to FIT_FULL_MIN_SP; else the shortest, down to FIT_MIN_SP. Measured before it is drawn, so it
// never shows cut and then shrinks. Too long even then, it ends in "…".
@Composable
private fun FitText(ways: List<String>, style: androidx.compose.ui.text.TextStyle) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = constraints.maxWidth
        val (text, size) = remember(ways, style, room) {
            fun fits(t: String, sp: Float) =
                measurer.measure(text = t, style = style.copy(fontSize = sp.sp), softWrap = false, maxLines = 1).size.width <= room
            ways.forEachIndexed { i, t ->
                val floor = if (i == ways.lastIndex) FIT_MIN_SP else FIT_FULL_MIN_SP
                var sp = style.fontSize.value
                while (sp > floor && !fits(t, sp)) sp = (sp - 1f).coerceAtLeast(floor)
                if (i == ways.lastIndex || fits(t, sp)) return@remember t to sp
            }
            "" to FIT_MIN_SP
        }
        Text(text, style = style.copy(fontSize = size.sp), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}
