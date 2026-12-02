package uk.noammm.kav.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Bundle
import uk.noammm.kav.data.Net

// #138: a line the ministry numbers apart by a letter (30 and 30א) pairs as directions only when it has the same two
// ends; two lines of different cities that start at one station (same end name) must not.
class LetterKinTest {
    private val line30 = listOf("תחנה מרכזית באר שבע" to "דימונה")

    @Test fun reverseWayOfSameEndsPairs() {
        assertTrue(sameEnds(line30, "דימונה" to "תחנה מרכזית באר שבע"))
    }

    @Test fun sameWayPairs() {
        assertTrue(sameEnds(line30, "תחנה מרכזית באר שבע" to "דימונה"))
    }

    @Test fun differentCitiesSharingOneEndNameDoNotPair() {
        assertFalse(sameEnds(line30, "תחנה מרכזית באר שבע" to "כרמיאל"))
        assertFalse(sameEnds(line30, "כרמיאל" to "דימונה"))
    }

    // The line page's own pairing, on a timetable with Jerusalem's 30 (to Gilo) and 30א (back to Mount Scopus), and
    // Dimona's 1א and Karmiel's 1, which only share an end's name ("חניון אגד") as the week's timetable has them.
    // The test bundle keeps a line "1" of its own with no trips, so a route is found among those that run.
    private fun routeOf(net: Net, number: String) = lineEndpoints(net).keys.first { net.rShort[it] == number }

    private fun week(): Net {
        val b = Bundle()
        val scopus = b.stop("מסוף הר הצופים/בנימין מזר", town = "ירושלים")
        val scopusBack = b.stop("מסוף הר הצופים/מרטין בובר", town = "ירושלים")
        val center = b.stop("יפו/המלך ג'ורג'", town = "ירושלים")
        val gilo = b.stop("מסוף גילה/המרגלית", town = "ירושלים")
        val moria = b.stop("מנחם בגין/הר המוריה", town = "דימונה")
        val dimonaMid = b.stop("שדרות הנשיא/גולדה מאיר", town = "דימונה")
        val dimonaDepot = b.stop("חניון אגד", town = "דימונה")
        val karmielDepot = b.stop("חניון אגד/הנפח", town = "כרמיאל")
        val karmielMid = b.stop("נשיאי ישראל/החשמל", town = "כרמיאל")
        val nahalDan = b.stop("כיכר נחל דן/נשיאי ישראל", town = "כרמיאל")
        val t = listOf(Bundle.hm(8, 0), Bundle.hm(8, 15), Bundle.hm(8, 40))
        return b
            .trip(listOf(scopus, center, gilo), t, line = "30", long = "הר הצופים-ירושלים<->גילה-ירושלים")
            .trip(listOf(gilo, center, scopusBack), t, line = "30א", long = "גילה-ירושלים<->הר הצופים-ירושלים")
            .trip(listOf(moria, dimonaMid, dimonaDepot), t, line = "1א", long = "הר המוריה-דימונה<->חניון אגד-דימונה")
            .trip(listOf(karmielDepot, karmielMid, nahalDan), t, line = "1", long = "חניון אגד-כרמיאל<->כיכר נחל דן-כרמיאל")
            .net()
    }

    @Test fun thirtyAndThirtyAlephAreOneLinesTwoWays() {
        val net = week()
        val ends = lineEndpoints(net)
        val r30 = routeOf(net, "30"); val r30a = routeOf(net, "30א")
        assertEquals(setOf(r30, r30a), weekWays(net, r30, ends).map { it.first }.toSet())
        assertEquals(setOf(r30, r30a), weekWays(net, r30a, ends).map { it.first }.toSet())
    }

    @Test fun dimonaAndKarmielDoNotPairOverAnEndsName() {
        val net = week()
        val ends = lineEndpoints(net)
        assertTrue(weekWays(net, routeOf(net, "1א"), ends).isEmpty())
        assertTrue(weekWays(net, routeOf(net, "1"), ends).isEmpty())
    }
}
