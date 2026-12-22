package uk.noammm.kav.ext

import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.KavPlan
import java.util.Locale

// Drive times for an extension (Kav.drives), from the server that plans Kav's trips: its planner's roads, as for a
// taxi's, with no traffic. Asked as the server's /live/v1/drive (server/API.md), at most MOST drives a request, MOST_KM
// long in all, as the server takes no more.
//   query:  {"drives": [{"from": [lat, lon], "to": [lat, lon]}, ...], "road": true}
//   answer: {"drives": [{"seconds", "metres", "road"}, null, ...]}: one for each drive asked, in order; null for one the
//           planner found no way for; road (with "road": true) its road as an encoded polyline, five decimals
// The whole answer is null when the server can't be reached, has no planner, or is from before drives.
object KavDrives {
    const val MOST = 50
    const val MOST_KM = 1_000

    internal fun path(o: JSONObject): String {
        val a = o.optJSONArray("drives") ?: throw IllegalArgumentException("drives is a list")
        require(a.length() in 1..MOST) { "drives has 1 to $MOST" }
        var metres = 0.0
        val pairs = (0 until a.length()).joinToString(";") { i ->
            val d = a.optJSONObject(i) ?: throw IllegalArgumentException("each drive is {\"from\": [lat, lon], \"to\": [lat, lon]}")
            fun place(name: String): Pair<Double, Double> {
                val p = d.optJSONArray(name)?.let { it.optDouble(0) to it.optDouble(1) }
                require(p != null && p.first in -90.0..90.0 && p.second in -180.0..180.0) { "a drive's $name is [lat, lon]" }
                return p
            }
            val (f, t) = place("from") to place("to")
            metres += uk.noammm.kav.ui.metres(f.first, f.second, t.first, t.second)
            String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", f.first, f.second, t.first, t.second)
        }
        require(metres <= MOST_KM * 1000) { "drives are at most $MOST_KM km in all, in straight lines" }
        return "drive/$pairs" + if (o.optBoolean("road")) "/road" else ""
    }

    // From any thread but the main one: it asks the network. A query that isn't right throws.
    fun drives(query: JSONObject): JSONObject? {
        val path = path(query)
        val at = KavPlan.plannerOf(KavPlan.source) ?: return null
        val body = try { KavPlan.asked(path, at) } catch (e: java.io.IOException) { return null }
        return runCatching { read(body, query.getJSONArray("drives").length()) }.getOrNull()
    }

    // The server's answer, checked: one for each drive asked, each a drive or null.
    internal fun read(body: String, asked: Int): JSONObject {
        val a = JSONObject(body).getJSONArray("drives")
        require(a.length() == asked)
        return JSONObject().put("drives", JSONArray((0 until a.length()).map { i ->
            if (a.isNull(i)) JSONObject.NULL else a.getJSONObject(i).let { d ->
                JSONObject().put("seconds", d.getLong("seconds")).put("metres", d.getLong("metres"))
                    .apply { if (d.has("road")) put("road", d.getString("road")) }
            }
        }))
    }
}
