package com.kaiser.rivet.runtime

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.kaiser.rivet.agent.AgentToolCall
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
import org.junit.Assert.assertFalse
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
class GitHubLimitsTermuxTimeoutJiTTest {
    @Test fun termuxTimeoutSendsAKillRunWithoutAPendingIntent() = runTest {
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
            val call = AgentToolCall("start", "termux_command",
                """{"command":"echo test","cwd":"/","timeout_ms":120000}""")
            val result = bridge.prepare(call, null) { error("No grant") }.execute()
            assertTrue(result.error)
            val wire = Json.parseToJsonElement(result.content).jsonObject
            assertEquals("termux_timeout", wire["error"]?.jsonPrimitive?.content)
            assertEquals(120_000L, testScheduler.currentTime)
            assertEquals("timeout must dispatch exactly one cleanup run", 2, starts.size)
            val kill = starts.last()
            assertEquals("com.termux.RUN_COMMAND", kill.action)
            assertEquals("com.termux.app.RunCommandService", kill.component?.className)
            assertEquals(TermuxCommand.BASH, kill.getStringExtra("com.termux.RUN_COMMAND_PATH"))
            assertTrue(kill.getBooleanExtra("com.termux.RUN_COMMAND_BACKGROUND", false))
            val arguments = kill.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS")
            assertTrue(arguments != null && arguments.size == 2)
            assertTrue("kill script must target the run directory: ${arguments!![1]}",
                arguments[1].contains(".rivet-runs/"))
            assertFalse("the kill run must not install a result callback",
                kill.hasExtra("com.termux.RUN_COMMAND_PENDING_INTENT"))
        } finally {
            Dispatchers.resetMain()
        }
    }
}
