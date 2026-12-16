package com.kaiser.rivet.plugin

import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentWorkspaceEntry
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRegistryTest {
    @get:Rule val temp = TemporaryFolder()
    private val store get() = PluginPackStore(temp.root)
    private val scope = "a".repeat(64)
    private val other = "b".repeat(64)
    private val reads = mutableListOf<Int>()
    private val root = listOf("app", ".env", "package.json", "build.gradle.kts", "README.md")
        .map { AgentWorkspaceEntry(it, it == "app", null) }

    private fun install(): PackIndex {
        val review = store.reviewSample()
        store.install(review)
        return review.candidate.index
    }

    private fun registry(stamp: String = scope, current: suspend () -> Boolean = { true }) =
        PluginRegistry(store, PluginProject(stamp, "Project", current) {
            reads += it
            root.take(it)
        })

    @Test fun nativeAndAgentReadsUseTheSameBoundedRegistry() = runBlocking {
        val index = install()
        assertTrue(store.choices(scope).isEmpty())
        val generation = store.enable(index, scope)
        assertEquals(generation, store.enable(index, scope))
        assertNull(store.activation(index, other))
        val pick = store.choices(scope).single()
        val native = registry().read(pick)
        assertEquals("""{"reads":[{"top_level":["app","package.json","build.gradle.kts","README.md"]},{"projection":"android","build_file":"build.gradle.kts"}]}""", native)
        val call = AgentToolCall("one", "plugin_read", "{}")
        val prepared = registry().prepare(call, pick)
        assertEquals(AgentToolEffect.ReadOnly, prepared.effect)
        assertNull(prepared.approval)
        assertEquals(native, prepared.execute().content)
        assertTrue(registry().prepare(call.copy(arguments = """{"other":"unused"}"""), pick).execute().error)
        assertTrue(registry().prepare(call.copy(arguments = "not an object"), pick).execute().error)
        assertEquals(listOf(16, 32, 16, 32), reads)
    }

    @Test fun wrongProjectOrWithdrawnAccessNeverStartsARead() {
        store.enable(install(), scope)
        val selected = store.choices(scope).single()
        assertThrows(PackProblem::class.java) { runBlocking { registry(other).read(selected) } }
        assertThrows(PackProblem::class.java) { runBlocking { registry(current = { false }).read(selected) } }
        assertTrue(reads.isEmpty())
    }

    @Test fun disableBetweenScopeCheckAndReadDropsTheQueuedOperation() = runBlocking {
        val index = install()
        store.enable(index, scope)
        val selected = store.choices(scope).single()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val pending = async {
            runCatching { registry { started.complete(Unit); resume.await(); true }.read(selected) }
        }
        started.await()
        store.disable(index, scope)
        resume.complete(Unit)
        assertTrue(pending.await().exceptionOrNull() is PackProblem)
        assertTrue(reads.isEmpty())
    }

    @Test fun revokeAfterTheLastReadWithholdsTheResult() = runBlocking {
        val index = install()
        store.enable(index, scope)
        val selected = store.choices(scope).single()
        val registry = PluginRegistry(store, PluginProject(scope, "Project", { true }) { limit ->
            reads += limit
            if (reads.size == 2) store.disable(index, scope)
            root
        })
        val result = runCatching { registry.read(selected) }
        assertTrue(result.exceptionOrNull() is PackProblem)
        assertEquals(listOf(16, 32), reads)
    }

    @Test fun identicalReplacementAndReenableCannotResurrectAnOldPick() {
        val index = install()
        val old = store.enable(index, scope)
        val otherGeneration = store.enable(index, other)
        val oldPick = store.choices(scope).single()
        store.disable(index, scope)
        assertEquals(otherGeneration, store.activation(index, other))
        assertNotEquals(old, store.enable(index, scope))
        assertThrows(PackProblem::class.java) { store.resolve(oldPick.ref) }
        val current = store.choices(scope).single()
        val review = store.reviewSample()
        assertThrows(IOException::class.java) { store.install(review) { throw IOException() } }
        assertEquals(current, store.choices(scope).single())
        store.install(review)
        assertTrue(store.choices(scope).isEmpty())
        assertTrue(store.choices(other).isEmpty())
        store.enable(index, scope)
        assertThrows(PackProblem::class.java) { store.resolve(current.ref) }
        val latest = store.choices(scope).single()
        store.remove(index)
        assertThrows(PackProblem::class.java) { store.resolve(latest.ref) }
        assertTrue(store.choices(scope).isEmpty())
    }

    @Test fun fourEnabledPacksPerProjectAndOnlyTheDeclaredReferences() {
        val indexes = List(5) { i ->
            val review = store.reviewLocal(notebook.replace("lab.notebook", "lab.notes$i").byteInputStream())
            store.install(review)
            review.candidate.index
        }
        indexes.take(4).forEach { store.enable(it, scope) }
        assertThrows(PackProblem::class.java) { store.enable(indexes.last(), scope) }
        store.enable(indexes.last(), other)
        val chosen = store.choices(other).single { !it.tool }
        assertEquals("lab.notes4 / plan", chosen.label)
        val checked = store.resolve(chosen.ref)
        assertEquals("Private body", checked.skill(chosen.id)?.body)
        assertEquals("Private reference", checked.reference("plan", "checklist"))
        assertNull(checked.reference("peek", "checklist"))
        assertNull(checked.reference("plan", "unknown"))
    }
}
