package uk.noammm.kav.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import uk.noammm.kav.ActiveJourney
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
            "Asks before End trip or a new trip ends the one you're on, so a stray touch does not lose the route.",
            "שואלת לפני שסיום נסיעה או התחלת נסיעה אחרת מסיימים את הנסיעה הנוכחית, כדי שנגיעה בטעות לא תמחק את המסלול.",
        ),
    ) { value -> on = value; Prefs.setConfirmEndTrip(ctx, value) }
}

// Whether starting trip (null for one not built on a page yet) ends another that is still under way: not the same trip,
// planned again or not, and not one at its last step (atLastStep).
internal fun startEndsAnother(on: ActiveJourney?, step: Int, trip: Transit.Itinerary?): Boolean = on != null &&
    (trip == null || on.trip !== trip && on.before.none { it === trip }) && !atLastStep(on, step)

// The trip has only its arrival left: nothing of its route is lost by ending it, so nothing asks first.
internal fun atLastStep(on: ActiveJourney, step: Int): Boolean = step >= on.steps().lastIndex

// Starts a trip, once the rider says so when that ends the one they're on and they want to be asked (ConfirmEndRow).
@Composable
internal fun askBeforeStart(model: KavModel): (trip: Transit.Itinerary?, start: () -> Unit) -> Unit {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var asked by remember { mutableStateOf<(() -> Unit)?>(null) }
    asked?.let { start ->
        // One above the other: side by side their words don't fit a phone's width.
        Popup({ asked = null }, {
            Column(verticalArrangement = Arrangement.spacedBy(K.gap2)) {
                KavButton(T("Start new trip", "התחלת נסיעה חדשה"), { asked = null; start() }, wide = true)
                KavButton(T("Keep current trip", "להמשיך בנסיעה הנוכחית"), { asked = null }, style = ButtonStyle.Secondary, wide = true)
            }
        }) {
            Text(T("Start a new trip?", "להתחיל נסיעה חדשה?"), style = K.type.title)
            Text(T("The trip you're on will end, and its route won't be kept.", "הנסיעה הנוכחית תסתיים, והמסלול שלה לא יישמר."), style = K.type.subhead)
        }
    }
    return { trip, start ->
        if (Prefs.confirmEndTrip(ctx) && startEndsAnother(model.activeJourney, model.journeyStep, trip)) asked = start else start()
    }
}
