package uk.noammm.kav

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.data.SavedTripDeparture
import uk.noammm.kav.data.SavedTripReminderTimes as Times
import uk.noammm.kav.data.SavedTrips
import uk.noammm.kav.ui.Shown
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.clockFormat
import java.util.Date

class SavedTripReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        Thread {
            try { SavedTripReminders.refresh(context.applicationContext) } finally { done.finish() }
        }.start()
    }
}

class SavedTripReminderCheck : JobService() {
    @Volatile private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val thread = Thread {
            try { SavedTripReminders.check(applicationContext) } finally {
                if (worker == Thread.currentThread()) {
                    worker = null
                    jobFinished(params, false)
                    SavedTripReminders.planNext(applicationContext)
                }
            }
        }
        worker = thread
        thread.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        worker = null
        return true
    }
}

internal object SavedTripReminders {
    const val ACTION_OPEN = "uk.noammm.kav.OPEN_SAVED_TRIP_REMINDER"
    const val EXTRA_SAVED_TRIP = "uk.noammm.kav.SAVED_TRIP_ID"
    const val EXTRA_DEPARTURE = "uk.noammm.kav.SAVED_TRIP_DEPARTURE"
    private const val ACTION_WAKE = "uk.noammm.kav.SAVED_TRIP_REMINDER_WAKE"
    private const val CHANNEL = "saved-trip-reminders"
    private const val JOB = 625
    private const val LOOK_AHEAD = 3L * 3600
    private const val RETRY = 30L * 60
    val revision = mutableIntStateOf(0)

    // moved: the kept time of a next departure moved from it, while the rider is still to hear so; 0 for none. told: the
    // times of day, in minutes, the trip is known to leave at besides its anchor's, which are not said again. retry: no look
    // ahead before it, and no reminder due before it is still to ring.
    data class Rule(val anchor: Long, val minutes: Int, val repeat: Boolean, val next: Long = anchor,
        val after: Long = 0, val retry: Long = 0, val unverified: Boolean = false, val server: String = "",
        val noRoute: Boolean = false, val days: Int = Times.WEEKDAYS, val moved: Long = 0, val told: List<Int> = emptyList(),
        // How long after the planner's start the trip's time to leave is (plannedLeave): departures are found, and kept here,
        // by the planner's start, while the rider is told, and reminded by, the time to leave.
        val lead: Long = 0) {
        val leaves: Long get() = next + lead
    }

    enum class Notice { DEPARTURE, MOVED, NO_ROUTE, UNCHECKED }

    private fun store(ctx: Context) = ctx.getSharedPreferences("saved-trip-reminders", Context.MODE_PRIVATE)
    private fun now() = System.currentTimeMillis() / 1000
    private fun changed() { android.os.Handler(android.os.Looper.getMainLooper()).post { revision.intValue++ } }

    fun rule(ctx: Context, id: Long): Rule? = store(ctx).getString(id.toString(), null)?.let(::read)

    // A reminder kept before its days could be chosen has none stored and repeats Sunday to Thursday, as it did. A backup
    // can hold anything: one with times no reminder can have is none, or the look for its next day would never end.
    internal fun read(text: String): Rule? = runCatching {
        val o = JSONObject(text)
        Rule(o.getLong("anchor"), o.getInt("minutes"), o.getBoolean("repeat"), o.getLong("next"),
            o.optLong("after"), o.optLong("retry"), o.optBoolean("unverified"), o.optString("server"), o.optBoolean("noRoute"),
            (o.optInt("days", Times.WEEKDAYS) and 0x7F).takeIf { it != 0 } ?: Times.WEEKDAYS, o.optLong("moved"),
            o.optJSONArray("told")?.let { a -> List(a.length()) { a.getInt(it) } }.orEmpty(), o.optLong("lead"))
            .takeIf { it.minutes in 1..1440 && listOf(it.anchor, it.next, it.after, it.retry, it.moved, it.leaves).all { t -> t in 0..4_102_444_800L } }
    }.getOrNull()

    internal fun text(rule: Rule): String = JSONObject()
        .put("anchor", rule.anchor).put("minutes", rule.minutes).put("repeat", rule.repeat).put("next", rule.next)
        .put("after", rule.after).put("retry", rule.retry).put("unverified", rule.unverified).put("server", rule.server)
        .put("noRoute", rule.noRoute).put("days", rule.days).put("moved", rule.moved).put("told", JSONArray(rule.told)).put("lead", rule.lead).toString()

    private fun rules(ctx: Context): Map<Long, Rule> = store(ctx).all.keys.mapNotNull { key ->
        key.toLongOrNull()?.let { id -> rule(ctx, id)?.let { id to it } }
    }.toMap()

    private fun write(ctx: Context, id: Long, rule: Rule?) {
        val e = store(ctx).edit()
        if (rule == null) e.remove(id.toString()) else e.putString(id.toString(), text(rule))
        e.apply()
    }

    @Synchronized fun save(ctx: Context, id: Long, rule: Rule): Boolean {
        if (!Times.canSet(rule.anchor + rule.lead, rule.minutes, now()) || !allowed(ctx) ||
            (rule.repeat && (!Times.repeatsOn(Times.date(rule.anchor), rule.days) || rule.server.isEmpty()))) return false
        if (SavedTrips.read(SavedTrips.dir(ctx), id) == null) return false
        write(ctx, id, rule)
        NotificationManagerCompat.from(ctx).cancel(id.toString(), JOB)
        scheduleAlarm(ctx)
        planNext(ctx)
        changed()
        return true
    }

    @Synchronized fun updatePending(ctx: Context, id: Long, minutes: Int, days: Int): Boolean {
        val current = rule(ctx, id) ?: return false
        if (!current.repeat || !allowed(ctx) || minutes !in 1..1440 || days == 0) return false
        val oldNext = current.next
        // A departure already found stays only while it is still on one of the days.
        val next = if (Times.canSet(current.leaves, minutes, now()) && Times.repeatsOn(Times.date(oldNext), days)) oldNext else 0L
        write(ctx, id, current.copy(minutes = minutes, days = days, next = next, retry = if (next > 0) 0 else now(), unverified = false,
            noRoute = next > 0 && current.noRoute, moved = if (next > 0) current.moved else 0))
        scheduleAlarm(ctx)
        planNext(ctx)
        changed()
        return true
    }

    @Synchronized fun remove(ctx: Context, id: Long) {
        write(ctx, id, null)
        NotificationManagerCompat.from(ctx).cancel(id.toString(), JOB)
        scheduleAlarm(ctx)
        planNext(ctx)
        changed()
    }

    // The kept trips' reminders for a backup, one a trip in the same order, null for a trip without one.
    fun backup(ctx: Context, ids: List<Long>): JSONArray =
        JSONArray().apply { ids.forEach { id -> put(rule(ctx, id)?.let(::text) ?: JSONObject.NULL) } }

    // A backup's reminders in place of the phone's, on the trips SavedTrips.restore() kept at now; none in an older backup.
    @Synchronized fun restore(ctx: Context, reminders: JSONArray?, now: Long) {
        for (id in rules(ctx).keys) { write(ctx, id, null); NotificationManagerCompat.from(ctx).cancel(id.toString(), JOB) }
        for (i in 0 until (reminders?.length() ?: 0))
            reminders!!.optString(i).let(::read)?.let { restored(it, now / 1000) }?.let { write(ctx, now - i, it) }
        refresh(ctx)
    }

    // A reminder as it goes on from a backup: null for one whose time has passed; a repeating one looks for its next
    // departure again unless the one it had is still to come.
    internal fun restored(r: Rule, now: Long): Rule? {
        val ahead = r.next > 0 && Times.canSet(r.leaves, r.minutes, now)
        if (!ahead && !r.repeat) return null
        return r.copy(next = if (ahead) r.next else 0, retry = if (ahead) 0 else now, unverified = ahead && r.unverified, noRoute = ahead && r.noRoute,
            moved = if (ahead) r.moved else 0)
    }

    fun allowed(ctx: Context): Boolean = NotificationManagerCompat.from(ctx).let {
        it.areNotificationsEnabled() && it.getNotificationChannel(CHANNEL)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    fun reschedule(ctx: Context) {
        val app = ctx.applicationContext
        Thread { refresh(app) }.start()
    }

    @Synchronized internal fun refresh(ctx: Context) {
        val t = now()
        val saved = SavedTrips.dir(ctx)
        for ((id, kept) in rules(ctx)) {
            val r = waiting(kept, t)
            val entry = SavedTrips.read(saved, id)
            if (entry == null) {
                write(ctx, id, null)
                NotificationManagerCompat.from(ctx).cancel(id.toString(), JOB)
                continue
            }
            if (r.next > 0 && Times.at(r.leaves, r.minutes) <= t) {
                // Consume even if Android woke after departure or blocked posting. Do not catch up with stale reminders.
                val said = notice(r, allowed(ctx), t)
                if (said != null) post(ctx, entry, r, t, said)
                write(ctx, id, if (r.repeat) consumed(r, said) else null)
            }
        }
        scheduleAlarm(ctx)
        planNext(ctx)
        changed()
    }

    private fun scheduleAlarm(ctx: Context) {
        val t = now()
        val at = if (allowed(ctx)) rules(ctx).values.map { waiting(it, t) }.filter { it.next > 0 && it.leaves > t }.minOfOrNull {
            Times.at(it.leaves, it.minutes).coerceAtLeast(t + 1)
        } else null
        LineAlerts.wake(ctx, at, PendingIntent.getBroadcast(ctx, 0,
            Intent(ctx, SavedTripReminderReceiver::class.java).setAction(ACTION_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    // A reminder as its alarm sees it: a repeating one whose day hasn't been looked at yet, the phone or Kav's server having
    // had no connection, rings at the kept time all the same, as not checked.
    internal fun waiting(r: Rule, now: Long): Rule = if (!r.repeat || r.next > 0) r else
        r.copy(next = Times.nextWeekday(r.anchor, r.after, r.minutes, maxOf(now - r.minutes * 60L, r.retry - 1) - r.lead, r.days), unverified = true)

    private fun target(r: Rule, t: Long) = Times.nextWeekday(r.anchor, r.after, r.minutes, t - r.lead, r.days)

    @Synchronized internal fun planNext(ctx: Context) {
        val jobs = ctx.getSystemService(JobScheduler::class.java) ?: return
        val t = now()
        val at = if (allowed(ctx)) rules(ctx).values.filter { it.repeat && it.next == 0L }.minOfOrNull {
            val departure = target(it, t)
            maxOf(Times.at(departure, it.minutes) - LOOK_AHEAD, it.retry)
        } else null
        if (at == null) { jobs.cancel(JOB); return }
        val previous = jobs.getPendingJob(JOB)
        if (previous?.extras?.getLong("at") == at) return
        jobs.schedule(JobInfo.Builder(JOB, ComponentName(ctx, SavedTripReminderCheck::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency((at - t).coerceAtLeast(0) * 1000)
            .setPersisted(true).setExtras(android.os.PersistableBundle().apply { putLong("at", at) }).build())
    }

    internal fun check(ctx: Context) {
        val t = now()
        if (!allowed(ctx)) return
        Prefs.loadSources(ctx)
        uk.noammm.kav.ext.Hooks.arm(ctx)
        for ((id, r) in rules(ctx)) {
            if (Thread.currentThread().isInterrupted) return
            if (!r.repeat || r.next != 0L || r.retry > t) continue
            val at = target(r, t)
            if (Times.at(at, r.minutes) - LOOK_AHEAD > t) continue
            val entry = SavedTrips.read(SavedTrips.dir(ctx), id) ?: continue
            val day = SavedTripDeparture.onDay(entry.journey, at, { SavedTripDeparture.byTimetable(ctx, entry.journey, it) }) {
                SavedTripDeparture.search(entry.journey, it, r.server)
            }
            if (Thread.currentThread().isInterrupted) return
            synchronized(this) {
                if (rule(ctx, id) != r) return@synchronized
                write(ctx, id, planned(r, day.departure, day.unavailable, at, now(), day.lead ?: r.lead))
                scheduleAlarm(ctx)
                changed()
            }
        }
    }

    // What the look ahead makes of a repeating reminder's day (at: the kept time on it): the departure found then; a try
    // again later while the planner can't be asked; or the kept time with a notice that the trip has no route then. One
    // whose reminder time passed meanwhile rings at once. Nothing that day for a departure already gone.
    // lead: the found departure's own (Rule.lead).
    internal fun planned(r: Rule, departure: Long?, unavailable: Boolean, at: Long, now: Long, lead: Long = r.lead): Rule = when {
        departure != null && departure + lead > now -> found(r.copy(lead = lead), departure, at)
        unavailable -> r.copy(retry = minOf(now + RETRY, Times.at(at + r.lead, r.minutes)), unverified = true, noRoute = false)
        departure == null && at + r.lead > now -> r.copy(next = at, retry = 0, unverified = false, noRoute = true)
        else -> r.copy(after = at, retry = 0, unverified = false, noRoute = false)
    }

    // The day's departure, moved from the kept time or not. A new time is said once; met again, it is the kept time from
    // then on, and the one before it stays known, for a week whose days differ.
    private fun found(r: Rule, departure: Long, at: Long): Rule {
        val day = r.copy(next = departure, retry = 0, unverified = false, noRoute = false, moved = 0)
        if (Times.apart(departure, at) <= Times.RETIMED_MOST) return day
        val known = r.told.filter { kotlin.math.abs(it - Times.minuteOfDay(departure)) <= Times.RETIMED_MOST }
        return if (known.isEmpty()) day.copy(moved = at) else day.copy(anchor = departure, told = r.told - known.toSet() + Times.minuteOfDay(at))
    }

    // A repeating reminder after its time (said: what it posted): waiting for its next day, a new time it said now known.
    internal fun consumed(r: Rule, said: Notice?): Rule = r.copy(next = 0, after = r.next, retry = 0, unverified = false, noRoute = false,
        moved = 0, told = if (said == Notice.MOVED) r.told + Times.minuteOfDay(r.next) else r.told)

    // What a reminder posts now: nothing once it is removed, while notifications are blocked or outside its time.
    internal fun notice(r: Rule?, allowed: Boolean, now: Long): Notice? = when {
        r == null || !allowed || r.next <= 0 || !Times.due(r.leaves, r.minutes, now) -> null
        r.noRoute -> Notice.NO_ROUTE
        r.unverified -> Notice.UNCHECKED
        r.moved > 0 -> Notice.MOVED
        else -> Notice.DEPARTURE
    }

    // What a reminder says: the day's departure, one moved from its kept time, none found at it (the
    // planner lists a few best ways, so one it left out may still run), or the kept time unchecked.
    // today: false for one that rings the day before.
    internal fun words(r: Rule, notice: Notice, today: Boolean = true): String {
        fun clock(at: Long) = clockFormat().format(Date((at + r.lead) * 1000))
        val time = clock(r.next)
        return when (notice) {
            Notice.NO_ROUTE -> if (today) T("No $time trip found today, check before you leave", "לא נמצאה נסיעה היום בשעה $time, כדאי לבדוק לפני שיוצאים")
                else T("No $time trip found tomorrow, check before you leave", "לא נמצאה נסיעה מחר בשעה $time, כדאי לבדוק לפני שיוצאים")
            Notice.MOVED -> if (today) T("Your ${clock(r.moved)} leaves at $time today", "היום היציאה בשעה $time במקום ${clock(r.moved)}")
                else T("Your ${clock(r.moved)} leaves at $time tomorrow", "מחר היציאה בשעה $time במקום ${clock(r.moved)}")
            Notice.UNCHECKED -> if (today) T("Usual departure at $time, not checked today", "היציאה הרגילה בשעה $time, לא נבדקה היום")
                else T("Usual departure tomorrow at $time, not checked yet", "היציאה הרגילה מחר בשעה $time, עוד לא נבדקה")
            Notice.DEPARTURE -> if (today) T("Planned departure at $time", "יציאה מתוכננת בשעה $time")
                else T("Planned departure tomorrow at $time", "יציאה מתוכננת מחר בשעה $time")
        }
    }

    // When a tapped reminder's trip is planned for, in milliseconds as a search has it: the departure it told of while that is
    // over an hour away, or "tomorrow at 7:42" opened tonight's routes; otherwise 0, now.
    internal fun planFor(departure: Long, now: Long): Long = if (departure > now + 3600) departure * 1000 else 0L

    private fun post(ctx: Context, entry: SavedTrips.Entry, r: Rule, now: Long, notice: Notice) {
        val nm = NotificationManagerCompat.from(ctx)
        T.lang = Prefs.lang(ctx)
        Shown.twelveHour = Prefs.twelveHour(ctx)
        nm.createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName(T("Saved trip reminders", "תזכורות לנסיעות שמורות")).build())
        val text = entry.journey.toLabel + " · " + words(r, notice, today = Times.date(r.leaves) == Times.date(now))
        val tap = Intent(ctx, MainActivity::class.java).setAction(ACTION_OPEN)
            .setData(android.net.Uri.fromParts("kav-saved-trip", entry.id.toString(), null))
            .putExtra(EXTRA_SAVED_TRIP, entry.id).putExtra(EXTRA_DEPARTURE, r.next).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(ctx, entry.id.hashCode(), tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_trip_notice)
            .setContentTitle(T("Trip reminder", "תזכורת לנסיעה")).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(open)
            .setTimeoutAfter((r.leaves - now) * 1000).build()
        try { nm.notify(entry.id.toString(), JOB, n) } catch (_: SecurityException) {}
    }

}
