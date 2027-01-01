package uk.noammm.kav.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.RecentTrip

// The latest selected journey, reopened as it was. Recent searches retain only places and always plan afresh.
object RecentRoutes {
    class Saved(val routes: List<Transit.Itinerary>, val resolved: Transit.Resolved, val sections: List<Transit.Section>)

    private fun latestFile(ctx: Context) = File(ctx.filesDir, "latest-route.json")

    fun latest(ctx: Context): ActiveJourney? = runCatching {
        JourneyFile.parse(JSONObject(latestFile(ctx).readText()))?.first
    }.getOrNull()

    fun saveLatest(ctx: Context, route: ActiveJourney) {
        write(latestFile(ctx), JourneyFile.json(route, 0).toString())
        // Only for Home's suggestion, so not while it's off.
        if (SearchLog.on(ctx)) synchronized(this) { savePlaces(ctx, added(places(ctx), route)) }
        // The routes of each recent search an older Kav kept, which nothing reads now.
        File(ctx.filesDir, "recent-routes").deleteRecursively()
    }

    // The last route from one place to another, for a few of them, the newest first: what tells Home which bus the rider takes
    // on the trip it suggests (PredictedTrip). On the phone and in its backups, as the recent trips are, and gone with them.
    private const val PLACES = 6
    private fun placesFile(ctx: Context) = File(ctx.filesDir, "place-routes.json")
    private var kept: List<ActiveJourney>? = null

    @Synchronized fun places(ctx: Context): List<ActiveJourney> =
        kept ?: read(runCatching { JSONArray(placesFile(ctx).readText()) }.getOrNull()).also { kept = it }

    // Where a route starts and ends; null for one with no line drawn.
    internal fun ends(route: ActiveJourney): Pair<Transit.Place, Transit.Place>? {
        val lines = route.trip.legs.map { it.shape }.filter { it.isNotEmpty() }
        fun at(p: Pair<Double, Double>) = Transit.Place("", "", p.first, p.second)
        return if (lines.isEmpty()) null else at(lines.first().first()) to at(lines.last().last())
    }

    internal fun added(kept: List<ActiveJourney>, route: ActiveJourney): List<ActiveJourney> {
        val (from, to) = ends(route) ?: return kept
        if (route.stopovers.isNotEmpty()) return kept
        return (listOf(route) + kept.filterNot { k ->
            ends(k)?.let { RoutePredictor.samePlace(it.first, from) && RoutePredictor.samePlace(it.second, to) } != false
        }).take(PLACES)
    }

    // Those of the trips still among the recent ones.
    internal fun among(kept: List<ActiveJourney>, trips: List<RecentTrip>): List<ActiveJourney> = kept.filter { k ->
        val (from, to) = ends(k) ?: return@filter false
        trips.any { t -> RoutePredictor.samePlace(t.to, to) && uk.noammm.kav.ui.recentStart(t)?.let { RoutePredictor.samePlace(it, from) } != false }
    }

    @Synchronized fun keepAmong(ctx: Context, trips: List<RecentTrip>) = savePlaces(ctx, among(places(ctx), trips))

    fun clearPlaces(ctx: Context) = savePlaces(ctx, emptyList())

    fun backup(ctx: Context): JSONArray = JSONArray().apply { places(ctx).forEach { put(JourneyFile.json(it, 0)) } }

    // A backup's in place of the phone's, as its recent trips are.
    fun restore(ctx: Context, routes: JSONArray?) = savePlaces(ctx, if (SearchLog.on(ctx)) read(routes) else emptyList())

    private fun read(a: JSONArray?): List<ActiveJourney> = if (a == null) emptyList() else (0 until a.length())
        .mapNotNull { i -> a.optJSONObject(i)?.let(JourneyFile::parse)?.first }.filter { JourneyFile.real(it.trip) }.take(PLACES)

    @Synchronized private fun savePlaces(ctx: Context, routes: List<ActiveJourney>) {
        if (kept == routes) return
        kept = routes
        if (routes.isEmpty()) placesFile(ctx).delete()
        else write(placesFile(ctx), JSONArray().apply { routes.forEach { put(JourneyFile.json(it, 0)) } }.toString())
    }

    private fun write(f: File, text: String) {
        val tmp = File(f.path + ".tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) {
            tmp.delete()
        }
    }
}
