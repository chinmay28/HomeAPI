package io.github.chinmay28.homeapi.core

/** Where the app's HomeAPI is. */
enum class AppMode {
    /** A thin client: HomeAPI runs on another machine, and the app shows its web GUI. */
    REMOTE,

    /**
     * HomeAPI on this phone: the app's own native screens over its own
     * database. No server runs and no web view opens in this mode.
     */
    ON_PHONE,
}

/**
 * Everything the person chose about where HomeAPI is.
 *
 * Each mode keeps its own state side by side — the server's address, and the
 * phone's database (which lives in the app's storage, not here) — so switching
 * back and forth is instant and loses nothing.
 */
data class AppConfig(
    /** Null until the first-run screen has been answered. */
    val mode: AppMode? = null,

    /** REMOTE: the server, as typed; [Origin.parse] reads it. Kept while on the phone. */
    val serverAddress: String = "",
) {
    val configured: Boolean get() = mode != null

    /** The server's origin, whichever mode is active, or a reason there is none. */
    fun server(): Result<Origin> = Origin.parse(serverAddress)

    /** The origin the web view opens: only a thin client has one. */
    fun origin(): Result<Origin> = when (mode) {
        null -> Result.failure(IllegalStateException("Choose how to reach HomeAPI first."))
        AppMode.REMOTE -> server()
        AppMode.ON_PHONE -> Result.failure(IllegalStateException("HomeAPI runs on this phone; there is no server to open."))
    }
}
