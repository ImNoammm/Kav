package uk.noammm.kav.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.ext.RefTable
import uk.noammm.kav.ext.whole
import uk.noammm.kav.tapped
import uk.noammm.kav.trains
import java.io.File

object JourneyFile {
    private const val NAME = "journey.json"

    const val KEEP_S = 3 * 3600L

    @Volatile private var lastKey: Int? = null

    private fun key(journey: ActiveJourney, step: Int): Int = listOf(
        System.identityHashCode(journey.trip), journey.chosen, step,
        journey.fromLabel, journey.toLabel, journey.cut, journey.setOut, journey.arrived,
        journey.resolved.lines.size, journey.resolved.stops.size,
        journey.resolved.routeTypes.size, journey.resolved.left, System.identityHashCode(journey.resolved.live),
    ).hashCode()

    private fun file(ctx: Context) = File(ctx.filesDir, NAME)

    fun load(ctx: Context): Pair<ActiveJourney, Int>? {
        val f = file(ctx)
        val o = try { JSONObject(f.readText()) } catch (e: Exception) { return null }
        val now = System.currentTimeMillis() / 1000
        val arr = o.optJSONObject("trip")?.optLong("arr") ?: 0L
        if (now > maxOf(arr, o.optLong("saved")) + KEEP_S) { f.delete(); return null }
        val out = parse(o, own = true)
        if (out == null) f.delete() else lastKey = key(out.first, out.second)
        return out
    }

    @Synchronized fun save(ctx: Context, journey: ActiveJourney, step: Int) {
        val k = key(journey, step)
        if (k == lastKey) return
        val body = json(journey, step, own = true).put("saved", System.currentTimeMillis() / 1000).toString()
        val tmp = File(ctx.filesDir, "$NAME.tmp")
        try {
            tmp.writeText(body)
            val f = file(ctx)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            lastKey = k
        } catch (e: Exception) {
            tmp.delete()
        }
    }

    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "kav-trip-file").apply { isDaemon = true } }
    @Volatile private var cleared = 0

    // save() off the main thread, in the order asked, then done. Never one asked for before clear(): it brought back a trip that ended.
    fun saveLater(ctx: Context, journey: ActiveJourney, step: Int, done: () -> Unit) {
        val at = cleared
        writer.execute {
            synchronized(this) { if (at == cleared) save(ctx, journey, step) }
            done()
        }
    }

    @Synchronized fun clear(ctx: Context) {
        file(ctx).delete()
        lastKey = null
        cleared++
    }

    fun there(ctx: Context): Boolean = file(ctx).exists()

    fun mtime(ctx: Context): Long = file(ctx).lastModified()

    // own: with the rider's own way off a planned walk, the live times it goes by and the buses that have left, which only
    // the trip under way keeps.
    internal fun json(journey: ActiveJourney, step: Int, own: Boolean = false): JSONObject = JSONObject()
        .put("step", step)
        .put("from", journey.fromLabel)
        .put("to", journey.toLabel)
        .put("chosen", JSONObject().apply { journey.chosen.forEach { (leg, opt) -> put(leg.toString(), opt) } })
        .put("fromHere", journey.fromHere)
        .put("setOut", journey.setOut).put("arrived", journey.arrived)
        .put("cut", journey.cut?.let { JSONObject().put("leg", it.leg).put("stop", it.stop) })
        .put("stopovers", JSONArray().apply {
            journey.stopovers.forEach {
                put(JSONObject().put("name", it.name).put("detail", it.detail).put("lat", it.lat).put("lon", it.lon).put("stay", it.stayMin))
            }
        })
        .put("trip", json(if (own) journey.trip else journey.trip.whole()))
        .put("lines", JSONObject().apply { journey.resolved.lines.forEach { (id, l) -> put(id.toString(), json(l)) } })
        .put("stops", JSONObject().apply { journey.resolved.stops.forEach { (id, s) -> put(id.toString(), json(s).apply { if (own) s.shown().let { if (it != s.name) put("said", it) } }) } })
        .put("types", JSONObject().apply { journey.resolved.routeTypes.forEach { (a, t) -> put(a.toString(), t) } })
        .apply {
            val left = journey.resolved.left.filterNot { RefTable.isHandle(it.stopId) || RefTable.isTripHandle(it.tripId) }
            if (own && left.isNotEmpty()) put("left", JSONArray().apply { left.forEach { put(JSONObject().put("stop", it.stopId).put("trip", it.tripId)) } })
            // The bus each line the rider picked was picked for (lineTapped).
            val picked = journey.trip.legs.flatMap { it.options }.mapNotNull { l -> tapped[l.tripId]?.let { l.tripId to it } }
                .filterNot { (line, bus) -> RefTable.isTripHandle(line) || RefTable.isTripHandle(bus) }
            if (own && picked.isNotEmpty()) put("picked", JSONObject().apply { picked.forEach { (line, bus) -> put(line.toString(), bus) } })
            // The later train a ride goes by (trainOf).
            val later = journey.trip.legs.flatMap { it.options }.mapNotNull { l -> trains[l.tripId]?.takeIf { it.trip != l.tripId }?.let { l.tripId to it } }
                .filterNot { (ride, t) -> RefTable.isTripHandle(ride) || RefTable.isTripHandle(t.trip) }
            if (own && later.isNotEmpty()) put("trains", JSONObject().apply { later.forEach { (ride, t) -> put(ride.toString(), JSONObject().put("trip", t.trip).put("number", t.number).put("late", t.late).put("dep", t.dep)) } })
            val live = journey.resolved.live.values.filterNot { RefTable.isHandle(it.stopId) || RefTable.isHandle(it.lineId) || RefTable.isTripHandle(it.tripId) }
            if (own && live.isNotEmpty()) put("live", JSONArray().apply { live.forEach { put(json(it)) } })
                // Which stops a line's buses go by, without which none of them counts for a ride (Resolved.liveFor).
                .put("patterns", JSONObject().apply { live.map { it.patternId }.distinct().forEach { id -> journey.resolved.patterns[id]?.let { put(id.toString(), JSONArray(it)) } } })
                .put("delays", JSONObject().apply { journey.resolved.delays.forEach { (trip, late) -> if (!RefTable.isTripHandle(trip)) put(trip.toString(), late) } })
        }
        .withRefs(listOf(journey.trip), journey.resolved)

    // An extension's handles are only this run's: the references behind them go beside them, and are read back as this
    // run's handles (RefTable.Remap). A file with only Kav's own ids is as it always was.
    private fun JSONObject.withRefs(trips: List<Transit.Itinerary>, r: Transit.Resolved): JSONObject {
        val legs = trips.flatMap { it.legs }.flatMap { listOf(it) + it.alternatives }
        val ints = legs.flatMap { listOf(it.lineId, it.fromStop, it.toStop) + it.stops + it.alternativeLineIds } +
            r.lines.keys + r.lines.values.map { it.agencyId } + r.stops.keys + r.routeTypes.keys
        val trips2 = legs.flatMap { listOf(it.tripId) + it.nextDeps.map { d -> d.tripId } }
        val refs = RefTable.refs(ints, trips2)
        return if (refs.length() == 0) this else put("refs", refs)
    }

    internal fun parse(o: JSONObject, own: Boolean = false): Pair<ActiveJourney, Int>? = try {
        val m = RefTable.Remap.of(o.optJSONObject("refs"))
        val trip = itinerary(o.getJSONObject("trip"), m)
        fun name(end: String, at: Pair<Double, Double>?, here: Boolean) = o.optString(end).let {
            if (at == null) it else uk.noammm.kav.ui.nameOf(it.takeIf { here || it !in uk.noammm.kav.ui.HERE }, at.first, at.second)
        }
        // As old as they are by now, so Kav started again in the middle of a trip goes on as it was, with no connection too:
        // by the plan alone the notification's bus and arrival went to its times and back.
        val live = (if (own) objects(o.optJSONArray("live")) else emptyList()).map(::arrival).associateBy { it.key }
        val fresh = Transit.Resolved(live = live).aged().live
        if (own) KavLive.riddenBefore(trip, live.values)
        if (own) o.optJSONObject("picked")?.let { p -> p.keys().forEach { tapped.putIfAbsent(it.toLong(), p.optLong(it)) } }
        if (own) o.optJSONObject("trains")?.let { all -> all.keys().forEach { ride ->
            all.getJSONObject(ride).let { trains.putIfAbsent(ride.toLong(), uk.noammm.kav.Train(it.optLong("trip"), it.optString("number"), it.optLong("late"), it.optLong("dep"))) }
        } }
        val journey = ActiveJourney(
            trip = trip,
            resolved = Transit.Resolved(
                lines = keyed(o.optJSONObject("lines"), m) { line(it, m) },
                stops = keyed(o.optJSONObject("stops"), m) { stop(it, m) },
                routeTypes = counts(o.optJSONObject("types"), m),
                left = objects(o.optJSONArray("left")).mapTo(HashSet()) { Transit.ArrivalKey(it.optInt("stop"), it.optLong("trip")) },
                patterns = o.optJSONObject("patterns")?.let { p -> p.keys().asSequence().associate { it.toInt() to p.getJSONArray(it).let { a -> List(a.length(), a::getInt) } } }.orEmpty(),
                live = fresh, lost = live.keys - fresh.keys,
                delays = o.optJSONObject("delays")?.let { d -> d.keys().asSequence().associate { it.toLong() to d.optLong(it) } }.orEmpty(),
                unasked = fresh.values.none { it.rtUtc > 0 },
            ),
            fromLabel = name("from", trip.start, here = true),
            toLabel = name("to", trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull(), here = false),
            chosen = counts(o.optJSONObject("chosen"), RefTable.Remap.NONE),
            fromHere = o.optBoolean("fromHere", true),
            // A trip kept before this was: it set out by its plan.
            setOut = if (o.has("setOut")) o.optLong("setOut") else if (o.optInt("step") > 0) o.getJSONObject("trip").optLong("dep") else 0L,
            arrived = o.optLong("arrived"),
            cut = o.optJSONObject("cut")?.let { uk.noammm.kav.DestCut(it.optInt("leg", -1), m.id(it.optInt("stop", -1))) }
                ?.takeIf { it.leg >= 0 && it.stop >= 0 },
            stopovers = o.optJSONArray("stopovers")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optJSONObject(i) }.map {
                    Transit.Place(it.optString("name"), it.optString("detail"), it.optDouble("lat"), it.optDouble("lon"),
                        stayMin = it.optInt("stay"))
                }
            }.orEmpty(),
        )
        journey to o.optInt("step")
    } catch (e: Exception) { null }

    // A search's routes as a recent trip keeps them, without live times or line shapes: those only follow a bus.
    internal fun routesJson(routes: List<Transit.Itinerary>, r: Transit.Resolved, sections: List<Transit.Section>): JSONObject =
        JSONObject()
            .put("trips", JSONArray().apply { routes.forEach { put(json(it)) } })
            .put("lines", JSONObject().apply { r.lines.forEach { (id, l) -> put(id.toString(), json(l)) } })
            .put("stops", JSONObject().apply { r.stops.forEach { (id, s) -> put(id.toString(), json(s)) } })
            .put("types", JSONObject().apply { r.routeTypes.forEach { (a, t) -> put(a.toString(), t) } })
            .put("sections", JSONArray().apply {
                sections.forEach {
                    put(JSONObject().put("id", it.id).put("name", it.name).put("max", it.maxItems)
                        .put("type", it.type).put("index", it.index))
                }
            })
            .withRefs(routes, r)

    internal fun routes(o: JSONObject): RecentRoutes.Saved? = try {
        val m = RefTable.Remap.of(o.optJSONObject("refs"))
        RecentRoutes.Saved(
            objects(o.optJSONArray("trips")).map { itinerary(it, m) },
            Transit.Resolved(
                lines = keyed(o.optJSONObject("lines"), m) { line(it, m) },
                stops = keyed(o.optJSONObject("stops"), m) { stop(it, m) },
                routeTypes = counts(o.optJSONObject("types"), m),
            ),
            objects(o.optJSONArray("sections")).map {
                Transit.Section(it.optInt("id", -1), it.optString("name"), it.optInt("max", Int.MAX_VALUE),
                    it.optInt("type"), it.optInt("index"))
            },
        ).takeIf { it.routes.isNotEmpty() }
    } catch (e: Exception) { null }

    // Whether a trip from outside this phone (a shared link, a backup) has only times and places there are. Kav makes
    // none other, and one made up to have them would close Kav wherever it's shown.
    internal fun real(t: Transit.Itinerary): Boolean {
        fun time(s: Long) = s in 0..4_102_444_800L
        fun at(p: Pair<Double, Double>) = p.first in -90.0..90.0 && p.second in -180.0..180.0
        fun leg(l: Transit.Leg): Boolean = time(l.dep) && time(l.arr) && time(l.began) &&
            l.nextDeps.all { time(it.staticUtc) && time(it.rtUtc) && time(it.statisticalUtc) } &&
            (l.way + listOfNotNull(l.taxiPickup, l.taxiDropoff) + l.turns.map { it.lat to it.lon }).all(::at) &&
            l.visit.let { it == null || time(it.from) && time(it.until) } && l.alternatives.all(::leg)
        return time(t.dep) && time(t.arr) && t.legs.all(::leg)
    }

    private fun json(a: Transit.Arrival): JSONObject = JSONObject()
        .put("stop", a.stopId).put("line", a.lineId).put("trip", a.tripId).put("static", a.staticUtc).put("rt", a.rtUtc).put("stat", a.statisticalUtc)
        .put("status", a.status).put("certainty", a.certainty).put("tracked", a.tracked).put("lat", a.lat).put("lon", a.lon)
        .put("vehicle", a.vehicleId).put("sample", a.sampleUtc).put("vehicleStatus", a.vehicleStatus).put("pattern", a.patternId)
        .put("platform", a.platform).put("bearing", a.bearing).put("speed", a.speed).put("estimated", a.estimatedFrom).put("first", a.firstUtc)

    private fun arrival(o: JSONObject) = Transit.Arrival(
        o.optInt("stop"), o.optInt("line"), o.optLong("trip"), o.optLong("static"), o.optLong("rt"), o.optLong("stat"),
        o.optInt("status"), o.optInt("certainty"), o.optBoolean("tracked"), o.optDouble("lat", 0.0), o.optDouble("lon", 0.0),
        o.optString("vehicle"), o.optLong("sample"), o.optInt("vehicleStatus"), o.optInt("pattern", -1),
        o.optString("platform"), o.optInt("bearing", -1), o.optInt("speed", -1), o.optLong("estimated"), o.optLong("first"))

    private fun json(t: Transit.Itinerary): JSONObject = JSONObject()
        .put("guid", t.guid).put("group", t.group)
        .put("legs", JSONArray().apply { t.legs.forEach { put(json(it)) } })
        .put("dep", t.dep).put("arr", t.arr)
        .put("fare", t.fare).put("cur", t.currency).put("co2", t.co2g)
        .put("acc", t.accessible).put("tags", JSONArray(t.tags))
        .put("sec", t.section).put("secId", t.sectionId)
        .put("singles", t.singleFares)
        .apply { if (t.provider.isNotEmpty()) put("provider", t.provider) }
        .apply { if (t.policy.isNotEmpty()) put("policy", t.policy) }

    private fun itinerary(o: JSONObject, m: RefTable.Remap) = Transit.Itinerary(
        guid = o.optString("guid"), group = o.optInt("group"),
        legs = objects(o.optJSONArray("legs")).map { leg(it, m) },
        dep = o.optLong("dep"), arr = o.optLong("arr"),
        fare = o.optInt("fare", -1), currency = o.optString("cur"), singleFares = o.optInt("singles", -1),
        co2g = o.optInt("co2", -1), accessible = o.optBoolean("acc"),
        tags = strings(o.optJSONArray("tags")).mapNotNull(KavPlan::tagOf),
        section = o.optString("sec"), sectionId = o.optInt("secId", -1),
        provider = o.optString("provider"),
        // The extensions it was judged by, and the words of their tags on it.
        policy = o.optString("policy").also { if (it.isNotEmpty()) uk.noammm.kav.ext.Tags.learn(uk.noammm.kav.ext.Snapshot.parse(it)) },
    )

    private fun json(l: Transit.Leg): JSONObject {
        val o = JSONObject()
            .put("kind", l.kind.name)
            .put("line", l.lineId).put("trip", l.tripId)
            .put("dep", l.dep).put("arr", l.arr)
            .put("stops", JSONArray(l.stops))
            .put("fromStop", l.fromStop).put("toStop", l.toStop)
            .put("m", l.meters)
            .apply { if (l.insideMeters > 0) put("im", l.insideMeters) }
            .apply { if (l.insideSeconds > 0) put("is", l.insideSeconds) }
            .apply { if (l.platform.isNotEmpty()) put("platform", l.platform) }
            .apply { if (l.toPlatform.isNotEmpty()) put("toPlatform", l.toPlatform) }
            .put("deps", JSONArray().apply { l.nextDeps.forEach { put(json(it)) } })
            .put("name", l.shortName).put("pathway", l.pathway)
            .put("fare", l.fare).put("cur", l.currency)
            .put("shape", coords(l.shape))
            .apply { if (l.behind.isNotEmpty()) put("behind", JSONArray().apply {
                l.behind.forEach { put(JSONObject().put("way", coords(it.way)).put("own", it.own)) }
            }).put("began", l.began) }
            .put("alertCat", l.alertCategory).put("alertText", l.alertText).put("alertIds", JSONArray(l.alertIds))
            .put("alts", JSONArray().apply { l.alternatives.forEach { put(json(it)) } })
            .put("altLines", JSONArray(l.alternativeLineIds))
            .put("shared", l.shared).put("sharedBy", l.sharedBy)
        if (l.turns.isNotEmpty()) o.put("turns", JSONArray().apply {
            l.turns.forEach { put(JSONArray().put(it.way).put(it.street).put(it.metres).put(it.lat).put(it.lon)) }
        })
        l.visit?.let { o.put("visit", JSONObject().put("place", it.place).put("from", it.from).put("until", it.until).put("stay", it.stay)) }
        l.taxiPickup?.let { o.put("pickup", coords(listOf(it))) }
        l.taxiDropoff?.let { o.put("dropoff", coords(listOf(it))) }
        l.car?.let { o.put("car", JSONObject().put("by", it.by).put("place", it.place)) }
        return o
    }

    private fun leg(o: JSONObject, m: RefTable.Remap): Transit.Leg = Transit.Leg(
        kind = Transit.LegKind.valueOf(o.getString("kind")),
        lineId = m.id(o.optInt("line", -1)), tripId = m.trip(o.optLong("trip")),
        dep = o.optLong("dep"), arr = o.optLong("arr"),
        stops = ints(o.optJSONArray("stops")).map(m::id),
        fromStop = m.id(o.optInt("fromStop", -1)), toStop = m.id(o.optInt("toStop", -1)),
        meters = o.optInt("m"), insideMeters = o.optInt("im"), insideSeconds = o.optInt("is"),
        nextDeps = objects(o.optJSONArray("deps")).map { departure(it, m) },
        shortName = o.optString("name"), pathway = o.optBoolean("pathway"),
        platform = KavPlan.planPlatform(o.opt("platform")), toPlatform = KavPlan.planPlatform(o.opt("toPlatform")),
        fare = o.optInt("fare", -1), currency = o.optString("cur"),
        shape = points(o.optJSONArray("shape")), behind = walked(o.optJSONArray("behind")), began = o.optLong("began"),
        alertCategory = o.optInt("alertCat"), alertText = o.optString("alertText"),
        alertIds = o.optJSONArray("alertIds")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        taxiPickup = o.optJSONArray("pickup")?.let { points(it).firstOrNull() },
        taxiDropoff = o.optJSONArray("dropoff")?.let { points(it).firstOrNull() },
        alternatives = objects(o.optJSONArray("alts")).map { leg(it, m) },
        alternativeLineIds = ints(o.optJSONArray("altLines")).map(m::id),
        shared = o.optInt("shared"), sharedBy = o.optString("sharedBy"),
        turns = KavPlan.turnsOf(o.optJSONArray("turns")),
        visit = o.optJSONObject("visit")?.let {
            Transit.Visit(it.optString("place"), it.optLong("from"), it.optLong("until"), it.optBoolean("stay"))
        },
        car = o.optJSONObject("car")?.let { Transit.Car(it.optString("by"), it.optString("place")) },
    )

    private fun json(d: Transit.Departure): JSONObject = JSONObject()
        .put("trip", d.tripId).put("static", d.staticUtc)
        .put("rt", d.rtUtc).put("stat", d.statisticalUtc).put("given", d.givenUtc)
        .put("status", d.status).put("cert", d.certainty)
        .put("veh", d.vehicleStatus).put("alert", d.alert)
        .put("platform", d.platform)

    // With the moment its live time was given (Transit.departures() ages it). A file from before that was kept has a
    // live time of unknown age: its time stays, not as live.
    private fun departure(o: JSONObject, m: RefTable.Remap): Transit.Departure {
        val dated = o.has("given")
        val rt = o.optLong("rt")
        return Transit.Departure(
            tripId = m.trip(o.optLong("trip")), staticUtc = o.optLong("static"),
            rtUtc = if (dated) rt else 0L, statisticalUtc = if (!dated && rt > 0) rt else o.optLong("stat"),
            status = o.optInt("status"), certainty = o.optInt("cert"),
            vehicleStatus = o.optInt("veh"),
            alert = o.optInt("alert"), platform = o.optString("platform"), givenUtc = o.optLong("given"),
        )
    }

    private fun json(l: Transit.LineInfo): JSONObject = JSONObject()
        .put("group", l.groupId).put("number", l.number).put("agency", l.agencyId)
        .put("origin", l.origin).put("dest", l.destination).put("caption", l.caption).put("route", l.routeName)

    private fun line(o: JSONObject, m: RefTable.Remap) = Transit.LineInfo(
        o.optInt("group", -1), o.optString("number"), m.id(o.optInt("agency", -1)),
        o.optString("origin"), o.optString("dest"), o.optString("caption"), o.optString("route"),
    )

    private fun json(s: Transit.StopInfo): JSONObject {
        val o = JSONObject().put("id", s.id).put("name", s.name).put("code", s.code)
        if (s.lat.isFinite() && s.lon.isFinite()) o.put("lat", s.lat).put("lon", s.lon)
        return o
    }

    private fun stop(o: JSONObject, m: RefTable.Remap) = Transit.StopInfo(
        m.id(o.optInt("id")), o.optString("name"), o.optString("code"),
        o.optDouble("lat", Double.NaN), o.optDouble("lon", Double.NaN), o.optString("said"),
    )

    private fun coords(path: List<Pair<Double, Double>>): JSONArray =
        JSONArray().apply { path.forEach { (lat, lon) -> put(lat); put(lon) } }

    private fun walked(a: JSONArray?): List<Transit.Walked> =
        objects(a).map { Transit.Walked(points(it.optJSONArray("way")), it.optBoolean("own")) }

    private fun points(a: JSONArray?): List<Pair<Double, Double>> {
        if (a == null) return emptyList()
        val out = ArrayList<Pair<Double, Double>>(a.length() / 2)
        var i = 0
        while (i + 1 < a.length()) { out.add(a.optDouble(i) to a.optDouble(i + 1)); i += 2 }
        return out
    }

    private fun <V> keyed(o: JSONObject?, m: RefTable.Remap, value: (JSONObject) -> V): Map<Int, V> {
        if (o == null) return emptyMap()
        val out = HashMap<Int, V>()
        for (k in o.keys()) out[m.id(k.toIntOrNull() ?: continue)] = value(o.getJSONObject(k))
        return out
    }

    private fun counts(o: JSONObject?, m: RefTable.Remap): Map<Int, Int> {
        if (o == null) return emptyMap()
        val out = HashMap<Int, Int>()
        for (k in o.keys()) out[m.id(k.toIntOrNull() ?: continue)] = o.optInt(k)
        return out
    }

    private fun ints(a: JSONArray?): List<Int> =
        (0 until (a?.length() ?: 0)).map { a!!.optInt(it) }

    private fun strings(a: JSONArray?): List<String> =
        (0 until (a?.length() ?: 0)).map { a!!.optString(it) }

    private fun objects(a: JSONArray?): List<JSONObject> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
}
