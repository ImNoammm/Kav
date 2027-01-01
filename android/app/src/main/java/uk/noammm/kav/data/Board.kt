package uk.noammm.kav.data

// Trips past midnight are written as 24:00 and later, so last night's run of one can still be to come.
// Tomorrow's trips follow today's, so a board opened late at night isn't empty. Each is its stop time (an index into
// stStop and stDep) and when it leaves, in seconds from today's midnight.
fun Net.departuresAt(stop: Int, now: Int, today: Int, limit: Int = 60): List<Pair<Int, Int>> {
    // Providers name the whole station by its code. Its unnumbered stop may have no trips: those leave from the
    // platforms sharing that code. A specific platform still gets only its own departures.
    if (code[stop] > 0 && platform[stop].isEmpty() && dStart[stop] == dStart[stop + 1]) {
        return stopsWith(code[stop]).filter { dStart[it] < dStart[it + 1] }
            .flatMap { departuresAt(it, now, today, limit) }.sortedBy { it.second }.take(limit)
    }
    val yesterday = (today + 6) % 7
    val tomorrow = (today + 1) % 7
    val first = dStart[stop]
    val end = dStart[stop + 1]
    // The first of the stop's departures at that second of the timetable's day or later: they're in order.
    fun from(second: Int): Int {
        var lo = first; var hi = end
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (stDep[dConn[mid]] < second) lo = mid + 1 else hi = mid }
        return lo
    }
    // Up to limit departures of each of the three days, each in order, then the first of them all. At the same second the
    // one earlier in the stop's list comes first.
    val days = intArrayOf(today, yesterday, tomorrow)
    val shift = intArrayOf(0, -86_400, 86_400)
    val at = intArrayOf(from(now), from(now + 86_400), first)
    val until = intArrayOf(end, end, from(86_400))
    fun next(d: Int) { while (at[d] < until[d] && !runsOn(tripOf(dConn[at[d]]), days[d])) at[d]++ }
    for (d in days.indices) next(d)
    val out = ArrayList<Pair<Int, Int>>(minOf(limit, end - first))
    while (out.size < limit) {
        var best = -1; var soonest = 0
        for (d in days.indices) {
            if (at[d] >= until[d]) continue
            val dep = stDep[dConn[at[d]]] + shift[d]
            if (best < 0 || dep < soonest || dep == soonest && at[d] < at[best]) { best = d; soonest = dep }
        }
        if (best < 0) break
        out.add(dConn[at[best]] to soonest)
        at[best]++
        next(best)
    }
    return out
}

// A train on a station's board as a live source names it: the timetable trip that is its row, and where it really
// ends when that's a station before the timetable's last, as when works end a night's trains early.
class TrainRow(val trip: Int, val to: String?)

// Today's train leaving the stop at about second (from the board's midnight, as its rows count) that a live source
// names by where it comes from and goes, starts(name) and ends(name) saying whether a station's name is that place.
// Of the trains leaving within a minute: the one from and to there, else the one ending there, else one calling there
// later on, else the only one. Works can move a night's train by a few minutes, so failing those, the nearest within
// five that ends or calls there. Null when none fits or it can't tell which.
fun Net.trainLeaving(stop: Int, second: Int, today: Int, starts: (String) -> Boolean, ends: (String) -> Boolean): TrainRow? {
    val near = departuresAt(stop, second - MOVED_S, today)
        .filter { (st, dep) -> dep <= second + MOVED_S && rType[tripRoute[tripOf(st)]] == 2 }
        .sortedBy { (_, dep) -> kotlin.math.abs(dep - second) }
    val close = near.filter { (_, dep) -> kotlin.math.abs(dep - second) <= 60 }
    fun first(st: Int) = name[stStop[tripStart[tripOf(st)]]]
    fun last(st: Int) = name[tripLast(tripOf(st))]
    (close.firstOrNull { (st, _) -> starts(first(st)) && ends(last(st)) } ?: close.firstOrNull { (st, _) -> ends(last(st)) })
        ?.let { (st, _) -> return TrainRow(tripOf(st), null) }
    for ((st, _) in close) cutShort(st, ends)?.let { return TrainRow(tripOf(st), it) }
    close.singleOrNull()?.let { (st, _) -> return TrainRow(tripOf(st), null) }
    for ((st, _) in near) {
        if (ends(last(st))) return TrainRow(tripOf(st), null)
        cutShort(st, ends)?.let { return TrainRow(tripOf(st), it) }
    }
    return null
}

// How far works can move a train from its timetabled time and it still be told for the same one.
const val MOVED_S = 5 * 60

// Where a train calling at stop time st really ends when a live source says it goes somewhere other than the
// timetable trip's end: the first station after st that ends(name) says is it. Null when the trip ends there anyway or
// calls nowhere that fits.
fun Net.cutShort(st: Int, ends: (String) -> Boolean): String? {
    val t = tripOf(st)
    if (ends(name[tripLast(t)])) return null
    return (st + 1 until tripStart[t + 1]).firstOrNull { ends(name[stStop[it]]) }?.let { name[stStop[it]] }
}

// What the live times say of a station's trains today: where those of the timetable's that end early end, and the number
// and platform of each train not yet out (named), which the timetable keeps without either.
class TrainsToday(val ends: Map<Int, String> = emptyMap(), val named: Map<Int, TrainName> = emptyMap())

// A train's number and the platform it leaves a station from. Blank where the live
// source hasn't given one.
class TrainName(val number: String, val platform: String) {
    companion object {
        // A live row's, when it names the train by its number, as Kav's server does.
        fun of(number: String, platform: String) = TrainName(number, platform).takeIf { number.isNotEmpty() && number.all(Char::isDigit) }
    }
}

// Every trip of a train.
fun Net.trainTrips(): IntArray = tripsOf(rType.indices.filter { rType[it] == 2 })

// A train's line as people mean it: every train the timetable runs between the same two stations the same way, each
// of which it keeps as a route of its own.
fun Net.trainLine(route: Int): Set<Int> =
    (0 until nRoutes).filterTo(HashSet()) {
        rType[it] == 2 && rShort[it] == rShort[route] && rLong[it] == rLong[route] && rAgency[it] == rAgency[route]
    }

// A line's schedule counts a day from 01:00 to 01:00: a bus just after midnight is the night before's.
const val DAY_STARTS = 3_600

// When one line leaves a stop on a day (DAY_STARTS on), in order, in seconds from that day's midnight: the night's after
// midnight last, past 86,400, whichever day the timetable runs them on.
fun Net.lineTimesAt(stop: Int, route: Int, day: Int): List<Int> {
    val before = (day + 6) % 7
    val after = (day + 1) % 7
    val out = ArrayList<Int>()
    for (i in dStart[stop] until dStart[stop + 1]) {
        val st = dConn[i]
        val t = tripOf(st)
        if (tripRoute[t] != route) continue
        val dep = stDep[st]
        if (dep >= DAY_STARTS && dep < DAY_STARTS + 86_400 && runsOn(t, day)) out.add(dep)
        if (dep < DAY_STARTS && runsOn(t, after)) out.add(dep + 86_400)
        if (dep - 86_400 >= DAY_STARTS && runsOn(t, before)) out.add(dep - 86_400)
    }
    return out.distinct().sorted()
}
