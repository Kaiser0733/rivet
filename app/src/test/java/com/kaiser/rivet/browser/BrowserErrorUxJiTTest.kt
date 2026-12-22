package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.agent.AgentActivityProjection
import com.kaiser.rivet.agent.AgentConversationItem
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ActionReplay
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.RunToolReceipt
import com.kaiser.rivet.ui.chat.LiveBrowserCard
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserErrorUxJiTTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools
    private val url = "https://example.test/kaggle/log"
    private val unavailable = "The browser view isn't available right now."
    private val replayRefusal =
        "This already ran and hit an error, so Rivet won't run it again automatically. " +
            "Check the current state first, then ask for a new action if it's still needed."

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        session.beginAgentRun("chat", "run")
        tools = BrowserTools(session, app, null, null, "run")
    }

    @After fun tearDown() {
        session.endSession()
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private inner class FixturePage : WebView(app) {
        val loads = mutableListOf<String>()
        private var location: String? = null

        override fun loadUrl(url: String) {
            loads += url
            location = url
            webViewClient.onPageFinished(this, url)
        }

        override fun getUrl(): String? = location
        override fun getTitle(): String = "Kaggle log"
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) {
            callback.onComplete(requestId)
        }
    }

    private fun failRendererStart() {
        repeat(2) {
            if (!session.state.value.chatBrowserWorking) return
            val generation = session.state.value.rendererGeneration
            session.rendererStartFailed(IllegalStateException("fixture renderer unavailable"))
            val deadline = System.nanoTime() + 2_000_000_000L
            while (session.state.value.chatBrowserWorking &&
                session.state.value.rendererGeneration == generation &&
                System.nanoTime() < deadline) {
                idle()
                Thread.sleep(2)
            }
        }
    }

    private fun failVisualOpen(target: String = url): AgentToolResult {
        val call = AgentToolCall("open", "browser_open", """{"mode":"visual","url":"$target"}""")
        val result = AtomicReference<AgentToolResult>()
        runBlocking {
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                result.set(tools.prepare(call)!!.execute())
            }
            failRendererStart()
            job.join()
        }
        return result.get()
    }

    private fun showCard() {
        compose.setContent {
            val state by session.state.collectAsState()
            LiveBrowserCard(session, state)
        }
        compose.waitForIdle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun rendererUnavailableCardShowsPlainReasonAndTryAgain() {
        val result = failVisualOpen()
        assertEquals("browser_renderer_unavailable", JSONObject(result.content).getString("error"))
        assertEquals(unavailable, session.state.value.chatBrowserError)
        assertEquals(url, session.state.value.chatPage?.url)
        showCard()
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        compose.onNodeWithText("Try again").assertIsDisplayed()
    }

    @Test fun retryWhileRendererStillMissingFailsAgainWithTheSamePlainReason() {
        failVisualOpen()
        showCard()
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(5_000) {
            idle()
            session.state.value.chatBrowserWorking
        }
        assertNull(session.state.value.chatBrowserError)
        failRendererStart()
        compose.waitUntil(5_000) {
            idle()
            session.state.value.chatBrowserError == unavailable && !session.state.value.chatBrowserWorking
        }
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        compose.onNodeWithText("Try again").assertIsDisplayed()
    }

    @Test fun retryAfterRendererAttachesOpensThePageAsAFreshAction() {
        failVisualOpen()
        showCard()
        tools.noteTurnResults(listOf(
            AgentToolResult("retry", "browser_open", AgentToolError.content("already_attempted"), error = true)
        ))
        compose.waitUntil(5_000) {
            idle()
            session.state.value.chatBrowserError == replayRefusal
        }
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(5_000) {
            idle()
            session.state.value.chatBrowserWorking
        }
        val page = FixturePage().apply {
            layout(0, 0, 800, 1200)
            right = 800
            bottom = 1200
        }
        session.attach(page)
        compose.waitUntil(5_000) {
            idle()
            session.state.value.chatPage?.url == url && session.state.value.chatBrowserError == null &&
                !session.state.value.chatBrowserWorking
        }
        assertEquals(listOf(url), page.loads)
        assertEquals("Kaggle log", session.state.value.chatPage?.title)
        compose.onNodeWithText("Done").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test fun replayRefusalKeepsPlainGuardWordingAndTryAgainOnTheCard() {
        failVisualOpen()
        showCard()
        tools.noteTurnResults(listOf(
            AgentToolResult("retry", "browser_open", AgentToolError.content("already_attempted"), error = true)
        ))
        compose.waitForIdle()
        compose.onNodeWithText(replayRefusal).assertIsDisplayed()
        compose.onNodeWithText("Try again").assertIsDisplayed()
    }

    @Test fun replayRefusalForANonBrowserActionUsesPlainWordingAndNeverRunsItAgain() = runTest {
        val call = AgentToolCall("edit", "write_file", """{"path":"fixture.txt","content":"ok"}""")
        val receipts = mutableMapOf<String, RunToolReceipt>()
        var requests = 0
        AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Done")
            },
            prepareTool = { requested ->
                PreparedAgentTool(requested, null, effect = AgentToolEffect.ReadOnly,
                    replay = ActionReplay.SingleAttempt) {
                    AgentToolResult(requested.id, requested.name,
                        """{"error":"workspace_changed"}""", error = true)
                }
            },
            requestApproval = { error("Fixture runs without approval") },
            journalTool = { key, receipt -> receipts[key] = receipt },
        ).run(listOf(AgentMessage.user("Edit it")), emptyList())
        assertTrue(receipts.values.single().failed == true)

        requests = 0
        var prepared = 0
        val replay = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call.copy(id = "new")))
                else AgentResponse(text = "Done")
            },
            prepareTool = {
                prepared++
                error("The guard must refuse before preparing")
            },
            requestApproval = { error("The guard must refuse before approval") },
            resumeReceipts = receipts,
        ).run(listOf(AgentMessage.user("Try again")), emptyList())
        val result = replay.messages.flatMap { it.toolResults }.single()
        assertTrue(result.error)
        val content = JSONObject(result.content)
        assertEquals("already_attempted", content.getString("error"))
        assertEquals(replayRefusal, content.getString("required_action"))
        assertEquals(replayRefusal, AgentToolError.action("already_attempted"))
        val operation = AgentActivityProjection.conversation(replay.messages)
            .filterIsInstance<AgentConversationItem.Activity>().single().group.operations.single()
        assertEquals(replayRefusal, operation.outcomeDetail)
        assertEquals(0, prepared)
    }
}
