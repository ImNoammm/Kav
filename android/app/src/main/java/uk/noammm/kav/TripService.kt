package uk.noammm.kav

import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import uk.noammm.kav.data.JourneyFile
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.MADE_LASTS_S
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.journeyProgress
import uk.noammm.kav.ui.atItsEnd
import uk.noammm.kav.ui.noted
import androidx.core.location.LocationRequestCompat
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.boardedLine
import uk.noammm.kav.ui.cutTrip
import uk.noammm.kav.ui.cutLostAlert
import uk.noammm.kav.ui.replanAlert
import uk.noammm.kav.ui.rideGone
import uk.noammm.kav.ui.firedAfterSwitch
import uk.noammm.kav.ui.goesAtSwitch
import uk.noammm.kav.data.Transit
import uk.noammm.kav.ui.RavPass
import uk.noammm.kav.ui.steps

class TripService : Service() {

    private var foreground = false
    private var tracking: (() -> Unit)? = null
    private var fix: Fix? = null
    // Too rough for the notice, but the trip's steps allow for how rough a fix is.
    private var rough: Fix? = null
    private var shown: TripNotice? = null
    private var shownPay: TripPay? = null
    private var postedAt = 0L

    private var cached: Pair<ActiveJourney, Int>? = null
    private var cachedAt = -1L
    private var writing: Any? = null

    private val handler = Handler(Looper.getMainLooper())
    // Set once the trip is ended from the notification: nothing this service still has queued (a fix a second while
    // walking, the tick, the alert watch) may post the notification again before it is stopped.
    @Volatile private var ending = false
    private val tick = object : Runnable {
        override fun run() {
            if (ending) return
            alertIfDue()
            advance()
            retune()
            post()
            askLive()
            tellArrival()
            tellLive()
            handler.postDelayed(this, TICK_MS)
        }
    }
    private val settle = Runnable { post() }
    // End trip was tapped on the notification with "Confirm before ending a trip" on: it asks there, with Keep going and
    // End trip as its buttons, until one is tapped or ASK_MS passed with no answer, when the trip goes on as it was.
    private var asking = false
    private var askedAt = 0L
    private val unask = Runnable { asking = false; post(force = true) }
    // The rider swiped the notification away: it stays away, the trip and this service going on as they were, until the
    // trip has something to tell that can't wait (showAgain).
    private var swiped = false
    private val arrivals = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "kav-trip-arrival").apply { isDaemon = true } }

    private val fired = HashSet<String>()
    private var firedFor = ""
    private var beganAt = 0L
    // The trip's legs as the alerts last saw them, and the last alert given, to tell a trip gone on with a new route.
    private var alertedLegs: List<Transit.Leg>? = null
    private var lastAlert = ""
    // The ride waited for once seen gone, by its trip (rideGone).
    private var gone = 0L
    // Since when the bus of the "Hurry" in the shade can't be made (hurryLostAt), 0 while it can.
    private var lostSince = 0L
    private val upSince = System.currentTimeMillis() / 1000
    // When the trip last made a sound: its own notification does as it comes up, then each alert.
    private var soundedAt = upSince
    private val watch = object : Runnable {
        override fun run() {
            if (ending) return
            alertIfDue()
            handler.postDelayed(this, ALERT_MS)
        }
    }
    private val nextSound = Runnable { if (!ending) alertIfDue() }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        T.lang = Prefs.lang(this)
        uk.noammm.kav.ui.Shown.twelveHour = Prefs.twelveHour(this)
        ensureChannel(this)
        // Started again by Android without Kav's screens: stops are named in another language than the ministry's by the timetable.
        if (uk.noammm.kav.Loaded.net == null && (uk.noammm.kav.data.StopNames.english || Prefs.stopNamesAdded(this) != null))
            arrivals.execute { runCatching { kotlinx.coroutines.runBlocking { loadNet(this@TripService) } } }
        if (Prefs.spokenAlerts(this) || Prefs.spokenTurns(this)) Speaker.warm(this)
        running = this
        // An extension saying its buttons on the notification changed (TripButtons): posted again now.
        uk.noammm.kav.ext.TripButtons.changed = { handler.post { if (running === this) { shown = null; post(force = true) } } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Asked first when the rider wants it (Settings > Trips), as navigation's End trip does: not at the last step, nor
        // with the trip gone.
        val ask = intent?.action == ACT_END && Prefs.confirmEndTrip(this) && journey()?.let { (on, step) -> !uk.noammm.kav.ui.atLastStep(on, step) } == true
        if (intent?.action == ACT_END && !ask) { end(); return START_NOT_STICKY }
        if (intent?.action == ACT_END_SURE) {
            // A double tap on End trip, its second tap landing on the question's own: not an answer.
            if (asking && SystemClock.elapsedRealtime() - askedAt < ASK_GUARD_MS) return START_STICKY
            end(); return START_NOT_STICKY
        }
        // An extension's own button on the notification (TripButtons): the tap is told to it.
        if (intent?.action == ACT_EXT) {
            val who = intent.getStringExtra(EXTRA_EXT); val id = intent.getStringExtra(EXTRA_ID)
            if (who != null && id != null) uk.noammm.kav.ext.TripButtons.tap(who, id)
            return START_STICKY
        }
        if (intent?.action == ACT_SWIPED && foreground) {
            swiped = true
            asking = false
            handler.removeCallbacks(unask)
            return START_STICKY
        }
        // The wake that goes through doze: as the listener's. One that comes once the trip is over leaves nothing behind.
        if (intent?.action == ACT_WAKE) {
            if (foreground) { wokenInDoze(); return START_STICKY }
            if (journey() == null) { stopSelf(); return START_NOT_STICKY }
        }
        if (!foreground && !goForeground(seen = intent?.action != ACT_BACK)) { stopSelf(); return START_NOT_STICKY }
        if (journey() == null) { finish(); return START_NOT_STICKY }
        // No intent: Android closed Kav during the trip and started this service again.
        if (intent == null || intent.action == ACT_BACK) { tellStart(); askLive() }
        if (ask) {
            asking = true
            handler.removeCallbacks(unask)
            handler.postDelayed(unask, ASK_MS)
        } else if (intent?.action == ACT_KEEP) {
            asking = false
            handler.removeCallbacks(unask)
        }
        post(force = true)
        // From when the question is up, however long a slow phone took to put it there.
        if (ask) askedAt = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_MS)
        handler.removeCallbacks(watch)
        handler.post(watch)
        // Started again by Android, the live times are gone with what was there before: a late bus's ride went on by its plan.
        askLive()
        return START_STICKY
    }

    // The arrival line is measured for the font size and the way the row reads (arrive()), which the notice itself
    // doesn't hold: a change of either posts it again, or the line stays as measured until the trip moves on.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        shown = null
        post(force = true)
    }

    override fun onDestroy() {
        wakeIn(null)
        beatIn(null)
        Speaker.shutdown()
        handler.removeCallbacksAndMessages(null)
        arrivals.shutdown()
        tracking?.invoke()
        tracking = null
        if (running === this) { running = null; uk.noammm.kav.ext.TripButtons.changed = null }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // However the trip ended (in Kav, on the notification or by itself), the service stops with it. One that never got
        // to the foreground stops with the trip still on.
        if (foreground) uk.noammm.kav.ext.TripButtons.ended()
        PayEntry.sync(this)
        super.onDestroy()
    }

    // seen: Kav is on the screen, without which Android gives this service no position, on Android 13 and older not even once it is.
    private fun goForeground(seen: Boolean): Boolean {
        val first = notice()?.let { build(this, it) } ?: NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_trip_notice)
            .setContentTitle(getString(R.string.app_name))
            .build()
        val special = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val located = seen && hasLocationPermission(this) &&
            start(first, special or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (!located && !start(first, special)) return false
        foreground = true
        PayEntry.sync(this)
        if (located) tracking = trackLocation(this, ::onFix, ::onRough, every = need.every, quality = need.quality)
        return true
    }

    // Location granted after the trip started.
    private fun track() {
        if (tracking != null || !foreground || !hasLocationPermission(this)) return
        // Android puts the notification up again with this.
        swiped = false
        val n = notice()?.let { build(this, it) } ?: return
        val special = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        if (start(n, special or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)) {
            tracking = trackLocation(this, ::onFix, ::onRough, every = need.every, quality = need.quality)
        }
    }

    private fun start(n: Notification, types: Int) = try {
        ServiceCompat.startForeground(this, ID, n, types)
        true
    } catch (e: RuntimeException) {
        false
    }

    private fun onFix(location: Location) {
        if (ending) return
        val f = Fix(location.latitude, location.longitude, location.fixTime(), location.speed, location.fixAccuracy())
        fix = f
        // The watch timer stops while the screen sleeps, and the fix can carry the trip past the last stop's
        // window before it runs again: every fix checks first, so "get off" isn't skipped.
        alertIfDue()
        closeAgain()
        val shell = TripBridge.fix
        if (shell != null) shell(f) else advance()
        post()
        tellLiveAgain()
    }

    private fun onRough(location: Location) {
        if (ending) return
        val f = Fix(location.latitude, location.longitude, location.fixTime(), location.speed, location.fixAccuracy())
        rough = f
        alertIfDue()
        closeAgain()
        val shell = TripBridge.fix
        if (shell != null) shell(f) else advance()
        post()
        tellLiveAgain()
    }

    // How closely the trip needs the rider's position: every second while walking and in the minutes before boarding
    // and getting off; once a minute while the ride is still a few minutes off; every two minutes on board far from
    // the stop, where the bus's own position tells the trip where it is.
    internal enum class Need(val every: Long, val quality: Int) {
        CLOSE(1_000L, LocationRequestCompat.QUALITY_HIGH_ACCURACY),
        // On those same steps with the screen off or another app in front, while the rider is still far from the step's
        // place (farFromStep): a
        // fix every five seconds, which every alert of a trip still comes in time by.
        AWAY(5_000L, LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY),
        WAITING(60_000L, LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY),
        RIDING(120_000L, LocationRequestCompat.QUALITY_LOW_POWER);

        // Whether each fix looks if this rate still holds (closeAgain).
        val eachFix get() = this != CLOSE
    }
    private var need = Need.CLOSE
    // Seconds until the time to leave, the bus waited for leaves, or the ride gets there, as last looked at; 0 on any other step.
    private var left = 0L

    private fun needNow(): Need {
        val close = closeNeed()
        if (close != Need.CLOSE) return close
        return if (relaxed()) Need.AWAY else Need.CLOSE
    }

    private fun relaxed(): Boolean {
        val power = getSystemService(android.os.PowerManager::class.java) ?: return false
        val (journey, step) = journey() ?: return false
        val s = journey.steps().getOrNull(step)
        return farFromStep(s, fix, System.currentTimeMillis() / 1000, power.isInteractive && Checks.onScreen, need == Need.AWAY)
    }

    private fun closeNeed(): Need {
        val (journey, step) = journey() ?: return Need.CLOSE
        val now = System.currentTimeMillis() / 1000
        return when (val s = journey.steps().getOrNull(step)) {
            // Once a minute until shortly before the time to leave, a rider who sets out sooner seen by it: a trip started in the
            // evening for the morning had the phone say exactly where it is every second, all night.
            is Step.Start -> {
                left = (uk.noammm.kav.ui.leaveTime(journey.trip, journey.resolved, journey.chosen, now)?.at ?: s.time) - now
                if (left > 180) Need.WAITING else Need.CLOSE
            }
            is Step.Wait -> {
                left = nextWaited(s, journey, now, gone).timeUtc - now
                if (left > 180) Need.WAITING else Need.CLOSE
            }
            is Step.Ride -> {
                left = rideLeft(journey, step, fix, now) ?: 0
                if (left > 480) Need.RIDING else Need.CLOSE
            }
            // A car says nothing of where it is but by the phone in it: close as getting out comes near.
            is Step.Car -> {
                left = uk.noammm.kav.ui.carLeft(s.leg, fix, now)
                if (left > 480) Need.WAITING else Need.CLOSE
            }
            else -> { left = 0; Need.CLOSE }
        }
    }

    // While the position is asked for less often than every second, each fix says whether that still holds: the tick
    // that picks the rate sleeps with the screen, and the rider would be at the stop before it ran again.
    private fun closeAgain() { if (need.eachFix) retune() }

    // Asks for the position as often as the step needs, whenever that changes.
    private fun retune() {
        val wanted = needNow()
        if (wanted == need) return
        need = wanted
        val stop = tracking ?: return
        stop()
        tracking = trackLocation(this, ::onFix, ::onRough, every = need.every, quality = need.quality)
    }

    private fun journey(): Pair<ActiveJourney, Int>? {
        TripBridge.journey?.let { return it() }
        val at = JourneyFile.mtime(this)
        if (at != cachedAt && writing == null) { cached = JourneyFile.load(this); cachedAt = at }
        cached?.let { (journey, step) ->
            if (System.currentTimeMillis() / 1000 > journey.trip.arr + JourneyFile.KEEP_S) {
                tellEnd(journey, step)
                JourneyFile.clear(this)
                cached = null
                cachedAt = -1L
            }
        }
        return cached
    }

    // The trip as it goes on, known at once and written behind it: until that is done, its file isn't read again (journey).
    private fun keep(journey: ActiveJourney, step: Int) {
        val mine = Any()
        cached = journey to step
        writing = mine
        JourneyFile.saveLater(this, journey, step) {
            handler.post { if (writing === mine) { cachedAt = JourneyFile.mtime(this); writing = null } }
        }
    }

    // Kept on disk so a restarted service doesn't repeat them.
    private fun alertIfDue() {
        val (journey, step) = journey() ?: return
        val trip = "${journey.trip.guid}:${journey.trip.dep}"
        // With its destination as changed on the way: a ride to another stop is told of that one too.
        val legs = journey.cutTrip().legs
        val sent = getSharedPreferences("trip-alerts", MODE_PRIVATE)
        val now = System.currentTimeMillis() / 1000
        if (trip != firedFor) {
            // As MainActivity leaves out a position from before the trip.
            fix?.let { if (it.at < now - OLD_FIX_S && firedFor.isNotEmpty()) fix = null }
            // One trip begun in place of another: what was said of that one leaves the shade.
            if (firedFor.isNotEmpty()) NotificationManagerCompat.from(this).cancel(ALERT_ID)
            firedFor = trip
            fired.clear()
            val before = sent.getString(trip, null)
            before?.let { fired.addAll(it.split(',')) }
            // Also one ended and begun again, whose earlier alerts are kept: not this service started again under its trip.
            if (before == null || sent.getBoolean(OVER, false)) beganAt = now
            sent.edit().remove(OVER).apply()
            showAgain()
        } else alertedLegs?.takeIf { it !== legs && !uk.noammm.kav.data.sameButRoads(it, legs) }?.let { was ->
            // Gone on with a new route under its own name (Replan): the alert of the failure or the ride behind it leaves the shade.
            val kept = firedAfterSwitch(fired, was, legs)
            fired.clear(); fired.addAll(kept)
            sent.edit().clear().putString(trip, fired.joinToString(",")).apply()
            if (shownAlert()?.let { (shown, _) -> goesAtSwitch(shown, was, legs) } == true) NotificationManagerCompat.from(this).cancel(ALERT_ID)
            // Other rides than before: a new route, and not only a walk that followed the rider down another street.
            if (ridesOf(was) != ridesOf(legs)) showAgain()
        }
        alertedLegs = legs
        val latest = listOfNotNull(fix, TripBridge.fixNow?.invoke()).maxByOrNull { it.at }
        // Started with the time to leave already here, the trip's own card says it as it opens: no alert over it too. Known a
        // moment later, once the phone has said where it is.
        if (now - beganAt <= BEGINS_S) leaveAlert(journey, step, latest, now, fired)?.let {
            fired.add(it.key)
            sent.edit().clear().putString(trip, fired.joinToString(",")).apply()
        }
        // The phone is woken for it all the same, as it may be asleep again before its first place comes.
        val times = Prefs.getOffAt(this)
        if (!heard(now, soundedAt, otherSounds())) { wakeFor(journey, step, latest, now, times); askAgain(); return }
        // An alert whose step is over leaves the shade: the bus boarded or gone, the ride got off, the walk done.
        shownAlert()?.let { (shown, until) ->
            lostSince = hurryLostAt(shown, journey, step, latest, now, gone, lostSince)
            if (!alertStillDue(shown, journey, step, now, until, latest) || lostSince != 0L && now - lostSince >= MADE_LASTS_S) NotificationManagerCompat.from(this).cancel(ALERT_ID)
        }
        toldTooEarly(journey, step, latest, now, fired)?.let {
            takeBack(it, journey, step, fired)
            sent.edit().clear().putString(trip, fired.joinToString(",")).apply()
            if (lastAlert == it) NotificationManagerCompat.from(this).cancel(ALERT_ID)
        }
        val missed = rideGone(gone, journey.steps(), step, journey.resolved, journey.chosen, latest, now)
        if (missed != 0L && missed != gone) showAgain()
        gone = missed
        walkMade(journey, step, latest, now, gone)?.let {
            if (fired.add(it)) sent.edit().clear().putString(trip, fired.joinToString(",")).apply()
        }
        val getOff = if (placeToCome(latest, now - upSince, canLocate(this))) emptySet() else times
        val closeKey = (journey.steps().getOrNull(step) as? Step.Ride)?.let { "ride-${it.legIndex}" }
        val (due, again) = nextAlertOf(journey, step, latest, now, gone, fired, getOff, TicketStore.kept)
            ?: run { wakeFor(journey, step, latest, now, times); return }
        // As Kav's own language says it, for a phone with no voice for an added one.
        val own = if (T.words == null) due.spoken else T.inOwn { again()?.spoken } ?: due.spoken
        toldOf(due, now, fired)
        wakeFor(journey, step, latest, now, times)
        lastAlert = due.key
        if (due.kind != AlertKind.TURN) showAgain()
        soundedAt = now
        askAgain()
        sent.edit().clear().putString(trip, fired.joinToString(",")).apply()
        // Getting off a train with its entrance still open in Kav: the exit ticket, one tap away.
        val exit = due.key == closeKey && PayEntry.chosen(this) && exitTicketDue(journey, step, TicketStore.kept, now * 1000)
        alert(this, due.title, if (exit) due.text + T(" · Make your exit ticket", " · צרו את כרטיס היציאה") else due.text,
            if (exit) T("Exit ticket", "כרטיס יציאה") to PayEntry.pay(this, RavPass.Section.TRAIN) else null, due.key, due.until, due.kind)
        val spoken = if (due.turn) Prefs.spokenTurns(this) else Prefs.spokenAlerts(this)
        // During a call Speaker decides by itself what may be said, where only the rider hears it.
        // A turn's notification makes no sound to wait for.
        if (spoken && (Speaker.mayTalk(this) || Speaker.inCall(this))) {
            if (due.turn) Speaker.say(this, due.spoken, due.key, own) else Speaker.sayAfterSound(this, due.spoken, due.key, own)
        }
    }

    // When Kav's alerts that aren't the trip's (a followed bus, a saved trip) were last posted, each under a tag of its own.
    private fun otherSounds(): Long = runCatching {
        getSystemService(android.app.NotificationManager::class.java).activeNotifications.filter { it.tag != null }.maxOfOrNull { it.postTime / 1000 }
    }.getOrNull() ?: 0L

    // What else is due is told as soon as the last sound was heard, the phone kept from sleeping before that.
    private fun askAgain() {
        handler.removeCallbacks(nextSound)
        handler.postDelayed(nextSound, AGAIN_MS)
        runCatching {
            getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "kav:trip-alert").acquire(2 * AGAIN_MS)
        }
    }

    // The timers here stop while the phone sleeps, and far from the stop its position comes every two minutes or, with no
    // permission, never: the phone is woken once for the next get-off alert, at the time it's due as known now. An alarm to
    // this service's own listener, so it needs no permission and goes with the service. Android puts it off while the phone lies
    // still for long (doze), by 11 minutes once, so beside it goes one that isn't put off (dozeWake); the second of the two
    // to come finds nothing due.
    private var wakeAt = 0L
    // When what that one is set for is due, 0 with none set; and when it came in the last hour, as Android counts them.
    private var dozeDue = 0L
    private val dozeCame = ArrayDeque<Long>()
    private val wake = AlarmManager.OnAlarmListener { woken() }

    private fun woken() {
        if (wakeAt <= SystemClock.elapsedRealtime()) wakeAt = 0L
        if (!ending) { alertIfDue(); post() }
    }

    private fun wokenInDoze() {
        dozeDue = 0L
        val power = getSystemService(android.os.PowerManager::class.java)
        if (power != null && (power.isDeviceIdleMode || power.isPowerSaveMode)) dozeCame.add(SystemClock.elapsedRealtime())
        woken()
    }

    private fun wakeFor(journey: ActiveJourney, step: Int, fix: Fix?, now: Long, getOff: Set<Int>) {
        wakeIn(getOffWake(journey, step, fix, now, fired, getOff))
        while (dozeCame.isNotEmpty() && SystemClock.elapsedRealtime() - dozeCame.first() >= 3_600_000) dozeCame.removeFirst()
        val doze = dozeWake(journey, step, fix, now, fired, getOff, LineAlerts.exactAllowed(this), dozeCame.size) ?: return
        val due = SystemClock.elapsedRealtime() + doze.due * 1000
        if (dozeDue != 0L && kotlin.math.abs(due - dozeDue) < WAKE_SLACK_MS) return
        dozeDue = due
        LineAlerts.wake(this, System.currentTimeMillis() / 1000 + doze.at, act(this, ACT_WAKE))
    }

    private fun wakeIn(seconds: Long?) {
        val alarms = getSystemService(AlarmManager::class.java) ?: return
        if (seconds == null) {
            if (wakeAt != 0L) alarms.cancel(wake)
            wakeAt = 0L
            if (dozeDue != 0L) LineAlerts.wake(this, null, act(this, ACT_WAKE))
            dozeDue = 0L
            return
        }
        val at = SystemClock.elapsedRealtime() + seconds * 1000
        // The time moves a little with each position: only a real change sets it again.
        if (wakeAt != 0L && kotlin.math.abs(at - wakeAt) < WAKE_SLACK_MS) return
        wakeAt = at
        alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "kav-get-off", wake, handler)
    }

    // The key of the trip alert in the shade and the time its bus leaves (a leave alert's, else 0), from the alert itself,
    // so a service started again still knows them; null when none is there (never given, swiped away or tapped).
    private fun shownAlert(): Pair<String, Long>? = runCatching {
        getSystemService(android.app.NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == ALERT_ID }?.notification?.extras?.let { e -> e.getString(EXTRA_ALERT)?.let { it to e.getLong(EXTRA_UNTIL) } }
    }.getOrNull()

    // The trip's live times with Kav's screen gone, swiped from the recent apps or closed by Android, as often as with it
    // there (MainActivity): without them the notification went on by the timetable. Not waited for by anything else here, so
    // on a thread of its own.
    private var askedLiveAt = 0L

    private fun askLive() {
        if (TripBridge.journey != null) return
        val (journey, _) = journey() ?: return
        val now = SystemClock.elapsedRealtime()
        if (askedLiveAt != 0L && now - askedLiveAt < (if (resting) REST_POLL_MS else journey.resolved.pollSecs.coerceIn(15, 120) * 1000L) - WAKE_SLACK_MS / 2) return
        if (!uk.noammm.kav.data.KavPlan.refreshes(journey.trip)) return
        val first = askedLiveAt == 0L
        askedLiveAt = now
        Thread({
            val fresh = runCatching {
                if (first) Prefs.loadSources(this)
                liveNow(journey)
            }.getOrNull() ?: return@Thread
            handler.post {
                // Unless it ended, changed its route or got its screen back meanwhile.
                val (on, step) = cached ?: return@post
                if (ending || TripBridge.journey != null || on.trip !== journey.trip) return@post
                val next = on.copy(resolved = fresh)
                keep(next, step)
                post()
            }
        }, "kav-trip-live").apply { isDaemon = true }.start()
    }

    private var arrivedAt = 0L

    private fun advance() {
        if (TripBridge.journey != null) return
        val (journey, step) = journey() ?: return
        val steps = journey.steps()
        val now = System.currentTimeMillis() / 1000
        val latest = listOfNotNull(fix, rough).maxByOrNull { it.at }
        val chosen = boardedLine(steps, step, journey.resolved, journey.chosen, now, latest)
        var moved = journeyProgress(
            steps, step, journey.resolved, chosen, now,
            latest, canLocate(this), Prefs.beginTripsImmediately(this),
            journey.fromHere, now - upSince, gone,
        )
        // There, as in the app: the trip shows it's arrived, and ends a little later.
        if (tripOver(journey, steps, moved, now, latest, gone)) {
            if (arrivedAt == 0L) { arrivedAt = now; LiveShare.arriving(journey.cutTrip().arr) }
            else if (now - arrivedAt >= endsAfter(journey.trip)) { arrivedAt = 0L; end(); return }
            moved = steps.lastIndex
        } else arrivedAt = 0L
        val noted = (if (chosen == journey.chosen) journey else journey.copy(chosen = chosen)).noted(moved, arrivedAt != 0L && atItsEnd(steps, journey.resolved, chosen, now, latest), now)
        if (moved == step && noted === journey) return
        keep(noted, moved)
        if (moved != step) tellStep(noted, moved)
    }

    // The Pay or Show ticket the notification offers now, with paying turned on (set up or not: PayEntry.chosen).
    private fun payNow(): TripPay? {
        if (!PayEntry.chosen(this)) return null
        val (journey, step) = journey() ?: return null
        TicketStore.load(this)
        val latest = listOfNotNull(fix, TripBridge.fixNow?.invoke()).maxByOrNull { it.at }
        return tripPay(journey, step, TicketStore.kept, System.currentTimeMillis(), latest)
    }

    private fun notice(): TripNotice? {
        val (journey, step) = journey() ?: return null
        val latest = listOfNotNull(fix, TripBridge.fixNow?.invoke()).maxByOrNull { it.at }
        val n = tripNotice(journey, step, latest, System.currentTimeMillis() / 1000, Prefs.accent(this), gone)
        return if (asking) n?.askingEnd() else n
    }

    // Extensions start afresh with Kav and know nothing of the trip under way: told it once they have started. With the
    // screen there by then, MainActivity tells them.
    private fun tellStart() {
        Thread({
            uk.noammm.kav.ext.ExtApp.awaitStarted(EXT_WAIT_MS)
            handler.post {
                if (ending || running !== this || TripBridge.journey != null) return@post
                val (journey, step) = journey() ?: return@post
                val latest = fix
                arrivals.execute { runCatching { uk.noammm.kav.ext.TripEvents.started(journey, step, latest) } }
            }
        }, "kav-trip-start").apply { isDaemon = true }.start()
    }

    // Extensions following the trip are told its arrival as it moves (TripEvents.arrival), off the main thread.
    private fun tellArrival() {
        val (journey, step) = journey() ?: return
        val latest = listOfNotNull(fix, TripBridge.fixNow?.invoke()).maxByOrNull { it.at }
        arrivals.execute { runCatching { uk.noammm.kav.ext.TripEvents.arrival(journey, step, latest) } }
    }

    // A live link of the trip (LiveShare) is told what's new, with the position the trip already has: none is asked for it.
    // The tick sleeps with the phone, so a fix that comes a while after it tells the link too, and where none comes the phone
    // is woken once the link's page has heard nothing for as long as it's promised to (LiveShare.beatIn).
    private var liveToldAt = 0L
    private var beatAt = 0L
    private val beat = AlarmManager.OnAlarmListener {
        beatAt = 0L
        if (!ending) tellLive()
    }

    private fun tellLive() {
        val (journey, step) = journey() ?: return
        liveToldAt = SystemClock.elapsedRealtime()
        val latest = listOfNotNull(fix, TripBridge.fixNow?.invoke()).maxByOrNull { it.at }
        val awake = if (LiveShare.on) LiveShare.awake(this) else null
        arrivals.execute {
            runCatching { LiveShare.tick(this, journey, step, latest) }
            awake?.let(LiveShare::rest)
        }
        beatIn(LiveShare.beatIn())
    }

    private fun tellLiveAgain() { if (SystemClock.elapsedRealtime() - liveToldAt >= TICK_MS) tellLive() }

    private fun beatIn(seconds: Long?) {
        val at = if (seconds == null) 0L else SystemClock.elapsedRealtime() + seconds * 1000
        if (kotlin.math.abs(at - beatAt) < WAKE_SLACK_MS) return
        val alarms = getSystemService(AlarmManager::class.java) ?: return
        beatAt = at
        if (at == 0L) alarms.cancel(beat) else alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "kav-live-share", beat, handler)
    }

    // The trip moved on to another step here with Kav's screen gone (advance): extensions following it are told. With the
    // screen there, MainActivity tells them as it sees the step change.
    private fun tellStep(journey: ActiveJourney, step: Int) {
        val latest = fix
        arrivals.execute { runCatching { uk.noammm.kav.ext.TripEvents.moved(journey, step, latest) } }
    }

    // A trip ended here with Kav's screen gone: extensions following it are told, after any arrival still on its way to
    // them. With the screen there, MainActivity tells them as it sees the trip go.
    private fun tellEnd(journey: ActiveJourney, step: Int) {
        val latest = fix
        arrivals.execute { runCatching { uk.noammm.kav.ext.TripEvents.ended(journey, step, latest) } }
    }

    // The notification swiped away is back: an alert that sounds, a bus missed or a new route.
    private fun showAgain() {
        if (!swiped) return
        swiped = false
        soundedAt = System.currentTimeMillis() / 1000
        shown = null
        handler.post { post(force = true) }
    }

    private fun post(force: Boolean = false) {
        if (!foreground || ending) return
        if (swiped) {
            if (journey() == null) finish()
            return
        }
        val wait = MIN_GAP_MS - (System.currentTimeMillis() - postedAt)
        if (!force && wait > 0) {
            handler.removeCallbacks(settle)
            handler.postDelayed(settle, wait)
            return
        }
        val n = notice() ?: run { finish(); return }
        val pay = runCatching { payNow() }.getOrNull()
        if (n == shown && pay == shownPay) return
        shown = n
        shownPay = pay
        postedAt = System.currentTimeMillis()
        try { NotificationManagerCompat.from(this).notify(ID, build(this, n, pay)) } catch (_: SecurityException) {}
    }

    private fun end() {
        // First, so no fix, tick or alert queued behind this one can post the notification again.
        ending = true
        wakeIn(null)
        beatIn(null)
        handler.removeCallbacksAndMessages(null)
        tracking?.invoke()
        tracking = null
        if (TripBridge.end == null) journey()?.let { (journey, step) -> tellEnd(journey, step) }
        cached = null
        cachedAt = -1L
        writing = null
        // As onDestroy does, which no longer sees itself as running: an extension's button change can't reach it.
        if (running === this) { running = null; uk.noammm.kav.ext.TripButtons.changed = null }
        TripBridge.end?.invoke()
        JourneyFile.clear(this)
        NotificationManagerCompat.from(this).cancel(ID)
        finish()
    }

    private fun finish() {
        getSharedPreferences("trip-alerts", MODE_PRIVATE).edit().putBoolean(OVER, true).apply()
        // The trip is over: its live link says it arrived, or goes (LiveShare).
        LiveShare.tripGone(this)
        NotificationManagerCompat.from(this).cancel(ALERT_ID)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        private const val ID = 7
        private const val ALERT_ID = 8
        private const val CHANNEL = "navigation"
        // How long a service Android started again waits for the extensions to start.
        private const val EXT_WAIT_MS = 30_000L
        private const val ACT_END = "uk.noammm.kav.trip.END"
        private const val ACT_END_SURE = "uk.noammm.kav.trip.END_SURE"
        private const val ACT_KEEP = "uk.noammm.kav.trip.KEEP"
        private const val ACT_SWIPED = "uk.noammm.kav.trip.SWIPED"
        private const val ACT_BACK = "uk.noammm.kav.trip.BACK"
        private const val ACT_WAKE = "uk.noammm.kav.trip.WAKE"
        private const val ACT_EXT = "uk.noammm.kav.trip.EXT"
        private const val EXTRA_EXT = "uk.noammm.kav.trip.EXT_ID"
        private const val EXTRA_ID = "uk.noammm.kav.trip.BUTTON"
        // On what a tap on the trip's notification or one of its alerts opens Kav with: the trip itself opens (PendingTrip).
        const val EXTRA_TRIP = "uk.noammm.kav.trip.OPEN"
        private const val EXTRA_ALERT = "uk.noammm.kav.trip.ALERT"
        private const val EXTRA_UNTIL = "uk.noammm.kav.trip.ALERT_UNTIL"
        internal const val PROMOTED = "android.requestPromotedOngoing"
        private const val TICK_MS = 15_000L
        private const val BEGINS_S = 20L
        // In "trip-alerts": its trip ended.
        private const val OVER = "over"
        private const val MIN_GAP_MS = 2_000L
        private const val ALERT_MS = 5_000L
        private const val AGAIN_MS = 1_000L
        private const val WAKE_SLACK_MS = 10_000L
        private const val REST_S = 480L
        private const val ASK_MS = 15_000L
        private const val ASK_GUARD_MS = 1_000L

        private var running: TripService? = null
        val showing get() = running != null
        // The ride waited for that left without the rider, as the service knows it: what is opened later starts from it.
        val goneNow get() = running?.gone ?: 0L
        // The trip under way as the service has it, with its live times, which its file doesn't keep.
        val kept get() = running?.journey()

        // The phone's screen is off and nothing of the trip comes for minutes yet: its live times can be asked for less
        // often, and no alert waits for them.
        val resting get() = running?.let {
            it.left > REST_S && it.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false
        } == true

        fun show(ctx: Context) {
            running?.let { it.track(); it.post(); return }
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
            runCatching { ctx.startForegroundService(Intent(ctx, TripService::class.java)) }
        }

        // For TripBack: the trip kept goes on being told of, by its times until Kav is opened (track).
        fun back(ctx: Context) {
            if (running == null && NotificationManagerCompat.from(ctx).areNotificationsEnabled() && JourneyFile.load(ctx) != null)
                runCatching { ctx.startForegroundService(Intent(ctx, TripService::class.java).setAction(ACT_BACK)) }
        }

        fun repost() { running?.post() }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, TripService::class.java))
            NotificationManagerCompat.from(ctx).cancel(ALERT_ID)
        }

        internal fun alert(ctx: Context, title: String, text: String, action: Pair<String, Intent>? = null, key: String? = null, until: Long = 0,
            kind: AlertKind = AlertKind.ALERT) {
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
            ensureAlerts(ctx)
            val n = NotificationCompat.Builder(ctx, kind.channel)
                .setSmallIcon(R.drawable.ic_trip_notice)
                .setContentTitle(title)
                .setContentText(text)
                .setColor(Prefs.accent(ctx))
                .setContentIntent(openApp(ctx))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .apply { action?.let { (label, i) -> addAction(0, label, PayEntry.pending(ctx, i, 4)) } }
                .apply { key?.let { addExtras(Bundle().apply { putString(EXTRA_ALERT, it); putLong(EXTRA_UNTIL, until) }) } }
                .build()
            runCatching { NotificationManagerCompat.from(ctx).notify(ALERT_ID, n) }
        }

        // The alerts' channels (AlertKind), apart from the trip's notice, which changes every few seconds and can have the phone
        // quiet the alerts posted beside it. All of them were one once, "trip-alerts": a rider who quieted that one, or gave
        // it another sound, has the same on the ones made from it. Only as a channel is made; from then on each is the rider's.
        private fun ensureAlerts(ctx: Context) {
            val nm = NotificationManagerCompat.from(ctx)
            val before = nm.getNotificationChannel(AlertKind.ALERT.channel)
            for (kind in AlertKind.entries) {
                val made = nm.getNotificationChannel(kind.channel)
                val channel = NotificationChannelCompat.Builder(kind.channel, made?.importance ?: minOf(kind.importance, before?.importance ?: kind.importance))
                    .setName(when (kind) {
                        AlertKind.ALERT -> T("Trip alerts", "התראות נסיעה")
                        AlertKind.COMING -> T("Your line is arriving", "הקו שלכם מגיע")
                        AlertKind.TURN -> T("Turns on a walk", "פניות בהליכה")
                    })
                    .setVibrationPattern(kind.buzz)
                    .setVibrationEnabled(before?.shouldVibrate() ?: true)
                if (kind == AlertKind.ALERT) channel.setDescription(T(
                    "When to get off or change, and when a free transfer is about to end",
                    "מתי לרדת או להחליף, ומתי מעבר חינם עומד להסתיים",
                ))
                if (kind == AlertKind.TURN) channel.setSound(null, null)
                val sound = before?.takeIf { made == null && kind == AlertKind.COMING }
                // A sound Kav may not read, from the rider's own files, has Android refuse the channel: the phone's usual one then.
                if (sound == null || runCatching { nm.createNotificationChannel(channel.setSound(sound.sound, sound.audioAttributes).build()) }.isFailure) {
                    if (sound != null) channel.setSound(android.provider.Settings.System.DEFAULT_NOTIFICATION_URI, android.app.Notification.AUDIO_ATTRIBUTES_DEFAULT)
                    nm.createNotificationChannel(channel.build())
                }
            }
        }

        private fun ensureChannel(ctx: Context) {
            val nm = NotificationManagerCompat.from(ctx)
            nm.deleteNotificationChannel("trip")
            // Not high, which dropped a banner over Kav's own top bar at each Start to say what the screen under it says. Android
            // lowers a channel that was made higher, but for a rider who set its importance themselves, whose choice stays.
            nm.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName(T("Live navigation", "ניווט חי"))
                    .setDescription(T(
                        "Step-by-step guidance while a trip is on",
                        "הנחיה צעד־אחר־צעד בזמן נסיעה",
                    ))
                    .build(),
            )
        }

        private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).putExtra(EXTRA_TRIP, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun act(ctx: Context, action: String): PendingIntent = PendingIntent.getService(
            ctx, action.hashCode(), Intent(ctx, TripService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun build(ctx: Context, n: TripNotice, pay: TripPay? = null): Notification {
            val accent = Prefs.accent(ctx)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) live(ctx, n, accent, pay) else compat(ctx, n, accent, pay)
        }

        // The arrival line as it fits beside the title on one row: measured as Android draws it there, 12 sp in the
        // system's body font at the phone's font size, against the 72 dp it allows (arrivalLine).
        private fun arrive(ctx: Context, n: TripNotice): String {
            val m = ctx.resources.displayMetrics
            val system = android.content.res.Resources.getSystem()
            val family = system.getIdentifier("config_bodyFontFamily", "string", "android").takeIf { it != 0 }
                ?.let { runCatching { system.getString(it) }.getOrNull() } ?: "sans-serif"
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.create(family, android.graphics.Typeface.NORMAL)
                textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, m)
            }
            return arrivalLine(n, paint::measureText, android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_DIP, 72f, m),
                rtlRow = systemRtl())
        }

        private fun systemRtl() =
            android.content.res.Resources.getSystem().configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL

        // "Pay" or "Show ticket", through Kav's own screen (PayEntry).
        private fun payAction(ctx: Context, pay: TripPay): Pair<String, PendingIntent> =
            if (pay.ticket != null) T("Show ticket", "הצגת הכרטיס") to PayEntry.pending(ctx, PayEntry.ticket(ctx, pay.ticket), 5)
            else T("Pay", "תשלום") to PayEntry.pending(ctx, PayEntry.pay(ctx, pay.section, pay.ride), 5)

        // The notification's buttons: Kav's own ("pay" or "ticket", then "end"), or as an extension that provides
        // "trip.notification" puts them (TripButtons), its own buttons' taps coming back here (ACT_EXT).
        // While it asks whether to end the trip (asking), only the question's two: Keep going on the side End trip was.
        private fun buttons(ctx: Context, pay: TripPay?, n: TripNotice): List<Pair<String, PendingIntent>> {
            val own = buildList {
                pay?.let { p -> payAction(ctx, p).let { (label, pi) -> add(Triple(if (p.ticket != null) "ticket" else "pay", label, pi)) } }
                add(Triple("end", if (n.follows) stopFollowing() else T("End trip", "סיום נסיעה"), act(ctx, ACT_END)))
            }
            val ride = pay?.ride?.ride?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
            val shown = uk.noammm.kav.ext.TripButtons.of(own.map { it.first to it.second }, ride)
            if (n.asking) {
                val keep = T("Keep going", "להמשיך") to act(ctx, ACT_KEEP)
                val end = T("End trip", "סיום נסיעה") to act(ctx, ACT_END_SURE)
                return if (shown.indexOfFirst { it.owner == null && it.id == "end" } > 0) listOf(end, keep) else listOf(keep, end)
            }
            return shown.map { b ->
                val owner = b.owner
                b.label to if (owner == null) own.first { it.first == b.id }.third else PendingIntent.getService(
                    ctx, (owner + "|" + b.id).hashCode(),
                    Intent(ctx, TripService::class.java).setAction(ACT_EXT).putExtra(EXTRA_EXT, owner).putExtra(EXTRA_ID, b.id),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
        }

        @RequiresApi(Build.VERSION_CODES.BAKLAVA)
        private fun live(ctx: Context, n: TripNotice, accent: Int, pay: TripPay?): Notification {
            // Android runs the bar the phone's language's way: turned around where Kav's reads the other way.
            val turned = T.rtl != systemRtl()
            val style = Notification.ProgressStyle()
                .setStyledByProgress(false)
                .setProgressSegments((if (turned) n.parts.reversed() else n.parts).map { (length, colour) -> Notification.ProgressStyle.Segment(length).setColor(colour) })
                .setProgress(if (turned) n.max - n.progress else n.progress)
                .setProgressTrackerIcon(Icon.createWithBitmap(trackerIcon(n.glyph, n.tint)))
            return Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_trip_notice)
                .setContentTitle(n.title)
                .setContentText(n.text)
                .setSubText(arrive(ctx, n))
                .setLargeIcon(Icon.createWithBitmap(plateIcon(n.glyph, n.tint)))
                .setStyle(style)
                .setShortCriticalText(n.chip.ifEmpty { null })
                .apply { for ((label, pi) in buttons(ctx, pay, n)) addAction(Notification.Action.Builder(null as Icon?, label, pi).build()) }
                .setContentIntent(openApp(ctx))
                .setDeleteIntent(act(ctx, ACT_SWIPED))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setColor(accent)
                .setCategory(Notification.CATEGORY_NAVIGATION)
                // The next step at a glance on the lock screen, without unlocking.
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addExtras(Bundle().apply { putBoolean(PROMOTED, true) })
                .build()
        }

        private fun compat(ctx: Context, n: TripNotice, accent: Int, pay: TripPay?): Notification =
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_trip_notice)
                .setContentTitle(n.title)
                .setContentText(n.text)
                .setSubText(arrive(ctx, n))
                .setLargeIcon(plateIcon(n.glyph, n.tint))
                .setProgress(n.max, n.progress, false)
                .apply { for ((label, pi) in buttons(ctx, pay, n)) addAction(0, label, pi) }
                .setContentIntent(openApp(ctx))
                .setDeleteIntent(act(ctx, ACT_SWIPED))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setColor(accent)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
    }
}

// With Kav not looked at, the position is asked for less often once the rider is over AWAY_M from the step's place, and
// closely again inside AWAY_BACK_M, so a rider standing at the edge doesn't switch at every fix.
private const val AWAY_M = 500.0
private const val AWAY_BACK_M = 400.0
private const val AWAY_FIX_AGE_S = 60L
private const val AWAY_FIX_ACCURACY_M = 50f

// Whether a trip may ask for the position less often (already: it does now): Kav isn't looked at (the screen is off, or
// another app is in front and Kav's small window isn't up) and the latest fix, fresh and accurate, is well away from the
// step's place, where the walk ends or the rider boards or gets off. With no such fix, or on a step with no place, it
// may not.
internal fun farFromStep(step: Step?, fix: Fix?, now: Long, watched: Boolean, already: Boolean): Boolean {
    if (watched || fix == null || now - fix.at > AWAY_FIX_AGE_S || fix.accuracy > AWAY_FIX_ACCURACY_M) return false
    val place = when (step) {
        is Step.Walk, is Step.Ride, is Step.Car -> step.focus.lastOrNull()
        is Step.Wait -> step.focus.firstOrNull()
        else -> null
    } ?: return false
    return uk.noammm.kav.ui.metres(fix.lat, fix.lon, place.first, place.second) > if (already) AWAY_BACK_M else AWAY_M
}

// The rides a trip takes, for telling a new route from the same one moved on.
internal fun ridesOf(legs: List<Transit.Leg>): List<Pair<Long, Int>> =
    legs.filter { it.kind == Transit.LegKind.RIDE }.map { it.tripId to it.fromStop }

object TripBridge {
    @Volatile var end: (() -> Unit)? = null
    @Volatile var journey: (() -> Pair<ActiveJourney, Int>?)? = null
    // The step card navigation shows, -1 while it isn't open.
    @Volatile var shown: (() -> Int)? = null
    @Volatile var fix: ((Fix) -> Unit)? = null
    @Volatile var fixNow: (() -> Fix?)? = null
    // The trip under way goes on as next, on the step given, when it is still was (Kav.switchTrip). On the main thread.
    @Volatile var switchTo: ((was: ActiveJourney, next: ActiveJourney, step: Int) -> Boolean)? = null
}

// Kav updated or the phone started again in the middle of a trip: Android brings no service back then, and the trip went on with
// no notification and nobody to say when to get off until the rider opened Kav.
class TripBack : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) = TripService.back(ctx)
}
