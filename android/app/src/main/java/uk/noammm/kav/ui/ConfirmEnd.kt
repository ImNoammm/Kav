package uk.noammm.kav.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import uk.noammm.kav.KavModel
import uk.noammm.kav.Prefs
import uk.noammm.kav.data.Transit

// The switch for asking "End the trip?" before the End trip button, or another trip started, ends it: a row in Settings > Trips > During a trip.
@Composable
internal fun ConfirmEndRow() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var on by remember { mutableStateOf(Prefs.confirmEndTrip(ctx)) }
    ToggleRow(
        T("Confirm before ending a trip", "אישור לפני סיום נסיעה"), on,
        { Icon(Icons.Rounded.Close, contentDescription = null, tint = toggleInk(on), modifier = Modifier.size(18.dp)) },
        info = T(
            "Asks before End trip, or starting another trip, ends the trip you're on, so a stray touch does not lose the route.",
            "שואלת לפני שסיום נסיעה, או התחלה של נסיעה אחרת, מסיימים את הנסיעה הנוכחית, כדי שנגיעה בטעות לא תמחק את המסלול.",
        ),
    ) { value -> on = value; Prefs.setConfirmEndTrip(ctx, value) }
}

// Whether starting trip (null for one not built on a page yet) ends another that is still under way: not the same trip,
// planned again or not, and not one that has arrived, which is about to end by itself.
internal fun startEndsAnother(model: KavModel, trip: Transit.Itinerary?, now: Long): Boolean {
    val on = model.activeJourney ?: return false
    if (trip != null && (on.trip === trip || on.before.any { it === trip })) return false
    return !arrivedAtEnd(on.steps(), model.journeyStep, on.resolved, on.chosen, now, model.stepFix, on.cutTrip().arr)
}

// Starts a trip, once the rider says so when that ends the one they're on and they want to be asked (ConfirmEndRow).
@Composable
internal fun askBeforeStart(model: KavModel): (trip: Transit.Itinerary?, start: () -> Unit) -> Unit {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var asked by remember { mutableStateOf<(() -> Unit)?>(null) }
    asked?.let { start ->
        StartDialog(onDismissRequest = { asked = null }) {
            Column(Modifier.fillMaxWidth().panel(K.rCard, solid = true).padding(K.gap5), verticalArrangement = Arrangement.spacedBy(K.gap4)) {
                Text(T("Start a new trip?", "להתחיל נסיעה חדשה?"), style = K.type.title)
                Text(T("The trip you're on will end, and its route won't be kept.", "הנסיעה הנוכחית תסתיים, והמסלול שלה לא יישמר."), style = K.type.subhead)
                // One above the other: side by side their words don't fit a phone's width.
                Column(verticalArrangement = Arrangement.spacedBy(K.gap2)) {
                    KavButton(T("Start new trip", "להתחיל חדשה"), { asked = null; start() }, wide = true)
                    KavButton(T("Keep current trip", "להמשיך בנוכחית"), { asked = null }, style = ButtonStyle.Secondary, wide = true)
                }
            }
        }
    }
    return { trip, start ->
        if (Prefs.confirmEndTrip(ctx) && startEndsAnother(model, trip, System.currentTimeMillis() / 1000)) asked = start else start()
    }
}
