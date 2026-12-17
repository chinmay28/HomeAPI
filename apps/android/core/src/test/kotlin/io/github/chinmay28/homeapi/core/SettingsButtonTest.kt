package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsButtonTest {
    @Test
    fun aLoadedPageWithoutItsOwnButtonGetsTheApps() {
        // An older server: the page has no App settings button to announce.
        assertTrue(SettingsButton.showFallback(pageLoaded = true, pageAnnounced = false))
    }

    @Test
    fun aPageThatAnnouncedItsButtonGetsNothingOverIt() {
        assertFalse(SettingsButton.showFallback(pageLoaded = true, pageAnnounced = true))
    }

    @Test
    fun nothingIsDrawnBeforeThePageHasLoaded() {
        // Loading, unreachable, failed: the status panel has its own Settings button.
        assertFalse(SettingsButton.showFallback(pageLoaded = false, pageAnnounced = false))
        // An announcement that came first changes nothing until the load finishes.
        assertFalse(SettingsButton.showFallback(pageLoaded = false, pageAnnounced = true))
    }

    @Test
    fun theGraceIsShort() {
        assertTrue(SettingsButton.GRACE_MS in 1..2_000)
    }
}
