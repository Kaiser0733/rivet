package com.kaiser.rivet.browser

import android.app.Application
import com.kaiser.rivet.agent.AgentToolCall
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserToolsLeaseTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test
    fun drivingActionReleasesTheBrowserLeaseAtTheEndOfItsOwnAction() = runBlocking<Unit> {
        val session = BrowserSession(app, models = null)
        val tools = BrowserTools(session)
        val lease = BrowserDrivingLease()
        val call = AgentToolCall("reset", "browser_reset", """{"reopen":false}""")

        val prepared = requireNotNull(tools.prepare(call, "worker", lease))
        prepared.execute()

        val followup = requireNotNull(tools.prepare(call, "coordinator", lease))
        followup.execute()
    }
    @Test fun secondDrivingActionWaitsAndRunsInsteadOfReturningBusy() = runBlocking {
        val lease = BrowserDrivingLease()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val executions = mutableListOf<String>()
        fun action(id: String) = lease.wrap(id, com.kaiser.rivet.agent.PreparedAgentTool(
            AgentToolCall(id, "browser_reset", "{}"), null,
        ) {
            executions += id
            if (id == "first") {
                started.complete(Unit)
                release.await()
            }
            com.kaiser.rivet.agent.AgentToolResult(id, "browser_reset", "{}")
        })
        val first = async { action("first").execute() }
        started.await()
        val second = async { action("second").execute() }
        try {
            yield()
            assertFalse(second.isCompleted)
        } finally {
            release.complete(Unit)
        }
        assertFalse(first.await().error)
        assertFalse(second.await().error)
        assertEquals(listOf("first", "second"), executions)
    }

}
