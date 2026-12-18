package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.noammm.kav.KavModel
import uk.noammm.kav.Prefs
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.data.RoutePredictor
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
// tap. Nothing at all until the searches say something.
@Composable
internal fun PredictedTrip(model: KavModel, onTrip: (RecentTrip) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val log by produceState<List<RoutePredictor.Searched>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { Prefs.searchLog(ctx) }.getOrNull() }
    }
    // Looked at again every few minutes, as the hour moves on.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    val favourites = model.favourites
    val here = model.here
    val prediction by produceState<RoutePredictor.Prediction?>(null, log, now / 300_000, here, favourites) {
        val searched = log ?: return@produceState
        value = withContext(Dispatchers.Default) {
            RoutePredictor.predict(searched, now, here, favourites.homePlace(), favourites.workPlace())
        }
    }
    // The last one shown stays through its fade out.
    val shown = remember { mutableStateOf<RoutePredictor.Prediction?>(null) }
    prediction?.let { shown.value = it }
    AnimatedVisibility(prediction != null, enter = fadeIn(tween(220)), exit = fadeOut(tween(150))) {
        val p = shown.value ?: return@AnimatedVisibility
        Column(modifier.fillMaxWidth().panel(K.rCard)) {
            Text(T("Suggested for now", "מוצע לעכשיו"), style = K.type.caption, color = K.textSecondary,
                modifier = Modifier.padding(start = K.gap4, end = K.gap4, top = K.gap4, bottom = K.gap1))
            ListRow(
                p.to.name,
                subtitle = when (p.why) {
                    RoutePredictor.Why.HABIT -> T("You often go here around this time", "לרוב אתם נוסעים לכאן בשעה כזו")
                    RoutePredictor.Why.WORK -> T("Heading to work?", "בדרך לעבודה?")
                    RoutePredictor.Why.HOME -> T("Heading home?", "בדרך הביתה?")
                },
                leading = {
                    Icon(
                        when (p.why) {
                            RoutePredictor.Why.HABIT -> Icons.Rounded.AutoAwesome
                            RoutePredictor.Why.WORK -> favouriteIcon("work")
                            RoutePredictor.Why.HOME -> favouriteIcon("home")
                        },
                        contentDescription = null, tint = K.accentInk, modifier = Modifier.size(24.dp),
                    )
                },
                onClick = { onTrip(RecentTrip(null, p.to, System.currentTimeMillis())) },
            )
        }
    }
}
