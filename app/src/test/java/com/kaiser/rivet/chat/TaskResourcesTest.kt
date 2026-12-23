package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.ActionDataBinding
import com.kaiser.rivet.agent.ActionDataEpochAdmission
import com.kaiser.rivet.agent.ActionDataEpochStore
import com.kaiser.rivet.agent.ActionDataScope
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillRootKind
import com.kaiser.rivet.agent.resourceDigest
import com.kaiser.rivet.agent.SkillSource
import com.kaiser.rivet.agent.validatedContext
import com.kaiser.rivet.plugin.PluginPackStore
import com.kaiser.rivet.plugin.PluginProject
import com.kaiser.rivet.plugin.notebook
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TaskResourcesTest {
    @get:Rule val root = TemporaryFolder()
    private val saved by lazy { ActionDataEpochStore(root.newFolder()) }
    private val store by lazy { PluginPackStore(root.newFolder()) }
    private var skill: Skill? = Skill("guide", "Test.", "One.", source = SkillSource("private", SkillRootKind.Global))
    private val scope = ActionDataBinding("tree", "first", true, true)
    private val route = ComposerRoutePin("one", "model", "example")
    private val project = PluginProject(scope.stamp, "Test", { true }) { error("No project reads for a guide") }
    private val call = AgentToolCall("guide", "skill", "{}")
    private fun runtime(pin: ComposerRoutePin = route, budget: Int = 8192) =
        TaskResources(saved, "tree", pin, { name -> skill?.takeIf { it.name == name } }, store, project, budget)


    private suspend fun admit() {
        val access = ActionDataScope.capture(scope, emptyList())
        assertEquals(ActionDataEpochAdmission.Live, saved.admit("tree", access, true))
    }

    @Test fun selectionAndReferenceStayInsideTheChosenPack() = runTest {
        admit()
        val review = store.reviewLocal(notebook.byteInputStream())
        store.install(review)
        store.enable(review.candidate.index, scope.stamp)
        val selected = store.choices(scope.stamp).single { !it.tool }
        val resources = runtime()
        assertTrue(resources.restore())
        val evidence = requireNotNull(resources.select(selected, "tree")).validatedContext()!!
        assertTrue("Private body" in evidence.content)
        assertFalse("Private reference" in evidence.content)
        assertFalse("run_command" in evidence.content)
        val reader = resources.loader(emptySet(), selected)
        assertEquals("Private reference", reader(call, "resource:checklist").content)
        assertTrue(reader(call, "resource:other").error)
        assertTrue(reader(call, "guide").error)
        assertTrue(resources.loader(emptySet())(call, "resource:checklist").error)
        assertTrue(runtime().restore())
        assertFalse(runtime(route.copy(modelId = "other")).restore())
        store.disable(review.candidate.index, scope.stamp)
        assertFalse(resources.current())
        assertFalse(runtime().restore())
    }

    @Test fun theFirstNamedSkillIsPinnedOnceAndAReplacementCannotBeSent() = runTest {
        admit()
        val resources = runtime()
        assertTrue(resources.restore())
        val read = resources.loader(emptySet())
        val body = read(call, "guide").content
        assertTrue("One." in body)
        assertFalse("private" in body)
        assertTrue("already_loaded" in read(call, "guide").content)
        assertTrue(runtime().restore())
        skill = skill!!.copy(body = "Another.")
        assertFalse(resources.current())
        assertFalse(runtime().restore())
    }

    @Test fun changedVersionAloneInvalidatesThePinAndAWorkerRespectsItsOwnBudget() = runTest {
        admit()
        val selected = requireNotNull(skill).copy(fileDigest = "2".repeat(64), version = "1.0.0")
        skill = selected
        val resources = runtime()
        assertTrue(resources.restore())
        assertTrue(resources.loader(emptySet(), limit = 10)(call, "guide").error)
        assertTrue(runtime(route.copy(modelId = "other")).restore())
        assertTrue(resources.retain(selected))
        skill = selected.copy(version = "1.0.1")
        assertFalse(resources.current())
        assertFalse(runtime().restore())
    }

    @Test fun parallelToolCallsCannotPublishTwoCopies() = runTest {
        admit()
        val resources = runtime()
        val load = resources.loader(emptySet())
        val results = List(2) { index ->
            async { load(call.copy(id = "request-$index"), "guide") }
        }.awaitAll()
        assertEquals(1, results.count { "One." in it.content })
        assertEquals(1, results.count { "already_loaded" in it.content })
    }

    @Test fun noNewGrantOnAMissOrOversizedSkill() = runTest {
        admit()
        val resources = runtime(budget = 10)
        assertTrue(resources.restore())
        assertTrue(resources.loader(emptySet())(call, "guide").error)
        assertFalse(resources.retain(skill!!))
        assertTrue(runtime(route.copy(modelId = "other")).restore())
    }

    @Test fun staleBundledSkillAndMissingSkillPinsAreDroppedSilently() = runTest {
        admit()
        skill = Skill("rivet-manual", "Manual.", "Body.", source = SkillSource("rivet-skills", SkillRootKind.Bundled))
        val resources = runtime()
        assertTrue(resources.restore())
        assertTrue(resources.retain(skill!!))
        // The app's bundled manual changed across an update: drop that pin instead of blocking.
        skill = skill!!.copy(body = "Updated bundled manual.")
        assertTrue(runtime().restore())
        assertTrue(saved.resources("tree", route.resourceDigest()).orEmpty().none { it.name == "rivet-manual" })
        // A skill removed from a project is gone, not a replacement: drop its stale pin too.
        skill = Skill("gone", "Gone.", "Body.", source = SkillSource("project", SkillRootKind.ProjectRivet))
        val removed = runtime()
        assertTrue(removed.restore())
        assertTrue(removed.retain(skill!!))
        skill = null
        assertTrue(runtime().restore())
        assertTrue(saved.resources("tree", route.resourceDigest()).orEmpty().none { it.name == "gone" })
    }

    @Test fun disabledSkillPinStillBlocksWithItsOwnReason() = runTest {
        admit()
        skill = Skill("guide", "Test.", "One.", source = SkillSource("private", SkillRootKind.Global))
        val resources = runtime()
        assertTrue(resources.restore())
        assertTrue(resources.retain(skill!!))
        // lookup returns null because the user disabled the skill; raw discovery still finds it.
        val disabled = TaskResources(saved, "tree", route, { null }, store, project, 8192,
            rawLookup = { skill })
        val outcome = disabled.restoreOutcome()
        assertTrue(outcome is TaskResources.Restore.Blocked)
        assertTrue((outcome as TaskResources.Restore.Blocked).message.contains("disabled"))
        assertFalse(disabled.restore())
    }
}
