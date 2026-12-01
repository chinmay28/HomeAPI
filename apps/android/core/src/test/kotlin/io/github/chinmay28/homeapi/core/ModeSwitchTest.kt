package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModeSwitchTest {
    private val withServer = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "pi.local")
    private val noServer = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "")

    @Test
    fun onPhoneNeedsAServerInTheBuild() {
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.ON_PHONE, noServer, canRunHere = true))
        assertEquals(ModeChange.Unavailable, ModeSwitch.check(AppMode.ON_PHONE, noServer, canRunHere = false))
    }

    @Test
    fun remoteWithAKnownAddressApplies() {
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.REMOTE, withServer.copy(mode = AppMode.ON_PHONE), canRunHere = true))
        // Whether the phone could run a server has no bearing on leaving it.
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.REMOTE, withServer, canRunHere = false))
    }

    @Test
    fun remoteWithoutAnAddressAsksForOne() {
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, noServer, canRunHere = true))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, noServer.copy(serverAddress = "   "), canRunHere = true))
    }

    @Test
    fun otherIsTheOtherMode() {
        assertEquals(AppMode.ON_PHONE, ModeSwitch.other(AppMode.REMOTE))
        assertEquals(AppMode.REMOTE, ModeSwitch.other(AppMode.ON_PHONE))
    }

    @Test
    fun fromThePhoneOneTapGoesToTheRememberedServer() {
        assertEquals(
            SwitchTarget.Server(Origin("http", "pi.local", 9999)),
            ModeSwitch.target(withServer, canRunHere = true),
        )
    }

    @Test
    fun fromThePhoneWithNoServerOneTapAsksForAnAddress() {
        assertEquals(SwitchTarget.NewServer, ModeSwitch.target(noServer, canRunHere = true))
        assertEquals(SwitchTarget.NewServer, ModeSwitch.target(noServer.copy(serverAddress = "ftp://x"), canRunHere = true))
    }

    @Test
    fun fromAServerOneTapGoesToThePhoneWhereItCanRun() {
        val remote = withServer.copy(mode = AppMode.REMOTE)
        assertEquals(SwitchTarget.Phone, ModeSwitch.target(remote, canRunHere = true))
        // No server in this build, or not arm64: nothing to offer.
        assertNull(ModeSwitch.target(remote, canRunHere = false))
    }

    @Test
    fun beforeTheFirstScreenThereIsNoSwitch() {
        assertNull(ModeSwitch.target(AppConfig(), canRunHere = true))
    }

    @Test
    fun aRequestForTheCurrentModeDoesNothing() {
        assertNull(ModeSwitch.request(AppMode.ON_PHONE, withServer, canRunHere = true))
        assertNull(ModeSwitch.request(AppMode.REMOTE, withServer.copy(mode = AppMode.REMOTE), canRunHere = false))
    }

    @Test
    fun aRequestForTheOtherModeIsCheckedLikeSettings() {
        assertEquals(ModeChange.Apply, ModeSwitch.request(AppMode.REMOTE, withServer, canRunHere = true))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.request(AppMode.REMOTE, noServer, canRunHere = true))
        val remote = withServer.copy(mode = AppMode.REMOTE)
        assertEquals(ModeChange.Apply, ModeSwitch.request(AppMode.ON_PHONE, remote, canRunHere = true))
        assertEquals(ModeChange.Unavailable, ModeSwitch.request(AppMode.ON_PHONE, remote, canRunHere = false))
    }

    @Test
    fun aServerIsNamedByItsHostAndAnUnusualPort() {
        assertEquals("pi.local", ModeSwitch.serverName(Origin("http", "pi.local", 9999)))
        assertEquals("pi.local", ModeSwitch.serverName(Origin("http", "pi.local", 80)))
        assertEquals("home.example.com", ModeSwitch.serverName(Origin("https", "home.example.com", 443)))
        assertEquals("192.168.1.20:8080", ModeSwitch.serverName(Origin("http", "192.168.1.20", 8080)))
        assertEquals("home.example.com:80", ModeSwitch.serverName(Origin("https", "home.example.com", 80)))
    }
}
