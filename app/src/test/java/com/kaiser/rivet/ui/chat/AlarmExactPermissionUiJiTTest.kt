package com.kaiser.rivet.ui.chat

import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.alarm.AlarmPermit
import com.kaiser.rivet.alarm.AlarmSignal
import com.kaiser.rivet.alarm.AlarmStore
import com.kaiser.rivet.alarm.AlarmTicket
import com.kaiser.rivet.alarm.AlarmTime
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import java.time.ZoneId
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp")
class AlarmExactPermissionUiJiTTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun missingExactAccessShowsPlainPromptAndOneTapGrantRefreshes() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val app = RuntimeEnvironment.getApplication()
        val sessions = CodingSessions(app)
        val alarms = AlarmStore(app, sessions)
        val id = checkNotNull(sessions.create(null).id)
        val route = ComposerRoutePin("fixture", "fixture-model", "revision")
        sessions.setModelSelection(id, SessionModelSelection(route.providerId, route.modelId))
        val permit = AlarmPermit(id, route, null, sessions.userPrompt(id).revision(), AutonomyMode.Ask)
        assertTrue(alarms.enable(permit))
        val zone = ZoneId.systemDefault()
        val due = checkNotNull(AlarmTime.parse("10hr", System.currentTimeMillis(), zone))
        assertNull(alarms.arm(AlarmTicket(permit, due, zone.id, "Check notebook", "access", null, null)))
        assertEquals(AlarmSignal.Inexact, alarms.read(id)?.receipt?.signal)
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val chat = ChatViewModel(app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("No provider call expected") })
        try {
            chat.resumeSession(id)
            withTimeout(10_000) {
                chat.uiState.first { it.currentSessionId == id && it.ready && !it.projectLoading }
            }
            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Exact alarms aren't allowed. Android may run this alarm late.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Exact alarms aren't allowed. Android may run this alarm late.").assertIsDisplayed()
            compose.onNodeWithText("Allow exact alarms").performClick()
            val request = shadowOf(compose.activity).nextStartedActivity
            assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, request.action)
            assertEquals(Uri.fromParts("package", compose.activity.packageName, null), request.data)

            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Allow exact alarms").fetchSemanticsNodes().isEmpty()
            }
            assertEquals(AlarmSignal.Exact, alarms.read(id)?.receipt?.signal)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            providers.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
