package uk.noammm.kav.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.exp

// Let go this far down, or thrown down, it opens.
private val OPENS_AT = 96.dp
private val THROWN = 700.dp
// The farther the cards are pulled the less they go with the finger, never past this.
private val FARTHEST = 320.dp

// Home's cards pulled down over its map: how far the finger has pulled, and where the cards are for it, in px.
internal class HomePull(private val farthest: Float) {
    var finger by mutableFloatStateOf(0f)
    val cards: Float get() = farthest * (1f - exp(-finger / farthest))
    // On its way to what it opens, no longer the finger's.
    var opening by mutableStateOf(false)
    var going: Job? = null

    fun Modifier.pulled(): Modifier = graphicsLayer { translationY = cards }
}

@Composable
internal fun rememberHomePull(): HomePull {
    val farthest = with(LocalDensity.current) { FARTHEST.toPx() }
    return remember(farthest) { HomePull(farthest) }
}

// The handle on Home's first card, as on Live's sheet. Pulled down it opens the trip under way, or Live with none (Noam,
// 26 Dec 2026); a tap does too. It takes no room of its own: it lies in the card's top edge, whichever card is first.
// Not there with no card under it (cards), as on a new rider's Home. onUp: a finger going up from it, which scrolls the list as anywhere else on it.
@Composable
internal fun HomeHandle(pull: HomePull, cards: Boolean, opens: String, onUp: (Float) -> Unit, onOpen: () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val far = with(density) { OPENS_AT.toPx() }
    val thrown = with(density) { THROWN.toPx() }
    fun back() { pull.going = scope.launch { animate(pull.finger, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = 500f)) { v, _ -> pull.finger = v } } }
    fun open() {
        if (pull.opening) return
        pull.opening = true
        onOpen()
        pull.going = scope.launch {
            // They go on down as Home fades, and are back in place behind what opened.
            animate(pull.finger, pull.finger + far, animationSpec = tween(200)) { v, _ -> pull.finger = v }
            delay(600)
            pull.opening = false
            back()
        }
    }
    val drag = rememberDraggableState { by ->
        if (pull.opening) return@rememberDraggableState
        if (by < 0f && pull.finger <= 0f) { onUp(by); return@rememberDraggableState }
        val was = pull.finger
        pull.finger = (was + by).coerceAtLeast(0f)
        if (was < far && pull.finger >= far) haptics.saveTick()
    }
    val seen by animateFloatAsState(if (cards) 1f else 0f, if (cards) tween(200) else snap(), label = "homeHandle")
    Box(
        Modifier.zIndex(1f).fillMaxWidth().layout { m, c ->
            val p = m.measure(c.copy(minHeight = 0))
            layout(p.width, 0) { p.place(0, 6.dp.roundToPx()) }
        }.then(with(pull) { Modifier.pulled() }),
        contentAlignment = Alignment.TopCenter,
    ) {
        if (cards) Box(
            Modifier.size(120.dp, 40.dp)
                .graphicsLayer { alpha = seen }
                .draggable(drag, Orientation.Vertical, onDragStarted = { if (!pull.opening) pull.going?.cancel() }, onDragStopped = { speed ->
                    if (!pull.opening) { if (pull.finger > 0f && (speed > thrown || pull.finger >= far && speed > -thrown)) open() else back() }
                })
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = opens, role = Role.Button) { open() }
                .semantics { contentDescription = opens },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(36.dp, 4.dp).clip(K.capsule).background(K.textTertiary.copy(alpha = .5f))) }
    }
}
