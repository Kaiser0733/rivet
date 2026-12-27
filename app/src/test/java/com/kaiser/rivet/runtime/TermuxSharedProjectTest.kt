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
import com.kaiser.rivet.agent.ActionAuthority
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.SafAgentWorkspace
import com.kaiser.rivet.workspace.WorkspaceSelection
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import org.robolectric.shadows.ShadowEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class TermuxSharedProjectTest {
    private lateinit var project: File
    private lateinit var home: File
    private lateinit var app: Context
    private lateinit var workspace: SafWorkspace
    private var starts = 0
    private var longestRequest = 0
    private var longestReply = 0
    private var denyTermux = false
    private var beforeCallback: (Bundle) -> Unit = {}
    private val shellMounts = linkedMapOf<String, String>()
    private var sandboxCommandStarted: suspend () -> Unit = {}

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
                if (denyTermux) throw SecurityException("RUN_COMMAND permission not granted")
                val receipt = service.getParcelableExtra<PendingIntent>(
                    "com.termux.RUN_COMMAND_PENDING_INTENT") ?: return service.component
                starts++
                val args = service.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS")!!
                val cwd = service.getStringExtra("com.termux.RUN_COMMAND_WORKDIR")?.takeIf(String::isNotEmpty)?.let(::File)
                val script = shellMounts.entries.fold(args[1].replace(TermuxCommand.BASH, "bash")) { text, (logical, physical) ->
                    text.replace("$logical/", "$physical/")
                }
                val process = ProcessBuilder("bash", "-c", script)
                    .directory(cwd?.takeIf(File::isDirectory) ?: home).apply { environment()["HOME"] = home.path }.start()
                val out = process.inputStream.bufferedReader().readText()
                val err = process.errorStream.bufferedReader().readText()
                val reply = Bundle().apply {
                    putInt("exitCode", process.waitFor())
                    putString("stdout", out)
                    putString("stderr", err)
                }
                longestRequest = maxOf(longestRequest, args[1].toByteArray().size)
                longestReply = maxOf(longestReply, out.toByteArray().size)
                beforeCallback(reply)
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

    private fun grantedTree(authority: String, folder: File, providerRoot: File = project): SafWorkspace {
        val info = ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        val provider = Robolectric.buildContentProvider(LocalTreeForTermux::class.java).create(info).get()
        provider.root = providerRoot
        val uri = DocumentsContract.buildTreeDocumentUri(authority, provider.id(folder))
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return SafWorkspace(app.contentResolver, uri)
    }

    private suspend fun executor(active: SafWorkspace, grant: SafWorkspace, bridgeProject: SafWorkspace? = active): AgentToolExecutor {
        val selection = WorkspaceSelection(app)
        selection.select(active.tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val runtime = RuntimeController(app, selection)
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?, onChunk: ((Boolean, ByteArray, Int) -> Unit)?,
                onStarted: () -> Unit): CommandOutput {
                onStarted()
                sandboxCommandStarted()
                val process = ProcessBuilder("bash", "-c", command).directory(File(cwd)).start()
                val out = process.inputStream.bufferedReader().readText()
                val err = process.errorStream.bufferedReader().readText()
                return CommandOutput(process.waitFor(), out, err, false, false, false)
            }
        }
        val bridge = TermuxBridge(app, runtime)
        return AgentToolExecutor(SafAgentWorkspace(active), runCommand = runtime::runCommand,
            prepareTermuxCommand = { call -> bridge.prepare(call, bridgeProject) { id -> check(id == "data"); grant } })
    }

    private suspend fun AgentToolExecutor.call(name: String, command: String, cwd: String? = null): JsonObject {
        val args = buildJsonObject { put("command", command); cwd?.let { put("cwd", it) } }
        val result = prepare(AgentToolCall("id", name, args.toString())).execute()
        return Json.parseToJsonElement(result.content).jsonObject
    }

    private suspend fun checkedTerminal(tool: String, command: String, approve: Boolean = true): JsonObject {
        val executor = executor(workspace, workspace)
        val args = buildJsonObject { put("command", command); put("cwd", "data set") }
        val call = AgentToolCall("paired", tool, args.toString())
        var approved = 0
        var requests = 0
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call)) else AgentResponse(text = "Done")
            },
            prepareTool = executor::prepare,
            requestApproval = { request ->
                assertEquals(call, request.call)
                assertTrue(request.dangerous)
                assertTrue(request.reviewAtGrant?.invoke() != false)
                approved++
                if (approve) requireNotNull(request.actionReview).attest { true }
                approve
            },
            actionAuthority = ActionAuthority({ true }, { true }),
        ).run(listOf(AgentMessage.user("Check the selected folder")),
            AgentToolExecutor.definitions + TermuxBridge.definition)
        assertEquals(1, approved)
        assertEquals(2, requests)
        val result = run.messages.flatMap { it.toolResults }.single()
        assertEquals(result.content, !approve, result.error)
        return Json.parseToJsonElement(result.content).jsonObject
    }

    @Test fun pairedProjectCommandsUseTheChosenFolderAndRespectDenial() = runBlocking {
        val nested = project.resolve("data set").apply { mkdir() }
        nested.resolve("source.txt").writeText("नमस्ते\n")
        for (tool in listOf("run_command", "termux_command")) {
            checkedTerminal(tool, "printf refused > denied", approve = false)
            assertFalse(nested.resolve("denied").exists())
            val receipt = checkedTerminal(tool, "cat source.txt > $tool.txt && cat $tool.txt")
            assertEquals("0", receipt.getValue("exit_code").jsonPrimitive.content)
            assertEquals("नमस्ते", receipt.getValue("stdout").jsonPrimitive.content.trim())
            assertEquals("नमस्ते\n", nested.resolve("$tool.txt").readText())
            assertFalse(project.resolve("$tool.txt").exists())
        }
        assertEquals(1, starts)
    }

    @Test fun pairedPythonPreflightReadsLocalDataAndSavesTheSameResult() = runBlocking {
        val nested = project.resolve("data set").apply { mkdir() }
        nested.resolve("scores.csv").writeText("row,value\nA,4\nB,7\n")
        nested.resolve("check.py").writeText("""
            import csv
            with open('scores.csv', newline='') as f:
                rows = list(csv.DictReader(f))
            assert len(rows) == 2 and all(row['value'].isdecimal() for row in rows)
            print(sum(int(row['value']) for row in rows))
        """.trimIndent())
        for (tool in listOf("run_command", "termux_command")) {
            val receipt = checkedTerminal(tool, "python3 -I check.py > $tool.txt && cat $tool.txt")
            assertEquals("0", receipt.getValue("exit_code").jsonPrimitive.content)
            assertEquals("11", receipt.getValue("stdout").jsonPrimitive.content.trim())
            assertEquals("11\n", nested.resolve("$tool.txt").readText())
        }
        assertEquals(1, starts)
    }

    @Test fun primaryDocumentsRoundTripWhenTheHostTempDirectoryIsASymlink() = runBlocking {
        val oldVolume = Environment.getExternalStorageDirectory()
        val disk = home.resolve("physical/nested/volume").apply { mkdirs() }
        val link = Files.createSymbolicLink(home.resolve("logical-volume").toPath(), disk.toPath())
        ShadowEnvironment.setExternalStorageDirectory(link)
        try {
            val chosen = link.resolve("project").toFile().apply { mkdir() }
            val tree = grantedTree("test.linked.volume", chosen, chosen)
            val path = WorkspacePath.parse("proof.txt")
            tree.createToolFile(path, "same document")
            assertEquals("same document", disk.resolve("project/proof.txt").readText())
            assertEquals("same document", tree.readTextFile(path).text)
        } finally {
            ShadowEnvironment.setExternalStorageDirectory(oldVolume.toPath())
            Files.delete(link)
        }
    }

    @Test fun reopenedUnboundChatDoesNotWriteToTermuxHomeAndExplainsHowToBindItsOwnFolder() = runBlocking {
        val db = CodingSessions(app)
        val id = requireNotNull(db.create(null).id)
        val history = listOf(AgentMessage.user("keep this conversation"))
        db.save(history, false, id)
        val reopened = CodingSessions(app).load(id)
        assertNull(reopened.workspaceId)
        val call = AgentToolCall("cmd", "termux_command", """{"command":"echo stray > stray","timeout_ms":2500}""")
        val result = withContext(TurnRunContext(id, reopened.workspaceId)) {
            TermuxBridge(app).prepare(call, null) { error("No grants") }.execute()
        }
        assertFalse("unbound tool wrote into a different workspace", home.resolve("stray").exists())
        assertEquals(0, starts)
        val wire = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("termux_workspace_not_shared", wire["error"]?.jsonPrimitive?.content)
        assertTrue(wire.toString(), wire.getValue("required_action").jsonPrimitive.content.contains("Move this chat"))
        assertEquals(history, CodingSessions(app).load(id).messages)
    }

    @Test fun sharedStorageAliasRoundTripsTenTimesInTheSameReopenedChat() = runBlocking {
        val db = CodingSessions(app)
        val id = requireNotNull(db.create(null).id)
        val history = listOf(AgentMessage.user("retain me"))
        db.save(history, false, id)
        // Projects → Move this chat updates this row, not a newly created conversation.
        db.setWorkspace(id, workspace.tree.toString())
        val chatIds = db.list().map { it.id }
        val file = WorkspacePath.parse("input")
        var version = workspace.createToolFile(file, "0").snapshot!!.sha256
        val sub = project.resolve("scripts").apply { mkdir() }
        val primary = Environment.getExternalStorageDirectory()
        for (n in 1..10) {
            val restored = CodingSessions(app).load(id)
            assertEquals(history, restored.messages)
            assertEquals(workspace.tree.toString(), restored.workspaceId)
            val active = WorkspaceSelection(app).openTree(android.net.Uri.parse(restored.workspaceId))
            version = active.writeTextFile(file, n.toString(), version).sha256
            val alias = if (n % 2 == 1) "/sdcard" else "/storage/self/primary"
            val receipt = run("cat \"\$RIVET_WORKSPACE/input\" > reply; pwd", "$alias/${sub.relativeTo(primary).path}", active)
            assertEquals(receipt.toString(), project.path, receipt["workspace_path"]?.jsonPrimitive?.content)
            assertEquals(sub.canonicalPath, receipt.getValue("stdout").jsonPrimitive.content.trim())
            assertEquals(n.toString(), workspace.readTextFile(WorkspacePath.parse("scripts/reply")).text)
        }
        assertEquals(chatIds, CodingSessions(app).list().map { it.id })
        assertFalse(home.resolve("reply").exists())
        assertEquals(setOf("reply", ".rivet-termux"), sub.list()!!.toSet())
    }

    @Test fun aFailedHandshakeNeverAdvertisesTheCandidateAsASharedPath() = runBlocking {
        beforeCallback = {
            project.resolve(".rivet-termux").listFiles()!!.single().resolve("access.txt").writeText("not acknowledged")
        }
        val receipt = run("printf completed")
        assertEquals(receipt.toString(), "termux_workspace_unconfirmed", receipt["error"]?.jsonPrimitive?.content)
        assertFalse(receipt.toString(), listOf("workspace_path", "file_tool_root", "output_path", "exit_code").any(receipt::containsKey))
        assertEquals("", receipt.getValue("stdout").jsonPrimitive.content)
    }

    private fun termuxTree(data: File, chosen: File, owner: String = TermuxCommand.PACKAGE,
                           privateMount: String? = null): SafWorkspace {
        val authority = "com.termux.documents"
        val termux = ApplicationInfo().apply { packageName = owner; dataDir = privateMount ?: data.path }
        val info = ProviderInfo().apply {
            this.authority = authority
            packageName = owner
            applicationInfo = termux
            name = "com.termux.filepicker.TermuxDocumentsProvider"
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = owner; applicationInfo = termux; providers = arrayOf(info)
        })
        val provider = Robolectric.buildContentProvider(LocalTreeForTermux::class.java).create(info).get()
        provider.root = chosen
        provider.termuxIds = true
        if (privateMount != null) {
            provider.termuxDataMount = privateMount to data
            shellMounts[privateMount] = data.path
        }
        val tree = DocumentsContract.buildTreeDocumentUri(authority, provider.id(chosen))
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return SafWorkspace(app.contentResolver, tree)
    }

    @Test fun aSelectedTermuxHomeSubfolderUsesTheOriginalFilesNotAPrivateCheckout() = runBlocking {
        val data = project.resolve("termux-app")
        val chosen = data.resolve("files/home/chess").apply { mkdirs() }
        val active = termuxTree(data, chosen)
        chosen.resolve("data").writeBytes(ByteArray(64 * 1024))
        for (n in 1..2) {
            active.createToolFile(WorkspacePath.parse("input$n"), "value$n")
            val receipt = run("cat input$n > output; wc -c < data", tree = active)
            assertEquals(receipt.toString(), chosen.path, receipt["workspace_path"]?.jsonPrimitive?.content)
            assertEquals("65536", receipt.getValue("stdout").jsonPrimitive.content.trim())
            assertEquals("value$n", active.readTextFile(WorkspacePath.parse("output")).text)
        }
        assertFalse(home.listFiles().orEmpty().any { it.name.startsWith(".rivet-sync-") })
    }

    private fun termuxSharedShortcut(target: File = Environment.getExternalStorageDirectory()): SafWorkspace {
        val data = home.resolve("termux-data")
        val storage = data.resolve("files/home/storage").apply { mkdirs() }
        val link = Files.createSymbolicLink(storage.resolve("shared").toPath(), target.toPath()).toFile()
        val primary = Environment.getExternalStorageDirectory()
        for (alias in listOf("/sdcard", "/storage/self/primary")) shellMounts[alias] = primary.path
        val privateMount = "/data/user/0/com.termux"
        shellMounts["/data/data/com.termux"] = data.path
        // The provider and Bash can access the selection, while Rivet cannot
        // canonically resolve its document ID from the app process.
        assertFalse(File(privateMount).exists())
        return termuxTree(data, link.resolve(project.name), privateMount = privateMount)
    }

    @Test fun aTermuxStorageShortcutAndAndroidCwdAliasesUseTheSameSharedFolder() = runBlocking {
        val shortcut = termuxSharedShortcut()
        val tools = executor(shortcut, shortcut)
        val input = WorkspacePath.parse("input")
        var stamp = shortcut.createToolFile(input, "empty").snapshot!!.sha256
        val aliases = listOf("/sdcard", "/storage/self/primary", "/data/data/com.termux/files/home/storage/shared")
        for ((index, alias) in aliases.withIndex()) {
            val value = "revision-$index"
            stamp = shortcut.writeTextFile(input, value, stamp).sha256
            val receipt = tools.call("termux_command", "cat input > reply; pwd -P", "$alias/${project.name}")
            assertEquals(receipt.toString(), project.path, receipt["workspace_path"]?.jsonPrimitive?.content)
            assertEquals(".", receipt["file_tool_root"]?.jsonPrimitive?.content)
            assertEquals(project.canonicalPath, receipt["stdout"]?.jsonPrimitive?.content?.trim())
            assertEquals(value, workspace.readTextFile(WorkspacePath.parse("reply")).text)
        }
    }

    @Test fun aTermuxShortcutGrantCannotWriteDuringADeviceStorageSandboxCommand() = runBlocking {
        val shortcut = termuxSharedShortcut()
        // The Termux turn does not supply an active project: the overlapping
        // external storage URI must be discovered among the persisted grants.
        val tools = executor(workspace, shortcut, bridgeProject = null)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        sandboxCommandStarted = { entered.complete(Unit); release.await() }
        val writer = async { tools.call("run_command", "printf sandbox > kept") }
        val blocked = try {
            withTimeout(15_000) {
                entered.await()
                tools.call("termux_command", "printf wrong > stray", "grants/data")
            }
        } finally {
            release.complete(Unit)
        }
        assertEquals("0", writer.await()["exit_code"]?.jsonPrimitive?.content)
        assertEquals(blocked.toString(), "termux_workspace_busy", blocked["error"]?.jsonPrimitive?.content)
        assertEquals(0, starts)
        assertFalse(project.resolve("stray").exists())
        assertEquals("sandbox", project.resolve("kept").readText())
        val retry = tools.call("termux_command", "printf termux > kept", "grants/data")
        assertEquals(retry.toString(), project.path, retry["workspace_path"]?.jsonPrimitive?.content)
        assertEquals("termux", tools.call("run_command", "cat kept")["stdout"]?.jsonPrimitive?.content)
    }

    @Test fun aRetargetedTermuxStorageShortcutCannotRunTheUserCommand() = runBlocking {
        val wrongVolume = home.resolve("different-volume").apply { mkdir() }
        val other = wrongVolume.resolve(project.name).apply { mkdir() }
        val result = run("touch not-on-either-volume", tree = termuxSharedShortcut(wrongVolume))
        assertEquals(result.toString(), "termux_workspace_alias_mismatch", result["error"]?.jsonPrimitive?.content)
        assertFalse("workspace_path" in result || "file_tool_root" in result)
        assertFalse(other.resolve("not-on-either-volume").exists() || project.resolve("not-on-either-volume").exists())
    }

    @Test fun anUnrecognizedTermuxSymlinkRootCannotRunTheUserCommand() = runBlocking {
        val data = home.resolve("termux-data")
        val other = data.resolve("files/home/other").apply { mkdirs() }
        val shortcut = Files.createSymbolicLink(other.resolveSibling("shortcut").toPath(), other.toPath()).toFile()
        val result = run("touch must-not-run", tree = termuxTree(data, shortcut, privateMount = "/data/user/98765/com.termux"))
        assertEquals(result.toString(), "termux_workspace_alias_mismatch", result["error"]?.jsonPrimitive?.content)
        assertFalse("workspace_path" in result || other.resolve("must-not-run").exists())
    }

    private fun mountTermuxAlias(path: String, target: File, subfolder: String? = null): SafWorkspace {
        val data = home.resolve("alias-data")
        val shortcut = data.resolve("files/home/$path").also { check(it.parentFile!!.mkdirs()) }
        Files.createSymbolicLink(shortcut.toPath(), target.toPath())
        val primary = Environment.getExternalStorageDirectory()
        for (alias in listOf("/sdcard", "/storage/self/primary")) shellMounts[alias] = primary.path
        shellMounts["/data/data/com.termux"] = data.path
        val picked = subfolder?.let(shortcut::resolve) ?: shortcut
        return termuxTree(data, picked, privateMount = "/data/user/0/com.termux")
    }

    private suspend fun assertSharedCommand(receipt: JsonObject, folder: File, files: SafWorkspace) {
        assertEquals(receipt.toString(), folder.path, receipt["workspace_path"]?.jsonPrimitive?.content)
        assertEquals(receipt.toString(), ".", receipt["file_tool_root"]?.jsonPrimitive?.content)
        assertEquals(receipt.toString(), "0", receipt["exit_code"]?.jsonPrimitive?.content)
        assertFalse(receipt.toString(), "workspace" in receipt || "error" in receipt)
        val output = WorkspacePath.parse(receipt.getValue("output_path").jsonPrimitive.content)
        assertEquals(receipt["stdout"]?.jsonPrimitive?.content, files.readTextFile(output).text)
        val token = output.parent()
        assertEquals("seen:${token.name}\n", files.readTextFile(token.child("access.txt")).text)
    }

    private fun assertAliasRefusal(receipt: JsonObject) {
        assertEquals(receipt.toString(), "termux_workspace_alias_mismatch", receipt["error"]?.jsonPrimitive?.content)
        assertFalse(receipt.toString(), "workspace" in receipt)
        assertTrue(receipt.toString(), receipt["required_action"]?.jsonPrimitive?.content.orEmpty().isNotBlank())
        assertNoWorkspaceProof(receipt)
    }

    private suspend fun whileSandboxWrites(
        tools: AgentToolExecutor,
        action: suspend () -> JsonObject,
    ): JsonObject = coroutineScope {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        sandboxCommandStarted = { entered.complete(Unit); release.await() }
        val writer = async { tools.call("run_command", "printf sandbox > kept") }
        val receipt = try {
            withTimeout(15_000) {
                entered.await()
                assertFalse("sandbox command no longer owns the workspace", writer.isCompleted)
                action()
            }
        } finally {
            release.complete(Unit)
            sandboxCommandStarted = {}
        }
        val finished = writer.await()
        assertEquals(finished.toString(), "0", finished["exit_code"]?.jsonPrimitive?.content)
        receipt
    }

    private data class DownloadProject(val folder: File, val external: SafWorkspace, val picked: SafWorkspace) {
        val alias get() = "/sdcard/Download/${folder.name}"
    }

    private fun downloadProject(redirect: File? = null): DownloadProject {
        val downloads = Environment.getExternalStorageDirectory().resolve("Download").apply { check(isDirectory || mkdirs()) }
        val folder = downloads.resolve(project.name).apply { check(mkdir()) }
        val external = grantedTree(workspace.tree.authority!!, folder, providerRoot = folder)
        val picked = mountTermuxAlias("storage/downloads", downloads, folder.name)
        if (redirect != null) {
            check(redirect.resolve(folder.name).mkdir())
            val link = home.resolve("alias-data/files/home/storage/downloads").toPath()
            Files.delete(link)
            Files.createSymbolicLink(link, redirect.toPath())
        }
        return DownloadProject(folder, external, picked)
    }

    @Test fun downloadsShortcutWithExplicitStorageCwdsSharesFilesAndProof() = runBlocking {
        val (folder, external, picked) = downloadProject()
        val tools = executor(external, picked, bridgeProject = picked)
        picked.createToolFile(WorkspacePath.parse("seed"), "hello from SAF")
        val suffix = "Download/${folder.name}"
        val paths = listOf("/sdcard/$suffix", "/storage/self/primary/$suffix", folder.path)
        for ((index, cwd) in paths.withIndex()) {
            val name = "reply-$index"
            val receipt = tools.call("termux_command", "cat seed > $name && pwd -P", cwd)
            assertSharedCommand(receipt, folder, external)
            assertEquals(folder.canonicalPath, receipt["stdout"]?.jsonPrimitive?.content?.trim())
            assertEquals("hello from SAF", external.readTextFile(WorkspacePath.parse(name)).text)
        }
    }

    @Test fun downloadsShortcutCwdCannotWriteDuringDeviceStorageSandboxCommand() = runBlocking {
        val (folder, external, picked) = downloadProject()
        val tools = executor(external, picked, bridgeProject = picked)
        val cwd = "/sdcard/Download/${folder.name}"
        val blocked = whileSandboxWrites(tools) {
            tools.call("termux_command", "touch unguarded-write", cwd)
        }
        assertFalse(blocked.toString(), folder.resolve("unguarded-write").exists())
        assertEquals(blocked.toString(), "termux_workspace_busy", blocked["error"]?.jsonPrimitive?.content)
        assertNoWorkspaceProof(blocked)
        assertEquals("sandbox", folder.resolve("kept").readText())
        val retried = tools.call("termux_command", "printf termux > kept", cwd)
        assertSharedCommand(retried, folder, external)
        assertEquals("termux", tools.call("run_command", "cat kept")["stdout"]?.jsonPrimitive?.content)
    }

    @Test fun deviceStorageBindingSharesAKnownTermuxDownloadAliasWithTheSameLock() = runBlocking {
        val (folder, external, picked) = downloadProject()
        val tools = executor(external, picked)
        val suffix = "files/home/storage/downloads/${folder.name}"
        val blocked = whileSandboxWrites(tools) {
            tools.call("termux_command", "touch reverse-download-write", "/data/data/com.termux/$suffix")
        }
        assertFalse(blocked.toString(), folder.resolve("reverse-download-write").exists())
        assertEquals(blocked.toString(), "termux_workspace_busy", blocked["error"]?.jsonPrimitive?.content)
        assertNoWorkspaceProof(blocked)
        assertEquals("sandbox", folder.resolve("kept").readText())
        val cwd = "/data/user/0/com.termux/$suffix"
        val receipt = tools.call("termux_command", "printf reverse > kept && pwd -P", cwd)
        assertSharedCommand(receipt, folder, external)
        assertEquals(folder.canonicalPath, receipt["stdout"]?.jsonPrimitive?.content?.trim())
        assertEquals("reverse", tools.call("run_command", "cat kept")["stdout"]?.jsonPrimitive?.content)
    }

    @Test fun retargetedDownloadsShortcutWithExplicitCwdStopsBeforePayload() = runBlocking {
        val other = home.resolve("different-downloads").apply { check(mkdir()) }
        val fixture = downloadProject(other)
        val tools = executor(fixture.external, fixture.picked, bridgeProject = fixture.picked)
        val receipt = tools.call("termux_command", "touch retargeted-write", fixture.alias)
        assertFalse(receipt.toString(), fixture.folder.resolve("retargeted-write").exists())
        assertFalse(receipt.toString(), other.resolve(fixture.folder.name).resolve("retargeted-write").exists())
        assertAliasRefusal(receipt)
    }

    @Test fun unknownTermuxPickerSymlinkRefusesExplicitPublicAndPhysicalCwds() = runBlocking {
        val picked = mountTermuxAlias("projects", project)
        val tools = executor(workspace, picked, bridgeProject = picked)
        val paths = listOf("/sdcard/${project.name}", "/storage/self/primary/${project.name}", project.path)
        val receipts = paths.mapIndexed { index, cwd ->
            tools.call("termux_command", "touch alias-stray-$index", cwd)
        }
        for ((index, receipt) in receipts.withIndex()) {
            assertFalse("${paths[index]}: $receipt", project.resolve("alias-stray-$index").exists())
            assertFalse(receipt.toString(), home.resolve("alias-stray-$index").exists())
            assertAliasRefusal(receipt)
        }
    }

    @Test fun deviceStorageProjectRefusesACustomTermuxAliasToTheSameFolder() = runBlocking {
        val picked = mountTermuxAlias("projects", project)
        val tools = executor(workspace, picked)
        val cwd = "/data/user/0/com.termux/files/home/projects"
        val receipt = tools.call("termux_command", "touch reverse-stray", cwd)
        assertFalse(receipt.toString(), project.resolve("reverse-stray").exists() || home.resolve("reverse-stray").exists())
        assertAliasRefusal(receipt)
    }

    @Test fun noActiveProjectDoesNotBypassAStoredTermuxAlias() = runBlocking {
        val picked = mountTermuxAlias("projects", project)
        val tools = executor(workspace, picked, bridgeProject = null)
        val receipt = tools.call("termux_command", "touch unbound-stray", "/sdcard/${project.name}")
        assertFalse(receipt.toString(), project.resolve("unbound-stray").exists() || home.resolve("unbound-stray").exists())
        assertAliasRefusal(receipt)
    }

    @Test fun deviceStorageCwdCannotWriteDuringSandboxCommandOnItsTermuxAlias() = runBlocking {
        val picked = mountTermuxAlias("projects", project)
        val tools = executor(picked, picked, bridgeProject = workspace)
        val cwd = "/sdcard/${project.name}"
        val blocked = whileSandboxWrites(tools) {
            tools.call("termux_command", "touch reverse-concurrent-write", cwd)
        }
        assertFalse(blocked.toString(), project.resolve("reverse-concurrent-write").exists())
        assertEquals(blocked.toString(), "termux_workspace_busy", blocked["error"]?.jsonPrimitive?.content)
        assertNoWorkspaceProof(blocked)
        assertEquals("sandbox", project.resolve("kept").readText())
        val retried = tools.call("termux_command", "printf termux > kept", cwd)
        assertSharedCommand(retried, project, workspace)
        assertEquals("termux", tools.call("run_command", "cat kept")["stdout"]?.jsonPrimitive?.content)
    }

    @Test fun disjointPrivateAbsoluteCwdStillRunsWithoutSharedProof() = runBlocking {
        val privateDir = lostTermuxData().resolve("files/home/scratch").apply { check(mkdirs()) }
        val tools = executor(workspace, workspace)
        val receipt = tools.call("termux_command", "printf private > non-project && pwd -P", privateDir.path)
        assertEquals(receipt.toString(), "0", receipt["exit_code"]?.jsonPrimitive?.content)
        assertEquals(privateDir.canonicalPath, receipt["stdout"]?.jsonPrimitive?.content?.trim())
        assertTrue(receipt.toString(), receipt["workspace"]?.jsonPrimitive?.content.orEmpty().contains("Termux-only"))
        assertNoWorkspaceProof(receipt)
        assertEquals("private", privateDir.resolve("non-project").readText())
        assertFalse(home.resolve("non-project").exists() || project.resolve("non-project").exists())
    }

    @Test fun aWholeTermuxHomeIsNotAnAutomaticProjectOrCopy() = runBlocking {
        val data = project.resolve("termux-app")
        val chosen = data.resolve("files/home").apply { mkdirs() }
        val receipt = run("echo wrong > touched", tree = termuxTree(data, chosen))
        assertEquals(receipt.toString(), "termux_project_subfolder_required", receipt["error"]?.jsonPrimitive?.content)
        assertFalse("workspace_path" in receipt || chosen.resolve("touched").exists())
        assertEquals(0, starts)
    }

    @Test fun aProviderNameAloneDoesNotProveTermuxOwnership() = runBlocking {
        val data = project.resolve("other-app")
        val chosen = data.resolve("files/home/sub").apply { mkdirs() }
        val receipt = run("echo wrong > touched", tree = termuxTree(data, chosen, owner = "test.unrelated"))
        assertEquals(receipt.toString(), "termux_project_subfolder_required", receipt["error"]?.jsonPrimitive?.content)
        assertFalse("workspace_path" in receipt || chosen.resolve("touched").exists())
        assertEquals(0, starts)
    }

    @Test fun androidRunCommandDenialSurfacesBeforeEitherWorkspaceClaimsSuccess() = runBlocking {
        denyTermux = true
        val opaque = grantedTree("rivet.test.cloud", project)
        for (tree in listOf(opaque, workspace)) {
            val wire = run("touch wrong", tree = tree)
            assertEquals(wire.toString(), "termux_permission_required", wire["error"]?.jsonPrimitive?.content)
            assertTrue(wire.getValue("required_action").jsonPrimitive.content.contains("Run commands in Termux"))
            assertFalse("workspace_path" in wire || "recovery_path" in wire)
        }
        assertFalse(project.resolve("wrong").exists())
        assertEquals(0, starts)
    }

    @Test fun aLostProjectNeverReclassifiesItsAbsoluteFolderAsTermuxOnly() = runBlocking {
        val turn = TurnRunContext("old chat", workspace.tree.toString()).apply { workspaceId = null }
        val args = buildJsonObject { put("cwd", project.path); put("command", "touch stray") }
        val call = AgentToolCall("lost", "termux_command", args.toString())
        val result = withContext(turn) { TermuxBridge(app).prepare(call, null) { error("No grants") }.execute() }
        assertEquals("workspace_unavailable", Json.parseToJsonElement(result.content).jsonObject["error"]?.jsonPrimitive?.content)
        assertFalse(project.resolve("stray").exists())
        assertEquals(0, starts)
    }

    private fun lostTermuxData(): File = home.resolve("Termux's \$data").apply data@{
        check(mkdir())
        shadowOf(app.packageManager).installPackage(PackageInfo().also { info ->
            info.packageName = TermuxCommand.PACKAGE
            info.applicationInfo = ApplicationInfo().apply {
                packageName = TermuxCommand.PACKAGE
                dataDir = this@data.path
            }
        })
    }

    private suspend fun afterProjectLoss(original: SafWorkspace, cwd: String?, command: String): JsonObject {
        val args = buildJsonObject { put("command", command); cwd?.let { put("cwd", it) } }
        val call = AgentToolCall("lost", "termux_command", args.toString())
        val turn = TurnRunContext("old chat", original.tree.toString()).apply { workspaceId = null }
        val result = withContext(turn) {
            val prepared = TermuxBridge(app).prepare(call, null) { error("No grants") }
            assertTrue(prepared.approval?.dangerous == true)
            prepared.execute()
        }
        return Json.parseToJsonElement(result.content).jsonObject
    }

    private fun revokeTree(workspace: SafWorkspace) {
        app.contentResolver.releasePersistableUriPermission(workspace.tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertFalse(app.contentResolver.persistedUriPermissions.any { it.uri == workspace.tree })
    }

    private fun assertNoWorkspaceProof(receipt: JsonObject) {
        assertFalse(receipt.toString(), listOf("workspace_path", "file_tool_root", "output_path", "recovery_path")
            .any(receipt::containsKey))
    }

    private fun assertLostProjectRefusal(receipt: JsonObject) {
        assertEquals(receipt.toString(), "workspace_unavailable", receipt["error"]?.jsonPrimitive?.content)
        assertFalse(receipt.toString(), "workspace" in receipt || "exit_code" in receipt)
        assertNoWorkspaceProof(receipt)
    }

    @Test fun lostProjectAllowsExplicitPrivateHomeWithoutRestoringItsGrant() = runBlocking {
        val privateHome = lostTermuxData().resolve("files/home").apply { check(mkdirs()) }
        revokeTree(workspace)
        val receipt = afterProjectLoss(workspace, privateHome.path,
            "test -z \"\${RIVET_WORKSPACE+x}\" && printf private > result && pwd -P")
        assertEquals(receipt.toString(), "0", receipt["exit_code"]?.jsonPrimitive?.content)
        assertEquals(privateHome.canonicalPath, receipt.getValue("stdout").jsonPrimitive.content.trim())
        assertTrue(receipt.toString(), receipt.getValue("workspace").jsonPrimitive.content.contains("Termux-only"))
        assertNoWorkspaceProof(receipt)
        assertEquals("private", privateHome.resolve("result").readText())
        assertFalse(project.resolve("result").exists() || home.resolve("result").exists())
        assertFalse(project.resolve(".rivet-termux").exists() || privateHome.resolve(".rivet-termux").exists())
        assertFalse(app.contentResolver.persistedUriPermissions.any { it.uri == workspace.tree })
        assertEquals(1, starts)
    }

    @Test fun lostPrivateProjectAllowsADisjointPrivateSiblingAndPreservesItsOwnExitCode() = runBlocking {
        val data = lostTermuxData()
        val lost = data.resolve("files/home/chess").apply { check(mkdirs()) }
        val sibling = lost.parentFile!!.resolve("scratch").apply { check(mkdir()) }
        val original = termuxTree(data, lost)
        revokeTree(original)
        val receipt = afterProjectLoss(original, sibling.path, "printf ready; exit 125")
        assertEquals(receipt.toString(), "125", receipt["exit_code"]?.jsonPrimitive?.content)
        assertEquals("termux_nonzero_exit", receipt["error"]?.jsonPrimitive?.content)
        assertEquals("ready", receipt["stdout"]?.jsonPrimitive?.content)
        assertNoWorkspaceProof(receipt)
        assertEquals(1, starts)
    }

    @Test fun lostPrivateProjectRejectsParentsChildrenAndPhysicalAliases() = runBlocking {
        val data = lostTermuxData()
        val lost = data.resolve("files/home/chess").apply { check(mkdirs()) }
        val child = lost.resolve("notebooks").apply { check(mkdir()) }
        val alias = lost.parentFile!!.resolve("chess alias").also {
            Files.createSymbolicLink(it.toPath(), child.toPath())
        }
        val original = termuxTree(data, lost)
        revokeTree(original)
        for (directory in listOf(lost, lost.parentFile!!, child, alias)) {
            assertLostProjectRefusal(afterProjectLoss(original, directory.path, "touch wrong"))
            assertFalse(directory.resolve("wrong").exists())
        }
        assertFalse(home.resolve("wrong").exists())
    }

    @Test fun lostSharedShortcutThatNowPointsAtPrivateCwdIsStillNotProofOfDisjointness() = runBlocking {
        val data = lostTermuxData()
        val candidate = data.resolve("files/home/scratch/${project.name}").apply { check(mkdirs()) }
        val shortcut = data.resolve("files/home/storage/shared").also { check(it.parentFile!!.mkdirs()) }
        Files.createSymbolicLink(shortcut.toPath(), Environment.getExternalStorageDirectory().toPath())
        val original = termuxTree(data, shortcut.resolve(project.name))
        revokeTree(original)
        Files.delete(shortcut.toPath())
        Files.createSymbolicLink(shortcut.toPath(), candidate.parentFile!!.toPath())
        assertLostProjectRefusal(afterProjectLoss(original, candidate.path, "touch wrong"))
        assertFalse(candidate.resolve("wrong").exists() || project.resolve("wrong").exists())
    }

    @Test fun lostProjectRefusesAmbiguousOrNonPrivateLocationsWithoutRun() = runBlocking {
        val data = lostTermuxData()
        val elsewhere = home.resolve("not-in-termux").apply { check(mkdir()) }
        val privateHome = data.resolve("files/home").apply { check(mkdirs()) }
        val redirect = privateHome.resolve("external link").also {
            Files.createSymbolicLink(it.toPath(), elsewhere.toPath())
        }
        val opaque = grantedTree("rivet.test.lost-opaque", project)
        revokeTree(opaque)
        assertLostProjectRefusal(afterProjectLoss(opaque, privateHome.path, "touch wrong"))
        assertEquals(0, starts)
        revokeTree(workspace)
        val paths = listOf(null, ".", "files/home", "/sdcard/unrelated", "${data.path}//files/home",
            "${privateHome.path}/../home", privateHome.resolve("missing").path, redirect.path)
        for (cwd in paths) assertLostProjectRefusal(afterProjectLoss(workspace, cwd, "touch wrong"))
        assertFalse(elsewhere.resolve("wrong").exists() || privateHome.resolve("wrong").exists())
        assertFalse(home.resolve("wrong").exists() || project.resolve("wrong").exists())
    }

    @Test fun nestedGrantIsFreshForTheNextSandboxCommandEvenOnShellFailure() = runBlocking {
        val sub = project.resolve("datasets").apply { mkdir() }
        val result = sub.resolve("result").apply { writeText("first") }
        val stamp = sub.resolve("stamp").apply { createNewFile(); check(setLastModified(result.lastModified())) }
        val grant = grantedTree(workspace.tree.authority!!, sub)
        val tools = executor(workspace, grant)
        suspend fun read() = tools.call("run_command", "cat datasets/result")["stdout"]?.jsonPrimitive?.content
        assertEquals("first", read())
        for ((value, exit) in listOf("again" to 0, "third" to 7)) {
            val receipt = tools.call("termux_command", "printf $value > result && touch -r stamp result; exit $exit", "grants/data")
            assertEquals(receipt.toString(), sub.path, receipt["workspace_path"]?.jsonPrimitive?.content)
            assertEquals(exit.toString(), receipt["exit_code"]?.jsonPrimitive?.content)
            assertEquals(stamp.lastModified(), result.lastModified())
            assertEquals(value, workspace.readTextFile(WorkspacePath.parse("datasets/result")).text)
            assertEquals("next sandbox bytes", value, read())
        }
        tools.call("run_command", "printf local > datasets/result && touch -r datasets/stamp datasets/result")
        assertEquals("local", tools.call("termux_command", "cat result", "grants/data")["stdout"]?.jsonPrimitive?.content)
    }

    @Test fun aGrantUsedWithoutAProjectStillRefreshesItsCachedLocalParent() = runBlocking {
        val sub = project.resolve("data").apply { mkdir() }
        val file = sub.resolve("value").apply { writeText("first") }
        sub.resolve("stamp").apply { createNewFile(); check(setLastModified(file.lastModified())) }
        val tools = executor(workspace, grantedTree(workspace.tree.authority!!, sub), bridgeProject = null)
        fun JsonObject.out() = get("stdout")?.jsonPrimitive?.content
        assertEquals("first", tools.call("run_command", "cat data/value").out())
        for (value in listOf("again", "third")) {
            assertEquals("0", tools.call("termux_command", "printf $value > value; touch -r stamp value", "grants/data")
                .getValue("exit_code").jsonPrimitive.content)
            assertEquals(value, tools.call("run_command", "cat data/value").out())
        }
    }

    @Test fun nestedGrantCannotBypassAPendingProjectEdit() = runBlocking {
        val sub = project.resolve("data").apply { mkdir() }
        val grant = grantedTree(workspace.tree.authority!!, sub)
        val tools = executor(workspace, grant)
        val mirrorFile = WorkspaceMirror(app, workspace) { true }.prepare().worktree.resolve("data/kept")
        mirrorFile.writeText("sandbox copy")
        val result = tools.call("termux_command", "echo wrong > kept", "grants/data")
        assertEquals(result.toString(), "sync_required", result["error"]?.jsonPrimitive?.content)
        assertEquals(0, starts)
        assertFalse(sub.resolve("kept").exists())
        assertEquals("sandbox copy", mirrorFile.readText())
    }

    @Test fun cloudCopyUsesOnlyTheRequestedFolderAndSyncsBothWaysOnTheSecondCall() = runBlocking {
        val sub = project.resolve("scope").apply { mkdir() }
        project.resolve("private").writeText("do not stage")
        val binary = byteArrayOf(0, -1, 39, 10)
        sub.resolve("bytes").writeBytes(binary)
        val tree = grantedTree("rivet.test.cloud", project)
        val tools = executor(tree, tree)
        for (value in listOf("one", "two")) {
            tools.call("run_command", "printf $value > scope/input")
            val result = tools.call("termux_command",
                "test ! -e private && test ! -e ../private && cp bytes copied && cp input output && printf done", "scope")
            assertEquals(result.toString(), "done", result["stdout"]?.jsonPrimitive?.content)
            assertEquals("scope", result["file_tool_root"]?.jsonPrimitive?.content)
            assertArrayEquals(binary, sub.resolve("copied").readBytes())
            assertEquals(value, tools.call("run_command", "cat scope/output")["stdout"]?.jsonPrimitive?.content)
        }
        assertTrue(home.listFiles().orEmpty().isEmpty())
    }

    @Test fun aCopiedOpaqueAliasRefreshesTheCachedProjectEvenWithoutAnActiveProject() = runBlocking {
        val sub = project.resolve("data").apply { mkdir() }
        val file = sub.resolve("value").apply { writeText("first") }
        val originalTime = file.lastModified()
        val active = grantedTree("rivet.test.cloud.parent", project)
        val grant = grantedTree("rivet.test.cloud.alias", sub)
        val tools = executor(active, grant, bridgeProject = null)
        fun JsonObject.out() = get("stdout")?.jsonPrimitive?.content
        assertEquals("first", tools.call("run_command", "cat data/value").out())
        beforeCallback = { if (starts % 2 == 0) check(file.setLastModified(originalTime)) }
        for (value in listOf("again", "third")) {
            val receipt = tools.call("termux_command", "printf $value > value", "grants/data")
            assertEquals(receipt.toString(), "0", receipt["exit_code"]?.jsonPrimitive?.content)
            assertEquals(originalTime, file.lastModified())
            assertEquals(value, tools.call("run_command", "cat data/value").out())
        }
    }

    @Test fun cloudConflictRetainsTheTermuxCopyWithoutOverwritingTheNewProviderBytes() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val file = project.resolve("data").apply { writeText("first") }
        beforeCallback = { file.writeText("other") }
        val result = run("printf local > data", tree = tree)
        assertEquals(result.toString(), "termux_copy_pending", result["error"]?.jsonPrimitive?.content)
        assertEquals("other", file.readText())
        val recovery = home.resolve(result.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
        assertEquals("local", recovery.resolve("data").readText())
        beforeCallback = {}
        assertEquals("other", run("cat data", tree = tree)["stdout"]?.jsonPrimitive?.content)
    }

    @Test fun anIncompleteCloudReturnIsNotAnEmptyProjectOrToolOutput() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val file = project.resolve("data").apply { writeText("first") }
        beforeCallback = { it.putString("stdout", "private transfer fragment") }
        val result = run("printf local > data", tree = tree)
        assertEquals(result.toString(), "termux_copy_unconfirmed", result["error"]?.jsonPrimitive?.content)
        assertEquals("", result["stdout"]?.jsonPrimitive?.content)
        assertFalse(result.toString().contains("private transfer fragment"))
        assertEquals("first", file.readText())
        val recovery = home.resolve(result.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
        assertEquals("local", recovery.resolve("data").readText())
    }

    @Test fun cleanupNeverDiscardsFilesWrittenBesideThePrivateCheckout() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val result = run("printf saved > project-file; printf keep > ../private-note", tree = tree)
        assertEquals(result.toString(), "termux_copy_retained", result["error"]?.jsonPrimitive?.content)
        assertEquals("saved", project.resolve("project-file").readText())
        assertFalse(project.resolve("private-note").exists())
        val retained = home.resolve(result.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
        assertEquals("keep", retained.parentFile!!.resolve("private-note").readText())
        assertEquals("saved", run("cat project-file", tree = tree)["stdout"]?.jsonPrimitive?.content)
        assertEquals("keep", retained.parentFile!!.resolve("private-note").readText())
    }

    @Test fun batchCBuildAndModelTreeRoundTripsAtTheByteLimit() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val build = project.resolve("build").apply { mkdir() }
        val model = project.resolve("model").apply { mkdir() }
        val leaf = "generated-source-with-a-long-name-"
        repeat(509) { build.resolve("$leaf$it").writeText("x") }
        val size = 8 * 1024 * 1024 - 509
        model.resolve("net.bin").writeBytes(ByteArray(size) { it.toByte() })
        val tools = executor(tree, tree)
        val receipt = tools.call("termux_command",
            "test -f build/${leaf}508 && wc -c < model/net.bin && printf y > build/${leaf}508")
        assertEquals(receipt.toString(), "0", receipt["exit_code"]?.jsonPrimitive?.content)
        assertEquals(size.toString(), receipt.getValue("stdout").jsonPrimitive.content.trim())
        assertEquals("y", build.resolve("${leaf}508").readText())
        assertEquals(509, build.list()!!.size)
        assertEquals(size.toLong(), model.resolve("net.bin").length())
        assertTrue(home.listFiles()!!.isEmpty())
    }

    @Test fun batchCIncompressibleInputAndNewOutputCrossSeveralCallbacksOnce() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val bytes = ByteArray(240 * 1024).also { java.util.Random(73).nextBytes(it) }
        project.resolve("input").writeBytes(bytes)
        val receipt = executor(tree, tree).call("termux_command",
            "echo run >> \"\$HOME/calls\"; cp input output && printf done; exit 7")
        assertEquals(receipt.toString(), "7", receipt["exit_code"]?.jsonPrimitive?.content)
        assertEquals("done", receipt.getValue("stdout").jsonPrimitive.content)
        assertArrayEquals(bytes, project.resolve("output").readBytes())
        assertEquals("run\n", home.resolve("calls").readText())
        assertTrue("expected several bounded transfers, got $starts", starts > 2)
        assertTrue("oversized argument: $longestRequest", longestRequest <= 96 * 1024)
        assertTrue("oversized result: $longestReply", longestReply <= 96 * 1024)
        assertEquals(listOf("calls"), home.list()!!.toList())
    }

    @Test fun batchCLegacyAndUnrelatedFoldersDoNotDisablePrivateCommands() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val old = (0..3).map { n ->
            val path = home.resolve(".rivet-sync-${java.util.UUID.randomUUID()}/files").apply { mkdirs() }
            path.resolve("user.txt").apply { writeText("kept $n") }
        }
        val alias = home.resolve(".rivet-sync-not-ours")
        Files.createSymbolicLink(alias.toPath(), project.toPath())
        val receipt = run("printf fresh > result", tree = tree)
        assertEquals(receipt.toString(), "0", receipt["exit_code"]?.jsonPrimitive?.content)
        assertEquals("fresh", project.resolve("result").readText())
        old.forEachIndexed { n, f -> assertEquals("kept $n", f.readText()) }
        assertTrue(Files.isSymbolicLink(alias.toPath()))
        Files.delete(alias.toPath())
    }

    private suspend fun interruptCleanup(tree: SafWorkspace): File {
        beforeCallback = { denyTermux = true }
        val result = try { run("printf copied > result", tree = tree) }
        finally { beforeCallback = {}; denyTermux = false }
        assertEquals(result.toString(), "termux_copy_retained", result["error"]?.jsonPrimitive?.content)
        assertEquals("copied", project.resolve("result").readText())
        return home.resolve(result.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
            .also { assertEquals("copied", it.resolve("result").readText()) }
    }

    @Test fun batchCReopenedChatReapsItsVerifiedAbandonedCheckoutOnly() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val db = CodingSessions(app)
        val id = requireNotNull(db.create(tree.tree.toString()).id)
        val abandoned = interruptCleanup(tree)
        val other = project.resolve("different").apply { mkdir() }
        assertEquals("0", run("true", other.name, tree)["exit_code"]?.jsonPrimitive?.content)
        assertTrue("wrong cwd cleaned a different copy", abandoned.exists())
        val reopened = CodingSessions(app).load(id)
        val active = WorkspaceSelection(app).openTree(android.net.Uri.parse(reopened.workspaceId))
        val result = withContext(TurnRunContext(id, reopened.workspaceId)) {
            executor(active, active).call("termux_command", "cat result")
        }
        assertEquals(result.toString(), "copied", result["stdout"]?.jsonPrimitive?.content)
        assertFalse("verified abandoned checkout still occupies Termux HOME", abandoned.parentFile!!.exists())
    }

    @Test fun batchCBusyCheckoutIsNotDeletedUntilTheOwningProcessExits() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        var owner: Process? = null
        beforeCallback = {
            if (owner == null) {
                val stage = home.listFiles()!!.single()
                owner = ProcessBuilder("python3", "-c", """
                    import os, sys, fcntl
                    fd = os.open(sys.argv[1], os.O_DIRECTORY)
                    fcntl.flock(fd, fcntl.LOCK_EX)
                    print("ready", flush=True)
                    sys.stdin.read()
                """.trimIndent(), stage.path).start()
                assertEquals("ready", owner!!.inputStream.bufferedReader().readLine())
            }
        }
        val retained = try {
            val receipt = run("printf here > result", tree = tree)
            assertEquals(receipt.toString(), "termux_copy_retained", receipt["error"]?.jsonPrimitive?.content)
            val files = home.resolve(receipt.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
            assertEquals("here", run("cat result", tree = tree)["stdout"]?.jsonPrimitive?.content)
            assertEquals("here", files.resolve("result").readText())
            files
        } finally {
            beforeCallback = {}
            owner?.outputStream?.close()
            owner?.waitFor()
        }
        assertEquals("here", run("cat result", tree = tree)["stdout"]?.jsonPrimitive?.content)
        assertFalse(retained.exists())
    }

    @Test fun batchCReplacedEditedOrRedirectedCheckoutsRemainUntouched() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val changed = interruptCleanup(tree)
        changed.resolve("result").writeText("edited")
        val replaced = interruptCleanup(tree)
        val detached = home.resolve("detached")
        check(replaced.renameTo(detached))
        Files.createSymbolicLink(replaced.toPath(), project.toPath())
        try {
            val receipt = run("cat result", tree = tree)
            assertEquals(receipt.toString(), "copied", receipt["stdout"]?.jsonPrimitive?.content)
            assertEquals("edited", changed.resolve("result").readText())
            assertTrue(Files.isSymbolicLink(replaced.toPath()))
            assertEquals("copied", detached.resolve("result").readText())
            assertEquals("copied", project.resolve("result").readText())
        } finally { Files.delete(replaced.toPath()) }
    }

    @Test fun batchCStoppedActionCannotPublishAnAlreadyReturnedCheckout() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val original = project.resolve("result").apply { writeText("provider") }
        var stopped = false
        beforeCallback = { stopped = true }
        val dispatch = com.kaiser.rivet.agent.ActionDispatch { if (stopped) "action_revoked" else null }
        val result = withContext(dispatch) { run("printf new > result", tree = tree) }
        assertEquals("copy-back after Stop", "provider", original.readText())
        assertEquals(result.toString(), "termux_copy_pending", result["error"]?.jsonPrimitive?.content)
        val files = home.resolve(result.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
        assertEquals("new", files.resolve("result").readText())
        assertEquals(1, starts)
    }

    @Test fun batchCTruncatedPageAfterCommandNeverPublishesOrReplays() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val bytes = ByteArray(160 * 1024).also { java.util.Random(74).nextBytes(it) }
        project.resolve("input").writeBytes(bytes)
        val marker = home.resolve("calls")
        var responses = 0
        beforeCallback = { reply ->
            if (marker.exists() && ++responses == 2) reply.putString("stdout", "private transfer fragment")
        }
        val receipt = run("echo run >> \"\$HOME/calls\"; cp input output", tree = tree)
        assertEquals(receipt.toString(), "termux_copy_unconfirmed", receipt["error"]?.jsonPrimitive?.content)
        assertEquals(2, responses)
        assertFalse(receipt.toString().contains("private transfer fragment"))
        assertEquals("run\n", marker.readText())
        assertFalse(project.resolve("output").exists())
        val files = home.resolve(receipt.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
        assertArrayEquals(bytes, files.resolve("output").readBytes())
    }

    @Test fun batchCOneOverTheEntryLimitNeverRunsOnAnIncompleteTree() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        repeat(4097) { check(project.resolve("file-$it").createNewFile()) }
        val result = run("touch wrong", tree = tree)
        assertEquals("termux_copy_not_started", result["error"]?.jsonPrimitive?.content)
        assertEquals(0, starts)
        assertFalse(project.resolve("wrong").exists())
    }

    @Test fun batchCOverCapExplainsHowToKeepTheLargeTreeAndUseItsSourceFolder() = runBlocking {
        val remote = grantedTree("rivet.test.cloud", project)
        val generated = project.resolve("model.bin")
        java.io.RandomAccessFile(generated, "rw").use { it.setLength(500L * 1024 * 1024) }
        val src = project.resolve("src").apply { mkdir() }
        val call = AgentToolCall("large", "termux_command", """{"command":"touch wrong"}""")
        val refusal = TermuxBridge(app).prepare(call, remote) { error("No grants") }.execute()
        val detail = Json.parseToJsonElement(refusal.content).jsonObject.getValue("detail").jsonPrimitive.content
        assertEquals(0, starts)
        assertTrue(detail, "8 MiB" in detail && "cwd" in detail && "Termux" in detail)
        assertTrue(refusal.summary.orEmpty(), "cwd" in refusal.summary.orEmpty())
        val smaller = run("printf local > answer", "src", remote)
        assertEquals(smaller.toString(), "src", smaller["file_tool_root"]?.jsonPrimitive?.content)
        assertEquals("local", src.resolve("answer").readText())
        val direct = run("wc -c < model.bin")
        assertEquals(direct.toString(), generated.length().toString(), direct["stdout"]?.jsonPrimitive?.content?.trim())
        assertEquals(project.path, direct["workspace_path"]?.jsonPrimitive?.content)
        assertFalse(project.resolve("wrong").exists())
        assertEquals(500L * 1024 * 1024, generated.length())
    }

    @Test fun batchCStoppedUploadDoesNotRunAndItsVerifiedSeedCanBeReaped() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val bytes = ByteArray(150 * 1024).also { java.util.Random(75).nextBytes(it) }
        project.resolve("model").writeBytes(bytes)
        val dispatch = com.kaiser.rivet.agent.ActionDispatch { if (starts > 0) "action_revoked" else null }
        val stopped = withContext(dispatch) { run("touch \"\$HOME/ran\"", tree = tree) }
        assertEquals(stopped.toString(), "termux_copy_not_started", stopped["error"]?.jsonPrimitive?.content)
        assertEquals(1, starts)
        assertFalse(home.resolve("ran").exists())
        val retry = run("wc -c < model", tree = tree)
        assertEquals(retry.toString(), bytes.size.toString(), retry["stdout"]?.jsonPrimitive?.content?.trim())
        assertTrue(home.listFiles()!!.isEmpty())
        assertArrayEquals(bytes, project.resolve("model").readBytes())
    }

    @Test fun batchCProviderGrantRemapAfterCallbackCannotPublishToEitherTree() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val original = project.resolve("value").apply { writeText("old") }
        val other = project.resolve("other").apply { mkdir() }
        val next = grantedTree("rivet.test.cloud.other", other)
        val call = AgentToolCall("remap", "termux_command",
            """{"command":"printf local > value","cwd":"grants/data","timeout_ms":2500}""")
        var current = tree
        beforeCallback = { current = next }
        val result = TermuxBridge(app).prepare(call, null) { current }.execute()
        val receipt = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("old", original.readText())
        assertFalse(other.resolve("value").exists())
        assertEquals(receipt.toString(), "termux_copy_pending", receipt["error"]?.jsonPrimitive?.content)
        val recovery = receipt.getValue("recovery_path").jsonPrimitive.content
        assertTrue(result.summary.orEmpty(), recovery in result.summary.orEmpty())
        assertEquals("local", home.resolve(recovery.removePrefix("~/")).resolve("value").readText())
    }

    @Test fun batchCReplacingAFileWithEqualBytesDoesNotAuthorizeDeletingItsNewInode() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        beforeCallback = {
            if (starts == 1) {
                val file = home.listFiles()!!.single().resolve("files/result")
                val replacement = home.resolve("new").apply { writeBytes(file.readBytes()) }
                check(replacement.renameTo(file))
            }
        }
        val receipt = run("printf local > result", tree = tree)
        assertEquals(receipt.toString(), "termux_copy_retained", receipt["error"]?.jsonPrimitive?.content)
        val retained = home.resolve(receipt.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
        assertEquals("local", retained.resolve("result").readText())
        assertEquals("local", run("cat result", tree = tree)["stdout"]?.jsonPrimitive?.content)
        assertEquals("local", retained.resolve("result").readText())
    }

    @Test fun batchCRecoverySelectedAsAProjectCannotBeReaped() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val selected = interruptCleanup(tree)
        val uri = DocumentsContract.buildTreeDocumentUri("com.termux.documents",
            "/data/data/com.termux/files/home/${selected.parentFile!!.name}/files")
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals("copied", run("cat result", tree = tree)["stdout"]?.jsonPrimitive?.content)
        assertEquals("copied", selected.resolve("result").readText())
    }

    @Test fun batchCLargeGeneratedOutputStaysInRecoveryAndDoesNotBlockLaterCommands() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val result = run("printf safe > result; truncate -s 8388609 oversized", tree = tree)
        assertEquals(result.toString(), "termux_copy_unconfirmed", result["error"]?.jsonPrimitive?.content)
        assertFalse(project.resolve("result").exists() || project.resolve("oversized").exists())
        val retained = home.resolve(result.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/"))
        assertEquals("ready", run("printf ready", tree = tree)["stdout"]?.jsonPrimitive?.content)
        assertEquals(8388609L, retained.resolve("oversized").length())
        assertEquals("safe", retained.resolve("result").readText())
    }

    @Test fun batchCRecoveryReachedThroughAHomeAliasSurvivesUnrelatedCleanup() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val selected = interruptCleanup(tree)
        val data = home.resolve("termux-data")
        val alias = data.resolve("files/home/project").apply { check(parentFile!!.mkdirs()) }
        Files.createSymbolicLink(alias.toPath(), selected.toPath())
        try {
            termuxTree(data, alias)
            val abandoned = interruptCleanup(tree)
            val receipt = run("cat result", tree = tree)
            assertEquals(receipt.toString(), "copied", receipt["stdout"]?.jsonPrimitive?.content)
            assertTrue("alias lost its selected project", alias.resolve("result").isFile)
            assertEquals("copied", alias.resolve("result").readText())
            assertFalse("disjoint abandoned checkout not cleaned", abandoned.parentFile!!.exists())
        } finally { Files.delete(alias.toPath()) }
    }

    @Test fun unrecoveredCopiesStayIntactWithoutBlockingTheFourthCloudCommand() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        repeat(3) { n ->
            val result = run("echo $n > only-in-termux; ln -s absent blocked", tree = tree)
            assertEquals(result.toString(), "termux_copy_unconfirmed", result["error"]?.jsonPrimitive?.content)
        }
        val fourth = run("printf fresh > ran-again", tree = tree)
        assertEquals(fourth.toString(), "0", fourth["exit_code"]?.jsonPrimitive?.content)
        assertEquals("fresh", project.resolve("ran-again").readText())
        val copies = home.listFiles().orEmpty()
        assertEquals(setOf("0", "1", "2"), copies.map { it.resolve("files/only-in-termux").readText().trim() }.toSet())
        assertFalse(copies.any { it.resolve("ran-again").exists() })
    }

    @Test fun anOversizeOrReadOnlyCloudTreeDoesNotDispatch() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        project.resolve("big").writeBytes(ByteArray(8 * 1024 * 1024 + 1))
        val result = run("touch wrong", tree = tree)
        assertEquals(result.toString(), "termux_copy_not_started", result["error"]?.jsonPrimitive?.content)
        app.contentResolver.releasePersistableUriPermission(tree.tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals("termux_workspace_read_only", run("touch wrong", tree = tree)["error"]?.jsonPrimitive?.content)
        assertEquals(0, starts)
        assertFalse(project.resolve("wrong").exists())
    }

    @Test fun aCloudShellFailureStillReturnsItsFilesButASymlinkIsNeverCopiedBack() = runBlocking {
        val tree = grantedTree("rivet.test.cloud", project)
        val result = run("printf saved > first; printf problem >&2; exit 7", tree = tree)
        assertEquals(result.toString(), "termux_nonzero_exit", result["error"]?.jsonPrimitive?.content)
        assertEquals("problem", result["stderr"]?.jsonPrimitive?.content)
        assertEquals("saved", project.resolve("first").readText())
        val link = run("ln -s /etc/hosts linked", tree = tree)
        assertEquals(link.toString(), "termux_copy_unconfirmed", link["error"]?.jsonPrimitive?.content)
        assertFalse(project.resolve("linked").exists())
        assertTrue(home.resolve(link.getValue("recovery_path").jsonPrimitive.content.removePrefix("~/")).resolve("linked").let {
            Files.isSymbolicLink(it.toPath()) })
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
