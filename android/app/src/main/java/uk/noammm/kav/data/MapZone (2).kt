package uk.noammm.kav.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

// The map's place names, only inside the area the map covers: a settlement's name shows when the place is inside the
// outline in israel-zone.json, and not when it is outside, so Rafah, Gaza and Khan Yunis, Sinai, Jordan and Lebanon keep
// their ground and lose their names, while a place in Israel, the Golan or Judea and Samaria keeps its name. Country and
// region names are other layers and stay. The filter is MapLibre's own 'within' expression, so the rule lives in the
// engine Kav already draws its map with rather than in a second copy of the map's labels.
object MapZone {
    // The basemap's own names for a town, a village, a neighbourhood: what a rider reads to find their way. The names of
    // countries, regions and states are other layers, and keep showing.
    private val SETTLEMENTS = mapOf(
        MapLabels.Schema.PROTOMAPS to setOf("places_locality", "places_subplace"),
        MapLabels.Schema.OPENMAPTILES to setOf(
            "label_city", "label_city_capital", "label_town", "label_village", "label_other",
            "place_city", "place_city_large", "place_town", "place_village", "place_suburb", "place_other",
        ),
    )

    // Read once: every map of a run draws the same outline.
    private var zone: JSONObject? = null

    // The style for MapLibre, with the place names it draws kept to the outline. Every other layer is left as it is, and
    // with the names outside the area asked for (Settings, Map), the whole style is left as it came.
    fun limit(style: JSONObject, schema: MapLabels.Schema, ctx: Context): JSONObject {
        if (MapFile.namesOutside) return style
        val ids = SETTLEMENTS[schema] ?: return style
        val within = JSONArray().put("within").put(outline(ctx))
        val layers = style.getJSONArray("layers")
        for (i in 0 until layers.length()) {
            val layer = layers.getJSONObject(i)
            if (layer.optString("id") !in ids) continue
            layer.put("filter", JSONArray().put("all").put(expression(layer.opt("filter"))).put(within))
        }
        return style
    }

    private fun outline(ctx: Context): JSONObject = zone ?: JSONObject(
        ctx.assets.open("map/israel-zone.json").reader().use { it.readText() },
    ).also { zone = it }

    // The style files keep some filters in the older form the engine still reads (a property named by a bare string) and
    // some as expressions, and one filter cannot mix the two: the older form is written as an expression here, so the
    // outline can join it.
    private fun expression(f: Any?): Any {
        if (f !is JSONArray || f.length() == 0) return f ?: true
        val op = f.optString(0)
        val legacy = when (op) {
            "==", "!=", ">", ">=", "<", "<=" -> f.length() == 3 && f.opt(1) !is JSONArray && f.opt(2) !is JSONArray
            "in", "!in" -> f.length() >= 3 && f.opt(1) !is JSONArray && f.opt(2) !is JSONArray
            else -> false
        }
        return when {
            legacy && (op == "in" || op == "!in") -> JSONArray().put(op)
                .put(JSONArray().put("get").put(f.get(1)))
                .put(JSONArray().put("literal").apply { for (i in 2 until f.length()) put(f.get(i)) })
            legacy -> JSONArray().put(op).put(JSONArray().put("get").put(f.get(1))).put(f.get(2))
            op == "all" || op == "any" || op == "none" -> JSONArray().put(op).apply {
                for (i in 1 until f.length()) put(expression(f.opt(i)))
            }
            else -> f
        }
    }
}
