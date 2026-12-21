package uk.noammm.kav.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// The switch for asking "End the trip?" before the End trip button ends it: a row in Settings > Trips > During a trip.
@Composable
internal fun ConfirmEndRow(on: Boolean, onChange: (Boolean) -> Unit) {
    ToggleRow(
        T("Confirm before ending a trip", "אישור לפני סיום נסיעה"), on,
        { Icon(Icons.Rounded.Close, contentDescription = null, tint = toggleInk(on), modifier = Modifier.size(18.dp)) },
        info = T(
            "Asks before End trip ends the trip, so a stray touch does not lose the route.",
            "שואלת לפני שסיום נסיעה מסיים את הנסיעה, כדי שנגיעה בטעות לא תמחק את המסלול.",
        ), onChange = onChange)
}
