package com.kaiser.rivet.chat

internal const val SHIZUKU_FILE_TOOL_WIRE =
    """{"type":"function","function":{"name":"shizuku_file","description":"Inspect or change files on the device by absolute path through Shizuku. Requires Shizuku connected. Writes, copies, moves and deletes ask for approval and have no Undo.","parameters":{"type":"object","properties":{"action":{"type":"string","enum":["stat","list","read","write","mkdir","copy","move","delete"]},"path":{"type":"string"},"to":{"type":"string"},"content":{"type":"string","description":"UTF-8 content for write."},"offset":{"type":"integer","minimum":0},"max_bytes":{"type":"integer","minimum":1,"maximum":262144},"append":{"type":"boolean"},"recursive":{"type":"boolean"},"overwrite":{"type":"boolean"}},"required":["action","path"],"additionalProperties":false}}}"""

internal const val SHIZUKU_SHELL_USER_PROPERTY =
    "\"shell_user\":{\"type\":\"boolean\",\"description\":\"Run through Shizuku as its connected identity (ADB shell UID 2000 or root UID 0). Full device access; commands still need approval.\"}"

/** Reverse only the reviewed Shizuku power deltas so older wire pins stay comparable. */
internal fun withoutShizukuPowerDeltas(body: String): String = body
    .replace(" shell_user=true runs through Shizuku as its shell or root identity.", "")
    .replace(",$SHIZUKU_SHELL_USER_PROPERTY", "")
    .replace("$SHIZUKU_FILE_TOOL_WIRE,", "")
