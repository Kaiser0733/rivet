package com.kaiser.rivet.runtime

import android.content.pm.ServiceInfo
import com.kaiser.rivet.agent.AgentRunControl
import com.kaiser.rivet.agent.RunPauseReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class PersistentProcessServiceTimeoutJiTTest {
    @Test fun dataSyncTimeoutPausesTheRunAndStopsTheService() = runBlocking {
        val service = Robolectric.buildService(PersistentProcessService::class.java).create().get()
        val seen = CompletableDeferred<RunPauseReason>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            AgentRunControl.pauses.collect { seen.complete(it) }
        }
        try {
            service.onTimeout(7, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            assertEquals(RunPauseReason.SystemTimeout, withTimeout(2_000) { seen.await() })
            assertTrue("the timed-out service must stop itself", shadowOf(service).isStoppedBySelf)
        } finally {
            collector.cancel()
        }
    }
}
