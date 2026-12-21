package com.kaiser.rivet.runtime

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class TurnForegroundHostJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun dispatchFailureCannotLeaveATurnRunningWithoutItsHost() {
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun startForegroundService(service: Intent): ComponentName? =
                throw IllegalStateException("background start denied")
        }
        val processes = ManagedProcesses()
        var stopped = 0
        val token = processes.startTurn(context, "Turn", stop = { stopped++ }, pause = {})
        assertEquals("a rejected foreground start must stop the turn, not run it unhosted", 1, stopped)
        processes.finishTurn(token)
    }

    @Test fun failedForegroundStartStopsUnhostedTurns() {
        val processes = ManagedProcesses()
        var stopped = 0
        val token = processes.startTurn(app, "Turn", stop = { stopped++ }, pause = {})
        assertEquals(0, stopped)
        processes.onForegroundServiceStarted(false)
        assertEquals("a service that failed to enter foreground must stop the waiting turn", 1, stopped)
        processes.finishTurn(token)
    }
}
