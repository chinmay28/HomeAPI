package io.github.chinmay28.homeapi

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class HomeApiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        // The old full-stack mode's "server running" channel has no use now.
        nm.deleteNotificationChannel("server")
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOADS, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW),
        )
        ModeShortcuts.update(this)
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
    }
}
