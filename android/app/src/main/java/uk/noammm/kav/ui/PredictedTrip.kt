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

// Where the rider is likely going now, from their past searches (RoutePredictor), planned from where they are with a
// tap. Nothing at all until the searches say something, nor until Kav knows where the rider is: without that it would
// suggest the place they are at.
@Composable
internal fun PredictedTrip(model: KavModel, onTrip: (RecentTrip) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val log by produceState(SearchLog.read) {
        value = withContext(Dispatchers.IO) { runCatching { SearchLog.load(ctx) }.getOrNull() }
    }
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
    // The last one shown stays through its fade out.
    val shown = remember { mutableStateOf<RoutePredictor.Prediction?>(null) }
    prediction?.let { shown.value = it }
    AnimatedVisibility(prediction != null, enter = fadeIn(tween(220)), exit = fadeOut(tween(150))) {
        val p = shown.value ?: return@AnimatedVisibility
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
