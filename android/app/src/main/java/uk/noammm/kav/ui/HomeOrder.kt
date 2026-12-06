package uk.noammm.kav.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import uk.noammm.kav.ext.ExtApp

// The order of Home's cards, kept on the phone (ImNoammm/Kav issue #190, fork only): Kav's own sections plus one row
// per extension home card, moved with arrows in Settings > Look > Home. The map stays on top and isn't a row, and the
// old look keeps its fixed order (Home.kt).
internal object HomeOrder {
    const val FAVOURITES = "favourites"
    const val TRIP = "trip" // the active-trip card, or the suggestions card when there is none: they never coexist
    const val ON_BUS = "on-bus"
    const val PAYMENTS = "payments"
    const val RECENT = "recent"
    fun ext(identity: String) = "ext:$identity"

    // null until a change is saved: the default order.
    var saved by mutableStateOf<List<String>?>(null)
        private set
    private var read = false

    private fun store(ctx: Context) = ctx.applicationContext.getSharedPreferences("home-order", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (read) return
        read = true
        saved = store(ctx).getString("order", null)?.split('|')?.filter { it.isNotEmpty() }
    }

    fun set(ctx: Context, order: List<String>) {
        saved = order
        store(ctx).edit().putString("order", order.joinToString("|")).apply()
    }

    // The default: Kav's own, with the extensions' home cards between the on-bus card and paying, in switch-on order.
    fun defaults(homeExt: List<String>): List<String> =
        listOf(FAVOURITES, TRIP, ON_BUS) + homeExt.map { ext(it) } + listOf(PAYMENTS, RECENT)

    // The saved order, cards gone since dropped, anything new where the default puts it among the rest.
    fun effective(homeExt: List<String>): List<String> {
        val defs = defaults(homeExt)
        val cur = saved?.filter { it in defs }?.toMutableList() ?: return defs
        for (id in defs) {
            if (id in cur) continue
            val at = defs.indexOf(id)
            val next = defs.subList(at + 1, defs.size).firstOrNull { it in cur }
            if (next != null) cur.add(cur.indexOf(next), id)
            else {
                val prev = defs.subList(0, at).lastOrNull { it in cur }
                if (prev != null) cur.add(cur.indexOf(prev) + 1, id) else cur.add(id)
            }
        }
        return cur
    }

    // id one place up (by -1) or down (by +1); the whole shown order becomes the saved one.
    fun move(ctx: Context, homeExt: List<String>, id: String, by: Int) {
        val cur = effective(homeExt).toMutableList()
        val i = cur.indexOf(id)
        val j = i + by
        if (i < 0 || j !in cur.indices) return
        cur.add(j, cur.removeAt(i))
        set(ctx, cur)
    }

    // A row's name: Kav's own words, or the extension's display name.
    @Composable
    fun name(id: String): String = when (id) {
        FAVOURITES -> T("Favourites", "מועדפים")
        TRIP -> T("Active trip and suggestions", "נסיעה פעילה והצעות")
        ON_BUS -> T("The bus you're on", "האוטובוס שאתם עליו")
        PAYMENTS -> T("Paying", "תשלומים")
        RECENT -> T("Recent trips", "נסיעות אחרונות")
        else -> {
            val ctx = LocalContext.current
            val identity = id.removePrefix("ext:")
            runCatching { ExtApp.hub(ctx).registry.installed.firstOrNull { it.namespace.key == identity }?.displayName }
                .getOrNull() ?: identity
        }
    }
}

// The reorder sheet, from Settings > Look > Home: a row per card, moved with the arrows; every move is saved at once.
@Composable
internal fun HomeOrderSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    HomeOrder.load(ctx)
    val homeExt = homeSlotIds()
    BottomSheet(onDismiss, scrolls = true) { close ->
        SheetHeader(
            T("Arrange home cards", "סידור כרטיסי הבית"), { close(onDismiss) },
            subtitle = T("The arrows move a card up or down", "החצים מזיזים כרטיס למעלה או למטה"),
        )
        val order = HomeOrder.effective(homeExt)
        ListGroup(Modifier.padding(top = K.gap3)) {
            order.forEachIndexed { i, id ->
                row {
                    ListRow(
                        HomeOrder.name(id),
                        subtitle = if (id.startsWith("ext:")) T("Extension", "תוסף") else null,
                        chevron = false,
                        trailing = {
                            Row(horizontalArrangement = Arrangement.spacedBy(K.gap1)) {
                                KavIconButton(Icons.Rounded.KeyboardArrowUp, T("Up", "למעלה"),
                                    { HomeOrder.move(ctx, homeExt, id, -1) },
                                    size = 40.dp, tint = if (i > 0) K.textSecondary else K.border)
                                KavIconButton(Icons.Rounded.KeyboardArrowDown, T("Down", "למטה"),
                                    { HomeOrder.move(ctx, homeExt, id, +1) },
                                    size = 40.dp, tint = if (i < order.lastIndex) K.textSecondary else K.border)
                            }
                        },
                    )
                }
            }
        }
        Text(
            T("The map always stays on top.", "המפה נשארת תמיד למעלה."),
            style = K.type.subhead, color = K.textSecondary, modifier = Modifier.padding(K.gap4),
        )
    }
}
