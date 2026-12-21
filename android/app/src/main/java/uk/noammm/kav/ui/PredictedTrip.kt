package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.noammm.kav.KavModel
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.data.RoutePredictor
import uk.noammm.kav.data.SearchLog
import uk.noammm.kav.data.Transit

// The names a favourite for work goes by, when it isn't marked with the work icon.
private val WORK_NAMES = setOf("work", "office", "עבודה", "העבודה", "משרד", "המשרד")

// Saved Home and Work, under the names they were saved with: Work is the favourite with the work icon, else one named so.
internal fun List<Favourite>.homePlace(): Transit.Place? =
    firstOrNull { it.id == Favourite.HOME }?.let { f -> f.place?.let { f.named(it) } }

internal fun List<Favourite>.workPlace(): Transit.Place? =
    (firstOrNull { it.place != null && it.id != Favourite.HOME && it.icon == "work" }
        ?: firstOrNull { it.place != null && it.id != Favourite.HOME && it.name.trim().lowercase() in WORK_NAMES })
        ?.let { f -> f.named(f.place!!) }

// Long enough for a first fix of where the rider is.
private const val OPENING_MS = 3_000L

// Where the rider is likely going now, from their past searches (RoutePredictor), planned from where they are with a
// tap. Nothing at all until the searches say something, nor until Kav knows where the rider is: without that it would
// suggest the place they are at.
@Composable
internal fun PredictedTrip(model: KavModel, onTrip: (RecentTrip) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val log = SearchLog.read
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { SearchLog.load(ctx) } } }
    // Looked at again every few minutes, as the hour moves on, and as the rider moves some 100 m.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    val favourites = model.favourites
    val here = model.here?.let { Math.round(it.first * 1000) / 1000.0 to Math.round(it.second * 1000) / 1000.0 }
    val prediction by produceState<RoutePredictor.Prediction?>(null, log, now / 300_000, here, favourites) {
        val searched = log
        value = if (searched == null || here == null) null else withContext(Dispatchers.Default) {
            RoutePredictor.predict(searched, now, here, favourites.homePlace(), favourites.workPlace())
        }
    }
    // It comes or changes only as Home comes up, never later under a finger on its way to a card below; one whose searches
    // were deleted goes at once. The last one shown stays through its fade out.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var opening by remember { mutableStateOf(true) }
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { opening = true; delay(OPENING_MS); opening = false } }
    var held by remember { mutableStateOf<RoutePredictor.Prediction?>(null) }
    var shown by remember { mutableStateOf<RoutePredictor.Prediction?>(null) }
    LaunchedEffect(prediction, opening, log) {
        if (opening || log.isNullOrEmpty()) held = prediction
        held?.let { shown = it }
    }
    AnimatedVisibility(held != null, enter = fadeIn(tween(220)), exit = fadeOut(tween(150))) {
        val p = shown ?: return@AnimatedVisibility
        Column(modifier.fillMaxWidth().panel(K.rCard)) {
            Caption(T("Suggested for now", "מוצע לעכשיו"))
            SuggestionRow(
                p.to.name, T("Plan the trip", "תכנון הנסיעה"), { onTrip(RecentTrip(null, p.to, System.currentTimeMillis())) },
                // A saved place by its icon; no photo of another, which would ask Google about a place nobody searched now.
                leading = {
                    val saved = favourites.firstOrNull { f -> f.place?.let { RoutePredictor.samePlace(it, p.to) } == true }
                    if (saved != null) FavouriteTile(saved.icon)
                    else Box(Modifier.size(40.dp).clip(RoundedCornerShape(K.rTile)).background(K.fill), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Place, contentDescription = null, tint = K.textSecondary, modifier = Modifier.size(20.dp))
                    }
                },
            ) {
                Text(when (p.why) {
                    RoutePredictor.Why.HABIT -> T("Often around this time", "לרוב בשעה הזו")
                    RoutePredictor.Why.WORK -> T("On workday mornings", "בבקרים של ימי עבודה")
                    RoutePredictor.Why.HOME -> T("In the evening", "בערב")
                }, style = K.type.subhead, color = K.textSecondary)
            }
        }
    }
}
