package uk.noammm.kav.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ZuzuPayTest {
    @Test fun choosingZuzuDoesNotFallThroughToStandardPayment() {
        val calls = mutableListOf<String>()
        routePayTap(true, zuzu = { calls += "launcher" }, standard = { calls += "standard" })
        assertEquals(listOf("launcher"), calls)
    }

    @Test fun otherProvidersKeepTheStandardPaymentPath() {
        val calls = mutableListOf<String>()
        routePayTap(false, zuzu = { calls += "launcher" }, standard = { calls += "standard" })
        assertEquals(listOf("standard"), calls)
    }
    @Test fun supportedSystemHandlerKeepsTheBrowserFallbackClosed() {
        val calls = mutableListOf<String>()
        assertTrue(openZuzuLink(true, { calls += "handler"; true }, { calls += "web"; true }))
        assertEquals(listOf("handler"), calls)
    }

    @Test fun missingSystemHandlerFallsBackToTheOfficialLink() {
        val calls = mutableListOf<String>()
        assertTrue(openZuzuLink(true, { calls += "handler"; false }, { calls += "web"; true }))
        assertEquals(listOf("handler", "web"), calls)
    }

    @Test fun legacyAndroidUsesOnlyTheNormalWebIntent() {
        val calls = mutableListOf<String>()
        assertTrue(openZuzuLink(false, { calls += "handler"; true }, { calls += "web"; true }))
        assertEquals(listOf("web"), calls)
    }

    @Test fun reportsFailureWhenNothingCanOpenTheLink() {
        assertFalse(openZuzuLink(true, { false }, { false }))
    }
}
