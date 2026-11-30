package io.github.chinmay28.homeapi

import android.app.Activity
import android.os.Bundle

/**
 * What the launcher shortcut opens: one switch to the other mode, then gone.
 * Exported only because the launcher starts it; all it can do is move the app
 * between its two modes, which loses nothing either way.
 */
class SwitchModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ConfigStore(this).load().configured) {
            startActivity(ModeShortcuts.open(this, ConfigStore(this).load()))
            finish()
            return
        }
        ModeShortcuts.toggle(this)
        if (!isFinishing) finish()
    }

    companion object {
        const val ACTION = "io.github.chinmay28.homeapi.SWITCH_MODE"
    }
}
