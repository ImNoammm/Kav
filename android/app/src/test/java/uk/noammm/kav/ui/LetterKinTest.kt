package uk.noammm.kav.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
