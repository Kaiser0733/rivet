package com.kaiser.rivet.chat

import com.kaiser.rivet.browser.BrowserRuntime
import android.app.Application
import android.os.SystemClock
import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.AgentRunControl
import com.kaiser.rivet.runtime.ManagedProcesses
import com.kaiser.rivet.storage.CodingSessionHeader
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.subagent.SubagentSupervisor
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

enum class ConversationActivity { Running, NeedsApproval, FinishedUnseen }

internal sealed class WaitingTurn(val owner: SessionRun) {
    class Provider(owner: SessionRun, val lookup: Job) : WaitingTurn(owner)
    class Local(owner: SessionRun, val start: () -> Unit) : WaitingTurn(owner)
}

internal class SessionRunRegistry(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val titleRequests = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val sessions = CodingSessions(app)
    val active = MutableStateFlow<SessionRun?>(null)
    // Single-transcript persistence can run without a stored conversation ID.
    val activeRuns = MutableStateFlow<Map<String?, SessionRun>>(emptyMap())
    val backgroundWorkers = MutableStateFlow<Map<SubagentSupervisor, SessionRun>>(emptyMap())
    val unseen = MutableStateFlow<Set<String>>(emptySet())
    private val queued = MutableStateFlow<Map<String?, WaitingTurn>>(emptyMap())
    val history = MutableStateFlow<List<CodingSessionHeader>?>(null)
    var lastRun: SessionRun? = null
        private set
    private data class ViewedChat(val sessionId: String?, val project: String?, val run: SessionRun?)

    private val visible = ConcurrentHashMap<Any, ViewedChat>()
    val approvals = AgentApprovalGate(elapsedNanos = SystemClock::elapsedRealtimeNanos)

    init {
        val processes = ManagedProcesses.forApplication(app)
        scope.launch {
            approvals.pending.collect { pending ->
                processes.updateApproval(pending)
                activeRuns.value.values.forEach { owner ->
                    if (owner.value.currentSessionId == pending?.sessionId) {
                        owner.update { it.copy(pendingApproval = pending) }
                    }
                }
            }
        }
        scope.launch {
            AgentRunControl.pauses.collect { reason -> active.value?.pauseAction?.invoke(reason) }
        }
    }

    @Synchronized
    fun begin(owner: SessionRun): Boolean {
        val id = owner.value.currentSessionId
        val running = activeRuns.value
        if (id in running || isQueued(id) || running.values.any { it === owner }) return false
        lastRun = owner
        activeRuns.value = running + (id to owner)
        active.value = owner
        return true
    }

    @Synchronized
    fun finish(owner: SessionRun) {
        // A rejected start or stale cleanup cannot release another owner's slot.
        val entry = activeRuns.value.entries.firstOrNull { it.value === owner } ?: return
        val id = entry.key
        activeRuns.value = activeRuns.value - id
        owner.pauseAction = null
        owner.checkpoints = null
        if (id != null && visible.values.none { it.sessionId == id }) unseen.value += id
        if (active.value === owner) active.value = activeRuns.value.values.lastOrNull()
        evictClosedBrowsers()
    }

    fun isActive(owner: SessionRun): Boolean = activeRuns.value.values.any { it === owner }
    fun hasActiveRuns(): Boolean = activeRuns.value.isNotEmpty()
    internal fun hasBrowserWork(): Boolean = hasActiveRuns() || queued.value.isNotEmpty()
    fun activeCount(): Int = activeRuns.value.size
    fun isQueued(sessionId: String?): Boolean = sessionId in queued.value
    fun waitingTurn(id: String?): WaitingTurn? = queued.value[id]
    fun liveOwner(id: String?): SessionRun? =
        activeRuns.value[id]
            ?: waitingTurn(id)?.owner
            ?: backgroundWorkerOwner(id)

    fun backgroundWorkerOwner(id: String?): SessionRun? =
        id?.let { target -> backgroundWorkers.value.values.firstOrNull { it.value.currentSessionId == target } }

    fun liveSessionIds(): Set<String> = buildSet {
        activeRuns.value.keys.filterNotNullTo(this)
        queued.value.keys.filterNotNullTo(this)
        backgroundWorkers.value.values.mapNotNullTo(this) { it.value.currentSessionId }
    }

    fun isVisible(owner: SessionRun): Boolean = visible.values.any { it.run === owner }

    fun nextLocalTurn() = queued.value.values.firstNotNullOfOrNull { it as? WaitingTurn.Local }

    @Synchronized
    fun enqueue(turn: WaitingTurn) {
        queued.value += turn.owner.value.currentSessionId to turn
    }

    @Synchronized
    fun dequeue(turn: WaitingTurn): Boolean {
        val id = turn.owner.value.currentSessionId
        if (queued.value[id] !== turn) return false
        queued.value -= id
        return true
    }

    fun viewedOwner(id: String): SessionRun? = visible.values.firstOrNull { it.sessionId == id }?.run

    fun show(view: Any, sessionId: String?, project: String? = null, owner: SessionRun? = null) {
        visible[view] = ViewedChat(sessionId, project, owner)
        if (sessionId != null) unseen.value -= sessionId
        evictClosedBrowsers()
    }

    fun detach(view: Any) {
        visible.remove(view)
        evictClosedBrowsers()
    }

    private fun evictClosedBrowsers() {
        BrowserRuntime.evictClosedProjects(buildSet {
            visible.values.mapNotNullTo(this, ViewedChat::project)
            for (run in activeRuns.value.values) {
                run.value.currentSessionWorkspaceId?.let(::add)
                run.runtimeContext?.workspaceId?.let(::add)
            }
        })
    }

    fun forget(id: String?) {
        if (lastRun?.value?.currentSessionId == id && !isActive(lastRun!!)) lastRun = null
        if (id != null) unseen.value -= id
    }

    fun project(state: ChatUiState): ChatUiState {
        val pending = approvals.pending.value
        val selectedApproval = pending?.takeIf { it.sessionId == state.currentSessionId }
        val rows = unseen.value.associateWith { ConversationActivity.FinishedUnseen }.toMutableMap()
        for (owner in activeRuns.value.values) {
            val id = owner.value.currentSessionId ?: continue
            rows[id] = if (pending?.sessionId == id) ConversationActivity.NeedsApproval
                else ConversationActivity.Running
        }
        for (id in queued.value.keys) if (id != null) rows[id] = ConversationActivity.Running
        return state.copy(
            pendingApproval = selectedApproval,
            backgroundApproval = pending?.takeUnless { it === selectedApproval },
            conversationActivity = rows,
        )
    }

    companion object {
        private var applicationRegistry: SessionRunRegistry? = null

        fun forApplication(app: Application): SessionRunRegistry = synchronized(this) {
            applicationRegistry ?: SessionRunRegistry(app).also { applicationRegistry = it }
        }
    }
}

internal val SessionRun.sessionDisplayName: String
    get() = value.currentSessionTitle?.takeUnless { it == "New session" } ?: "New conversation"
