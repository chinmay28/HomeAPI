package io.github.chinmay28.homeapi.core

/** What happens when the person flips the app between its two modes. */
sealed interface ModeChange {
    /** Nothing stands in the way: save the new mode. */
    data object Apply : ModeChange

    /** HomeAPI cannot run here: this build or this processor has no server. */
    data object Unavailable : ModeChange

    /**
     * Thin client with no usable server address yet. In Settings the mode is
     * still saved — the other mode's settings are kept either way — and the
     * address asked for there; the one-tap switch instead opens the address
     * screen and changes nothing until an address is given.
     */
    data object NeedsAddress : ModeChange
}

/** Where the one-tap switch (the strip above the page, the launcher shortcut) leads. */
sealed interface SwitchTarget {
    /** HomeAPI on this phone. */
    data object Phone : SwitchTarget

    /** The server the app last connected to, remembered in the settings. */
    data class Server(val origin: Origin) : SwitchTarget

    /** No server remembered yet: the address screen, then that server. */
    data object NewServer : SwitchTarget
}

/**
 * Every decision behind switching modes, kept here so it is the same wherever
 * the switch is offered — Settings, the strip above the page, the launcher
 * shortcut — and can be tested without Android.
 */
object ModeSwitch {
    fun check(target: AppMode, config: AppConfig, canRunHere: Boolean): ModeChange = when (target) {
        AppMode.ON_PHONE -> if (canRunHere) ModeChange.Apply else ModeChange.Unavailable
        AppMode.REMOTE -> if (Origin.parse(config.serverAddress).isSuccess) ModeChange.Apply else ModeChange.NeedsAddress
    }

    fun other(mode: AppMode): AppMode = if (mode == AppMode.REMOTE) AppMode.ON_PHONE else AppMode.REMOTE

    /**
     * What one tap does from [config], or null when there is nowhere to go:
     * before the first screen is answered, or in a thin client on a phone
     * that cannot run HomeAPI.
     */
    fun target(config: AppConfig, canRunHere: Boolean): SwitchTarget? = when (config.mode) {
        null -> null
        AppMode.REMOTE -> if (canRunHere) SwitchTarget.Phone else null
        AppMode.ON_PHONE -> Origin.parse(config.serverAddress).fold(
            onSuccess = { SwitchTarget.Server(it) },
            onFailure = { SwitchTarget.NewServer },
        )
    }

    /**
     * A request to be in [target] (a launcher shortcut names the mode it was
     * made for, so a stale one never flips the app back): null when the app
     * is already there, otherwise what switching takes.
     */
    fun request(target: AppMode, config: AppConfig, canRunHere: Boolean): ModeChange? =
        if (config.mode == target) null else check(target, config, canRunHere)

    /**
     * How a server is named on the strip and the shortcut: its host, with
     * the port only when it is not one the address would be typed without.
     */
    fun serverName(o: Origin): String {
        val usual = o.port == Origin.DEFAULT_PORT || o.port == (if (o.secure) 443 else 80)
        return if (usual) o.host else "${o.host}:${o.port}"
    }
}
