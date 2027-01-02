package uk.noammm.kav.data

// What a trip is made of, for every screen: its stops and lines, the live arrivals at its stops, its legs and the plan
// that holds it, from Kav's planner and Kav's server.
object Transit {
    data class ArrivalKey(val stopId: Int, val tripId: Long)

    class Arrival(
        val stopId: Int,
        val lineId: Int,
        val tripId: Long,
        val staticUtc: Long,
        val rtUtc: Long,
        val statisticalUtc: Long,
        val status: Int,
        val certainty: Int,
        val tracked: Boolean,
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        val vehicleId: String = "",
        val sampleUtc: Long = 0,
        val vehicleStatus: Int = 0,
        val patternId: Int = -1,
        val platform: String = "",
        // Only from Kav's server: degrees from north and km/h at the last report, or -1.
        val bearing: Int = -1,
        val speed: Int = -1,
        // An estimate made from a report minutes old (aged()): when that report was, so it ends ESTIMATE_S after it.
        val estimatedFrom: Long = 0,
        // When the ministry has the bus's trip set out (Due.first), which finds the trip in the timetable
        // (KavLive.spotEstimate); 0 when the arrival doesn't carry it.
        val firstUtc: Long = 0,
    ) {
        val key get() = ArrivalKey(stopId, tripId)
        fun departure(alert: Int = 0) = Departure(
            tripId, staticUtc, rtUtc, statisticalUtc, status, certainty,
            vehicleStatus, alert, platform,
        )
        val hasLocation get() = tracked && lat != 0.0 && lon != 0.0
        // The same arrival as an estimate: the given time as its statistical one, and nothing live left, no live time,
        // certainty or position, so no screen shows its bus where it was minutes ago or marks the time as live.
        fun asEstimate(estimate: Long) = Arrival(
            stopId, lineId, tripId, staticUtc, 0, estimate, status, 0,
            false, vehicleStatus = vehicleStatus, patternId = patternId, platform = platform,
            estimatedFrom = sampleUtc,
        )

        fun movedTo(
            lat: Double, lon: Double, sampleUtc: Long, bearing: Int = this.bearing, speed: Int = this.speed, tracked: Boolean = this.tracked,
        ) = Arrival(
            stopId, lineId, tripId, staticUtc, rtUtc, statisticalUtc, status, certainty,
            tracked, lat, lon, vehicleId, sampleUtc, vehicleStatus, patternId, platform, bearing, speed, firstUtc = firstUtc,
        )
    }

    class Stop(val id: Int, val lat: Double, val lon: Double, val name: String)

    // routeName: the ministry's own name for this way of the line, which service alerts are found by (RideAlerts).
    class LineInfo(
        val groupId: Int,
        val number: String,
        val agencyId: Int,
        val origin: String,
        val destination: String,
        val caption: String,
        val routeName: String = "",
    )

    class StopInfo(
        val id: Int,
        val name: String,
        val code: String,
        val lat: Double = Double.NaN,
        val lon: Double = Double.NaN,
        // As it was last shown, where that's another name: what a trip's file says before the timetable with the names is read.
        private val said: String = "",
    ) {
        val point: Pair<Double, Double>? get() = validPoint(lat, lon)

        // Its code as the ministry's, for the ministry's own lookups (its timetable, live times, platforms, the railway);
        // null for an extension's stop, whose code is only its publisher's, however much it looks like the ministry's.
        fun ministryCode(): Int? = if (uk.noammm.kav.ext.RefTable.isHandle(id)) null else code.toIntOrNull()

        // Its name as shown (StopNames): Kav's server and the timetable name stops in Hebrew. A name Kav doesn't know
        // (a planner's "רכבת ..." for a train station, in either language) is the timetable's stop with the same code, as
        // named there.
        fun shown(): String {
            val shown = shownName(name)
            if (shown != name) return shown
            val net = uk.noammm.kav.Loaded.net ?: return said.ifBlank { shown }
            return ministryCode()?.let { KavLive.stopOfCode(net, it) }?.takeIf { it >= 0 }?.let(net::stopName) ?: shown
        }
    }

    private fun validPoint(lat: Double, lon: Double): Pair<Double, Double>? =
        if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null

    // mode is a stop's kind as a route type, a train station's 2, for its glyph; -1 when it isn't one of Kav's stops.
    // googleId is the Google place a Google suggestion names.
    // type is the kind of search result; a town is PLACE_TOWN, Google's towns too.
    class Place(
        val name: String,
        val detail: String,
        val lat: Double,
        val lon: Double,
        val type: Int = 5,
        val mode: Int = -1,
        val googleId: String? = null,
        // As a stop on the way of a trip: the minutes to stay there, 0 to only pass by.
        val stayMin: Int = 0,
    ) {
        fun staying(minutes: Int) = Place(name, detail, lat, lon, type, mode, googleId, minutes)
    }

    // A stop on the way, on the first leg on from it: the rider is there from getting there until leaving for that leg.
    // stay: they asked to stay there, not only to pass by.
    data class Visit(val place: String, val from: Long, val until: Long, val stay: Boolean = false) {
        val minutes get() = ((until - from) / 60).toInt().coerceAtLeast(0)
    }

    const val PLACE_TOWN = 4

    enum class LegKind { WALK, WAIT, RIDE, TAXI, BIKE, OTHER, CAR }

    // A ride in someone's car a route starts with (an extension's, results.add): who added it, by its identity, and the name
    // it gives the place the car lets the rider out, blank for none.
    data class Car(val by: String, val place: String = "")

    enum class TimeState { STATIC, STATISTICAL, REAL_TIME, REAL_TIME_HIGH, REAL_TIME_MEDIUM, REAL_TIME_LOW, CANCELED }

    data class Departure(
        val tripId: Long,
        val staticUtc: Long,
        val rtUtc: Long = 0,
        val statisticalUtc: Long = 0,
        val status: Int = 0,
        val certainty: Int = 0,
        val vehicleStatus: Int = 0,
        val alert: Int = 0,
        val platform: String = "",
        val givenUtc: Long = 0,
    ) {
        val timeUtc get() = if (rtUtc > 0) rtUtc else if (statisticalUtc > 0) statisticalUtc else staticUtc

        val state: TimeState get() = when {
            status == 3 -> TimeState.CANCELED
            rtUtc > 0 && vehicleStatus != 3 -> when (certainty) {
                1 -> TimeState.REAL_TIME_HIGH
                2 -> TimeState.REAL_TIME_MEDIUM
                3 -> TimeState.REAL_TIME_LOW
                else -> TimeState.REAL_TIME
            }
            statisticalUtc > 0 -> TimeState.STATISTICAL
            else -> TimeState.STATIC
        }

        val live get() = state == TimeState.REAL_TIME || state == TimeState.REAL_TIME_HIGH ||
            state == TimeState.REAL_TIME_MEDIUM || state == TimeState.REAL_TIME_LOW
    }

    // A stretch walked: the planned way, or the rider's own (own), by the phone's positions.
    data class Walked(val way: List<Pair<Double, Double>>, val own: Boolean = false)

    data class Leg(
        val kind: LegKind,
        val lineId: Int = -1,
        val tripId: Long = 0,
        val dep: Long = 0,
        val arr: Long = 0,
        val stops: List<Int> = emptyList(),
        val fromStop: Int = -1,
        val toStop: Int = -1,
        val meters: Int = 0,
        val nextDeps: List<Departure> = emptyList(),
        val shortName: String = "",
        val pathway: Boolean = false,
        val fare: Int = -1,
        val currency: String = "",
        val shape: List<Pair<Double, Double>> = emptyList(),
        val alertCategory: Int = 0,
        val alertText: String = "",
        // The alerts behind alertCategory, for their notices.
        val alertIds: List<String> = emptyList(),
        val taxiPickup: Pair<Double, Double>? = null,
        val taxiDropoff: Pair<Double, Double>? = null,
        val alternatives: List<Leg> = emptyList(),
        val alternativeLineIds: List<Int> = emptyList(),
        // A shared vehicle picked up in the street (a dockless leg): the vehicle type, 1 bike, 2 e-bike,
        // 3 e-scooter, 4 kick scooter, 5 moped or -1 car, and who runs it. 0 for every other leg.
        val shared: Int = 0,
        val sharedBy: String = "",
        // A walk's turns, as its planner gives them.
        val turns: List<Turn> = emptyList(),
        // On the first leg on from a stop on the way.
        val visit: Visit? = null,
        // Of a walk's metres, those inside a station (a plan's "im"), for a walking model to time apart.
        val insideMeters: Int = 0,
        // Of a walk's seconds, the station's own time inside it (a plan's "is"), from its entrance to its platforms.
        val insideSeconds: Int = 0,
        // A ride's platforms where its plan names them (an extension's plan, "fp" and "tp"): where it is
        // boarded and where it is left. Live times, once they have a platform, say it after the plan.
        val platform: String = "",
        val toPlatform: String = "",
        // On a ride in a car (LegKind.CAR).
        val car: Car? = null,
        // On a walk walked anew from where the rider strayed (Replan's walkedOn): the way from where the walk began to there, and when
        // it began. shape, meters, dep and arr are the way ahead, and all that is worked out of a walk goes by them.
        val behind: List<Walked> = emptyList(),
        val began: Long = 0,
    ) {
        // The whole of it, from where and when it began: for what tells the trip and not what's left of it.
        val way get() = if (behind.isEmpty()) shape else behind.flatMap { it.way } + shape
        val wholeMeters get() = if (behind.isEmpty()) meters else meters + uk.noammm.kav.ui.pathLength(behind.flatMap { it.way }).toInt()
        val wholeMinutes get() = if (began == 0L) minutes else ((arr - began) / 60).toInt().coerceAtLeast(0)
        // The same as one plain walk, without the rider's own way: for what's kept or sent on from the trip.
        fun whole() = if (behind.isEmpty()) this else copy(dep = if (began > 0) began else dep, meters = wholeMeters,
            shape = behind.filterNot { it.own }.flatMap { it.way } + shape, behind = emptyList(), began = 0)
        val options get() = alternatives.ifEmpty { listOf(this) }
        // Every line that can take the ride by when it leaves, as a route card lists them: the card's own first of those
        // leaving with it, and after one leaving a little before it.
        val lineChoices get() = (options.sortedBy { it.dep }.map { it.lineId } + alternativeLineIds).distinct()
        val minutes get() = (((arr - dep) / 60).toInt()).coerceAtLeast(0)
    }

    // A turn on a walk: which way (OpenTripPlanner's relativeDirection: DEPART, LEFT, SLIGHTLY_RIGHT, CONTINUE...), onto
    // which street (blank for a path with no name), how far along it, and where.
    data class Turn(val way: String, val street: String, val metres: Int, val lat: Double, val lon: Double)

    class Itinerary(
        val guid: String,
        val group: Int,
        val legs: List<Leg>,
        val dep: Long,
        val arr: Long,
        val fare: Int = -1,
        val currency: String = "",
        val co2g: Int = -1,
        val accessible: Boolean = false,
        val tags: List<String> = emptyList(),
        val section: String = "",
        val sectionId: Int = -1,
        // Its single fares added up, where paying in an app a day pass makes it less (fare); -1 otherwise (FareProfile).
        val singleFares: Int = -1,
        // Whose plan it is: an extension's namespace (publisher/dataset), or empty for Kav's server's.
        val provider: String = "",
        // The extensions' contributions it was judged by, pinned (ext/Pipeline.kt Snapshot JSON); empty for none.
        val policy: String = "",
        of: Itinerary? = null,
    ) {
        // The trip this one is, but for the roads under its rides (RoadsNow.kt): itself for any other. Pages keep their place by it.
        val first: Itinerary = of ?: this
        val durationMin get() = ((arr - dep) / 60).toInt()
        val rides get() = legs.filter { it.kind == LegKind.RIDE }
        val transfers get() = (rides.size - 1).coerceAtLeast(0)
        // Where it began, wherever the rider has got to on its first walk.
        val start get() = legs.firstNotNullOfOrNull { it.way.firstOrNull() }
    }

    fun boardingOptions(ride: Leg, wait: Leg?): List<Pair<Leg, Leg?>> = ride.options.map { option ->
        option to wait?.options?.firstOrNull { it.lineId == option.lineId }
    }

    class Section(
        val id: Int,
        val name: String,
        val maxItems: Int,
        val type: Int,
        val index: Int,
    )

    class Plan(
        val itineraries: List<Itinerary> = emptyList(),
        val sections: List<Section> = emptyList(),
    ) {
        private val byId = sections.associateBy { it.id }

        // NO_GROUPING sections hold a station-to-station timetable, excluded from the suggested routes.
        private fun isSchedule(it: Itinerary) = byId[it.sectionId]?.type == SECTION_NO_GROUPING

        fun schedule(): Itinerary? = itineraries.firstOrNull(::isSchedule)

        // A taxi card goes with the taxi section, near the end.
        fun isTaxiCard(it: Itinerary) =
            it.legs.any { l -> l.kind == LegKind.TAXI } && it.legs.none { l -> l.kind == LegKind.RIDE }

        private fun sectionOf(it: Itinerary): Int = if (isTaxiCard(it)) SECTION_TAXI else it.sectionId

        fun laidOut(): List<Itinerary> {
            val itineraries = itineraries.filterNot(::isSchedule)
            if (sections.isEmpty()) return itineraries
            val seen = HashMap<Int, Int>()
            return itineraries
                .sortedBy { byId[sectionOf(it)]?.index ?: Int.MAX_VALUE }
                .filter {
                    val cap = byId[it.sectionId]?.maxItems ?: Int.MAX_VALUE
                    val n = (seen[it.sectionId] ?: 0) + 1
                    seen[it.sectionId] = n
                    n <= cap
                }
        }

        // A route's section heading as Kav is shown now: Kav names its own sections by id (an older Kav saved their
        // names, which give way); a section it doesn't name keeps the name it came with.
        fun heading(it: Itinerary): String = byId[sectionOf(it)]?.let { s -> KavPlan.sectionName(s.id) ?: s.name }.orEmpty()
    }

    // The suggested routes, the list itself, in Kav's server's plans.
    const val SECTION_MAIN = 1
    const val SECTION_NO_GROUPING = 15
    // The "Taxi & ride hailing" section, the same id in every plan.
    const val SECTION_TAXI = 1581
    const val TIME_ARRIVAL = 1
    const val TIME_DEPARTURE = 2
    const val TIME_LAST = 3

    class Resolved(
        val lines: Map<Int, LineInfo> = emptyMap(),
        val stops: Map<Int, StopInfo> = emptyMap(),
        val routeTypes: Map<Int, Int> = emptyMap(),
        live: Map<ArrivalKey, Arrival> = emptyMap(),
        val pollSecs: Int = 20,
        val patterns: Map<Int, List<Int>> = emptyMap(),
        // How far each ride runs from the plan, in seconds, by the last stop with a live time for it.
        delays: Map<Long, Long> = emptyMap(),
        boarding: Map<ArrivalKey, Arrival> = emptyMap(),
        // Live times given up as too old while nothing newer came (aged()): their buses go by the plan again, not as gone.
        private val lost: Set<ArrivalKey> = emptySet(),
        // The buses that have left their stop by its live times (gone).
        internal val left: Set<ArrivalKey> = emptySet(),
        // Read back from a file with no live times still good (JourneyFile), and none asked for since (KavPlan.live).
        internal val unasked: Boolean = false,
    ) {
        private val origin = KavLive.origin
        private val boardingLocations = boarding
        private val arrivals = live
        private val offsets = delays
        // A source change invalidates the former provider's positions and delays, including on an open journey.
        val live get() = if (origin == KavLive.origin) arrivals else emptyMap()
        val delays get() = if (origin == KavLive.origin) offsets else emptyMap()
        // Supplemental exact-ID vehicle positions are transient and used only by the current boarding step.
        internal val boarding get() = if (origin == KavLive.origin) boardingLocations else emptyMap()

        fun arrival(ride: Leg): Arrival? = live[ArrivalKey(ride.fromStop, ride.tripId)]

        fun withLive(live: Map<ArrivalKey, Arrival>, boarding: Map<ArrivalKey, Arrival> = emptyMap(), lost: Set<ArrivalKey> = this.lost) =
            Resolved(lines, stops, routeTypes, live, pollSecs, patterns, delays, boarding, lost, left)

        // The same routes asked for again, or with an extension's beside them, with the live times they had.
        fun liveOf(was: Resolved) =
            Resolved(lines, stops, routeTypes, was.live + live, pollSecs, patterns + was.patterns, was.delays + delays, was.boarding, was.lost, was.left)

        // The buses that have left, once a stop's newer live times came: those off them now that were there and due by now
        // or within LEFT_AHEAD_S. Without it a bus running early was given by its timetable again once it had gone by.
        internal fun leftBy(newer: Map<ArrivalKey, Arrival>, now: Long): Set<ArrivalKey> =
            (left + live.filterValues { it.rtUtc in 1..now + LEFT_AHEAD_S && it.status != 3 }.keys) - newer.keys

        internal fun hasLeft(ride: Leg): Boolean = !isTrain(ride) && ArrivalKey(ride.fromStop, ride.tripId) in left

        // After live times that couldn't be refreshed: only those a vehicle reported in the last two minutes stay live.
        // Kept as they were, a minutes-old time would go on showing as live. The timetable's times, of buses not out
        // yet, stay as they are, beside the live ones.
        // A report older than that but under ESTIMATE_S stays as an estimate (statistical, not live) at the time its last
        // report gave, moved on (estimateFrom), instead of falling back to the timetable's.
        fun aged(now: Long = System.currentTimeMillis() / 1000) =
            live.mapNotNull { (k, a) ->
                when {
                    // Aged again while the refreshes keep failing: kept as it was made, until its report is too old.
                    a.estimatedFrom > 0 -> (k to a).takeIf { now - a.estimatedFrom <= ESTIMATE_S }
                    a.rtUtc <= 0 || a.sampleUtc > 0 && now - a.sampleUtc <= STALE_LIVE_S -> k to a
                    a.sampleUtc > 0 && now - a.sampleUtc <= ESTIMATE_S ->
                        k to a.asEstimate(spotEstimateOf(a, now)?.let { heldEstimate(a, now, it) } ?: estimateFrom(a, now))
                    else -> null
                }
            }.toMap().let { withLive(it, lost = lost + (live.keys - it.keys)) }

        // A bus that was still moving at its last report: how long its ride takes from where that pace has brought
        // it by now, on the timetable's own times (KavLive.spotEstimate), which aged() holds to what is sure
        // (heldEstimate). Null when the bus stood still or its route or trip can't be found, so the plain stale rule
        // (estimateFrom) holds for it.
        private fun spotEstimateOf(a: Arrival, now: Long): Long? {
            if (!a.hasLocation || a.speed <= 2 || a.firstUtc <= 0) return null
            val route = KavLive.routeOf(a.vehicleId) ?: return null
            return KavLive.spotEstimate(
                uk.noammm.kav.Loaded.net, stop(a.stopId), line(a.lineId)?.number.orEmpty(), a, now,
                KavLive.shapeNow(route),
            )
        }

        // The live time for the ride at the rider's stop. A line's last stop may have none.
        fun alightLiveAt(ride: Leg): Long? = live[ArrivalKey(ride.toStop, ride.tripId)]?.rtUtc?.takeIf { it > 0 }

        // When the ride gets to the rider's stop: the live time, or the plan moved by how far the ride runs from it. On a later
        // train than the plan's it's that one's: the missed one's had the rider there while still on the way.
        fun alightAt(ride: Leg): Long {
            val later = uk.noammm.kav.laterTrain(ride)
            return (if (later == null) alightLiveAt(ride) else live[ArrivalKey(ride.toStop, later.trip)]?.rtUtc?.takeIf { it > 0 }) ?: (ride.arr + lateBy(ride))
        }

        fun lateBy(ride: Leg): Long = uk.noammm.kav.laterTrain(ride)?.late ?: delays[ride.tripId] ?: 0L

        // Each bus once, the ride's own first: two rides of a line from the stop can both be found to take one bus.
        fun liveFor(ride: Leg): List<Arrival> = live.values.filter { a ->
            a.stopId == ride.fromStop && a.lineId == ride.lineId &&
                patterns[a.patternId]?.contains(ride.toStop) == true
        }.sortedBy { if (it.tripId == ride.tripId) 0 else 1 }.distinctBy { it.vehicleId.ifEmpty { it.tripId.toString() } }
            .sortedBy { it.departure().timeUtc }

        // The live platform; else the railway's own, as last asked while the trip is open (RailPlatforms: the operator's
        // word now, over a platform a plan made earlier); else the one the plan gives this very train, which plans can
        // name well ahead (a live time without a platform mustn't hide it); else the last one it had live; else a bus
        // station's from the timetable.
        fun platform(ride: Leg, wait: Leg? = null): String =
            arrival(ride)?.platform?.ifBlank { null }
                ?: departures(ride, wait).firstOrNull { it.tripId == ride.tripId && it.platform.isNotBlank() }?.platform
                ?: wait?.options?.firstOrNull { it.lineId == ride.lineId }?.nextDeps
                    ?.firstOrNull { it.tripId == ride.tripId && it.platform.isNotBlank() }?.platform
                ?: KavLive.platformSeen(ride)
                ?: railPlatforms(ride)?.from?.ifBlank { null }
                ?: ride.platform.ifBlank { null }
                ?: plannedPlatform(ride, ride.fromStop)

        // The platform a train stops at where the rider gets off it, once the live times there have it, else as the
        // railway has it, else as the plan does.
        fun alightPlatform(ride: Leg): String =
            live[ArrivalKey(ride.toStop, ride.tripId)]?.platform?.ifBlank { null }
                ?: railPlatforms(ride)?.to?.ifBlank { null }
                ?: ride.toPlatform

        // The railway's own platforms for a train, once asked (RailPlatforms).
        private fun railPlatforms(ride: Leg): RailPlatforms.Platforms? {
            if (!isTrain(ride)) return null
            val from = stop(ride.fromStop)?.ministryCode()?.let(IsraelRail::stationOf) ?: return null
            val to = stop(ride.toStop)?.ministryCode()?.let(IsraelRail::stationOf) ?: return null
            return RailPlatforms.of(from, to, ride.dep)
        }

        // A train whose platforms the railway can be asked for, by its two stations and when it leaves (RailPlatforms):
        // asked as the trip opens, and again while it is open as the train's departure comes nearer.
        fun railAsk(ride: Leg): RailPlatforms.Ask? {
            if (!isTrain(ride)) return null
            val from = stop(ride.fromStop)?.ministryCode()?.let(IsraelRail::stationOf) ?: return null
            val to = stop(ride.toStop)?.ministryCode()?.let(IsraelRail::stationOf) ?: return null
            return RailPlatforms.Ask(from, to, ride.dep, ride.shortName.ifBlank { line(ride.lineId)?.number.orEmpty() })
        }

        // The trains whose platforms are worth keeping current now: the one under way or still to come, whose boarding is
        // inside the next KEEP_AHEAD_S, at most KEEP_MAX of them, in the trip's order.
        fun trainsToKeep(rides: List<Leg>, now: Long): List<RailPlatforms.Ask> =
            rides.filter { it.arr + 300 >= now && it.dep - KEEP_AHEAD_S <= now }.take(KEEP_MAX).mapNotNull(::railAsk)

        // A bus station's platform from the timetable, which numbers them. A train's comes only with its live times.
        private fun plannedPlatform(ride: Leg, stopId: Int): String {
            if (isTrain(ride)) return ""
            val code = stop(stopId)?.ministryCode()?.takeIf { it > 0 } ?: return ""
            val number = ride.shortName.ifBlank { line(ride.lineId)?.number.orEmpty() }.trim().ifEmpty { return "" }
            return uk.noammm.kav.Loaded.net?.platformOf(code, number, KavLive.secondOfDay(ride.dep)).orEmpty()
        }

        fun isTrain(ride: Leg): Boolean = routeType(line(ride.lineId)?.agencyId ?: -1) == 2

        // When a train leaves the rider's station: its live time there, else the plan's moved by its delay. Never before
        // the plan's time: a train doesn't leave early, and its live time is when it comes in.
        fun trainLeaves(ride: Leg): Long = maxOf(ride.dep,
            live[ArrivalKey(ride.fromStop, ride.tripId)]?.rtUtc?.takeIf { it > 0 } ?: (ride.dep + (delays[ride.tripId] ?: 0L)))

        // Whether the ride is a train that hasn't surely left the rider's station yet.
        fun trainMayStand(ride: Leg, now: Long): Boolean = isTrain(ride) && now <= trainLeaves(ride) + TRAIN_LEFT_S

        // Whether a departure of the ride's line can still be waited for at the stop.
        fun stillDue(ride: Leg, d: Departure, now: Long): Boolean = d.timeUtc >= now - 60 || d.tripId == ride.tripId && trainMayStand(ride, now)

        // A route card's departures: every way of taking its first ride (its line and the others from the same stop to
        // the same stop), each line's from where the ride's own start. asked: the time a search leaving at a time was
        // for, and no bus before its minute is listed, another line's first one neither (the plan's lists start there
        // too); 0 leaving now. reach: when the rider gets to the stop, from the walk before it; no bus leaving before
        // then is listed, so the card never offers one the route can't catch (0: not known, all from now).
        fun cardDepartures(ride: Leg, wait: Leg?, now: Long = System.currentTimeMillis() / 1000, asked: Long = 0, reach: Long = 0): List<Departure> {
            val since = maxOf(if (ride.dep - now <= 3600) now - 60 else ride.dep - 10 * 60, asked - 60, reach - 30)
            return boardingOptions(ride, wait).flatMap { (option, boarding) -> departures(option, boarding, now, since) }
                .filter { it.tripId == ride.tripId || it.timeUtc >= maxOf(asked - 60, reach - 30) }
        }

        // On a trip a line's departures count from now by when the rider is at the stop: one whose own bus is over an hour off had
        // its live one, five minutes away, on no card.
        fun tripDepartures(ride: Leg, wait: Leg?, now: Long = System.currentTimeMillis() / 1000): List<Departure> = listed(ride, wait, now, null, true)

        fun departures(ride: Leg, wait: Leg?, now: Long = System.currentTimeMillis() / 1000, since: Long? = null): List<Departure> = listed(ride, wait, now, since, false)

        private fun listed(ride: Leg, wait: Leg?, now: Long, since: Long?, onTrip: Boolean): List<Departure> {
            // A bus its own fresh report puts well past the stop, on the ride's road and going its way, has left it,
            // whatever time the stop still has for it: it isn't listed, nor its trip's planned time. Its report can come
            // after a silence, the bus having gone by unseen or by another street (a 32א on 15 Dec 2026 showed "now" at
            // a stop it was already past). Not a train: its place is where its times put it, not a report of its own, and
            // runs on from a station while the train may still stand there.
            val gone = if (isTrain(ride)) emptySet<Long>() else liveFor(ride).filter { passedStop(it, ride, now) }.mapTo(HashSet()) { it.tripId }
                .apply { left.forEach { if (it.stopId == ride.fromStop) add(it.tripId) } }
            fun out(list: List<Departure>) = if (gone.isEmpty()) list else list.filter { it.tripId !in gone }
            val boarding = wait?.options?.firstOrNull { it.lineId == ride.lineId }
            // A planner's own live times, the ride's and its line's others, age as a bus's report does (aged()): past
            // that, their times stay, not as live.
            fun aged(d: Departure) =
                if (d.givenUtc > 0 && d.rtUtc > 0 && now - d.givenUtc > STALE_LIVE_S) d.copy(rtUtc = 0, statisticalUtc = d.rtUtc) else d
            val future = boarding?.nextDeps.orEmpty().filter { it.tripId != 0L }.map(::aged)
            // A trip's train its station's board no longer has, which is as it comes in, keeps its delay (trainLeaves).
            val standing = since == null && isTrain(ride) && live[ArrivalKey(ride.fromStop, ride.tripId)] == null
            val selected = aged(future.firstOrNull { it.tripId == ride.tripId }
                ?: ride.nextDeps.firstOrNull()
                ?: boarding?.nextDeps?.firstOrNull { it.tripId == 0L }?.copy(tripId = ride.tripId)
                ?: Departure(ride.tripId, ride.dep))
                .let { if (standing && it.tripId == ride.tripId && it.timeUtc < trainLeaves(ride)) it.copy(rtUtc = 0, statisticalUtc = trainLeaves(ride)) else it }
            val alert = boarding?.alertCategory ?: 0
            // A bus its live record says is canceled for the stop (status 3) is shown so, though
            // the plan still has it coming.
            val planned = (listOf(selected.copy(alert = alert)) + future.filter { it.tripId != ride.tripId })
                .distinctBy { it.tripId to if (it.tripId == 0L) it.timeUtc else 0L }
                .map { d -> if (d.tripId != 0L && live[ArrivalKey(ride.fromStop, d.tripId)]?.status == 3) d.copy(status = 3) else d }
            // Live arrivals cover the next hour or so. For a trip leaving within it they count from now, catchable or
            // not; one planned later keeps the buses from shortly before its own, and past
            // what they cover its own times. A card's other lines start where its ride's own do (since).
            val mine = { d: Departure -> selected.tripId != 0L && d.tripId == selected.tripId }
            val from = since ?: if (selected.timeUtc - now <= 3600 || onTrip && boarding != null && boarding.dep - now <= 3600) now - 60 else selected.timeUtc - 10 * 60
            val arrivals = liveFor(ride).filter { a -> a.departure(alert).let { mine(it) || it.timeUtc >= from } }
            val current = arrivals.map { it.departure(alert) }
            // Each train run is a route of its own in the ministry's timetable, so the live times are the train's own
            // and those of the plan's other trains found on the board: the rest of its line's trains before and after
            // it come from the plan, the train's own too once it has left. On a trip it stays while it may still stand at
            // the station (TRAIN_LEFT_S).
            if (isTrain(ride) && current.isNotEmpty()) {
                val known = current.map { it.tripId }.toSet()
                return out((current + planned.filter {
                    it.tripId !in known && (it.timeUtc >= from || standing && mine(it) && trainMayStand(ride, now))
                }).sortedBy { it.timeUtc })
            }
            if (current.any { mine(it) || it.timeUtc >= selected.timeUtc }) {
                // Past what the stop's live times cover, the plan's own later ones, and those Kav lost touch with. Kav's own
                // timetable rows on a stop's board, no bus in their key, cover nothing: beside them come the plan's, but one
                // at the same time as a row, both being Kav's planner's.
                val known = current.map { it.tripId }.toSet()
                val covered = arrivals.filter { !it.vehicleId.endsWith("_") }.maxOfOrNull { it.departure(alert).timeUtc }
                    ?.let { maxOf(now + LIVE_AHEAD_S, it) }
                val times = current.map { it.timeUtc }
                return out((current + planned.filter { p ->
                    p.tripId !in known && times.none { kotlin.math.abs(it - p.timeUtc) <= 60 } &&
                        (if (covered != null && ArrivalKey(ride.fromStop, p.tripId) !in lost) p.timeUtc > covered else mine(p) || p.timeUtc >= from)
                }).sortedBy { it.timeUtc })
            }
            // A line's departures before its ride's stay off for a ride over an hour away: a later route's list starts
            // from its own. The live ones there are all leave before it: they come beside the plan's.
            return out((current + planned.filter { p -> (mine(p) || p.timeUtc >= from) && current.none { it.tripId == p.tripId || kotlin.math.abs(it.timeUtc - p.timeUtc) <= 60 } })
                .sortedBy { it.timeUtc })
        }

        // Whether the ride's own bus is off its stop's board while later ones of its line are on it: it has left, before the
        // plan's time too, and the wait card lists only the others. Nothing is known without a board, and a bus the board
        // doesn't reach yet is listed from the plan.
        fun offBoard(ride: Leg, wait: Leg?, now: Long): Boolean =
            ride.tripId != 0L && tripDepartures(ride, wait, now).let { all -> all.isNotEmpty() && all.none { it.tripId == ride.tripId } }

        fun line(id: Int): LineInfo? = lines[id]
        fun stop(id: Int): StopInfo? = stops[id]
        // As shown (StopNames).
        fun stopName(id: Int): String? = stops[id]?.shown()
        fun routeType(agencyId: Int): Int = routeTypes[agencyId] ?: 3
        fun agencyName(agencyId: Int): String? = uk.noammm.kav.ext.RefTable.label(agencyId) ?: KavPlan.agencyName(agencyId)

    }

    // Whether a bus has left the ride's stop behind: a report under a minute and a half old (live, not yet estimated) puts
    // it on the ride's road, PASSED_M along it from the stop, and going the road's way where its heading is known.
    internal fun passedStop(a: Arrival, ride: Leg, now: Long): Boolean {
        val road = ride.shape
        if (!a.hasLocation || a.vehicleStatus == 3 || road.size < 2 || now - a.sampleUtc >= KavLive.FRESH_S) return false
        if (uk.noammm.kav.ui.distanceToPath(a.lat, a.lon, road) > 40.0) return false
        val along = uk.noammm.kav.ui.alongPath(a.lat, a.lon, road)
        if (along < PASSED_M) return false
        if (a.bearing < 0) return true
        val way = uk.noammm.kav.ui.bearingAt(road, along) ?: return true
        val off = kotlin.math.abs(((a.bearing - way) % 360f + 540f) % 360f - 180f)
        return off < 90f
    }

    private const val PASSED_M = 200.0

    // How long before its live time a bus gone from its stop's live times can have left: they come a minute old or so.
    internal const val LEFT_AHEAD_S = 90L

    // A train has surely left its station this long after the time it has there. That time is when it comes in, by the
    // ministry's lists, and is often a few minutes short: by the ministry's positions of 1,500 stops in December 2026,
    // trains left more than 2 minutes after it at 4 stops in 10, more than 5 minutes after it at 3 in 100.
    internal const val TRAIN_LEFT_S = 300L

    // How long before its boarding a train's platform is kept current while its trip is open, and how many trains at
    // once: a two-train journey has both, and a third would only be asked about again and again long before it leaves.
    private const val KEEP_AHEAD_S = 90 * 60L
    private const val KEEP_MAX = 2

    // How far each ride runs from the plan: the live time at the stop where the rider gets off, else where they
    // board. Against the plan, not the timetable: the plan already counts the delay expected when it was planned.
    internal fun delaysOf(list: List<Itinerary>, live: Map<ArrivalKey, Arrival>): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        for (i in list) for (leg in i.legs) for (ride in leg.options) {
            if (ride.kind != LegKind.RIDE || ride.tripId == 0L) continue
            val off = live[ArrivalKey(ride.toStop, ride.tripId)]?.rtUtc?.takeIf { it > 0 }?.let { it - ride.arr }
            val on = live[ArrivalKey(ride.fromStop, ride.tripId)]?.rtUtc?.takeIf { it > 0 }?.let { it - ride.dep }
            (off ?: on)?.let { out[ride.tripId] = it }
        }
        return out
    }

    // How old a vehicle's report can be for its time to stay live when a refresh fails.
    const val STALE_LIVE_S = 120L

    // How long a report older than that still gives an estimate.
    const val ESTIMATE_S = 600L

    // The time of a bus whose last report is old: its last live time, pushed back by the stretch since when it was
    // standing (2 km/h or less) at that report, as its ride can't have gone on meanwhile. One already past stays past:
    // shown as due now, a bus that has likely gone would look as if it were coming.
    fun estimateFrom(a: Arrival, now: Long): Long {
        val age = now - a.sampleUtc
        val slip = if (a.speed in 0..2) maxOf(0L, age - 60) else 0L
        return a.rtUtc + slip
    }

    // A moving bus's estimate by its last place (KavLive.spotEstimate), held to what is sure. Never earlier than its last
    // live time: its speed at one moment says little about minutes of road with stops and lights on it, its place can be
    // read onto the wrong stretch of a road its route takes twice, and a bus shown as arriving while it is still far is one
    // a rider gives up on. Never later than a bus that stood still all the while would be (estimateFrom).
    fun heldEstimate(a: Arrival, now: Long, spot: Long): Long =
        spot.coerceIn(a.rtUtc, a.rtUtc + maxOf(0L, now - a.sampleUtc - 60))

    // How far ahead a stop's live times go: Kav's server asks the ministry for its next hour and a half.
    const val LIVE_AHEAD_S = 5400L
}
