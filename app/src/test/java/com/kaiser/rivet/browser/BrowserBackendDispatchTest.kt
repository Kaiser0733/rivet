package com.kaiser.rivet.browser

import android.content.Context
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.storage.CodingSessions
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

    @Test fun unpairedFirefoxIsSelectableSoTheRelayCanShowAPairingCode() = runBlocking {
        val route = BrowserBackendRouter.forApp(app, { BrowserLink.NOT_PAIRED }) { true }
        assertEquals("Already selected.", route.choose(BrowserBackend.BUILT_IN) { false })
        assertNotEquals(BrowserLink.NOT_PAIRED.message, route.choose(BrowserBackend.FIREFOX) { false })
        assertEquals(BrowserBackend.FIREFOX, route.current.value.backend)
    }

    @Test fun corruptedAndArchivedPreferencesNeverAuthorizeAnEngine() = runBlocking {
        val prefs = app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean("choice", true).commit())
        val route = BrowserBackendRouter.forApp(app, { BrowserLink.NOT_PAIRED }) { true }
        assertEquals(BrowserBackend.DISABLED, route.current.value.backend)
        assertTrue(prefs.edit().putString("choice", "companion").commit())
        val archived = BrowserBackendRouter.forApp(app, { BrowserLink.NOT_PAIRED }) { true }
        assertEquals(BrowserBackend.DISABLED, archived.current.value.backend)
        archived.choose(BrowserBackend.BUILT_IN) { false }
        val restored = BrowserBackendRouter.forApp(app, { BrowserLink.NOT_PAIRED }) { true }
        assertTrue(restored.current.value.builtIn)
    }

    @Test fun switchBackPreservesExistingChatAndSettingsButNeverRevivesTheOldWorker() = runBlocking {
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(null).id)
        sessions.rename(id, "Existing project")
        val original = sessions.load(id)
        val browserPrefs = app.getSharedPreferences("browser", Context.MODE_PRIVATE)
        check(browserPrefs.edit().putString("fixture_marker", "existing").commit())
        check(app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE).edit()
            .putString("choice", "firefox").commit())
        val store = object : FirefoxRelayStore {
            override fun load() = emptyList<FirefoxPairing>()
            override fun save(pairings: List<FirefoxPairing>) {}
        }
        val relay = FirefoxRelayServer(store, ports = listOf(0))
        relay.start()
        FirefoxRelayManager.attached(app, relay)
        val session = BrowserRuntime.forApp(app, null)
        val tools = BrowserTools(session)
        val lease = BrowserDrivingLease()
        val call = AgentToolCall("late", "browser_status", "{}")
        val pending = requireNotNull(tools.prepare(call, "worker", lease))
        session.backend.choose(BrowserBackend.BUILT_IN) { false }
        assertTrue(session.backend.current.value.builtIn)
        for (attempt in listOf(pending, requireNotNull(tools.prepare(call, "worker", lease)))) {
            val result = attempt.execute()
            assertTrue(result.error)
            assertTrue(result.content, "browser_backend_changed" in result.content)
        }
        relay.close()
        FirefoxRelayManager.detached(app, relay)
        assertEquals("existing", browserPrefs.getString("fixture_marker", null))
        assertEquals(original, sessions.load(id))
    }

    @Test fun unpairedFirefoxToolsFailPlainlyWithoutStartingWebViewOrPreview() = runBlocking {
        check(app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE).edit()
            .putString("choice", "firefox").commit())
        val store = object : FirefoxRelayStore {
            override fun load() = emptyList<FirefoxPairing>()
            override fun save(pairings: List<FirefoxPairing>) {}
        }
        val relay = FirefoxRelayServer(store, ports = listOf(0))
        relay.start()
        FirefoxRelayManager.attached(app, relay)
        val session = BrowserSession(app, null)
        val lease = BrowserDrivingLease()
        val tools = BrowserTools(session)
        session.previewStarter = { _, _ -> error("must not start a preview") }
        session.beginAgentRun("one", "owner")
        session.watch()
        assertFalse(session.state.value.agentRunActive)
        assertFalse(session.state.value.visible)
        for ((id, owner, name, args) in listOf(
            listOf("s1", "coordinator", "browser_status", "{}"),
            listOf("s2", "worker", "browser_read", """{"chunk":0}"""),
        )) {
            val call = AgentToolCall(id, name, args)
            val result = requireNotNull(tools.prepare(call, owner, lease)).execute()
            assertTrue(result.content, result.error)
            assertTrue(result.content, "browser_firefox_not_paired" in result.content)
            assertTrue(result.content, "switch to the built-in browser" in result.content.lowercase())
            assertNull(result.imagePath)
        }
        val upload = AgentToolCall("s3", "browser_upload", """{"selector":"input","paths":[]}""")
        val uploadResult = requireNotNull(tools.prepare(upload, "worker", lease)).execute()
        assertTrue(uploadResult.content, uploadResult.error)
        assertTrue(uploadResult.content, "browser_upload_unavailable" in uploadResult.content)
        assertFalse(session.state.value.rendererVisible)
        val open = runCatching { session.openVisual("https://example.invalid", userInitiated = true) }
        assertEquals("browser_backend_changed", (open.exceptionOrNull() as? BrowserFailure)?.code)
        relay.close()
        FirefoxRelayManager.detached(app, relay)
    }
}
