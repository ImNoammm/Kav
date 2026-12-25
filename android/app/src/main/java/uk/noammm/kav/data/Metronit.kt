package uk.noammm.kav.data

import java.util.Collections
import java.util.WeakHashMap

// Haifa's Metronit, which the timetable has as a bus like any other: Superbus's lines 1 to 5 that call in Haifa (its
// lines of those numbers elsewhere are other towns' own).
internal const val SUPERBUS = 16
private val NUMBERS = Regex("[1-5]א?")

private val stops = Collections.synchronizedMap(WeakHashMap<Net, Set<Int>>())

// The stops it calls at. The first time for a timetable goes through its trips; quick after that.
internal fun Net.metronitStops(): Set<Int> = stops.getOrPut(this) {
    val called = HashMap<Int, HashSet<Int>>()
    for (r in 0 until nRoutes) if (rType[r] == 3 && NUMBERS.matches(rShort[r]) && uk.noammm.kav.ui.Operators.gtfsOf(agencyOf(r)) == SUPERBUS) called[r] = HashSet()
    if (called.isNotEmpty()) for (t in tripRoute.indices) {
        val at = called[tripRoute[t]] ?: continue
        for (k in tripStart[t] until tripStart[t + 1]) at += stStop[k]
    }
    called.values.filter { at -> at.any { cityOf(it) == "חיפה" } }.flatMapTo(HashSet()) { it }
}
