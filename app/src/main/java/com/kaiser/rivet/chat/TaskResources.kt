package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.ActionDataEpochStore
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.EpochResource
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.SKILL_INVOCATION_KIND
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillCatalog
import com.kaiser.rivet.agent.SkillContext
import com.kaiser.rivet.agent.renderForModel
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.agent.revision
import com.kaiser.rivet.agent.skillToolResult
import com.kaiser.rivet.plugin.PackChoice
import com.kaiser.rivet.plugin.PluginPackStore
import com.kaiser.rivet.plugin.PluginProject
import com.kaiser.rivet.plugin.validLocalId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** A pin can disqualify a later dispatch. It can never grant a read. */
internal class TaskResources(
    private val epochs: ActionDataEpochStore?,
    private val scope: String,
    route: ComposerRoutePin,
    private val lookup: suspend (String) -> Skill?,
    private val packs: PluginPackStore,
    private val project: PluginProject?,
    private val budget: Int,
) {
    private val recipient = InternalContext.digest(Json.encodeToString(ComposerRoutePin.serializer(), route))
    private val pins = ConcurrentHashMap.newKeySet<EpochResource>()

    private suspend fun checked(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    suspend fun restore(): Boolean = checked {
        if (epochs == null) return@checked true
        val prior = epochs.resources(scope, recipient) ?: return@checked false
        pins.addAll(prior)
        current()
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
    fun loader(loaded: Set<String>, pick: PackChoice? = null): suspend (AgentToolCall, String) -> AgentToolResult {
        val chosen = ConcurrentHashMap.newKeySet<String>().apply { addAll(loaded) }
        return load@{ call, name ->
            requireCurrentAction()
            fun unavailable() = AgentToolResult(call.id, call.name,
                """{"error":"skill_not_found","retryable":false,"required_action":"Skill unavailable. Continue without it."}""",
                error = true, summary = "Skill unavailable")
            if (name.startsWith("resource:")) {
                val id = name.removePrefix("resource:")
                if (pick == null || pick.tool || !validLocalId(id)) return@load unavailable()
                val text = withContext(Dispatchers.IO) { packs.resolve(pick.ref).reference(pick.id, id) }
                    ?: return@load unavailable()
                if (text.toByteArray().size > budget || !current()) return@load unavailable()
                requireCurrentAction()
                return@load AgentToolResult(call.id, call.name, text, summary = "Read reference $id")
            }
            if (pick != null && !pick.tool || chosen.isNotEmpty() && name !in chosen) return@load unavailable()
            val skill = lookup(name) ?: return@load unavailable()
            if (skill.modelInvocable && name !in chosen && !retain(skill)) return@load unavailable()
            requireCurrentAction()
            val catalog = SkillCatalog(listOf(skill), emptyList(), skill.revision())
            val result = skillToolResult(call, catalog, name, chosen)
            if (!result.error) chosen += name
            result
        }
    }

    companion object {
        const val RESELECT = "A skill, plugin or model changed. Open a new chat and choose it again. Your history is still here."
    }
}
