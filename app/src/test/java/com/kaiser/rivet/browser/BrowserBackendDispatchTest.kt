package com.kaiser.rivet.browser

import android.content.Context
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.browser.ipc.BROWSER
import com.kaiser.rivet.runtime.PhoneIntents
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BrowserBackendDispatchTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun aMissingPackageDoesNotStartAnythingOrDisableTheDefault() = runBlocking {
        val client = CompanionBrowserClient(app)
        assertEquals(BrowserLink.MISSING, client.status())
        val route = BrowserBackendRouter.forApp(app, client) { error("must not close built-in") }
        assertEquals(BrowserLink.MISSING.message, route.choose(BrowserBackend.COMPANION) { false })
        assertTrue(route.current.value.builtIn)
    }

    @Test @Config(sdk = [26])
    fun oldAndroidKeepsWorkingWithoutInspectingThePair() = runBlocking {
        assertEquals(BrowserLink.ANDROID, CompanionBrowserClient(app).status())
    }

    @Test fun corruptedPreferenceNeverAuthorizesEitherEngine() = runBlocking {
        val prefs = app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean("choice", true).commit())
        val route = BrowserBackendRouter.forApp(app, CompanionBrowserClient(app)) { true }
        assertEquals(BrowserBackend.DISABLED, route.current.value.backend)
        route.choose(BrowserBackend.BUILT_IN) { false }
        val restored = BrowserBackendRouter.forApp(app, CompanionBrowserClient(app)) { true }
        assertTrue(restored.current.value.builtIn)
    }

    @Test fun neitherCoordinatorNorWorkerCanReadDrivePreviewUploadOrOpenASelectedCompanion() = runBlocking {
        check(app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE).edit()
            .putString("choice", "companion").commit())
        val session = BrowserSession(app, null)
        val lease = BrowserDrivingLease()
        val tools = BrowserTools(session)
        session.previewStarter = { _, _ -> error("must not start a preview") }
        session.beginAgentRun("one", "owner")
        session.watch()
        assertFalse(session.state.value.agentRunActive)
        assertFalse(session.state.value.visible)
        for (tool in BrowserTools.definitions) {
            val call = AgentToolCall("stale", tool.name, """{"url":"https://example.invalid/fixture"}""")
            for (owner in listOf("coordinator", "worker")) {
                val prepared = requireNotNull(tools.prepare(call, owner, lease))
                val result = prepared.execute()
                assertTrue(result.content, result.error)
                assertTrue(result.content, "browser_backend_changed" in result.content)
                assertFalse(result.content, "example.invalid" in result.content || "\"url\"" in result.content)
                assertNull(result.imagePath)
            }
        }
        assertFalse(session.state.value.rendererVisible)
        val open = runCatching { session.openVisual("https://example.invalid", userInitiated = true) }
        assertEquals("browser_backend_changed", (open.exceptionOrNull() as? BrowserFailure)?.code)
        val phone = PhoneIntents(app, { null }, { error("unexpected Custom Tab") })
        val call = AgentToolCall("manual", "open_app", """{"package":"$BROWSER"}""")
        val result = requireNotNull(phone.prepare(call)).execute()
        assertTrue(result.error)
        assertTrue(result.content, "browser_manual_only" in result.content)
    }
}
