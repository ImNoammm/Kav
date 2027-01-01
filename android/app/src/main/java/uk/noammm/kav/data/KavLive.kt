package uk.noammm.kav.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

// Live buses from Kav's ministry-feed server or a self-hosted copy. Both use the ministry's route ids; a tracked journey's key
// is route_firstdeparture_vehicle, so the same arrival model serves every screen.
object KavLive {
    // Kav's own server, or the rider's: a copy of server/ answering over HTTPS, at the address set in Settings, with the
    // key set beside it when it takes only requests signed with one (its KAV_APP_KEY). The rider's own is set up once,
    // for live locations and trip planning alike; ownServer is empty until it is.
    const val KAV_SERVER = "https://api.kavapp.link"
    // Kav's server's address before kavapp.link, still answering for the Kavs installed before it. Saved in settings and
    // backups it's Kav's server, never the rider's own (serverAddress turns it into KAV_SERVER).
    const val OLD_KAV_SERVER = "https://kav.noammm.uk"
    var ownServer by mutableStateOf("")
    // The key requests to it are signed with: its KAV_APP_KEY, or on a server with accounts this phone's own token,
    // with ownDevice its id there and ownUser who signed it in (server/accounts.py).
    var ownKey by mutableStateOf("")
    var ownDevice by mutableStateOf("")
    var ownUser by mutableStateOf("")

    // Where live locations come from, Kav's server until the settings are read. Trip planning has its own choice
    // (KavPlan.source).
    private var selectedSource by mutableStateOf(Source.KAV)
    var sourceRevision by mutableStateOf(0)
        private set
    var source: Source
        get() = selectedSource
        set(value) {
            if (selectedSource == value) return
            selectedSource = value
            sourceRevision++
            up = true; stopsUp = true
            recheck.trySend(Unit)
        }
    val origin get() = "$sourceRevision:${source.key}:$server"

    // The server a choice asks: the rider's own once it's set up, Kav's otherwise.
    fun serverOf(s: Source): String = when {
        s == Source.OWN && ownServer.isNotEmpty() -> ownServer
        else -> KAV_SERVER
    }
    val server get() = serverOf(source)
    val key get() = ownKey
    val own get() = source == Source.OWN && ownServer.isNotEmpty()

    // The server the week's timetable comes from (Sources.timetableFrom), null for GitHub's.
    val timetableServer get() = Sources.timetableFrom(Schedules.source, ownServer)

    // The key Kav is built with for its server (assets/kav-server-key, KavApp); empty in a build without it.
    @Volatile var appKey = ""

    // What requests to a server are signed with: the key Kav is built with for Kav's, the rider's for their own.
    fun keyFor(at: String, own: String = key): String = when (at) {
        KAV_SERVER, OLD_KAV_SERVER -> appKey
        else -> own
    }

    // The server asks the ministry directly for at most this many routes, or stops, at once.
    const val FOLLOW_MAX = 4
    const val STOPS_MAX = 20
    const val LATE_MAX = 16  // routes a server tells how late they run at once (live.py LATE_MOST)

    // Whether the server answered with live buses when last checked. One missed check, as on a weak connection, never
    // stops live times being asked for.
    var up by mutableStateOf(true)
    // Whether the ministry answers the server about single stations and lines. Its snapshot can be fine while those
    // fail, and then trips wait with asking about their stops until it answers again: checked with Kav on screen
    // (stopsAnswering), and with the screen off a trip asks again by itself REFUSED_MS after the last refusal.
    var stopsUp by mutableStateOf(true)
    val stopsEnabled get() = stopsUp || abs(clock() - refusedAt) >= REFUSED_MS
    @Volatile private var refusedAt = 0L
    internal const val REFUSED_MS = 60_000L
    internal var clock: () -> Long = System::currentTimeMillis
    // The server answers, but has no fresh data from the ministry (its feed is down or stale): said as that, not as a
    // connection problem.
    var feedDown by mutableStateOf(false)

    // A request that failed asks for the server to be checked now rather than at the next turn.
    val recheck = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    // bearing in degrees from north and speed in km/h, both -1 when the report has none.
    class Spot(val lat: Double, val lon: Double, val at: Long, val bearing: Int = -1, val speed: Int = -1)

    class Answer(val spots: Map<String, Spot>, val next: Long)

    // A route as the ministry's timetable names it, with the kind Kav's own timetable gives it.
    class Line(
        val number: String, val to: String, val toCity: String, val from: String, val fromCity: String,
        val agency: Int, val type: Int, val name: String,
    )

    class Bus(val key: String, val route: Int, val spot: Spot)

    // A bus due at a stop. first is when its trip left its first stop; aimed is only known before it sets out, expected
    // always; spot is where it is, when it reports one; platform a train's, once the operator has given it.
    class Due(
        val stop: Int, val route: Int, val key: String, val number: String, val first: Long, val aimed: Long,
        val expected: Long, val spot: Spot?, val order: Int, val platform: String = "",
    ) {
        val underWay get() = spot != null || aimed == 0L
    }

    class Area(val buses: List<Bus>, val lines: Map<Int, Line>, val next: Long)

    // past: the buses that have gone by one of the stops before their timetabled time there or about it (aimed), by the
    // server; none from a server that doesn't say. waiting: the server times the buses that haven't set out for a rider to go
    // by; from any other server they stay at the timetable's time.
    class Board(
        val due: List<Due>, val lines: Map<Int, Line>, val next: Long, val past: List<Due> = emptyList(), val waiting: Boolean = false,
    )

    fun routeOf(vehicleId: String): Int? = vehicleId.substringBefore('_', "").toIntOrNull()?.takeIf { it > 0 }

    // The vehicle part of the key is the bus's number plate, written the Israeli way.
    fun plateOf(vehicleId: String): String? {
        val n = vehicleId.substringAfterLast('_', "").takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        return when (n.length) {
            7 -> "${n.take(2)}-${n.substring(2, 5)}-${n.takeLast(2)}"
            8 -> "${n.take(3)}-${n.substring(3, 5)}-${n.takeLast(3)}"
            else -> n
        }
    }

    // What kind of bus this plate is (the server's bus/, from the ministry's file of the operators' buses; KavFleet), the
    // answer as it came, or null: none when it isn't in the file. Throws when the server didn't answer. Only from the
    // server live times come from, Kav's or the rider's own.
    fun bus(plate: String): String? {
        if (source.liveProvider != Server) return null
        return try {
            get("bus/$plate", quick = true)
        } catch (e: java.io.IOException) {
            if (e.message == "Kav live HTTP 404") null else throw e
        }
    }

    // In the order the arrivals come, so the bus that matters most is asked about first.
    fun routesOf(arrivals: Collection<Transit.Arrival>): List<Int> =
        arrivals.asSequence().filter { it.hasLocation }.mapNotNull { routeOf(it.vehicleId) }.distinct().toList()

    // The routes of a trip's rides that have a tracked bus, the planned buses' first. Not a train's: it's where its
    // times put it (withTrainsPlaced), and the ministry's position for it, which can stay where the train stood with a
    // fresh time while it runs on, would take it back there.
    fun tripRoutes(trip: Transit.Itinerary, r: Transit.Resolved): List<Int> {
        val rides = trip.rides.flatMap { it.options }.filter { !r.isTrain(it) }
        return routesOf(rides.mapNotNull { r.arrival(it) } + rides.flatMap { r.liveFor(it) })
    }

    // The trip's buses where the server last saw them, for what runs outside the screen; nothing when it's away.
    fun tripSpots(trip: Transit.Itinerary, r: Transit.Resolved): Map<String, Spot> {
        // With the routes of its buses on their way that came without a position: the route's own answer can have one
        // for them (tripPosition).
        val rides = trip.rides.flatMap { it.options }.filter { !r.isTrain(it) }
        val unplaced = (rides.mapNotNull { r.arrival(it) } + rides.flatMap { r.liveFor(it) })
            .filter { !it.hasLocation && it.status != 3 && it.vehicleStatus == 0 }.mapNotNull { routeOf(it.vehicleId) }
        val routes = (tripRoutes(trip, r) + unplaced).distinct()
        if (routes.isEmpty()) return emptyMap()
        return try { ask(routes).spots } catch (e: java.io.IOException) { emptyMap() }
    }

    private fun get(path: String, quick: Boolean = false, at: String = server): String {
        val c = (RiderProxy.open(URL("$at/live/v1/$path")) as HttpURLConnection).apply {
            // A server that answers connects within a few seconds; one that doesn't costs the connect timeout on each of
            // its addresses (Kav's has four).
            if (quick) { connectTimeout = 4_000; readTimeout = 4_000 } else { connectTimeout = 5_000; readTimeout = 15_000 }
            setRequestProperty("User-Agent", "Kav")
            setRequestProperty("Accept", "application/json")
            sign(this, "/live/v1/$path", keyFor(at))
        }
        try {
            val code = c.responseCode
            if (code == 503) {
                // Busy is the server's own load, gone by the next turn: not the ministry going quiet.
                val why = runCatching { JSONObject(c.errorStream.bufferedReader().use { it.readText() }).optString("error") }.getOrDefault("")
                if (why == "busy") throw java.io.IOException("Kav live busy")
                throw Refused()
            }
            if (code != 200) {
                // Read to its end, or its connection is closed rather than kept for the next request.
                runCatching { c.errorStream?.use { it.readBytes() } }
                throw java.io.IOException("Kav live HTTP $code")
            }
            return c.inputStream.bufferedReader().use { it.readText() }
        } catch (e: java.io.IOException) {
            if (!quick) recheck.trySend(Unit)
            throw e
        } finally {
            c.disconnect()
        }
    }

    // Whether a request that failed never got to the server: its name wasn't found, or nothing connected.
    fun unreached(e: Throwable): Boolean = e is java.net.UnknownHostException || e is java.net.ConnectException ||
        e is java.net.NoRouteToHostException || (e is java.net.SocketTimeoutException && "connect" in e.message.orEmpty())

    // Whether it was cut off after it had connected.
    internal fun cutOff(e: java.io.IOException): Boolean = !unreached(e) && (e is java.net.SocketException || e is java.io.EOFException ||
        (e is javax.net.ssl.SSLException && e !is javax.net.ssl.SSLHandshakeException && e !is javax.net.ssl.SSLPeerUnverifiedException) ||
        e.message.orEmpty().startsWith("unexpected end of stream"))

    // The server answers Kav alone: each request carries the ten minutes it's asked in and an HMAC of them with its
    // path, made with the key Kav is built with.
    internal fun mark(path: String, key: String, nowMs: Long): String {
        val slot = nowMs / 600_000
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            .apply { init(javax.crypto.spec.SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
            .doFinal("$slot:${java.net.URLDecoder.decode(path, "UTF-8")}".toByteArray())
        return "$slot." + mac.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun sign(c: HttpURLConnection, path: String, key: String) {
        if (key.isNotEmpty()) c.setRequestProperty("X-Kav", mark(path, key, System.currentTimeMillis()))
        // Signed with this phone's own token on the rider's server: which phone it is, for the server to find the token.
        if (key.isNotEmpty() && key == ownKey && ownDevice.isNotEmpty()) c.setRequestProperty("X-Kav-Device", ownDevice)
    }

    // Signing this phone in to a server with accounts: a username and password, or an invite from its QR code. The
    // phone's own id and token there, and who it's signed in as.
    class SignedIn(val device: String, val token: String, val user: String)

    class SignInRefused(val why: String) : java.io.IOException(why)

    fun signIn(at: String, username: String = "", password: String = "", invite: String = ""): SignedIn {
        val body = JSONObject().put("device", android.os.Build.MODEL.orEmpty())
        if (invite.isNotEmpty()) body.put("invite", invite) else body.put("username", username).put("password", password)
        val (code, o) = post(at, "/live/v1/auth/login", body)
        if (code != 200 || o == null) throw SignInRefused(o?.optString("error")?.ifBlank { null } ?: "The server didn't sign this phone in.")
        return SignedIn(o.getString("device"), o.getString("token"), o.optString("user"))
    }

    // Signing this phone out there too, so its token stops working; whatever the server says, the phone forgets it.
    fun signOut(at: String) {
        runCatching { post(at, "/live/v1/auth/logout", JSONObject(), signed = true) }
    }

    private fun post(at: String, path: String, body: JSONObject, signed: Boolean = false): Pair<Int, JSONObject?> {
        val c = RiderProxy.open(URL(at + path)) as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = 15_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("User-Agent", "Kav")
            c.setRequestProperty("Content-Type", "application/json")
            if (signed) sign(c, path, ownKey)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }
            return code to runCatching { JSONObject(text ?: "") }.getOrNull()
        } finally { c.disconnect() }
    }

    // What a server says about itself, for Settings' "Test connection": each part of it a rider would miss, and the
    // public half of the key its timetable is signed with, when it isn't Kav's (server/selfhost makes one). An older
    // server says nothing of its parts: null.
    sealed class Check {
        class Unreached(val why: Why) : Check()
        // It turned the request away, as a server does a request signed with a key it doesn't take, or with none.
        object Refused : Check()
        // Something answers there, but not as Kav's server does.
        object NotKav : Check()
        // access: who may use it (server/selfhost): "key", signing with its key; "accounts", each phone signed in by a
        // person; "open", anyone.
        class Answers(
            val live: Boolean, val vehicles: Int, val at: Long, val planner: Boolean?, val predictions: Boolean?,
            val timetable: String?, val bundleKey: String?, val access: String = "key",
            // Where its line alerts come from (/live/v1/alerts), null when it serves none.
            val alerts: String? = null,
        ) : Check()

        enum class Why { NO_SUCH_HOST, HTTPS, TIMEOUT, NO_ANSWER }
    }

    fun check(at: String, key: String): Check {
        val c = try {
            RiderProxy.open(URL("$at/live/v1/status")) as HttpURLConnection
        } catch (e: java.io.IOException) {
            return Check.Unreached(Check.Why.NO_SUCH_HOST)
        }
        return try {
            c.connectTimeout = 8_000; c.readTimeout = 8_000
            c.setRequestProperty("User-Agent", "Kav")
            c.setRequestProperty("Accept", "application/json")
            sign(c, "/live/v1/status", keyFor(at, key))
            val code = c.responseCode
            status(code, (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() })
        } catch (e: java.net.UnknownHostException) {
            Check.Unreached(Check.Why.NO_SUCH_HOST)
        } catch (e: javax.net.ssl.SSLException) {
            Check.Unreached(Check.Why.HTTPS)
        } catch (e: java.net.SocketTimeoutException) {
            Check.Unreached(Check.Why.TIMEOUT)
        } catch (e: java.io.IOException) {
            Check.Unreached(Check.Why.NO_ANSWER)
        } finally {
            c.disconnect()
        }
    }

    // live.py answers a request it won't take as it answers a path it doesn't know: 404, {"error": "not found"}.
    internal fun status(code: Int, body: String?): Check {
        val o = runCatching { JSONObject(body ?: "") }.getOrNull()
        if (code == 404 && o?.optString("error") == "not found") return Check.Refused
        if (code != 200 || o == null || !o.has("ok")) return Check.NotKav
        fun flag(name: String) = if (o.has(name)) o.optBoolean(name) else null
        return Check.Answers(
            live = o.optBoolean("ok"), vehicles = o.optInt("vehicles"), at = o.optLong("at"),
            planner = flag("planner"), predictions = flag("predictions"),
            timetable = if (o.has("timetable")) o.optString("timetable") else null,
            bundleKey = o.optString("bundleKey").takeIf { it.isNotEmpty() },
            access = o.optString("access").ifBlank { "key" },
            alerts = o.optString("alerts").ifBlank { null },
        )
    }

    // A server's QR code, as its setup page shows it (server/selfhost/setup): kav://server?address=<host>, with
    // &invite=<code> for a person's invite on a server with accounts. Null for any other code.
    class ServerCode(val address: String, val invite: String)

    fun serverCode(text: String): ServerCode? {
        val u = runCatching { java.net.URI(text.trim()) }.getOrNull() ?: return null
        if (u.scheme != "kav" || u.host != "server") return null
        val q = u.rawQuery.orEmpty().split('&').mapNotNull { p ->
            p.split('=', limit = 2).takeIf { it.size == 2 }?.let { (k, v) -> k to java.net.URLDecoder.decode(v, "UTF-8") }
        }.toMap()
        val at = q["address"]?.let(::serverAddress) ?: return null
        return ServerCode(at, q["invite"].orEmpty())
    }

    // A server's address as typed, the way requests are sent to it: https:// when it names none, without the API's own
    // path or a slash at the end. Null when it isn't an https address: Android keeps apps off plain http.
    fun serverAddress(typed: String): String? {
        val s = typed.trim().trimEnd('/').removeSuffix("/live/v1").trimEnd('/')
        if (s.isEmpty()) return null
        val url = if ("://" in s) s else "https://$s"
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        if (!u.scheme.equals("https", ignoreCase = true) || u.host.isNullOrBlank() || u.rawQuery != null || u.rawFragment != null) return null
        // The host in lower case, as DNS and certificates take it: KAV.NOAMMM.UK is Kav's own, at its current address.
        val at = "https://" + u.rawAuthority.lowercase() + url.substring(u.scheme.length + 3 + u.rawAuthority.length)
        return if (at == OLD_KAV_SERVER) KAV_SERVER else at
    }

    // A trip a server plans (KavPlan), as it answers: the one chosen for planning, not live locations.
    fun planned(path: String, at: String): String = get(path, at = at)

    // The buses on up to FOLLOW_MAX routes, straight from the ministry, fresher than the server's snapshot.
    private inline fun <T> fromSource(ask: (Source) -> T): T {
        val started = origin
        val answer = ask(source)
        if (started != origin) throw java.io.IOException("Live source changed")
        return answer
    }

    fun ask(routes: List<Int>): Answer = fromSource { it.liveProvider.follow(routes) }

    // Vehicles in a box (south, west, north, east): Kav's snapshot, or those serving the provider's nearby stops.
    fun area(box: DoubleArray): Area = fromSource { it.liveProvider.area(box) }

    // Every bus on the routes with this number, and all those routes, so a page can pick its own.
    fun line(number: String, codes: List<Int> = emptyList()): Area = fromSource { it.liveProvider.line(number, codes) }

    // How late routes' buses usually run against the ministry's timetable (the server's late/, figured each morning from
    // the passings it recorded): by route, each band of the week's figures; made: the day they were figured.
    class Lateness(val made: String, val routes: Map<Int, Map<String, LateFigure>>)

    // late: the median lateness at its stops in seconds, early below 0; onTime: per thousand passings from a minute early
    // to five late.
    class LateFigure(val late: Int, val onTime: Int, val runs: Int, val days: Int)

    private val lateness = HashMap<Pair<String, List<Int>>, Pair<Long, Lateness>>()
    val tellsLateness get() = source.liveProvider == Server

    // Only Kav's server or the rider's own has them, and not every copy yet: no answer is no figures, never a server down
    // (asked quick, so it isn't checked again for it). Kept LATE_KEEP_MS, as they change once a day.
    fun lateness(routes: Collection<Int>): Lateness? {
        if (source.liveProvider != Server || routes.isEmpty()) return null
        val asked = routes.distinct().sorted().take(LATE_MAX)
        val key = server to asked
        val now = System.currentTimeMillis()
        synchronized(lateness) { lateness[key] }?.takeIf { now - it.first < LATE_KEEP_MS }?.let { return it.second }
        val got = try {
            parseLateness(get("late/" + asked.joinToString(","), quick = true))
        } catch (e: Exception) {
            return null
        }
        synchronized(lateness) { lateness[key] = now to got }
        return got
    }

    private const val LATE_KEEP_MS = 6 * 3600_000L

    // How busy routes usually are by hour (the server's busy/, from the ministry's Rav-Kav taps; KavCrowd), the answer as it
    // came, or null. From the server live times come from when it's Kav's or the rider's own, else from Kav's.
    fun busy(routes: List<Int>): String? = try {
        get("busy/" + routes.joinToString(","), quick = true, at = if (source.liveProvider == Server) server else KAV_SERVER)
    } catch (e: Exception) {
        null
    }

    internal fun parseLateness(body: String): Lateness {
        val o = JSONObject(body)
        val routes = o.optJSONObject("routes") ?: JSONObject()
        val out = HashMap<Int, Map<String, LateFigure>>()
        for (r in routes.keys()) {
            val bands = routes.optJSONObject(r) ?: continue
            out[r.toIntOrNull() ?: continue] = bands.keys().asSequence().mapNotNull { b ->
                bands.optJSONObject(b)?.let { f -> b to LateFigure(f.optInt("late"), f.optInt("on"), f.optInt("runs"), f.optInt("days")) }
            }.toMap()
        }
        return Lateness(o.optString("made"), out)
    }

    // Every bus due at these stops in the next hour and a half, straight from the ministry.
    fun stops(codes: Collection<Int>): Board = try {
        fromSource { it.liveProvider.stops(codes) }.also { board ->
            stopsUp = true
            val now = clock()
            synchronized(said) { for (c in codes.distinct().sorted().filter { it > 0 }.take(STOPS_MAX)) said[origin to c] = now to board }
        }
    } catch (e: Refused) {
        refusedAt = clock()
        stopsUp = false
        throw e
    }

    // What was last heard about each stop, whoever asked, for what shows a stop to start with while it asks again: up to
    // SAID_MS old.
    private val said = object : LinkedHashMap<Pair<String, Int>, Pair<Long, Board>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Int>, Pair<Long, Board>>?) = size > 60
    }
    private const val SAID_MS = 30_000L
    fun stopSaid(code: Int): Board? {
        val (_, board) = synchronized(said) { said[origin to code] }?.takeIf { clock() - it.first in 0..SAID_MS } ?: return null
        val due = board.due.filter { it.stop == code }; val past = board.past.filter { it.stop == code }
        val routes = (due + past).mapTo(HashSet()) { it.route }
        return Board(due, board.lines.filterKeys { it in routes }, board.next, past, board.waiting)
    }

    // Whether the ministry answers about stations again: any station would do, Savidor is one.
    fun stopsAnswering(): Boolean = try { stops(listOf(17038)); true } catch (e: Exception) { false }

    // The server is up but couldn't get the ministry's answer, or has no fresh one.
    class Refused : java.io.IOException("Kav live HTTP 503")

    // As many as are asked for ahead (shapesAhead) and some: with room for 40 the first ones, the likeliest, were gone again
    // by the time one was tapped.
    private const val SHAPES_HELD = 120
    private val shapes = object : LinkedHashMap<Pair<String, Int>, List<Pair<Double, Double>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Int>, List<Pair<Double, Double>>>?) = size > SHAPES_HELD
    }

    // The road a route takes that day, from the ministry's timetable. It doesn't change in a day, so it's kept, on the
    // phone too (roads); an empty answer, as a server gives while it restarts, isn't, so the route is asked about again.
    fun shape(route: Int): List<Pair<Double, Double>> = source.liveProvider.shape(route)

    fun shapeNow(route: Int): List<Pair<Double, Double>> = source.liveProvider.shapeNow(route)

    fun shapeToday(route: Int): List<Pair<Double, Double>> = source.liveProvider.shapeToday(route)

    fun profileNow(route: Int): Triple<Double, ByteArray, ByteArray?>? = source.liveProvider.profileNow(route)

    private val profiles = HashMap<Pair<String, Int>, Triple<Double, ByteArray, ByteArray?>>()
    @Volatile internal var roads: Roads? = null
    private val asking = Once<Pair<String, Int>, List<Pair<Double, Double>>>()
    private val later = java.util.concurrent.Executors.newScheduledThreadPool(2) { r -> Thread(r, "kav-roads").apply { isDaemon = true } }
    internal var paceMs = 5_000L

    // The roads of the vehicles a rider may tap next, asked for ahead, AHEAD at a time, the first ones first: those
    // alone on the map, which one tap opens, then the nearest. A newer list takes the place of what's left of the last
    // one; what's being asked goes on.
    private const val AHEAD = 3
    private val ahead = ArrayDeque<Int>()
    private var asksAhead = 0
    private var alone = emptyList<Int>()
    private var nearest = emptyList<Int>()

    fun shapesAhead(near: List<Int>? = null, onMap: List<Int>? = null) {
        synchronized(ahead) {
            near?.let { nearest = it }
            onMap?.let { alone = it }
            ahead.clear()
            (alone + nearest).distinct().filterTo(ahead) { shapeNow(it).isEmpty() }
            while (asksAhead < minOf(AHEAD, ahead.size)) {
                asksAhead++
                kotlin.concurrent.thread(name = "kav-ahead", isDaemon = true) {
                    while (true) {
                        val r = synchronized(ahead) { ahead.removeFirstOrNull() ?: run { asksAhead--; null } } ?: break
                        runCatching { shape(r) }
                    }
                }
            }
        }
    }

    // Kav's server, or the rider's own copy of it: the one at `server`.
    object Server : LiveProvider {
        private val going = Once<String, String>()
        // The same question asked twice at once, by a card and by its list say, is one request.
        private fun once(path: String): String { val at = server; return going.ask("$at/$path") { get(path, at = at) } }

        override fun follow(routes: List<Int>) = parse(once("follow/" + routes.distinct().take(FOLLOW_MAX).sorted().joinToString(",")))
        override fun area(box: DoubleArray) = parseArea(once("area/" + box.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) }))
        override fun line(number: String, codes: List<Int>) = parseArea(once("line/" + URLEncoder.encode(number, "UTF-8").replace("+", "%20")))
        override fun stops(codes: Collection<Int>) =
            parseBoard(once("stops/" + codes.filter { it > 0 }.distinct().sorted().take(STOPS_MAX).joinToString(",")))

        override fun shape(route: Int): List<Pair<Double, Double>> {
            val at = server
            synchronized(shapes) { shapes[at to route] }?.takeUnless { roads?.old(at, route) == true }?.let { return it }
            val kept = roads?.read(at, route)
            val road = kept?.let { runCatching { keep(at, route, JSONObject(it.body)) }.getOrNull() }
            if (road == null || road.size < 2) return asked(at, route)
            if (kept.old) later.execute { runCatching { asked(at, route) } }
            return road
        }

        // again: how many more times the route's pace is asked for, when the server has its road but is still working that out.
        private fun asked(at: String, route: Int, again: Int = 2): List<Pair<Double, Double>> = asking.ask(at to route) {
            val answer = try {
                JSONObject(Twice.ask(again = { it is java.net.SocketTimeoutException || it is java.io.IOException && cutOff(it) }) {
                    get("shape/$route", quick = true, at = at)
                })
            } catch (e: java.io.IOException) {
                recheck.trySend(Unit)
                throw e
            }
            val soon = answer.optBoolean("soon")
            keep(at, route, answer).also { road ->
                if (road.size < 2) return@also
                // Without its pace it counts as old the next time it's read, so that is asked for again then.
                roads?.write(at, route, answer.apply { remove("soon") }.toString(), old = soon)
                if (soon && again > 0) later.schedule({ runCatching { asked(at, route, again - 1) } }, paceMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        }

        // A pace known already stays, in the answer too, when the answer comes without one.
        private fun keep(at: String, route: Int, answer: JSONObject): List<Pair<Double, Double>> {
            val road = decodePolyline(answer.optString("shape"))
            if (road.size < 2) return road
            val path = softRoad(road)
            if (answer.optJSONObject("profile") == null) roads?.read(at, route)?.let { kept ->
                runCatching { JSONObject(kept.body).optJSONObject("profile") }.getOrNull()?.let { answer.put("profile", it) }
            }
            // Its pace is by the metres of the server's road, a few in a thousand more.
            val profile = shapeProfile(answer)?.let { it.copy(first = it.first * share(path, road)) }
            synchronized(shapes) {
                shapes[at to route] = path
                if (profile != null) profiles[at to route] = profile
                profiles.keys.retainAll(shapes.keys)
            }
            return path
        }

        private fun share(path: List<Pair<Double, Double>>, road: List<Pair<Double, Double>>) =
            uk.noammm.kav.ui.pathLength(road).let { if (it > 0) uk.noammm.kav.ui.pathLength(path) / it else 1.0 }

        override fun shapeNow(route: Int) = synchronized(shapes) { shapes[server to route] }.orEmpty()

        override fun shapeToday(route: Int) = server.let { at -> if (roads?.old(at, route) == true) asked(at, route) else shapeNow(route) }

        override fun profileNow(route: Int) = synchronized(shapes) { profiles[server to route] }
    }

    // The ghost's pace in a shape answer, where the server has learned one for the route: {"cell": metres, "steps": base64},
    // with "share": base64 once it has also learned how far buses go from each place (BusProfile.share).
    internal fun shapeProfile(answer: JSONObject): Triple<Double, ByteArray, ByteArray?>? = answer.optJSONObject("profile")?.let { p ->
        val decoder = java.util.Base64.getDecoder()
        runCatching {
            Triple(p.getDouble("cell"), decoder.decode(p.getString("steps")),
                p.optString("share").takeIf { it.isNotEmpty() }?.let { runCatching { decoder.decode(it) }.getOrNull() })
        }.getOrNull()
    }

    // Google's encoded polyline: Kav uses five decimal places.
    fun decodePolyline(encoded: String?, precision: Int = 5): List<Pair<Double, Double>> {
        val scale = if (precision == 6) 1e6 else 1e5
        if (encoded.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Pair<Double, Double>>(encoded.length / 4)
        var i = 0; var lat = 0; var lon = 0
        while (i < encoded.length) {
            var shift = 0; var result = 0; var b: Int
            do {
                if (i >= encoded.length) return out
                b = encoded[i++].code - 63
                result = result or ((b and 0x1f) shl shift); shift += 5
            } while (b >= 0x20)
            lat += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            shift = 0; result = 0
            do {
                if (i >= encoded.length) return out
                b = encoded[i++].code - 63
                result = result or ((b and 0x1f) shl shift); shift += 5
            } while (b >= 0x20)
            lon += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            out.add(lat / scale to lon / scale)
        }
        return out
    }

    // The same encoding, going the other way: points to an encoded polyline at five decimal places (decodePolyline's own).
    fun encodePolyline(points: List<Pair<Double, Double>>): String {
        val out = StringBuilder(points.size * 8)
        var lastLat = 0L; var lastLon = 0L
        for ((lat, lon) in points) {
            if (!lat.isFinite() || !lon.isFinite()) continue
            val a = Math.round(lat * 1e5); val o = Math.round(lon * 1e5)
            encodeValue(out, a - lastLat); encodeValue(out, o - lastLon)
            lastLat = a; lastLon = o
        }
        return out.toString()
    }

    private fun encodeValue(out: StringBuilder, value: Long) {
        var n = if (value < 0) (value shl 1).inv() else value shl 1
        while (n >= 0x20) { out.append(((0x20L or (n and 0x1f)) + 63).toInt().toChar()); n = n ushr 5 }
        out.append((n + 63).toInt().toChar())
    }

    // When the trip left its first stop, from the middle of its key.
    fun firstOf(vehicleId: String): Long? = vehicleId.split('_').getOrNull(1)
        ?.let { runCatching { java.time.OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() }

    // The box around where the map looks, widened to whole hundredths of a degree (about a kilometre), so the server
    // learns only roughly where, and kept within what it answers.
    fun box(lat: Double, lon: Double, km: Double): DoubleArray {
        val dLat = (km / 111.0).coerceIn(0.01, 0.18)
        val dLon = (km / (111.0 * cos(Math.toRadians(lat)))).coerceIn(0.01, 0.18)
        return doubleArrayOf(
            floor((lat - dLat) * 100) / 100, floor((lon - dLon) * 100) / 100,
            ceil((lat + dLat) * 100) / 100, ceil((lon + dLon) * 100) / 100,
        )
    }

    internal fun parse(body: String): Answer {
        val o = JSONObject(body)
        val rows = o.optJSONArray("v") ?: JSONArray()
        val out = HashMap<String, Spot>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: continue
            val key = row.optString(0).takeIf { it.isNotEmpty() } ?: continue
            out[key] = spotOf(row, 1)?.let { latest(key, it) } ?: continue
        }
        return Answer(out, o.optLong("next"))
    }

    // lat, lon, recorded, bearing, speed from position i on.
    private fun spotOf(row: JSONArray, i: Int): Spot? {
        if (row.isNull(i) || row.isNull(i + 1)) return null
        val lat = row.optDouble(i); val lon = row.optDouble(i + 1); val at = row.optLong(i + 2)
        if (lat.isNaN() || lon.isNaN() || at <= 0) return null
        val bearing = row.optInt(i + 3, -1).takeIf { it in 0..359 } ?: -1
        val speed = row.optInt(i + 4, -1).takeIf { it in 0..199 } ?: -1
        return Spot(lat, lon, at, bearing, speed)
    }

    // Each bus's latest report from any of the server's answers, and since when it has reported speed 0 from within
    // STAND_M of its report before, report after report: the time of the first report from there. Speed 0 by itself is a
    // stop or a light, over before the report comes. The last buses seen.
    // said: the report's own time, which may be ahead of the clock (latest).
    private class Seen(val spot: Spot, val since: Long, val said: Long)

    private val seen = object : LinkedHashMap<String, Seen>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>) = size > 4000
    }

    private const val STAND_M = 10.0

    // A report as it comes: itself, or the later one another answer already gave. The answers are of different ages (a
    // followed bus's own is ahead of the map's), and a bus would go back to where it was. A place without a speed is a
    // train's by its times: it stays as it is. A few buses' clocks run ahead, by minutes: such a report was made when it came,
    // or the bus is said to have been seen just now for as long as that, with nothing coming in at all.
    internal fun latest(key: String, s: Spot, now: Long = System.currentTimeMillis() / 1000): Spot {
        if (s.speed < 0) return s
        synchronized(seen) {
            val last = seen[key]
            // One from well ahead says nothing of the order of those after it: it would hide every one.
            if (last != null && (s.at <= last.spot.at || s.at == last.said || s.at < last.said && last.said <= now + 60)) return last.spot
            val spot = if (s.at > now) Spot(s.lat, s.lon, now, s.bearing, s.speed) else s
            val there = last != null && s.speed == 0 && uk.noammm.kav.ui.metres(last.spot.lat, last.spot.lon, s.lat, s.lon) < STAND_M
            seen[key] = Seen(spot, if (there) last!!.since else spot.at, s.at)
            return spot
        }
    }

    // How long a bus had stood at one spot at its report of that time, in seconds; 0 when it hadn't, or isn't known to have.
    internal fun stoodAt(vehicleId: String, at: Long): Long =
        synchronized(seen) { seen[vehicleId] }?.let { (at - it.since).coerceAtLeast(0) } ?: 0

    // The routes by the ministry's name, as any answer had them: a line opened from a stop's board has its road, how late and how busy
    // it is asked for at once, not after the answer that finds it. Each with its number, as lines between the same two places have
    // one name: Yavne's 1, 2, 3, 4, 6, 7 and 8 do. number: none for a train, which the timetable gives none.
    private val named = java.util.concurrent.ConcurrentHashMap<String, Map<Int, String>>()
    fun routesNamed(name: String, number: String = ""): Set<Int> = named[name].orEmpty().filterValues { number.isEmpty() || it == number }.keys

    private fun parseLines(o: JSONObject?): Map<Int, Line> {
        val out = HashMap<Int, Line>()
        o ?: return out
        for (k in o.keys()) {
            val a = o.optJSONArray(k) ?: continue
            val route = k.toIntOrNull() ?: continue
            out[route] = Line(
                a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optString(4),
                a.optInt(5, -1), a.optInt(6, 3), a.optString(7),
            ).also { if (it.name.isNotBlank() && route !in routesNamed(it.name)) named.merge(it.name, mapOf(route to it.number.trim())) { was, new -> was + new } }
        }
        return out
    }

    internal fun parseArea(body: String): Area {
        val o = JSONObject(body)
        val rows = o.optJSONArray("v") ?: JSONArray()
        val buses = ArrayList<Bus>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: continue
            val key = row.optString(0).takeIf { it.isNotEmpty() } ?: continue
            buses += Bus(key, routeOf(key) ?: continue, spotOf(row, 1)?.let { latest(key, it) } ?: continue)
        }
        return Area(buses, parseLines(o.optJSONObject("lines")), o.optLong("next"))
    }

    internal fun parseBoard(body: String): Board {
        val o = JSONObject(body)
        val rows = o.optJSONArray("a") ?: JSONArray()
        val due = ArrayList<Due>(rows.length())
        for (i in 0 until rows.length()) {
            val r = rows.optJSONArray(i) ?: continue
            val key = r.optString(2).takeIf { it.isNotEmpty() } ?: continue
            due += Due(
                r.optInt(0), r.optInt(1), key, r.optString(3), r.optLong(4), r.optLong(5), r.optLong(6),
                spotOf(r, 7)?.let { latest(key, it) }, r.optInt(12, -1), r.optString(13, ""),
            )
        }
        val lines = parseLines(o.optJSONObject("lines"))
        val gone = o.optJSONArray("past") ?: JSONArray()
        val past = (0 until gone.length()).mapNotNull { gone.optJSONArray(it) }.map { r ->
            Due(r.optInt(0), r.optInt(1), "", lines[r.optInt(1)]?.number.orEmpty(), r.optLong(2), r.optLong(3), 0, null, -1)
        }
        return Board(due, lines, o.optLong("next"), past, o.optInt("waiting") > 0)
    }

    // What the server says, in the shape the screens take (Transit.Arrival). Ids made up here are negative, so they never
    // meet one of Kav's planner's.
    fun tripIdOf(key: String): Long {
        var h = -3750763034362895579L
        for (c in key) { h = (h xor c.code.toLong()) * 1099511628211L }
        return -(h and Long.MAX_VALUE) - 1
    }

    // An operator that stands for a kind of line: the kind is all the screens take from it.
    fun agencyOf(type: Int) = -1000 - type

    // Where a line goes: the town for a line between towns, else the stop.
    fun lineInfo(line: Line?, number: String): Transit.LineInfo {
        val far = line != null && line.toCity.isNotBlank() && line.toCity != line.fromCity
        return Transit.LineInfo(
            -1, line?.number?.ifBlank { null } ?: number, agencyOf(line?.type ?: 3),
            (if (far) line?.fromCity else line?.from).orEmpty(), (if (far) line?.toCity else line?.to).orEmpty(), "",
        )
    }

    // Where it was seen last: an answer kept on screen can be older than one that has come since.
    fun busArrival(bus: Bus): Transit.Arrival = latest(bus.key, bus.spot).let { spot -> Transit.Arrival(
        -1, -bus.route, tripIdOf(bus.key), 0, 0, 0, 0, 0, true,
        spot.lat, spot.lon, bus.key, spot.at, 0, -1, "", spot.bearing, spot.speed,
    ) }

    // A bus's position this many seconds old is live; to STALE_S it's an estimate; past that it may be well off.
    // Buses report every 15-40 s.
    const val FRESH_S = 90
    const val STALE_S = 210

    // How sure a live time is (1 sure, 2 fairly, 3 maybe not): by how old the bus's
    // position is.
    fun certaintyOf(d: Due, now: Long): Int {
        val age = d.spot?.let { now - it.at } ?: return 3
        return if (age < FRESH_S) 1 else if (age < STALE_S) 2 else 3
    }

    // A bus due at a stop. On its way: the plan's time and the ministry's live one. Not yet out: "not departed", at the
    // ministry's own time, which can be minutes off the timetable Kav plans with.
    fun dueArrival(
        d: Due, stopId: Int, lineId: Int = -d.route, tripId: Long = tripIdOf(d.key), planned: Long = 0, pattern: Int = -1,
        now: Long = System.currentTimeMillis() / 1000,
    ): Transit.Arrival = Transit.Arrival(
        stopId, lineId, tripId,
        if (d.underWay) planned.takeIf { it > 0 } ?: d.aimed.takeIf { it > 0 } ?: d.expected
        else d.expected.takeIf { it > 0 } ?: d.aimed.takeIf { it > 0 } ?: planned,
        if (d.underWay) d.expected else 0, 0, 0, if (d.underWay) certaintyOf(d, now) else 0, d.spot != null,
        d.spot?.lat ?: 0.0, d.spot?.lon ?: 0.0, d.key, d.spot?.at ?: 0, if (d.underWay) 0 else 3,
        pattern, d.platform, d.spot?.bearing ?: -1, d.spot?.speed ?: -1, firstUtc = d.first,
    )

    // What a trip's live layer from the ministry holds: the arrivals, and for the line's next buses at a boarding stop
    // a made-up pattern of the two stops they're known to serve.
    // left: the trips whose buses have gone by the stop, by the server (Board.past).
    class Rides(
        val live: Map<Transit.ArrivalKey, Transit.Arrival>, val patterns: Map<Int, List<Int>>,
        val left: Set<Transit.ArrivalKey> = emptySet(),
    )

    private val israel = java.util.TimeZone.getTimeZone("Asia/Jerusalem")

    fun secondOfDay(epoch: Long): Int = Math.floorMod(epoch + israel.getOffset(epoch * 1000) / 1000, 86_400L).toInt()

    // The day of the week in Israel, Sunday 0, as the timetable counts its days.
    fun dayOf(epoch: Long): Int =
        Math.floorMod(Math.floorDiv(epoch + israel.getOffset(epoch * 1000) / 1000, 86_400L) + 4, 7L).toInt()

    // Whether the timetable runs trip t the day it set out at first. A trip is in the timetable once for each set of
    // days it runs on, so the same times can be there for another day too.
    private fun runsThen(net: Net, t: Int, first: Long): Boolean =
        net.runsOn(t, dayOf(first - net.stDep[net.tripStart[t]] + 43_200))

    // The timetable's stop time at this stop of the line's trip that left its first stop at first: what the ministry
    // calls a trip by, matched to Kav's own, the one that runs that day first. -1 if it hasn't one.
    // Whether a trip the timetable has set out at second s of its day is the one that set out at first: by the clock,
    // as the ministry names most trips, or by noon less twelve hours, as a timetable counts, which the night the clocks go
    // back is an hour off the clock (the ministry names that Saturday's trips after two by it).
    internal fun startsAt(s: Int, first: Long): Boolean {
        val off = abs(s % 86_400 - secondOfDay(first))
        return off <= 60 || off >= 86_340 || abs(secondOfDay(first - s + 43_200) - 43_200) <= 60
    }

    // Of the route the ministry names, by its long name (name), where the timetable has it: both ways of a line can set
    // out the same minute.
    internal fun stopTimeOf(net: Net, stop: Int, number: String, first: Long, name: String = ""): Int {
        var found = -1
        var best = 4
        val goal = if (name.isEmpty()) 2 else 0
        for (i in net.dStart[stop] until net.dStart[stop + 1]) {
            val st = net.dConn[i]
            val t = net.tripOf(st)
            if (net.rShort[net.tripRoute[t]] != number) continue
            if (!startsAt(net.stDep[net.tripStart[t]], first)) continue
            val rank = (if (name.isNotEmpty() && net.rLong[net.tripRoute[t]] == name) 0 else 2) + if (runsThen(net, t, first)) 0 else 1
            if (rank < best) { best = rank; found = st }
            if (rank == goal) break
        }
        return found
    }

    // When the timetable has that trip leave the stop. Seconds from the timetable's midnight, or null if it hasn't.
    fun scheduledAt(net: Net, stop: Int, number: String, first: Long, name: String = ""): Int? =
        stopTimeAt(net, stop, number, first, name)?.let { net.stDep[it] }

    // The timetable's stop time of that trip at the stop, or null.
    private fun stopTimeAt(net: Net, stop: Int, number: String, first: Long, name: String = ""): Int? =
        stopTimeOf(net, stop, number, first, name).takeIf { it >= 0 }

    // The same for a train, which the timetable keeps without its number: the train trip that left its first station
    // when this one did, leaving the stop nearest when it's expected (two can set out the same minute), of those that
    // run that day first.
    fun trainAt(net: Net, stop: Int, first: Long, expected: Long): Int? {
        val due = secondOfDay(expected)
        var found: Int? = null
        var best = Int.MAX_VALUE
        for (i in net.dStart[stop] until net.dStart[stop + 1]) {
            val st = net.dConn[i]
            val t = net.tripOf(st)
            val route = net.tripRoute[t]
            if (net.rType[route] != 2 || net.rShort[route].isNotEmpty()) continue
            if (!startsAt(net.stDep[net.tripStart[t]], first)) continue
            val late = abs(Math.floorMod(net.stDep[st] - due + 43_200, 86_400) - 43_200)
            if (late > 3_600) continue
            val rank = late + if (runsThen(net, t, first)) 0 else 86_400
            if (rank < best) { best = rank; found = st }
        }
        return found
    }

    // The timetable's seconds from a train ride's first station to each of its stations (their codes, in order), by the train
    // that leaves the first one nearest that time and calls at them all; null when the timetable has none.
    fun trainClock(net: Net, stations: List<Int>, dep: Long): IntArray? {
        if (stations.size < 2 || stations.any { it <= 0 }) return null
        val due = secondOfDay(dep)
        var found = -1
        var best = 3_601
        // A station can be a stop for each of its platforms, all with its code.
        for (s in net.stopsWith(stations[0])) for (i in net.dStart[s] until net.dStart[s + 1]) {
            val st = net.dConn[i]
            val off = abs(Math.floorMod(net.stDep[st] - due + 43_200, 86_400) - 43_200)
            if (off >= best) continue
            val t = net.tripOf(st)
            if (net.rType[net.tripRoute[t]] != 2 || st + stations.size > net.tripStart[t + 1]) continue
            if (stations.indices.all { net.code[net.stStop[st + it]] == stations[it] }) { best = off; found = st }
        }
        return if (found < 0) null else IntArray(stations.size) { net.stDep[found + it] - net.stDep[found] }
    }

    // The timetable's stop time at a station of a train due there, under way or not yet out: by when it set out, else
    // by when it leaves and where its line comes from and goes. Null when the timetable can't place it.
    fun trainStopTime(net: Net, stop: Int, d: Due, line: Line?, now: Long): Int? {
        if (d.first > 0) trainAt(net, stop, d.first, d.expected)?.let { return it }
        if (d.aimed <= 0) return null
        val row = net.trainLeaving(
            stop, (d.aimed - (now - secondOfDay(now))).toInt(), dayOf(now), goesTo(line?.from.orEmpty()), goesTo(line?.to.orEmpty()),
        ) ?: return null
        return (net.dStart[stop] until net.dStart[stop + 1]).map { net.dConn[it] }.firstOrNull { net.tripOf(it) == row.trip }
    }

    // Whether the train at stop time st, which its line says goes to dest, stops at a station of one of these names
    // after the stop: on the timetable's trip, as far as dest when works end it early.
    fun reaches(net: Net, st: Int, dest: String, names: Set<String>): Boolean {
        val ends = goesTo(dest)
        val after = (st + 1 until net.tripStart[net.tripOf(st) + 1]).map { net.name[net.stStop[it]] }
        val end = after.indexOfFirst(ends).takeIf { it >= 0 && !ends(after.last()) } ?: after.lastIndex
        return after.take(end + 1).any { it in names }
    }

    // A live time on a stop's board: the timetable trip it is, and when that was due at the stop and now is, in
    // seconds from the board's midnight, as its rows count them: a trip from yesterday still running counts past it.
    // to is where a train really goes when that isn't where the timetable has it go, else null. One the timetable has no
    // trip for has trip -1, its live time for both, and to where the server has its line go. waits: a bus that hasn't set
    // out, whose time is Kav's and not a live one.
    class BoardTime(val due: Due, val trip: Int, val static: Int, val rt: Int, val to: String? = null, val waits: Boolean = false) {
        // Whether it's the trip's row at the timetable's time dep. A loop calls there twice: only a live time can be off its row.
        fun on(trip: Int, dep: Int) = this.trip == trip && abs(static - dep) <= if (waits) 60 else 2 * MOVED_S
    }

    // The buses and trains due at the stop that are under way, each on the board's row it is. now is an epoch second.
    // One the timetable hasn't (a trip it doesn't run that day, works, a change made after it was built) is on a row of
    // its own: dropped, a stop can look as if nothing there were live. Only the stop's own: a
    // station's platforms share its code, so
    // there one of a line the platform's timetable has. Not one of a line that only lets riders off at the stop: it
    // takes no one from there, as a bus at its last stop doesn't.
    // After them the buses that have gone by (Board.past), each at a time GONE_S ago on its trip's row, so the row isn't
    // one still to come; first those due, so a bus due there after all wins. Last those that haven't set out, on their
    // trips' rows, where the server times them (Board.waiting).
    fun boardTimes(net: Net, stop: Int, board: Board, now: Long): List<BoardTime> {
        val midnight = now - secondOfDay(now)
        val code = net.code.getOrElse(stop) { 0 }
        val platform = net.platform.getOrElse(stop) { "" }.isNotEmpty()
        fun own(d: Due): BoardTime? {
            if (d.stop != code || platform && !net.serves(stop, d.number) || net.onlyLetsOff(stop, d.number)) return null
            val rt = (d.expected - midnight).toInt()
            return BoardTime(d, -1, rt, rt, board.lines[d.route]?.to?.ifEmpty { null })
        }
        // The trip a bus is on and when the timetable has it there. A loop calls there twice: the call the server means, by
        // its place on the trip, else the one at about that time.
        fun call(d: Due): Pair<Int, Int>? {
            val t = net.tripOf(stopTimeAt(net, stop, d.number, d.first, board.lines[d.route]?.name.orEmpty()) ?: return null)
            fun off(st: Int) = Math.floorMod(net.stDep[st] - secondOfDay(d.aimed) + 43_200, 86_400) - 43_200
            val calls = (net.tripStart[t] until net.tripStart[t + 1]).filter { net.stStop[it] == stop }
            val st = calls.firstOrNull { it == net.tripStart[t] + d.order - 1 } ?: calls.minBy { abs(off(it)) }
            return t to (d.aimed + off(st) - midnight).toInt()
        }
        // Only this stop's: the saved stops are asked for at once, and a bus due at one isn't due at another then.
        return board.due.filter { it.stop == code && it.underWay && it.expected > 0 }.mapNotNull { d ->
            // A train is in the timetable without its number: found by when it set out instead.
            val st = stopTimeAt(net, stop, d.number, d.first, board.lines[d.route]?.name.orEmpty()) ?: trainAt(net, stop, d.first, d.expected)
                ?: return@mapNotNull own(d)
            val t = net.tripOf(st)
            val late = Math.floorMod(secondOfDay(d.expected) - net.stDep[st] % 86_400 + 43_200, 86_400) - 43_200
            val static = (d.expected - late - midnight).toInt()
            val rt = (d.expected - midnight).toInt()
            if (net.rType[net.tripRoute[t]] != 2) return@mapNotNull BoardTime(d, t, static, rt)
            // Kav's timetable is a week's, and works can move where a night's trains start or end: the ministry knows
            // where this one goes.
            val dest = board.lines[d.route]?.to.orEmpty()
            val ends = goesTo(dest)
            if (!runsThen(net, t, d.first)) {
                // Today's timetable hasn't it start then: today's train leaving at that time for the same place.
                val row = net.trainLeaving(stop, static, dayOf(now), goesTo(board.lines[d.route]?.from.orEmpty()), ends)
                    ?: return@mapNotNull own(d)
                return@mapNotNull BoardTime(d, row.trip, static, rt, row.to)
            }
            val to = net.cutShort(st, ends) ?: dest.takeIf { it.isNotEmpty() && !ends(net.name[net.tripLast(t)]) }
            BoardTime(d, t, static, rt, to)
        } + board.past.filter { it.stop == code }.mapNotNull { p ->
            val (t, static) = call(p) ?: return@mapNotNull null
            BoardTime(Due(p.stop, p.route, p.key, p.number, p.first, p.aimed, now - GONE_S, null, -1), t, static, (now - GONE_S - midnight).toInt())
        } + board.due.filter { board.waiting && it.stop == code && !it.underWay && it.expected > 0 && board.lines[it.route]?.type != 2 }.mapNotNull { d ->
            val (t, static) = call(d) ?: return@mapNotNull null
            BoardTime(d, t, static, (maxOf(d.expected, now) - midnight).toInt(), waits = true)
        }
    }

    // How long ago a bus that has left its stop is given as due there: past any clock a board is drawn at.
    internal const val GONE_S = 600L

    // Whether the timetable has the line of that number leave the stop on any day.
    private fun Net.serves(stop: Int, number: String): Boolean =
        (dStart[stop] until dStart[stop + 1]).any { rShort[tripRoute[tripOf(dConn[it])]] == number }

    // Whether a station's name in the timetable is the one the ministry names a route's end by, which can be shorter
    // ("בית שאן" for "בית שאן - דוד לוי").
    private fun goesTo(dest: String): (String) -> Boolean =
        { name -> dest.isNotEmpty() && (name.startsWith(dest) || dest.startsWith(name)) }

    // The ministry's trains at a station not yet out that end early, and their numbers and platforms, on the board's
    // rows (boardTimes places those under way). Only what it lists counts: its answers can leave out a train that runs.
    fun trainsToday(net: Net, stop: Int, board: Board, now: Long): TrainsToday {
        val midnight = now - secondOfDay(now)
        val ends = HashMap<Int, String>()
        val named = HashMap<Int, TrainName>()
        for (d in board.due) {
            val line = board.lines[d.route] ?: continue
            if (line.type != 2 || d.underWay || d.aimed <= 0) continue
            val row = net.trainLeaving(stop, (d.aimed - midnight).toInt(), dayOf(now), goesTo(line.from), goesTo(line.to))
                ?: continue
            row.to?.let { ends[row.trip] = it }
            TrainName.of(d.number, d.platform)?.let { named[row.trip] = it }
        }
        return TrainsToday(ends = ends, named = named)
    }

    // A train line's trains for its page, routes being the timetable's for it: a train has no number to ask the server
    // for its line by, so its stations are asked, and each train due at one is placed on the timetable by when it set out.
    fun trainsOn(net: Net, routes: Set<Int>, stations: List<Int>): List<Transit.Arrival> {
        val board = boardAt(stations.map { net.code[it] })
        val now = System.currentTimeMillis() / 1000
        return trainsOn(net, routes, withTrainsPlaced(net, board, withoutLostTrains(board, now) { stationAt(net, it) }, now) { emptyList() })
    }

    internal fun trainsOn(net: Net, routes: Set<Int>, due: List<Due>): List<Transit.Arrival> =
        due.filter { it.underWay && it.spot != null }.groupBy { it.key }.values.mapNotNull { rows ->
            rows.firstOrNull { d ->
                val stop = stopOfCode(net, d.stop)
                val st = if (stop >= 0) trainAt(net, stop, d.first, d.expected) else null
                st != null && net.tripRoute[net.tripOf(st)] in routes
            }
        }.map { d -> busArrival(Bus(d.key, d.route, d.spot!!)) }

    // Everything due at these stops, asked STOPS_MAX at a time.
    private fun boardAt(codes: List<Int>): Board {
        val boards = codes.filter { it > 0 }.distinct().chunked(STOPS_MAX).map { stops(it) }
        return Board(boards.flatMap { it.due }, boards.fold(HashMap<Int, Line>()) { m, b -> m.apply { putAll(b.lines) } }, 0)
    }

    private fun stationAt(net: Net, code: Int): Pair<Double, Double>? =
        stopOfCode(net, code).takeIf { it >= 0 }?.let { net.lat[it] to net.lon[it] }

    // The ministry can keep a train where it was long ago, freshly stamped, while its times stay right. A position no
    // train could reach its station from in time is dropped and the times kept. where(code) is a station's position.
    internal fun withoutLostTrains(board: Board, now: Long, where: (Int) -> Pair<Double, Double>?): List<Due> {
        val lost = board.due.filter { d ->
            val spot = d.spot ?: return@filter false
            val at = where(d.stop) ?: return@filter false
            board.lines[d.route]?.type == 2 &&
                uk.noammm.kav.ui.metres(spot.lat, spot.lon, at.first, at.second) > 5_000 + TRAIN_M_S * maxOf(0L, d.expected - now)
        }.mapTo(HashSet()) { it.key }
        if (lost.isEmpty()) return board.due
        return board.due.map { d ->
            if (d.key !in lost) d else Due(d.stop, d.route, d.key, d.number, d.first, d.aimed, d.expected, null, d.order, d.platform)
        }
    }

    // 162 km/h, faster than any train here runs.
    private const val TRAIN_M_S = 45.0

    // A train's times hold where its position may not, so trains under way are placed where their times put them
    // (trainSpot); the ministry's position stays only for one the timetable can't place. track(row) is the train's
    // track where it's known: the ministry's timetable has none for trains.
    internal fun withTrainsPlaced(
        net: Net?, board: Board, due: List<Due>, now: Long, track: (Due) -> List<Pair<Double, Double>>,
    ): List<Due> {
        if (net == null) return due
        val placed = due.filter { it.underWay && board.lines[it.route]?.type == 2 }.groupBy { it.key }
            .mapValues { (_, rows) -> trainSpot(net, rows, now, track(rows[0])) }
        return due.map { d ->
            val spot = placed[d.key] ?: return@map d
            Due(d.stop, d.route, d.key, d.number, d.first, d.aimed, d.expected, spot, d.order, d.platform)
        }
    }

    // Where a train is now, the way the operator's own "last station, next station, delay" puts it: the ministry's time
    // at the next station it's due at moves the timetable's, and the train is that far between the station it last
    // left and the next, along its track. Its positions can be stuck far behind while its times hold. rows are one
    // train's, at any of its stations; null when it can't be placed or has done its run.
    internal fun trainSpot(net: Net, rows: List<Due>, now: Long, shape: List<Pair<Double, Double>>): Spot? {
        for (d in rows.filter { it.expected > 0 }.sortedBy { it.expected }) {
            val stop = stopOfCode(net, d.stop).takeIf { it >= 0 } ?: continue
            val st = trainAt(net, stop, d.first, d.expected) ?: trainEndingAt(net, stop, d.first, d.expected) ?: continue
            val t = net.tripOf(st)
            fun at(k: Int) = d.expected + (net.stDep[k] - net.stDep[st])
            fun point(k: Int) = net.lat[net.stStop[k]] to net.lon[net.stStop[k]]
            val first = net.tripStart[t]
            val next = (first until net.tripStart[t + 1]).firstOrNull { at(it) > now } ?: return null
            if (next == first) return Spot(point(first).first, point(first).second, now)
            val f = (now - at(next - 1)).toDouble() / (at(next) - at(next - 1)).coerceAtLeast(1)
            val (p, heading) = along(shape, point(next - 1), point(next), f)
            return Spot(p.first, p.second, now, heading)
        }
        return null
    }

    // The same as trainAt for a train on its last leg, due only at the station its trip ends at, which trainAt can't find
    // it by: no departure leaves from there.
    private fun trainEndingAt(net: Net, stop: Int, first: Long, expected: Long): Int? {
        val due = secondOfDay(expected)
        var found: Int? = null
        var best = Int.MAX_VALUE
        for (t in net.trainTrips()) {
            val end = net.tripStart[t + 1] - 1
            if (end <= net.tripStart[t] || net.stStop[end] != stop) continue
            if (net.rShort[net.tripRoute[t]].isNotEmpty()) continue
            if (!startsAt(net.stDep[net.tripStart[t]], first)) continue
            val late = abs(Math.floorMod(net.stDep[end] - due + 43_200, 86_400) - 43_200)
            if (late > 3_600) continue
            val rank = late + if (runsThen(net, t, first)) 0 else 86_400
            if (rank < best) { best = rank; found = end }
        }
        return found
    }

    // A bus's stale live time from its last real position: that position, moved on along its route's shape at the
    // speed it last reported, no farther than the stop, and the trip's own timetable times from there to the stop,
    // so the estimate follows the pace of its ride rather than the time the old report gave. Null when the position,
    // the shape or the timetable can't say, so the caller keeps the plain stale rule (Transit.estimateFrom).
    fun spotEstimate(
        net: Net?, stop: Transit.StopInfo?, number: String, a: Transit.Arrival, now: Long,
        shape: List<Pair<Double, Double>>,
    ): Long? {
        if (net == null || stop == null || shape.size < 2 || !a.hasLocation || a.speed <= 2 || a.firstUtc <= 0) return null
        val age = now - a.sampleUtc
        if (age <= 0 || a.staticUtc <= 0) return null
        val code = stop.ministryCode()?.takeIf { it > 0 } ?: return null
        val netStop = stopOfCode(net, code).takeIf { it >= 0 } ?: return null
        val st = stopTimeOf(net, netStop, number, a.firstUtc).takeIf { it >= 0 } ?: return null
        val t = net.tripOf(st)
        val first = net.tripStart[t]
        val last = net.tripStart[t + 1] - 1
        if (st <= first) return null
        fun at(k: Int) = a.staticUtc + (net.stDep[k] - net.stDep[st])
        fun point(k: Int) = net.lat[net.stStop[k]] to net.lon[net.stStop[k]]
        // Metres from the shape's start, so the bus's spot and the trip's stops all sit on one line.
        val arc = DoubleArray(shape.size)
        for (i in 1 until shape.size)
            arc[i] = arc[i - 1] + uk.noammm.kav.ui.metres(shape[i - 1].first, shape[i - 1].second, shape[i].first, shape[i].second)
        fun arcOf(p: Pair<Double, Double>): Double? {
            val i = shape.indices.minBy { uk.noammm.kav.ui.metres(shape[it].first, shape[it].second, p.first, p.second) }
            // A point farther than ON_TRACK_M from the shape isn't on this run of the route.
            if (uk.noammm.kav.ui.metres(shape[i].first, shape[i].second, p.first, p.second) > ON_TRACK_M) return null
            return arc[i]
        }
        val ks = (first..last).mapNotNull { k -> arcOf(point(k))?.let { k to it } }
        val stopArc = ks.firstOrNull { it.first == st }?.second ?: return null
        // The shape against the trip's way can't move the bus on: its first stop would sit past the rider's.
        if (ks.first().second >= stopArc) return null
        val fromArc = arcOf(a.lat to a.lon) ?: return null
        // At or past the stop already, the old report is the stale rule's, not this one's.
        if (fromArc >= stopArc) return null
        // Where it has got to since its last report: as far as its speed takes it, but no farther than the stop.
        val target = minOf(fromArc + a.speed / 3.6 * age, stopArc)
        if (target >= stopArc) return now
        val before = ks.lastOrNull { it.second <= target } ?: return null
        val after = ks.firstOrNull { it.first > before.first && it.second >= target } ?: return null
        val span = after.second - before.second
        val f = if (span <= 0.0) 1.0 else (target - before.second) / span
        val atPos = at(before.first) + f * (at(after.first) - at(before.first))
        val left = at(st) - atPos
        return if (left <= 0) now else now + Math.round(left)
    }

    // The point f (0 to 1) of the way from a to b along the track, where the shape has one between them, else straight;
    // and the way it heads there, in degrees from north. The shape is a ride's, which a train doesn't reach before the
    // rider's station: a station farther than ON_TRACK_M from it isn't on it, and the way is straight, not out to the
    // shape's nearest point and back (from Nahariya across the sea to Haifa and on to Akko, for one).
    internal fun along(
        shape: List<Pair<Double, Double>>, a: Pair<Double, Double>, b: Pair<Double, Double>, f: Double,
    ): Pair<Pair<Double, Double>, Int> {
        fun apart(p: Pair<Double, Double>, q: Pair<Double, Double>) =
            uk.noammm.kav.ui.metres(p.first, p.second, q.first, q.second)
        val path = if (shape.size < 2) listOf(a, b) else {
            val ia = shape.indices.minBy { apart(shape[it], a) }
            val ib = shape.indices.minBy { apart(shape[it], b) }
            when {
                apart(shape[ia], a) > ON_TRACK_M || apart(shape[ib], b) > ON_TRACK_M -> listOf(a, b)
                ia < ib -> listOf(a) + shape.subList(ia + 1, ib) + listOf(b)
                ia > ib -> listOf(a) + shape.subList(ib + 1, ia).reversed() + listOf(b)
                else -> listOf(a, b)
            }
        }
        val legs = path.zipWithNext { p, q -> apart(p, q) }
        var left = legs.sum() * f.coerceIn(0.0, 1.0)
        for ((i, leg) in legs.withIndex()) {
            if (left > leg && i < legs.lastIndex) { left -= leg; continue }
            val g = if (leg > 0) (left / leg).coerceIn(0.0, 1.0) else 0.0
            val p = path[i]; val q = path[i + 1]
            val dy = q.first - p.first
            val dx = (q.second - p.second) * cos(Math.toRadians(p.first))
            val heading = if (dx == 0.0 && dy == 0.0) -1 else Math.floorMod(Math.toDegrees(atan2(dx, dy)).roundToInt(), 360)
            return (p.first + dy * g to p.second + (q.second - p.second) * g) to heading
        }
        return a to -1
    }

    // How near a ride's shape a station is when the shape runs through it: every station is within about 130 m of its
    // line's track.
    private const val ON_TRACK_M = 500.0

    // Whether the timetable's trip goes on from that stop time of it to the stop.
    internal fun goesOn(net: Net, st: Int?, to: Int): Boolean =
        st != null && st >= 0 && to >= 0 && (st + 1 until net.tripStart[net.tripOf(st) + 1]).any { net.stStop[it] == to }

    // How far a bus can be from every stop of a trip and still be on it: beyond this it's another town's line that
    // shares its number.
    private const val ON_TRIP_M = 1_500.0

    // The timetable's trip of this line that left its first stop at first, among those that pass the bus: of the route the
    // ministry names when the timetable has that name, then of the line's kind (type, -1 when not known), one that runs that
    // day first (Friday's trip at two can have other stops than Sunday's), then the one nearest the bus. -1 if it hasn't the trip, rather than another line's of that number.
    private fun tripFor(net: Net, number: String, name: String, first: Long, lat: Double, lon: Double, type: Int, exactName: Boolean): Int {
        fun away(t: Int) = (net.tripStart[t] until net.tripStart[t + 1]).minOf { k ->
            val s = net.stStop[k]
            uk.noammm.kav.ui.metres(lat, lon, net.lat[s], net.lon[s])
        }
        val trips = net.tripsOf(net.rShort.indices.filter { net.rShort[it] == number })
        val near = trips.filter { t ->
            startsAt(net.stDep[net.tripStart[t]], first) && away(t) <= ON_TRIP_M
        }
        val named = near.filter { name.isNotEmpty() && net.rLong[net.tripRoute[it]] == name }.ifEmpty { if (exactName) emptyList() else near }
        fun kind(t: Int) = type < 0 || net.rType[net.tripRoute[t]] == type
        val best = compareBy<Int>({ !runsThen(net, it, first) }, ::away)
        return named.filter(::kind).ifEmpty { named }.minWithOrNull(best)
            // A trip the timetable hasn't then (the ministry runs some Saturday nights it has none of): any trip of the
            // bus's own line by its full name, which stops where it does, the one passing nearest.
            ?: trips.filter { t -> name.isNotEmpty() && net.rLong[net.tripRoute[t]] == name && kind(t) }.filter { away(it) <= ON_TRIP_M }.minWithOrNull(best)
            ?: -1
    }

    // The trip's stops, in order; none for -1.
    internal fun stopsOf(net: Net, trip: Int): List<Int> =
        if (trip < 0) emptyList() else (net.tripStart[trip] until net.tripStart[trip + 1]).map { net.stStop[it] }

    fun tripStops(net: Net, number: String, name: String, first: Long, lat: Double, lon: Double, type: Int = -1, exactName: Boolean = false): List<Int> =
        stopsOf(net, tripFor(net, number, name, first, lat, lon, type, exactName))

    // A selected departure may have no GPS yet, or be on an expressway far from its next stop.
    // Its boarding stop and its own route's first point are both timetable locations.
    internal fun mapTrip(net: Net, line: Line, first: Long, boarding: Pair<Double, Double>?,
                         bus: Pair<Double, Double>?, origin: Pair<Double, Double>?): Int {
        val anchor = boarding ?: bus ?: origin ?: return -1
        val matched = tripFor(net, line.number, line.name, first, anchor.first, anchor.second, line.type,
            exactName = origin != null && line.name.isNotEmpty())
        if (matched >= 0 || origin == null || origin == anchor || line.name.isBlank()) return matched
        return tripFor(net, line.number, line.name, first, origin.first, origin.second, line.type, exactName = true)
    }

    // A trip's rides as its live layer has them, from the ministry: each ride's own bus, the one
    // the timetable has leave the boarding stop when the plan says, timed where the rider boards and, on the trip being
    // taken, at every stop of the ride, as are the line's other buses. A ride whose own bus can't be told apart keeps
    // its plan's time, and the line's next buses still give its departures.
    // board: what's due at a list of stops, by their codes, from the server live locations come from.
    fun rideArrivals(
        list: List<Transit.Itinerary>, stops: Map<Int, Transit.StopInfo>, lines: Map<Int, Transit.LineInfo>,
        ending: Boolean, net: Net?, board: (List<Int>) -> Board = { KavLive.stops(it) },
    ): Rides {
        // A plan's ride time already counts the delay expected; the timetable's own time for it is in its departures.
        val rides = list.flatMap { i ->
            val deps = i.legs.flatMap { it.options }.flatMap { it.nextDeps }
            i.rides.flatMap { it.options }.filter { it.kind == Transit.LegKind.RIDE && it.tripId != 0L && it.fromStop > 0 }
                .map { ride -> ride to deps.firstOrNull { it.tripId == ride.tripId && it.staticUtc > 0 }?.staticUtc }
        }.distinctBy { Triple(it.first.fromStop, it.first.tripId, it.first.toStop) }
        val codes = rides.flatMap { (r, _) -> listOf(r.fromStop) + if (ending) r.stops.drop(1) else emptyList() }
            .map { stopCodeOf(stops, it) }.filter { it > 0 }.distinct()
        if (codes.isEmpty()) return Rides(emptyMap(), emptyMap())
        // A long ride's stops take several requests: all at once, rather than each waiting on the last.
        val chunks = codes.chunked(STOPS_MAX)
        val boards = if (chunks.size == 1) listOf(board(chunks[0])) else {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(chunks.size, 4))
            try {
                chunks.map { c -> pool.submit<Board> { board(c) } }.map { it.get() }
            } catch (e: java.util.concurrent.ExecutionException) {
                throw e.cause ?: e
            } finally {
                pool.shutdown()
            }
        }
        val all = Board(boards.flatMap { it.due }, boards.fold(HashMap<Int, Line>()) { m, b -> m.apply { putAll(b.lines) } }, 0,
            boards.flatMap { it.past })
        // The line's departures each ride's card lists, from the wait before it.
        val waits = list.flatMap { i -> i.legs.filter { it.kind == Transit.LegKind.WAIT }.flatMap { it.options } }
        return rideArrivals(rides, all, stops, lines, ending, net, System.currentTimeMillis() / 1000) { ride ->
            waits.filter { it.lineId == ride.lineId && it.fromStop == ride.fromStop }.flatMap { it.nextDeps }
        }
    }

    private fun stopCodeOf(stops: Map<Int, Transit.StopInfo>, stop: Int) =
        stops[stop]?.ministryCode() ?: 0

    // The same from what the ministry has due at the rides' stops: rides each with the timetable's time for it, if known;
    // others(ride), the line's departures its card lists.
    internal fun rideArrivals(
        rides: List<Pair<Transit.Leg, Long?>>, board: Board, stops: Map<Int, Transit.StopInfo>,
        lines: Map<Int, Transit.LineInfo>, ending: Boolean, net: Net?, now: Long,
        others: (Transit.Leg) -> List<Transit.Departure> = { emptyList() },
    ): Rides {
        fun codeOf(stop: Int) = stopCodeOf(stops, stop)
        // A train on a ride follows the track the plan draws for it.
        val tracks = rides.associate { (ride, _) -> ride.shortName.ifBlank { lines[ride.lineId]?.number.orEmpty() }.trim() to ride.shape }
        val due = withTrainsPlaced(net, board, withoutLostTrains(board, now) { code ->
            net?.let { stationAt(it, code) } ?: stops.values.firstOrNull { it.ministryCode() == code }?.point
        }, now) { tracks[it.number].orEmpty() }
        val out = LinkedHashMap<Transit.ArrivalKey, Transit.Arrival>()
        val patterns = HashMap<Int, List<Int>>()
        // Each ride's own bus, there under its plan's trip: not again among its line's others (one bus shown twice).
        val owned = ArrayList<Triple<Int, Due, Int>>()
        val left = HashSet<Transit.ArrivalKey>()
        for ((ride, timetabled) in rides) {
            // A ride hours from now, another day's maybe: the buses due now aren't its.
            if (ride.dep - now > FAR || now - ride.arr > FAR) continue
            val code = codeOf(ride.fromStop)
            val number = ride.shortName.ifBlank { lines[ride.lineId]?.number.orEmpty() }.trim()
            if (code <= 0 || number.isEmpty()) continue
            val stop = net?.let { stopOfCode(it, code) } ?: -1
            val planned = secondOfDay(timetabled ?: ride.dep)
            // Without the timetable's time, the plan's own is within the expected delay of it.
            val slack = if (timetabled != null) 120 else 1200
            val same = sameLine(due, code, ride, number)
            // The timetable keeps a train without its number: it's found by when it set out and is due instead. A train
            // Kav planned is one by its line's kind too, once the board no longer has it.
            val train = (KavPlan.routeOf(ride.lineId)?.let { board.lines[it] } ?: same.firstOrNull()?.let { board.lines[it.route] })?.type == 2 ||
                lines[ride.lineId]?.agencyId?.let(KavPlan::typeOf) == 2
            val atStop = { d: Due ->
                if (net == null || stop < 0) null else if (train) trainAt(net, stop, d.first, d.expected)
                else stopTimeAt(net, stop, number, d.first, board.lines[d.route]?.name.orEmpty())
            }
            val (bus, ridden) = riderBus(ride, same, chooseBus(same, planned, slack, ride.dep, net != null && stop >= 0 && net.hasTripAt(stop, number, planned)) { d ->
                atStop(d)?.let { net!!.stDep[it] }
            }, now)
            // The plan's trips of the line gone by that stop: its own, found as its bus is, and its card's others, by the
            // planner's time there, which both have.
            val gone = sameLine(board.past, code, ride, number).filter { p -> same.none { sameTrip(it, p) } }
            if (bus == null && timetabled != null && chooseBus(gone, planned, 60, ride.dep) { d -> atStop(d)?.let { net!!.stDep[it] } } != null)
                left += Transit.ArrivalKey(ride.fromStop, ride.tripId)
            if (gone.isNotEmpty()) for (d in others(ride)) {
                if (d.tripId != 0L && d.tripId != ride.tripId && gone.any { abs(it.aimed - d.staticUtc) <= 60 })
                    left += Transit.ArrivalKey(ride.fromStop, d.tripId)
            }
            // The line's buses that go on to where the rider gets off: the plan's own bus's route, and any route the
            // timetable has get there, even once the plan's bus has gone.
            val to = net?.let { stopOfCode(it, codeOf(ride.toStop)) } ?: -1
            val routes = (same.map { it.route } + listOfNotNull(ridden?.route)).distinct().filter { route ->
                route == ridden?.route || net != null && same.any { it.route == route && goesOn(net, atStop(it), to) }
            }
            // A train line's other trains are routes of their own, which sameLine leaves out: those its card lists are its
            // trains between the same two ends under way, due at the stop then and going on to where the rider gets off.
            val runs = if (!train || net == null || stop < 0) emptyList() else {
                val plan = lines[ride.lineId]
                val free = due.filter { d ->
                    val line = board.lines[d.route]
                    d.stop == code && d.underWay && d.route !in routes && line != null && line.type == 2 &&
                        line.from == plan?.origin && line.to == plan?.destination &&
                        goesOn(net, trainAt(net, stop, d.first, d.expected), to)
                }.toMutableList()
                others(ride).filter { it.tripId != 0L && it.tripId != ride.tripId }.sortedBy { it.timeUtc }.mapNotNull { p ->
                    free.filter { abs(it.expected - p.timeUtc) <= 120 }.minByOrNull { abs(it.expected - p.timeUtc) }
                        ?.also { free.remove(it) }?.let { p.tripId to it }
                }
            }
            if (routes.isEmpty() && runs.isEmpty()) continue
            // One made-up pattern a line at the stop, naming every stop its rides from there get off at: a pattern a
            // ride kept the last ride's stop, and the line's buses went from the other routes boarding there.
            val pattern = -2 - Math.floorMod(ride.fromStop.toLong() * 1_000_003 + ride.lineId, 1_000_000_000L).toInt()
            patterns[pattern] = ((patterns[pattern] ?: listOf(ride.fromStop)) + ride.toStop).distinct()
            // The next ones the rider could take instead.
            for (other in same.filter { it.route in routes && !sameTrip(it, ridden) }.sortedByDescending(::passes)) {
                out[Transit.ArrivalKey(ride.fromStop, tripIdOf(other.key))] =
                    dueArrival(other, ride.fromStop, ride.lineId, pattern = pattern)
            }
            for ((trip, d) in runs) out[Transit.ArrivalKey(ride.fromStop, trip)] = dueArrival(d, ride.fromStop, ride.lineId, trip, pattern = pattern)
            if (ending) for (id in ride.stops.drop(1)) {
                val at = codeOf(id).takeIf { it > 0 } ?: continue
                // A bus that comes by the stop again on its way back is listed for both, and the last one here is kept: the first
                // after the rider gets on. The other had the arrival 47 minutes late.
                val on = { d: Due -> if (sameTrip(d, ridden)) bus?.let(::passes) else same.filter { sameTrip(it, d) }.minOfOrNull(::passes) }
                for (d in due.filter { it.stop == at && it.route in routes && (it.route > 0 || it.number == number) }
                    .sortedWith(compareBy({ passes(it) >= (on(it) ?: 0) }, { -passes(it) }))) {
                    val mine = sameTrip(d, ridden)
                    val trip = if (mine) ride.tripId else tripIdOf(d.key)
                    // Its timetable time there: the plan's own time, less the delay the plan already counts.
                    val aimed = if (mine && id == ride.toStop) ride.arr + (timetabled ?: ride.dep) - ride.dep else 0
                    out[Transit.ArrivalKey(id, trip)] = dueArrival(d, id, ride.lineId, trip, aimed)
                }
            }
            if (bus == null) continue
            owned += Triple(ride.fromStop, bus, ride.lineId)
            out[Transit.ArrivalKey(ride.fromStop, ride.tripId)] =
                dueArrival(bus, ride.fromStop, ride.lineId, ride.tripId, timetabled ?: ride.dep, pattern)
            if (bus.platform.isNotBlank()) {
                if (platformsSeen.size > 500) platformsSeen.clear()
                platformsSeen[Transit.ArrivalKey(ride.fromStop, ride.tripId)] = ride.dep to bus.platform
            }
        }
        for ((stop, bus, line) in owned) {
            val key = Transit.ArrivalKey(stop, tripIdOf(bus.key))
            if (out[key]?.lineId == line) out.remove(key)
        }
        return Rides(out, patterns, left)
    }

    // The platform each ride last had live. A station's board drops a train as it comes in, and its platform with it,
    // while the train stands there and the rider is on the way to it. With when it leaves: the same train is the same
    // trip every day, and another day's platform says nothing of today's.
    private val platformsSeen = java.util.concurrent.ConcurrentHashMap<Transit.ArrivalKey, Pair<Long, String>>()
    fun platformSeen(ride: Transit.Leg): String? = platformsSeen[Transit.ArrivalKey(ride.fromStop, ride.tripId)]
        ?.takeIf { (dep, _) -> abs(dep - ride.dep) < 43_200 }?.second

    // When a bus comes by a stop, for the soonest of two times to be the one kept.
    private fun passes(d: Due) = if (d.expected > 0) d.expected else Long.MAX_VALUE

    // How far from now a ride can be and still be the buses due now.
    private const val FAR = 7_200L

    // The buses due at a ride's stop on its line. A ride Kav planned names the ministry's own route, which also finds a
    // train, whose plan names its route rather than the train's number; any other goes by the line's number.
    internal fun sameLine(due: List<Due>, code: Int, ride: Transit.Leg, number: String): List<Due> {
        val route = KavPlan.routeOf(ride.lineId)
        return due.filter { it.stop == code && if (route != null && it.route > 0) it.route == route else it.number == number }
    }

    // The plan's own bus among those due at its stop, by when the timetable has it there: Kav's timetable, else the
    // ministry's own time from before it set out. Failing that (a trip Kav's timetable lacks, trains mostly, or a plan
    // whose time is the planner's predicted one, read before Kav's timetable had loaded) it goes by its live time against
    // the plan's, which counts the delay expected. Times of day alone took last night's 00:09 for tonight's, which the stop
    // lists too: a bus due half a day or more from the plan's time is another day's. listed: the timetable has a trip of
    // the line at the plan's time, so a bus it has at another time is another trip, however near the plan's time it comes.
    internal fun chooseBus(all: List<Due>, planned: Int, slack: Int, dep: Long, listed: Boolean = false, scheduled: (Due) -> Int?): Due? {
        val same = all.filter { it.expected <= 0 || abs(it.expected - dep) < 43_200 }
        fun gap(d: Due) = (scheduled(d) ?: d.aimed.takeIf { it > 0 }?.let(::secondOfDay))
            ?.let { abs(Math.floorMod(it - planned + 43_200, 86_400) - 43_200) }
        val timed = same.mapNotNull { d -> gap(d)?.let { d to it } }
        timed.minByOrNull { it.second }?.takeIf { it.second <= slack }?.let { return it.first }
        return same.filter { it.expected > 0 && !(listed && scheduled(it) != null) }.minByOrNull { abs(it.expected - dep) }
            ?.takeIf { abs(it.expected - dep) <= 300 }
    }

    private fun Net.hasTripAt(stop: Int, number: String, at: Int): Boolean = (dStart[stop] until dStart[stop + 1]).any {
        abs(stDep[dConn[it]] % 86_400 - at) < 60 && rShort[tripRoute[tripOf(dConn[it])]] == number
    }

    // The bus each ride was found to take, by where the rider boards and the plan's trip, kept until two hours after
    // the ride was to end.
    private val taken = HashMap<Pair<Int, Long>, Pair<Due, Long>>()

    // The rider's bus on a ride: the one chosen among those due where they board, else the one found there before.
    // Once it has left that stop the ministry lists it there no more, and it's still the rider's at the stops after: no
    // other bus takes its place. The bus as it's due where they board, if it still is, and the rider's bus.
    internal fun riderBus(ride: Transit.Leg, same: List<Due>, chosen: Due?, now: Long): Pair<Due?, Due?> {
        val id = ride.fromStop to ride.tripId
        synchronized(taken) {
            taken.values.removeAll { it.second < now }
            val known = taken[id]?.first
            if (known != null && same.none { sameTrip(it, known) }) return null to known
            val bus = chosen ?: same.firstOrNull { sameTrip(it, known) }
            if (bus != null) taken[id] = bus to maxOf(ride.dep, ride.arr) + 7_200
            return bus to bus
        }
    }

    // The same buses for a trip read back from its file, by the live times kept with it, which name their runs: started again by
    // Android in the middle of a ride, Kav had no live time for the rest of it, as the bus had left the stop it's found at.
    internal fun riddenBefore(trip: Transit.Itinerary, live: Collection<Transit.Arrival>) = synchronized(taken) {
        for (ride in trip.rides.flatMap { it.options }) {
            val bus = live.firstOrNull { it.tripId == ride.tripId && it.stopId in ride.stops && it.firstUtc > 0 } ?: continue
            val route = routeOf(bus.vehicleId) ?: continue
            taken.putIfAbsent(ride.fromStop to ride.tripId, Due(bus.stopId, route, bus.vehicleId, "", bus.firstUtc, 0, 0, null, -1) to maxOf(ride.dep, ride.arr) + 7_200)
        }
    }

    // A bus is its trip, the route and when it set out: its key also names the vehicle, which the ministry may not have
    // named yet, and a trip can come with another vehicle's reports at another stop.
    private fun sameTrip(d: Due, other: Due?) = other != null && d.route == other.route && d.first == other.first

    // The stop in Kav's timetable with this code, or -1.
    fun stopOfCode(net: Net, code: Int): Int = if (code <= 0) -1 else net.stopsWith(code).firstOrNull() ?: -1

    // The newer of the two positions. The arrival's own, placed on its route, stays when it's the same report, which
    // still gets the heading and speed only the ministry gives.
    fun fresher(a: Transit.Arrival, spots: Map<String, Spot>): Transit.Arrival {
        if (!a.hasLocation) return a
        val s = spots[a.vehicleId] ?: return a
        return when {
            s.at > a.sampleUtc -> a.movedTo(s.lat, s.lon, s.at, s.bearing, s.speed)
            s.at == a.sampleUtc -> a.movedTo(a.lat, a.lon, a.sampleUtc, s.bearing, s.speed)
            else -> a
        }
    }

    fun fresher(live: Map<Transit.ArrivalKey, Transit.Arrival>, spots: Map<String, Spot>): Map<Transit.ArrivalKey, Transit.Arrival> =
        if (spots.isEmpty()) live else live.mapValues { fresher(it.value, spots) }

    // An active trip can get the exact vehicle's position from its route's feed even when the stop's arrival only
    // carries a time. Fill it only for an under-way, non-canceled arrival with a recent report under the same full
    // vehicle key. A different vehicle on the same numbered line or route does not stand for this one.
    internal fun tripPosition(a: Transit.Arrival, spots: Map<String, Spot>, now: Long): Transit.Arrival {
        if (a.hasLocation) return fresher(a, spots)
        val route = routeOf(a.vehicleId) ?: return a
        if (a.status == 3 || a.vehicleStatus != 0 || KavPlan.routeOf(a.lineId) != route || a.vehicleId.endsWith("_")) return a
        val s = spots[a.vehicleId] ?: return a
        if (s.at <= 0L || now - s.at >= FRESH_S ||
            s.lat == 0.0 || s.lon == 0.0 || s.lat !in -90.0..90.0 || s.lon !in -180.0..180.0) return a
        return a.movedTo(s.lat, s.lon, s.at, s.bearing, s.speed, tracked = true)
    }

    // A ride's bus or train where the server's answer for its route (spots) has it, when its live time came without a
    // position: its trip, by key. With no live time at all, as for a train that has left the rider's station, the run
    // of the route that set out last before the ride (dep), each train run being a route of its own.
    fun followed(a: Transit.Arrival?, spots: Map<String, Spot>, route: Int, dep: Long): Transit.Arrival? {
        if (a?.hasLocation == true) return a
        if (a != null) return spots[a.vehicleId]?.let { s -> a.movedTo(s.lat, s.lon, s.at, s.bearing, s.speed, tracked = true) } ?: a
        val run = spots.keys.filter { routeOf(it) == route }
            .mapNotNull { k -> firstOf(k)?.takeIf { it <= dep }?.let { k to it } }.maxByOrNull { it.second }?.first ?: return null
        return busArrival(Bus(run, route, spots.getValue(run)))
    }
}
