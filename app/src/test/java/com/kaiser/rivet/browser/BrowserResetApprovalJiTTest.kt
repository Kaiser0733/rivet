package com.kaiser.rivet.browser

import android.app.Application
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.ApprovalDecision
import com.kaiser.rivet.agent.ApprovalPolicy
import com.kaiser.rivet.agent.AutonomyMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserResetApprovalJiTTest {
    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun clearStorageResetIsAutoApprovedUnderYoloAndStillAsksOtherwise() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val session = BrowserSession(app, models = null)
        val tools = BrowserTools(session)
        val prepared = tools.prepare(AgentToolCall("reset", "browser_reset",
            """{"clear_storage":true,"reopen":false}"""))!!
        assertFalse(prepared.requiresNativeConsent)
        assertEquals(ApprovalDecision.AutoAuthorize,
            ApprovalPolicy.decide(AutonomyMode.Yolo, prepared))
        assertEquals(ApprovalDecision.AskUser,
            ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
        assertEquals(ApprovalDecision.AskUser,
            ApprovalPolicy.decide(AutonomyMode.BasicYolo, prepared))
    }
}
