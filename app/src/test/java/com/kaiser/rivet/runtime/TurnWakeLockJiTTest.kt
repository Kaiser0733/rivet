package com.kaiser.rivet.runtime

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(sdk = [28])
class TurnWakeLockJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun clearWakeLocks() {
        ShadowPowerManager.clearWakeLocks()
    }

    private fun heldWakeLock(message: String): PowerManager.WakeLock =
        ShadowPowerManager.getLatestWakeLock()?.takeIf { it.isHeld }
            ?: throw AssertionError(message)

    @Test fun activeTurnHoldsPartialWakeLockAndReleasesItOnFinish() {
        val processes = ManagedProcesses.forApplication(app)
        val token = processes.startTurn(app, "Write a report", {}, {})
        val lock = heldWakeLock("an active turn must hold a wake lock")
        assertEquals("rivet:turn", shadowOf(lock).tag)
        processes.finishTurn(token)
        assertFalse(lock.isHeld)
    }

    @Test fun alarmTurnWithoutItsOwnServiceContextStillHoldsWakeLock() {
        val processes = ManagedProcesses.forApplication(app)
        val token = processes.startTurn(null, "AI alarm", {}, {})
        val lock = heldWakeLock("a wake turn without a process-service host must still hold a wake lock")
        processes.finishTurn(token)
        assertFalse(lock.isHeld)
    }

    @Test fun overlappingTurnsKeepOneWakeLockUntilTheLastFinishes() {
        val processes = ManagedProcesses.forApplication(app)
        val first = processes.startTurn(null, "First", {}, {})
        val second = processes.startTurn(null, "Second", {}, {})
        val lock = heldWakeLock("an active turn must hold a wake lock")
        assertTrue(lock.isHeld)
        processes.finishTurn(first)
        assertTrue("another active turn still needs the CPU", lock.isHeld)
        processes.finishTurn(second)
        assertFalse(lock.isHeld)
    }

    @Test fun serviceTeardownReleasesAWakeLockLeftByARegisteredTurn() {
        val processes = ManagedProcesses.forApplication(app)
        processes.startTurn(null, "AI alarm", {}, {})
        val lock = heldWakeLock("an active turn must hold a wake lock")
        Robolectric.buildService(PersistentProcessService::class.java).create().get().onDestroy()
        assertFalse(lock.isHeld)
    }
}
