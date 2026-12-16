package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.RunToolReceipt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserControlJiTTest {
    private val click = AgentToolCall("one", "browser_click", """{"selector":"button"}""")
    private val tap = AgentToolCall("two", "browser_tap", """{"x":500,"y":300}""")
    private val location = "https://fixture.invalid/"
    private val review = """{"found":true,"risky":true,"inForm":true,"tag":"button","description":"Save"}"""
    private val ordinary = """{"found":true,"risky":false,"inForm":false,"tag":"button","description":"Next"}"""
    private lateinit var view: ControlView
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools

    // No document or script runs. These are canned callback results and native lifecycle signals.
    private inner class ControlView(app: Application) : WebView(app) {
        var descriptor = review
        var actions = 0
        var response: String? = "true"
        var nativeKeys = 0
        var syntheticKeys = 0

        override fun getUrl() = location
        override fun loadUrl(url: String) = error("No navigation in this fixture")
        override fun isAttachedToWindow() = true
        override fun hasWindowFocus() = true
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            nativeKeys++
            return true
        }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) actions++
            return true
        }
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (callback == null) return
            when {
                "el.click();" in script || "new MouseEvent('click'" in script -> {
                    actions++
                    response?.let(callback::onReceiveValue)
                }
                "window.__rivetKeyCount||0" == script -> callback.onReceiveValue("null")
                "new KeyboardEvent(" in script -> {
                    syntheticKeys++
                    callback.onReceiveValue("1")
                }
                else -> callback.onReceiveValue(descriptor)
            }
        }
    }

    @Before fun prepare() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app: Application = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        session.beginAgentRun("chat", "run")
        tools = BrowserTools(session, app, null, null, "run")
        view = ControlView(app).apply {
            layout(0, 0, 800, 1200)
            session.attach(this)
            right = 800
            bottom = 1200
            webViewClient.onPageFinished(this, location)
        }
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    @Test fun aSameAddressReloadInvalidatesBothReviews() = runTest {
        val prepared = listOf(click, tap).map { tools.prepare(it)!! }
        assertTrue(prepared.all { it.approval != null && it.validateTarget() })
        view.webViewClient.onPageStarted(view, location, null)
        view.webViewClient.onPageFinished(view, location)
        assertFalse("Approval belongs to one document, not its URL", prepared.any { it.validateTarget() })
        assertEquals(0, view.actions)
    }

    @Test fun handBackDoesNotRestoreAnOldReview() = runTest {
        val prepared = tools.prepare(tap)!!
        session.takeControl()
        assertEquals(BrowserDriving.User, session.state.value.driving)
        session.handBack()
        assertFalse("Taking control retired the earlier review", prepared.validateTarget())
    }

    @Test fun changedControlFailsTheLiveGrantCheck() = runTest {
        val prepared = tools.prepare(click)!!
        view.descriptor = ordinary
        assertEquals("A card cannot approve different details", false, prepared.approval!!.reviewAtGrant?.invoke())
        assertEquals(0, view.actions)
    }

    @Test fun routineControlsAreRecheckedBeforeDispatch() = runTest {
        for (call in listOf(tap, click)) {
            view.descriptor = ordinary
            val prepared = tools.prepare(call)!!
            assertNull(prepared.approval)
            view.descriptor = review
            val result = prepared.execute()
            assertTrue("A changed routine target was not refused", result.error && "approval_changed" in result.content)
            assertEquals(0, view.actions)
        }
    }

    @Test fun unknownRiskIsNotAnOrdinaryControl() {
        val missing = """{"found":true,"tag":"button","inForm":false,"description":"Next"}"""
        assertFalse("Missing risk is not a routine control", BrowserJsParsers.parseClickTarget(missing).found)
        assertFalse(BrowserJsParsers.parseClickTarget(ordinary.replace("false", "\"false\"")).found)
    }

    @Test fun unchangedReviewedAndRoutineControlsStillActOnce() = runTest {
        for (call in listOf(click, tap)) {
            for (descriptor in listOf(review, ordinary)) {
                view.descriptor = descriptor
                val prepared = tools.prepare(call)!!
                assertEquals(descriptor == review, prepared.approval != null)
                assertTrue(prepared.validateTarget())
                val before = view.actions
                val result = prepared.execute()
                assertFalse(result.content, result.error)
                assertEquals(before + 1, view.actions)
            }
        }
    }

    private suspend fun runControl(call: AgentToolCall, receipts: MutableMap<String, RunToolReceipt>) =
        AgentLoop(
            requestModel = { history, _, _ ->
                val index = history.count { it.toolResults.isNotEmpty() }
                if (index < 2) AgentResponse(toolCalls = listOf(call.copy(id = "fixture-$index")))
                else AgentResponse(text = "Done")
            },
            prepareTool = { requireNotNull(tools.prepare(it)) },
            requestApproval = { true },
            journalTool = { key, receipt -> receipts[key] = receipt },
        ).run(listOf(AgentMessage.user("Check the fixture")), emptyList()).messages.flatMap { it.toolResults }

    @Test fun aLostActivationCallbackIsNotASafeRetry() = runTest {
        view.response = null
        val receipts = mutableMapOf<String, RunToolReceipt>()
        val results = runControl(click, receipts)
        assertEquals("A missing reply permits no second dispatch", 1, view.actions)
        assertEquals(RunToolReceipt(click.name), receipts.values.single())
        assertTrue(results.all { it.error && "outcome_unknown" in it.content })
    }

    @Test fun atomicTargetRefusalIsNotASentAction() = runTest {
        view.response = "false"
        val receipts = mutableMapOf<String, RunToolReceipt>()
        val results = runControl(tap, receipts)
        assertTrue("The final target guard refused before activation", receipts.values.single().notDispatched)
        assertTrue(results.all { it.error && "approval_changed" in it.content })
    }

    @Test fun missingKeyConfirmationNeverSendsASyntheticDuplicate() = runTest {
        view.descriptor = """{"found":true,"sensitive":false,"risky":false,"description":"fixture"}"""
        val key = AgentToolCall("key", "browser_key", """{"key":"ArrowDown","hold_ms":0}""")
        val receipts = mutableMapOf<String, RunToolReceipt>()
        val results = runControl(key, receipts)
        assertEquals("A native key must not be followed by a synthetic retry", 0, view.syntheticKeys)
        assertEquals(2, view.nativeKeys)
        assertEquals(RunToolReceipt(key.name), receipts.values.single())
        assertTrue(results.all { it.error && "outcome_unknown" in it.content })
    }
}
