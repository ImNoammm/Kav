// Deterministic checks for the last-bus warning's time logic (app/src/main/java/uk/noammm/kav/data/LastRide.kt).
// Plain JVM, no Android, no test framework. To run, from the repository root, with a Kotlin/JVM compiler
// (kotlinc, or kotlin-compiler-embeddable.jar from Maven Central):
//
//   kotlinc -d /tmp/last-ride-check \
//     android/app/src/main/java/uk/noammm/kav/data/LastRide.kt android/checks/LastRideCheck.kt
//   java -cp /tmp/last-ride-check LastRideCheckKt
//
// Prints "PASS: N checks" or throws at the first failure.
import uk.noammm.kav.data.LastRide
import uk.noammm.kav.data.LastRide.Live
import uk.noammm.kav.data.LastRide.Row
import uk.noammm.kav.data.LastRide.State

// Plain JVM tests for the last-bus warning's time logic. Run: compile with LastRide.kt, run main.
var checks = 0
fun check(name: String, cond: Boolean) {
    checks++
    if (!cond) throw AssertionError("FAILED: $name")
}

fun main() {
    val base = 1_700_000_000L // any service-day base, epoch seconds
    val mon = 1
    val tue = 2

    // lastDeparture: picks the latest of the chosen lines, that day only.
    val rows = listOf(
        Row("10", "צפון", mask(mon, tue), 22 * 3600L),
        Row("20", "דרום", mask(mon, tue), 23 * 3600L + 1800),
        Row("30", "מזרח", mask(tue), 21 * 3600L),
    )
    check("latest of chosen lines", LastRide.lastDeparture(rows, setOf("10", "20"), emptySet(), mon, base) == base + 23 * 3600L + 1800)
    check("single line", LastRide.lastDeparture(rows, setOf("10"), emptySet(), mon, base) == base + 22 * 3600L)
    check("line not running that day", LastRide.lastDeparture(rows, setOf("30"), emptySet(), mon, base) == null)
    check("line running that day", LastRide.lastDeparture(rows, setOf("30"), emptySet(), tue, base) == base + 21 * 3600L)
    check("no chosen lines", LastRide.lastDeparture(rows, setOf("99"), emptySet(), mon, base) == null)

    // Trains: the choice is where the trip ends, and line numbers are ignored.
    val trains = listOf(
        Row("", "נהריה", mask(mon), 22 * 3600L),
        Row("", "באר שבע", mask(mon), 23 * 3600L),
    )
    check("toward picks by end", LastRide.lastDeparture(trains, setOf("10"), setOf("באר שבע"), mon, base) == base + 23 * 3600L)
    check("toward empty end", LastRide.lastDeparture(trains, emptySet(), setOf("חיפה"), mon, base) == null)

    // After midnight: a 1:20am trip belongs to the day it started on, never to the next calendar day.
    val late = listOf(Row("10", "צפון", mask(mon), 25 * 3600L + 1200))
    check("after midnight on its service day", LastRide.lastDeparture(late, setOf("10"), emptySet(), mon, base) == base + 25 * 3600L + 1200)
    check("after midnight not on the next day", LastRide.lastDeparture(late, setOf("10"), emptySet(), tue, base) == null)

    // plan: fires at the warning time, through the grace window, not before and not after.
    val lastAt = base + 23 * 3600L + 1800
    val warnAt = lastAt - 20 * 60
    val grace = 600L
    fun st(quiet: Long = 0, warnMin: Int = 20, at: Long = lastAt) = State(7, at, warnMin, quiet)
    check("fires at warning time", LastRide.plan(listOf(st()), warnAt, grace).fire == listOf(7L))
    check("fires within grace for a late phone", LastRide.plan(listOf(st()), warnAt + 300, grace).fire == listOf(7L))
    check("fires until grace after departure", LastRide.plan(listOf(st()), lastAt + grace, grace).fire == listOf(7L))
    check("not after grace", LastRide.plan(listOf(st()), lastAt + grace + 1, grace).fire.isEmpty())
    check("wake before warning time", LastRide.plan(listOf(st()), warnAt - 60, grace).wakeAt == warnAt)
    check("no fire before warning time", LastRide.plan(listOf(st()), warnAt - 60, grace).fire.isEmpty())

    // A swipe-away (or having already fired) quiets the same bus: no second warning, no further wake for it.
    check("quieted bus does not refire", LastRide.plan(listOf(st(quiet = warnAt)), warnAt + 120, grace).fire.isEmpty())
    check("quieted at departure does not refire in grace", LastRide.plan(listOf(st(quiet = lastAt)), lastAt + grace, grace).fire.isEmpty())
    check("quieted pending alert sets no wake", LastRide.plan(listOf(st(quiet = warnAt)), warnAt - 60, grace).wakeAt == null)

    // Next day's bus: its warning time is past yesterday's quiet, so it fires again.
    val nextAt = lastAt + 24 * 3600
    check("fires again next day", LastRide.plan(listOf(st(quiet = lastAt + grace, at = nextAt)), nextAt - 20 * 60, grace).fire == listOf(7L))

    // The warning lead is the alert's own choice.
    check("chosen lead 45m", LastRide.plan(listOf(st(warnMin = 45)), lastAt - 45 * 60, grace).fire == listOf(7L))
    check("late phone still fires with chosen lead", LastRide.plan(listOf(st(warnMin = 45)), lastAt - 20 * 60, grace).fire == listOf(7L))
    check("before a 45m lead only a wake", LastRide.plan(listOf(st(warnMin = 45)), lastAt - 46 * 60, grace).let { it.fire.isEmpty() && it.wakeAt == lastAt - 45 * 60 })

    // Several alerts: the wake is the nearest warning time.
    val early = State(1, lastAt - 3600, 20, 0)
    check("wake is nearest of many", LastRide.plan(listOf(st(), early), lastAt - 6000, grace).wakeAt == lastAt - 3600 - 20 * 60)

    // liveLast: the live arrival that is the last bus, and only that one.
    val live = listOf(
        Live("10", "צפון", lastAt - 40 * 60),   // an earlier bus, too far off to be the last one
        Live("20", "דרום", lastAt + 5 * 60),    // the last bus, 5 minutes late
        Live("30", "מזרח", lastAt),             // a line the rider did not choose
    )
    check("live match is the last bus", LastRide.liveLast(live, setOf("20"), emptySet(), lastAt, 30 * 60) == lastAt + 5 * 60)
    check("stale live ignored, timetable kept", LastRide.liveLast(live, setOf("10"), emptySet(), lastAt, 30 * 60) == null)
    check("other lines ignored", LastRide.liveLast(live, setOf("99"), emptySet(), lastAt, 30 * 60) == null)
    check("trains match their end", LastRide.liveLast(live, emptySet(), setOf("דרום"), lastAt, 30 * 60) == lastAt + 5 * 60)
    check("trains ignore other ends", LastRide.liveLast(live, emptySet(), setOf("נהריה"), lastAt, 30 * 60) == null)
    val two = listOf(Live("20", "דרום", lastAt + 25 * 60), Live("20", "דרום", lastAt + 2 * 60))
    check("closest live time wins", LastRide.liveLast(two, setOf("20"), emptySet(), lastAt, 30 * 60) == lastAt + 2 * 60)

    // approach: a wake far off is aimed at in steps (4/7 of the way), a near one exactly.
    check("near wake is exact", LastRide.approach(base + 100, base) == base + 100)
    check("far wake is a step", LastRide.approach(base + 7000, base) == base + 4000)

    // pick: yesterday's last bus counts after midnight while its grace runs, then today's.
    val yest = base - 3600L // 1h ago (a 00:xx departure seen at 01:xx)
    val tod = base + 23 * 3600L
    check("yesterday's still ahead is picked", LastRide.pick(listOf(yest + 7200, tod), 20, 0, base, grace) == yest + 7200)
    check("yesterday's past grace gives way to today's", LastRide.pick(listOf(yest, tod), 20, 0, base, grace) == tod)
    check("yesterday's quieted gives way to today's", LastRide.pick(listOf(yest + 600, tod), 20, yest + 600, base, grace) == tod)
    check("nothing left", LastRide.pick(listOf(yest), 20, 0, base, grace) == null)

    check("no position: 10 minutes", LastRide.leaveMinutes(null) == 10)
    check("at the stop: the minute to get going", LastRide.leaveMinutes(0.0) == 2)
    check("500 m: walk plus a minute", LastRide.leaveMinutes(500.0) == 10)
    check("a long way is capped", LastRide.leaveMinutes(50000.0) == 90)

    check("routed 8 min walk: plus a minute", LastRide.routedMinutes(8 * 60L) == 9)
    check("routed partial minute rounds up", LastRide.routedMinutes(8 * 60L + 1) == 10)
    check("routed is capped", LastRide.routedMinutes(10 * 3600L) == 90)
    check("snapshot holds when nothing says it moved", LastRide.snapshotHolds(null))
    check("snapshot holds within 150 m", LastRide.snapshotHolds(150.0))
    check("snapshot gives way beyond 150 m", !LastRide.snapshotHolds(150.1))


    // Leave-now for every departure inside an alert's hours.
    val zone = java.time.ZoneId.of("Asia/Jerusalem")
    val mon8 = java.time.LocalDate.of(2026, 12, 7).atTime(8, 0).atZone(zone).toEpochSecond() // a Monday
    val monDays = mask(mon)
    check("inside the hours", LastRide.inWindow(mon8, monDays, 7 * 60, 9 * 60, zone))
    check("hours end is exclusive", !LastRide.inWindow(mon8, monDays, 7 * 60, 8 * 60, zone))
    check("hours start is inclusive", LastRide.inWindow(mon8, monDays, 8 * 60, 9 * 60, zone))
    check("not on an unchosen day", !LastRide.inWindow(mon8, mask(tue), 7 * 60, 9 * 60, zone))
    check("past midnight belongs to the starting day", LastRide.inWindow(mon8 + 17 * 3600, monDays, 22 * 60, 2 * 60, zone))
    check("past midnight not on the next chosen day alone", !LastRide.inWindow(mon8 + 17 * 3600, mask(tue), 22 * 60, 2 * 60, zone))
    check("same start and end lasts the whole day", LastRide.inWindow(mon8, monDays, 5 * 60, 5 * 60, zone))
    val dep = listOf(Row("10", "צפון", mask(mon), 8 * 3600L), Row("10", "צפון", mask(mon), 9 * 3600L), Row("20", "דרום", mask(mon), 8 * 3600L + 600), Row("10", "צפון", mask(tue), 10 * 3600L))
    check("departures of the chosen line that day, in order", LastRide.departures(dep, setOf("10"), emptySet(), mon, base) == listOf(base + 8 * 3600L, base + 9 * 3600L))
    check("departures of an unchosen day", LastRide.departures(dep, setOf("99"), emptySet(), mon, base).isEmpty())

    // Live delay moves its own departure; other lines' live times never hide a chosen line's timetable.
    val tt = listOf(base + 8 * 3600L, base + 8 * 3600L + 1800)
    val delayed = listOf(Live("10", "צפון", base + 8 * 3600L + 300))
    check("a delayed bus moves its departure", LastRide.effective(tt, delayed, setOf("10"), emptySet(), 600) == listOf(base + 8 * 3600L + 300, tt[1]))
    check("another line's live time leaves the timetable", LastRide.effective(tt, listOf(Live("77", "x", base + 8 * 3600L + 60)), setOf("10"), emptySet(), 600) == tt)
    check("a live time too far off is not taken", LastRide.effective(tt, listOf(Live("10", "צפון", base + 8 * 3600L + 900)), setOf("10"), emptySet(), 600) == tt)
    check("one live arrival moves one departure", LastRide.effective(tt, listOf(Live("10", "צפון", base + 8 * 3600L + 900 + 700)), setOf("10"), emptySet(), 1000) == listOf(tt[0], base + 8 * 3600L + 1600))
    check("trains match by end", LastRide.effective(tt, listOf(Live("", "נהריה", base + 8 * 3600L + 120)), emptySet(), setOf("נהריה"), 600)[0] == base + 8 * 3600L + 120)

    // The leave moment: the walk plus a minute, chosen walks included; the wake follows a delay close in.
    check("chosen walk plus a minute", LastRide.chosenMinutes(10) == 11)
    check("walk choices", LastRide.WALK_CHOICES == listOf(3, 5, 10, 15, 20, 30, 45))
    check("a leave moment follows a live delay", LastRide.plan(listOf(State(1, tt[0] + 300, LastRide.chosenMinutes(10), 0)), tt[0] - 10 * 60 - 60, grace).wakeAt == tt[0] + 300 - 11 * 60)
    check("near wake is a minute step", LastRide.nextWake(base + 1000, base) == base + 60)
    check("the last minute is exact", LastRide.nextWake(base + 30, base) == base + 30)
    check("far wake is a step", LastRide.nextWake(base + 7000, base) == base + 4000)

    println("PASS: $checks checks")
}

fun mask(vararg days: Int): Int = days.fold(0) { m, d -> m or (1 shl d) }
