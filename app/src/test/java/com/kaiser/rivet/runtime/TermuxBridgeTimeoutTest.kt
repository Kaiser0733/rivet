package com.kaiser.rivet.runtime

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class TermuxBridgeTimeoutTest {
    @Test fun termuxKeepsItsOwnCapWhenTheBuiltinForegroundWindowGrows() = runTest {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = TermuxCommand.PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = TermuxCommand.PACKAGE }
        })
        val starts = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? {
                starts += service
                return service.component
            }
        }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val bridge = TermuxBridge(context)
        try {
            val start = AgentToolCall("start", "termux_command", """{"command":"echo test","cwd":"/","timeout_ms":900000}""")
            val result = bridge.prepare(start, null) { error("No grant") }.execute()
            assertTrue(result.error)
            val wire = Json.parseToJsonElement(result.content).jsonObject
            assertEquals("termux_timeout", wire["error"]?.jsonPrimitive?.content)
            assertEquals("true", wire["timed_out"]?.jsonPrimitive?.content)
            assertTrue("operation_id" !in wire)
            assertEquals(120_000L, testScheduler.currentTime)
            assertEquals(1, starts.size)

            val command = AgentToolExecutor.definitions.single { it.name == "run_command" }
            val termux = TermuxBridge.definition
            for (definition in listOf(command, termux)) {
                val timeout = definition.parameters.jsonObject.getValue("properties").jsonObject
                    .getValue("timeout_ms").jsonObject
                assertEquals(if (definition == command) "1800000" else "120000",
                    timeout.getValue("maximum").jsonPrimitive.content)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
