package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.ActionDataEpochStore
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.EpochResource
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.SKILL_INVOCATION_KIND
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillCatalog
import com.kaiser.rivet.agent.SkillRootKind
import com.kaiser.rivet.agent.isHumanUserTurn
import com.kaiser.rivet.agent.renderForModel
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.agent.resourceDigest
import com.kaiser.rivet.agent.revision
import com.kaiser.rivet.agent.skillToolResult
import com.kaiser.rivet.plugin.PackChoice
import com.kaiser.rivet.plugin.PluginPackStore
import com.kaiser.rivet.plugin.PluginProject
import com.kaiser.rivet.plugin.validLocalId
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.resolvedContextWindowTokens
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// The worker may have a smaller window than its coordinator. Never crop a guide mid-sentence.
internal fun ProviderConfig.skillBudgetBytes(): Int = when (resolvedContextWindowTokens()) {
    in 1..4096 -> 768
    in 4097..8192 -> 2048
    else -> 8192
}

// A provider switch carries the conversation, not another model's signatures or reasoning.
internal fun List<AgentMessage>.replayFor(route: ComposerRoutePin): List<AgentMessage> {
    var foreign = false
    var projection: MutableList<AgentMessage>? = null
    forEachIndexed { index, row ->
        row.composerRoute?.let { foreign = it != route }
        if (foreign && row.role == AgentRole.Assistant && (row.transportState != null || row.reasoning != null)) {
            val copy = projection ?: toMutableList().also { projection = it }
            copy[index] = row.copy(transportState = null, reasoning = null)
        }
    }
    return projection ?: this
}

/** A pin can disqualify a later dispatch. It can never grant a read. */
internal class TaskResources(
    private val epochs: ActionDataEpochStore?,
    private val scope: String,
    private val route: ComposerRoutePin,
    private val lookup: suspend (String) -> Skill?,
    private val packs: PluginPackStore,
    private val project: PluginProject?,
    private val budget: Int,
    /** Raw discovery pass before user preferences, used to tell a disabled skill from a removed one. */
    private val rawLookup: suspend (String) -> Skill? = lookup,
) {
    sealed interface Restore {
        data object Ok : Restore
        data class Blocked(val message: String) : Restore
    }

    private val recipient = route.resourceDigest()
    private val pins = ConcurrentHashMap.newKeySet<EpochResource>()

    private suspend fun checked(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    suspend fun restore(
        history: List<AgentMessage> = emptyList(),
        maySwitch: suspend (ComposerRoutePin) -> Boolean = { false },
    ): Boolean = restoreOutcome(history, maySwitch) is Restore.Ok

    suspend fun restoreOutcome(
        history: List<AgentMessage> = emptyList(),
        maySwitch: suspend (ComposerRoutePin) -> Boolean = { false },
    ): Restore = try {
        restoreChecked(history, maySwitch)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Restore.Blocked("Rivet couldn't verify this chat's saved skills, plugins or connection. Nothing was sent.")
    }

    private suspend fun restoreChecked(
        history: List<AgentMessage>,
        maySwitch: suspend (ComposerRoutePin) -> Boolean,
    ): Restore {
        val store = epochs ?: return Restore.Ok
        val epoch = store.snapshot(scope)
        val saved = epoch.resources ?: return Restore.Ok
        val kept = mutableListOf<EpochResource>()
        val stale = mutableListOf<EpochResource>()
        var failure: String? = null
        for (pin in saved.resources) {
            if (pin.pack != null) {
                kept += pin
                continue
            }
            val skill = lookup(pin.name)
            when {
                skill == null -> {
                    if (rawLookup(pin.name) == null) {
                        // A skill removed from the app/project is a stale reference, not a send blocker.
                        stale += pin
                    } else {
                        kept += pin
                        failure = failure ?: "This chat used skill \"${pin.name}\", which is disabled. " +
                            "Re-enable it or start a new chat. Nothing was sent."
                    }
                }
                skill.revision() == pin.digest -> kept += pin
                skill.source?.kind == SkillRootKind.Bundled -> {
                    // Built-in skills ship with the app and may change across updates. The old pin
                    // must not brick an existing chat; drop it and let a future reload pin the new copy.
                    stale += pin
                }
                else -> {
                    kept += pin
                    failure = failure ?: "This chat used skill \"${pin.name}\" at a different version. " +
                        "Choose the skill again or start a new chat. Nothing was sent."
                }
            }
        }
        var active = epoch
        if (stale.isNotEmpty()) {
            val pruned = try {
                store.replaceResources(scope, epoch, saved.route, kept)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (pruned != null) active = pruned
        }
        pins.clear()
        pins.addAll(kept)
        failure?.let { return Restore.Blocked(it) }
        blockingReason()?.let { return Restore.Blocked(it) }
        val live = active.resources ?: return Restore.Ok
        if (live.route == recipient) return Restore.Ok
        // A failed send can follow the original prompt. Match the digest, not the last row.
        val previous = history.asReversed().asSequence()
            .filter { it.isHumanUserTurn }.mapNotNull { it.composerRoute }.distinct()
            .firstOrNull { it.resourceDigest() == saved.route }
            ?: store.lastRecipient(scope, saved.route)
            ?: return Restore.Blocked("This chat's model, provider or account changed. " +
                "Switch back to the original connection or start a new chat. Nothing was sent.")
        if (!maySwitch(previous)) return Restore.Blocked("This chat's model, provider or account changed. " +
            "Switch back to the original connection or start a new chat. Nothing was sent.")
        if (!store.moveRecipient(scope, active, route)) return Restore.Blocked(
            "This chat's model, provider or account changed. " +
                "Switch back to the original connection or start a new chat. Nothing was sent.")
        return Restore.Ok
    }

    private suspend fun blockingReason(): String? {
        for (pin in pins) {
            val ref = pin.pack ?: continue
            if (project == null || project.stamp != ref.scope) {
                return "This chat used a plugin from a different project. " +
                    "Reopen its folder or start a new chat. Nothing was sent."
            }
            if (!project.current()) {
                return "This chat's project access changed. Reopen the folder and try again. Nothing was sent."
            }
            val pack = try {
                withContext(Dispatchers.IO) { packs.resolve(ref) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return "This chat used a plugin that is disabled or missing. " +
                "Re-enable it or start a new chat. Nothing was sent."
            if (pack.digest != pin.digest) {
                return "This chat used plugin \"${pin.name}\" at a different version. " +
                    "Re-enable it or start a new chat. Nothing was sent."
            }
        }
        if (!current()) return "This chat's saved skills or plugins changed. " +
            "Choose them again or start a new chat. Nothing was sent."
        return null
    }

    suspend fun current(): Boolean = checked {
        pins.all { pin ->
            val ref = pin.pack
            if (ref == null) lookup(pin.name)?.revision() == pin.digest
            else project != null && project.stamp == ref.scope && project.current() &&
                withContext(Dispatchers.IO) { packs.resolve(ref).digest == pin.digest }
        }
    }

    private suspend fun pin(ref: EpochResource): Boolean = checked {
        val saved = epochs?.resources(scope, recipient, ref) ?: return@checked false
        pins.addAll(saved)
        current()
    }

    suspend fun retain(skill: Skill): Boolean = fits(skill) && pin(EpochResource(skill.name, skill.revision()))

    fun fits(skill: Skill) = skill.renderForModel().toByteArray().size <= budget

    suspend fun select(pick: PackChoice, workspace: String): AgentMessage? {
        require(project?.stamp == pick.ref.scope && project.current())
        val pack = withContext(Dispatchers.IO) { packs.resolve(pick.ref) }
        val event = if (pick.tool) {
            require(pack.manifest.tools.any { it.id == pick.id })
            null
        } else {
            val skill = requireNotNull(pack.skill(pick.id)).also { require(it.userInvocable) }
            val resources = pack.manifest.skills.single { it.id == pick.id }.resources
            val text = buildString {
                appendLine("Local pack: ${pick.label} · ${pick.ref.version}")
                if (resources.isNotEmpty()) {
                    appendLine("Reference IDs: ${resources.joinToString()}. Read with skill(name=resource:ID).")
                }
                append(skill.body)
            }
            require(text.toByteArray().size <= budget)
            InternalContext(kind = SKILL_INVOCATION_KIND, workspaceId = workspace,
                content = text, digest = InternalContext.digest(text)).event()
        }
        require(pin(EpochResource(pick.label, pick.ref.digest, pick.ref)))
        return event
    }

    // One selected body per worker or coordinator; retries reuse the recorded event.
    fun loader(loaded: Set<String>, pick: PackChoice? = null, limit: Int = budget):
            suspend (AgentToolCall, String) -> AgentToolResult {
        val chosen = loaded.toMutableSet()
        val oneAtATime = Mutex()
        suspend fun load(call: AgentToolCall, name: String): AgentToolResult {
            requireCurrentAction()
            fun unavailable() = AgentToolResult(call.id, call.name,
                """{"error":"skill_not_found","retryable":false,"required_action":"Skill unavailable. Continue without it."}""",
                error = true, summary = "Skill unavailable")
            if (name.startsWith("resource:")) {
                val id = name.removePrefix("resource:")
                if (pick == null || pick.tool || !validLocalId(id)) return unavailable()
                val text = withContext(Dispatchers.IO) { packs.resolve(pick.ref).reference(pick.id, id) }
                    ?: return unavailable()
                if (text.toByteArray().size > budget || !current()) return unavailable()
                requireCurrentAction()
                return AgentToolResult(call.id, call.name, text, summary = "Read reference $id")
            }
            if (pick != null && !pick.tool || chosen.isNotEmpty() && name !in chosen) return unavailable()
            val skill = lookup(name) ?: return unavailable()
            if (skill.modelInvocable && name !in chosen &&
                (skill.renderForModel().toByteArray().size > limit || !retain(skill))) return unavailable()
            requireCurrentAction()
            val catalog = SkillCatalog(listOf(skill), emptyList(), skill.revision())
            val result = skillToolResult(call, catalog, name, chosen)
            if (!result.error) chosen += name
            return result
        }
        return { call, name -> oneAtATime.withLock { load(call, name) } }
    }
}
