package io.github.chinmay28.homeapi

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Telling the person about an automatic switch outside the app: a
 * notification on the "Server failover" channel. Without the notification
 * permission nothing is posted, and the in-app notice is all there is.
 */
object FailoverNotice {
    private const val ID = 7_001

    fun post(context: Context, text: String) {
        if (!allowed(context)) return
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, HomeApiApp.CHANNEL_FAILOVER)
            .setSmallIcon(R.drawable.ic_stat_homeapi)
            .setContentTitle(context.getString(R.string.failover_notification_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(ID, n)
    }

    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * When a second server makes failover possible: one line on why, then
     * Android's own question. Refusing is fine — the in-app notice remains.
     */
    fun askIfNeeded(activity: Activity, launcher: ActivityResultLauncher<String>) {
        if (Build.VERSION.SDK_INT < 33 || allowed(activity)) return
        AlertDialog.Builder(activity)
            .setMessage(R.string.failover_permission_why)
            .setPositiveButton(R.string.failover_permission_allow) { _, _ -> launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            .setNegativeButton(R.string.failover_permission_not_now, null)
            .show()
    }
}
