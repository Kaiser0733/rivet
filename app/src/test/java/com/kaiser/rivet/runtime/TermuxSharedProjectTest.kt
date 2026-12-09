package com.kaiser.rivet.runtime

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class TermuxSharedProjectTest {
    private lateinit var project: File
    private lateinit var home: File
    private lateinit var app: Context
    private lateinit var workspace: SafWorkspace
    private var starts = 0

    @Before fun setUp() {
        val base = RuntimeEnvironment.getApplication()
        home = Files.createTempDirectory(base.cacheDir.toPath(), "termux-home").toFile()
        project = Files.createTempDirectory(Environment.getExternalStorageDirectory().apply { mkdirs() }.toPath(), "Project ' ").toFile()
        val authority = "com.android.externalstorage.documents"
        val provider = Robolectric.buildContentProvider(LocalTreeForTermux::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }).get()
        provider.root = project
        val tree = DocumentsContract.buildTreeDocumentUri(authority, provider.id(project))
        base.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        workspace = SafWorkspace(base.contentResolver, tree)
        shadowOf(base.packageManager).installPackage(PackageInfo().apply {
            packageName = TermuxCommand.PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = TermuxCommand.PACKAGE }
        })
        app = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? {
                starts++
                val args = service.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS")!!
                val cwd = service.getStringExtra("com.termux.RUN_COMMAND_WORKDIR")?.takeIf(String::isNotEmpty)?.let(::File)
                val process = ProcessBuilder("bash", "-c", args[1].replace(TermuxCommand.BASH, "bash"))
                    .directory(cwd?.takeIf(File::isDirectory) ?: home).start()
                val out = process.inputStream.bufferedReader().readText()
                val err = process.errorStream.bufferedReader().readText()
                val reply = Bundle().apply {
                    putInt("exitCode", process.waitFor())
                    putString("stdout", out)
                    putString("stderr", err)
                }
                val receipt = service.getParcelableExtra<PendingIntent>("com.termux.RUN_COMMAND_PENDING_INTENT")!!
                TermuxResultReceiver().onReceive(this, Intent(shadowOf(receipt).savedIntent).putExtra("result", reply))
                return service.component
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        project.deleteRecursively()
        home.deleteRecursively()
    }

    private suspend fun run(command: String, cwd: String? = null, tree: SafWorkspace = workspace): JsonObject {
        val args = buildJsonObject { put("command", command); put("timeout_ms", 2500); cwd?.let { put("cwd", it) } }
        val call = AgentToolCall("id", "termux_command", args.toString())
        val result = TermuxBridge(app).prepare(call, tree) { error("No other grants") }.execute()
        return Json.parseToJsonElement(result.content).jsonObject
    }

    @Test fun fromSandboxToTermuxAndBackIncludingSameSizeEdits() = runBlocking {
        val output = WorkspacePath.parse("out.txt")
        workspace.createToolFile(WorkspacePath.parse("job.sh"),
            "cat \"\$RIVET_WORKSPACE/input.txt\" > out.txt && touch -r stamp out.txt")
        val input = WorkspacePath.parse("input.txt")
        val source = workspace.createToolFile(input, "first").snapshot!!
        workspace.createToolFile(output, "stale")
        project.resolve("stamp").createNewFile()
        val time = project.resolve("out.txt").lastModified()
        assertTrue(project.resolve("stamp").setLastModified(time))
        val mirror = WorkspaceMirror(app, workspace) { true }
        val local = mirror.prepare().worktree.resolve("out.txt")
        assertEquals("stale", local.readText())

        suspend fun step(expected: String) {
            val result = run("bash \"\$RIVET_WORKSPACE/job.sh\"")
            assertEquals(result.toString(), "0", result["exit_code"]?.jsonPrimitive?.content)
            assertEquals(project.path, result["workspace_path"]?.jsonPrimitive?.content)
            assertEquals(expected, workspace.readTextFile(output).text)
            assertEquals(time, project.resolve("out.txt").lastModified())
            mirror.prepare()
            assertEquals(expected, local.readText())
        }
        step("first")
        workspace.writeTextFile(input, "again", source.sha256)
        step("again")
        assertEquals(2, starts)
        assertFalse(home.resolve("out.txt").exists())
    }

    @Test fun aReadOnlyGrantDoesNotRunTheCommandWithTermuxWriteAccess() = runBlocking {
        app.contentResolver.releasePersistableUriPermission(workspace.tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val result = run("touch unauthorized")
        assertEquals(result.toString(), "termux_workspace_read_only", result["error"]?.jsonPrimitive?.content)
        assertEquals(0, starts)
        assertFalse(project.resolve("unauthorized").exists())
    }

    @Test fun privateAbsoluteCwdIsNotReportedAsTheProject() = runBlocking {
        val result = run("printf note > private.txt", home.path)
        assertTrue(result.toString(), result["workspace"]?.jsonPrimitive?.content.orEmpty().contains("Not shared"))
        assertEquals("note", home.resolve("private.txt").readText())
        assertFalse(project.resolve("private.txt").exists() || project.resolve(".rivet-termux").exists())
    }

    @Test fun losingTheSessionProjectDoesNotRunInHome() = runBlocking {
        val turn = TurnRunContext("session", workspace.tree.toString()).apply { workspaceId = null }
        val call = AgentToolCall("lost", "termux_command", """{"command":"touch wrong-folder","timeout_ms":2500}""")
        val result = withContext(turn) {
            TermuxBridge(app).prepare(call, null) { error("No grants") }.execute()
        }
        assertEquals(result.content, "workspace_unavailable",
            Json.parseToJsonElement(result.content).jsonObject["error"]?.jsonPrimitive?.content)
        assertEquals(0, starts)
        assertFalse(home.resolve("wrong-folder").exists())
    }

    @Test fun aDirtySandboxIsNotPassedOffAsACurrentWorkspace() = runBlocking {
        val mirror = WorkspaceMirror(app, workspace) { true }
        mirror.prepare().worktree.resolve("pending").writeText("not yet synced")
        val result = run("touch too-early")
        assertEquals(result.toString(), "sync_required", result["error"]?.jsonPrimitive?.content)
        assertEquals(0, starts)
        assertFalse(project.resolve("too-early").exists())
    }
}
