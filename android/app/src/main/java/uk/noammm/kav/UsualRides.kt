package uk.noammm.kav

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.data.JourneyFile
import uk.noammm.kav.data.KavLive
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.RecentRoutes
import uk.noammm.kav.data.RideAlerts
import uk.noammm.kav.data.RoutePredictor
import uk.noammm.kav.data.SavedTripReminderTimes
import uk.noammm.kav.data.SearchLog
import uk.noammm.kav.data.ServerAlerts
import uk.noammm.kav.data.Source
import uk.noammm.kav.data.Timetable
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.UsualRideTimes as Times
import uk.noammm.kav.ui.FirstRide
import uk.noammm.kav.ui.Shown
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.boardRows
import uk.noammm.kav.ui.clockFormat
import uk.noammm.kav.ui.firstRide
import uk.noammm.kav.ui.leavePlan
import uk.noammm.kav.ui.liveAtStop
import uk.noammm.kav.ui.numberSaid
import java.util.Date

// The phone's alarm, a restart, an update or a new clock: the watched rides due looked at and the next wake set, off the
// main thread.
class UsualRideReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val done = goAsync()
        Thread {
            try { UsualRides.run(ctx.applicationContext) } finally { done.finish() }
        }.start()
    }
}

// The watch on the rides a rider often takes: on the days and around the hour they usually leave, Kav looks at the bus of
// the ride twice and tells them only if something is wrong (UsualRideTimes decides). The server is asked what a leave-now
// alert asks it, the times at the boarding stop, and for the list of notices everyone gets; never where the ride goes.
internal object UsualRides {
    private const val ACT_WAKE = "uk.noammm.kav.USUAL_RIDE"
    private const val CHANNEL = "usual-ride"
    private const val TAG = "usual-ride"
    private const val RIDES = "rides"
    private const val EXPLAINED = "explained"

    // journey: the route watched, as it was when the rider set the watch. minute: when that was, in minutes of the day. days:
    // the usual time to leave on each day of the week, by the searches; kept as they last said once they say nothing (a new
    // phone, or a rider who stopped searching for a ride they know). notices: the ones already told of, each once.
    data class Ride(
        val id: Long, val journey: ActiveJourney, val minute: Int, val days: Map<Int, Int>, val checked: Long = 0,
        val told: Times.Told? = null, val notices: Set<String> = emptySet(),
    )

    // As last read or written, for the bells and the list in Settings.
    private var kept by mutableStateOf<List<Ride>?>(null)

    private fun store(ctx: Context) = ctx.applicationContext.getSharedPreferences("usual-rides", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Ride> = kept ?: synchronized(this) {
        kept ?: runCatching { read(JSONArray(store(ctx).getString(RIDES, "[]"))) }.getOrDefault(emptyList()).also { kept = it }
    }

    @Synchronized private fun edit(ctx: Context, change: (List<Ride>) -> List<Ride>) {
        val was = all(ctx)
        val now = change(was)
        if (now == was) return
        kept = now
        store(ctx).edit().putString(RIDES, json(now).toString()).apply()
    }

    internal fun json(rides: List<Ride>) = JSONArray().apply {
        for (r in rides) put(JSONObject().put("id", r.id).put("journey", JourneyFile.json(r.journey, 0)).put("minute", r.minute)
            .put("days", JSONObject().apply { r.days.forEach { (d, m) -> put(d.toString(), m) } }).put("checked", r.checked)
            .put("notices", JSONArray(r.notices.toList()))
            .apply { r.told?.let { put("told", JSONObject().put("day", it.day).put("kind", it.kind.name).put("minutes", it.minutes)) } })
    }

    // A backup can hold anything: a ride with a time of day there isn't is left out, or it would close Kav at each start.
    internal fun read(a: JSONArray): List<Ride> = (0 until a.length()).mapNotNull { i ->
        runCatching {
            val o = a.getJSONObject(i)
            val days = o.getJSONObject("days")
            Ride(o.getLong("id"), JourneyFile.parse(o.getJSONObject("journey"))!!.first, o.getInt("minute"),
                days.keys().asSequence().associate { it.toInt() to days.getInt(it) }, o.optLong("checked"),
                o.optJSONObject("told")?.let { Times.Told(it.getLong("day"), Times.Kind.valueOf(it.getString("kind")), it.getInt("minutes")) },
                o.optJSONArray("notices")?.let { n -> (0 until n.length()).mapTo(HashSet()) { n.getString(it) } }.orEmpty())
                .takeIf { it.days.isNotEmpty() && (it.days.values + it.minute).all { m -> m in 0..1439 } && JourneyFile.real(it.journey.trip) }
        }.getOrNull()
    }

    // Whether what the bell does was said once.
    fun explained(ctx: Context): Boolean = store(ctx).getBoolean(EXPLAINED, false)
    fun setExplained(ctx: Context) = store(ctx).edit().putBoolean(EXPLAINED, true).apply()

    fun allowed(ctx: Context): Boolean = NotificationManagerCompat.from(ctx).let {
        it.areNotificationsEnabled() && it.getNotificationChannel(CHANNEL)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    private fun sameEnds(a: ActiveJourney, b: ActiveJourney): Boolean {
        val (from, to) = RecentRoutes.ends(a) ?: return false
        val (start, end) = RecentRoutes.ends(b) ?: return false
        return RoutePredictor.samePlace(from, start) && RoutePredictor.samePlace(to, end)
    }

    private fun first(j: ActiveJourney): FirstRide? = leavePlan(j.trip)?.let { firstRide(it, j.resolved) }

    // Whether a route begins with a bus Kav can look at.
    fun canWatch(j: ActiveJourney): Boolean = first(j) != null && RecentRoutes.ends(j) != null

    // The watch on this very ride: between the same places, by the same bus.
    fun of(ctx: Context, j: ActiveJourney): Ride? = all(ctx).firstOrNull { sameEnds(it.journey, j) && first(it.journey) == first(j) }

    // In place of a watch on another way between the same places.
    fun add(ctx: Context, j: ActiveJourney) {
        val now = System.currentTimeMillis() / 1000
        val minute = SavedTripReminderTimes.minuteOfDay(now)
        val day = SavedTripReminderTimes.date(now).dayOfWeek.value % 7
        edit(ctx) { rides ->
            rides.filterNot { sameEnds(it.journey, j) } + Ride(System.currentTimeMillis(), j, minute, mapOf(day to minute), checked = now - Times.APART)
        }
        reschedule(ctx)
    }

    fun remove(ctx: Context, id: Long) = drop(ctx) { it.id == id }

    // With the searches it came from: all of them, or those to one place.
    fun clear(ctx: Context) = drop(ctx) { true }
    fun forget(ctx: Context, to: Transit.Place) = drop(ctx) { r -> RecentRoutes.ends(r.journey)?.let { RoutePredictor.samePlace(it.second, to) } == true }

    private fun drop(ctx: Context, which: (Ride) -> Boolean) {
        val gone = all(ctx).filter(which)
        if (gone.isEmpty()) return
        edit(ctx) { rides -> rides.filterNot { r -> gone.any { it.id == r.id } } }
        gone.forEach { NotificationManagerCompat.from(ctx).cancel(TAG, it.id.hashCode()) }
        schedule(ctx)
    }

    fun backup(ctx: Context): JSONArray = json(all(ctx))

    // A backup's in place of the phone's, while trips are suggested at all.
    fun restore(ctx: Context, rides: JSONArray) {
        clear(ctx)
        if (SearchLog.on(ctx)) edit(ctx) { read(rides) }
        reschedule(ctx)
    }

    // After the rides change, and when Kav opens (a force stop drops its alarms).
    fun reschedule(ctx: Context) {
        val app = ctx.applicationContext
        Thread { run(app) }.start()
    }

    private fun schedule(ctx: Context) {
        val now = System.currentTimeMillis() / 1000
        val at = if (allowed(ctx)) all(ctx).mapNotNull { Times.next(it.days, it.checked, now) }.minOrNull() else null
        val pi = PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, UsualRideReceiver::class.java).setAction(ACT_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // To the minute where the rider let Kav set such alarms. Otherwise within ten minutes, the least Android takes: the
        // other alerts' inexact alarm may come an hour late, or needs more wakes on the way there.
        if (at == null || LineAlerts.exactAllowed(ctx)) LineAlerts.wake(ctx, at, pi)
        else ctx.getSystemService(AlarmManager::class.java)?.setWindow(AlarmManager.RTC_WAKEUP, at * 1000, 10 * 60_000L, pi)
    }

    // One run at a time. The rides' own lock is never held while the server or the searches are asked.
    private val running = Any()

    internal fun run(ctx: Context) { synchronized(running) {
        if (all(ctx).isEmpty()) return
        val now = System.currentTimeMillis() / 1000
        val log = SearchLog.load(ctx)
        edit(ctx) { rides ->
            rides.map { r ->
                val (from, to) = RecentRoutes.ends(r.journey) ?: return@map r
                val days = Times.habit(log, from.lat to from.lon, to, r.minute, now)
                if (days.isEmpty()) r else r.copy(days = days)
            }
        }
        val due = if (!allowed(ctx)) emptyList() else all(ctx).mapNotNull { r -> Times.due(r.days, r.checked, now)?.let { r to it } }
        // Looked at as of now, and the next wake set, before anything slow: a run the system cuts short isn't made again.
        edit(ctx) { rides -> rides.map { r -> if (due.any { it.first.id == r.id }) r.copy(checked = now) else r } }
        schedule(ctx)
        for ((r, leave) in due) runCatching { look(ctx, r, leave, now) }
    } }

    private fun look(ctx: Context, r: Ride, leave: Long, now: Long) {
        // On a trip already, or far from where the ride starts as far as the phone knows without asking where it is.
        if (TripService.showing || away(ctx, r.journey, now)) return
        val plan = leavePlan(r.journey.trip) ?: return
        val ride = firstRide(plan, r.journey.resolved) ?: return
        val net = Loaded.net ?: runBlocking { runCatching { loadNet(ctx) }.getOrNull() } ?: return
        val today = SavedTripReminderTimes.date(now)
        if (!Timetable.covers(ctx, net, today)) return
        // A day the timetable has no such ride (Shabbat, a holiday): nobody is asked.
        val ready = maxOf(leave, now) + plan.walkS
        val timetable = buses(net, ride, null, now)
        if (timetable.none { it.planned in ready..ready + 3_600 }) return
        Prefs.loadSources(ctx)
        RideAlerts.picked = Prefs.alertSources(ctx)
        RideAlerts.language = Prefs.alertLanguage(ctx)
        val board = runCatching { KavLive.stops(listOf(ride.from)) }.getOrNull()
        val out = out(timetable.filter { it.planned <= ready + 2 * 3_600 }, ride, leave)
        // A line whose notice was told of before is no longer the rider's.
        val known = out.filterValues { it.notice in r.notices }.keys
        val found = Times.trouble(buses(net, ride, board, now).filter { it.line !in known }, out - known, listed(ride, board), leave, plan.walkS, now)
        synchronized(this) {
            // Taken off meanwhile.
            val own = all(ctx).firstOrNull { it.id == r.id } ?: return
            val day = today.toEpochDay()
            when {
                // All well again: what was said earlier goes, without a word. Not while a notice said of still stands.
                found == null -> if (board != null && known.isEmpty()) NotificationManagerCompat.from(ctx).cancel(TAG, r.id.hashCode())
                Times.worth(own.told, found, day) -> {
                    val notices = if (found.notice.isEmpty()) own.notices else own.notices + found.notice
                    edit(ctx) { rides -> rides.map { if (it.id == r.id) it.copy(told = Times.Told(day, found.kind, found.minutes), notices = notices) else it } }
                    post(ctx, own, found, now)
                }
            }
        }
    }

    private const val FIX_MOST_S = 15 * 60L
    private fun away(ctx: Context, j: ActiveJourney, now: Long): Boolean {
        val (from, _) = RecentRoutes.ends(j) ?: return false
        val fix = lastKnown(ctx)?.takeIf { now - it.fixTime() in 0..FIX_MOST_S } ?: return false
        return RoutePredictor.metres(fix.latitude, fix.longitude, from.lat, from.lon) > RoutePredictor.SAME_START_M
    }

    // The ride's buses at its stop, each at its live time while the bus reports where it is.
    internal fun buses(net: Net, ride: FirstRide, board: KavLive.Board?, now: Long): List<Times.Bus> {
        val second = KavLive.secondOfDay(now)
        val midnight = now - second
        return net.stopsWith(ride.from).flatMap { stop ->
            val live = board?.let { liveAtStop(net, stop, it, now) }.orEmpty()
            boardRows(net, stop, second, live, Int.MAX_VALUE, KavLive.dayOf(now)).filter { ride.takenBy(net, it) }.map { row ->
                val trip = net.tripOf(row.c)
                val seen = row.at?.spot?.let { now - it.at <= KavLive.STALE_S } == true
                val route = net.tripRoute[trip]
                Times.Bus(net.rShort[route].takeIf { ride.type != 2 }.orEmpty(), midnight + row.dep, if (seen) midnight + row.shown else 0,
                    midnight + row.dep - (net.stDep[row.c] - net.stDep[net.tripStart[trip]]), net.rLong[route],
                    midnight + if (row.at?.waits == true) row.shown else row.dep)
            }
        // A station's unnumbered stop has its platforms' buses over again, without their live times.
        }.sortedByDescending { it.live }.distinctBy { Triple(it.line, it.planned, it.starts) }
    }

    // When the server has the ride's lines at its stop. Null when it can't tell: no answer, one with no other line there
    // either, or a train, which has no line number.
    internal fun listed(ride: FirstRide, board: KavLive.Board?): List<Long>? {
        val (own, others) = board?.due.orEmpty().filter { it.stop == ride.from }.partition { it.number in ride.numbers }
        return if (ride.type == 2 || others.isEmpty()) null else own.map { if (it.expected > 0) it.expected else it.aimed }
    }

    // The ride's lines a notice in force takes out of it, from Kav's server or the rider's own, whose list is all of Israel's.
    // Google is asked for each ride by itself, so with it nothing is asked here. A line can go more than one way between the
    // two stops: it is out only when all of them are.
    private fun out(timetable: List<Times.Bus>, ride: FirstRide, at: Long): Map<String, Times.Out> {
        if (ride.type == 2 || RideAlerts.source == Source.GOOGLE) return emptyMap()
        runBlocking { runCatching { ServerAlerts.refresh() } }
        return timetable.groupBy { it.line }.mapNotNull { (line, buses) ->
            val outs = buses.map { it.way }.distinct().map { way ->
                val alert = ServerAlerts.of(Transit.LineInfo(0, "", -1, "", "", "", way))
                alert?.let { ServerAlerts.notices(it.ids) }.orEmpty()
                    .firstNotNullOfOrNull { Times.out(it, alert?.skips?.get(it.id).orEmpty(), ride.from, ride.to, at) }
            }
            if (null in outs) null else line to outs.first()!!
        }.toMap()
    }

    internal fun title(t: Times.Trouble): String = when (t.kind) {
        Times.Kind.LATE -> if (t.line.isEmpty()) T("Your train is ${t.minutes} min late", "הרכבת שלכם מאחרת ${T.heMin(t.minutes, "ב")}")
            else T("Your ${numberSaid(t.line)} is ${t.minutes} min late", "קו ${numberSaid(t.line)} מאחר ${T.heMin(t.minutes, "ב")}")
        Times.Kind.NONE -> T("No ${numberSaid(t.line)} in the next ${t.minutes} min", "אין קו ${numberSaid(t.line)} ב-${t.minutes} הדקות הקרובות")
        Times.Kind.NO_SERVICE -> T("The ${numberSaid(t.line)} isn't running today", "קו ${numberSaid(t.line)} לא פועל היום")
        Times.Kind.SKIPS_START -> T("The ${numberSaid(t.line)} skips your stop today", "קו ${numberSaid(t.line)} לא עוצר היום בתחנה שלכם")
        Times.Kind.SKIPS_END -> T("The ${numberSaid(t.line)} skips the stop you get off at today", "קו ${numberSaid(t.line)} לא עוצר היום בתחנה שבה אתם יורדים")
    }

    // The soonest bus that works, the usual one or another. A time of the timetable's is said to be one.
    internal fun rest(t: Times.Trouble): String {
        val next = t.next ?: return T("Tap to find another way", "הקישו כדי למצוא דרך אחרת")
        val time = clockFormat().format(Date(next.at * 1000)) + if (next.live > 0 || next.due != next.planned) "" else T(" by the timetable", " לפי לוח הזמנים")
        // The late one itself: no other comes before it.
        if (t.kind == Times.Kind.LATE && next.line == t.line && ((next.live - next.planned) / 60).toInt() == t.minutes) return T("Leaves at $time", "יציאה ב-$time")
        return if (next.line == t.line) T("The next one leaves at $time", "היציאה הבאה ב-$time")
            else T("Line ${numberSaid(next.line)} leaves at $time", "קו ${numberSaid(next.line)} יוצא ב-$time")
    }

    private fun post(ctx: Context, r: Ride, t: Times.Trouble, now: Long) {
        T.lang = Prefs.lang(ctx)
        Shown.twelveHour = Prefs.twelveHour(ctx)
        val nm = NotificationManagerCompat.from(ctx)
        nm.createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName(T("Watched rides", "נסיעות במעקב")).build())
        val (_, to) = RecentRoutes.ends(r.journey) ?: return
        val text = r.journey.toLabel + " · " + rest(t)
        // As a place shared to Kav: planned from where the rider is.
        val plan = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode("${to.lat},${to.lon}(${r.journey.toLabel})")), ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_trip_notice)
            .setContentTitle(title(t)).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setColor(Prefs.accent(ctx)).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, r.id.hashCode(), plan, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setTimeoutAfter((t.until - now).coerceAtLeast(60) * 1000).build()
        try { nm.notify(TAG, r.id.hashCode(), n) } catch (_: SecurityException) {}
    }
}
