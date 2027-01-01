package uk.noammm.kav.ui

import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine

// A page made before it's asked for, so the tap that opens it only has to show it. Making a whole page at once holds the
// screen for many frames; here it is made while the main thread has nothing to do, a few milliseconds at a time, so what
// is on the screen meanwhile (a scroll, the opening's arrow) loses no frame to it.

// How long one stretch may take: well within a frame at 120 a second.
private const val STRETCH_NS = 3_000_000L
private const val SOON_NS = 5_000_000L

// A list's rows are only made as it's measured, all of a screen's in one go: measured a strip taller each time, a row or
// two are made each time instead. Not for a page that works from its height.
internal const val STRIPS = 10

// Makes the page kept under this key in a SubcomposeLayout, which takes it as it is once it shows it. size: the room the
// page will have, null while it isn't known. A page asked for while it is being made is finished there and then, and what
// is left to do here does nothing.
// soon: for a page asked for already, which doesn't wait until the main thread has nothing else to do, but lets the frames
// between its pieces through.
internal suspend fun SubcomposeLayoutState.makeAhead(
    key: Any, size: () -> Constraints?, strips: Int = STRIPS, soon: Boolean = false, page: @Composable () -> Unit,
) {
    val piece: suspend (() -> Unit) -> Unit = if (soon) ::whenNext else ::whenIdle
    val making = createPausedPrecomposition(key, page)
    var made: SubcomposeLayoutState.PrecomposedSlotHandle? = null
    try {
        while (made == null) piece {
            val until = System.nanoTime() + if (soon) SOON_NS else STRETCH_NS
            // Applied in the same go: what it read may change by the next one, and it would have to go on.
            if (making.isComplete || making.resume { System.nanoTime() >= until }) made = making.apply()
        }
    } finally {
        if (made == null) making.cancel()
    }
    val room = size() ?: return
    for (strip in 1..strips) piece {
        val tall = room.maxHeight * strip / strips
        made?.takeIf { it.placeablesCount > 0 }?.premeasure(0, Constraints(room.minWidth, room.maxWidth, minOf(room.minHeight, tall), tall))
    }
}

// The room a page has, told to what works from it (MapPage) as the page is made: asked for in layout, all of the page was
// made there, in one go. Null where nobody says.
internal val LocalPageRoom = compositionLocalOf<IntSize?> { null }

@Composable
internal fun PageBox(modifier: Modifier, content: @Composable BoxScope.(maxWidth: Dp, maxHeight: Dp) -> Unit) {
    val room = LocalPageRoom.current ?: return BoxWithConstraints(modifier) { content(maxWidth, maxHeight) }
    Box(modifier) { with(LocalDensity.current) { content(room.width.toDp(), room.height.toDp()) } }
}

// A value a page works from, held as it was while the page doesn't show: a page made ahead, or a tab left, has nothing to
// work out again for each new place the rider is at.
@Composable
internal fun <T> heldWhileHidden(value: () -> T): T {
    val shown = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    val held = remember { arrayOf<Any?>(Snapshot.withoutReadObservation(value)) }
    if (shown) held[0] = value()
    @Suppress("UNCHECKED_CAST")
    return held[0] as T
}

// Waits until the page shows: one made ahead asks no server for anything before that.
internal suspend fun Lifecycle.untilShown() { currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) } }

// Runs work on the main thread the next time nothing waits for that thread.
internal suspend fun whenIdle(work: () -> Unit) = suspendCancellableCoroutine { c ->
    val queue = Looper.myQueue()
    val idle = MessageQueue.IdleHandler {
        if (c.isActive) runCatching(work).fold({ c.resume(Unit) }, { c.resumeWithException(it) })
        false
    }
    queue.addIdleHandler(idle)
    c.invokeOnCancellation { queue.removeIdleHandler(idle) }
}

// Runs work on the main thread after what waits for that thread already.
private suspend fun whenNext(work: () -> Unit) = suspendCancellableCoroutine { c ->
    val now = Runnable { if (c.isActive) runCatching(work).fold({ c.resume(Unit) }, { c.resumeWithException(it) }) }
    main.post(now)
    c.invokeOnCancellation { main.removeCallbacks(now) }
}

private val main = Handler(Looper.getMainLooper())
