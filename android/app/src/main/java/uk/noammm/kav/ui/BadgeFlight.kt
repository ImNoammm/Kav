package uk.noammm.kav.ui

import android.animation.ValueAnimator
import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.toSize
import kotlin.math.roundToInt

// A line's badge goes along with the rider: from the row its line was opened from to its place on the line's page, and
// back to that row. With no such row on the screen, or Android's animations off, the pages change with nothing flying.

internal class BadgeLook(val number: String?, val mode: Mode, val plate: ModePlate?)

internal object BadgeFlight {
    class Spot(val key: String) {
        var look: BadgeLook? = null
        var at: LayoutCoordinates? = null
    }

    class Flight(val look: BadgeLook, val from: Rect, val source: String, val target: String) {
        // Where it is now, in the window, and how wide its target is.
        var now by mutableStateOf(from)
        var width by mutableFloatStateOf(from.width)
    }

    var flying by mutableStateOf<Flight?>(null)
        private set
    private val spots = HashMap<String, Spot>()
    private var tapped: Pair<String, Long>? = null
    // The line page open now, by its route, and the row it came from.
    private var origin: Pair<Int, String>? = null

    fun put(spot: Spot) { spots[spot.key] = spot }
    fun remove(spot: Spot) { if (spots[spot.key] === spot) spots.remove(spot.key) }
    fun hides(key: String): Boolean = flying?.let { it.source == key || it.target == key } == true

    // A row's badge was tapped, which may open its line's page a moment later.
    fun tap(key: String) { tapped = key to SystemClock.uptimeMillis() }

    // The line's page opens now.
    fun open(route: Int) {
        val key = tapped?.takeIf { badgeTapCounts(it.second, SystemClock.uptimeMillis()) }?.first
        tapped = null
        origin = key?.let { route to it }
        if (key != null) fly(key, pageKey(route))
    }

    // Back from the line's page.
    fun back(route: Int) {
        val to = origin?.takeIf { it.first == route }?.second
        origin = null
        if (to != null) fly(pageKey(route), to)
    }

    fun pageKey(route: Int) = "page:$route"

    private fun fly(source: String, target: String) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val look = spots[source]?.look ?: return
        // Turned round on its way: from where it is.
        val from = flying?.takeIf { it.target == source }?.now ?: placeOf(source) ?: return
        flying = Flight(look, from, source, target)
    }

    fun landed(f: Flight) { if (flying === f) flying = null }

    // Where a badge is in the window; null when it isn't on the screen, or a list's edge cuts it.
    fun placeOf(key: String): Rect? {
        val at = spots[key]?.at?.takeIf { it.isAttached } ?: return null
        return badgeInSight(Rect(at.positionInRoot(), at.size.toSize()), at.boundsInRoot())
    }
}

// A page that takes longer than this to open after the tap opened for another reason.
internal fun badgeTapCounts(tappedAt: Long, now: Long): Boolean = now - tappedAt in 0..2_000

// A badge's place, when nothing cuts its height: seen is what its parents leave of it. A page sliding in may still have it
// past the screen's side.
internal fun badgeInSight(place: Rect, seen: Rect): Rect? =
    place.takeIf { it.height > 0f && it.width > 0f && seen.height >= it.height * .9f }

// On a badge that can fly, by a key of its own among those on the screen.
@Composable
internal fun Modifier.badgeSpot(key: String, look: BadgeLook): Modifier {
    val spot = remember(key) { BadgeFlight.Spot(key) }
    spot.look = look
    DisposableEffect(spot) { BadgeFlight.put(spot); onDispose { BadgeFlight.remove(spot) } }
    return onGloballyPositioned { spot.at = it }.drawWithContent { if (!BadgeFlight.hides(key)) drawContent() }
}

// As long as a page takes to change.
private const val FLIGHT_MS = 300
// How long it waits for its place to come: a tab's page comes in once the last tab has gone.
private const val WAIT_MS = 250

// Over everything, the badge on its way.
@Composable
internal fun BadgeFlightHost() {
    val f = BadgeFlight.flying ?: return
    key(f) {
        var shows by remember { mutableFloatStateOf(1f) }
        LaunchedEffect(Unit) {
            try {
                var to = BadgeFlight.placeOf(f.target)
                val start = withFrameMillis { it }
                while (to == null && withFrameMillis { it } - start < WAIT_MS) to = BadgeFlight.placeOf(f.target)
                if (to == null) animate(1f, 0f, animationSpec = tween(120)) { v, _ -> shows = v }
                else {
                    var goal: Rect = to
                    f.width = goal.width
                    // Its place moves with the page coming in.
                    animate(0f, 1f, animationSpec = tween(FLIGHT_MS, easing = FastOutSlowInEasing)) { t, _ ->
                        BadgeFlight.placeOf(f.target)?.let { goal = it }
                        f.now = lerp(f.from, goal, t)
                    }
                }
            } finally { BadgeFlight.landed(f) }
        }
        Layout({ LinePlateBadge(f.look.number, f.look.mode, f.look.plate) }, Modifier.fillMaxSize().clearAndSetSemantics {}) { parts, limits ->
            val badge = parts.first().measure(limits.copy(minWidth = f.width.roundToInt().coerceAtMost(limits.maxWidth), minHeight = 0))
            layout(limits.maxWidth, limits.maxHeight) {
                val at = f.now.center - (coordinates?.positionInRoot() ?: Offset.Zero)
                val scale = f.now.height / badge.height
                badge.placeWithLayer((at.x - badge.width / 2f).roundToInt(), (at.y - badge.height / 2f).roundToInt()) {
                    scaleX = scale; scaleY = scale; alpha = shows
                }
            }
        }
    }
}
