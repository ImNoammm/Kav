package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.currentCoroutineContext
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size

// Something on its way: a short accent capsule gliding along a quiet track, the way a vehicle moves along its line,
// eased at both ends, and the words saying what is loading.
@Composable
fun LoadingPulse(label: String, modifier: Modifier = Modifier) {
    Column(
        modifier.semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LoadingTrack()
        Spacer(Modifier.height(K.gap3))
        Text(label, style = K.type.subhead)
    }
}

// The capsule and its track alone, where no words fit (a map still loading).
@Composable
fun LoadingTrack() {
    val travel by rememberInfiniteTransition(label = "loading").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "travel",
    )
    val track = K.fillStrong
    val ink = K.accentInk
    Canvas(Modifier.width(120.dp).height(4.dp)) {
        val h = size.height
        val run = size.width * .32f
        val x = mirrorX(travel) * (size.width - run)
        drawRoundRect(track, cornerRadius = CornerRadius(h / 2))
        drawRoundRect(ink, Offset(x, 0f), Size(run, h), CornerRadius(h / 2))
    }
}

// The same track for something whose size is known: its capsule grows from the start as it comes, and with nothing to
// measure (share null: before the first bytes, or all of them here and being opened) it glides as LoadingTrack's does.
@Composable
fun FillingTrack(share: Float?) {
    val travel by rememberInfiniteTransition(label = "loading").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "travel",
    )
    val length by animateFloatAsState(share ?: .32f, tween(300), label = "length")
    val glide by animateFloatAsState(if (share == null) 1f else 0f, tween(300), label = "glide")
    val track = K.fillStrong
    val ink = K.accentInk
    Canvas(Modifier.width(120.dp).height(4.dp)) {
        val h = size.height
        val run = (size.width * length).coerceAtLeast(h)
        val x = travel * glide * (size.width - run)
        drawRoundRect(track, cornerRadius = CornerRadius(h / 2))
        drawRoundRect(ink, Offset(if (T.rtl) size.width - run - x else x, 0f), Size(run, h), CornerRadius(h / 2))
    }
}

// Kav's track in the room a pull opens above a list (pulled: how far, 1 at the point where letting go asks for the list
// again). Pulled, it comes in and its capsule grows from the start with the pull, whole at that point; asking, the capsule
// glides as LoadingTrack's does, and goes on gliding as the room closes.
@Composable
fun PullTrack(pulled: () -> Float, asking: Boolean, reach: Dp, modifier: Modifier = Modifier) {
    var glides by remember { mutableStateOf(false) }
    if (asking) glides = true
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val askingNow by androidx.compose.runtime.rememberUpdatedState(asking)
    androidx.compose.runtime.LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { pulled() }.collect { p ->
            if (p <= 0f) glides = false
        }
    }
    // A tick as the pull passes the point where letting go asks, as a sheet's detent has.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        var past = false
        androidx.compose.runtime.snapshotFlow { pulled() >= 1f }.collect { now ->
            if (now && !past && !askingNow) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            past = now
        }
    }
    Box(
        modifier.fillMaxWidth().height(reach).graphicsLayer {
            val p = pulled()
            // In the middle of the room the pull has opened.
            translationY = (p * reach.toPx() - size.height) / 2
            alpha = p.coerceIn(0f, 1f)
        },
        contentAlignment = Alignment.Center,
    ) {
        if (glides) LoadingTrack()
        else {
            val track = K.fillStrong
            val ink = K.accentInk
            Canvas(Modifier.width(120.dp).height(4.dp)) {
                val h = size.height
                val run = size.width * .32f * pulled().coerceIn(0f, 1f)
                drawRoundRect(track, cornerRadius = CornerRadius(h / 2))
                if (run > 0f) drawRoundRect(ink, Offset(if (T.rtl) size.width - run else 0f, 0f), Size(run, h), CornerRadius(h / 2))
            }
        }
    }
}

@Composable
fun LoadingBlock(label: String, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxSize().padding(bottom = LocalBottomBarInset.current),
        contentAlignment = Alignment.Center,
    ) { LoadingPulse(label) }
}

@Composable
fun LoadingScreen(label: String, onBack: (() -> Unit)? = null) {
    androidx.activity.compose.BackHandler(enabled = onBack != null) { onBack?.invoke() }
    Column(Modifier.fillMaxSize()) {
        if (onBack != null) Row(Modifier.padding(horizontal = K.gap4, vertical = K.gap3)) { BackButton(onBack) }
        LoadingBlock(label)
    }
}

// How a map takes the place of what showed while it loaded, the same on every map (TileMap, Home's map, Settings › Map's
// preview): one progress, from the loading alone to the map alone, that both follow. The loading goes in its first part
// while the map comes in from the box's own ground over all of it, evenly, so the one turns into the other without
// either standing whole over the other. A map drawn before any loading showed comes as it always did. With animations
// off it's a cut.
internal object MapReveal {
    private const val MS = 400f
    // The share of the progress the loading takes to go.
    private const val LOADING_PART = .6f
    private val even = CubicBezierEasing(.4f, 0f, .6f, 1f)

    // A picture of the map giving way to the next (the preview), timed as the progress is.
    val mapIn = tween<Float>(MS.toInt(), easing = even)

    fun map(progress: Float) = even.transform(progress)
    fun loading(progress: Float) = 1f - even.transform((progress / LOADING_PART).coerceAtMost(1f))

    // Frame by frame from a frame of its own, each adding at most two frames' time: a map arrives in long frames, and
    // timed by the clock alone the crossing was over before it was seen (a cut on the phone); this way a long frame
    // holds it back instead.
    suspend fun reveal(step: (Float) -> Unit) {
        val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        if (scale <= 0f) { step(1f); return }
        var progress = 0f
        var last = withFrameNanos { it }
        while (progress < 1f) {
            val now = withFrameNanos { it }
            progress = (progress + minOf((now - last) / 1_000_000f, 33f) / (MS * scale)).coerceAtMost(1f)
            last = now
            step(progress)
        }
    }
}

// What shows in a map's place while it loads: Kav's loading (its pulse with words when label is given, else the track
// alone), or once a try has failed, that it didn't load. It fades in, and goes as the map comes in its place (revealed:
// how far MapReveal has got).
@Composable
internal fun MapLoading(visible: Boolean, failing: Boolean, modifier: Modifier = Modifier, label: String? = null,
    revealed: () -> Float = { 0f }) {
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(200)), exit = ExitTransition.None) {
        Crossfade(failing, Modifier.fillMaxSize().graphicsLayer { alpha = MapReveal.loading(revealed()) }, animationSpec = tween(200), label = "mapFailing") {
            // Each in the middle by itself, so the track stays where it was while the wider card comes in.
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (label == null) { if (it) MapNotLoading() else LoadingTrack() }
                // Home's round buttons reach into this room, so there it's the words alone, as its pulse is.
                else if (it) Column(Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) { MapNotLoadingWords() }
                else LoadingPulse(label)
            }
        }
    }
}

// In a map's place once a try to load it has failed: that it didn't load and comes by itself, in the timetable's waiting
// card's look and words, with no button: Kav loads it again by itself (TileMap's tries, MapPreview). Read as one.
@Composable
fun MapNotLoading(modifier: Modifier = Modifier) {
    KavCard(modifier.padding(horizontal = K.gap4).widthIn(max = 420.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
            Icon(Icons.Rounded.Map, null, tint = K.dim, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f)) { MapNotLoadingWords() }
        }
    }
}

@Composable
private fun MapNotLoadingWords() {
    Text(T("Couldn't load the map", "המפה לא נטענה"), style = K.type.headline)
    Text(T("Kav tries again by itself.", "Kav תנסה שוב בעצמה."), style = K.type.subhead, color = K.textSecondary)
}
