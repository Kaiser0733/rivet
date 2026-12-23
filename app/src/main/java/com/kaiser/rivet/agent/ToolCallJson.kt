package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.jsonNestingWithinLimit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Deterministic, syntax-only repair of model tool arguments and validation against
 * the tool's declared JSON schema. Values are never invented or guessed.
 */
internal object ToolCallJson {
    const val MAX_DEPTH = 32
    private const val MAX_RECEIVED_CHARS = 1024
    private val strict = Json {
        isLenient = false
        allowTrailingComma = false
        allowComments = false
        ignoreUnknownKeys = false
    }
    private val integerToken = Regex("-?(?:0|[1-9][0-9]*)")
    private val numberToken = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    sealed interface Repair {
        data class Repaired(val text: String) : Repair
        data class Failed(val reason: String) : Repair
    }

    sealed interface Check {
        data class Valid(val call: AgentToolCall) : Check
        data class Invalid(val call: AgentToolCall, val detail: String, val received: String) : Check
    }

    fun repair(input: String): Repair {
        if (!jsonNestingWithinLimit(input, MAX_DEPTH)) {
            return Repair.Failed("arguments are nested deeper than $MAX_DEPTH levels")
        }
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return Repair.Repaired("{}")
        if (trimmed.first() != '{') return Repair.Failed("arguments must be one JSON object")
        val out = StringBuilder(input.length + 16)
        val closers = ArrayDeque<Char>()
        var inString = false
        var rootClosed = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (rootClosed) {
                if (!c.isWhitespace()) {
                    return Repair.Failed("unexpected content after the JSON object at position $i")
                }
                out.append(c)
                i++
                continue
            }
            if (inString) {
                when {
                    c == '\\' -> {
                        if (i + 1 >= input.length) {
                            return Repair.Failed("unterminated escape sequence at position $i")
                        }
                        when (val next = input[i + 1]) {
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> {
                                out.append('\\').append(next)
                                i += 2
                                continue
                            }
                            'u' -> {
                                if (i + 5 >= input.length) {
                                    return Repair.Failed("incomplete unicode escape at position $i")
                                }
                                val hex = input.substring(i + 2, i + 6)
                                if (hex.any { it !in "0123456789abcdefABCDEF" }) {
                                    return Repair.Failed("invalid unicode escape at position $i")
                                }
                                out.append(input, i, i + 6)
                                i += 6
                                continue
                            }
                            else -> return Repair.Failed("invalid escape sequence '\\$next' at position $i")
                        }
                    }
                    c == '"' -> {
                        out.append('"')
                        inString = false
                    }
                    c.code < 0x20 -> out.append(escapeControl(c))
                    else -> out.append(c)
                }
                i++
                continue
            }
            when (c) {
                '"' -> {
                    out.append(c)
                    inString = true
                }
                '{', '[' -> {
                    closers.addLast(c)
                    out.append(c)
                }
                '}', ']' -> {
                    val open = closers.removeLastOrNull()
                        ?: return Repair.Failed("unexpected '$c' at position $i")
                    if ((open == '{' && c != '}') || (open == '[' && c != ']')) {
                        return Repair.Failed("mismatched '$c' at position $i")
                    }
                    trimTrailingComma(out)
                    out.append(c)
                    if (closers.isEmpty()) rootClosed = true
                }
                ',' -> {
                    val previous = lastNonWhitespace(out)
                    if (previous == null || previous == ',' || previous == '{' || previous == '[' || previous == ':') {
                        return Repair.Failed("unexpected ',' at position $i")
                    }
                    out.append(c)
                }
                ':' -> {
                    if (closers.lastOrNull() != '{') {
                        return Repair.Failed("unexpected ':' at position $i")
                    }
                    out.append(c)
                }
                else -> {
                    if (c.isWhitespace()) {
                        out.append(c)
                    } else {
                        val start = i
                        while (i < input.length && !input[i].isWhitespace() &&
                            input[i] !in "{}[],:\"") i++
                        val token = input.substring(start, i)
                        if (token !in setOf("true", "false", "null") && !numberToken.matches(token)) {
                            return Repair.Failed("invalid JSON token '$token'")
                        }
                        out.append(token)
                        continue
                    }
                }
            }
            i++
        }
        if (inString) return Repair.Failed("unterminated string in arguments")
        if (rootClosed) {
            return if (parseObject(out.toString()) != null) Repair.Repaired(out.toString())
            else Repair.Failed("arguments are not valid JSON after syntax repair")
        }
        if (closers.isEmpty()) return Repair.Failed("arguments did not form a complete JSON object")
        val last = lastNonWhitespace(out)
        if (last == null || last == '{' || last == '[' || last == ',' || last == ':') {
            return Repair.Failed("arguments end before a complete value; missing content is ambiguous")
        }
        while (closers.isNotEmpty()) {
            out.append(if (closers.removeLast() == '{') '}' else ']')
        }
        if (parseObject(out.toString()) == null) {
            return Repair.Failed("arguments are not valid JSON after syntax repair")
        }
        return Repair.Repaired(out.toString())
    }

    fun check(call: AgentToolCall, schema: JsonObject?): Check {
        val repaired = repair(call.arguments)
        if (repaired is Repair.Failed) {
            return Check.Invalid(call.copy(arguments = "{}"), repaired.reason, call.arguments)
        }
        val text = (repaired as Repair.Repaired).text
        val parsed = parseObject(text)
        if (parsed == null) {
            return Check.Invalid(call.copy(arguments = "{}"), "arguments must be one JSON object", call.arguments)
        }
        if (schema != null) {
            validate(parsed, schema)?.let { error ->
                return Check.Invalid(call.copy(arguments = text), error, call.arguments)
            }
        }
        return Check.Valid(call.copy(arguments = text))
    }

    fun rejectionBase(detail: String, received: String): JsonObject = buildJsonObject {
        put("error", "invalid_arguments")
        put("detail", detail)
        if (received.isNotEmpty()) {
            put("received_arguments", received.take(MAX_RECEIVED_CHARS) +
                if (received.length > MAX_RECEIVED_CHARS) "…" else "")
        }
        put("retryable", true)
    }

    /** Old stored history cannot poison provider serialization; valid normal JSON stays byte-identical. */
    fun replayText(raw: String): String {
        if (jsonNestingWithinLimit(raw, MAX_DEPTH) && parseObject(raw) != null) return raw
        return when (val repaired = repair(raw)) {
            is Repair.Repaired -> if (parseObject(repaired.text) != null) repaired.text else "{}"
            is Repair.Failed -> "{}"
        }
    }

    fun replayObject(raw: String): JsonObject {
        if (jsonNestingWithinLimit(raw, MAX_DEPTH)) parseObject(raw)?.let { return it }
        return when (val repaired = repair(raw)) {
            is Repair.Repaired -> parseObject(repaired.text) ?: JsonObject(emptyMap())
            is Repair.Failed -> JsonObject(emptyMap())
        }
    }

    fun parseObject(text: String): JsonObject? = try {
        strict.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }

    fun validate(value: JsonElement, schema: JsonObject, path: String = "$", depth: Int = 0): String? {
        if (depth > 64) return "argument schema is nested too deeply"
        val types = schemaTypes(schema)
        if (types.isNotEmpty() && types.none { matchesType(value, it) }) {
            return "${location(path)} must be ${types.joinToString(" or ")}"
        }
        val enum = schema["enum"] as? JsonArray
        if (enum != null && value !in enum) {
            return "${location(path)} must be one of ${enum.joinToString(", ")}"
        }
        when {
            value is JsonObject && (types.isEmpty() || "object" in types) -> {
                val required = (schema["required"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                for (name in required) {
                    if (name !in value) return "missing required argument '$name'"
                }
                val properties = schema["properties"] as? JsonObject
                val additional = schema["additionalProperties"]
                for ((name, child) in value) {
                    val propertySchema = properties?.get(name) as? JsonObject
                    if (propertySchema != null) {
                        validate(child, propertySchema, childPath(path, name), depth + 1)?.let { return it }
                    } else when {
                        additional is JsonPrimitive && additional.content == "false" ->
                            return "unknown argument '$name'"
                        additional is JsonObject ->
                            validate(child, additional, childPath(path, name), depth + 1)?.let { return it }
                    }
                }
            }
            value is JsonArray && (types.isEmpty() || "array" in types) -> {
                val minItems = (schema["minItems"] as? JsonPrimitive)?.intOrNull
                val maxItems = (schema["maxItems"] as? JsonPrimitive)?.intOrNull
                if (minItems != null && value.size < minItems) {
                    return "${location(path)} must have at least $minItems items"
                }
                if (maxItems != null && value.size > maxItems) {
                    return "${location(path)} must have at most $maxItems items"
                }
                val items = schema["items"] as? JsonObject
                if (items != null) {
                    value.forEachIndexed { index, child ->
                        validate(child, items, "$path[$index]", depth + 1)?.let { return it }
                    }
                }
            }
            value is JsonPrimitive && !value.isString && (types.isEmpty() || "integer" in types || "number" in types) -> {
                val number = value.content.toBigIntegerOrNull()
                if (number != null) {
                    val minimum = (schema["minimum"] as? JsonPrimitive)?.content?.toBigIntegerOrNull()
                    val maximum = (schema["maximum"] as? JsonPrimitive)?.content?.toBigIntegerOrNull()
                    if (minimum != null && number < minimum) {
                        return "${location(path)} must be at least $minimum"
                    }
                    if (maximum != null && number > maximum) {
                        return "${location(path)} must be at most $maximum"
                    }
                }
            }
        }
        return null
    }

    private fun schemaTypes(schema: JsonObject): List<String> = when (val type = schema["type"]) {
        is JsonPrimitive -> listOf(type.content)
        is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.content }
        else -> when {
            "properties" in schema || "required" in schema || "additionalProperties" in schema -> listOf("object")
            "items" in schema -> listOf("array")
            else -> emptyList()
        }
    }

    private fun matchesType(value: JsonElement, type: String): Boolean = when (type) {
        "object" -> value is JsonObject
        "array" -> value is JsonArray
        "string" -> value is JsonPrimitive && value.isString
        "boolean" -> value is JsonPrimitive && !value.isString && value.content in setOf("true", "false")
        "integer" -> value is JsonPrimitive && !value.isString && integerToken.matches(value.content)
        "number" -> value is JsonPrimitive && !value.isString && value.content.toDoubleOrNull() != null
        "null" -> value is JsonNull
        else -> true
    }

    private fun location(path: String): String {
        if (path == "$") return "arguments"
        return "argument '${path.removePrefix("$.").replace("..", ".")}'"
    }

    private fun childPath(parent: String, name: String): String =
        if (parent == "$") "$.$name" else "$parent.$name".replace("..", ".")

    private fun escapeControl(c: Char): String = when (c) {
        '\n' -> "\\n"
        '\r' -> "\\r"
        '\t' -> "\\t"
        '\b' -> "\\b"
        '\u000C' -> "\\f"
        else -> "\\u" + c.code.toString(16).padStart(4, '0')
    }

    private fun lastNonWhitespace(out: StringBuilder): Char? {
        for (index in out.length - 1 downTo 0) {
            if (!out[index].isWhitespace()) return out[index]
        }
        return null
    }

    private fun trimTrailingComma(out: StringBuilder) {
        var index = out.length - 1
        while (index >= 0 && out[index].isWhitespace()) index--
        if (index >= 0 && out[index] == ',') out.deleteCharAt(index)
    }
}
