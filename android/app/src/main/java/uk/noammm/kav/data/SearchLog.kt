package uk.noammm.kav.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.Prefs
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.UsualRides
import kotlin.math.abs

// The searches RoutePredictor reads: when each trip was for, about where it started and where to. Kept on the phone
// alone, in a file of its own (the settings' file is read whole as Kav starts and written whole at every change), left
// out of backups, and for half a year at most. Turned off, or cleared, nothing of it stays.
object SearchLog {
    private const val LOG = "log"
    private const val ON = "on"
    private const val MAX = 400
    private const val KEPT_MS = RoutePredictor.MAX_AGE_DAYS * 86_400_000L
    // A search planned again (another time, other filters) or opened again soon after is the same search, kept once.
    private const val SAME_MS = 30 * 60_000L

    // As last read or written: Home's card follows it, so a suggestion goes as soon as the searches behind it do.
    var read by mutableStateOf<List<RoutePredictor.Searched>?>(null)
        private set

    private fun store(ctx: Context) = ctx.applicationContext.getSharedPreferences("search-log", Context.MODE_PRIVATE)

    fun on(ctx: Context): Boolean = store(ctx).getBoolean(ON, true)

    @Synchronized fun setOn(ctx: Context, on: Boolean) {
        store(ctx).edit().putBoolean(ON, on).apply()
        if (!on) clear(ctx)
    }

    // Emptied, not removed: an empty log isn't started from the recent trips again. The routes kept for the places and the
    // watches on usual rides go too.
    @Synchronized fun clear(ctx: Context) {
        save(ctx, emptyList())
        RecentRoutes.clearPlaces(ctx)
        UsualRides.clear(ctx)
    }

    @Synchronized fun load(ctx: Context): List<RoutePredictor.Searched> {
        read?.let { return it }
        if (!on(ctx)) return emptyList<RoutePredictor.Searched>().also { read = it }
        val raw = store(ctx).getString(LOG, null)
        // Started from the recent trips, once, so the guesses needn't wait for a fresh history.
        if (raw == null) {
            save(ctx, kept(Prefs.trips(ctx).filter { it.from != null && it.stopovers.isEmpty() }
                .map { RoutePredictor.Searched(it.at, rough(it.from!!.lat), rough(it.from.lon), it.to) }, System.currentTimeMillis()))
            return read.orEmpty()
        }
        return runCatching { parse(raw) }.getOrDefault(emptyList()).also { read = it }
    }

    @Synchronized fun add(ctx: Context, s: RoutePredictor.Searched) {
        if (on(ctx)) save(ctx, added(load(ctx), s, System.currentTimeMillis()))
    }

    // The searches for a place the rider took off their recent trips, unless a trip still there goes to it.
    @Synchronized fun forget(ctx: Context, to: Transit.Place, trips: List<RecentTrip>) {
        if (on(ctx)) save(ctx, without(load(ctx), to, trips))
        if (trips.none { RoutePredictor.samePlace(it.to, to) }) UsualRides.forget(ctx, to)
    }

    internal fun without(log: List<RoutePredictor.Searched>, to: Transit.Place, trips: List<RecentTrip>): List<RoutePredictor.Searched> =
        if (trips.any { RoutePredictor.samePlace(it.to, to) }) log else log.filterNot { RoutePredictor.samePlace(it.to, to) }

    private fun save(ctx: Context, log: List<RoutePredictor.Searched>) {
        read = log
        store(ctx).edit().putString(LOG, text(log)).apply()
    }

    internal fun added(log: List<RoutePredictor.Searched>, s: RoutePredictor.Searched, now: Long): List<RoutePredictor.Searched> {
        val again = log.any { abs(s.at - it.at) <= SAME_MS && RoutePredictor.samePlace(it.to, s.to) }
        return kept(if (again) log else log + RoutePredictor.Searched(s.at, rough(s.fromLat), rough(s.fromLon), s.to), now)
    }

    internal fun kept(log: List<RoutePredictor.Searched>, now: Long): List<RoutePredictor.Searched> =
        log.filter { now - it.at <= KEPT_MS }.sortedBy { it.at }.takeLast(MAX)

    // About 100 m: all RoutePredictor needs to tell where a search started.
    private fun rough(degrees: Double): Double = Math.round(degrees * 1000) / 1000.0

    internal fun text(log: List<RoutePredictor.Searched>): String = JSONArray().apply {
        for (s in log) put(JSONObject().put("at", s.at).put("lat", s.fromLat).put("lon", s.fromLon).put("to", JSONObject()
            .put("n", s.to.name).put("d", s.to.detail).put("lat", s.to.lat).put("lon", s.to.lon).put("t", s.to.type).put("m", s.to.mode)))
    }.toString()

    internal fun parse(raw: String): List<RoutePredictor.Searched> {
        val arr = JSONArray(raw)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val to = o.optJSONObject("to") ?: return@mapNotNull null
            RoutePredictor.Searched(o.optLong("at"), o.optDouble("lat"), o.optDouble("lon"), Transit.Place(
                uk.noammm.kav.ui.nameOf(to.optString("n"), to.optDouble("lat"), to.optDouble("lon")), to.optString("d"), to.optDouble("lat"), to.optDouble("lon"), to.optInt("t", 5), to.optInt("m", -1)))
        }
    }
}
