package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.BackgroundLaunch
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

class ShizukuFileToolJiTTest {
    private fun call(name: String, arguments: String) = AgentToolCall("call", name, arguments)

    private fun executor(
        ready: Boolean = true,
        identity: String? = "adb_shell_uid_2000",
        files: (suspend (ShizukuFileCommand) -> String)? = null,
        shell: (suspend (String, String, Long, String?) -> BackgroundLaunch)? = null,
    ) = AgentToolExecutor(
        AgentToolExecutorTest.FakeWorkspace(),
        runShellUserCommand = { _, _, _ -> RuntimeCommandResult(0, sync = "not_started") },
        shellUserReady = { ready },
        shellIdentity = { identity },
        shizukuFile = files,
        spawnShellUserProcess = shell,
    )

    @Test fun schemaAdvertisesTheBoundFileService() {
        val tool = AgentToolExecutor.definitions.single { it.name == "shizuku_file" }
        val properties = tool.parameters.getValue("properties").jsonObject
        val action = properties.getValue("action").jsonObject
        assertTrue(action.toString().contains("delete"))
        assertTrue(tool.description.contains("Shizuku"))
        assertTrue(tool.description.contains("absolute"))
        assertFalse(tool.description.contains("not root", ignoreCase = true))
    }

    @Test fun unavailableShizukuRejectsBeforeApproval() = runTest {
        var called = 0
        val prepared = executor(ready = false, files = { called++; "{}" })
            .prepare(call("shizuku_file", """{"action":"delete","path":"/sdcard/Android/data/x"}"""))
        assertNull(prepared.approval)
        val result = prepared.execute()
        assertTrue(result.error)
        assertTrue(result.content.contains("shizuku_not_connected"))
        assertEquals(0, called)
    }

    @Test fun mutationsNeedApprovalAndUseTheBoundService() = runTest {
        val commands = mutableListOf<ShizukuFileCommand>()
        val prepared = executor(files = {
            commands += it
            """{"ok":true,"path":"${it.path}","bytes_written":4,"size":4}"""
        }).prepare(call("shizuku_file",
            """{"action":"write","path":"/sdcard/Android/data/com.mojang.minecraftpe/options.txt","content":"test"}"""))
        val approval = prepared.approval!!
        assertNotNull(approval)
        assertTrue(approval.detail.contains("/sdcard/Android/data/com.mojang.minecraftpe/options.txt"))
        assertTrue(approval.detail.contains("no Undo", ignoreCase = true))
        assertEquals(AgentToolEffect.ForegroundCommand, prepared.effect)
        assertEquals(BasicAutonomyRisk.Elevated, prepared.basicAutonomyRisk)
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.BasicYolo, prepared))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, prepared))
        val result = prepared.execute()
        assertFalse(result.content, result.error)
        assertEquals("write", commands.single().action)
        assertEquals("test", String(commands.single().content!!, Charsets.UTF_8))
        assertTrue(result.content, "\"bytes_written\":4" in result.content)
    }

    @Test fun readsDecodeTextAndStillAskForApproval() = runTest {
        val encoded = java.util.Base64.getEncoder().encodeToString("hello".toByteArray())
        val prepared = executor(files = {
            """{"ok":true,"path":"${it.path}","size":5,"offset":0,"bytes_read":5,"total_size":5,"truncated":false,"data":"$encoded"}"""
        }).prepare(call("shizuku_file", """{"action":"read","path":"/sdcard/a.txt"}"""))
        assertNotNull(prepared.approval)
        assertTrue(prepared.approval!!.title.contains("Read", ignoreCase = true))
        assertEquals(AgentToolEffect.ForegroundCommand, prepared.effect)
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.BasicYolo, prepared))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, prepared))
        val result = prepared.execute()
        assertFalse(result.content, result.error)
        val body = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("hello", body.getValue("text").jsonPrimitive.content)
        assertFalse(body.containsKey("data"))
        assertEquals("5", body.getValue("total_size").jsonPrimitive.content)
    }

    @Test fun serviceErrorsStayPlainAndActionable() = runTest {
        val prepared = executor(files = {
            """{"ok":false,"error":"permission_denied","detail":"Permission denied"}"""
        }).prepare(call("shizuku_file",
            """{"action":"delete","path":"/sdcard/Android/data/com.other.app"}"""))
        val result = prepared.execute()
        assertTrue(result.error)
        assertTrue(result.content, "device_file_permission_denied" in result.content)
        assertTrue(result.content, "Permission denied" in result.content)
    }

    @Test fun rootIdentityIsReportedTruthfullyByShellTools() = runTest {
        val result = executor(identity = "root_uid_0").prepare(
            call("run_command", """{"command":"id -u","shell_user":true}""")).execute()
        assertFalse(result.content, result.error)
        assertTrue(result.content, "\"shell_user\":\"root_uid_0\"" in result.content)
        assertTrue(result.content, "root_uid_0" in result.content)
        assertFalse(result.content, "Not root" in result.content)
    }

    @Test fun backgroundShellUsesShizukuAndApproval() = runTest {
        var spawned: String? = null
        val prepared = executor(shell = { command, cwd, _, _ ->
            spawned = "$command@$cwd"
            BackgroundLaunch("p1", "running", "", "", false, null, null)
        }).prepare(call("spawn_process",
            """{"command":"pm list packages","shell_user":true,"cwd":"/sdcard/Android/data"}"""))
        assertNotNull(prepared.approval)
        assertEquals(AgentToolEffect.PersistentProcess, prepared.effect)
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
        val result = prepared.execute()
        assertFalse(result.content, result.error)
        assertEquals("pm list packages@/sdcard/Android/data", spawned)
    }
}
