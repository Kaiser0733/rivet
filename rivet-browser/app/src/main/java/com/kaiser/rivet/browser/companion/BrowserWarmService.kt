package com.kaiser.rivet.browser.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

internal object BrowserWarm {
    fun start(context: Context) {
        val app = context.applicationContext
        try {
            val intent = Intent(app, BrowserWarmService::class.java)
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
        } catch (_: RuntimeException) {
            // A background start can be refused; the next foreground wake tries again.
        }
    }

    fun stop(context: Context) {
        runCatching { context.applicationContext.stopService(Intent(context.applicationContext, BrowserWarmService::class.java)) }
    }
}

class BrowserWarmService : Service() {
    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val notification = notification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else startForeground(NOTIFICATION_ID, notification)
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    internal fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, BrowserActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.browser_notification)
            .setContentTitle(getString(R.string.warm_title))
            .setContentText(getString(R.string.warm_text))
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.warm_channel),
                NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.warm_text)
                setShowBadge(false)
            })
        }
    }

    companion object {
        const val NOTIFICATION_ID = 7402
        const val CHANNEL_ID = "rivet-browser-warm"
    }
}
