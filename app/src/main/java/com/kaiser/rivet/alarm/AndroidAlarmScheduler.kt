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
import android.os.Build
import android.os.PersistableBundle
import com.kaiser.rivet.MainActivity
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.SessionRunRegistry
import java.util.concurrent.ConcurrentHashMap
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

internal fun Context.exactAlarmAccessAllowed(): Boolean = runCatching {
    Build.VERSION.SDK_INT < 31 || getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
}.getOrDefault(false)

internal class AndroidAlarmScheduler(private val context: Context) : AlarmScheduler {
    private val jobs get() = context.getSystemService(JobScheduler::class.java)
    private val alarms get() = context.getSystemService(AlarmManager::class.java)

    private fun signal(ticket: AlarmTicket, action: String, flag: Int): PendingIntent? =
        PendingIntent.getBroadcast(context, ticket.jobId, Intent(context, ModelAlarmReceiver::class.java)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .setAction(action).setData(Uri.parse("rivet-alarm:${ticket.id}")), flag or PendingIntent.FLAG_IMMUTABLE)

    internal fun openRivet(ticket: AlarmTicket? = null): PendingIntent = PendingIntent.getActivity(
        context, ticket?.jobId ?: 0, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (ticket != null) putExtra(SHOW_ALARM, ticket.id) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun cancelSignal(ticket: AlarmTicket, action: String) {
        runCatching {
            signal(ticket, action, PendingIntent.FLAG_NO_CREATE)?.let {
                alarms.cancel(it)
                it.cancel()
            }
        }
    }

    private fun canScheduleExact() = context.exactAlarmAccessAllowed()

    private fun job(ticket: AlarmTicket) =
        JobInfo.Builder(ticket.jobId, ComponentName(context, ModelAlarmJob::class.java))
            .setPersisted(true)
            .setExtras(PersistableBundle().apply { putString(ID, ticket.id) })

    override fun register(ticket: AlarmTicket) = register(ticket, replace = false)

    override fun schedule(ticket: AlarmTicket, replace: Boolean) = register(ticket, replace) != null

    override fun refreshSignal(ticket: AlarmTicket, replace: Boolean, restoreDueSignal: Boolean) =
        register(ticket, replace, recovering = true, restoreDueSignal = restoreDueSignal)

    private fun register(
        ticket: AlarmTicket, replace: Boolean, recovering: Boolean = false, restoreDueSignal: Boolean = false,
    ): AlarmSignal? {
        val delay = (ticket.due - System.currentTimeMillis()).coerceAtLeast(0)
        val exact = canScheduleExact()
        val accepted = runCatching {
            val current = jobs.getPendingJob(ticket.jobId)
            if (current != null && current.extras.getString(ID) != ticket.id) return null
            if (ModelAlarmJob.started(ticket.jobId)) return@runCatching true
            if (current == null || replace) {
                // Deadlines can relax network constraints. Recheck before dispatch and claim.
                // Give an exact timer time to start its foreground runner before the backup job.
                val jobDelay = if (exact && !ticket.probe && delay > 0L) delay + 15_000L else delay
                val planned = job(ticket).setMinimumLatency(jobDelay)
                    .setOverrideDeadline(delay + if (ticket.probe) 15_000L else 60_000L)
                if (!ticket.probe) planned.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                jobs.schedule(planned.build()) == JobScheduler.RESULT_SUCCESS
            } else true
        }.getOrDefault(false)
        val jobSignal = AlarmSignal.JobOnly.takeIf { accepted }
        if (!accepted && !recovering) return null
        if (delay == 0L && (!restoreDueSignal || ModelAlarmJob.started(ticket.jobId))) return jobSignal
        // A committed ticket can still use its timer if Android rejects the job during recovery.
        if (exact) {
            val action = if (ticket.probe) WAKE else EXACT_WAKE
            val exactAccepted = runCatching {
                val wake = checkNotNull(signal(ticket, action, PendingIntent.FLAG_UPDATE_CURRENT))
                val at = ticket.due
                if (!ticket.probe && runCatching {
                        alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, openRivet(ticket)), wake)
                    }.isSuccess) return@runCatching
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake)
            }.isSuccess
            if (exactAccepted) {
                if (action != WAKE) cancelSignal(ticket, WAKE)
                return AlarmSignal.Exact
            }
        }
        return runCatching {
            val wake = checkNotNull(signal(ticket, WAKE, PendingIntent.FLAG_UPDATE_CURRENT))
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ticket.due, wake)
            cancelSignal(ticket, EXACT_WAKE)
            AlarmSignal.Inexact
        }.getOrNull() ?: jobSignal
    }

    // Called on the same main dispatcher as JobService. Never replace a running job.
    fun expediteDue(ticket: AlarmTicket): Boolean {
        if (Build.VERSION.SDK_INT < 31 || ticket.probe || ticket.due > System.currentTimeMillis() ||
            ModelAlarmJob.started(ticket.jobId)) return false
        return runCatching {
            val pending = jobs.getPendingJob(ticket.jobId)
            if (pending != null) {
                if (pending.extras.getString(ID) != ticket.id) return false
                if (pending.isExpedited) return true
            }
            val now = job(ticket).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setExpedited(true)
            jobs.schedule(now.build()) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
    }

    override fun cancel(ticket: AlarmTicket, includeJob: Boolean) {
        cancelSignal(ticket, WAKE)
        cancelSignal(ticket, EXACT_WAKE)
        if (includeJob) runCatching {
            if (jobs.getPendingJob(ticket.jobId)?.extras?.getString(ID) == ticket.id) jobs.cancel(ticket.jobId)
        }
    }

    companion object {
        const val WAKE = "com.kaiser.rivet.MODEL_ALARM"
        const val EXACT_WAKE = "com.kaiser.rivet.EXACT_MODEL_ALARM"
        const val SHOW_ALARM = "com.kaiser.rivet.SHOW_ALARM"
        const val ID = "alarm"
    }
}

class ModelAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val arrival = AlarmArrival()
        val action = intent.action
        val token = intent.data?.takeIf { it.scheme == "rivet-alarm" }?.schemeSpecificPart
        val app = context.applicationContext as Application
        if (!app.getDatabasePath("coding-sessions.db").exists()) return
        when (action) {
            AndroidAlarmScheduler.EXACT_WAKE -> {
                if (token.isNullOrEmpty()) return
                // The exact callback grants a short window to start this user-visible service.
                if (AlarmWakeService.start(context, token, arrival)) return
            }
            AndroidAlarmScheduler.WAKE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> Unit
            else -> return
        }
        val result = goAsync()
        val registry = SessionRunRegistry.forApplication(app)
        registry.scope.launch {
            try {
                withTimeoutOrNull(8_000) {
                    val store = AlarmStore(app, registry.sessions)
                    if (token != null && (action == AndroidAlarmScheduler.WAKE ||
                            action == AndroidAlarmScheduler.EXACT_WAKE)) {
                        val id = alarmJobId(token)
                        val ticket = store.pendingWake(token, id, fromTimer = false)
                        if (ticket?.probe == true) {
                            runAlarm(app, token, id, registry, fromTimer = true, arrival = arrival)
                            return@withTimeoutOrNull
                        }
                        if (ticket != null && arrival.wall >= ticket.due) {
                            store.trace(ticket) { it.copy(timerAt = it.timerAt ?: arrival.wall) }
                            if (AndroidAlarmScheduler(app).expediteDue(ticket)) {
                                store.trace(ticket) { it.copy(expedited = true) }
                            }
                        }
                    }
                    store.reconcile(
                        replaceJobs = action == Intent.ACTION_TIME_CHANGED ||
                            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
                            action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
                        restoreDueSignal = action == Intent.ACTION_MY_PACKAGE_REPLACED,
                    )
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

internal class AlarmJobStop(val reason: String) : CancellationException(reason)

class ModelAlarmJob : JobService() {
    companion object {
        private val active = ConcurrentHashMap.newKeySet<Int>()
        internal fun started(id: Int) = id in active
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val arrival = AlarmArrival()
        val token = params.extras.getString(AndroidAlarmScheduler.ID) ?: return false
        if (!active.add(params.jobId)) return false
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val retry = try {
                runAlarm(application, token, params.jobId, arrival = arrival)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A restarted job can take only a still-pending ticket, never a claimed one.
                true
            }
            if (isActive && running.remove(params.jobId) != null) {
                active.remove(params.jobId)
                jobFinished(params, retry)
            }
        }
        running[params.jobId] = work
        work.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.let {
            active.remove(params.jobId)
            val reason = if (Build.VERSION.SDK_INT >= 31) "android-${params.stopReason}" else "android"
            it.cancel(AlarmJobStop(reason))
        }
        return true
    }

    override fun onDestroy() {
        active.removeAll(running.keys)
        scope.cancel(AlarmJobStop("service-destroyed"))
        super.onDestroy()
    }
}

private val deliveringAlarms = ConcurrentHashMap.newKeySet<String>()

internal suspend fun runAlarm(
    app: Application, token: String, jobId: Int,
    registry: SessionRunRegistry = SessionRunRegistry.forApplication(app),
    network: () -> Boolean = { app.networkReady() },
    fromTimer: Boolean = false,
    arrival: AlarmArrival = AlarmArrival(),
    foregroundWake: Boolean = false,
    runner: (AlarmTicket) -> ChatViewModel = { ChatViewModel.forAlarm(app, registry, it) },
): Boolean {
    val alarms = AlarmStore(app, registry.sessions)
    val ticket = alarms.pendingWake(token, jobId, fromTimer) ?: return false
    if (!deliveringAlarms.add(ticket.id)) return true
    try {
        if (ticket.probe && !AlarmTrial.available(app)) {
            alarms.finish(ticket, AlarmPhase.Blocked, "Private local check unavailable.", pendingOnly = true)
            return false
        }
        if (System.currentTimeMillis() < ticket.due) return true
        if (!ticket.probe) {
            val online = network()
            alarms.trace(ticket) {
                if (foregroundWake) it.copy(timerAt = it.timerAt ?: arrival.wall, offline = !online)
                else it.copy(jobAt = it.jobAt ?: arrival.wall, offline = !online)
            }
            if (!online) return true
        }
        suspend fun deliver(): Boolean {
            val vm = runner(ticket)
            try {
                val retry = vm.resumeAlarm(ticket, network)
                if (!retry) withContext(Dispatchers.IO) {
                    AndroidAlarmScheduler(app).cancel(ticket, includeJob = fromTimer || foregroundWake)
                }
                return retry
            } finally {
                vm.closeAlarmRunner()
            }
        }
        return if (ticket.probe) AlarmTrial.deliver(app, alarms, ticket, fromTimer, arrival) { deliver() } else deliver()
    } finally {
        deliveringAlarms.remove(ticket.id)
    }
}
