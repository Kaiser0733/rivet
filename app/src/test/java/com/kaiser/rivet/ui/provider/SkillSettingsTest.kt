package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillCatalog
import com.kaiser.rivet.agent.SkillDiscovery
import com.kaiser.rivet.agent.SkillError
import com.kaiser.rivet.agent.SkillRootKind
import com.kaiser.rivet.agent.SkillSource
import com.kaiser.rivet.agent.skillCatalogDigest
import com.kaiser.rivet.ui.RivetTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class SkillSettingsTest {
    private fun baseDir(kind: SkillRootKind, name: String): String = when (kind) {
        SkillRootKind.ProjectRivet -> ".rivet/skills/$name"
        SkillRootKind.ProjectAgents -> ".agents/skills/$name"
        SkillRootKind.Global -> "/data/rivet/skills/$name"
        SkillRootKind.Bundled -> "/bundled/$name"
    }

    private fun skill(name: String, kind: SkillRootKind, disableModelInvocation: Boolean = false) =
        Skill(name = name, description = "Use $name when asked.", body = "Body.",
            disableModelInvocation = disableModelInvocation,
            source = SkillSource(baseDir(kind, name), kind))

    private fun error(path: String = ".rivet/skills/broken/SKILL.md") =
        SkillError("broken", path, "missing description")

    private fun catalog(skills: List<Skill>, errors: List<SkillError> = emptyList()) =
        SkillCatalog(skills, errors, skillCatalogDigest(skills))

    @Test fun groupsFollowRootRankAndSkipEmptyRoots() {
        val sections = skillPageSections(catalog(listOf(
            skill("g1", SkillRootKind.Global),
            skill("p1", SkillRootKind.ProjectRivet),
            skill("a1", SkillRootKind.ProjectAgents),
        )))
        val labels = sections.filterIsInstance<SkillPageSection.Skills>().map { it.label }

        assertEquals(listOf("This project", "Shared (.agents)", "All projects"), labels)
        assertEquals(listOf("p1"),
            (sections[0] as SkillPageSection.Skills).skills.map { it.name })
    }

    @Test fun errorGroupComesLast() {
        val sections = skillPageSections(catalog(
            listOf(skill("p1", SkillRootKind.ProjectRivet)), listOf(error())))

        assertTrue(sections.last() is SkillPageSection.Errors)
        val errors = (sections.last() as SkillPageSection.Errors).errors
        assertEquals(listOf("broken"), errors.map { it.displayName })
    }

    @Test fun noErrorsMeansNoErrorSection() {
        val sections = skillPageSections(catalog(listOf(skill("p1", SkillRootKind.ProjectRivet))))

        assertTrue(sections.none { it is SkillPageSection.Errors })
    }

    @Test fun manualOnlyMarkerFollowsTheFlag() {
        assertEquals("manual only",
            manualOnlyLabel(skill("manual", SkillRootKind.Global, disableModelInvocation = true)))
        assertNull(manualOnlyLabel(skill("auto", SkillRootKind.Global)))
    }

    @Test fun emptyStateNeedsBothListsEmpty() {
        assertTrue(skillsAreEmpty(catalog(emptyList())))
        assertFalse(skillsAreEmpty(catalog(emptyList(), listOf(error()))))
        assertFalse(skillsAreEmpty(catalog(listOf(skill("p", SkillRootKind.Global)))))
        assertFalse(skillsAreEmpty(null))
    }

    @Test fun countSummaryCallsOutBrokenSkills() {
        assertEquals("Loading…", skillCountSummary(null))
        assertEquals("No skills installed", skillCountSummary(catalog(emptyList())))
        assertEquals("2 installed", skillCountSummary(catalog(listOf(
            skill("a", SkillRootKind.Global), skill("b", SkillRootKind.Global)))))
        assertEquals("1 installed · 1 need attention",
            skillCountSummary(catalog(listOf(skill("a", SkillRootKind.Global)), listOf(error()))))
        assertEquals("1 need attention",
            skillCountSummary(catalog(emptyList(), listOf(error()))))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w420dp-h820dp")
class SkillSettingsJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    private val selected = mutableStateOf<String?>(null)
    private var fileReads = 0

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openSkills(root: File) {
        val catalog = runBlocking { SkillDiscovery(root).catalog(null, "") }
        compose.setContent {
            RivetTheme {
                SkillsSettings(catalog, selected.value, { selected.value = it },
                    onLoadFiles = { fileReads++; emptyList() },
                    onInstall = { error("A local preview must not start the installer") })
            }
        }
        awaitText("rivet-manual")
        compose.onNodeWithText("rivet-manual").assertIsDisplayed()
    }

    @Test fun bothOfflineGuidesOpenOneAtATimeWithoutSelectingAChatSkill() {
        openSkills(temp.newFolder("skills"))
        compose.onNodeWithText("Review a diff").assertIsDisplayed().performClick()
        awaitText("A useful finding")
        compose.onNodeWithText("A failed test is a clue", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Diagnose a failed test").assertIsDisplayed().performClick()
        awaitText("A failed test is a clue")
        compose.onNodeWithText("A useful finding", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        assertNull(selected.value)
        assertEquals(0, fileReads)
    }

    @Test fun aStandaloneManualKeepsPriorityAndTheBuiltInCopyCanStillBeRead() {
        val root = temp.newFolder("skills")
        File(root, "rivet-manual.md").writeText(
            "---\nname: rivet-manual\ndescription: My own reference.\n---\nMy own manual.")
        openSkills(root)
        compose.onNodeWithText("All projects").assertIsDisplayed()
        compose.onNodeWithText("Takes priority over Built in").assertIsDisplayed()
        compose.onNodeWithText("Rivet manual").performClick()
        awaitText("Settings → Autonomy")
        compose.onNodeWithText("My own manual.", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        assertNull(selected.value)
        assertEquals(0, fileReads)
        compose.onNodeWithText("rivet-manual").performClick()
        compose.onNodeWithText("Description").performClick()
        compose.onNodeWithText("My own reference.").assertIsDisplayed()
    }
}
