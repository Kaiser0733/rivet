package com.kaiser.rivet.runtime

import android.content.Intent
import android.content.pm.ServiceInfo
import com.kaiser.rivet.agent.RunPauseReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class PersistentProcessServiceMultiTurnTimeoutJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun resetShadows() {
        ShadowPowerManager.clearWakeLocks()
        shadowOf(app).clearStartedServices()
    }

    private fun startHostedService(startId: Int = 1) =
        Robolectric.buildService(
            PersistentProcessService::class.java,
            shadowOf(app).nextStartedService
                ?: Intent(app, PersistentProcessService::class.java)
                    .setAction(PersistentProcessService.ACTION_START),
        ).create().startCommand(0, startId)

    @Test fun dataSyncTimeoutPausesAllHostedTurnsExcludesSeparateAlarmAndSkipsHostFailureOnTeardown() {
        val processes = ManagedProcesses.forApplication(app)
        val chatAPauses = mutableListOf<RunPauseReason>()
        val chatBPauses = mutableListOf<RunPauseReason>()
        val alarmPauses = mutableListOf<RunPauseReason>()
        var chatAStops = 0
        var chatBStops = 0
        var alarmStops = 0
        var chatAHostFailures = 0
        var chatBHostFailures = 0
        var alarmHostFailures = 0
        var chatAToken = ""

        chatAToken = processes.startTurn(
            context = app,
            title = "Chat A",
            stop = { chatAStops++ },
            pause = { reason ->
                chatAPauses += reason
                processes.finishTurn(chatAToken)
            },
            onHostFailure = { chatAHostFailures++ },
        )
        // Chat B stays registered across teardown to simulate an async pause write still in flight.
        val chatBToken = processes.startTurn(
            context = app,
            title = "Chat B",
            stop = { chatBStops++ },
            pause = { chatBPauses += it },
            onHostFailure = { chatBHostFailures++ },
        )
        // Alarm wakes run under AlarmWakeService and register with null context.
        val alarmToken = processes.startTurn(
            context = null,
            title = "AI alarm",
            stop = { alarmStops++ },
            pause = { alarmPauses += it },
            onHostFailure = { alarmHostFailures++ },
        )

        val controller = startHostedService(startId = 1)
        var destroyed = false
        try {
            val service = controller.get()
            assertFalse("service must stay in foreground while turns run", shadowOf(service).isStoppedBySelf)

            service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

            assertEquals(listOf(RunPauseReason.SystemTimeout), chatAPauses)
            assertEquals(listOf(RunPauseReason.SystemTimeout), chatBPauses)
            assertTrue("separately hosted alarm must not be paused on service timeout", alarmPauses.isEmpty())
            assertTrue("timed-out service must stop itself", shadowOf(service).isStoppedBySelf)

            destroyed = true
            controller.destroy()

            assertEquals("timeout-paused chat A must not fail as unhosted", 0, chatAHostFailures)
            assertEquals("timeout-paused chat B must not fail as unhosted on teardown", 0, chatBHostFailures)
            assertEquals(0, chatAStops)
            assertEquals(0, chatBStops)
            assertTrue("separately hosted alarm must remain unpaused after teardown", alarmPauses.isEmpty())
            assertEquals(0, alarmStops)
            assertEquals(0, alarmHostFailures)
        } finally {
            processes.finishTurn(chatAToken)
            processes.finishTurn(chatBToken)
            processes.finishTurn(alarmToken)
            if (!destroyed) controller.destroy()
        }
    }

    @Test fun repeatedTimeoutDoesNotDoublePauseAndSurvivesThrowingPauseCallback() {
        val processes = ManagedProcesses.forApplication(app)
        val chatAPauses = mutableListOf<RunPauseReason>()
        val chatBPauses = mutableListOf<RunPauseReason>()
        var chatAStops = 0
        var chatBStops = 0
        var chatAHostFailures = 0
        var chatBHostFailures = 0

        val chatAToken = processes.startTurn(
            context = app,
            title = "Chat A",
            stop = { chatAStops++ },
            pause = { reason ->
                chatAPauses += reason
                throw IllegalStateException("pause hook failed")
            },
            onHostFailure = { chatAHostFailures++ },
        )
        val chatBToken = processes.startTurn(
            context = app,
            title = "Chat B",
            stop = { chatBStops++ },
            pause = { chatBPauses += it },
            onHostFailure = { chatBHostFailures++ },
        )

        val controller = startHostedService(startId = 3)
        var destroyed = false
        try {
            val service = controller.get()
            assertFalse(shadowOf(service).isStoppedBySelf)

            service.onTimeout(3)
            service.onTimeout(3, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

            assertEquals("first turn must be paused at most once", listOf(RunPauseReason.SystemTimeout), chatAPauses)
            assertEquals(
                "sibling turn must still be paused once when an earlier callback throws",
                listOf(RunPauseReason.SystemTimeout),
                chatBPauses,
            )
            assertTrue("timed-out service must still stop itself after a callback error", shadowOf(service).isStoppedBySelf)

            destroyed = true
            controller.destroy()

            assertEquals(0, chatAHostFailures)
            assertEquals(0, chatBHostFailures)
            assertEquals(0, chatAStops)
            assertEquals(0, chatBStops)
        } finally {
            processes.finishTurn(chatAToken)
            processes.finishTurn(chatBToken)
            if (!destroyed) controller.destroy()
        }
    }

    @Test fun replacementTurnStartedDuringTimeoutPauseIsNotPausedByPriorTimeout() {
        val processes = ManagedProcesses.forApplication(app)
        val chatAPauses = mutableListOf<RunPauseReason>()
        val chatBPauses = mutableListOf<RunPauseReason>()
        val replacementPauses = mutableListOf<RunPauseReason>()
        var chatAToken = ""
        var replacementToken: String? = null

        chatAToken = processes.startTurn(
            context = app,
            title = "Chat A",
            stop = {},
            pause = { reason ->
                chatAPauses += reason
                processes.finishTurn(chatAToken)
                replacementToken = processes.startTurn(
                    context = app,
                    title = "Replacement",
                    stop = {},
                    pause = { replacementPauses += it },
                )
            },
        )
        val chatBToken = processes.startTurn(
            context = app,
            title = "Chat B",
            stop = {},
            pause = { chatBPauses += it },
        )

        val controller = startHostedService(startId = 5)
        try {
            val service = controller.get()
            assertFalse(shadowOf(service).isStoppedBySelf)

            service.onTimeout(5, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

            assertEquals(listOf(RunPauseReason.SystemTimeout), chatAPauses)
            assertEquals(listOf(RunPauseReason.SystemTimeout), chatBPauses)
            assertNotNull("replacement turn should have been registered during chat A pause", replacementToken)
            assertTrue(
                "replacement turn registered after the timeout snapshot must not be paused",
                replacementPauses.isEmpty(),
            )
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally {
            replacementToken?.let(processes::finishTurn)
            processes.finishTurn(chatAToken)
            processes.finishTurn(chatBToken)
            controller.destroy()
        }
    }
}
