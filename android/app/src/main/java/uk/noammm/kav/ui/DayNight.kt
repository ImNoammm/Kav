package uk.noammm.kav.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import uk.noammm.kav.Prefs

// Settings' looks: System, the default, which goes with the phone's dark theme (Prefs.lookOf), or OLED, Light or Dark.
@Composable
internal fun LookRow(inset: Dp) {
    val ctx = LocalContext.current
    // Where the row is, and where on it the finger went down: the new look spreads from there. Picked with no finger, as
    // with TalkBack, it fades.
    val row = remember { arrayOf(Offset.Zero) }
    val tap = remember { arrayOfNulls<Offset>(1) }
    val looks = listOf(null, Look.OLED, Look.LIGHT, Look.DARK)
    KavSegmented(
        listOf(T("System", "מערכת"), "OLED", T("Light", "בהיר"), T("Dark", "כהה")),
        if (K.followsSystem) 0 else looks.indexOf(K.look).coerceAtLeast(1),
        { i ->
            Prefs.setLook(ctx, looks[i]); K.followsSystem = looks[i] == null
            val look = Prefs.look(ctx)
            K.restyle(tap[0]?.plus(row[0])) { K.applyTheme(look) }
            tap[0] = null
        },
        Modifier.padding(horizontal = inset).onGloballyPositioned { row[0] = it.positionInRoot() }
            .pointerInput(Unit) { awaitEachGesture { tap[0] = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position } },
    )
}
