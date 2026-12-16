package com.kaiser.rivet.plugin

import com.kaiser.rivet.workspace.WorkspaceText
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// Independently authored. Exercise skill and resource declarations missing from the bundled example.
internal val notebook = """
    {
      "formatVersion":1, "packId":"lab.notebook", "label":"Notes", "publisher":"Lab",
      "version":"1.2.0", "hostProtocol":{"min":1,"max":2},
      "tools":[{"id":"peek","description":"Check package type.","steps":[
        {"operation":"project.manifestSummary","version":1,"input":{"projection":"node"}}
      ]}],
      "skills":[{"id":"plan","resources":["checklist"],
        "markdown":"---\nname: plan\ndescription: Plan a release.\nallowed-tools: [run_command]\n---\nPrivate body"
      }],
      "resources":[{"id":"checklist","text":"Private reference"}]
    }
""".trimIndent()

class PluginPackReaderTest {
    private fun read(text: String) = CheckedPack.read(text.byteInputStream())

    private fun reject(text: String) {
        assertNotEquals("Invalid mutation in test", notebook, text)
        val error = assertThrows(PackProblem::class.java) { read(text) }
        assertFalse(error.message.orEmpty().contains("Private"))
    }

    @Test fun bodiesAndFrontmatterToolsStayOutOfTheIndex() {
        val checked = read(notebook)
        val manifest = checked.manifest
        assertEquals("lab.notebook", manifest.packId)
        assertEquals(listOf(PackRead.Summary(Projection.Node)), manifest.tools.single().steps)
        assertEquals(listOf(PackSkill("plan", listOf("checklist"))), manifest.skills)
        assertEquals(listOf("checklist"), manifest.resources)
        assertFalse(manifest.toString().contains("Private"))
        assertFalse(manifest.toString().contains("run_command"))
        assertEquals(WorkspaceText.sha256(notebook.toByteArray()), checked.digest)
        assertNotEquals(checked.digest, read("$notebook ").digest)
    }

    @Test fun oneStrictObjectOnly() {
        listOf(
            "$notebook{}", "$notebook true", "\uFEFF$notebook", "/*comment*/$notebook",
            notebook.dropLast(1), notebook.dropLast(1) + ",}",
            notebook.replace("Notes", "New\nline"), notebook.replace("Notes", "\\x20"),
            notebook.replace("\"min\":1", "\"min\":\"1\""),
            notebook.replace("\"min\":1", "\"min\":01"),
            notebook.replace("\"min\":1", "\"min\":1.0"),
            notebook.replace("\"min\":1", "\"min\":1e0"),
            notebook.replace("\"min\":1", "\"min\":١"),
            notebook.replace("\"min\":1", "\"min\":999999999999999999999999"),
        ).forEach(::reject)
    }

    @Test fun malformedBytesSurrogatesAndUnsafeDisplayNames() {
        assertThrows(PackProblem::class.java) {
            val broken = byteArrayOf(0xc0.toByte(), 0x80.toByte())
            CheckedPack.read((notebook.toByteArray() + broken).inputStream())
        }
        for (bad in listOf("\\uDB40\\uDC01", "\\uD800", "\\uDCFF", "x\\u0000", "a\\u202E", "x\\u200B", "\\tTitle",
            "x\\u2028y", "x".repeat(65))) {
            reject(notebook.replace("Notes", bad))
        }
        assertEquals("\uD83D\uDEB2", read(notebook.replace("Notes", "\\uD83D\\uDEB2")).manifest.label)
        assertEquals("हिन्दी", read(notebook.replace("Notes", "हिन्दी")).manifest.label)
    }

    @Test fun duplicateKeysAndIdsAreRejectedBeforeRegistration() {
        reject(notebook.replace("\"label\":", "\"label\":\"other\",\"l\\u0061bel\":"))
        reject(notebook.replace("\"max\":2", "\"max\":2,\"max\":2"))
        reject(notebook.replace("\"checklist\"", "\"plan\""))
        reject(notebook.replace("\"peek\"", "\"plan\""))
        reject(notebook.replace("[\"checklist\"]", "[\"checklist\",\"checklist\"]"))
    }

    @Test fun noArchivesDependenciesScriptsPathsOrRemoteServices() {
        listOf("dependencies", "url", "command", "callback", "script", "schema", "enabled", "origin")
            .forEach { key -> reject(notebook.replaceFirst("{", """{"$key":"Private value",""")) }
        reject(notebook.replace("\"projection\"", "\"path\":\"../private\",\"projection\""))
        reject(notebook.replace("\"markdown\"", "\"script\":\"run\",\"markdown\""))
        reject(notebook.replace("project.manifestSummary", "other.network"))
        reject(notebook.replace("\"version\":1", "\"version\":2"))
        reject(notebook.replace("\"node\"", "\"https://example.invalid\""))
        reject(notebook.replace("\"checklist\"", "\"../a\""))
        reject(notebook.replace("[\"checklist\"]", "[\"other.pack/item\"]"))
        reject(notebook.replace("name: plan", "name: another"))
        reject(notebook.replace("description: Plan a release.", ""))
        reject("PK\u0003\u0004")
    }

    @Test fun identityCompatibilityAndReservedNames() {
        listOf("lab", ".x", "x.", "../c", "lab.a.b", "lab.abc_12", "LAB.b", "lab.𝑥",
            "x." + "a".repeat(63)).forEach { reject(notebook.replace("lab.notebook", it)) }
        listOf("read_file", "skill", "present", "remember", "update_goal", "evil/path")
            .forEach { reject(notebook.replace("peek", it)) }
        listOf("1.0", "1.01.2", "1.0.+", "2.0.0.0").forEach { reject(notebook.replace("1.2.0", it)) }
        reject(notebook.replace("formatVersion\":1", "formatVersion\":2"))
        reject(notebook.replace("\"min\":1", "\"min\":2"))
        reject(notebook.replace("\"max\":2", "\"max\":256"))
    }

    @Test fun rawSizeStopsAtOneOverflowByte() {
        val limit = 512 * 1024
        val raw = notebook.padEnd(limit).toByteArray()
        assertEquals(WorkspaceText.sha256(raw), CheckedPack.read(raw.inputStream()).digest)
        val stream = ByteArrayInputStream(raw + ByteArray(200))
        assertThrows(PackProblem::class.java) { CheckedPack.read(stream) }
        assertEquals(199, stream.available())
    }

    @Test fun countDecodedUtf8BytesNotCharactersOrEscapeWidth() {
        fun named(text: String) = notebook.replace("Private reference", text)
        read(named("é".repeat(32768)))
        reject(named("é".repeat(32769)))
        read(named("\\u0061".repeat(65536)))
        reject(named("\\u0061".repeat(65537)))
        reject(notebook.replace("Private body", "x".repeat(65536)))
    }

    @Test fun nestingAndNodeCapApplyBeforeManifestMapping() {
        val deep = "[".repeat(40_000) + "1" + "]".repeat(40_000)
        val wide = List(520) { "1" }.joinToString(",", "[", "]")
        assertTrue(assertThrows(PackProblem::class.java) { read(deep) }.message!!.contains("nesting"))
        assertTrue(assertThrows(PackProblem::class.java) { read(wide) }.message!!.contains("entries"))
    }

    @Test fun perCategoryAndInputCaps() {
        fun pack(tools: String, skills: String = "[]", resources: String = "[]") =
            notebook.substringBefore("\"tools\"") +
                """"tools":$tools,"skills":$skills,"resources":$resources}"""
        fun array(count: Int, item: (Int) -> String) = (1..count).joinToString(",", "[", "]", transform = item)
        fun tools(count: Int, steps: Int, limit: Int) = array(count) { id ->
            val reads = array(steps) {
                """{"operation":"project.listTopLevel","version":1,"input":{"limit":$limit}}"""
            }
            """{"id":"t$id","description":"List","steps":$reads}"""
        }
        fun skills(count: Int) = array(count) {
            """{"id":"s$it","markdown":"---\nname: s$it\ndescription: Read.\n---\nText"}"""
        }
        fun resources(count: Int) = array(count) { """{"id":"r$it","text":"A"}""" }
        read(pack(tools(4, 4, 32), skills(8), resources(16)))
        reject(pack(tools(1, 1, 33)))
        reject(pack(tools(1, 0, 1)))
        reject(pack(tools(1, 5, 1)))
        reject(pack(tools(5, 1, 32)))
        reject(pack("[]", skills(9)))
        reject(pack("[]", skills(1), resources(17)))
        reject(pack("[]", resources = resources(1)))
    }
}
