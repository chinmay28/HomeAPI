package io.github.chinmay28.homeapi.core

/** What a switch between the two modes does. */
sealed interface ModeChange {
    /** Save [config] and open its mode; nothing else changes. */
    data class Apply(val config: AppConfig) : ModeChange

    /**
     * A server was asked for and none is known yet. Nothing is saved: the
     * address screen comes up, and only an address it accepts switches the
     * app ([ModeSwitch.withAddress]). Backing out leaves the phone mode as it was.
     */
    data object NeedsAddress : ModeChange
}

/**
 * Switching between "Connect to a server" and "Run on this phone", wherever
 * it is offered: the main screens' menus, the launcher shortcut, Settings.
 *
 * A switch never touches data. The phone's entries stay in its database and
 * the server's address stays in the settings; each mode comes back exactly as
 * it was left.
 */
object ModeSwitch {
    /** The mode a one-tap switch goes to: the other one. */
    fun other(mode: AppMode?): AppMode = if (mode == AppMode.REMOTE) AppMode.ON_PHONE else AppMode.REMOTE

    fun to(target: AppMode, config: AppConfig): ModeChange = when (target) {
        AppMode.ON_PHONE -> ModeChange.Apply(config.copy(mode = AppMode.ON_PHONE))
        AppMode.REMOTE -> if (config.server().isSuccess) {
            ModeChange.Apply(config.copy(mode = AppMode.REMOTE))
        } else {
            ModeChange.NeedsAddress
        }
    }

    /** The one-tap switch: to the other mode. */
    fun toggle(config: AppConfig): ModeChange = to(other(config.mode), config)

    /** The address screen's answer: a server it accepts switches the app to it. */
    fun withAddress(config: AppConfig, typed: String): Result<AppConfig> =
        Origin.parse(typed).map { config.copy(mode = AppMode.REMOTE, serverAddress = it.toString()) }

    /** What the app bar says the app is showing: "On this phone", or the server. */
    fun label(config: AppConfig): String = when (config.mode) {
        AppMode.ON_PHONE -> ON_PHONE_LABEL
        AppMode.REMOTE -> config.server().map { describe(it) }.getOrDefault("No server set")
        null -> ""
    }

    /** The menu item and launcher shortcut that switch from [config]'s mode. */
    fun action(config: AppConfig): String = when (other(config.mode)) {
        AppMode.ON_PHONE -> "Use this phone"
        AppMode.REMOTE -> config.server().map { "Use server ${describe(it)}" }.getOrDefault("Use a server")
    }

    /** "Switch to server" / "Switch to phone": the launcher shortcut's short label. */
    fun shortcutLabel(config: AppConfig): String =
        if (other(config.mode) == AppMode.ON_PHONE) "Switch to phone" else "Switch to server"

    /** "pi.local:9999", "home.example.com": an origin as people say it. */
    fun describe(o: Origin): String = o.toString().substringAfter("://")

    const val ON_PHONE_LABEL = "On this phone"
}
