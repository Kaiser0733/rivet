package com.kaiser.rivet.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallJsonModelTest {
    private fun instance(): Any? = runCatching {
        val cls = Class.forName("com.kaiser.rivet.agent.ToolCallJson")
        cls.getField("INSTANCE").get(null)
    }.getOrNull()

    private fun invoke(instance: Any, name: String, vararg args: Any?): Any? {
        val method = instance.javaClass.declaredMethods.firstOrNull {
            it.name == name && it.parameterCount == args.size
        } ?: error("Missing method $name/${args.size} on ToolCallJson")
        method.isAccessible = true
        return method.invoke(instance, *args)
    }

    private fun get(obj: Any, name: String): Any? {
        val method = obj.javaClass.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 }
            ?: obj.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 }
            ?: error("Missing getter $name on ${obj.javaClass.name}")
        method.isAccessible = true
        return method.invoke(obj)
    }

    private fun repair(instance: Any, input: String): Pair<Boolean, String> {
        val result = invoke(instance, "repair", input)!!
        return if (result.javaClass.simpleName.contains("Repaired")) {
            true to (get(result, "getText") as String)
        } else {
            false to (get(result, "getReason") as String)
        }
    }

    private fun parsedObject(text: String): JsonObject =
        Json.parseToJsonElement(text).jsonObject

    @Test fun syntaxOnlyRepairsNeverInventValues() {
        val json = instance()
        assertNotNull("ToolCallJson model is missing", json)
        val valid = """{ "path" : "a.txt", "n" : 1 }"""
        assertEquals(true to valid, repair(json!!, valid))
        assertEquals(true to "{}", repair(json, "   "))
        assertEquals(true to """{"path":"a.txt"}""", repair(json, """{"path":"a.txt",}"""))
        assertEquals("""{"files":[{"path":"a"}]}""",
            repair(json, """{"files":[{"path":"a"},],}""").second)
        assertEquals("""{"path":"a.txt"}""", repair(json, """{"path":"a.txt"""").second)
        assertEquals("""{"files":[{"path":"a"}]}""", repair(json, """{"files":[{"path":"a"""").second)

        val rawControl = "{\"path\":\"a\\nb.txt\",\"content\":\"line1\nline2\tend\"}"
        val repaired = repair(json, rawControl)
        assertTrue(repaired.first)
        val obj = parsedObject(repaired.second)
        assertEquals("a\nb.txt", (obj["path"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("line1\nline2\tend", (obj["content"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse("raw control chars must be escaped", '\n' in repaired.second.replace("\\n", ""))
        assertTrue("\\n escape must appear", "\\n" in repaired.second)

        for (ambiguous in listOf(
            "not json", "[1,2]", """{"path":""", """{"path":"abc""", """{"a":1,,}""",
            """{"path":"a"} trailing""", """{"path":}""", """{"a": tru}""",
            """{"path":"a","}""", """{"path":"a"}}""", """{"a":1 "b":2}""",
        )) {
            val result = repair(json, ambiguous)
            assertFalse("must not invent values for $ambiguous", result.first)
            assertTrue("reason must be present for $ambiguous", result.second.isNotBlank())
        }
        val deep = "{\"a\":" + "[".repeat(40) + "1" + "]".repeat(40) + "}"
        assertFalse(repair(json, deep).first)
    }

    @Test fun schemaValidationDistinguishesRepairableAndInvalidCalls() {
        val json = instance()
        assertNotNull("ToolCallJson model is missing", json)
        val schema = Json.parseToJsonElement(
            """{"type":"object","properties":{"path":{"type":"string"},"offset":{"type":"integer","minimum":0}},"required":["path"],"additionalProperties":false}"""
        ).jsonObject
        fun check(arguments: String): Pair<Boolean, ToolCallJsonModelTest.Info> {
            val result = invoke(json!!, "check", AgentToolCall("c", "read_file", arguments), schema)!!
            return if (result.javaClass.simpleName.contains("Valid")) {
                true to Info(get(get(result, "getCall")!!, "getArguments") as String, null)
            } else {
                false to Info(get(get(result, "getCall")!!, "getArguments") as String,
                    get(result, "getDetail") as String)
            }
        }
        val ok = check("""{"path":"a.txt",}""")
        assertTrue(ok.first)
        assertEquals("""{"path":"a.txt"}""", ok.second.arguments)
        val valid = check("""{ "path" : "a.txt", "offset" : 3 }""")
        assertTrue(valid.first)
        assertEquals("""{ "path" : "a.txt", "offset" : 3 }""", valid.second.arguments)

        val missing = check("""{"offset":1}""")
        assertFalse(missing.first)
        assertTrue(missing.second.detail.orEmpty().contains("missing required argument 'path'"))
        assertEquals("""{"offset":1}""", missing.second.arguments)
        val wrongType = check("""{"path":"a","offset":"x"}""")
        assertFalse(wrongType.first)
        assertTrue(wrongType.second.detail.orEmpty().contains("must be integer"))
        val unknown = check("""{"path":"a","extra":1}""")
        assertFalse(unknown.first)
        assertTrue(unknown.second.detail.orEmpty().contains("unknown argument 'extra'"))
        val garbage = check("not json")
        assertFalse(garbage.first)
        assertTrue(garbage.second.detail.orEmpty().isNotBlank())
        assertTrue(garbage.second.arguments == "{}")
    }

    data class Info(val arguments: String, val detail: String?)
}
