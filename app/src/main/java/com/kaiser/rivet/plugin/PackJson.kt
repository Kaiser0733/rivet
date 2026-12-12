package com.kaiser.rivet.plugin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// A normal object decoder already discarded duplicate keys. Check decoded keys
// while descending, before allocating the next object or accepting its children.
internal class PackJson(private val text: String) {
    private var cursor = 0
    private var nodes = 0

    fun read(): JsonObject {
        val root = value(1)
        space()
        checkPack(cursor == text.length && root is JsonObject, "Expected one pack object.")
        return root as JsonObject
    }

    private fun value(depth: Int): JsonElement {
        checkPack(depth <= 8, "Pack nesting is too deep.")
        count()
        space()
        return when (text.getOrNull(cursor)) {
            '{' -> fields(depth)
            '[' -> items(depth)
            '"' -> JsonPrimitive(string())
            in '1'..'9' -> {
                val start = cursor++
                while (cursor < text.length && text[cursor] in '0'..'9') {
                    checkPack(cursor - start < 9, "Number is too large.")
                    cursor++
                }
                JsonPrimitive(text.substring(start, cursor).toInt())
            }
            else -> throw PackProblem("Expected text, a positive integer, an object or a list.")
        }
    }

    private fun count() {
        checkPack(++nodes <= 512, "Pack has too many entries.")
    }

    private fun fields(depth: Int): JsonObject {
        cursor++
        val fields = linkedMapOf<String, JsonElement>()
        if (!take('}')) {
            do {
                count()
                space()
                val key = string()
                checkPack(key !in fields, "Duplicate field in pack.")
                checkPack(take(':'))
                fields[key] = value(depth + 1)
            } while (take(','))
            checkPack(take('}'))
        }
        return JsonObject(fields)
    }

    private fun items(depth: Int): JsonArray {
        cursor++
        val values = mutableListOf<JsonElement>()
        if (!take(']')) {
            do {
                values += value(depth + 1)
            } while (take(','))
            checkPack(take(']'))
        }
        return JsonArray(values)
    }

    private fun take(char: Char): Boolean {
        space()
        if (text.getOrNull(cursor) != char) return false
        cursor++
        return true
    }

    private fun space() {
        while (cursor < text.length && text[cursor] in " \n\r\t") cursor++
    }

    private fun string(): String {
        checkPack(next() == '"')
        val result = StringBuilder()
        while (true) {
            val c = next()
            if (c == '"') break
            checkPack(c >= ' ')
            checkPack(result.length < MAX_TEXT, "Pack text exceeds 64 KiB.")
            val decoded = if (c == '\\') escape() else c
            checkPack(!decoded.isISOControl() || decoded in "\n\r\t", "Invalid control character.")
            result.append(decoded)
        }
        val value = result.toString()
        checkPack(value.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_TEXT,
            "Pack text exceeds 64 KiB.")
        return value
    }

    private fun next(): Char = text.getOrNull(cursor++) ?: throw PackProblem("Incomplete pack.")

    private fun escape(): Char = when (val c = next()) {
        '\\', '/', '"' -> c
        'n' -> '\n'
        't' -> '\t'
        'r' -> '\r'
        'u' -> {
            var code = 0
            repeat(4) {
                val digit = next()
                checkPack(digit in "0123456789abcdefABCDEF", "Invalid Unicode escape.")
                code = code * 16 + digit.digitToInt(16)
            }
            code.toChar()
        }
        else -> throw PackProblem("Invalid or unsupported escape.")
    }

    private companion object {
        const val MAX_TEXT = 64 * 1024
    }
}
