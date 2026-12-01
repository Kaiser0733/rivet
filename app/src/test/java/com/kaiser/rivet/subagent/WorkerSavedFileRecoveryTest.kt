package com.kaiser.rivet.subagent

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspacePath
import com.kaiser.rivet.workspace.WorkspaceText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WorkerSavedFileRecoveryTest {
    @Test fun interruptedWorkerKeepsOnlyFilesVerifiedAgainstItsOwnWriteReceipts() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val authority = "com.kaiser.rivet.worker-recovery"
        val provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }).get()
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        app.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

        val store = WorkerSessionStore(app)
        suspend fun saveInterruptedWorker(name: String, disk: String?, receipt: String?, inScope: Boolean = true) {
            val path = "$name.txt"
            if (disk != null) {
                val document = provider.createDocument("root", "text/plain", path)
                provider.nodes.getValue(document).bytes.writeText(disk)
            }
            store.saveWorker(WorkerRecord("$name-worker", "run", "chat", tree.toString(), "Write $name",
                "Save one file", configId = "fixture", model = "fixture", state = RunPhase.Running,
                writeScope = listOf(WorkspacePath.parse(if (inScope) path else "other.txt"))))
            if (receipt != null) {
                val hash = WorkspaceText.sha256(receipt.toByteArray())
                val call = AgentToolCall("write", "create_file", """{"path":"$path"}""")
                store.saveMessages("$name-worker", listOf(
                    AgentMessage.user("Save a note"),
                    AgentMessage.assistant("", toolCalls = listOf(call)),
                    AgentMessage.tools(listOf(AgentToolResult(call.id, call.name,
                        """{"path":"$path","sha256":"$hash"}""", false))),
                ), interrupted = false)
            }
        }
        saveInterruptedWorker("matched", "worker output", "worker output")
        saveInterruptedWorker("changed", "newer bytes", "worker output")
        saveInterruptedWorker("missing", null, "worker output")
        saveInterruptedWorker("outside", "worker output", "worker output", inScope = false)
        saveInterruptedWorker("unattributed", "worker output", null)
        saveInterruptedWorker("active", "worker output", "worker output")

        val recovered = WorkerSessionStore(app).recoverWorkersForRun("run", setOf("active-worker"))
            .associateBy(WorkerRecord::id)
        val matched = recovered.getValue("matched-worker")
        assertEquals(RunPhase.Stopped, matched.state)
        assertTrue(matched.interrupted)
        assertNull(matched.error)
        assertTrue(matched.summary.contains("matched.txt"))
        assertTrue(matched.envelope.orEmpty().contains("\"path\":\"matched.txt\""))
        assertFalse(matched.envelope.orEmpty().contains("worker_lost"))
        for (name in listOf("changed", "missing", "outside", "unattributed")) {
            assertEquals(name, RunPhase.Failed, recovered.getValue("$name-worker").state)
        }
        assertEquals(RunPhase.Running, recovered.getValue("active-worker").state)
        assertEquals(matched, WorkerSessionStore(app).loadWorker(matched.id))
    }
}
