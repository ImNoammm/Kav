package uk.noammm.kav.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import uk.noammm.kav.ui.T
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale
import kotlin.math.cos

// The roads a tremp's driver can take and how long each takes with the traffic now, from Google Maps, asked from the
// phone as Vela Maps asks it (github.com/PimpinPumpkin/Vela): only for a tremp, and only once the rider turned it on
// (Settings, Privacy). Google receives where the drive starts and ends, where the rider is every few minutes on the way,
// and the phone's address. It says nothing of a time to come, so a later drive is timed by the slow end of its usual range.
object GoogleRoads {
    var enabled by mutableStateOf(false)

    // seconds: with the traffic now; slow: at the slow end of what it usually takes.
    class Road(val name: String, val seconds: Int, val slow: Int, val metres: Int, val points: List<Pair<Double, Double>>) {
        // The road as Kav's server is sent it, in the request's address: drawn as coarsely as it takes to fit.
        fun encoded(): String {
            var off = 8.0
            while (true) {
                val line = KavLive.encodePolyline(simplified(points, off))
                if (line.length <= MOST || off > 500) return Base64.getUrlEncoder().withoutPadding().encodeToString(line.toByteArray())
                off *= 1.6
            }
        }
    }

    private const val MOST = 4500
    private const val FRESH_MS = 3 * 60_000L

    private class Asked(val from: Pair<Double, Double>, val to: Pair<Double, Double>, val roads: List<Road>, val at: Long)
    @Volatile private var last: Asked? = null

    // Up to three roads, the fastest first; empty when Google gives none. An answer is kept for FRESH_MS for the same two
    // places. Throws when Google doesn't answer as it should, and while it rests (GoogleSession).
    suspend fun of(from: Pair<Double, Double>, to: Pair<Double, Double>): List<Road> {
        val now = System.currentTimeMillis()
        last?.takeIf { it.from == from && it.to == to && now - it.at < FRESH_MS }?.let { return it.roads }
        val roads = GoogleSession.spaced {
            val body = GoogleSession.get(url(from, to)) ?: throw java.io.IOException("Google refused the request")
            if (!body.startsWith(")]}'")) throw java.io.IOException("Google gave a limited view")
            parse(body)
        }
        last = Asked(from, to, roads, now)
        return roads
    }

    private fun url(from: Pair<Double, Double>, to: Pair<Double, Double>): String {
        fun end(p: Pair<Double, Double>) = String.format(Locale.US, "!1m4!3m2!3d%.6f!4d%.6f!6e2", p.first, p.second)
        return "https://www.google.com/maps/preview/directions?authuser=0&hl=${if (T.rtl) "iw" else "en"}&gl=il&pb=" +
            URLEncoder.encode(end(from) + end(to) + PB, "UTF-8")
    }

    // root[0][1]: the roads, and root[0][7] each one's line: [0] the steps between its latitudes and [1] its longitudes, in
    // ten-millionths of a degree. A road's summary, its [0]: [1] its name, [2][0] metres, [3][0] seconds as usual,
    // [10][0][0] with the traffic now, [10][4] its usual range.
    internal fun parse(body: String): List<Road> {
        val top = JSONArray(body.substringAfter('\n')).optJSONArray(0) ?: return emptyList()
        val found = top.optJSONArray(1) ?: return emptyList()
        val lines = top.optJSONArray(7)
        return (0 until found.length()).mapNotNull { i ->
            val s = found.optJSONArray(i)?.optJSONArray(0) ?: return@mapNotNull null
            val usual = s.optJSONArray(3)?.optInt(0) ?: 0
            val traffic = s.optJSONArray(10)
            val now = traffic?.optJSONArray(0)?.optInt(0)?.takeIf { it > 0 } ?: usual
            val slow = traffic?.optJSONArray(4)?.optInt(1) ?: 0
            val points = line(lines?.optJSONArray(i))
            if (now <= 0 || points.size < 2) return@mapNotNull null
            Road(s.optString(1), now, maxOf(slow, usual), s.optJSONArray(2)?.optInt(0) ?: 0, points)
        }.sortedBy { it.seconds }.take(3)
    }

    private fun line(a: JSONArray?): List<Pair<Double, Double>> {
        val lats = a?.optJSONArray(0) ?: return emptyList()
        val lons = a.optJSONArray(1) ?: return emptyList()
        var lat = 0L; var lon = 0L
        return (0 until minOf(lats.length(), lons.length())).map { i ->
            lat += lats.optLong(i); lon += lons.optLong(i)
            lat / 1e7 to lon / 1e7
        }
    }

    // A line with the points left out that are within off metres of the line without them.
    internal fun simplified(p: List<Pair<Double, Double>>, off: Double): List<Pair<Double, Double>> {
        if (p.size < 3) return p
        val k = cos(Math.toRadians(p[0].first))
        val keep = BooleanArray(p.size).also { it[0] = true; it[p.lastIndex] = true }
        val spans = ArrayDeque(listOf(0 to p.lastIndex))
        while (spans.isNotEmpty()) {
            val (a, b) = spans.removeLast()
            val dx = (p[b].second - p[a].second) * k; val dy = p[b].first - p[a].first
            val long = dx * dx + dy * dy
            var furthest = off / 111_320; var at = -1
            for (i in a + 1 until b) {
                val x = (p[i].second - p[a].second) * k; val y = p[i].first - p[a].first
                val t = if (long == 0.0) 0.0 else ((x * dx + y * dy) / long).coerceIn(0.0, 1.0)
                val d = Math.hypot(x - t * dx, y - t * dy)
                if (d > furthest) { furthest = d; at = i }
            }
            if (at > 0) { keep[at] = true; spans += a to at; spans += at to b }
        }
        return p.filterIndexed { i, _ -> keep[i] }
    }

    // A drive, with each road's line and traffic: Vela's own request.
    private const val PB = "!3m12!1m3!1d24960.741896132306!2d34.8!3d32.08!2m3!1f0.0!2f0.0!3f0.0!3m2!1i1024!2i768!4f13.1!6m56!1m5!18b1" +
        "!30b1!31m1!1b1!34e1!2m4!5m1!6e2!20e3!39b1!6m27!32i1!49b1!63m0!66b1!85b1!114b1!149b1!206b1!209b1!212b1!216b1!222b1!223b1" +
        "!232b1!234b1!235b1!244b1!246b1!250b1!253b1!260b1!266b1!270b1!273b1!279b1!281b1!291m0!10b1!12b1!13b1!14b1!16b1!17m1!3e1" +
        "!20m5!1e0!2e3!5e2!6b1!14b1!46m1!1b0!96b1!99b1!15i10142!20m28!1m6!1m2!1i0!2i0!2m2!1i530!2i768!1m6!1m2!1i974!2i0!2m2!1i1024" +
        "!2i768!1m6!1m2!1i0!2i0!2m2!1i1024!2i20!1m6!1m2!1i0!2i748!2m2!1i1024!2i768!27b1!40i783!47m2!8b1!10e2"
}
