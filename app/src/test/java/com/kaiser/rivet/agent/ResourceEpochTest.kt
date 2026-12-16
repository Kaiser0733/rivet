package com.kaiser.rivet.agent

import com.kaiser.rivet.plugin.PackRef
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResourceEpochTest {
    @get:Rule val temp = TemporaryFolder()
    private val project = "project"
    private val scope = ActionDataScope.capture(ActionDataBinding("tree", "grant", true, false), emptyList())
    private val route = InternalContext.digest("route")
    private val skill = EpochResource("review-diff", InternalContext.digest("revision"))
    private val pack = EpochResource("pack / read", "a".repeat(64),
        PackRef("lab.read", "1.1.0", "a".repeat(64), "b".repeat(64), "grant"))

    @Test fun aPinCannotCreateAuthorityOrFollowAnotherRoute() = runTest {
        val store = ActionDataEpochStore(temp.root)
        assertNull(store.resources(project, route, skill))
        assertEquals(ActionDataEpochAdmission.Live, store.admit(project, scope, true))
        assertEquals(listOf(skill), store.resources(project, route, skill))
        val restored = ActionDataEpochStore(temp.root)
        assertEquals(listOf(skill), restored.resources(project, route))
        assertEquals(listOf(skill), restored.resources(project, route, skill))
        assertNull(restored.resources(project, InternalContext.digest("other"), pack))
        assertEquals(ActionDataEpochAdmission.Live, restored.admit(project, scope, false))
        assertEquals(ActionDataEpochAdmission.Changed, restored.admit(project, ActionDataScope.capture(null, emptyList()), true))
        assertEquals(1, temp.root.listFiles()!!.size)
        assertFalse(temp.root.listFiles()!!.single().readText().contains("tree"))
    }

    @Test fun oneDurablePinRetainsConcurrentDeclarationsAndFailsClosedOnDamage() = runTest {
        val store = ActionDataEpochStore(temp.root)
        assertEquals(ActionDataEpochAdmission.Live, store.admit(project, scope, true))
        val one = async { store.resources(project, route, skill) }
        val two = async { store.resources(project, route, pack) }
        one.await()
        two.await()
        assertEquals(setOf(skill, pack), store.resources(project, route)?.toSet())
        val file = temp.root.listFiles()!!.single()
        val saved = file.readText()
        file.appendText("bad")
        assertEquals(ActionDataEpochAdmission.Unavailable, store.admit(project, scope, true))
        file.writeText(saved.substringBefore('\n'))
        assertEquals(ActionDataEpochAdmission.Unavailable, store.admit(project, scope, true))
    }
}
