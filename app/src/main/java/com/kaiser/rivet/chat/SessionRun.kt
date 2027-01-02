package com.kaiser.rivet.chat

import com.kaiser.rivet.workspace.ExternalDeleteUndo

import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolLifecycle
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.RunRecord
import com.kaiser.rivet.agent.RunSpendLedger
import com.kaiser.rivet.runtime.RunCheckpointGate
import com.kaiser.rivet.runtime.RunCheckpointInfo
import com.kaiser.rivet.runtime.TurnRunContext
import com.kaiser.rivet.storage.CodingSessionHeader
import com.kaiser.rivet.storage.ContextEstimate
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.storage.SessionUsage
import com.kaiser.rivet.agent.ProjectStateFiles
import com.kaiser.rivet.agent.RunJournal
import com.kaiser.rivet.subagent.SubagentSupervisor
import com.kaiser.rivet.agent.RunPauseReason
import com.kaiser.rivet.subagent.WorkerRecord
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal data class SessionRunUi(
    val messages: List<AgentMessage> = emptyList(),
    val hasOlderMessages: Boolean = false,
    val transcriptStart: Long = 0,
    val transcriptCursor: Long? = null,
    val transcriptNoticeId: Long = 0,
    val transcriptPriorTurns: Int = 0,
    val streaming: Boolean = false,
    val compacting: Boolean = false,
    val streamingText: String = "",
    val streamingTextId: Long = 0,
    val streamingReasoning: String = "",
    val messageReasoning: Map<Int, String> = emptyMap(),
    val pendingApproval: AgentApprovalRequest? = null,
    val error: String? = null,
    val errorAction: ChatErrorAction? = null,
    val errorDetails: String? = null,
    val alarmRecovery: AlarmRecovery? = null,
    val alarmExactPrompt: Boolean = false,
    val unsupportedReasoning: UnsupportedReasoningNotice? = null,
    val currentSessionId: String? = null,
    val currentSessionTitle: String? = null,
    val modelSelection: SessionModelSelection? = null,
    val currentSessionWorkspaceId: String? = null,
    val usage: SessionUsage? = null,
    val contextEstimate: ContextEstimate? = null,
    val contextMeter: ContextMeterReading? = null,
    val activity: String? = null,
    val toolLifecycle: List<AgentToolLifecycle> = emptyList(),
    val recoveringProjectChanges: Boolean = false,
    val lastTurnFiles: List<String> = emptyList(),
    val lastTurnFileCount: Int = 0,
    val undoCheckpointId: String? = null,
    val externalUndo: ExternalDeleteUndo? = null,
    val undoing: Boolean = false,
    val notice: String? = null,
    val attachmentRefusal: String? = null,
    val acceptedMessageCount: Long = 0,
    val composerAckCount: Long = 0,
    val queuedMessageCount: Int = 0,
    val commandAckCount: Long = 0,
    val turnStartedAt: Long? = null,
    val turnStartedWallClock: Long? = null,
    val turnDurationsMs: Map<Int, Long> = emptyMap(),
    val interruptedTurn: Boolean = false,
    val commandRunning: Boolean = false,
    val goal: GoalDocument? = null,
    val goalLine: String? = null,
    val goalAttachOffer: Boolean = false,
    val run: RunRecord? = null,
    val runRecovery: String? = null,
    val spendLabel: String? = null,
    val spendEstimate: String? = null,
    val spendFromEstimate: Boolean = false,
    val runSpendUsd: Double = 0.0,
    val runCheckpoints: List<RunCheckpointInfo> = emptyList(),
    val runCheckpointNotice: String? = null,
)

internal data class ChatScreenUi(
    val ready: Boolean = false,
    val sessions: List<CodingSessionHeader> = emptyList(),
    val projectName: String? = null,
    val projectIdentity: String? = null,
    val projectLoading: Boolean = true,
    val projectError: String? = null,
    val starterError: String? = null,
    val userPricePerMillionUsd: Double? = null,
    val batteryAsk: Boolean = false,
)

internal class SessionRun(initial: ChatUiState = ChatUiState()) {
    private val snapshot = MutableStateFlow(SessionRunSnapshot.from(initial))
    val projection = snapshot.map { it.projectVisible() }
    val visibleValue: ChatUiState get() = snapshot.value.projectVisible()

    var inboxAccepted: com.kaiser.rivet.storage.ComposerInboxItem? = null
    var activeMessages: List<AgentMessage> = emptyList()
    var oversizedBrowserShot: String? = null
    var activeSummary: String = ""
    var projectState: ProjectStateFiles? = null
    var runJournal: RunJournal? = null
    var projectGoal: GoalDocument? = null
    var sessionGoal: GoalDocument? = null
    var goalCommandRevision = 0L
    var pendingGoalChanges = 0
    var inGoalRound = false
    var alarmId: String? = null
    var goalIgnitionPending = false
    var goalIgnitionStopGeneration = 0L
    @Volatile var stopGeneration = 0L
    var currentRun: RunRecord? = null
    var activeSupervisor: SubagentSupervisor? = null
    var lastPruneSeen: Int = 0
    var currentCloud: Boolean = true
    var providerKnown: Boolean = false
    var pendingRollback: String? = null
    var job: Job? = null
    var localQueuePersistJob: Job? = null
    @Volatile var flushPreview: (() -> Unit)? = null
    var runtimeContext: TurnRunContext? = null
    var userCancelled = false
    var unhosted = false
    var pauseRequested = false
    var pauseReason = RunPauseReason.User
    // A provider wait is the one place a model change can interrupt and restart the same turn.
    var waitingForRetry = false
    var modelSwitchRetry: SessionModelSelection? = null
    var retryRouteOverride: SessionModelSelection? = null
    var pauseAction: ((RunPauseReason) -> Unit)? = null
    var spendRunId: String? = null
    var ledger: RunSpendLedger? = null
    var checkpoints: RunCheckpointGate? = null
    val workers = MutableStateFlow<List<WorkerRecord>>(emptyList())


    var value: ChatUiState
        get() = snapshot.value.project()
        set(value) { snapshot.update { SessionRunSnapshot.from(value, it.reserved) } }

    fun update(transform: (ChatUiState) -> ChatUiState) {
        snapshot.update { SessionRunSnapshot.from(transform(it.project()), it.reserved) }
    }

    fun reserveTurn(reserved: Boolean) {
        snapshot.update { it.copy(reserved = reserved) }
    }
}

private data class SessionRunSnapshot(
    val run: SessionRunUi,
    val screen: ChatScreenUi,
    val reserved: Boolean,
) {
    fun projectVisible(): ChatUiState = project().let {
        if (reserved && !it.streaming) it.copy(streaming = true) else it
    }

    fun project() = ChatUiState(
        messages = run.messages,
        hasOlderMessages = run.hasOlderMessages,
        transcriptStart = run.transcriptStart,
        transcriptCursor = run.transcriptCursor,
        transcriptNoticeId = run.transcriptNoticeId,
        transcriptPriorTurns = run.transcriptPriorTurns,
        ready = screen.ready,
        streaming = run.streaming,
        compacting = run.compacting,
        streamingText = run.streamingText,
        streamingTextId = run.streamingTextId,
        streamingReasoning = run.streamingReasoning,
        messageReasoning = run.messageReasoning,
        pendingApproval = run.pendingApproval,
        error = run.error,
        errorAction = run.errorAction,
        errorDetails = run.errorDetails,
        alarmRecovery = run.alarmRecovery,
        alarmExactPrompt = run.alarmExactPrompt,
        unsupportedReasoning = run.unsupportedReasoning,
        sessions = screen.sessions,
        currentSessionId = run.currentSessionId,
        currentSessionTitle = run.currentSessionTitle,
        modelSelection = run.modelSelection,
        currentSessionWorkspaceId = run.currentSessionWorkspaceId,
        usage = run.usage,
        contextEstimate = run.contextEstimate,
        contextMeter = run.contextMeter,
        projectName = screen.projectName,
        projectIdentity = screen.projectIdentity,
        projectLoading = screen.projectLoading,
        projectError = screen.projectError,
        starterError = screen.starterError,
        activity = run.activity,
        toolLifecycle = run.toolLifecycle,
        recoveringProjectChanges = run.recoveringProjectChanges,
        lastTurnFiles = run.lastTurnFiles,
        lastTurnFileCount = run.lastTurnFileCount,
        undoCheckpointId = run.undoCheckpointId,
        externalUndo = run.externalUndo,
        undoing = run.undoing,
        notice = run.notice,
        attachmentRefusal = run.attachmentRefusal,
        acceptedMessageCount = run.acceptedMessageCount,
        composerAckCount = run.composerAckCount,
        queuedMessageCount = run.queuedMessageCount,
        commandAckCount = run.commandAckCount,
        turnStartedAt = run.turnStartedAt,
        turnStartedWallClock = run.turnStartedWallClock,
        turnDurationsMs = run.turnDurationsMs,
        interruptedTurn = run.interruptedTurn,
        commandRunning = run.commandRunning,
        goal = run.goal,
        goalLine = run.goalLine,
        goalAttachOffer = run.goalAttachOffer,
        run = run.run,
        runRecovery = run.runRecovery,
        userPricePerMillionUsd = screen.userPricePerMillionUsd,
        spendLabel = run.spendLabel,
        spendEstimate = run.spendEstimate,
        spendFromEstimate = run.spendFromEstimate,
        runSpendUsd = run.runSpendUsd,
        runCheckpoints = run.runCheckpoints,
        runCheckpointNotice = run.runCheckpointNotice,
        batteryAsk = screen.batteryAsk,
    )

    companion object {
        fun from(state: ChatUiState, reserved: Boolean = false) = SessionRunSnapshot(
            reserved = reserved,
            run = SessionRunUi(
                messages = state.messages,
                hasOlderMessages = state.hasOlderMessages,
                transcriptStart = state.transcriptStart,
                transcriptCursor = state.transcriptCursor,
                transcriptNoticeId = state.transcriptNoticeId,
                transcriptPriorTurns = state.transcriptPriorTurns,
                streaming = state.streaming,
                compacting = state.compacting,
                streamingText = state.streamingText,
                streamingTextId = state.streamingTextId,
                streamingReasoning = state.streamingReasoning,
                messageReasoning = state.messageReasoning,
                pendingApproval = state.pendingApproval,
                error = state.error,
                errorAction = state.errorAction,
                errorDetails = state.errorDetails,
                alarmRecovery = state.alarmRecovery,
                alarmExactPrompt = state.alarmExactPrompt,
                unsupportedReasoning = state.unsupportedReasoning,
                currentSessionId = state.currentSessionId,
                currentSessionTitle = state.currentSessionTitle,
                modelSelection = state.modelSelection,
                currentSessionWorkspaceId = state.currentSessionWorkspaceId,
                usage = state.usage,
                contextEstimate = state.contextEstimate,
                contextMeter = state.contextMeter,
                activity = state.activity,
                toolLifecycle = state.toolLifecycle,
                recoveringProjectChanges = state.recoveringProjectChanges,
                lastTurnFiles = state.lastTurnFiles,
                lastTurnFileCount = state.lastTurnFileCount,
                undoCheckpointId = state.undoCheckpointId,
                externalUndo = state.externalUndo,
                undoing = state.undoing,
                notice = state.notice,
                attachmentRefusal = state.attachmentRefusal,
                acceptedMessageCount = state.acceptedMessageCount,
                composerAckCount = state.composerAckCount,
                queuedMessageCount = state.queuedMessageCount,
                commandAckCount = state.commandAckCount,
                turnStartedAt = state.turnStartedAt,
                turnStartedWallClock = state.turnStartedWallClock,
                turnDurationsMs = state.turnDurationsMs,
                interruptedTurn = state.interruptedTurn,
                commandRunning = state.commandRunning,
                goal = state.goal,
                goalLine = state.goalLine,
                goalAttachOffer = state.goalAttachOffer,
                run = state.run,
                runRecovery = state.runRecovery,
                spendLabel = state.spendLabel,
                spendEstimate = state.spendEstimate,
                spendFromEstimate = state.spendFromEstimate,
                runSpendUsd = state.runSpendUsd,
                runCheckpoints = state.runCheckpoints,
                runCheckpointNotice = state.runCheckpointNotice,
            ),
            screen = ChatScreenUi(
                ready = state.ready,
                sessions = state.sessions,
                projectName = state.projectName,
                projectIdentity = state.projectIdentity,
                projectLoading = state.projectLoading,
                projectError = state.projectError,
                starterError = state.starterError,
                userPricePerMillionUsd = state.userPricePerMillionUsd,
                batteryAsk = state.batteryAsk,
            ),
        )
    }
}
