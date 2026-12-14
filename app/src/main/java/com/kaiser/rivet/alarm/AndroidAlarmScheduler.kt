package com.kaiser.rivet.alarm

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.PersistableBundle
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.SessionRunRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class AndroidAlarmScheduler(private val context: Context) : AlarmScheduler {
    private val jobs get() = context.getSystemService(JobScheduler::class.java)
    private val alarms get() = context.getSystemService(AlarmManager::class.java)

    private fun signal(ticket: AlarmTicket, flag: Int): PendingIntent? =
        PendingIntent.getBroadcast(context, ticket.jobId, Intent(context, ModelAlarmReceiver::class.java)
            .setAction(WAKE).setData(Uri.parse("rivet-alarm:${ticket.id}")), flag or PendingIntent.FLAG_IMMUTABLE)

    override fun schedule(ticket: AlarmTicket, replace: Boolean): Boolean {
        val delay = (ticket.due - System.currentTimeMillis()).coerceAtLeast(0)
        val accepted = runCatching {
            val current = jobs.getPendingJob(ticket.jobId)
            if (current != null && current.extras.getString(ID) != ticket.id) return false
            if (current == null || replace) {
                val job = JobInfo.Builder(ticket.jobId, ComponentName(context, ModelAlarmJob::class.java))
                    .setPersisted(true)
                    .setMinimumLatency(delay)
                    .setExtras(PersistableBundle().apply { putString(ID, ticket.id) })
                // A deadline may relax constraints. Only the offline check can use one.
                if (ticket.probe) job.setOverrideDeadline(delay + 15_000L)
                else job.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                if (jobs.schedule(job.build()) != JobScheduler.RESULT_SUCCESS) return false
            }
            true
        }.getOrDefault(false)
        // The job survives reboot and waits for network. The RTC signal covers clock changes,
        // lost jobs and idle delivery without doing provider work in a receiver.
        if (accepted && delay > 0) runCatching {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ticket.due,
                checkNotNull(signal(ticket, PendingIntent.FLAG_UPDATE_CURRENT)))
        }
        return accepted
    }

    override fun cancel(ticket: AlarmTicket, includeJob: Boolean) {
        runCatching {
            signal(ticket, PendingIntent.FLAG_NO_CREATE)?.let { alarms.cancel(it); it.cancel() }
        }
        if (includeJob) runCatching {
            if (jobs.getPendingJob(ticket.jobId)?.extras?.getString(ID) == ticket.id) jobs.cancel(ticket.jobId)
        }
    }

    companion object {
        const val WAKE = "com.kaiser.rivet.MODEL_ALARM"
        const val ID = "alarm"
    }
}

class ModelAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val arrival = AlarmArrival()
        when (intent.action) {
            AndroidAlarmScheduler.WAKE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> Unit
            else -> return
        }
        val app = context.applicationContext as Application
        if (!app.getDatabasePath("coding-sessions.db").exists()) return
        val result = goAsync()
        val registry = SessionRunRegistry.forApplication(app)
        registry.scope.launch {
            try {
                withTimeoutOrNull(8_000) {
                    val store = AlarmStore(app, registry.sessions)
                    // A due job may still be batched. Only the offline check fits a receiver's budget.
                    if (intent.action == AndroidAlarmScheduler.WAKE) {
                        val token = intent.dataString?.takeIf { it.startsWith("rivet-alarm:") }?.substringAfter(':')
                        if (!token.isNullOrEmpty()) {
                            runAlarm(app, token, alarmJobId(token), registry, fromTimer = true, arrival = arrival)
                        }
                    }
                    store.reconcile(intent.action == Intent.ACTION_TIME_CHANGED)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The durable job and the next app open are independent recovery paths.
            } finally {
                result?.finish()
            }
        }
    }
}

internal fun Context.networkReady(): Boolean = runCatching {
    val manager = getSystemService(ConnectivityManager::class.java)
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
    capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}.getOrDefault(false)

class ModelAlarmJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val arrival = AlarmArrival()
        val token = params.extras.getString(AndroidAlarmScheduler.ID) ?: return false
        if (running.containsKey(params.jobId)) return false
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val retry = try {
                runAlarm(application, token, params.jobId, arrival = arrival)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A restarted job can take only a still-pending ticket, never a claimed one.
                true
            }
            if (isActive && running.remove(params.jobId) != null) jobFinished(params, retry)
        }
        running[params.jobId] = work
        work.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

internal suspend fun runAlarm(
    app: Application, token: String, jobId: Int,
    registry: SessionRunRegistry = SessionRunRegistry.forApplication(app),
    network: () -> Boolean = { app.networkReady() },
    fromTimer: Boolean = false,
    arrival: AlarmArrival = AlarmArrival(),
    runner: (AlarmTicket) -> ChatViewModel = { ChatViewModel.forAlarm(app, registry, it) },
): Boolean {
    val alarms = AlarmStore(app, registry.sessions)
    val ticket = alarms.pendingWake(token, jobId, fromTimer) ?: return false
    if (ticket.probe && !AlarmTrial.available(app)) {
        alarms.finish(ticket, AlarmPhase.Blocked, "Private local check unavailable.", pendingOnly = true)
        return false
    }
    if (System.currentTimeMillis() < ticket.due || !ticket.probe && !network()) return true
    suspend fun deliver(): Boolean {
        val vm = runner(ticket)
        try {
            val retry = withTimeoutOrNull(8 * 60_000L) { vm.resumeAlarm(ticket, network) }
                ?: (alarms.read(ticket.session)?.pending == ticket)
            if (!retry) withContext(Dispatchers.IO) {
                AndroidAlarmScheduler(app).cancel(ticket, includeJob = fromTimer)
            }
            return retry
        } finally {
            vm.closeAlarmRunner()
        }
    }
    return if (ticket.probe) AlarmTrial.deliver(app, alarms, ticket, fromTimer, arrival) { deliver() } else deliver()
}
