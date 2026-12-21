package com.kaiser.rivet.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.kaiser.rivet.R
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.runtime.ManagedProcesses
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AlarmWakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = mutableMapOf<String, Job>()
    private var latestStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        val token = intent?.getStringExtra(AndroidAlarmScheduler.ID)
        if (token == null || token in running) {
            if (running.isEmpty()) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            val notice = notification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else startForeground(NOTICE, notice)
        } catch (_: RuntimeException) {
            // The persisted job remains available when Android refuses foreground execution.
            if (running.isEmpty()) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val arrival = AlarmArrival(
            wall = intent.getLongExtra(WALL, System.currentTimeMillis()),
            elapsed = intent.getLongExtra(ELAPSED, android.os.SystemClock.elapsedRealtime()),
        )
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val registry = SessionRunRegistry.forApplication(application)
                if (runAlarm(application, token, alarmJobId(token), registry, arrival = arrival, foregroundWake = true)) {
                    AlarmStore(application, registry.sessions).reconcile(replaceJobs = false, restoreDueSignal = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Leave an unclaimed ticket to its backup job.
            } finally {
                running.remove(token)
                if (running.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(latestStart)
                }
            }
        }
        running[token] = task
        task.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel(AlarmJobStop("service-destroyed"))
        ManagedProcesses.forApplication(application).releaseTurnWakeLock()
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Alarm progress", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_alarm)
            .setContentTitle("Rivet is running an alarm")
            .setContentIntent(AndroidAlarmScheduler(this).openRivet())
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "ai-alarm-progress"
        private const val NOTICE = 0x414c524d
        private const val WALL = "wall"
        private const val ELAPSED = "elapsed"

        internal fun start(context: Context, token: String, arrival: AlarmArrival): Boolean = try {
            context.startForegroundService(Intent(context, AlarmWakeService::class.java)
                .putExtra(AndroidAlarmScheduler.ID, token)
                .putExtra(WALL, arrival.wall)
                .putExtra(ELAPSED, arrival.elapsed)) != null
        } catch (_: RuntimeException) {
            false
        }
    }
}
