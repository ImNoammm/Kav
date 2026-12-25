package uk.noammm.kav.data

import uk.noammm.kav.ui.T
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

// Stops that share a name, the two sides of a street or the corners of a junction, told apart by where their buses go
// next. Every list of stops takes it from here.

// Each timetable's stops' next ones as they're worked out (nextFrom): a list is made again far more often than its stops
// change.
private val nexts = Collections.synchronizedMap(WeakHashMap<Net, ConcurrentHashMap<Int, Int>>())

// The stop most trips from this one call at next, passing over any of this one's own name (a terminal's other platform);
// -1 with none. A busy stop's departures are gone through once.
internal fun Net.nextFrom(stop: Int): Int = nexts.getOrPut(this) { ConcurrentHashMap() }.getOrPut(stop) {
    val times = HashMap<String, Int>()
    val first = HashMap<String, Int>()
    for (i in dStart[stop] until dStart[stop + 1]) {
        // Never its trip's last stop (dConn), so there is one after it.
        var k = dConn[i] + 1
        if (name[stStop[k]] == name[stop]) {
            val end = tripStart[tripOf(dConn[i]) + 1]
            while (k < end && name[stStop[k]] == name[stop]) k++
            if (k == end) continue
        }
        val to = name[stStop[k]]
        times[to] = (times[to] ?: 0) + 1
        first.putIfAbsent(to, stStop[k])
    }
    // The first of the alphabet between two as common, so it's the same one every time.
    times.entries.minWithOrNull(compareBy({ -it.value }, { it.key }))?.let { first.getValue(it.key) } ?: -1
}

// For a list of stops, which way each goes, for those whose name another in the list has too: its next stop's name, up
// to any "/" where that still says which is which. A stop alone with its name has none, nor do stops of one name that all
// go the same way, as a terminal's platforms do. Off the main thread the first time for a list; quick after that.
fun Net.ways(stops: List<Int>): Map<Int, String> {
    val out = HashMap<Int, String>()
    for (same in stops.filter { it in 0 until nStops }.distinct().groupBy { stopName(it) }.values) {
        if (same.size < 2) continue
        val whole = same.associateWith { s -> nextFrom(s).takeIf { it >= 0 }?.let { stopName(it) } }
        if (whole.values.distinct().size < 2) continue
        val short = whole.mapValues { (_, n) -> n?.substringBefore('/')?.trim() }
        val plain = short.values.distinct().size == whole.values.distinct().size
        for (s in same) {
            val own = stopName(s).substringBefore('/').trim()
            (if (plain && short[s] != own) short[s] else whole[s])?.let { out[s] = it }
        }
    }
    return out
}

// As a list says it, in the line under the stop's name.
fun toward(name: String): String = T("toward ${T.iso(name)}", "לכיוון ${T.iso(name)}")
