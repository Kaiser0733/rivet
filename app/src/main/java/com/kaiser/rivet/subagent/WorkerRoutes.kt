package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.revision
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.withChatModel
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

internal const val WORKER_ROUTE_CHANGED =
    "Rivet couldn't confirm the original worker model, connection or skill. Check Settings and start a new assignment."

/** The user may select a different worker provider, but may not silently retarget an assigned job. */
internal class WorkerRoutes(private val services: RunServices) {
    private val source = services.providerSource
    private val parent = services.coordinatorConfig()
    private val parentPin = parent?.let(source::composerRoutePin)
    private val transient = ConcurrentHashMap<String, String>()

    private fun activeModel(configId: String, model: String): PoolEntry? {
        val pool = services.poolState()
        val active = if (pool.allowAgentChoice) pool.entries else listOfNotNull(pool.fixed)
        return active.firstOrNull {
            it.configId == configId && it.model == model && !it.recipientUnavailable && !it.catalogMissing
        }
    }

    // A catalog entry can select a model other than the provider's current default.
    fun matchesLoaded(entry: ResolvedPoolEntry, loaded: ProviderConfig): Boolean {
        val pin = entry.assignedRoute ?: return false
        if (!PromptComposition.sameProvider(entry.config, loaded)) return false
        val live = SubagentPool.resolveConfig(entry.entry, loaded) ?: return false
        return entry.entry.recipient?.let { source.confirmsWorker(live, it) } != false &&
            source.composerRoutePin(live) == pin
    }

    suspend fun current(config: ProviderConfig, pin: ComposerRoutePin): Boolean {
        if (config.id != pin.providerId || config.model != pin.modelId) return false
        val configs = source.configs()
        if (parent != null) {
            val owner = configs.singleOrNull { it.id == parent.id }?.withChatModel(parent.model) ?: return false
            if (parentPin == null || source.composerRoutePin(owner) != parentPin) return false
        }
        val provider = configs.singleOrNull { it.id == config.id } ?: return false
        val allowed = if (parent == null) PoolEntry(config.id, config.model)
            else activeModel(config.id, config.model) ?: return false
        val live = SubagentPool.resolveConfig(allowed, provider) ?: return false
        return allowed.recipient?.let { source.confirmsWorker(live, it) } != false &&
            PromptComposition.sameProvider(config, live) &&
            source.composerRoutePin(live) == pin && services.customPromptCanUse(config)
    }

    private fun digest(worker: WorkerRecord, pin: ComposerRoutePin, revision: String?): String = InternalContext.digest(
        buildJsonArray {
            add("rivet-worker-route/v1")
            add(worker.id)
            add(worker.runId)
            add(worker.parentSessionId)
            add(worker.workspaceId)
            add(services.promptChoice.revision())
            if (revision != null) {
                add(worker.skill)
                add(revision)
            }
            listOf(parentPin, pin).forEach {
                add(it?.providerId)
                add(it?.modelId)
                add(it?.transportFingerprint)
            }
        }.toString(),
    )

    suspend fun verify(worker: WorkerRecord, pin: ComposerRoutePin, fresh: Boolean = false,
                       assignedSkill: Skill? = null): Boolean {
        if (worker.parentSessionId != services.parentSessionId || worker.workspaceId != services.workspaceId ||
            worker.runId != services.runId || worker.configId != pin.providerId || worker.model != pin.modelId) return false
        val revision = worker.skill?.let { name ->
            val current = services.findSkill(name)?.takeIf { it.modelInvocable } ?: return false
            if (fresh && assignedSkill?.revision() != current.revision()) return false
            current.revision()
        }
        val expected = digest(worker, pin, revision)
        val journal = services.workerJournal
        if (journal == null) {
            // Without durable storage an assignment cannot survive this supervisor.
            if (services.parentAuthorityIsLive != null) return false
            if (fresh) transient.putIfAbsent(worker.id, expected)
            return transient[worker.id] == expected
        }
        return try {
            journal.verifyWorkerRoute(worker.id, expected, fresh)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}
