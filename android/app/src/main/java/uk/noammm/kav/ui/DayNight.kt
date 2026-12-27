package uk.noammm.kav.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import uk.noammm.kav.Prefs

// Settings' looks: System, the default, which goes with the phone's dark theme (Prefs.lookOf), or OLED, Light or Dark.
@Composable
internal fun LookRow(inset: Dp) {
    val ctx = LocalContext.current
    val looks = listOf(null, Look.OLED, Look.LIGHT, Look.DARK)
    KavSegmented(
        listOf(T("System", "מערכת"), "OLED", T("Light", "בהיר"), T("Dark", "כהה")),
        if (K.followsSystem) 0 else looks.indexOf(K.look).coerceAtLeast(1),
        { i ->
            Prefs.setLook(ctx, looks[i]); K.followsSystem = looks[i] == null
            val look = Prefs.look(ctx)
            K.restyle { K.applyTheme(look) }
        },
        Modifier.padding(horizontal = inset),
    )
}

// Kav's own type (Settings › Look › Font): Open Sans, as it has always been, or the phone's system font. A theme's or a
// font pack's font still wins while one sets it, as it does over Open Sans.
@Composable
internal fun FontChoice(inset: Dp = 0.dp) {
    val ctx = LocalContext.current
    var system by remember { mutableStateOf(Prefs.systemFont(ctx)) }
    KavSegmented(
        listOf("Open Sans", T("System", "מערכת")),
        if (system) 1 else 0,
        { i -> system = i == 1; Prefs.setSystemFont(ctx, i == 1); K.restyle { K.setOwnFont(i == 1) } },
        Modifier.padding(horizontal = inset),
    )
}
