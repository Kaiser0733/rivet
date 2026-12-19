package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.UserPromptChoice
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSchemaCacheJiTTest {
    @Test fun wireSchemasOmitRedundantEmptyRequiredArraysAndKeepRealRequirements() {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val composed = PromptComposition.build(config, true, AgentToolExecutor.definitions, UserPromptChoice.Defaults)
        val wireTools = composed.tools
        for (tool in wireTools) {
            val parameters = tool.parameters
            val required = parameters["required"]
            if (required != null) {
                assertTrue("${tool.name} has an empty required array", (required as JsonArray).isNotEmpty())
            }
        }
        val noArgs = wireTools.single { it.name == "list_processes" }
        assertNull("no-argument tool must not carry required: []", noArgs.parameters["required"])
        val readFile = wireTools.single { it.name == "read_file" }
        assertNotNull("real required fields must stay", readFile.parameters["required"])
        val rawSchemas = AgentToolExecutor.definitions.joinToString { it.parameters.toString() }
        assertFalse("Tool definitions must not seed required: []", rawSchemas.contains("\"required\":[]"))
    }

    @Test fun invalidArgumentsErrorStillReportsNoRequiredArgumentsWhenRequiredIsAbsent() {
        val tool = AgentToolDefinition("list_processes", "List", JSON_SCHEMA_WITHOUT_REQUIRED)
        val error = buildJsonObject {
            put("error", JsonPrimitive("invalid_arguments"))
        }
        val result = AgentToolResult("call", "list_processes", error.toString(), error = true, summary = "Bad args")
        val updated = AgentToolError.withExpectedArguments(result, error, tool)
        assertTrue(updated.content.contains("No arguments are required."))
        val legacyRequired = tool.copy(parameters = JsonObject(
            mapOf("type" to JsonPrimitive("object"), "properties" to JsonObject(emptyMap()),
                "required" to JsonArray(emptyList()))))
        assertTrue(AgentToolError.withExpectedArguments(result, error, legacyRequired)
            .content.contains("No arguments are required."))
    }

    private val JSON_SCHEMA_WITHOUT_REQUIRED = JsonObject(
        mapOf("type" to JsonPrimitive("object"), "properties" to JsonObject(emptyMap())),
    )
}
