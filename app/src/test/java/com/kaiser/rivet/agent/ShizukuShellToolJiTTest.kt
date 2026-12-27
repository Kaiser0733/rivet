package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.RuntimeCommandResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuShellToolJiTTest {
    private fun call(arguments: String) = AgentToolCall("shell", "run_command", arguments)

    @Test
    fun schemaMakesShellUserOptInAndTruthful() {
        val tool = AgentToolExecutor.definitions.single { it.name == "run_command" }
        val shell = tool.parameters.getValue("properties").jsonObject
            .getValue("shell_user").jsonObject
        assertEquals("boolean", shell.getValue("type").jsonPrimitive.content)
        val description = shell.getValue("description").jsonPrimitive.content
        assertFalse(description.contains("not root", ignoreCase = true))
        assertTrue(description.contains("root", ignoreCase = true))
        assertTrue(description.contains("approval", ignoreCase = true))
        assertTrue(tool.description.contains("shell_user=true"))
        assertTrue(tool.description.contains("Shizuku"))
    }

    @Test
    fun unavailableShizukuRejectsBeforeApprovalOrExecution() = runTest {
        var normal = 0
        var shell = 0
        val executor = AgentToolExecutor(
            AgentToolExecutorTest.FakeWorkspace(),
            runCommand = { _, _, _ ->
                normal++
                RuntimeCommandResult(0, sync = "ok")
            },
            runShellUserCommand = { _, _, _ ->
                shell++
                RuntimeCommandResult(0, sync = "not_started")
            },
            shellUserReady = { false },
        )
        val prepared = executor.prepare(call(
            """{"command":"ls /sdcard/Android/data","shell_user":true}"""))
        assertNull(prepared.approval)
        val result = prepared.execute()
        assertTrue(result.error)
        assertTrue(result.content.contains("shizuku_not_connected"))
        assertTrue(result.content.contains("Settings → Phone access → Shizuku"))
        assertEquals(0, normal)
        assertEquals(0, shell)
    }

    @Test
    fun shellUserCommandStillGoesThroughApprovalModes() = runTest {
        var normal = 0
        var shell = 0
        val seen = mutableListOf<String>()
        val executor = AgentToolExecutor(
            AgentToolExecutorTest.FakeWorkspace(),
            runCommand = { _, _, _ ->
                normal++
                RuntimeCommandResult(0, sync = "ok")
            },
            runShellUserCommand = { command, cwd, _ ->
                shell++
                seen += command
                seen += cwd
                RuntimeCommandResult(0, "uid=2000\n", sync = "not_started")
            },
            shellUserReady = { true },
        )
        val prepared = executor.prepare(call(
            """{"command":"pwd","cwd":"/sdcard/Android/data/com.mojang.minecraftpe","shell_user":true}"""))
        assertNotNull(prepared.approval)
        assertEquals(AgentToolEffect.ForegroundCommand, prepared.effect)
        assertEquals(BasicAutonomyRisk.Elevated, prepared.basicAutonomyRisk)
        assertFalse(prepared.approval!!.detail.contains("not root", ignoreCase = true))
        assertTrue(prepared.approval!!.detail.contains("Shizuku"))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.BasicYolo, prepared))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, prepared))

        val result = prepared.execute()
        assertFalse(result.error)
        assertEquals(0, normal)
        assertEquals(1, shell)
        assertEquals("/sdcard/Android/data/com.mojang.minecraftpe", seen[1])
        val body = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("adb_shell_uid_2000", body.getValue("shell_user").jsonPrimitive.content)
        val note = body.getValue("shell_user_note").jsonPrimitive.content
        assertFalse(note.contains("Not root"))
        assertTrue(note.contains("Shizuku"))
        assertTrue(note.contains("project mirror"))
    }

    @Test
    fun shellUserAllowsAbsoluteCwdAndRejectsTraversal() = runTest {
        val seen = mutableListOf<String>()
        val executor = AgentToolExecutor(
            AgentToolExecutorTest.FakeWorkspace(),
            runShellUserCommand = { _, cwd, _ ->
                seen += cwd
                RuntimeCommandResult(0, sync = "not_started")
            },
            shellUserReady = { true },
        )
        val bad = executor.prepare(call(
            """{"command":"ls","cwd":"/sdcard/../data","shell_user":true}"""))
        assertNull(bad.approval)
        val badResult = bad.execute()
        assertTrue(badResult.error)
        assertTrue(badResult.content.contains("invalid_arguments"))

        val relative = executor.prepare(call(
            """{"command":"ls","cwd":"Android/data","shell_user":true}"""))
        assertNotNull(relative.approval)
        assertFalse(relative.execute().error)
        assertEquals(listOf("Android/data"), seen)
    }

    @Test
    fun shellModeExposesSystemCommandsThroughApproval() = runTest {
        val executor = AgentToolExecutor(
            AgentToolExecutorTest.FakeWorkspace(),
            runShellUserCommand = { _, _, _ -> RuntimeCommandResult(0, sync = "not_started") },
            shellUserReady = { true },
        )
        val shell = executor.prepare(call("""{"command":"pm list packages","shell_user":true}"""))
        assertNotNull(shell.approval)
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, shell))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.BasicYolo, shell))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, shell))

        val normal = executor.prepare(call("""{"command":"pm list packages"}"""))
        assertEquals(ApprovalDecision.Blocked("unsupported_system_management"),
            ApprovalPolicy.decide(AutonomyMode.Yolo, normal))
    }
}
