package uk.noammm.kav.ext

import org.json.JSONObject

// The results' round button, under the button that swaps the start and the destination (Kav.resultsButton, a
// contribution with capability "results.button"; ui/Results.kt draws it). One spot, so of the extensions that set a
// button, the one switched on last has it, as the last switched on goes first on an action. Kav asks it how the button
// looks for the search on screen, and tells it a tap.
object ResultsButtons {
    const val CAPABILITY = "results.button"

    // How the button looks: one of Kav's icon names, its words for screen readers, and whether it's filled in the accent.
    class Look(val identity: String, val icon: String, val label: String, val on: Boolean)

    // An extension calling Kav.resultsButton again (its look changed): the button is asked again. Read by DirectionsOnline.
    private val sets = androidx.compose.runtime.mutableIntStateOf(0)
    val set get() = sets.intValue
    fun changed() { sets.intValue++ }

    // The button for this search, or null: no extension has one, or the one that does shows none on it. On the main thread.
    fun look(search: JSONObject): Look? {
        val (identity, button) = Native.resultsButton() ?: return null
        val text = NativeGuard.call(identity, "results button") { button.look(search.toString()) } ?: return null
        return parse(identity, text)
    }

    // A look Kav can't read shows no button: a label is needed, for screen readers, and the icon has to be one Kav has.
    internal fun parse(identity: String, text: String): Look? = runCatching {
        if (text == "null") return null
        val o = JSONObject(text)
        val icon = o.optString("icon").takeIf { uk.noammm.kav.ui.iconOf(it) != null } ?: return null
        val label = o.optString("label").trim().takeIf { it.isNotEmpty() } ?: return null
        Look(identity, icon, label.take(60), o.optBoolean("on"))
    }.getOrNull()

    // A tap, told to the extension whose button it is, if it still has it.
    fun tap(ctx: android.content.Context, identity: String, search: JSONObject) {
        val (holder, button) = Native.resultsButton() ?: return
        if (holder != identity) return
        NativeGuard.call(identity, "results button tap") { button.tapped(ctx, search.toString()) }
    }
}
