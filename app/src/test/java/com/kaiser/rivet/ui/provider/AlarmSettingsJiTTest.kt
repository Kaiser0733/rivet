package com.kaiser.rivet.ui.provider

import android.app.ActivityManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.ui.RivetThemeMode
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp")
class AlarmSettingsJiTTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun settingsOpensAndroidAlarmAccessAndRefreshesOnReturn() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        withSettings {
            val activity = shadowOf(compose.activity)
            assertNull(activity.nextStartedActivity)
            openAlarms()
            val action = compose.onNodeWithText("Open Alarms & reminders")
            action.assertIsDisplayed()
            compose.onNodeWithText("Exact alarms aren't allowed.", substring = true).assertIsDisplayed()
            assertNull(activity.nextStartedActivity)
            action.performClick()
            val request = activity.nextStartedActivity
            assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, request.action)
            assertEquals(Uri.fromParts("package", compose.activity.packageName, null), request.data)

            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            action.assertIsDisplayed()

            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            action.assertDoesNotExist()
            compose.onNodeWithText("Exact alarms are available.", substring = true).assertIsDisplayed()
        }
    }

    @Test fun reportsBackgroundRestrictionWithoutRequestingAnExemption() {
        val manager = RuntimeEnvironment.getApplication().getSystemService(ActivityManager::class.java)
        shadowOf(manager).setBackgroundRestricted(true)
        withSettings {
            openAlarms()
            compose.onNodeWithText("Android restricts Rivet in the background.", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Open Rivet app settings").performScrollTo().performClick()
            val request = shadowOf(compose.activity).nextStartedActivity
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, request.action)
            assertEquals(Uri.fromParts("package", compose.activity.packageName, null), request.data)
        }
    }

    @Test
    @Config(sdk = [28])
    fun androidBeforeSpecialAccessDoesNotOfferPermissionRequest() = withSettings {
        openAlarms()
        compose.onNodeWithText("Exact alarms are available.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Open Alarms & reminders").assertDoesNotExist()
    }

    private fun openAlarms() = compose.onNodeWithText("Alarms").performScrollTo().performClick()

    private fun withSettings(test: () -> Unit) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val providers = ProvidersViewModel(RuntimeEnvironment.getApplication(), SecretKeySpec(ByteArray(32), "AES"))
        val active = mutableStateOf(true)
        try {
            compose.setContent {
                if (active.value) SettingsScreen(
                    viewModel = providers, versionName = "2.2.0", onClose = {},
                    onEditProvider = {}, onNewProvider = {},
                    themeMode = RivetThemeMode.System, themeSaving = false, onThemeChange = {},
                    appearanceError = null, autonomyMode = AutonomyMode.Yolo, autonomySaving = false,
                    autonomyError = null, onAutonomyChange = {},
                )
            }
            test()
        } finally {
            compose.runOnIdle { active.value = false }
            compose.waitForIdle()
            runBlocking { providers.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            Dispatchers.resetMain()
        }
    }
}
