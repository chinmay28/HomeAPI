package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeSwitchTest {
    private val phoneWithServer = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "http://pi.local:9999")
    private val phoneOnly = AppConfig(mode = AppMode.ON_PHONE)

    @Test
    fun goingToThePhoneAlwaysApplies() {
        val remote = AppConfig(mode = AppMode.REMOTE, serverAddress = "http://pi.local:9999")
        assertEquals(ModeChange.Apply(remote.copy(mode = AppMode.ON_PHONE)), ModeSwitch.toggle(remote))
        assertEquals(ModeChange.Apply(phoneOnly), ModeSwitch.to(AppMode.ON_PHONE, AppConfig()))
    }

    @Test
    fun goingToAKnownServerKeepsItsAddress() {
        val change = ModeSwitch.toggle(phoneWithServer)
        assertEquals(ModeChange.Apply(phoneWithServer.copy(mode = AppMode.REMOTE)), change)
        // And back: nothing was lost on the way.
        val back = ModeSwitch.toggle((change as ModeChange.Apply).config)
        assertEquals(ModeChange.Apply(phoneWithServer), back)
    }

    @Test
    fun goingToAServerWithoutAnAddressAsksAndSavesNothing() {
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.toggle(phoneOnly))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.toggle(phoneOnly.copy(serverAddress = "   ")))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.to(AppMode.REMOTE, phoneOnly.copy(serverAddress = "ftp://x")))
    }

    @Test
    fun anAcceptedAddressSwitches() {
        assertEquals(AppConfig(AppMode.REMOTE, "http://pi.local:9999"), ModeSwitch.withAddress(phoneOnly, "pi.local").getOrThrow())
        assertTrue(ModeSwitch.withAddress(phoneOnly, "").isFailure)
    }

    @Test
    fun theCurrentModeIsAlwaysNamed() {
        assertEquals("On this phone", ModeSwitch.label(phoneWithServer))
        assertEquals("pi.local:9999", ModeSwitch.label(phoneWithServer.copy(mode = AppMode.REMOTE)))
        assertEquals("home.example.com", ModeSwitch.label(AppConfig(AppMode.REMOTE, "https://home.example.com")))
    }

    @Test
    fun theSwitchSaysWhereItGoes() {
        assertEquals("Use server pi.local:9999", ModeSwitch.action(phoneWithServer))
        assertEquals("Use a server", ModeSwitch.action(phoneOnly))
        assertEquals("Use this phone", ModeSwitch.action(phoneWithServer.copy(mode = AppMode.REMOTE)))
        assertEquals("Switch to server", ModeSwitch.shortcutLabel(phoneOnly))
        assertEquals("Switch to phone", ModeSwitch.shortcutLabel(phoneWithServer.copy(mode = AppMode.REMOTE)))
    }
}
