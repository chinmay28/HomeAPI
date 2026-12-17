package io.github.chinmay28.homeapi.core

/**
 * Whether the app draws its own small settings button over the page.
 *
 * The way into the app's settings from the page is the web GUI's own
 * *App settings* button, and a page that carries it says so through the
 * bridge (`settingsShown()`, [BridgeRequest.SettingsShown]). A page that has
 * finished loading without saying so — an older server, from before the
 * button, or a web view too old for the bridge — would otherwise leave
 * Settings reachable only from the launcher, so the app shows its own.
 * Nothing is drawn over a page that is still loading (the status panel, with
 * its own Settings button, is in front of it) or over one that has its own.
 */
object SettingsButton {
    /**
     * How long after a page finishes loading the app waits for it to
     * announce its button before drawing the fallback: the page's scripts
     * may still be mounting when the web view reports the load done, and a
     * button that flashes up and away would be worse than none.
     */
    const val GRACE_MS = 1_500L

    fun showFallback(pageLoaded: Boolean, pageAnnounced: Boolean): Boolean = pageLoaded && !pageAnnounced
}
