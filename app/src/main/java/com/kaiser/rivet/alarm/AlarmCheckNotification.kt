package com.kaiser.rivet.alarm

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.kaiser.rivet.MainActivity
import com.kaiser.rivet.R

// Only the offline diagnostic posts a receipt. The model never waits for a tap.
internal object AlarmCheckNotification {
    private const val CHANNEL = "ai-alarms"
    private const val RECEIPT = 0x414943

    fun blocked(context: Context): String? = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java)
        when {
            Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED -> "notification permission off"
            !manager.areNotificationsEnabled() -> "notifications off"
            manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE ->
                "local check notifications off"
            else -> null
        }
    }.getOrElse { "notification settings unavailable" }

    fun status(context: Context): String {
        val restricted = Build.VERSION.SDK_INT >= 28 &&
            context.getSystemService(ActivityManager::class.java).isBackgroundRestricted
        val notice = blocked(context)?.let { "No alert: $it. See Android app settings." }
            ?: "Wait for the local check notification before reopening."
        return if (restricted) "Android restricts background work. $notice" else notice
    }

    fun post(context: Context) {
        if (blocked(context) != null) return
        // Delivery is up to Android. A failed notification must never retry the wake.
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, "Local alarm check", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, RECEIPT, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val receipt = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_ai_alarm)
                .setContentTitle("Local alarm check finished")
                .setContentText("Open AI alarm in Rivet for the result.")
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            manager.notify(RECEIPT, receipt)
        }
    }
}
