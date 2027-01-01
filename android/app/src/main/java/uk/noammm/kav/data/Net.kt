package uk.noammm.kav.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

// The language stops', stations', towns' and lines' ends' names are shown in, a setting of its own that changes nothing
// else (Settings, Language and time): English where the timetable has a name's English one (the ministry's), else the
// Hebrew. Kav keeps working in the ministry's Hebrew names, which its server matches on, and changes them only where a
// name is shown.
object StopNames {
    var english by mutableStateOf(false)

    // An added language picked for them (Arabic, Russian), and its names over those: null with none picked, or while they
    // aren't on the phone yet.
    var wanted by mutableStateOf<NameLanguage?>(null)
    var added by mutableStateOf<AddedNames?>(null)

    // What names are in now, for a key of what's made from them.
    val said: Any get() = added ?: english
}

// A name as shown, for a name from the timetable, Kav's server or a stop Kav keeps.
fun shownName(name: String): String = uk.noammm.kav.Loaded.net?.shown(name) ?: name

class Net private constructor() {

    lateinit var name: Array<String>; private set
    lateinit var lat: DoubleArray; private set
    lateinit var lon: DoubleArray; private set
    lateinit var code: IntArray; private set
    lateinit var cityOf: IntArray; private set
    lateinit var city: Array<String>; private set
    // A stop's platform (רציף) where the ministry numbers one, else blank: a bus station's platforms are stops of their
    // own that share its code.
    lateinit var platform: Array<String>; private set
    // Each stop's and town's English name, blank where the ministry has none; empty arrays in bundles without an "en" section.
    var nameEn: Array<String> = emptyArray(); private set
    var cityEn: Array<String> = emptyArray(); private set
    // The names lines end at that are no stop's (the ministry's long names give some another way), in English.
    private var moreEn: Map<String, String> = emptyMap()

    lateinit var rShort: Array<String>; private set
    lateinit var rLong: Array<String>; private set
    lateinit var rType: IntArray; private set
    lateinit var rAgency: IntArray; private set

    lateinit var agency: Array<String>; private set

    lateinit var tripRoute: IntArray; private set
    lateinit var tripStart: IntArray; private set
    // Bit 0 is Sunday.
    lateinit var tripDays: IntArray; private set

    // The week's trips repeat: its 6.8 million stop times are some 7,000 runs, each the stops in order with their times
    // from its start, over and over. Each run is held once (runStop and runDep, from runAt[r] until runAt[r + 1]), and a
    // trip is its run and when it starts: a tenth of the memory, and little to go through at start.
    private lateinit var tripRun: IntArray
    private lateinit var tripFrom: IntArray
    private lateinit var runAt: IntArray
    private lateinit var runStop: IntArray
    private lateinit var runDep: IntArray
    // Where the run's trips take no one on (NO_BOARDING) or let no one off (NO_ALIGHTING), as the timetable's "only"
    // section marks them: a trip marked is of a run of its own. Empty where a timetable has no such section, and every
    // stop is for both.
    private var runOnly = ByteArray(0)
    // The trip that has stop time i * NEAR: where tripOf starts looking.
    private lateinit var nearTrip: IntArray

    // The stop and the departure of each stop time, which count from the first trip's first to the last one's last.
    val stStop = StopOfTime()
    val stDep = DepartureOfTime()

    inner class StopOfTime {
        val size: Int get() = tripStart[tripRoute.size]
        operator fun get(i: Int): Int = runStop[place(i)]
    }

    inner class DepartureOfTime {
        val size: Int get() = tripStart[tripRoute.size]
        val indices: IntRange get() = 0 until size
        operator fun get(i: Int): Int { val t = tripOf(i); return tripFrom[t] + runDep[runAt[tripRun[t]] + i - tripStart[t]] }
    }

    // Where a stop time is in runStop, runDep and runOnly.
    private fun place(i: Int): Int { val t = tripOf(i); return runAt[tripRun[t]] + i - tripStart[t] }

    // Each stop's departures: dConn[dStart[s] until dStart[s + 1]] are its stop times that aren't their trip's last and
    // take riders on, as indexes into stStop and stDep, by departure and at the same second by that index. A stop's are
    // put in order when they're first asked for.
    lateinit var dStart: IntArray; private set
    val dConn = Departures()

    // A stop's places in the runs, callsAt[callStart[s] until callStart[s + 1]], and each run's trips,
    // runTrips[runTripStart[r] until runTripStart[r + 1]].
    private lateinit var callStart: IntArray
    private lateinit var callsAt: IntArray
    private lateinit var runTripStart: IntArray
    private lateinit var runTrips: IntArray

    inner class Departures {
        private inner class Of(val stop: Int, val from: Int, val list: IntArray)

        // The last stop asked about, and those asked about lately, one for each place in the table.
        @Volatile private var last: Of? = null
        private val lately = java.util.concurrent.atomic.AtomicReferenceArray<Of>(LATELY)

        val size: Int get() = dStart[nStops]

        operator fun get(i: Int): Int {
            val of = last?.takeIf { i >= it.from && i - it.from < it.list.size } ?: find(i)
            return of.list[i - of.from]
        }

        private fun find(i: Int): Of {
            if (i !in 0 until size) throw IndexOutOfBoundsException("departure $i of $size")
            var lo = 0; var hi = nStops - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (dStart[mid] <= i) lo = mid else hi = mid - 1
            }
            val of = lately[lo % LATELY]?.takeIf { it.stop == lo } ?: Of(lo, dStart[lo], ordered(lo)).also { lately[lo % LATELY] = it }
            last = of
            return of
        }

        // A departure above its stop time: in order as numbers, they're in order by departure, then by stop time.
        private fun ordered(s: Int): IntArray {
            val keys = LongArray(dStart[s + 1] - dStart[s])
            var n = 0
            for (c in callStart[s] until callStart[s + 1]) {
                val k = callsAt[c]
                val r = runOf(k)
                for (i in runTripStart[r] until runTripStart[r + 1]) {
                    val t = runTrips[i]
                    keys[n++] = ((tripFrom[t] + runDep[k]).toLong() shl 32) or (tripStart[t] + k - runAt[r]).toLong()
                }
            }
            keys.sort()
            return IntArray(n) { keys[it].toInt() }
        }

        private fun runOf(k: Int): Int = java.util.Arrays.binarySearch(runAt, k).let { if (it >= 0) it else -it - 2 }
    }

    // Each stop's name and town as search reads them, and in English: found by its English name too, whichever the rider reads.
    val hay: Array<String> by lazy { Array(nStops) { nameAndTown(name[it], city.getOrElse(townFor[it]) { "" }) } }
    val hayEn: Array<String> by lazy {
        if (nameEn.isEmpty()) emptyArray()
        else Array(nStops) { s -> nameAndTown(nameEn[s].ifEmpty { shown(name[s].substringBefore('/'), true) }, cityEn.getOrElse(townFor[s]) { "" }) + RAIL_NAMES[code[s]]?.let { "\n" + searched(it) }.orEmpty() }
    }

    // The town a stop is searched by: its own, or the nearest stop's where the timetable has none, as for every train station.
    internal val townFor: IntArray by lazy {
        fun named(s: Int) = cityOf(s).isNotBlank()
        IntArray(nStops) { s ->
            if (named(s)) return@IntArray cityOf[s]
            var at = s; var near = Double.MAX_VALUE
            for (o in 0 until nStops) {
                val north = lat[o] - lat[s]; val east = (lon[o] - lon[s]) * 0.85
                val d = north * north + east * east
                if (d < near && named(o)) { near = d; at = o }
            }
            cityOf[at]
        }
    }

    val nStops get() = lat.size
    val nRoutes get() = rShort.size

    fun cityOf(s: Int): String = city.getOrElse(cityOf[s]) { "" }

    // A stop's and its town's names as shown (StopNames).
    fun stopName(s: Int): String = StopNames.added?.of(name[s]) ?: name[s].let { if (StopNames.english) nameEn.getOrNull(s)?.ifEmpty { null } ?: it else it }
    fun cityName(s: Int): String =
        StopNames.added?.of(cityOf(s)) ?: cityOf(s).let { if (StopNames.english) cityEn.getOrNull(cityOf[s])?.ifEmpty { null } ?: it else it }

    // Any name the timetable has, a stop's, a town's or a line's end, as shown: the ministry's Hebrew (Kav's server, a
    // stop Kav kept) in English, or an English one, when Kav is in English, back in Hebrew. Others stay as they are.
    // inEnglish: in English or Hebrew whatever Kav shows, for what's in those two only (a shared trip's page).
    fun shown(name: String, inEnglish: Boolean? = null): String {
        val key = name.trim()
        if (key.isEmpty()) return name
        val added = StopNames.added
        val back = added?.hebrewOf(key)
        if (added != null && inEnglish == null) {
            if (back != null) return name
            (added.of(key) ?: hebrew[key]?.let(added::of))?.let { return it }
        }
        return (if (inEnglish ?: StopNames.english) english[back ?: key] else hebrew[back ?: key]) ?: back ?: name
    }

    private val english: Map<String, String> by lazy {
        val m = HashMap<String, String>(nameEn.size + cityEn.size + moreEn.size)
        for (i in nameEn.indices) if (nameEn[i].isNotEmpty()) m.putIfAbsent(name[i], nameEn[i])
        for (i in cityEn.indices) if (cityEn[i].isNotEmpty()) m.putIfAbsent(city[i], cityEn[i])
        for ((he, en) in moreEn) m.putIfAbsent(he, en)
        m
    }

    private val hebrew: Map<String, String> by lazy { HashMap<String, String>().apply { for ((he, en) in english) putIfAbsent(en, he) } }
    fun agencyOf(r: Int): String = agency.getOrElse(rAgency.getOrElse(r) { -1 }) { "" }
    fun tripLast(t: Int): Int = stStop[tripStart[t + 1] - 1]

    // Whether the trip takes riders on at that stop time, and whether it lets them off there, as the timetable marks
    // it. A trip's last stop has no mark for taking no one on: no trip does.
    fun takesOn(stopTime: Int): Boolean = runOnly.isEmpty() || runOnly[place(stopTime)].toInt() and NO_BOARDING == 0
    fun letsOff(stopTime: Int): Boolean = runOnly.isEmpty() || runOnly[place(stopTime)].toInt() and NO_ALIGHTING == 0

    // Whether a line of that number calls at the stop only to let riders off: it leaves there with no one new.
    fun onlyLetsOff(stop: Int, number: String): Boolean =
        lettingOff[stop]?.any { rShort[it] == number } == true &&
            (dStart[stop] until dStart[stop + 1]).none { rShort[tripRoute[tripOf(dConn[it])]] == number }

    // What a line's trips say of each stop of one of its ways (routes: the line's; stops: the way's, in order): 1 where
    // none of them takes riders on, 2 where none lets them off, 3 where neither, 0 at a stop like any other.
    fun onlyAt(routes: Set<Int>, stops: List<Int>): IntArray {
        val out = IntArray(stops.size)
        if (runOnly.isEmpty()) return out
        val places = HashMap<Int, MutableList<Int>>()
        stops.forEachIndexed { i, s -> places.getOrPut(s) { ArrayList(1) }.add(i) }
        val called = BooleanArray(stops.size); val on = BooleanArray(stops.size); val off = BooleanArray(stops.size)
        for (t in tripsOf(routes)) {
            for (k in tripStart[t] until tripStart[t + 1]) for (i in places[stStop[k]] ?: continue) {
                called[i] = true
                if (takesOn(k)) on[i] = true
                if (letsOff(k)) off[i] = true
            }
        }
        for (i in out.indices) if (called[i]) out[i] = (if (on[i]) 0 else NO_BOARDING) or (if (off[i]) 0 else NO_ALIGHTING)
        return out
    }

    // A stop's name as an end of a line (Lines' terminusKey): before any '/', its dashes and spaces set straight. Kept
    // by stop, as the list of lines asks for the same few thousand again and again.
    private val endKeys by lazy { arrayOfNulls<String>(nStops) }
    fun endKey(stop: Int): String = endKeys[stop] ?: endName(name[stop]).also { endKeys[stop] = it }

    // The trips of a line's routes, in the timetable's order, without going through the week's every trip.
    fun tripsOf(route: Int): IntArray =
        if (route !in 0 until nRoutes) IntArray(0) else byRoute.copyOfRange(routeStart[route], routeStart[route + 1])
    fun tripsOf(routes: Collection<Int>): IntArray {
        routes.singleOrNull()?.let { return tripsOf(it) }
        val each = routes.map { tripsOf(it) }
        val out = IntArray(each.sumOf { it.size })
        var at = 0
        for (trips in each) { trips.copyInto(out, at); at += trips.size }
        return out.apply { sort() }
    }

    // byRoute[routeStart[r] until routeStart[r + 1]] are a route's trips.
    private val routeStart: IntArray by lazy {
        IntArray(nRoutes + 1).also { n ->
            for (r in tripRoute) n[r + 1]++
            for (r in 0 until nRoutes) n[r + 1] += n[r]
        }
    }
    private val byRoute: IntArray by lazy {
        val fill = routeStart.copyOf()
        IntArray(tripRoute.size).also { for (t in tripRoute.indices) it[fill[tripRoute[t]]++] = t }
    }

    // Each stop's routes that have a trip taking no one on there.
    private val lettingOff: Map<Int, IntArray> by lazy {
        val found = HashMap<Int, HashSet<Int>>()
        if (runOnly.isNotEmpty()) for (r in 0 until runAt.size - 1) for (k in runAt[r] until runAt[r + 1]) {
            if (runOnly[k].toInt() and NO_BOARDING == 0) continue
            for (i in runTripStart[r] until runTripStart[r + 1]) found.getOrPut(runStop[k]) { HashSet() }.add(tripRoute[runTrips[i]])
        }
        found.mapValues { it.value.toIntArray() }
    }
    // Whether two trips call at the same stops with the same times between them (their run).
    fun sameRun(a: Int, b: Int): Boolean = tripRun[a] == tripRun[b]
    fun runsOn(t: Int, day: Int): Boolean = tripDays[t] and (1 shl day) != 0

    fun tripOf(stopTime: Int): Int {
        if (stopTime < 0) return 0
        val last = tripRoute.size - 1
        if (stopTime >= tripStart[last + 1]) return last
        var t = nearTrip[stopTime / NEAR]
        while (tripStart[t + 1] <= stopTime) t++
        return t
    }

    // The platform a line leaves a bus station from, at about that second of the day: the only one the timetable has it
    // leave from there, else the one of its departure nearest that time, within five minutes. Blank when it can't tell.
    fun platformOf(code: Int, number: String, second: Int): String {
        val stops = platformStops[code] ?: return ""
        // Screens ask on every redraw; a big station has thousands of departures to go through.
        val key = "$code/$number/$second"
        synchronized(platformsFound) { platformsFound[key] }?.let { return it }
        val seen = HashSet<String>()
        var nearest = ""
        var gap = Int.MAX_VALUE
        for (s in stops) for (i in dStart[s] until dStart[s + 1]) {
            val st = dConn[i]
            if (rShort[tripRoute[tripOf(st)]] != number) continue
            seen.add(platform[s])
            val off = Math.abs(Math.floorMod(stDep[st] - second + 43_200, 86_400) - 43_200)
            if (off < gap) { gap = off; nearest = platform[s] }
        }
        val found = when {
            seen.size == 1 -> seen.first()
            gap <= 300 -> nearest
            else -> ""
        }
        synchronized(platformsFound) { platformsFound[key] = found }
        return found
    }

    private val platformsFound = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 256
    }

    private val platformStops: Map<Int, IntArray> by lazy {
        val byCode = HashMap<Int, MutableList<Int>>()
        for (s in 0 until nStops) if (platform[s].isNotEmpty() && code[s] > 0) byCode.getOrPut(code[s]) { ArrayList() }.add(s)
        byCode.mapValues { it.value.toIntArray() }
    }

    // The stops with that code, in the timetable's order: a station's platforms are stops of their own that share it.
    fun stopsWith(code: Int): List<Int> {
        val key = code.toLong() shl 32
        var i = byCode.binarySearch(key).let { if (it < 0) -it - 1 else it }
        val out = ArrayList<Int>()
        while (i < byCode.size && byCode[i] - key < nStops) out += (byCode[i++] - key).toInt()
        return out
    }

    // Every stop after its code, in order: the code above, the stop below.
    private val byCode: LongArray by lazy { LongArray(nStops) { (code[it].toLong() shl 32) + it }.apply { sort() } }

    // Where each town or city is, as the average of its stops.
    val cityCentre: Array<Pair<Double, Double>?> by lazy {
        val sumLat = DoubleArray(city.size); val sumLon = DoubleArray(city.size); val count = IntArray(city.size)
        for (s in 0 until nStops) {
            val c = cityOf[s]
            if (c !in city.indices || city[c].isBlank()) continue
            sumLat[c] += lat[s]; sumLon[c] += lon[s]; count[c]++
        }
        Array(city.size) { c -> if (count[c] == 0) null else sumLat[c] / count[c] to sumLon[c] / count[c] }
    }

    val stopWords: Array<String> by lazy {
        Array(nStops) {
            val named = name[it] + nameEn.getOrNull(it)?.takeIf { e -> e.isNotEmpty() }?.let { e -> " $e" }.orEmpty()
            spacedWords(quoteless(if (code[it] > 0) named + " " + code[it] else named))
        }
    }
    // What a line is searched by (searchRoutes): its number, its names with what riders type for the weekend lines, and the
    // first line of the same number and name, which stands for the others.
    internal val routeNumber: Array<String> by lazy { Array(nRoutes) { rShort[it].lowercase() } }
    internal val routeWords: Array<String> by lazy {
        Array(nRoutes) { r ->
            val aliases = when (agencyOf(r)) {
                NAIM_NAME -> NAIM_WORDS
                "סבבוס" -> "sababus " + sababusColors[rShort[r]].orEmpty()
                else -> ""
            }
            searched(rShort[r] + " " + rLong[r] + " " + aliases)
        }
    }
    // Each route's first and last stop, two a route, as its row in Lines has them (lineEndpoints); -1 with no trips.
    internal val routeEnds: IntArray by lazy {
        IntArray(2 * nRoutes) { -1 }.also { for (r in 0 until nRoutes) representativeTrip(r).let { t -> if (t >= 0) { it[2 * r] = stStop[tripStart[t]]; it[2 * r + 1] = tripLast(t) } } }
    }
    internal val routeSame: IntArray by lazy {
        val first = HashMap<String, Int>(nRoutes * 2)
        IntArray(nRoutes) { first.getOrPut(rShort[it] + "\u0000" + rLong[it]) { it } }
    }
    val stopType: IntArray by lazy {
        val out = IntArray(nStops) { -1 }
        val run = IntArray(runAt.size - 1) { -1 }
        for (t in tripRoute.indices) {
            val type = rType[tripRoute[t]]; val r = tripRun[t]
            if (run[r] < 0 || type < run[r]) run[r] = type
        }
        for (r in run.indices) if (run[r] >= 0) for (k in runAt[r] until runAt[r + 1]) {
            val s = runStop[k]
            if (out[s] < 0 || run[r] < out[s]) out[s] = run[r]
        }
        out
    }

    private lateinit var b: ByteArray
    private var p = 0
    // The bundle still being unpacked into b beside the reading of it (Unpacking), and how far b is known to be filled:
    // reading waits there for more. All of it, with nothing unpacking.
    private var unpacking: Unpacking? = null
    private var filled = Int.MAX_VALUE

    private fun await(upTo: Int) {
        val u = unpacking ?: return
        filled = u.await(upTo)
    }

    private fun vi(): Int {
        if (p + 5 > filled) await(p + 5)
        var sh = 0; var r = 0; var x: Int
        do {
            x = b[p++].toInt() and 0xFF
            r = r or ((x and 0x7f) shl sh)
            sh += 7
        } while (x and 0x80 != 0)
        return (r ushr 1) xor -(r and 1)
    }

    private fun vs(): String {
        val n = vi()
        if (p + n > filled) await(p + n)
        val s = String(b, p, n, StandardCharsets.UTF_8)
        p += n
        return s
    }

    private fun parse(buf: ByteArray, from: Unpacking? = null) {
        b = buf; p = 0
        unpacking = from; filled = if (from == null) Int.MAX_VALUE else 0
        await(4)
        val magic = String(b, 0, 4, StandardCharsets.US_ASCII)
        if (magic != "KAV6") throw IllegalArgumentException("bad bundle: $magic")
        p = 4

        val nS = vi(); val nR = vi(); val nT = vi(); val nC = vi()
        vi() // how many stop times there are
        agency = Array(vi()) { vs() }

        city = Array(nC) { vs() }

        name = Array(nS) { "" }
        lat = DoubleArray(nS); lon = DoubleArray(nS)
        code = IntArray(nS); cityOf = IntArray(nS)
        var la = 0L; var lo = 0L
        for (i in 0 until nS) {
            la += vi(); lo += vi()
            lat[i] = la / 1e5; lon[i] = lo / 1e5
            code[i] = vi(); cityOf[i] = vi(); name[i] = vs()
        }

        rShort = Array(nR) { "" }; rLong = Array(nR) { "" }; rType = IntArray(nR)
        rAgency = IntArray(nR)
        for (i in 0 until nR) {
            rShort[i] = vs(); rLong[i] = vs(); rType[i] = vi(); rAgency[i] = vi()
        }

        tripRoute = IntArray(nT); tripStart = IntArray(nT + 1)
        tripDays = IntArray(nT)
        tripRun = IntArray(nT); tripFrom = IntArray(nT)
        val runs = Runs(b)
        var k = 0
        for (t in 0 until nT) {
            tripRoute[t] = vi(); tripDays[t] = vi()
            val n = vi()
            tripFrom[t] = vi()
            tripStart[t] = k
            k += n
            // Three numbers a stop time, of five bytes each at most.
            if (p + n * 15 > filled) await(p + n * 15)
            tripRun[t] = runs.at(p, n)
            p = runs.end
        }
        tripStart[nT] = k
        runAt = runs.at.copyOf(runs.count + 1); runStop = runs.stop.copyOf(runs.size); runDep = runs.dep.copyOf(runs.size)

        platform = Array(nS) { "" }
        var s = 0
        repeat(vi()) { s += vi(); platform[s] = vs() }
        // Named sections after it, each its name and length, so one this version doesn't know is skipped.
        while (p < b.size) {
            val section = vs()
            val end = vi().let { p + it }
            if (section == "en") {
                cityEn = Array(vi()) { vs() }
                nameEn = Array(vi()) { vs() }
                moreEn = HashMap<String, String>().apply { repeat(vi()) { put(vs(), vs()) } }
                if (nameEn.size != nS || cityEn.size != nC) { nameEn = emptyArray(); cityEn = emptyArray(); moreEn = emptyMap() }
            }
            if (section == "only") readOnly(nT)
            p = end
        }

        b = ByteArray(0)
        unpacking = null; filled = Int.MAX_VALUE
    }

    // The "only" section: each way a trip is marked, as its runs of marked stops (the unmarked stops before the run,
    // its length, and its mark: 1 the trip takes no one on there, 2 it lets no one off, 3 neither), then each marked trip,
    // counted from the last one, and which way it's marked. Marks that don't fit the trips they name are all left out.
    private fun readOnly(nT: Int) {
        val ways = Array(vi()) { IntArray(vi() * 3) { vi() } }
        val marked = IntArray(vi()); val how = IntArray(marked.size)
        var t = 0
        for (m in marked.indices) {
            t += vi()
            val way = ways.getOrNull(vi().also { how[m] = it })
            if (way == null || t !in 0 until nT) return
            marked[m] = t
            var k = 0
            for (r in way.indices step 3) {
                k += way[r]
                val end = k + way[r + 1]
                if (way[r] < 0 || end < k || end > tripStart[t + 1] - tripStart[t]) return
                k = end
            }
        }
        // Marked trips move to runs of their own, after the others; the same run marked the same way is one run.
        val made = HashMap<Long, Int>()
        val of = ArrayList<IntArray>()
        val plain = runAt.size - 1
        for (m in marked.indices) {
            val old = tripRun[marked[m]]
            tripRun[marked[m]] = made.getOrPut((old.toLong() shl 32) or how[m].toLong()) { of.add(intArrayOf(old, how[m])); plain + of.size - 1 }
        }
        val at = runAt.copyOf(plain + of.size + 1)
        fun length(r: Int): Int = at[r + 1] - at[r]
        for (i in of.indices) at[plain + i + 1] = at[plain + i] + length(of[i][0])
        val size = at[plain + of.size]
        val stop = runStop.copyOf(size); val dep = runDep.copyOf(size); val only = ByteArray(size)
        for (i in of.indices) {
            val from = at[of[i][0]]; var k = at[plain + i]
            stop.copyInto(stop, k, from, from + length(plain + i)); dep.copyInto(dep, k, from, from + length(plain + i))
            only.copyInto(only, k, from, from + length(plain + i))
            val way = ways[of[i][1]]
            for (r in way.indices step 3) {
                k += way[r]
                repeat(way[r + 1]) { only[k] = (only[k].toInt() or way[r + 2]).toByte(); k++ }
            }
        }
        runAt = at; runStop = stop; runDep = dep; runOnly = only
    }

    // What's looked up in the runs: each run's trips, each stop's places in them and how many departures it has.
    private fun index() {
        val nT = tripRoute.size
        nearTrip = IntArray(tripStart[nT] / NEAR + 1)
        var t = 0
        for (i in nearTrip.indices) {
            while (t < nT - 1 && tripStart[t + 1] <= i * NEAR) t++
            nearTrip[i] = t
        }
        val nRuns = runAt.size - 1
        runTripStart = IntArray(nRuns + 1)
        for (r in tripRun) runTripStart[r + 1]++
        for (r in 0 until nRuns) runTripStart[r + 1] += runTripStart[r]
        val fill = runTripStart.copyOf()
        runTrips = IntArray(nT)
        for (i in 0 until nT) runTrips[fill[tripRun[i]]++] = i

        // Not a trip's last stop, nor one it takes no one on at.
        fun leaves(k: Int, r: Int) = k < runAt[r + 1] - 1 && (runOnly.isEmpty() || runOnly[k].toInt() and NO_BOARDING == 0)
        callStart = IntArray(nStops + 1); dStart = IntArray(nStops + 1)
        for (r in 0 until nRuns) {
            val trips = runTripStart[r + 1] - runTripStart[r]
            if (trips > 0) for (k in runAt[r] until runAt[r + 1]) if (leaves(k, r)) { callStart[runStop[k] + 1]++; dStart[runStop[k] + 1] += trips }
        }
        for (s in 0 until nStops) { callStart[s + 1] += callStart[s]; dStart[s + 1] += dStart[s] }
        val at = callStart.copyOf()
        callsAt = IntArray(callStart[nStops])
        for (r in 0 until nRuns) if (runTripStart[r + 1] > runTripStart[r])
            for (k in runAt[r] until runAt[r + 1]) if (leaves(k, r)) callsAt[at[runStop[k]]++] = k
    }

    // The week as it's held, to be read back as it is (ready) rather than unpacked and gone through at every start.
    // made: what it was made of and by, which must be the same when it's read.
    fun write(file: java.io.File, made: String) {
        val texts = listOf(arrayOf(made), agency, city, name, rShort, rLong, platform, cityEn, nameEn, moreEn.keys.toTypedArray(), moreEn.values.toTypedArray())
        val at = LongArray(nStops * 2) { java.lang.Double.doubleToRawLongBits(if (it < nStops) lat[it] else lon[it - nStops]) }
        val places = IntArray(at.size * 2) { (at[it / 2] ushr (it % 2 * 32)).toInt() }
        val only = IntArray(runOnly.size) { runOnly[it].toInt() }
        val written = texts.map { all -> all.map { it.toByteArray() } }
        val numbers = listOf(places, code, cityOf, rType, rAgency, tripRoute, tripStart, tripDays, tripRun, tripFrom, runAt, runStop, runDep, only) +
            written.map { all -> IntArray(all.size) { all[it].size } }
        val size = 8 + numbers.sumOf { 4 + it.size * 4 } + written.sumOf { all -> all.sumOf { it.size } }
        val b = java.nio.ByteBuffer.allocateDirect(size).order(java.nio.ByteOrder.nativeOrder())
        b.position(8)
        for (n in numbers) { b.putInt(n.size); b.asIntBuffer().put(n); b.position(b.position() + n.size * 4) }
        for (all in written) for (t in all) b.put(t)
        b.position(8)
        val sum = java.util.zip.CRC32().apply { update(b) }.value.toInt()
        b.putInt(0, READY).putInt(4, sum).position(0)
        java.io.FileOutputStream(file).use { o -> while (b.hasRemaining()) o.channel.write(b); o.fd.sync() }
    }

    companion object {
        // What write put there, changed with it.
        private const val READY = 0x4b415631

        // The week as write left it; null when it isn't there, isn't whole or was made of something else.
        fun ready(file: java.io.File, made: String): Net? = runCatching {
            java.io.RandomAccessFile(file, "r").use { f ->
                val b = f.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, f.length()).order(java.nio.ByteOrder.nativeOrder())
                if (b.getInt(0) != READY) return null
                b.position(8)
                if (java.util.zip.CRC32().apply { update(b) }.value.toInt() != b.getInt(4)) return null
                b.position(8)
                fun ints(): IntArray = IntArray(b.getInt()).also { b.asIntBuffer().get(it); b.position(b.position() + it.size * 4) }
                val numbers = Array(14) { ints() }
                val lengths = Array(11) { ints() }
                val letters = ByteArray(b.remaining()).also { b.get(it) }
                var p = 0
                fun texts(i: Int): Array<String> = Array(lengths[i].size) { k ->
                    val n = lengths[i][k]
                    (if (n == 0) "" else String(letters, p, n, StandardCharsets.UTF_8)).also { p += n }
                }
                if (texts(0).single() != made) return null
                val net = Net()
                numbers[0].let { x ->
                    val nS = x.size / 4
                    fun at(i: Int) = java.lang.Double.longBitsToDouble((x[2 * i].toLong() and 0xffffffffL) or (x[2 * i + 1].toLong() shl 32))
                    net.lat = DoubleArray(nS) { at(it) }; net.lon = DoubleArray(nS) { at(nS + it) }
                }
                net.code = numbers[1]; net.cityOf = numbers[2]; net.rType = numbers[3]; net.rAgency = numbers[4]
                net.tripRoute = numbers[5]; net.tripStart = numbers[6]; net.tripDays = numbers[7]; net.tripRun = numbers[8]; net.tripFrom = numbers[9]
                net.runAt = numbers[10]; net.runStop = numbers[11]; net.runDep = numbers[12]
                net.runOnly = ByteArray(numbers[13].size) { numbers[13][it].toByte() }
                net.agency = texts(1); net.city = texts(2); net.name = texts(3); net.rShort = texts(4); net.rLong = texts(5); net.platform = texts(6)
                net.cityEn = texts(7); net.nameEn = texts(8)
                val he = texts(9); val en = texts(10)
                net.moreEn = HashMap<String, String>().apply { for (i in he.indices) put(he[i], en[i]) }
                net.index()
                net
            }
        }.getOrNull()

        // A stop's marks, as the "only" section and onlyAt have them.
        const val NO_BOARDING = 1
        const val NO_ALIGHTING = 2

        private const val NEAR = 32
        private const val LATELY = 256

        fun read(input: InputStream): Net = read(input.buffered().use { it.readBytes() })

        // A gzip file ends with its size unpacked, so it's unpacked straight into an array of that size, on a thread of
        // its own while this one reads what's unpacked so far, rather than one after the other.
        fun read(file: ByteArray): Net {
            val net = Net()
            val size = unpackedSize(file)
            if (size > 0) {
                val u = Unpacking(file, size)
                net.parse(u.out, u)
                u.finish()
            } else net.parse(file)
            net.index()
            return net
        }

        // What a gzip file says it unpacks to, 0 for a bundle that isn't gzipped.
        private fun unpackedSize(file: ByteArray): Int {
            if (file.size < 18 || file[0] != 0x1f.toByte() || file[1] != 0x8b.toByte()) return 0
            var size = 0
            for (i in 1..4) size = (size shl 8) or (file[file.size - i].toInt() and 0xff)
            if (size !in 1..(1 shl 29)) throw java.io.IOException("the bundle's file says it unpacks to $size bytes")
            return size
        }
    }

    // A gzip file unpacking into out on a thread of its own. await(upTo) holds the reader until that much is in, or all
    // there is, and says how far it's filled: everything once it's all in.
    private class Unpacking(file: ByteArray, size: Int) {
        val out = ByteArray(size)
        private val lock = Object()
        private var filled = 0
        private var done = false
        private var failed: Throwable? = null
        private val thread = kotlin.concurrent.thread(name = "kav-week-unpack", isDaemon = true) {
            try {
                GZIPInputStream(file.inputStream(), 1 shl 16).use { z ->
                    var at = 0
                    while (at < size) {
                        val got = z.read(out, at, minOf(size - at, 1 shl 17))
                        if (got < 0) break
                        at += got
                        synchronized(lock) { filled = at; lock.notifyAll() }
                    }
                    // gzip checks the size itself once it's read to its end.
                    if (at != size || z.read() >= 0) throw java.io.IOException("the bundle isn't the size its file says")
                }
            } catch (e: Throwable) {
                synchronized(lock) { failed = e }
            } finally {
                synchronized(lock) { done = true; lock.notifyAll() }
            }
        }

        fun await(upTo: Int): Int = synchronized(lock) {
            while (filled < upTo && !done) lock.wait()
            failed?.let { throw java.io.IOException("the bundle didn't unpack", it) }
            if (done) Int.MAX_VALUE else filled
        }

        // The whole file unpacked as it said it would, or the error.
        fun finish() {
            thread.join()
            synchronized(lock) { failed }?.let { throw java.io.IOException("the bundle didn't unpack", it) }
        }
    }
}

// The different runs among a bundle's trips, found as they're read. A trip's stops and times are written from its start, so
// two trips of one run are the same bytes, and only a run's first is worked out.
private class Runs(private val b: ByteArray) {
    var count = 0; private set
    var at = IntArray(8193); private set
    var stop = IntArray(1 shl 18); private set
    var dep = IntArray(1 shl 18); private set
    val size get() = at[count]
    // Where the last trip asked about ends in the bundle.
    var end = 0; private set

    // Where each run's first trip is in the bundle, and the runs by their bytes' hash, each 1 above its number.
    private var from = IntArray(8192)
    private var bytes = IntArray(8192)
    private var table = IntArray(1 shl 15)

    // The run of the trip written from p on, of n stops.
    fun at(p: Int, n: Int): Int {
        var i = p; var left = n * 3; var h = n
        while (left > 0) {
            val x = b[i++].toInt()
            h = h * 31 + x
            if (x >= 0) left--
        }
        end = i
        val length = i - p
        h = h xor (h ushr 15)
        var slot = h and (table.size - 1)
        while (table[slot] != 0) {
            val r = table[slot] - 1
            if (bytes[r] == length && at[r + 1] - at[r] == n && same(from[r], p, length)) return r
            slot = (slot + 1) and (table.size - 1)
        }
        table[slot] = count + 1
        return add(p, length, n)
    }

    private fun same(a: Int, c: Int, n: Int): Boolean {
        for (i in 0 until n) if (b[a + i] != b[c + i]) return false
        return true
    }

    private fun add(p: Int, length: Int, n: Int): Int {
        val r = count
        if (r == from.size) { from = from.copyOf(r * 2); bytes = bytes.copyOf(r * 2); at = at.copyOf(r * 2 + 1) }
        from[r] = p; bytes[r] = length
        var k = at[r]
        while (k + n > stop.size) { stop = stop.copyOf(stop.size * 2); dep = dep.copyOf(dep.size * 2) }
        var i = p; var time = 0; var s = 0
        fun vi(): Int {
            var sh = 0; var x: Int; var v = 0
            do { x = b[i++].toInt() and 0xFF; v = v or ((x and 0x7f) shl sh); sh += 7 } while (x and 0x80 != 0)
            return (v ushr 1) xor -(v and 1)
        }
        repeat(n) {
            time += vi() + vi(); s += vi()
            dep[k] = time; stop[k] = s; k++
        }
        at[r + 1] = k
        count = r + 1
        if (count * 2 > table.size) grow()
        return r
    }

    private fun grow() {
        val old = table
        table = IntArray(old.size * 2)
        for (x in old) if (x != 0) {
            var h = at[x] - at[x - 1]
            for (i in from[x - 1] until from[x - 1] + bytes[x - 1]) h = h * 31 + b[i]
            h = h xor (h ushr 15)
            var slot = h and (table.size - 1)
            while (table[slot] != 0) slot = (slot + 1) and (table.size - 1)
            table[slot] = x
        }
    }
}
