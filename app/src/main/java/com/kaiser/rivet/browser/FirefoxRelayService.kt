package com.kaiser.rivet.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.kaiser.rivet.MainActivity
import com.kaiser.rivet.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

/** Keeps the loopback relay alive while Firefox is the selected browser. */
class FirefoxRelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var relay: FirefoxRelayServer? = null
    private var observe: Job? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRelay()
            stopSelf()
            return START_NOT_STICKY
        }
        if (relay == null) {
            val created = FirefoxRelayServer(FirefoxRelayPreferences(application)) { state ->
                FirefoxRelayManager.published(state)
            }
            try {
                created.start()
                relay = created
                FirefoxRelayManager.attached(application, created)
            } catch (_: Exception) {
                created.close()
                FirefoxRelayManager.published(FirefoxRelayState())
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val current = FirefoxRelayManager.state.value
        if (!startForegroundCompat(notification(current))) {
            stopRelay()
            stopSelf()
            return START_NOT_STICKY
        }
        if (observe == null) observe = scope.launch {
            FirefoxRelayManager.state.collect { state ->
                runCatching { NotificationManagerCompatUpdate(state) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observe?.cancel()
        scope.cancel()
        stopRelay()
        super.onDestroy()
    }

    private fun stopRelay() {
        val current = relay ?: return
        relay = null
        current.close()
        FirefoxRelayManager.detached(application, current)
    }

    private fun NotificationManagerCompatUpdate(state: FirefoxRelayState) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, notification(state))
    }

    private fun startForegroundCompat(notification: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun notification(state: FirefoxRelayState): Notification {
        val open = PendingIntent.getActivity(this, REQUEST_OPEN,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, REQUEST_STOP,
            Intent(this, FirefoxRelayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = when {
            state.connected -> "Connected to Firefox. Agent tabs stay separate from your tabs."
            state.paired -> "Waiting for Firefox. Open Firefox with the Rivet extension."
            else -> "Open Rivet to pair the Firefox extension."
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rivet_notification)
            .setContentTitle("Rivet Firefox relay")
            .setContentText(text)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Firefox relay",
                NotificationManager.IMPORTANCE_LOW).apply {
                description = "Local relay for the Rivet Firefox extension while Firefox is selected."
                setShowBadge(false)
            })
        }
    }

    companion object {
        const val ACTION_START = "com.kaiser.rivet.action.START_FIREFOX_RELAY"
        const val ACTION_STOP = "com.kaiser.rivet.action.STOP_FIREFOX_RELAY"
        private const val CHANNEL_ID = "rivet-firefox-relay"
        private const val NOTIFICATION_ID = 4321
        private const val REQUEST_OPEN = 4322
        private const val REQUEST_STOP = 4323
    }
}
