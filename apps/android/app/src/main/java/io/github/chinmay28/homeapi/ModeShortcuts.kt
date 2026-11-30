package io.github.chinmay28.homeapi

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.chinmay28.homeapi.core.AppConfig
import io.github.chinmay28.homeapi.core.AppMode
import io.github.chinmay28.homeapi.core.ModeChange
import io.github.chinmay28.homeapi.core.ModeSwitch
import io.github.chinmay28.homeapi.phone.NativeActivity

/**
 * Moving between "Connect to a server" and "Run on this phone": the one place
 * a switch is carried out, whether it came from a main screen's menu, the
 * launcher shortcut or Settings. What a switch *does* is [ModeSwitch]; this
 * saves it and opens the mode.
 */
object ModeShortcuts {
    private const val SHORTCUT_ID = "switch_mode"

    /** The launcher's long-press "Switch to server / Switch to phone", relabelled for the mode in use. */
    fun update(context: Context) {
        val c = ConfigStore(context).load()
        if (!c.configured) {
            ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(SHORTCUT_ID))
            return
        }
        val label = ModeSwitch.shortcutLabel(c)
        val shortcut = ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
            .setShortLabel(label)
            .setLongLabel(ModeSwitch.action(c))
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(Intent(SwitchModeActivity.ACTION).setClass(context, SwitchModeActivity::class.java))
            .build()
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, shortcut) }
    }

    /** Switches to the other mode, or asks for a server first when none is known. */
    fun toggle(activity: Activity) = switchTo(activity, ModeSwitch.other(ConfigStore(activity).load().mode))

    fun switchTo(activity: Activity, target: AppMode) {
        val store = ConfigStore(activity)
        when (val change = ModeSwitch.to(target, store.load())) {
            is ModeChange.Apply -> apply(activity, change.config)
            ModeChange.NeedsAddress -> activity.startActivity(SetupActivity.askForServer(activity))
        }
    }

    /** Saves [c] and replaces whatever is on screen with its mode. */
    fun apply(activity: Activity, c: AppConfig) {
        ConfigStore(activity).save(c)
        update(activity)
        EntryWidgetProvider.refreshAll(activity)
        activity.startActivity(open(activity, c))
        activity.finish()
    }

    /** The screen [c]'s mode opens with, as a fresh task. */
    fun open(context: Context, c: AppConfig): Intent {
        val target = when (c.mode) {
            AppMode.ON_PHONE -> NativeActivity::class.java
            AppMode.REMOTE -> MainActivity::class.java
            null -> SetupActivity::class.java
        }
        return Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
