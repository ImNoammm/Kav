package uk.noammm.kav

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.KavPlan
import uk.noammm.kav.data.RiderProxy
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.TripShare
import uk.noammm.kav.ext.TripEvents
import uk.noammm.kav.ext.with
import uk.noammm.kav.ui.Favourite
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.aboard
import uk.noammm.kav.ui.busOn
import uk.noammm.kav.ui.clockFormat
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.distanceToPath
import uk.noammm.kav.ui.endLabel
import uk.noammm.kav.ui.isFresh
import uk.noammm.kav.ui.leftAt
import uk.noammm.kav.ui.metres
import uk.noammm.kav.ui.realName
import uk.noammm.kav.ui.riderTrip
import uk.noammm.kav.ui.routeTints
import uk.noammm.kav.ui.sharedNames
import uk.noammm.kav.ui.slack
import uk.noammm.kav.ui.steps
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Share live: the trip under way, followed by whoever has its link, until the rider gets there. The link's page shows
// where the rider is (or their bus) and when they'll arrive.
//
// It asks for nothing more of the phone than the trip already does: no position of its own, only the ones the trip
// takes (TripService's, or the screen's), read as each trip tick reads them. An update is sent only when something a
// follower sees has changed: the step, the arrival's minute, the rider's place by more than MOVED_M, or getting off the
// bus. On board, the rider's own place isn't sent at all: the page follows the bus by its route, which the server has
// anyway. With nothing new, one HEARTBEAT_S apart says the phone is still there.
//
// The trip and every update are locked on the phone (AES-GCM) with a key that goes only in the link, after its "#",
// which browsers don't send: Kav's server keeps what it can't read. It ends by itself as the trip does: at the
// destination its page says it arrived for ARRIVED_KEPT_S, with no place in it; ended any other way, it's gone at once.
// The rider revokes it whenever they like: from Home, its notification or the Share sheet. Or ahead of time, by choosing
// when it's revoked (revokeIn): the server is told that time too and ends the link then, with the phone off or Kav closed.
// The screens say a link is gone only once the server has: until then it's the one being ended (left).
object LiveShare {
    // Where the link is and what makes it work: the server, its id and the token that changes and ends it there, the
    // key that locks it, and which trip it's for: the trip shared and each planned again from it on the way, kept here
    // as a trip kept on the phone doesn't remember what it was planned again from.
    internal class Share(
        val server: String, val url: String, val id: String, val token: String, val key: ByteArray, val trips: MutableSet<String>,
        var plan: String,
        // Where the trip goes, as the rider calls it: for their own screens, never sent.
        var to: String = "",
        // The rider's choice of when it's revoked: after so many minutes, 0 when they arrive, and the time that is, else 0.
        var minutes: Int = 0, var endsAt: Long = 0,
        // When the server ends it by itself, as last told to it; 0 for a link kept by a Kav that didn't note it.
        var until: Long = 0,
        // The latest end the server may hold: a time it was told whose answer never came counts too. 0 when that isn't known.
        var latest: Long = until,
        var sentAt: Long = 0, var sent: String = "", var place: Pair<Double, Double>? = null, var eta: Long = 0,
        // After an update that didn't get through (offline), not tried again before this.
        var retryAt: Long = 0,
        // When one was last sent, or tried.
        var triedAt: Long = 0,
    ) {
        fun json(): JSONObject = JSONObject().put("server", server).put("url", url).put("id", id).put("token", token)
            .put("key", b64(key)).put("trips", JSONArray(trips.toList())).put("plan", plan)
            .put("to", to).put("minutes", minutes).put("endsAt", endsAt).put("until", until).put("latest", latest)

        // The time the rider chose has come.
        fun over(now: Long) = endsAt in 1..now

        companion object {
            fun of(o: JSONObject) = Share(
                o.getString("server"), o.getString("url"), o.getString("id"), o.getString("token"),
                Base64.getUrlDecoder().decode(o.getString("key")),
                o.getJSONArray("trips").let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) } }, o.optString("plan"),
                o.optString("to"), o.optInt("minutes"), o.optLong("endsAt"), o.optLong("until"), o.optLong("latest"),
            )
        }
    }

    // The live link as the screens show it: where its trip goes, and when it's revoked. ending: not on any more, but the
    // server hasn't said it's gone yet. stuck: it couldn't be told (offline), and is told again by itself.
    data class Link(val to: String, val minutes: Int, val endsAt: Long, val arrive: Long, val ending: Boolean, val stuck: Boolean)

    var link by mutableStateOf<Link?>(null)
        private set

    // Whether a live link is on: someone with it sees where the rider is.
    val on: Boolean get() = link?.ending == false

    // Whether the server links are made on (TripShare.server) follows trips, and lets their pages and updates through: one
    // that does says a link that never was is gone. Any other answer (an older server, or none) isn't kept, and is asked again.
    private var follows by mutableStateOf<String?>(null)
    val offered: Boolean get() = on || follows == TripShare.server

    // Off the main thread: it asks the network.
    fun look() {
        val at = TripShare.server
        if (follows == at) return
        val said = runCatching { open(at, "/api/live/${"0".repeat(16)}/now", null) {}.first }.getOrDefault(0)
        if (said == 410) main.post { follows = at }
    }

    private var share: Share? = null
    // The link being ended, until the server has said it's gone, and whether it couldn't be told.
    private var left: Share? = null
    private var stuck = false
    private var loaded = false
    // What the last tick saw: the step's kind and the trip's arrival, which tell a trip that ended by arriving.
    @Volatile private var lastKind = ""
    @Volatile private var lastArr = 0L
    // When the trip gets there by the last tick, for the screens to say which comes first.
    @Volatile private var lastEta = 0L
    // Where the rider was last seen off the bus their trip has them on; null while they're on it.
    @Volatile private var offAt: Fix? = null
    @Volatile private var busy = false
    @Volatile private var endingAt = 0L
    private var watching = false
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "kav-live-share").apply { isDaemon = true } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val random = SecureRandom()

    private fun store(ctx: Context) = ctx.applicationContext.getSharedPreferences("live-share", Context.MODE_PRIVATE)

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        share = store(ctx).getString("share", null)?.let { runCatching { Share.of(JSONObject(it)) }.getOrNull() }
        // One that wasn't told its end before Kav closed is told now, an arrival that wasn't said with it.
        left = store(ctx).getString("ending", null)?.let { runCatching { Share.of(JSONObject(it)) }.getOrNull() }
        left?.let { store(ctx).edit().putString("ending", it.json().toString()).apply() }
        stuck = left != null
        // Its time came while Kav was closed.
        share?.takeIf { it.over(System.currentTimeMillis() / 1000) }?.let { leave(ctx, it) }
        show()
        // Kav, or the phone, was closed and opened again: its notification with it.
        if (share != null) notice(ctx)
    }

    // The screens' link, as it stands now. Holding lock.
    private fun show() {
        val s = share ?: left
        val l = s?.let { Link(it.to, it.minutes, it.endsAt, lastEta / 60 * 60, share == null, share == null && stuck) }
        main.post { link = l }
    }

    // No longer on: the one being ended from here. Holding lock.
    private fun leave(ctx: Context, s: Share) {
        share = null
        left = s
        stuck = false
        // Kept to end until it's ended, should Kav close before it is (the notification's Stop sharing, with Kav in the background).
        store(ctx).edit().remove("share").putString("ending", s.json().toString()).commit()
        show()
    }

    private fun keep(ctx: Context, s: Share?) {
        share = s
        store(ctx).edit().apply {
            if (s == null) remove("share") else putString("share", s.json().toString())
        }.apply()
        show()
    }

    // The link for this trip, made on Kav's server (or the rider's own, as trip links are: TripShare.server), and the
    // message that sends it: where to and when, which Kav writes itself as the link's page can't say it to a chat. Off
    // the main thread: it asks the network. A trip shared already gives the same link again. now: the trip under way, asked
    // again once the link is made, as the trip may have ended meanwhile. minutes: when it's revoked (revokeIn).
    fun start(ctx: Context, minutes: Int, step: Int, fix: Fix?, now: () -> ActiveJourney?): String {
        val j = checkNotNull(now()) { "No trip under way" }
        synchronized(lock) {
            load(ctx)
            share?.takeIf { belongs(it, j) }?.let { return messageFor(ctx, j, step, fix, it.url) }
        }
        // A link left from another trip ends before this one's is made, and is gone for certain: there's one place for the
        // one being ended.
        stop(ctx)
        synchronized(lock) { left }?.let { end(ctx, it) }
        check(synchronized(lock) { left } == null) { "The link before this one isn't ended yet" }
        val key = ByteArray(32).also(random::nextBytes)
        val plan = plan(ctx, j)
        val at = TripShare.server
        val endsAt = revokeTime(minutes, System.currentTimeMillis() / 1000)
        val until = liveUntil(endsAt, j.cutTrip().arr)
        val made = request(at, "/api/live", JSONObject().put("plan", seal(key, plan.toString(), "plan")).put("until", until), signed = true)
        val id = made.getString("id")
        val site = made.getString("url").substringBeforeLast("/f/")
        require(id.matches(Regex("[A-Za-z0-9]{16}")) && site == TripShare.linkSite(at)) { "Not a live link of this server" }
        val url = "$site/f/$id#${b64(key)}"
        val s = Share(at, url, id, made.getString("token"), key, mutableSetOf(tripKey(j.trip)), planKey(j), j.endLabel(), minutes, endsAt, until)
        val text = messageFor(ctx, j, step, fix, url)
        lastKind = ""; lastArr = 0L; offAt = null
        lastEta = journeyArrival(j, j.steps(), step, fix, System.currentTimeMillis() / 1000)
        synchronized(lock) { keep(ctx, s) }
        if (now()?.let { belongs(s, it) } != true) { stop(ctx); error("The trip ended") }
        notice(ctx)
        // The first update at once, so the page has something to say from the first look.
        tick(ctx, j, step, fix)
        return text
    }

    // When the link that is on is revoked: so many minutes from now, or when they arrive (0). The server hears it with the
    // next update, which is due at once (tick).
    fun revokeIn(ctx: Context, minutes: Int) {
        synchronized(lock) {
            load(ctx)
            val s = share ?: return
            s.minutes = minutes
            s.endsAt = revokeTime(minutes, System.currentTimeMillis() / 1000)
            s.retryAt = 0
            keep(ctx, s)
        }
        notice(ctx)
    }

    // Each trip tick, with Kav on screen or not (MainActivity's trip loop, TripService's tick), off the main thread.
    fun tick(ctx: Context, j: ActiveJourney, step: Int, fix: Fix?) {
        val s = synchronized(lock) { load(ctx); share } ?: run { ending(ctx); return }
        if (!belongs(s, j)) { tripGone(ctx); return }
        val now = System.currentTimeMillis() / 1000
        if (s.over(now)) { stop(ctx); return }
        val to = j.endLabel()
        synchronized(lock) { if ((s.trips.add(tripKey(j.trip)) or (s.to != to)) && share === s) { s.to = to; keep(ctx, s) } }
        val status = runCatching { status(j, step, fix, now, Prefs.favourites(ctx)) }.getOrNull() ?: return
        lastKind = status.optString("kind"); lastArr = j.cutTrip().arr
        status.optLong("eta").let { if (it / 60 != lastEta / 60) { lastEta = it; synchronized(lock) { show() } } }
        if (busy || now < s.retryAt) return
        val plan = planKey(j)
        val until = liveUntil(s.endsAt, j.cutTrip().arr)
        // The server never puts an end sooner than a minute from when it hears of it: one that close stays as it was told.
        val newUntil = until != s.until && until > now + UNTIL_SOONEST_S
        val due = synchronized(lock) {
            // What a follower reads; when they arrive, where they are and where the bus is, apart.
            val said = status.toString().let { JSONObject(it).apply { remove("at"); remove("me"); remove("bus"); remove("eta") } }
            val eta = status.optLong("eta")
            val busNow = status.optJSONObject("bus")?.optString("journey").orEmpty()
            val seen = said.toString() + busNow
            val me = status.optJSONArray("me")?.let { it.getDouble(0) to it.getDouble(1) }
            val moved = me != null && (s.place == null || metres(me.first, me.second, s.place!!.first, s.place!!.second) > MOVED_M)
            val gap = now - s.sentAt
            when {
                plan != s.plan -> true
                newUntil -> gap >= CHANGED_GAP_S
                seen != s.sent -> gap >= CHANGED_GAP_S
                (me == null) != (s.place == null) -> gap >= CHANGED_GAP_S
                // Moved on, or the arrival by a couple of minutes: an estimate that wavers by one isn't news.
                moved || kotlin.math.abs(eta - s.eta) >= ETA_MOVED_S -> gap >= MOVED_GAP_S
                else -> gap >= HEARTBEAT_S
            }.also { if (it) { s.sent = seen; s.place = me; s.eta = eta; s.sentAt = now; s.triedAt = now } }
        }
        if (!due) return
        // The trip planned again on the way: its page gets the new one. One that can't be read isn't tried each tick.
        val newPlan = if (plan != s.plan) runCatching { plan(ctx, j) }.getOrNull().also { if (it == null) s.plan = plan } else null
        busy = true
        val awake = awake(ctx)
        worker.execute {
            try {
                // Stopped, or arrived, since: nothing of where the rider was goes after that.
                if (synchronized(lock) { share !== s }) return@execute
                val body = JSONObject().put("status", seal(s.key, status.toString(), "status"))
                // Left out, the server keeps the one it has.
                if (newUntil) {
                    body.put("until", until)
                    synchronized(lock) { if (s.latest > 0 && s.latest < until) { s.latest = until; if (share === s) keep(ctx, s) } }
                }
                if (newPlan != null) body.put("plan", seal(s.key, newPlan.toString(), "plan"))
                val answer = send(s, "/api/live/${s.id}", body)
                when {
                    answer == 404 -> gone(ctx, s)
                    answer in 200..299 && (newPlan != null || newUntil) -> synchronized(lock) {
                        if (newPlan != null) s.plan = plan
                        if (newUntil) { s.until = until; s.latest = until }
                        if (share === s) keep(ctx, s)
                    }
                    answer !in 200..299 -> later(s, now)
                }
            } catch (e: Exception) {
                later(s, now)
            } finally { busy = false; rest(awake) }
        }
    }

    // How many seconds until the page is due a word even with nothing new, for the phone to be woken then; null when no link is
    // on. An update that didn't get through waits for the trip's next position before that. The time the rider chose, when
    // that comes first: the last one.
    fun beatIn(): Long? = synchronized(lock) { share?.let { beatIn(it.triedAt, it.endsAt, System.currentTimeMillis() / 1000) } }

    internal fun beatIn(triedAt: Long, endsAt: Long, now: Long): Long? {
        val beat = (triedAt + HEARTBEAT_S - now).coerceIn(BEAT_SOONEST_S, HEARTBEAT_S)
        return if (endsAt == 0L) beat else if (endsAt <= now) null else minOf(beat, endsAt - now)
    }

    // The phone is kept awake while an update is made and sent, as what woke it (a position, the alarm) is over by then.
    fun awake(ctx: Context): PowerManager.WakeLock? = runCatching {
        ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kav:live-share")
            .apply { setReferenceCounted(false); acquire(AWAKE_MOST_MS) }
    }.getOrNull()

    fun rest(lock: PowerManager.WakeLock?) { runCatching { if (lock?.isHeld == true) lock.release() } }

    // Sent again once RETRY_S has passed, whatever has changed by then.
    private fun later(s: Share, now: Long) = synchronized(lock) { s.sentAt = 0; s.sent = ""; s.retryAt = now + RETRY_S }

    // The trip has arrived, as the trip's loops see it a little before it ends (Progress.kt's arrivedAtEnd).
    fun arriving(arr: Long) { lastKind = "arrive"; lastArr = arr }

    // The trip under way, or none, as it changes: a link of another ends as that one did.
    fun tripNow(ctx: Context, j: ActiveJourney?) {
        val s = synchronized(lock) { load(ctx); share }
        if (j == null || s != null && !belongs(s, j)) tripGone(ctx)
    }

    // The trip under way is gone (ended, arrived, or Kav found none). Arrived: the page says so for ARRIVED_KEPT_S, with
    // no place in it. Any other end: the link goes at once.
    fun tripGone(ctx: Context) {
        val s = synchronized(lock) { load(ctx); share } ?: run { ending(ctx); return }
        val now = System.currentTimeMillis() / 1000
        // Its page says so no longer than the time the rider chose.
        val until = if (s.endsAt == 0L) now + ARRIVED_KEPT_S else minOf(now + ARRIVED_KEPT_S, s.endsAt)
        if (lastKind != "arrive" || lastArr == 0L || now > lastArr + LATE_ARRIVAL_S || until <= now + UNTIL_SOONEST_S) { stop(ctx); return }
        synchronized(lock) { if (share === s) keep(ctx, null) }
        cancelNotice(ctx)
        if (s.latest > 0 && s.latest < until) s.latest = until
        // Kept to end should Kav close before it's said, but not before the page has said it arrived (a second word of the
        // trip's end, from the trip service or the screen, ends nothing before then: it isn't the one being ended, left).
        store(ctx).edit().putString("ending", s.json().toString()).commit()
        val awake = awake(ctx)
        worker.execute {
            val status = JSONObject().put("v", 1).put("at", now).put("kind", "arrive").put("end", "arrived").put("eta", now)
            fun say() = runCatching {
                send(s, "/api/live/${s.id}", JSONObject().put("status", seal(s.key, status.toString(), "status")).put("until", until))
            }.getOrDefault(0)
            // Too soon after the update before it (the server takes one every few seconds): once more, a moment later.
            val said = say().let { if (it == 429) { Thread.sleep(4_000); say() } else it }
            // Not said: the link goes now, rather than keep the last place it had until it runs out.
            if (said in 200..299 || said == 404) synchronized(lock) { if (left == null) store(ctx).edit().remove("ending").apply() } else end(ctx, s)
            rest(awake)
        }
    }

    // Revokes it now: the link's page says it isn't shared any more. Told again by itself when the phone is offline; called
    // again, it's told now.
    fun stop(ctx: Context) {
        val s = synchronized(lock) {
            load(ctx)
            share?.let { leave(ctx, it) }
            stuck = false
            show()
            left
        }
        cancelNotice(ctx)
        if (s == null) return
        val awake = awake(ctx)
        worker.execute { if (synchronized(lock) { left === s }) end(ctx, s); rest(awake) }
    }

    private fun end(ctx: Context, s: Share) {
        val said = runCatching { send(s, "/api/live/${s.id}/end", JSONObject()) }.getOrDefault(0)
        // Gone there, or by now ended by the server itself, at the latest time it may have been told.
        val gone = said in 200..299 || said == 404 || s.latest > 0 && System.currentTimeMillis() / 1000 > s.latest + CLOCKS_APART_S
        // Its notification is another link's by now, where one is on.
        val alone = synchronized(lock) {
            if (gone) {
                store(ctx).edit().remove("ending").apply()
                left = null
            } else {
                store(ctx).edit().putString("ending", s.json().toString()).apply()
                left = s
            }
            stuck = !gone
            show()
            share == null
        }
        if (alone) { if (gone) cancelNotice(ctx) else leftNotice(ctx) }
        if (!gone) again(ctx)
    }

    // A link whose end couldn't be told is told once the phone is online again, and every RETRY_ENDING_S while it's awake: no
    // alarm wakes it for that.
    private fun again(ctx: Context) {
        val app = ctx.applicationContext
        main.removeCallbacksAndMessages(ENDING)
        main.postAtTime({ ending(app) }, ENDING, android.os.SystemClock.uptimeMillis() + RETRY_ENDING_S * 1000 + 500)
        synchronized(lock) { if (watching) return; watching = true }
        runCatching {
            app.getSystemService(android.net.ConnectivityManager::class.java)
                .registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) { endingAt = 0L; ending(app) }
                })
        }
    }

    // A link whose end couldn't be told before, told now: no more than once a minute.
    private fun ending(ctx: Context) {
        val s = synchronized(lock) { left } ?: return
        val now = System.currentTimeMillis() / 1000
        if (now < endingAt) return
        endingAt = now + RETRY_ENDING_S
        worker.execute { if (synchronized(lock) { left === s }) end(ctx, s) }
    }

    // The server has no such link any more (it ran out, or the server lost it): it's off here too.
    private fun gone(ctx: Context, s: Share) {
        synchronized(lock) { if (share === s) keep(ctx, null) }
        cancelNotice(ctx)
    }

    private fun belongs(s: Share, j: ActiveJourney) = tripKey(j.trip) in s.trips || j.before.any { tripKey(it) in s.trips }

    private fun tripKey(t: Transit.Itinerary) = "${t.guid}|${t.dep}"

    // The trip as its link's page reads it: the same as a trip link's (KavPlan.sharePayload). The page is in its reader's own
    // language and look unless the rider chose others for their links.
    private fun plan(ctx: Context, j: ActiveJourney): JSONObject {
        val trip = j.cutTrip()
        val r = j.resolved
        val style = Prefs.linkStyle(ctx).resolved("auto", Prefs.stopNamesEnglish(ctx), "auto")
        val (fromName, toName) = sharedNames(trip, j.fromLabel, j.endLabel(), Prefs.favourites(ctx))
        val colors = routeTints(trip.legs.filter { it.shape.size >= 2 && it.kind != Transit.LegKind.WALK }, r)
            .map { "#%06x".format(Locale.US, it.toArgb() and 0xffffff) }
        return checkNotNull(KavPlan.sharePayload(trip.with(dep = leftAt(trip, j.setOut)), fromName, toName, r, rides = KavPlan.owns(trip), colors = colors, style = style) {
            Prefs.favourites(ctx).realName(it, null)
        }) {
            "This trip can't be shared"
        }
    }

    private fun messageFor(ctx: Context, j: ActiveJourney, step: Int, fix: Fix?, url: String): String {
        val trip = j.cutTrip()
        val to = sharedNames(trip, j.fromLabel, j.endLabel(), Prefs.favourites(ctx)).second
        val at = clockFormat().format(Date(journeyArrival(j, j.steps(), step, fix, System.currentTimeMillis() / 1000) * 1000))
        return T("Follow my trip to $to live, arriving about $at:\n$url", "אפשר לעקוב בזמן אמת אחרי הנסיעה שלי ל$to, הגעה בערך ב-$at:\n$url")
    }

    // What the page shows now: the step and where it's about, when the trip gets there, and where the rider is, or their
    // bus. On a ride, the rider's own place only once they're off the bus: off its road, or far from the bus itself.
    internal fun status(j: ActiveJourney, step: Int, fix: Fix?, now: Long, favourites: List<Favourite>): JSONObject {
        val steps = j.steps()
        val s = steps.getOrNull(step)
        val r = j.resolved
        val fresh = fix?.takeIf { it.isFresh(now) }
        val by = with(TripEvents) { j.asItGoes(steps, step, now) }
        val leg = TripEvents.legOf(s, by.chosen)
        val place = TripEvents.stepList(by, steps).optJSONObject(step)?.optString("place")?.takeIf { it.isNotEmpty() && it != "null" }
        // Its leg of the trip, for the page to show how far along the way they are.
        val o = JSONObject().put("v", 1).put("at", now).put("kind", TripEvents.kind(s)).put("step", step)
            .put("leg", if (s is Step.Walk) s.legs.first else TripEvents.legIndex(s, j.trip))
            .put("eta", if (s is Step.Arrive && j.arrived > 0) j.arrived else journeyArrival(j, steps, step, fix, now))
        // The place itself, never what the rider calls it (sharedNames).
        place?.let { o.put("place", favourites.realName(it, null)) }
        // There, the page says so with no place, as after the trip's end.
        var me = fresh.takeIf { s !is Step.Arrive }
        if ((s is Step.Wait || s is Step.Ride) && leg != null) {
            numberOf(leg, trainOf(leg), r).takeIf { it.isNotBlank() }?.let { o.put("line", it) }
            r.line(leg.lineId)?.let { o.put("mode", r.routeType(it.agencyId)) }
            val bus = busOn(leg, r, riderTrip(leg, r, fresh, now))
            if (bus != null && bus.hasLocation) {
                val route = KavPlan.routeOf(leg.lineId) ?: KavLive.routeOf(bus.vehicleId)
                o.put("bus", JSONObject().put("lat", round(bus.lat)).put("lon", round(bus.lon)).put("at", bus.sampleUtc)
                    .apply { if (route != null && bus.vehicleId.isNotEmpty()) put("route", route).put("journey", bus.vehicleId) })
            }
            if (s is Step.Ride) {
                val off = if (fresh == null) offAt != null else leg.shape.size >= 2 && offRide(leg.shape, fresh, bus, r.isTrain(leg), now)
                // Off it until a newer position says otherwise, at the last place they were seen.
                offAt = if (off) fresh ?: offAt else null
                if (off) { o.put("off", true); me = offAt }
                // Aboard, the bus says where the rider is; without a bus to show, the rider's own place does.
                else if (bus != null && (fresh == null || fresh.aboard(leg.shape))) me = null
            }
        }
        if (s !is Step.Ride) offAt = null
        me?.let { o.put("me", JSONArray().put(round(it.lat)).put(round(it.lon))) }
        return o
    }

    // About 10 metres: as close as a follower needs.
    private fun round(x: Double) = Math.round(x * 10_000) / 10_000.0

    private fun seal(key: ByteArray, text: String, what: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD("kav-live-$what".toByteArray(Charsets.UTF_8))
        val box = b64(iv + c.doFinal(text.toByteArray(Charsets.UTF_8)))
        require(box.length <= if (what == "plan") 360_000 else 4_096) { "This trip is too large to share live" }
        return box
    }

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    private fun send(s: Share, path: String, body: JSONObject): Int =
        open(s.server, path, body) { c -> c.setRequestProperty("X-Kav-Live", s.token) }.let { (code, _) -> code }

    private fun request(at: String, path: String, body: JSONObject, signed: Boolean): JSONObject {
        val (code, text) = open(at, path, body) { c -> if (signed) KavLive.sign(c, path, KavLive.keyFor(at)) }
        if (code != 201) throw java.io.IOException("Live link HTTP $code")
        return JSONObject(text)
    }

    // body: null only asks.
    private fun open(at: String, path: String, body: JSONObject?, extra: (HttpURLConnection) -> Unit): Pair<Int, String> {
        val c = (RiderProxy.open(URI(at + path).toURL()) as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            instanceFollowRedirects = false
        }
        try {
            extra(c)
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (out.size() <= 16_384) { val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
                out.toString("UTF-8")
            }.orEmpty()
            return code to text
        } finally { c.disconnect() }
    }

    // While a link is on, its own notification says so, with Stop sharing: never on only because the trip is.
    private fun notice(ctx: Context) {
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return
        channel(nm)
        val s = synchronized(lock) { share } ?: return
        // By the clock, so it stays true as it stands there.
        val said = if (s.endsAt == 0L) T("Anyone with the link sees where you are until you arrive.", "כל מי שיש לו את הקישור רואה איפה אתם עד שתגיעו.")
            else clockFormat().format(Date(s.endsAt * 1000)).let {
                T("Anyone with the link sees where you are until $it, or until you arrive.", "כל מי שיש לו את הקישור רואה איפה אתם עד $it, או עד שתגיעו.")
            }
        val open = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_trip_notice)
            .setContentTitle(T("Sharing your trip live", "הנסיעה משותפת בזמן אמת"))
            .setContentText(said).setStyle(NotificationCompat.BigTextStyle().bigText(said))
            .setColor(Prefs.accent(ctx))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, T("Stop sharing", "הפסקת השיתוף"), revoke(ctx))
            .build()
        // Revoked meanwhile, it isn't put back.
        synchronized(lock) { if (share != null) runCatching { nm.notify(TAG, NOTICE_ID, n) } }
    }

    private fun revoke(ctx: Context) = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, LiveShareStop::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    // A link that was revoked offline still opens: its notification says so until it's gone, as Home does.
    private fun leftNotice(ctx: Context) {
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return
        channel(nm)
        val said = leftSaid()
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_trip_notice)
            .setContentTitle(T("Live sharing hasn't stopped yet", "השיתוף בזמן אמת עוד לא נפסק"))
            .setContentText(said).setStyle(NotificationCompat.BigTextStyle().bigText(said))
            .setColor(Prefs.accent(ctx))
            .setOnlyAlertOnce(true)
            .addAction(0, T("Try again", "נסו שוב"), revoke(ctx))
            .build()
        synchronized(lock) { if (left != null) runCatching { nm.notify(TAG, NOTICE_ID, n) } }
    }

    // What a link that couldn't be told its end says, on Home, in the Share sheet and in its notification.
    fun leftSaid() = T("Your location is no longer sent. The link ends once you're online.", "המיקום שלכם כבר לא נשלח. הקישור יפסיק לעבוד כשיחזור החיבור.")

    private fun channel(nm: NotificationManagerCompat) {
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(T("Sharing a trip live", "שיתוף נסיעה בזמן אמת"))
                .setDescription(T("While people with your link can follow your trip", "כל עוד מי שיש לו את הקישור יכול לעקוב אחרי הנסיעה שלכם"))
                .build(),
        )
    }

    private fun cancelNotice(ctx: Context) = NotificationManagerCompat.from(ctx).cancel(TAG, NOTICE_ID)

    private const val CHANNEL = "live-share"
    private const val TAG = "live-share"
    private const val NOTICE_ID = 1
    // Before another update is sent: after a change a follower sees, after only moving, and with nothing new at all.
    internal const val CHANGED_GAP_S = 5L
    private const val MOVED_GAP_S = 20L
    private const val HEARTBEAT_S = 300L
    // The phone isn't woken for the link sooner than this again, whatever became of the last word.
    private const val BEAT_SOONEST_S = 60L
    private const val MOVED_M = 50.0
    private const val ETA_MOVED_S = 120L
    private const val RETRY_S = 30L
    private const val RETRY_ENDING_S = 60L
    // Longer than an update can take: connecting, then the answer.
    private const val AWAKE_MOST_MS = 30_000L
    private const val ARRIVED_KEPT_S = 15 * 60L
    // The server holds an end to a minute from when it hears of it; twice that, for the way there and clocks that differ.
    private const val UNTIL_SOONEST_S = 120L
    private const val CLOCKS_APART_S = 300L
    private val ENDING = Any()
}

private const val LATE_ARRIVAL_S = 2 * 3600L

// The time a link is revoked by itself, minutes from now: on the whole minute, as the clock the rider reads has none of its
// seconds. 0: when they arrive, with no time of its own.
internal fun revokeTime(minutes: Int, now: Long): Long = if (minutes == 0) 0L else (now / 60 + minutes) * 60

// When the server ends a link by itself: at the time the rider chose, and two hours after the trip's arrival at the latest, as
// the trip itself ends (Progress.kt's arrivedAtEnd).
internal fun liveUntil(endsAt: Long, arr: Long): Long = (arr + LATE_ARRIVAL_S).let { if (endsAt == 0L) it else minOf(endsAt, it) }

// The time a link is revoked, where that comes before the rider gets there; 0 where arriving ends it.
internal fun endsFirst(endsAt: Long, arrive: Long): Long = if (endsAt in 1 until arrive || arrive == 0L) endsAt else 0L

// Whether the rider, by a fresh position, isn't on the ride their trip has them on: off its road, or far from the bus itself.
// Their position and the bus's are never of the same moment (on board one is asked for every two minutes): the bus may have
// gone on, as far as such a ride can, in the time between them.
internal fun offRide(road: List<Pair<Double, Double>>, fix: Fix, bus: Transit.Arrival?, train: Boolean, now: Long): Boolean =
    distanceToPath(fix.lat, fix.lon, road) > OFF_ROUTE_M + 3 * fix.slack ||
        bus != null && bus.hasLocation && now - bus.sampleUtc <= BUS_FRESH_S &&
        metres(fix.lat, fix.lon, bus.lat, bus.lon) >
        OFF_BUS_M + 3 * fix.slack + kotlin.math.abs(fix.at - bus.sampleUtc) * (if (train) TRAIN_MS else BUS_MS)

private const val OFF_ROUTE_M = 80.0
private const val OFF_BUS_M = 600.0
private const val BUS_FRESH_S = 90L
// The most a bus and a train go, in meters a second: 90 and 160 km/h.
private const val BUS_MS = 25.0
private const val TRAIN_MS = 45.0

// Stop sharing, on the live link's notification.
class LiveShareStop : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        LiveShare.stop(context.applicationContext)
    }
}

// The plan a live link's page has, which is made again when this changes: a new route, and the rider setting out, as it says when
// they left.
internal fun planKey(j: ActiveJourney) = j.cutTrip().let { "${it.guid}|${it.dep}|${it.arr}|${it.legs.size}|${j.setOut}" }
