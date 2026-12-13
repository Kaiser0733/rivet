package com.kaiser.rivet.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.SafAgentWorkspace
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BuiltinShellJiTTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.shelltest", "root")
    private val turn = TurnRunContext("owner", tree.toString())
    private val waiting = CompletableDeferred<Unit>()
    private lateinit var executor: AgentToolExecutor
    private var starts = 0
    private var beforeSink: (suspend () -> Unit)? = null

    @Before fun setup() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        app.contentResolver.takePersistableUriPermission(tree, flags)
        val selection = WorkspaceSelection(app)
        selection.select(tree, flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        installShell(app, selection)
    }

    private fun installShell(app: Context, selection: WorkspaceSelection) {
        val runtime = RuntimeController(app, selection, ManagedProcesses())
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(
                command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit,
            ): CommandOutput {
                starts++
                onStarted()
                if (command == "hold") {
                    waiting.complete(Unit)
                    awaitCancellation()
                }
                // A real host shell, with an out-of-band stream in place of the Android FD.
                val channel = currentCoroutineContext().fold(null as OutputStream?) { old, element ->
                    element as? OutputStream ?: old
                }
                val side = File.createTempFile("host-state", ".pipe")
                try {
                    val builder = ProcessBuilder("/bin/sh", "-c", "exec 9>'${side.path}'\n$command")
                        .directory(File(cwd))
                    builder.environment().apply {
                        clear()
                        environment.forEach { put(it.substringBefore('='), it.substringAfter('=')) }
                        put("PATH", "/usr/bin:/bin")
                    }
                    val child = builder.start()
                    try {
                        assertTrue(child.waitFor(5, TimeUnit.SECONDS))
                        channel?.write(side.readBytes())
                        return CommandOutput(child.exitValue(), child.inputStream.bufferedReader().readText(),
                            child.errorStream.bufferedReader().readText(), false, false, false)
                    } finally {
                        child.destroyForcibly()
                    }
                } finally {
                    side.delete()
                }
            }
        }
        executor = AgentToolExecutor(SafAgentWorkspace(SafWorkspace(app.contentResolver, tree)),
            runCommand = { command, cwd, timeout ->
                beforeSink?.also { beforeSink = null }?.invoke()
                runtime.runCommand(command, cwd, timeout)
            })
    }

    private suspend fun prepare(command: String, cwd: String? = null) =
        executor.prepare(AgentToolCall("shell-$starts", "run_command", buildJsonObject {
            put("command", command)
            if (cwd != null) put("cwd", cwd)
        }.toString()))

    private suspend fun run(command: String, cwd: String? = null): String {
        val result = prepare(command, cwd).execute()
        assertFalse(result.content, result.error)
        return Json.parseToJsonElement(result.content).jsonObject.getValue("stdout").jsonPrimitive.content
    }

    @Test fun eachCommandStartsAtTheSelectedRootUnlessGivenAnExplicitCwd() = runBlocking(turn) {
        val root = run("pwd")
        run("mkdir sample && cd sample && export COLOR=green")
        assertEquals(root, run("pwd"))
        assertTrue(run("pwd", "sample").trim().endsWith("/sample"))
        assertEquals(root, run("pwd"))
    }

    @Test fun workspaceAndPwdUseTheSamePhysicalRootAfterResetAndInsideAFolder() = runBlocking(turn) {
        // Android can expose the same app storage as /data/user/0 and /data/data.
        val app = RuntimeEnvironment.getApplication()
        val storage = app.filesDir.toPath()
        val alias = Files.createSymbolicLink(app.cacheDir.toPath().resolve("logical-files"), storage)
        installShell(object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = alias.toFile()
        }, WorkspaceSelection(app))

        val paths = "printf '%s\\n' \"\$RIVET_WORKSPACE\" \"\$PWD\"; pwd -P"
        val root = run("pwd -P").trimEnd()
        assertTrue(root.startsWith("${storage.toRealPath()}/"))
        assertEquals(listOf(root, root, root), run(paths).trimEnd().lines())
        run("mkdir sample")
        val nested = listOf(root, "$root/sample", "$root/sample")
        assertEquals(nested, run(paths, "sample").trimEnd().lines())
        run("rivet-session")
        run("cd sample")
        assertEquals(nested, run(paths).trimEnd().lines())
        assertEquals(listOf(root, root, root), run("rivet-reset >/dev/null && $paths").trimEnd().lines())
    }

    @Test fun exportsDoNotFollowIndependentCallsEvenWithAnExplicitCwd() = runBlocking(turn) {
        run("mkdir sample; cd sample; export COLOR=green")
        assertEquals("unset", run("printf %s \"\${COLOR-unset}\""))
        assertEquals("unset", run("printf %s \"\${COLOR-unset}\"", "sample"))
    }

    @Test fun historyInACommandListIsNotThePlatformsDisabledFcAlias() = runBlocking(turn) {
        run("pwd")
        run("export COLOR=green; export SESSION_TOKEN=hidden")
        val history = run("command -v history >/dev/null && history | tail -n 2")
        assertTrue(history, "pwd" in history && "export" in history)
        assertFalse("green" in history || "hidden" in history)
        assertEquals("", run("history -c && history"))
        assertEquals("", run("history"))
    }

    @Test fun resetCanBeFoundAndRunInsideTheShell() = runBlocking(turn) {
        run("pwd")
        run("command -v rivet-reset && rivet-reset")
        assertEquals("", run("history"))
    }

    @Test fun unboundTurnExplainsOneOffControlsRatherThanFallingThroughToSystemShell() =
        runBlocking(TurnRunContext(null, tree.toString())) {
            assertTrue(run("history").contains("one-off"))
            assertTrue(run("rivet-reset").contains("one-off"))
            assertTrue(prepare("rivet-session").execute().error)
        }

    @Test fun sessionSurvivesOnlyItsOwnerAndResetCannotBeUndoneByReopening() = runBlocking(turn) {
        val sessions = ShellSessions()
        val route = com.kaiser.rivet.agent.ComposerRoutePin("one", "model", "pin")
        fun reopen(owner: String = "owner", model: String = "model") =
            TurnRunContext(owner, tree.toString()).also {
                it.shell = sessions.bind(owner, tree.toString(), "grant", route.copy(modelId = model),
                    com.kaiser.rivet.agent.AutonomyMode.Ask)
            }
        val root = run("pwd")
        withContext(reopen()) {
            run("command -v rivet-session")
            run("rivet-session")
            run("mkdir sample; cd sample; export COLOR=green")
        }
        withContext(reopen("other")) {
            assertEquals("", run("history"))
            assertEquals(root, run("pwd"))
            assertEquals("", run("printf %s \"\$COLOR\""))
        }
        withContext(reopen()) {
            assertTrue(run("pwd").trim().endsWith("/sample"))
            assertEquals("green", run("printf %s \"\$COLOR\""))
            assertEquals("unset", run("rivet-reset >/dev/null && printf %s \"\${COLOR-unset}\""))
        }
        withContext(reopen()) {
            assertEquals("", run("history"))
            assertEquals(root, run("pwd"))
            assertEquals("", run("printf %s \"\$COLOR\""))
            run("cd sample; export COLOR=blue")
            assertEquals(root, run("pwd"))
            assertEquals("", run("printf %s \"\$COLOR\""))
            run("rivet-session")
            run("cd sample; export COLOR=red")
        }
        for (model in listOf("other", "model")) withContext(reopen(model = model)) {
            assertEquals(root, run("pwd"))
            assertEquals("", run("printf %s \"\$COLOR\""))
        }
    }

    @Test fun omittedFolderAndExportsSurviveButApprovalPinsTheExactTarget() = runBlocking(turn) {
        run("rivet-session")
        run("mkdir sample && cd sample && export COLOR='dark green'")
        val reviewed = prepare("pwd")
        assertTrue(reviewed.approval?.detail.orEmpty().contains("In folder: sample"))
        assertTrue(reviewed.validateTarget())
        assertEquals("dark green", run("printf %s \"\$COLOR\""))
        assertTrue(run("pwd").trim().endsWith("/sample"))
        assertFalse(run("pwd", ".").trim().endsWith("/sample"))
        assertFalse(reviewed.validateTarget())
        run("unset COLOR")
        assertEquals("unset", run("printf %s \"\${COLOR-unset}\""))
    }

    @Test fun aDifferentExportBeforeTheLeaseInvalidatesTheEarlierApproval() = runBlocking(turn) {
        run("rivet-session")
        val pending = prepare("pwd")
        beforeSink = { run("export COLOR=red") }
        try {
            pending.execute()
            fail("stale approval ran against a different environment")
        } catch (rejected: ActionNoLongerAuthorized) {
            assertEquals("approval_changed", rejected.code)
        }
        assertEquals(2, starts)
    }

    @Test fun historyIsPrivateRedactedAndResettable() = runBlocking(turn) {
        run("rivet-session")
        run("pwd")
        run("export TRAIN=demo CLOCK=day; export API_TOKEN=do-not-clone; export GIT_CONFIG_COUNT=99")
        val history = run("history")
        assertTrue(history, "pwd" in history && "export" in history)
        assertFalse("do-not-clone" in history || "demo" in history)
        assertEquals("demo:day::", run("printf '%s:%s:%s:%s' \"\$TRAIN\" \"\$CLOCK\" \"\$API_TOKEN\" \"\$GIT_CONFIG_COUNT\""))
        withContext(TurnRunContext("other", tree.toString())) {
            assertEquals("", run("history"))
            assertEquals("", run("printf %s \"\$TRAIN\""))
        }
        assertEquals("demo", run("printf %s \"\$TRAIN\""))
        run("rivet-reset")
        assertEquals("", run("history"))
        assertEquals("", run("printf %s \"\$TRAIN\""))
    }

    @Test fun unsuccessfulOrEscapedCommandsCannotReplaceGoodState() = runBlocking(turn) {
        run("rivet-session")
        run("export COLOR=blue")
        assertTrue(prepare("export COLOR=red; false").execute().error)
        run("cd /; export COLOR=outside")
        assertEquals("blue", run("printf %s \"\$COLOR\""))
        run("mkdir stale; cd stale")
        run("rmdir stale", "")
        val count = starts
        val refusal = prepare("pwd").execute()
        assertTrue(refusal.content, refusal.error)
        assertEquals(count, starts)
        run("rivet-reset")
        assertTrue(run("pwd").isNotBlank())
    }

    @Test fun overlappingOwnerCannotRaceAndStopDoesNotPublishPartialState() = runBlocking(turn) {
        run("rivet-session")
        run("export COLOR=blue")
        val active = async { run("hold") }
        try {
            withTimeout(5000) { waiting.await() }
            val other = prepare("export COLOR=red").execute()
            assertTrue(other.content, other.error && "shell_busy" in other.content)
            assertEquals(3, starts)
        } finally {
            active.cancelAndJoin()
        }
        assertEquals("blue", run("printf %s \"\$COLOR\""))
    }
}
