package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.ActionAuthority
import com.kaiser.rivet.agent.RunJournal
import com.kaiser.rivet.agent.ScopedActionReceipts
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentRunResult
import com.kaiser.rivet.agent.AgentStopReason
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.AgentToolLifecycleStage
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ProjectContext
import com.kaiser.rivet.agent.ProjectInstructionSet
import com.kaiser.rivet.agent.ProjectInstructions
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import com.kaiser.rivet.agent.TurnContext
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.RunContext
import com.kaiser.rivet.agent.RunMachine
import com.kaiser.rivet.agent.RunPauseReason
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.agent.SecretRedactor
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillCatalog
import com.kaiser.rivet.agent.SkillContext
import com.kaiser.rivet.agent.renderForModel
import com.kaiser.rivet.agent.revision
import com.kaiser.rivet.agent.ToolchainContext
import com.kaiser.rivet.agent.modelMessages
import com.kaiser.rivet.agent.isHumanUserTurn
import com.kaiser.rivet.browser.BrowserDrivingLease
import com.kaiser.rivet.browser.BrowserTools
import com.kaiser.rivet.chat.ContextPreparation
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.observeVision
import com.kaiser.rivet.chat.skillBudgetBytes
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelLimitLearningPolicy
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.RateWaitObserver
import com.kaiser.rivet.provider.awaitRetry
import com.kaiser.rivet.provider.providerTraffic
import com.kaiser.rivet.provider.rateWaitText
import com.kaiser.rivet.provider.recordFailure
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.provider.VisionSupport
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.metered
import com.kaiser.rivet.provider.nativePlan
import com.kaiser.rivet.provider.inActionScope
import com.kaiser.rivet.provider.withLimitLearning
import com.kaiser.rivet.runtime.RunCheckpointGate
import com.kaiser.rivet.runtime.ToolchainAvailability
import com.kaiser.rivet.workspace.WorkspacePath
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Shared run-level dependencies passed from `ChatViewModel` (or tests) into
 * `SubagentSupervisor` and `WorkerRunner`.
 */
internal class RunServices(
    val workspaceId: String,
    val runId: String,
    val parentSessionId: String?,
    val workerStore: WorkerSessionStore,
    val providerSource: ProviderRuntimeSource,
    val clientFactory: (ProviderConfig, String) -> ProviderClient,
    val approvals: AgentApprovalGate,
    val checkpointGate: RunCheckpointGate,
    val poolState: () -> SubagentPoolState = { SubagentPoolState() },
    val coordinatorConfig: () -> ProviderConfig? = { null },
    val browserTools: BrowserTools? = null,
    val browserLease: BrowserDrivingLease = BrowserDrivingLease(),
    val createExecutor: (Set<String>, ProviderConfig) -> AgentToolExecutor? = { _, _ -> null },
    val storeToolResult: suspend (String) -> String? = { null },
    val extraTools: List<AgentToolDefinition> = emptyList(),
    val customPrepareTool: (suspend (workerId: String, call: AgentToolCall) -> PreparedAgentTool?)? = null,
    val projectInstructions: ProjectInstructions? = null,
    val skills: () -> SkillCatalog? = { null },
    val namedSkill: (suspend (String) -> Skill?)? = null,
    val retainSkill: suspend (Skill) -> Boolean = { true },
    val toolchainAvailability: () -> ToolchainAvailability = { ToolchainAvailability() },
    val terminalStateLine: () -> String? = { null },
    val browserContextLine: () -> String? = { null },
    val promptChoice: UserPromptChoice = UserPromptChoice.Defaults,
    val customPromptRecipient: CustomWorkerRecipient? = null,
    val activityFor: (String) -> String = { tool ->
        when {
            tool.startsWith("browser_") -> "Using the browser…"
            tool == "spawn_process" || tool == "process_output" -> "Managing project processes…"
            tool in setOf("read_file", "list_directory", "search_files", "git_status", "git_diff") ->
                "Looking through the project…"
            tool == "run_command" -> "Running a project command…"
            else -> "Updating the project…"
        }
    },
    val readAutonomyMode: suspend () -> AutonomyMode = { AutonomyMode.Ask },
    val workspaceIsCurrent: suspend () -> Boolean = { true },
    val parentAuthorityIsLive: (() -> Boolean)? = null,
    val workerJournal: RunJournal? = null,
    val commandBlocker: suspend () -> String? = { null },
    val backgroundBlocker: suspend () -> String? = { null },
    val canStartPreview: () -> Boolean = { true },
    val isProjectLockBusy: () -> Boolean = { false },
    val secretValues: () -> List<String> = { emptyList() },
    val recordParentUsage: suspend (turnId: String, config: ProviderConfig, usage: AgentUsage?, request: AgentRequest) -> Unit =
        { _, _, _, _ -> },
    val recordSpend: suspend (config: ProviderConfig, usage: AgentUsage?, estimated: Boolean) -> Unit =
        { _, _, _ -> },
) {
    val routes = WorkerRoutes(this)
}

internal suspend fun RunServices.findSkill(name: String): Skill? {
    if (namedSkill != null) return namedSkill.invoke(name.lowercase())
    val all = skills()?.skills ?: return null
    return all.firstOrNull { it.name == name } ?: all.firstOrNull { it.name.equals(name, ignoreCase = true) }
}

internal suspend fun RunServices.customPromptCanUse(config: ProviderConfig): Boolean =
    promptChoice.mode != UserPromptMode.Custom || customPromptRecipient?.allows(config) == true

/**
 * Builds and runs a single worker's isolated `AgentLoop` and `ContextPreparation`,
 * and assembles its verified `ResultEnvelope` on completion, failure, pause, or stop.
 */
internal class WorkerRunner(
    private val services: RunServices,
    private val assignedRoute: ComposerRoutePin? = null,
) {
    suspend fun run(
        initialWorker: WorkerRecord,
        brief: WorkerBrief,
        config: ProviderConfig,
        apiKey: String,
        skill: Skill?,
        resuming: Boolean,
        coordinatorContext: CoroutineContext,
        pauseSignal: () -> RunPauseReason?,
        stoppedByUser: () -> Boolean,
        onActivity: () -> Unit = {},
        idleFailure: () -> String? = { null },
        onUpdate: suspend (WorkerRecord) -> Unit,
    ): WorkerRecord {
        var currentWorker = initialWorker
        val parentAuthority = services.parentAuthorityIsLive
        val route = assignedRoute ?: services.providerSource.composerRoutePin(config)
        if (route == null || !services.routes.current(config, route) ||
            !services.routes.verify(initialWorker, route, fresh = !resuming && assignedRoute == null, assignedSkill = skill)) {
            throw ProviderError.ProviderMessage(WORKER_ROUTE_CHANGED)
        }
        suspend fun sameSkill(): Boolean {
            val name = initialWorker.skill ?: return skill == null
            return skill != null && skill.modelInvocable && services.findSkill(name)?.revision() == skill.revision()
        }
        if (!sameSkill() || skill != null && (skill.renderForModel().toByteArray().size >
                config.skillBudgetBytes() || !services.retainSkill(skill))) {
            throw ProviderError.ProviderMessage("Assigned skill changed or unavailable. Choose it again.")
        }
        val receiptLog = try {
            val sessionId = currentWorker.parentSessionId
            val journal = services.workerJournal
            if (sessionId == null || journal == null) null else
                ScopedActionReceipts.open(journal, currentWorker.id, sessionId, resuming)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        // Stop is recorded before the supervisor can take the admission lock and cancel
        // this coroutine. Remember a denial by that exact owner decision, not a later tap.
        val deniedByStop = AtomicBoolean()
        val authority = ActionAuthority(
            ownerIsLive = {
                when {
                    parentAuthority?.invoke() == false || pauseSignal() != null -> false
                    stoppedByUser() -> { deniedByStop.set(true); false }
                    else -> true
                }
            },
            scopeIsLive = { services.workspaceIsCurrent() && services.routes.current(config, route) && sameSkill() },
            canDispatchEffects = !resuming || receiptLog?.ownsActionJournal == true,
            unavailableToolCode = { name ->
                if (name in FileScopeRegistry.SHELL_TOOLS) FileScopeRegistry.WORKER_SHELL_SCOPE_UNAVAILABLE
                else "unknown_tool"
            },
        )
        val choice = services.promptChoice
        if (choice.mode == UserPromptMode.Custom && (parentAuthority == null || !services.customPromptCanUse(config))) {
            throw ProviderError.ProviderMessage("Custom instructions were not sent to a different provider.")
        }
        if (choice.mode == UserPromptMode.Custom && SecretRedactor.redact(choice.text, services.secretValues()) != choice.text) {
            throw ProviderError.ProviderMessage("Remove keys or other credentials from the system prompt.")
        }
        val loadedSkills = setOfNotNull(skill?.name ?: initialWorker.skill)
        val executor = services.createExecutor(loadedSkills, config)
        val tools = buildList {
            if (services.browserTools != null) addAll(BrowserTools.definitions)
            if (executor != null) addAll(AgentToolExecutor.definitions.filterNot {
                it.name in AgentToolExecutor.phoneOnlyNames || it.name in setOf("present", "read_image", "read_video")
            })
            addAll(services.extraTools)
        }.filterNot {
            it.name == SubagentTools.SPAWN_TOOL || it.name == SubagentTools.AWAIT_TOOL ||
                it.name in FileScopeRegistry.SHELL_TOOLS
        }

        val client = services.clientFactory(config, apiKey)
        services.providerSource.observeVision(client, config)
        fun visionSupport() = (client as? OpenAiCompatibleClient)?.visionSupport(config.model)
            ?: VisionCapability.assess(config)
        val turnId = UUID.randomUUID().toString()
        val observedPaths = linkedMapOf(WorkspacePath.ROOT to true)
        var omittedObservedPaths = false
        var instructions: ProjectInstructionSet? = services.projectInstructions?.load(observedPaths)

        suspend fun contextEventsFor(messages: List<AgentMessage>): List<AgentMessage> {
            val projectEvents = if (services.projectInstructions != null && instructions != null) {
                ProjectContext.updates(messages, services.workspaceId, instructions!!)
            } else emptyList()
            val toolchainEvents = ToolchainContext.updates(
                messages,
                services.workspaceId,
                services.toolchainAvailability(),
            )
            val environment = TurnContext.environmentUpdate(messages, services.terminalStateLine(),
                withContext(coordinatorContext) { services.browserContextLine() }, services.workspaceId)
            return projectEvents + toolchainEvents + listOfNotNull(environment)
        }

        val loadedTranscript = if (resuming) {
            try {
                services.workerStore.loadTranscript(currentWorker.id)
            } catch (_: Exception) {
                null
            }
        } else null

        var resumeNote = if (loadedTranscript?.messages?.isNotEmpty() == true && receiptLog?.ownsActionJournal == true)
            RunContext.note(currentWorker.toWorkerRun().record, services.secretValues()) else null
        var activeSummary = loadedTranscript?.summary ?: currentWorker.summary
        val composed = PromptComposition.build(config, workspace = true, tools = tools, choice = choice)
        val meteredClient = client.metered { usage, estimated -> services.recordSpend(config, usage, estimated) }
        val metered = meteredClient.inActionScope(authority)
        val context = ContextPreparation(
            store = services.workerStore,
            sessionId = currentWorker.id,
            client = metered,
            config = config,
            turnId = "worker-${currentWorker.id}-$turnId",
            initialSummary = activeSummary,
            workspaceId = services.workspaceId,
            currentRequest = brief.job,
            redactions = services.secretValues(),
        ) { messages, _ ->
            AgentRequest(
                model = config.model,
                messages = modelMessages(messages.map { event ->
                    // Old worker transcript rows are never native composer turns. They are
                    // attributed only for projection; their durable bytes don't change.
                    if (event.isHumanUserTurn) event.copy(provenance = MessageProvenance.Delegated) else event
                }, services.workspaceId, enforceWorkspace = true, freezeSentPrefix = true) + listOfNotNull(resumeNote),
                system = composed.system,
                reasoning = config.reasoning,
                tools = composed.tools,
                replayReasoning = config.model !in config.reasoningReplayBlocked,
                localWirePrepared = composed.localWirePrepared,
                localExactPrompt = composed.localExactPrompt,
            )
        }

        val durable = mutableListOf<AgentMessage>()
        if (loadedTranscript != null && loadedTranscript.messages.isNotEmpty()) {
            durable.addAll(loadedTranscript.messages)
            durable.addAll(contextEventsFor(durable))
        } else {
            durable.addAll(contextEventsFor(emptyList()))
            if (skill != null) {
                durable += SkillContext.invocation(skill, services.workspaceId)
            }
            val renderedBrief = brief.render(resolvedSkillBody = null)
            durable += TurnContext.delegatedTask(renderedBrief, services.workspaceId)
        }

        suspend fun publishUpdate(transform: (WorkerRecord) -> WorkerRecord) {
            onActivity()
            currentWorker = transform(currentWorker)
            services.workerStore.saveWorker(currentWorker)
            onUpdate(currentWorker)
        }

        try {
            services.workerStore.saveMessages(currentWorker.id, durable, interrupted = true)
            publishUpdate { it.copy(activity = "Working on it…", updatedAt = System.currentTimeMillis()) }

            suspend fun persistLearning(learning: com.kaiser.rivet.provider.ModelLimitLearning) {
                runCatching {
                    services.providerSource.updateLimits(config.id) { current ->
                        current.withLimitLearning(config.model, learning)
                    }
                }
            }
            val loop = AgentLoop(
                actionAuthority = authority,
                retryEmptyResponse = !config.nativePlan,
                resumeReceipts = receiptLog?.attempts.orEmpty(),
                journalTool = { key, receipt ->
                    if (parentAuthority != null) checkNotNull(receiptLog).write(key, receipt)
                },
                secretValues = services.secretValues(),
                advisoryRepeatReminders = choice.mode == UserPromptMode.Defaults,
                requestModel = { messages, _, onText ->
                    val request = context.requestFor(messages)
                    val response = try {
                        metered.streamAgent(
                            request = request,
                            onReasoning = { onActivity() },
                            onDelta = { delta -> onActivity(); onText(delta) },
                        )
                    } catch (e: ProviderError) {
                        providerTraffic.recordFailure(config, request, e)
                        throw e
                    }
                    resumeNote = null
                    try {
                        services.workerStore.recordUsage(
                            sessionId = currentWorker.id,
                            turnId = turnId,
                            providerId = config.id,
                            model = config.model,
                            usage = response.usage,
                            requestMessages = request.messages,
                            system = request.system,
                            tools = request.tools,
                            endpoint = config.baseUrl,
                            providerType = config.type,
                            reasoning = request.reasoning,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    try {
                        services.recordParentUsage(
                            "worker-${currentWorker.id}-$turnId",
                            config,
                            response.usage,
                            request,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    response.usage?.inputTokens?.let { observed ->
                        context.observeReportedUsage(
                            com.kaiser.rivet.agent.ContextBudget.estimateRequestTokens(request), observed)
                        ModelLimitLearningPolicy.observeUsage(config, config.model, observed)
                            ?.let { persistLearning(it) }
                    }
                    response
                },
                prepareTool = { call ->
                    if (call.name in FileScopeRegistry.SHELL_TOOLS) {
                        return@AgentLoop PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                            val code = FileScopeRegistry.WORKER_SHELL_SCOPE_UNAVAILABLE
                            AgentToolResult(call.id, call.name, AgentToolError.content(code),
                                error = true, summary = "Worker shell write scope unavailable")
                        }
                    }
                    // Structural depth-1 enforcement: workers can never call spawn_subagent or await_subagents.
                    if (call.name == SubagentTools.SPAWN_TOOL || call.name == SubagentTools.AWAIT_TOOL ||
                        call.name in AgentToolExecutor.phoneOnlyNames) {
                        PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                            AgentToolResult(
                                call.id,
                                call.name,
                                AgentToolError.content("unknown_tool"),
                                error = true,
                                summary = "Failed  ${call.name}",
                            )
                        }
                    } else {
                        val basePrepared = prepareBrowser(call, currentWorker.id, ::visionSupport, coordinatorContext)
                            ?: services.customPrepareTool?.invoke(currentWorker.id, call)
                            ?: executor?.prepare(call)
                            ?: PreparedAgentTool(
                                call,
                                null,
                                effect = AgentToolEffect.ReadOnly,
                            ) {
                                AgentToolResult(
                                    call.id,
                                    call.name,
                                    AgentToolError.content("unknown_tool"),
                                    error = true,
                                    summary = "Failed  ${call.name}",
                                )
                            }

                        // A worker write outside its scope (or with no scope at all) is
                        // refused here, before the loop can build a user approval card.
                        val scopeRefusal = if (basePrepared.effect.changesWorkspace) {
                            services.checkpointGate.scopeBlocker(currentWorker.id, call)
                        } else null
                        if (scopeRefusal != null) {
                            return@AgentLoop PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                                AgentToolResult(
                                    call.id,
                                    call.name,
                                    AgentToolError.content(scopeRefusal),
                                    error = true,
                                    summary = AgentToolError.action(scopeRefusal) ?: "Write refused",
                                )
                            }
                        }

                        val project = services.projectInstructions
                        if (project == null) basePrepared else basePrepared.withExecute {
                            basePrepared.execute().also { result ->
                                if (!result.error) {
                                    omittedObservedPaths = ProjectInstructions.observe(observedPaths, project.targets(call)) ||
                                        omittedObservedPaths
                                }
                            }
                        }
                    }
                },
                requestApproval = { request ->
                    publishUpdate {
                        it.copy(
                            activity = WorkerRecord.WAITING_FOR_APPROVAL,
                            waitingReason = WorkerRecord.WAITING_FOR_APPROVAL,
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                    try {
                        services.approvals.await(
                            request = request.copy(requester = "Subagent · ${currentWorker.job}",
                                sessionId = currentWorker.parentSessionId),
                            owner = currentWorker.id,
                        )
                    } finally {
                        withContext(NonCancellable) {
                            publishUpdate {
                                it.copy(
                                    activity = services.activityFor(request.call.name),
                                    waitingReason = null,
                                    updatedAt = System.currentTimeMillis(),
                                )
                            }
                        }
                    }
                },
                describeDestructive = { req -> executor?.describeDestructive(req) ?: req },
                workspaceIsCurrent = authority::isLive,
                mutationBlocker = { call ->
                    when (call.name) {
                        "run_command" -> services.commandBlocker()
                        "start_preview" -> if (services.canStartPreview()) null else "process_limit"
                        "spawn_process" -> services.backgroundBlocker()
                        else -> null
                    }
                },
                beforeMutation = { call ->
                    services.checkpointGate.beforeMutation(currentWorker.id, call)
                },
                afterMutation = { call, result ->
                    services.checkpointGate.afterMutation(currentWorker.id, call, result)
                },
                degradeCheckpoint = { services.checkpointGate.degradeUndo() },
                canUndoProjectDelete = services.checkpointGate::canUndoDelete,
                onContextLimitObserved = { error, estimate ->
                    ModelLimitLearningPolicy.observeContext(
                        config, config.model, error, estimate,
                    )?.let { learned ->
                        context.learnedPromptCap = learned.promptCap
                        persistLearning(learned.learning)
                    }
                },
                onOutputLimitObserved = { error ->
                    ModelLimitLearningPolicy.observeOutput(config, config.model, error)
                        ?.let { persistLearning(it.learning) }
                },
                applyOutputLimit = { cap -> context.outputLimitOverride = cap },
                waitBeforeRetry = { error, delayMs ->
                    if (error is ProviderError.RateLimited || error is ProviderError.ResourceExhausted ||
                        error is ProviderError.Server) {
                        providerTraffic.awaitRetry(config, error, delayMs)
                    } else {
                        delay(delayMs)
                    }
                },
                storeToolResult = { _, content -> services.storeToolResult(content) },
                compactContext = { candidate, force ->
                    val compacted = context.prepare(candidate, force)
                    if (compacted != candidate) {
                        durable.clear()
                        durable.addAll(compacted)
                        activeSummary = context.summary
                    }
                    compacted
                },
                contextFootprint = { candidate -> context.footprint(candidate) },
                contextUpdates = { candidate ->
                    if (services.projectInstructions != null) {
                        instructions = services.projectInstructions.load(observedPaths, omittedObservedPaths)
                    }
                    contextEventsFor(candidate)
                },
            )

            val workerTurn = com.kaiser.rivet.runtime.TurnRunContext(currentWorker.parentSessionId, currentWorker.workspaceId)
            workerTurn.shell = null
            var waitLabel: String? = null
            val waitObserver = RateWaitObserver { error, remaining ->
                if (remaining <= 0L) {
                    val previous = waitLabel
                    waitLabel = null
                    if (previous != null && currentWorker.state == RunPhase.Running &&
                        currentWorker.activity == previous) {
                        publishUpdate { it.copy(activity = "Working on it…", updatedAt = System.currentTimeMillis()) }
                    }
                } else {
                    val label = rateWaitText(error, remaining)
                    if (waitLabel != label) {
                        waitLabel = label
                        if (currentWorker.state == RunPhase.Running) {
                            publishUpdate { it.copy(activity = label, updatedAt = System.currentTimeMillis()) }
                        }
                    }
                }
            }
            val runResult = withContext(workerTurn + waitObserver) {
                loop.run(
                    initial = durable.toList(),
                    tools = composed.tools,
                    currentAutonomyMode = services.readAutonomyMode,
                    onToolLifecycle = { event ->
                        if (event.stage == AgentToolLifecycleStage.AwaitingApproval) {
                            // Activity is already updated inside requestApproval.
                        }
                    },
                    onMessage = { message ->
                        services.browserTools?.noteTurnResults(message.toolResults)
                        val candidate = durable + message
                        services.workerStore.saveMessages(currentWorker.id, candidate, interrupted = true)
                        durable += message
                        val nextActivity = message.toolCalls.firstOrNull()?.let { call ->
                            services.activityFor(call.name)
                        } ?: if (message.role == AgentRole.Tool) "Working on it…" else currentWorker.activity
    
                        var updatedRun = currentWorker.toWorkerRun().record
                        if (message.role == AgentRole.Tool && message.toolResults.any { !it.error }) {
                            val stepSummary = message.toolResults.filterNot { it.error }
                                .joinToString("; ") { "${it.name}: ${it.summary.ifBlank { "done" }}" }
                            updatedRun = RunMachine.step(updatedRun, stepSummary)
                        }
                        publishUpdate {
                            it.withWorkerRun(WorkerRun(updatedRun, it.waitingReason))
                                .copy(activity = nextActivity, updatedAt = System.currentTimeMillis())
                        }
                    },
                )
            }

            services.workerStore.saveMessages(
                currentWorker.id,
                runResult.messages,
                interrupted = runResult.stopReason != AgentStopReason.Completed,
            )
            // The loop reports a closed fence as WorkspaceChanged. Only a Stop observed at
            // this fence before any model response or tool call is an owner cancellation.
            if (runResult.stopReason == AgentStopReason.WorkspaceChanged && deniedByStop.get() &&
                runResult.modelIterations == 0 && runResult.toolCalls == 0) {
                return withContext(NonCancellable) {
                    finalizeCancelled(currentWorker, runResult.messages, pauseReason = null,
                        stoppedByUser = true, onUpdate = onUpdate)
                }
            }
            return finalizeFromResult(currentWorker, runResult, onUpdate)
        } catch (e: CancellationException) {
            return withContext(NonCancellable) {
                val failure = idleFailure() ?: "This worker stopped before returning a result."
                    .takeIf { pauseSignal() == null && !stoppedByUser() }
                if (failure != null) return@withContext finalizeFailed(
                    currentWorker, durable, "worker_lost", failure, onUpdate,
                )
                finalizeCancelled(
                    worker = currentWorker,
                    messages = durable,
                    pauseReason = pauseSignal(),
                    stoppedByUser = stoppedByUser(),
                    onUpdate = onUpdate,
                )
            }
        } catch (e: Throwable) {
            return withContext(NonCancellable) {
                val errorMsg = when (e) {
                    is ProviderError -> e.message ?: "The worker model request failed."
                    else -> e.message ?: "The worker stopped unexpectedly."
                }
                finalizeFailed(
                    worker = currentWorker,
                    messages = durable,
                    stopReason = "provider_error",
                    error = errorMsg,
                    onUpdate = onUpdate,
                )
            }
        } finally {
            services.approvals.cancel(initialWorker.id)
        }
    }

    private suspend fun prepareBrowser(
        call: AgentToolCall,
        workerId: String,
        visionSupport: () -> VisionSupport,
        coordinatorContext: CoroutineContext,
    ): PreparedAgentTool? {
        val browser = services.browserTools ?: return null
        if (call.name !in BrowserTools.NAMES) return null
        return withContext(coordinatorContext) {
            browser.prepare(call, workerId, services.browserLease, visionSupport)
        }?.let { prepared ->
            prepared.withExecute { withContext(coordinatorContext) { prepared.execute() } }
        }
    }

    private suspend fun finalizeFromResult(
        worker: WorkerRecord,
        result: AgentRunResult,
        onUpdate: suspend (WorkerRecord) -> Unit,
    ): WorkerRecord {
        val finalText = result.messages.lastOrNull {
            it.role == AgentRole.Assistant && it.toolCalls.isEmpty()
        }?.text.orEmpty()
        val claim = WorkerResultParser.parse(finalText)
        val attribution = services.checkpointGate.writerAttribution(worker.id)
        val completed = result.stopReason == AgentStopReason.Completed
        val finalRun = if (completed) {
            worker.toWorkerRun().finish(RunPhase.Done)
        } else {
            val err = result.failureCode ?: result.stopReason.name.lowercase()
            worker.toWorkerRun().finish(RunPhase.Failed, failure = err)
        }
        val errorLine = finalRun.record.failure
        val envelope = ResultEnvelope.build(
            workerId = worker.id,
            state = finalRun.record.phase,
            claim = claim,
            stopReason = result.stopReason.name.lowercase(),
            error = errorLine,
            files = attribution.files,
            outOfScopeChanges = attribution.outOfScopeChanges,
            diff = attribution.diff,
        )
        val summaryLine = if (completed) {
            claim.summary.ifBlank { "Completed ${worker.job}" }
        } else {
            errorLine ?: claim.summary.ifBlank { "Failed ${worker.job}" }
        }
        val updated = worker.withWorkerRun(finalRun).copy(
            activity = null,
            waitingReason = null,
            summary = summaryLine,
            envelope = envelope,
            error = errorLine,
            interrupted = !completed,
            updatedAt = System.currentTimeMillis(),
        )
        services.workerStore.saveWorker(updated)
        onUpdate(updated)
        return updated
    }

    private suspend fun finalizeCancelled(
        worker: WorkerRecord,
        messages: List<AgentMessage>,
        pauseReason: RunPauseReason?,
        stoppedByUser: Boolean,
        onUpdate: suspend (WorkerRecord) -> Unit,
    ): WorkerRecord {
        val finalText = messages.lastOrNull {
            it.role == AgentRole.Assistant && it.toolCalls.isEmpty()
        }?.text.orEmpty()
        val claim = WorkerResultParser.parse(finalText)
        val attribution = services.checkpointGate.writerAttribution(worker.id)

        val nextWorkerRun = if (pauseReason != null && !stoppedByUser) {
            worker.toWorkerRun().pause(pauseReason)
        } else {
            worker.toWorkerRun().finish(RunPhase.Stopped)
        }
        val phase = nextWorkerRun.record.phase
        val stopReasonWire = if (phase == RunPhase.Paused) {
            pauseReason?.name?.lowercase(Locale.ROOT) ?: "paused"
        } else {
            "stopped"
        }
        val envelope = ResultEnvelope.build(
            workerId = worker.id,
            state = phase,
            claim = claim,
            stopReason = stopReasonWire,
            error = null,
            files = attribution.files,
            outOfScopeChanges = attribution.outOfScopeChanges,
            diff = attribution.diff,
        )
        val summaryLine = claim.summary.ifBlank {
            if (phase == RunPhase.Paused) "Paused (${pauseReason?.plain ?: "paused"})"
            else "Stopped"
        }
        val updated = worker.withWorkerRun(nextWorkerRun).copy(
            activity = null,
            waitingReason = if (phase == RunPhase.Paused) pauseReason?.plain else null,
            summary = summaryLine,
            envelope = envelope,
            interrupted = true,
            updatedAt = System.currentTimeMillis(),
        )
        services.workerStore.saveWorker(updated)
        onUpdate(updated)
        return updated
    }

    private suspend fun finalizeFailed(
        worker: WorkerRecord,
        messages: List<AgentMessage>,
        stopReason: String,
        error: String,
        onUpdate: suspend (WorkerRecord) -> Unit,
    ): WorkerRecord {
        val finalText = messages.lastOrNull {
            it.role == AgentRole.Assistant && it.toolCalls.isEmpty()
        }?.text.orEmpty()
        val claim = WorkerResultParser.parse(finalText)
        val attribution = services.checkpointGate.writerAttribution(worker.id)
        val failedRun = worker.toWorkerRun().finish(RunPhase.Failed, failure = error)
        val envelope = ResultEnvelope.build(
            workerId = worker.id,
            state = RunPhase.Failed,
            claim = claim,
            stopReason = stopReason,
            error = error,
            files = attribution.files,
            outOfScopeChanges = attribution.outOfScopeChanges,
            diff = attribution.diff,
        )
        val updated = worker.withWorkerRun(failedRun).copy(
            activity = null,
            waitingReason = null,
            summary = error,
            envelope = envelope,
            error = error,
            interrupted = true,
            updatedAt = System.currentTimeMillis(),
        )
        services.workerStore.saveWorker(updated)
        onUpdate(updated)
        return updated
    }

    companion object {
    }
}
