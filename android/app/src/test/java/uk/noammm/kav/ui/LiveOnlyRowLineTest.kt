package uk.noammm.kav.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.noammm.kav.data.Bundle

// A live bus on a stop's board that the timetable has no trip for opens its line: the line of that number that calls
// at this stop, not the first of that number anywhere in the country; none there, and the row doesn't open.
class LiveOnlyRowLineTest {
    @Test fun theLineOfThatNumberAtThisStop() {
        val b = Bundle()
        val a1 = b.stop("מרכז", town = "דימונה"); val a2 = b.stop("חניון", town = "דימונה")
        val b1 = b.stop("מרכז", town = "כרמיאל"); val b2 = b.stop("חניון", town = "כרמיאל"); val b3 = b.stop("שוק", town = "כרמיאל")
        val t = listOf(Bundle.hm(8, 0), Bundle.hm(8, 10))
        val net = b
            .trip(listOf(a1, a2), t, line = "1", long = "מרכז-דימונה<->חניון-דימונה")
            .trip(listOf(b1, b2), t, line = "1", long = "מרכז-כרמיאל<->חניון-כרמיאל")
            .trip(listOf(b1, b3), t, line = "2", long = "מרכז-כרמיאל<->שוק-כרמיאל")
            .net()
        val karmiel1 = lineEndpoints(net).keys.first { net.rShort[it] == "1" && net.cityOf(net.stStop[net.tripStart[net.tripRoute.indexOf(it)]]) == "כרמיאל" }
        assertEquals(karmiel1, ownRoute(net, "1", 3, b1))
        assertEquals(-1, ownRoute(net, "5", 3, b1))
        // A train numbered as a bus there is another line.
        assertEquals(-1, ownRoute(net, "1", 2, b1))
    }
}
