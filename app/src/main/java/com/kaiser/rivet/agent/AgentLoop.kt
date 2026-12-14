package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.ProjectDeadlineExceeded
import java.util.concurrent.atomic.AtomicReference

import com.kaiser.rivet.provider.ModelRetry
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.jsonNestingWithinLimit
import com.kaiser.rivet.provider.requestRetryDelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest

/** Visible in the transcript and in later model turns, so a cut reply cannot pass for a finished one. */
internal const val INCOMPLETE_REPLY_SUFFIX = "\n\n[Reply incomplete — the stream ended before it finished.]"

private fun markedIncomplete(text: String): String =
    if (text.endsWith(INCOMPLETE_REPLY_SUFFIX)) text else text + INCOMPLETE_REPLY_SUFFIX

enum class AgentStopReason {
    Completed,
    EmptyResponse,
    WorkspaceChanged,
    CheckpointUnavailable,
    ContextUnavailable,
}

data class AgentRunResult(
    val messages: List<AgentMessage>,
    val stopReason: AgentStopReason,
    val modelIterations: Int,
    val toolCalls: Int,
    val failureCode: String? = null,
    val mutationsAttempted: Int = 0,
    val mutationsCompleted: Int = 0,
)

class AgentLoop(
    private val requestModel: suspend (
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition>,
        onText: (String) -> Unit,
    ) -> AgentResponse,
    private val prepareTool: suspend (AgentToolCall) -> PreparedAgentTool,
    private val requestApproval: suspend (AgentApprovalRequest) -> Boolean,
    private val describeDestructive: suspend (AgentApprovalRequest) -> AgentApprovalRequest = { it },
    private val workspaceIsCurrent: suspend () -> Boolean = { true },
    private val mutationBlocker: suspend (AgentToolCall) -> String? = { null },
    private val beforeMutation: suspend (AgentToolCall) -> String? = { null },
    private val compactContext: suspend (List<AgentMessage>, Boolean) -> List<AgentMessage> = { messages, _ -> messages },
    private val contextFootprint: (List<AgentMessage>) -> Long = { AgentContext.serializedBytes(it).toLong() },
    private val contextUpdates: suspend (List<AgentMessage>) -> List<AgentMessage> = { emptyList() },
    private val secretValues: List<String> = emptyList(),
    private val afterMutation: suspend (AgentToolCall, AgentToolResult?) -> Unit = { _, _ -> },
    private val onContextLimitObserved: suspend (ProviderError.ContextOverflow, Long) -> Unit = { _, _ -> },
    private val onOutputLimitObserved: suspend (ProviderError.OutputLimitExceeded) -> Unit = { },
    private val applyOutputLimit: suspend (Int) -> Unit = { },
    private val onRequestRetry: () -> Unit = {},
    private val writeMemoryBatch: (suspend (AgentToolCall, List<String>) -> AgentToolResult)? = null,
    private val resumeReceipts: Map<String, RunToolReceipt> = emptyMap(),
    private val journalTool: suspend (String, RunToolReceipt) -> Unit = { _, _ -> },
    private val canPersistOptionalContext: (suspend (List<AgentMessage>) -> Boolean)? = null,
    private val storeToolResult: suspend (AgentToolCall, String) -> String? = { _, _ -> null },
    private val canUndoProjectDelete: (String) -> Boolean = { false },
    private val actionAuthority: ActionAuthority? = null,
    private val advisoryRepeatReminders: Boolean = true,
    private val allowRequestRetry: Boolean = true,
    private val retryEmptyResponse: Boolean = true,
) {
    private data class MemoryProposal(
        val tool: PreparedAgentTool,
        val fact: String,
    )

    suspend fun run(
        initial: List<AgentMessage>,
        tools: List<AgentToolDefinition>,
        onText: (String) -> Unit = {},
        onMessage: suspend (AgentMessage) -> Unit = {},
        // Read at every tool decision. Capturing the mode when the loop starts is the
        // bug this parameter exists to prevent: a Settings flip must reach this turn.
        currentAutonomyMode: suspend () -> AutonomyMode = { AutonomyMode.Ask },
        onToolLifecycle: (AgentToolLifecycle) -> Unit = {},
        reasoningNow: () -> AgentReasoning? = { null },
    ): AgentRunResult = Turn(initial, tools, onText, onMessage, currentAutonomyMode,
        onToolLifecycle, reasoningNow).run()

    private inner class Turn(
        initial: List<AgentMessage>,
        private val tools: List<AgentToolDefinition>,
        private val onText: (String) -> Unit,
        private val onMessage: suspend (AgentMessage) -> Unit,
        private val currentAutonomyMode: suspend () -> AutonomyMode,
        private val onToolLifecycle: (AgentToolLifecycle) -> Unit,
        private val reasoningNow: () -> AgentReasoning?,
    ) {
        private val messages = initial.toMutableList()
        private val priorAttempts = resumeReceipts
        private val transcriptReceipts = previousToolReceipts(initial)
        // Keep unknown sends fenced even if the model chooses another call ID in this run.
        private val unresolvedAttempts = mutableMapOf<String, RunToolReceipt>()
        private val createdPaths = mutableSetOf<String>()
        private val createdDirectories = mutableSetOf<String>()
        private val movedExistingPaths = mutableSetOf<String>()
        private var lastCallKey: String? = null
        private var consecutiveCalls = 0
        private val repeatReminders = mutableListOf<AgentMessage>()
        private var modelIterations = 0
        private var toolCalls = 0
        private var mutationsAttempted = 0
        private var mutationsCompleted = 0
        private val memoryProposals = mutableListOf<MemoryProposal>()
        private val toolDefinitions = tools.associateBy { it.name }
        private val blockedFailures = mutableSetOf<Pair<String, String>>()
        private var lastFailure: Pair<String, String>? = null
        private var consecutiveFailures = 0

        suspend fun run(): AgentRunResult {
            while (true) {
                prepareStep()?.let { return it }
                step()?.let { return it }
            }
        }

        private fun result(reason: AgentStopReason) = AgentRunResult(
            messages, reason, modelIterations, toolCalls,
            mutationsAttempted = mutationsAttempted, mutationsCompleted = mutationsCompleted,
        )

        private suspend fun prepareStep(): AgentRunResult? {
            currentCoroutineContext().ensureActive()
            if (!workspaceIsCurrent()) return result(AgentStopReason.WorkspaceChanged)
            appendContextEvents(contextUpdates(messages.toList()))?.let { return it }
            val active = try {
                compactContext(messages.toList(), false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderError.ContextUnfit) {
                throw e
            } catch (e: Exception) {
                messages
            }
            if (active != messages) {
                messages.clear()
                messages.addAll(active)
            }
            return null
        }

        private suspend fun step(): AgentRunResult? {
            val streamed = StringBuffer()
            var outputLimitRetried = false
            val response = try {
                try { requestWithRetry(streamed) }
                catch (overflow: ProviderError.ContextOverflow) {
                    if (!allowRequestRetry) throw overflow
                    try {
                        onContextLimitObserved(overflow, ContextBudget.estimateHistoryTokens(messages.toList()))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Learning is best-effort; the turn still compacts and retries.
                    }
                    if (streamed.isNotEmpty()) throw overflow
                    val before = contextFootprint(messages.toList())
                    val reduced = try { compactContext(messages.toList(), true) }
                        catch (e: CancellationException) { throw e
                        } catch (e: ProviderError) { throw e
                        } catch (_: Exception) { throw overflow }
                    if (reduced != messages) {
                        messages.clear()
                        messages.addAll(reduced)
                    }
                    if (contextFootprint(messages.toList()) >= before) throw overflow
                    requestWithRetry(streamed, retry = true)
                }
            } catch (_: WorkspaceChangedDuringRetry) {
                return result(AgentStopReason.WorkspaceChanged)
            } catch (_: ActionNoLongerAuthorized) {
                return result(AgentStopReason.WorkspaceChanged)
            } catch (_: ProviderError.EmptyResponse) {
                return result(AgentStopReason.EmptyResponse)
            } catch (limit: ProviderError.OutputLimitExceeded) {
                if (!allowRequestRetry || !limit.canClamp) throw limit
                try { onOutputLimitObserved(limit) } catch (e: CancellationException) { throw e }
                catch (_: Exception) { }
                val cap = limit.reportedLimitTokens?.takeIf { it > 0 }
                if (!outputLimitRetried && streamed.isEmpty() && cap != null) {
                    outputLimitRetried = true
                    try { applyOutputLimit(cap) } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { throw limit }
                    onRequestRetry()
                    return applyResponse(requestWithRetry(streamed, retry = true))
                }
                throw limit
            } catch (incomplete: ProviderError.IncompleteGeneration) {
                return recoverIncomplete(incomplete, streamed)
            } catch (e: Throwable) {
                val partial = streamed.toString()
                val reasoning = reasoningNow()
                if (partial.isNotBlank() || reasoning != null) {
                    // Cancellation is a user/run decision, not a broken stream; leave the
                    // completed text untouched so the existing stop UI can explain it.
                    val assistant = AgentMessage.assistant(
                        if (e is CancellationException) partial else markedIncomplete(partial),
                        reasoning = reasoning,
                        interrupted = true,
                    )
                    append(assistant)
                }
                throw e
            }
            return applyResponse(response)
        }

        private suspend fun recoverIncomplete(
            incomplete: ProviderError.IncompleteGeneration,
            streamed: StringBuffer,
        ): AgentRunResult? {
            if (!allowRequestRetry || !incomplete.isLengthCut || incomplete.truncatedToolCalls.isEmpty()) {
                val partial = streamed.toString().ifEmpty { DsmlToolCalls.hideIncomplete(incomplete.partialText) }
                val reasoning = reasoningNow()
                if (partial.isNotBlank() || reasoning != null) {
                    append(AgentMessage.assistant(markedIncomplete(partial), reasoning = reasoning,
                        interrupted = true))
                }
                throw incomplete
            }
            modelIterations++
            val seenIds = mutableSetOf<String>()
            val truncatedCalls = incomplete.truncatedToolCalls.mapIndexed { index, call ->
                val baseId = call.id.takeIf { it.isNotBlank() } ?: "_rivet_truncated_${index + 1}"
                var safeId = baseId
                var suffix = 2
                while (!seenIds.add(safeId)) {
                    safeId = "${baseId}_${suffix++}"
                }
                val safeName = call.name.takeIf { it.isNotBlank() } ?: "unknown_tool"
                val safeArgs = call.arguments.takeIf {
                    it.isNotBlank() && jsonNestingWithinLimit(it, 32)
                } ?: "{}"
                AgentToolCall(safeId, safeName, safeArgs)
            }
            val assistant = AgentMessage.assistant(
                text = streamed.toString().ifEmpty { DsmlToolCalls.hideIncomplete(incomplete.partialText) },
                toolCalls = truncatedCalls,
                transportState = incomplete.transportState,
                reasoning = reasoningNow(),
                interrupted = true,
            )
            val recoveryResults = AgentMessage.tools(truncatedCalls.map { call ->
                AgentToolResult(
                    callId = call.id,
                    name = call.name,
                    content = LENGTH_CUT_TOOL_RESULT_CONTENT,
                    error = true,
                    summary = "Limited  ${call.name}".take(256).dropLastWhile { it.isHighSurrogate() },
                )
            })
            append(assistant)
            append(recoveryResults)
            return null
        }

        private suspend fun applyResponse(response: AgentResponse): AgentRunResult? {
            modelIterations++
            val invalid = mutableMapOf<String, String>()
            val calls = normalizeCalls(response.toolCalls, invalid)
            val assistant = AgentMessage.assistant(
                text = response.text,
                toolCalls = calls,
                transportState = response.transportState,
                reasoning = response.reasoning ?: reasoningNow(),
            )
            append(assistant)
            if (calls.isEmpty()) return result(finishMemoryProposals())
            return ToolBatch(calls, invalid).execute()
        }

        private suspend fun requestOnce(streamed: StringBuffer): AgentResponse {
            currentCoroutineContext().ensureActive()
            if (actionAuthority != null && !workspaceIsCurrent()) throw WorkspaceChangedDuringRetry()
            val dsml = DsmlToolCalls { text ->
                if (text.isNotEmpty()) {
                    streamed.append(text)
                    onText(text)
                }
            }
            return dsml.finish(requestModel(messages.toList(), tools, dsml::delta), tools)
        }

        private suspend fun requestWithRetry(streamed: StringBuffer, retry: Boolean = false): AgentResponse {
            var retries = 0
            while (true) {
                try {
                    val response = if (retry || retries > 0) {
                        withContext(ModelRetry) { requestOnce(streamed) }
                    } else requestOnce(streamed)
                    return response.also {
                        if (it.toolCalls.isEmpty() && it.text.isBlank()) throw ProviderError.EmptyResponse
                    }
                } catch (error: ProviderError) {
                    // Normalizing a completed reply can strip the last visible tool marker.
                    if (!allowRequestRetry || (!retryEmptyResponse && error === ProviderError.EmptyResponse)) throw error
                    val backoff = error.requestRetryDelay(retries++) ?: throw error
                    streamed.setLength(0)
                    onRequestRetry()
                    delay(backoff)
                    if (!workspaceIsCurrent()) throw WorkspaceChangedDuringRetry()
                }
            }
        }

        private suspend fun appendContextEvents(events: List<AgentMessage>): AgentRunResult? {
            if (events.isEmpty()) return null
            require(events.all {
                it.role == AgentRole.Context && it.internalContext?.valid() == true &&
                    it.text.isEmpty() && it.toolCalls.isEmpty() && it.toolResults.isEmpty() && it.transportState == null
            })
            if (!AgentContext.validGroups(messages)) return result(AgentStopReason.ContextUnavailable)
            val candidate = messages + events
            if (canPersistOptionalContext != null) {
                if (!canPersistOptionalContext(candidate)) return null
            }
            for (event in events) append(event)
            return null
        }

        private suspend fun append(message: AgentMessage) {
            // Completed protocol events must remain durable when cancellation
            // arrives during their persistence callback.
            withContext(NonCancellable) { onMessage(message) }
            messages += message
        }

        private fun lifecycle(call: AgentToolCall, stage: AgentToolLifecycleStage) {
            try { onToolLifecycle(AgentToolLifecycle(AgentToolLifecycle.keyFor(call.id), stage)) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Presentation telemetry never controls execution. */ }
        }

        private fun observeRepeat(call: AgentToolCall) {
            val key = operationKey(call)
            if (key == lastCallKey) {
                consecutiveCalls++
            } else {
                lastCallKey = key
                consecutiveCalls = 1
            }
            if (advisoryRepeatReminders && consecutiveCalls in REPEAT_REMINDER_THRESHOLDS) {
                repeatReminders += repeatReminder(call, consecutiveCalls).event()
            }
        }

        private fun dispatch(
            tools: List<PreparedAgentTool>,
            review: ActionReview,
            asks: Boolean,
        ) = ActionDispatch {
            when {
                !workspaceIsCurrent() || actionAuthority?.isLive() == false -> "workspace_changed"
                tools.any { !it.validateTarget() } -> "approval_changed"
                !asks && tools.any { ApprovalPolicy.decide(currentAutonomyMode(), it) != ApprovalDecision.AutoAuthorize } ->
                    "approval_changed"
                asks && actionAuthority != null && !review.active() -> "approval_expired"
                else -> null
            }
        }

        private suspend fun saveStart(key: String, name: String) {
            val receipt = RunToolReceipt(name)
            journalTool(key, receipt)
            unresolvedAttempts[key] = receipt
        }

        private suspend fun saveResult(key: String, receipt: RunToolReceipt) {
            journalTool(key, receipt)
            unresolvedAttempts.remove(key)
        }

        private suspend fun finishMemoryProposals(): AgentStopReason {
            val write = writeMemoryBatch ?: return AgentStopReason.Completed
            val first = memoryProposals.firstOrNull()?.tool ?: return AgentStopReason.Completed
            val facts = memoryProposals.map { it.fact }.distinct()
            val key = operationKey(first.call.copy(arguments = JsonArray(facts.map(::JsonPrimitive)).toString()))
            fun stage(value: AgentToolLifecycleStage) {
                memoryProposals.forEach { lifecycle(it.tool.call, value) }
            }
            if (key in priorAttempts || key in unresolvedAttempts) {
                stage(AgentToolLifecycleStage.Blocked)
                return AgentStopReason.Completed
            }
            val review = ActionReview()
            if (actionAuthority?.canDispatchEffects == false) {
                stage(AgentToolLifecycleStage.Blocked)
                append(InternalContext.commandReply("Project memory",
                    AgentToolError.action("outcome_unknown").orEmpty(), workspace = null))
                return AgentStopReason.Completed
            }
            val tools = memoryProposals.map { it.tool }
            val boundary = dispatch(tools, review, asks = true)
            try {
                stage(AgentToolLifecycleStage.AwaitingApproval)
                val approval = requireNotNull(first.approval).copy(
                    detail = memoryReview(facts),
                    actionReview = review,
                    reviewAtGrant = {
                        workspaceIsCurrent() && tools.all { it.validateTarget() && it.approval?.reviewAtGrant?.invoke() != false }
                    },
                )
                val approved = try { requestApproval(approval) }
                catch (e: ApprovalUnavailable) {
                    stage(AgentToolLifecycleStage.Blocked)
                    append(InternalContext.commandReply("Project memory",
                        AgentToolError.action(e.code).orEmpty(), workspace = null))
                    return AgentStopReason.Completed
                }
                if (!approved) {
                    stage(AgentToolLifecycleStage.Denied)
                    append(MemoryProposalDeclined.event())
                    return AgentStopReason.Completed
                }
                currentCoroutineContext().ensureActive()
                if (!workspaceIsCurrent()) {
                    stage(AgentToolLifecycleStage.Blocked)
                    return AgentStopReason.WorkspaceChanged
                }
                // Undo is best-effort. A checkpoint that cannot be prepared leaves
                // the write without an undo row; it does not turn a durable memory
                // fact into a failed turn.
                val acquiredCheckpoint = beforeMutation(first.call) == null
                mutationsAttempted++
                var result: AgentToolResult? = null
                try {
                    try { saveStart(key, first.call.name) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        stage(AgentToolLifecycleStage.Blocked)
                        return AgentStopReason.CheckpointUnavailable
                    }
                    result = withContext(boundary) {
                        requireCurrentAction()
                        stage(AgentToolLifecycleStage.Started)
                        write(first.call, facts)
                    }.also { if (!it.error) mutationsCompleted++ }
                } catch (e: ActionNoLongerAuthorized) {
                    if (!boundary.mayHaveActed) withContext(NonCancellable) {
                        try { saveResult(key, RunToolReceipt(first.call.name, notDispatched = true)) }
                        catch (_: Exception) { /* Leave the start marker for recovery. */ }
                    }
                    stage(if (boundary.mayHaveActed) AgentToolLifecycleStage.Failed else AgentToolLifecycleStage.Blocked)
                    if (!boundary.mayHaveActed && e.code == "workspace_changed") return AgentStopReason.WorkspaceChanged
                    val code = if (boundary.mayHaveActed) "outcome_unknown" else e.code
                    append(InternalContext.commandReply("Project memory",
                        AgentToolError.action(code).orEmpty(), workspace = null))
                    return AgentStopReason.Completed
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    result = failed(first.call)
                } finally {
                    withContext(NonCancellable) {
                        try {
                            result?.let { saveResult(key, RunToolReceipt(first.call.name, it.error)) }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* The start marker is still durable. */ }
                    }
                    if (acquiredCheckpoint) afterMutation(first.call, result)
                }
                stage(if (result?.error == false) AgentToolLifecycleStage.Completed else AgentToolLifecycleStage.Failed)
                return AgentStopReason.Completed
            } catch (e: CancellationException) {
                stage(AgentToolLifecycleStage.Cancelled)
                throw e
            } finally {
                boundary.close()
            }
        }

        private inner class ToolBatch(
            private val calls: List<AgentToolCall>,
            private val invalid: Map<String, String>,
        ) {
            private val results = mutableListOf<AgentToolResult>()

            private fun pending(code: String) = calls.drop(results.size).map { stopped(it, code) }

            suspend fun execute(): AgentRunResult? {
                var stopReason: AgentStopReason? = null
                try {
                    for (call in calls) {
                        val index = results.size
                        stopReason = executeCall(call)
                        results.getOrNull(index)?.let { results[index] = recordToolOutcome(call, it) }
                        if (stopReason != null) break
                    }
                } catch (e: CancellationException) {
                    results += pending("cancelled")
                    append(SecretRedactor.redact(AgentMessage.tools(results), secretValues))
                    throw e
                }
                val toolMessage = SecretRedactor.redact(AgentMessage.tools(results), secretValues)
                // A SAF mutation can finish inside its non-cancellable commit section.
                // Persist its correlated result even if cancellation arrived at that boundary.
                append(toolMessage)
                if (repeatReminders.isNotEmpty()) {
                    repeatReminders.forEach { append(it) }
                    repeatReminders.clear()
                }
                return stopReason?.let(::result)
            }

            private fun recordToolOutcome(call: AgentToolCall, result: AgentToolResult): AgentToolResult {
                val error = AgentToolError.details(result)
                val code = (error?.get("error") as? JsonPrimitive)?.content
                val failure = when {
                    code == null -> null
                    call.name != "termux_command" -> call.name to code
                    code in TERMUX_RUN_FAILURES -> call.name to "Termux"
                    else -> null
                }
                consecutiveFailures = when {
                    failure == null -> 0
                    failure == lastFailure -> consecutiveFailures + 1
                    else -> 1
                }
                lastFailure = failure
                if (consecutiveFailures == 3 && failure != null) blockedFailures += failure
                return if (code == "invalid_arguments" && error != null) {
                    AgentToolError.withExpectedArguments(result, error, toolDefinitions[call.name])
                } else result
            }

            private suspend fun executeCall(call: AgentToolCall): AgentStopReason? {
                currentCoroutineContext().ensureActive()
                if (!workspaceIsCurrent()) {
                    results += pending("workspace_changed")
                    return AgentStopReason.WorkspaceChanged
                }
                toolCalls++
                lifecycle(call, AgentToolLifecycleStage.Queued)
                val invalidCode = invalid[call.id]
                val blockedFailure = if (invalidCode != null) {
                    invalidCode.takeIf { (call.name to it) in blockedFailures }
                } else {
                    blockedFailures.firstOrNull { (name, code) ->
                        name == call.name && code != "invalid_tool_call_id"
                    }?.second
                }
                blockedFailure?.let { code ->
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += AgentToolResult(
                        call.id, call.name,
                        "This tool stopped after three consecutive $code failures. Continue without this call.",
                        summary = "Stopped  ${call.name}",
                    )
                    return null
                }
                if (invalidCode != null) {
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += stopped(call, invalidCode)
                    return null
                }
                if (actionAuthority != null && call.name !in toolDefinitions) {
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += stopped(call, actionAuthority.unavailableToolCode(call.name))
                    return null
                }
                val replayKey = operationKey(call, replay = true)
                val receipt = unresolvedAttempts[replayKey] ?: priorAttempts[replayKey]
                if (receipt != null) {
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += resumedResult(call, receipt)
                    return null
                }
                // A selector, coordinates and a key can all activate the same control.
                if (call.name in PAGE_ACTIONS && hasUnansweredControl()) {
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += stopped(call, "outcome_unknown")
                    return null
                }
                val prepared = try {
                    call.withProjectDeadline { prepareTool(call) }
                } catch (e: BrowserToolDeadline) {
                    lifecycle(call, AgentToolLifecycleStage.Failed)
                    results += e.result
                    return null
                } catch (_: ProjectDeadlineExceeded) {
                    lifecycle(call, AgentToolLifecycleStage.Failed)
                    results += stopped(call, "project_timeout")
                    return null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) { failed(call) }
                }
                if (prepared.call != call || (!prepared.validateTarget()) ||
                    actionAuthority?.isLive() == false) {
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += stopped(call, "approval_changed")
                    return null
                }
                if (prepared.replay == ActionReplay.SingleAttempt) {
                    // A native outcome may outlive a missing run journal. Classify it through
                    // the prepared operation, not the old tool name's checkpoint policy.
                    transcriptReceipts[replayKey]?.let { earlier ->
                        lifecycle(call, AgentToolLifecycleStage.Blocked)
                        results += resumedResult(call, earlier)
                        return null
                    }
                }
                if (actionAuthority?.canDispatchEffects == false && prepared.replay == ActionReplay.SingleAttempt) {
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += stopped(call, "outcome_unknown")
                    return null
                }
                observeRepeat(call)
                val mode = currentAutonomyMode()
                val decision = ApprovalPolicy.decide(mode, prepared)
                if (decision is ApprovalDecision.Blocked) {
                    val rejected = stopped(call, decision.reason)
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += rejected
                    // A policy refusal is this call's outcome. The model gets it
                    // like any other tool error and decides what to do next.
                    return null
                }
                val blocked = if (prepared.effect.requiresRuntimeBlocker) {
                    try { call.withProjectDeadline { mutationBlocker(call) } }
                    catch (_: ProjectDeadlineExceeded) { "project_timeout" }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { "runtime_unavailable" }
                } else null
                if (blocked != null) {
                    val rejected = stopped(call, blocked)
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    results += rejected
                    // The blocker refused this call, not the turn.
                    return null
                }
                val asking = decision == ApprovalDecision.AskUser
                val memoryFact = prepared.memoryFact
                if (writeMemoryBatch != null && memoryFact != null) {
                    val queued = AgentToolResult(call.id, call.name,
                        """{"status":"proposed","note":"This memory write is proposed. The user decides whether to save it. Nothing is saved if the user declines."}""",
                        summary = "Memory proposed")
                    memoryProposals += MemoryProposal(prepared, memoryFact)
                    results += queued
                    return null
                }
                val review = ActionReview()
                val approval = if (asking) approvalFor(call, prepared)?.copy(actionReview = review) else null
                val rejection = if (!asking) null else {
                    try {
                        lifecycle(call, AgentToolLifecycleStage.AwaitingApproval)
                        if (requestApproval(requireNotNull(approval))) null else "denied"
                    } catch (e: ApprovalUnavailable) {
                        e.code
                    }
                }
                if (rejection != null) {
                    lifecycle(call, AgentToolLifecycleStage.Denied)
                    results += stopped(call, rejection)
                    return null
                }
                currentCoroutineContext().ensureActive()
                if (!workspaceIsCurrent()) {
                    results += pending("workspace_changed")
                    return AgentStopReason.WorkspaceChanged
                }
                return executePrepared(call, prepared, replayKey, dispatch(listOf(prepared), review, asking))
            }

            private fun hasUnansweredControl(): Boolean =
                sequenceOf(unresolvedAttempts, priorAttempts, transcriptReceipts).any { journal ->
                    journal.values.any { it.tool in PAGE_CONTROLS && !it.notDispatched && it.failed == null }
                }

            private suspend fun approvalFor(call: AgentToolCall, prepared: PreparedAgentTool): AgentApprovalRequest? =
                prepared.approval?.let { request ->
                    val target = request.destructivePath
                    val createdFolder = target != null && call.name == "delete_path" && target in createdDirectories
                    val describeLive = target != null && !createdFolder &&
                        (target !in createdPaths || movedExistingPaths.any { it == target || it.startsWith("$target/") })
                    val described = when {
                        createdFolder -> request.copy(
                            title = "Delete folder?",
                            detail = "${request.detail}\nThis folder may contain files added outside Rivet.",
                            dangerous = true,
                        )
                        describeLive -> describeDestructive(request)
                        else -> request
                    }
                    described.copy(reviewAtGrant = {
                        workspaceIsCurrent() && actionAuthority?.isLive() != false &&
                            prepared.validateTarget() && request.reviewAtGrant?.invoke() != false &&
                            (!describeLive || describeDestructive(request).let {
                                it.title == described.title && it.detail == described.detail
                            })
                    })
                }

            private suspend fun executePrepared(
                call: AgentToolCall,
                prepared: PreparedAgentTool,
                replayKey: String,
                boundary: ActionDispatch,
            ): AgentStopReason? {
                val checkpointBlocker = if (prepared.effect.requiresCheckpoint) {
                    try { call.withCheckpointDeadline { beforeMutation(call) } }
                    catch (_: ProjectDeadlineExceeded) { "project_timeout" }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { "checkpoint_unavailable" }
                } else null
                val mutationBlocker = checkpointBlocker
                val acquiredMutation = prepared.effect.requiresCheckpoint &&
                    checkpointBlocker == null
                val executedResult = AtomicReference<AgentToolResult?>()
                var checkpointRecorded = false
                val result = if (mutationBlocker != null) {
                    lifecycle(call, AgentToolLifecycleStage.Blocked)
                    stopped(call, mutationBlocker)
                } else {
                    val hasEffect = prepared.replay == ActionReplay.SingleAttempt
                    val pageControl = hasEffect && call.name in PAGE_CONTROLS
                    fun classify(result: AgentToolResult): AgentToolResult =
                        if (pageControl && boundary.mayHaveActed && result.error) stopped(call, "outcome_unknown")
                        else result
                    var startSaved = false
                    var started = false
                    try {
                        if (hasEffect) {
                            try {
                                saveStart(replayKey, call.name)
                                startSaved = true
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) {
                                lifecycle(call, AgentToolLifecycleStage.Blocked)
                                results += pending("journal_unavailable")
                                return AgentStopReason.CheckpointUnavailable
                            }
                        }
                        call.withProjectDeadline(execution = prepared.effect) {
                            withContext(boundary) {
                                requireCurrentAction()
                                if (prepared.effect.changesWorkspace) mutationsAttempted++
                                started = true
                                lifecycle(call, AgentToolLifecycleStage.Started)
                                classify(ToolPayload.checked(prepared.execute())).also(executedResult::set)
                            }
                        }
                    } catch (e: ActionNoLongerAuthorized) {
                        if (boundary.mayHaveActed) {
                            // A newly invalid grant stops further work. It cannot unsend an action.
                            lifecycle(call, AgentToolLifecycleStage.Failed)
                            results += stopped(call, "outcome_unknown")
                            if (e.code == "workspace_changed") {
                                results += pending(e.code)
                                return AgentStopReason.WorkspaceChanged
                            }
                            return null
                        }
                        lifecycle(call, AgentToolLifecycleStage.Blocked)
                        if (startSaved && !pageControl) withContext(NonCancellable) {
                            try { saveResult(replayKey, RunToolReceipt(call.name, notDispatched = true)) }
                            catch (_: Exception) { /* Leave the start marker for recovery. */ }
                        }
                        if (e.code == "workspace_changed") {
                            results += pending(e.code)
                            return AgentStopReason.WorkspaceChanged
                        }
                        results += stopped(call, e.code)
                        return null
                    } catch (e: BrowserToolDeadline) {
                        if (pageControl) executedResult.get() ?: classify(e.result) else e.result
                    } catch (_: ProjectDeadlineExceeded) {
                        val code = when {
                            prepared.effect != AgentToolEffect.ForegroundCommand -> "project_timeout"
                            call.name == "termux_command" -> "termux_timeout"
                            else -> "command_timeout"
                        }
                        stopped(call, code)
                    } catch (e: CancellationException) {
                        val committed = executedResult.get()
                        if (committed != null) {
                            // A non-cancellable backend commit can complete while the outer wait is cancelled.
                            lifecycle(call, if (committed.error) AgentToolLifecycleStage.Failed else AgentToolLifecycleStage.Completed)
                            results += boundResult(call, SecretRedactor.redact(committed, secretValues),
                                prepared.resultContentLimitBytes)
                        } else {
                            lifecycle(call, AgentToolLifecycleStage.Cancelled)
                            if (hasEffect && started) {
                                val code = when {
                                    !pageControl -> "interrupted"
                                    boundary.mayHaveActed -> "outcome_unknown"
                                    else -> "action_revoked"
                                }
                                results += stopped(call, code)
                            }
                        }
                        throw e
                    } catch (_: Exception) {
                        classify(failed(call))
                    } finally {
                        boundary.close()
                        if (hasEffect || acquiredMutation) {
                            withContext(NonCancellable) {
                                try {
                                    val recorded = executedResult.get()
                                    val receipt = when {
                                        pageControl && startSaved && !boundary.mayHaveActed ->
                                            RunToolReceipt(call.name, notDispatched = true)
                                        hasEffect && recorded != null && !uncertainToolResult(recorded) ->
                                            RunToolReceipt(call.name, recorded.error)
                                        else -> null
                                    }
                                    if (receipt != null) {
                                        try {
                                            saveResult(replayKey, receipt)
                                        } catch (e: CancellationException) { throw e }
                                        catch (_: Exception) {
                                            // The durable start marker still prevents replay.
                                        }
                                    }
                                } catch (_: Exception) { }
                            }
                            if (acquiredMutation) {
                                try {
                                    call.withCheckpointDeadline { afterMutation(call, executedResult.get()) }
                                    checkpointRecorded = true
                                } catch (_: ProjectDeadlineExceeded) { }
                            }
                        }
                    }
                }
                boundary.close()
                if (mutationBlocker == null) lifecycle(call,
                    if (result.error) AgentToolLifecycleStage.Failed else AgentToolLifecycleStage.Completed)
                if (prepared.effect.changesWorkspace && mutationBlocker == null && !result.error) {
                    mutationsCompleted++
                }
                val reported = if (call.name == "delete_path" && !result.error) {
                    reportDeleteUndo(result, checkpointRecorded)
                } else result
                val redacted = SecretRedactor.redact(reported, secretValues)
                val bounded = boundResult(call, redacted, prepared.resultContentLimitBytes)
                results += bounded
                if (!bounded.error) recordProvenance(
                    call, redacted, createdPaths, createdDirectories, movedExistingPaths,
                )
                return null
            }
        }
    }

    private fun normalizeCalls(
        calls: List<AgentToolCall>,
        invalid: MutableMap<String, String>,
    ): List<AgentToolCall> {
        val idCounts = calls.groupingBy { it.id }.eachCount()
        val usedIds = idCounts.keys.toMutableSet()
        return calls.mapIndexed { index, call ->
            val ambiguous = call.id.isBlank() || idCounts.getValue(call.id) > 1
            val tooDeep = !jsonNestingWithinLimit(call.arguments, 32)
            if (!ambiguous && !tooDeep) return@mapIndexed call
            var id = call.id
            if (ambiguous) {
                var suffix = index + 1
                do { id = "_rivet_invalid_${suffix++}" } while (!usedIds.add(id))
            }
            invalid[id] = if (ambiguous) "invalid_tool_call_id" else "invalid_arguments"
            call.copy(id = id, arguments = if (tooDeep) "{}" else call.arguments)
        }
    }

    private class WorkspaceChangedDuringRetry : Exception()

    companion object {
        private val PAGE_CONTROLS = setOf("browser_click", "browser_tap", "browser_key")
        private val PAGE_ACTIONS = PAGE_CONTROLS + setOf(
            "browser_eval", "browser_type", "browser_upload", "browser_swipe", "browser_wait_for",
        )
        private val TERMUX_RUN_FAILURES = setOf(
            "termux_nonzero_exit", "termux_command_failed", "termux_timeout", "termux_no_result",
            "termux_output_missing", "termux_missing", "termux_unavailable", "termux_permission_required",
            "termux_external_apps_off",
        )
        // dsh-repeat-tool-reminder thresholds. Advisory only.
        private val REPEAT_REMINDER_THRESHOLDS = setOf(3, 5, 8)
        // UTF-8 bytes of structured result content after tool JSON encoding.
        const val MAX_TOOL_RESULT_BYTES = 24 * 1024
        const val OUTPUT_LIMIT_CONTENT =
            "{\"error\":\"output_limit\",\"scope\":\"result\",\"limit_bytes\":24576}"
        const val LENGTH_CUT_TOOL_RESULT_CONTENT =
            "{\"error\":\"output_token_limit\",\"retryable\":true,\"required_action\":\"The tool call was cut off because the response hit the output token limit. Write the change in smaller pieces.\"}"
    }

    private fun repeatReminder(call: AgentToolCall, count: Int): InternalContext {
        val content = if (count == REPEAT_REMINDER_THRESHOLDS.first()) {
            "You are repeating the exact same tool call with identical arguments. " +
                "Carefully analyze the previous result before calling again: if the task is " +
                "not complete, try a different approach or different arguments instead of " +
                "repeating the call."
        } else {
            "Repeated tool call detected:\n" +
                "- tool: ${call.name}\n" +
                "- consecutive_calls: $count\n" +
                "- arguments: ${call.arguments.take(500)}\n" +
                "The repeated calls are not making progress. Inspect the latest result and " +
                "choose a different action, different arguments, or finish the task if enough " +
                "evidence has been gathered."
        }
        return InternalContext(
            kind = REPEAT_REMINDER_KIND,
            content = content,
            digest = InternalContext.digest(content),
        )
    }

    private fun previousToolReceipts(initial: List<AgentMessage>): Map<String, RunToolReceipt> {
        val lastUser = initial.indexOfLast {
            // A synthetic, admitted goal round is still its own durable run boundary.
            it.role == AgentRole.User && it.internalContext == null && it.provenance == null
        }
        if (lastUser < 0) return emptyMap()
        val receipts = mutableMapOf<String, RunToolReceipt>()
        var pending = emptyMap<String, AgentToolCall>()
        for (message in initial.drop(lastUser + 1)) when (message.role) {
            AgentRole.Assistant -> pending = message.toolCalls.associateBy { it.id }
            AgentRole.Tool -> for (result in message.toolResults) {
                val call = pending[result.callId] ?: continue
                val receipt = when {
                    !result.error -> RunToolReceipt(call.name, failed = false)
                    uncertainToolResult(result) -> RunToolReceipt(call.name)
                    else -> continue
                }
                receipts[operationKey(call, replay = true)] = receipt
            }
            else -> Unit
        }
        return receipts
    }

    private fun uncertainToolResult(result: AgentToolResult): Boolean {
        val code = (AgentToolError.details(result)?.get("error") as? JsonPrimitive)?.content
        return code in setOf("interrupted", "outcome_unknown", "command_timeout", "termux_timeout",
            "termux_no_result", "termux_copy_unconfirmed", "termux_copy_pending",
            "termux_workspace_unconfirmed", "project_timeout")
    }

    private fun resumedResult(call: AgentToolCall, receipt: RunToolReceipt): AgentToolResult = when {
        receipt.notDispatched -> stopped(call, "action_revoked").copy(summary = "Not sent · ${call.name}")
        receipt.failed == null -> stopped(call, "outcome_unknown").copy(summary = "Outcome unknown · ${call.name}")
        receipt.failed == true -> stopped(call, "already_attempted").copy(summary = "Already attempted · ${call.name}")
        else -> AgentToolResult(call.id, call.name,
            """{"status":"already_done","note":"This action already completed before the interruption. Rivet did not repeat it."}""",
            summary = "Already done · ${call.name}")
    }

    private fun operationKey(call: AgentToolCall, replay: Boolean = false): String {
        if (!jsonNestingWithinLimit(call.arguments, 32)) {
            return "${call.name}\ninvalid_arguments"
        }
        val canonical = try {
            val args = Json.parseToJsonElement(call.arguments)
            val effectArgs = if (replay && args is JsonObject) {
                JsonObject(args - setOf("ask_user", "expected_sha256", "timeout_ms"))
            } else args
            canonicalArguments(effectArgs)
        } catch (_: IllegalArgumentException) { call.arguments }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return "${call.name}\n$digest"
    }

    private fun canonicalArguments(value: JsonElement): String {
        return when (value) {
            is JsonObject -> value.entries.sortedBy { it.key }.joinToString(",", "{", "}") {
                JsonPrimitive(it.key).toString() + ":" + canonicalArguments(it.value)
            }
            is JsonArray -> value.joinToString(",", "[", "]") { canonicalArguments(it) }
            else -> value.toString()
        }
    }

    private fun stopped(call: AgentToolCall, code: String) = AgentToolResult(
        call.id, call.name, AgentToolError.content(code), error = true,
        summary = when (code) {
            "denied" -> "Denied  ${call.name}"
            "approval_changed" -> "Approval changed · ${call.name}"
            "outcome_unknown" -> "Outcome unknown · ${call.name}"
            "tool_failed" -> "Failed  ${call.name}"
            else -> "Stopped  ${call.name}"
        }.take(256).dropLastWhile { it.isHighSurrogate() },
    )

    private fun failed(call: AgentToolCall) = stopped(call, "tool_failed")

    private suspend fun boundResult(call: AgentToolCall, result: AgentToolResult,
                                    contentLimit: Int): AgentToolResult {
        val limit = minOf(contentLimit, MAX_TOOL_RESULT_BYTES)
        val content = result.content
        val summary = result.summary.take(256).dropLastWhile { it.isHighSurrogate() }
        if (content.toByteArray(Charsets.UTF_8).size <= limit) return result.copy(summary = summary)
        val notice = ToolPayload.notice(call, partial = true)
        val stored = try { storeToolResult(call, content) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        if (stored != null) {
            var excerpt = content.take(minOf(content.length, limit / 3))
                .dropLastWhile(Char::isHighSurrogate)
            while (excerpt.isNotEmpty()) {
                val candidate = JsonObject(notice + mapOf(
                    "truncated" to JsonPrimitive(true),
                    "output_id" to JsonPrimitive(stored),
                    "fetch_offset" to JsonPrimitive(0),
                    "fetch" to JsonPrimitive("read_tool_output"),
                    "original_bytes" to JsonPrimitive(content.toByteArray(Charsets.UTF_8).size),
                    "excerpt" to JsonPrimitive(excerpt),
                )).toString()
                if (candidate.toByteArray(Charsets.UTF_8).size <= limit) {
                    return result.copy(content = candidate, summary = summary)
                }
                excerpt = excerpt.dropLast(maxOf(1, excerpt.length / 2))
                    .dropLastWhile(Char::isHighSurrogate)
            }
        }
        var low = 0
        var high = minOf(content.length / 2, limit / 2)
        var retained = "{\"truncated\":true}"
        while (low <= high) {
            val size = (low + high) / 2
            val head = content.take(size).dropLastWhile(Char::isHighSurrogate)
            val tail = content.takeLast(size).dropWhile(Char::isLowSurrogate)
            val candidate = JsonObject(notice + mapOf(
                "truncated" to JsonPrimitive(true),
                "head" to JsonPrimitive(head),
                "tail" to JsonPrimitive(tail),
            )).toString()
            if (candidate.toByteArray(Charsets.UTF_8).size <= limit) {
                retained = candidate
                low = size + 1
            } else {
                high = size - 1
            }
        }
        return result.copy(content = retained, summary = summary)
    }

    private fun reportDeleteUndo(result: AgentToolResult, checkpointRecorded: Boolean): AgentToolResult {
        val content = runCatching { Json.parseToJsonElement(result.content) as? JsonObject }.getOrNull() ?: return result
        if ("undo_available" in content) return result
        val path = (content["path"] as? JsonPrimitive)?.content ?: return result
        val undoAvailable = checkpointRecorded && canUndoProjectDelete(path)
        return result.copy(content = JsonObject(content + ("undo_available" to JsonPrimitive(undoAvailable))).toString())
    }

    private fun recordProvenance(
        call: AgentToolCall,
        result: AgentToolResult,
        created: MutableSet<String>,
        createdDirectories: MutableSet<String>,
        movedExisting: MutableSet<String>,
    ) {
        if (call.name !in setOf("create_file", "create_directory", "download_file", "delete_path", "rename_path", "move_path")) return
        val value = try { Json.parseToJsonElement(result.content).jsonObject }
            catch (_: SerializationException) { return }
            catch (_: IllegalArgumentException) { return }
        fun field(name: String) = value[name]?.jsonPrimitive?.content
        val path = field("path") ?: return
        when (call.name) {
            "create_file" -> created += path
            "create_directory" -> {
                created += path
                createdDirectories += path
            }
            "download_file" -> if (field("created") == "true") created += path
            "delete_path" -> {
                created.removeAll { it == path || it.startsWith("$path/") }
                createdDirectories.removeAll { it == path || it.startsWith("$path/") }
                movedExisting.removeAll { it == path || it.startsWith("$path/") }
            }
            "rename_path", "move_path" -> {
                val source = field("source_path") ?: return
                val wasCreated = source in created
                fun relocate(paths: MutableSet<String>) {
                    val affected = paths.filter { it == source || it.startsWith("$source/") }
                    paths.removeAll(affected.toSet())
                    paths.addAll(affected.map { path + it.removePrefix(source) })
                }
                relocate(created)
                relocate(createdDirectories)
                relocate(movedExisting)
                if (!wasCreated) movedExisting += path
            }
        }
    }
}
