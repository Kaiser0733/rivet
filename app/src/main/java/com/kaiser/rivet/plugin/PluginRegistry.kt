package com.kaiser.rivet.plugin

import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentWorkspaceEntry
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.requireCurrentAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class PackRef(
    val packId: String,
    val version: String,
    val digest: String,
    val scope: String,
    val generation: String,
)

@Serializable
internal data class PackChoice(val ref: PackRef, val id: String, val tool: Boolean) {
    val label get() = "${ref.packId} / $id"
}

internal class PluginProject(
    val stamp: String,
    val name: String,
    val current: suspend () -> Boolean,
    val list: suspend (Int) -> List<AgentWorkspaceEntry>,
)

internal class PluginRegistry(private val store: PluginPackStore, private val project: PluginProject) {
    private suspend fun check(ref: PackRef): CheckedPack {
        requireCurrentAction()
        checkPack(ref.scope == project.stamp && project.current(), "Wrong project or project access changed.")
        return store.resolve(ref)
    }

    suspend fun read(choice: PackChoice): String = withContext(Dispatchers.IO) {
        val pack = check(choice.ref)
        val tool = pack.manifest.tools.singleOrNull { choice.tool && it.id == choice.id }
            ?: throw PackProblem("Select a project read.")
        val output = tool.steps.map { step ->
            check(choice.ref)
            when (step) {
                is PackRead.TopLevel -> {
                    val names = project.list(step.limit).take(step.limit).map { it.path }
                    val allowed = ProjectOverview.preview(tool, names, emptySet()).names
                    buildJsonObject { put("top_level", JsonArray(allowed.map(::JsonPrimitive))) }
                }
                is PackRead.Summary -> {
                    val files = project.list(32).take(32).filterNot { it.directory }.map { it.path }
                    val marker = when (step.projection) {
                        Projection.Android -> files.firstOrNull { it == "build.gradle" || it == "build.gradle.kts" }
                        Projection.Node -> files.firstOrNull { it == "package.json" }
                    }
                    buildJsonObject {
                        put("projection", step.projection.id)
                        put("build_file", marker ?: "not seen in first 32 entries")
                    }
                }
            }
        }
        val result = buildJsonObject { put("reads", JsonArray(output)) }.toString()
        checkPack(result.toByteArray().size <= 2048, "Project overview too large.")
        check(choice.ref)
        result
    }

    fun prepare(call: AgentToolCall, choice: PackChoice) = PreparedAgentTool(
        call, null, resultContentLimitBytes = 2048, effect = AgentToolEffect.ReadOnly,
    ) {
        try {
            checkPack(call.name == TOOL && Json.parseToJsonElement(call.arguments) == JsonObject(emptyMap()),
                "This project read takes no arguments.")
            AgentToolResult(call.id, call.name, read(choice), summary = "Read project overview")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (revoked: ActionNoLongerAuthorized) {
            throw revoked
        } catch (problem: PackProblem) {
            AgentToolResult(call.id, call.name, problem.message ?: "Plugin unavailable.", error = true)
        } catch (_: Exception) {
            // Provider and parse errors can include file paths or input text.
            AgentToolResult(call.id, call.name, "Project read unavailable.", error = true)
        }
    }

    companion object {
        const val TOOL = "plugin_read"
        val definition = AgentToolDefinition(TOOL, "Run the user's selected project overview. Read only.",
            buildJsonObject {
                put("type", "object")
                put("properties", JsonObject(emptyMap()))
                put("additionalProperties", false)
            })
    }
}
