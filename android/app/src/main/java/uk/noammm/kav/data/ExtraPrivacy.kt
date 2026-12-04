package uk.noammm.kav.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.util.Calendar
import java.util.TimeZone

// Extra Privacy, in the app (it was the extension of that name): fewer requests to Kav's server from a line's page.
// KavLive.get passes each request through around(): "shape/<route>" is a line's road shape, "line/<number>" its live
// buses. A shape the server answered is kept on the phone, shown from there with no request until it is as old as the
// rider's setting, and of any age when the server can't be reached. A line with no service now, by the timetable on the
// phone, isn't asked for its buses at all; it's answered with no buses and the routes last kept, so its road still draws.
// One master switch; off, the rest does nothing and the requests go as they did.
object ExtraPrivacy {
    private const val DAY_S = 86_400L
    private const val START_GRACE_S = 15 * 60L
    private const val END_GRACE_S = 30 * 60L
    private const val EMPTY_AREA = "{\"v\":[],\"lines\":{},\"next\":0}"

    var master by mutableStateOf(true); private set
    var keepShapes by mutableStateOf(true); private set
    var shapeDays by mutableStateOf(30); private set
    var serviceHours by mutableStateOf(true); private set

    private var dir: File? = null
    private var prefs: android.content.SharedPreferences? = null

    fun load(ctx: Context) {
        val app = ctx.applicationContext
        dir = File(app.filesDir, "extra-privacy")
        val p = app.getSharedPreferences("extra_privacy", Context.MODE_PRIVATE).also { prefs = it }
        master = p.getBoolean("master", true)
        keepShapes = p.getBoolean("shapes", true)
        shapeDays = p.getInt("days", 30)
        serviceHours = p.getBoolean("service", true)
    }

    @JvmName("applyMaster") fun setMaster(on: Boolean) { master = on; prefs?.edit()?.putBoolean("master", on)?.apply() }
    @JvmName("applyKeepShapes") fun setKeepShapes(on: Boolean) { keepShapes = on; prefs?.edit()?.putBoolean("shapes", on)?.apply() }
    @JvmName("applyShapeDays") fun setShapeDays(d: Int) { shapeDays = d; prefs?.edit()?.putInt("days", d)?.apply() }
    @JvmName("applyServiceHours") fun setServiceHours(on: Boolean) { serviceHours = on; prefs?.edit()?.putBoolean("service", on)?.apply() }

    // The answer to a request: from the phone when it can be, else what `fetch` gets (kept when it's a shape or a line).
    fun around(path: String, at: String, fetch: () -> String): String {
        val d = dir
        if (path.startsWith("shape/")) path.substring(6).toIntOrNull()?.let { ShapePack.answer(it) }?.let { return it }
        if (!master || d == null || !(path.startsWith("shape/") || path.startsWith("line/"))) return fetch()
        val shape = path.startsWith("shape/")
        val f = File(d, (if (shape) "shapes/" else "lines/") + path.replace('/', '_') + "_" + at.hashCode() + ".json")
        if (shape) {
            if (!keepShapes) return fetch()
            read(f, shapeDays * DAY_S * 1000)?.let { return it }
        } else if (serviceHours && outOfService(decode(path.substring(5)))) {
            return areaOf(read(f, shapeDays * DAY_S * 1000)) ?: EMPTY_AREA
        }
        return try {
            fetch().also { body -> if (keepShapes) keep(f, body, shape) }
        } catch (e: java.io.IOException) {
            if (!keepShapes) throw e
            val old = read(f, -1)
            if (old == null) throw e
            if (shape) old else areaOf(old) ?: throw e
        }
    }

    private fun areaOf(lines: String?) = lines?.let { "{\"v\":[],\"lines\":$it,\"next\":0}" }

    private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8").trim() } catch (e: Exception) { s.trim() }

    private fun read(f: File, maxAgeMs: Long): String? = try {
        if (!f.isFile || (maxAgeMs >= 0 && System.currentTimeMillis() - f.lastModified() > maxAgeMs)) null
        else f.readText().ifEmpty { null }
    } catch (e: Exception) { null }

    // Of a shape its whole answer; of a line only its routes (the buses are of that moment).
    private fun keep(f: File, body: String, shape: Boolean) {
        try {
            val text = if (shape) {
                if (JSONObject(body).optString("shape").isEmpty()) return
                body
            } else {
                val lines = JSONObject(body).optJSONObject("lines")
                if (lines == null || lines.length() == 0) return
                lines.toString()
            }
            f.parentFile?.mkdirs()
            f.writeText(text)
        } catch (e: Exception) { }
    }

    // True when the line is in the timetable and none of its trips run now; false when it isn't there to tell.
    private fun outOfService(number: String): Boolean {
        val net = uk.noammm.kav.Loaded.net ?: return false
        if (number.isEmpty()) return false
        try {
            val routes = HashSet<Int>()
            for (r in 0 until net.nRoutes) if (net.rShort[r].trim() == number) routes.add(r)
            if (routes.isEmpty()) return false
            val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jerusalem"))
            val today = cal.get(Calendar.DAY_OF_WEEK) - 1
            val yesterday = (today + 6) % 7
            val now = cal.get(Calendar.HOUR_OF_DAY) * 3600L + cal.get(Calendar.MINUTE) * 60L + cal.get(Calendar.SECOND)
            for (t in net.tripRoute.indices) {
                if (net.tripRoute[t] !in routes) continue
                val from = net.tripStart[t]
                val to = if (t + 1 < net.tripStart.size) net.tripStart[t + 1] else net.stDep.size
                if (to <= from || from < 0 || to > net.stDep.size) continue
                val first = net.stDep[from].toLong(); val last = net.stDep[to - 1].toLong()
                if (net.runsOn(t, today) && now >= first - START_GRACE_S && now <= last + END_GRACE_S) return false
                if (net.runsOn(t, yesterday) && last >= DAY_S && now >= first - DAY_S - START_GRACE_S && now <= last - DAY_S + END_GRACE_S) return false
            }
            return true
        } catch (e: Exception) { return false }
    }
}
