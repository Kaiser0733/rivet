package com.kaiser.rivet.agent

import com.kaiser.rivet.workspace.WorkspaceText
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SkillBuiltInIndexTest {
    private val indexFile = "built-in-index.json"

    private fun asset(name: String) = checkNotNull(javaClass.getResourceAsStream("/rivet-skills/$name"))

    @Test fun openingTheIndexReadsNoBodiesAndATapReadsOnePinnedGuide() = runBlocking {
        val reads = mutableListOf<String>()
        val index = BuiltInSkillIndex.load { file -> reads += file; asset(file) }
        assertEquals(listOf(indexFile), reads)
        assertEquals(listOf("rivet-manual", "review-diff", "diagnose-test-failure"), index.entries.map { it.id })
        val review = index.entries.single { it.id == "review-diff" }
        assertEquals("1.0.0", review.version)
        assertTrue(index.preview(review)!!.contains("A useful finding"))
        assertEquals(listOf(indexFile, "review-diff.md"), reads)
        assertNull(index.preview(review.copy(version = "2.0.0")))
        assertNull(index.preview(review.copy(asset = "rivet-manual.md")))
        assertNull(index.preview(review.copy(asset = "../other.md")))
        assertNull(index.preview(review.copy(sha256 = "0".repeat(64))))
        assertEquals(2, reads.size)
    }

    @Test fun bundledBytesMatchTheManifestAndTheOldManualIsUnchanged() = runBlocking {
        val index = BuiltInSkillIndex.load()
        assertEquals(3, index.entries.size)
        for (ref in index.entries) {
            val bytes = asset(ref.asset).use { it.readBytes() }
            assertEquals(WorkspaceText.sha256(bytes), ref.sha256)
            val skill = (parseSkill(bytes.decodeToString()) as SkillParseResult.Parsed).skill
            assertEquals(ref.id, skill.name)
            assertEquals(ref.description, skill.description)
            assertEquals(skill.body, index.preview(ref))
            if (ref.id == "rivet-manual") {
                assertEquals("b89d5b3d69a8f5da0aad0ac7ef5eb7f713dccca0f8dc3488c3392e61ace39303", ref.sha256)
            } else {
                assertTrue(skill.body.toByteArray().size in 1..256)
                assertTrue(skill.allowedTools.isEmpty())
                assertFalse(skill.modelInvocable)
            }
        }
    }

    @Test fun aBrokenOrRedirectedIndexCannotOpenAResource() = runBlocking {
        val original = asset(indexFile).bufferedReader().use { it.readText() }
        val badIndexes = listOf(
            null,
            "{}".toByteArray(),
            byteArrayOf(0xC3.toByte()),
            original.replace("review-diff.md", "../review-diff.md").toByteArray(),
            original.replace("review-diff", "rivet-manual").toByteArray(),
            original.replace("1.0.0", "1.0.0/../").toByteArray(),
            (original + " ".repeat(8192)).toByteArray(),
        )
        for (bytes in badIndexes) {
            val index = BuiltInSkillIndex.load { name ->
                assertEquals(indexFile, name)
                bytes?.inputStream()
            }
            assertTrue(index.entries.isEmpty())
        }
    }

    @Test fun wrongMissingOrOversizedBytesDoNotFallBackToADifferentGuide() = runBlocking {
        val edited = asset("review-diff.md").use { it.readBytes() } + "Extra.".toByteArray()
        for (bad in listOf(null, edited, ByteArray(8193), byteArrayOf())) {
            val index = BuiltInSkillIndex.load { name ->
                when (name) {
                    "review-diff.md" -> bad?.inputStream()
                    "rivet-manual.md" -> throw IOException("unavailable")
                    else -> asset(name)
                }
            }
            assertNull(index.preview(index.entries.single { it.id == "review-diff" }))
            assertNull(index.preview(index.entries.single { it.id == "rivet-manual" }))
            assertTrue(index.preview(index.entries.single { it.id == "diagnose-test-failure" })!!
                .startsWith("A failed test is a clue"))
        }
    }

    @Test fun rankLabelsCarryNoLosingContentAndDoNotChangeTheWinningSkill() {
        fun located(root: SkillRootKind): LocatedSkill {
            val source = SkillSource("private/${root.name}", root)
            val skill = Skill("review-diff", "Use ${root.name}", "Body from ${root.name}", source = source)
            return LocatedSkill(skill, root.rank(), source.baseDir)
        }
        val project = located(SkillRootKind.ProjectRivet)
        val alone = catalogOf(listOf(project), emptyList())
        val catalog = catalogOf(listOf(located(SkillRootKind.Global), located(SkillRootKind.ProjectAgents),
            project), emptyList())
        assertEquals(setOf(SkillRootKind.ProjectAgents, SkillRootKind.Global), catalog.shadowedRoots["review-diff"])
        assertEquals(alone.skills, catalog.skills)
        assertEquals(alone.digest, catalog.digest)
        assertEquals(SkillContext.listing(alone), SkillContext.listing(catalog))
        assertEquals(project.skill, skillGesture("/review-diff my change", catalog)?.skill)
        assertTrue(catalog.errors.isEmpty())
    }
}
