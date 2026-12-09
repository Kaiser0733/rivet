package com.kaiser.rivet.agent

import com.kaiser.rivet.storage.AgentSessionCodec
import com.kaiser.rivet.ui.chat.TurnDeliverable
import com.kaiser.rivet.ui.chat.presentedFilesForTurns
import com.kaiser.rivet.workspace.FolderGrant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InboxPresentationTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun router(grants: List<FolderGrant> = emptyList()) =
        RoutedAgentWorkspace(null, { _, _ -> error("Unexpected grant access") }, temporary.root, grants)

    private fun call(id: String, path: String) = AgentToolCall(id, "present",
        """{"files":[{"path":"$path","description":"The attachment"}]}""")

    @Test fun unchangedInboxAttachmentGetsOneCardAcrossSavedTurnsAndAnEditGetsANewCard() = runBlocking {
        val path = "inbox/chart.png"
        val attachment = temporary.newFile("chart.png")
        attachment.writeBytes(byteArrayOf(0, -1, 1))
        val executor = AgentToolExecutor(router(), readProjectImage = { error("Not a project image: $it") })
        var messages = emptyList<AgentMessage>()

        suspend fun present(id: String): PresentedFile {
            val call = call(id, path)
            val result = executor.prepare(call).execute()
            assertFalse(result.content, result.error)
            val history = PresentationHistory { requested ->
                messages.indices.flatMap { messages.recordedPresentationsAt(it) }
                    .lastOrNull { it.path == requested }?.sha256
            }
            val turn = listOf(AgentMessage.user(id), AgentMessage.assistant("", listOf(call)),
                AgentMessage.tools(listOf(history.mark(result))))
            messages = AgentSessionCodec.decode(AgentSessionCodec.encode(messages + turn).value)
            return messages.last().toolResults.single().presentedFiles.single()
        }

        val card = TurnDeliverable(path, "The attachment")
        val original = present("Show the chart")
        val repeat = present("Show it again")
        assertEquals(mapOf(0 to listOf(card)), presentedFilesForTurns(messages))
        assertNotNull(original.sha256)
        assertTrue(repeat.unchanged)

        attachment.writeBytes(byteArrayOf(0, -1, 2))
        val edit = present("Show the new chart")
        assertFalse(edit.unchanged)
        assertNotEquals(original.sha256, edit.sha256)
        assertEquals(mapOf(0 to listOf(card), 6 to listOf(card)), presentedFilesForTurns(messages))
    }

    @Test fun fingerprintsRawBytesInsideTheSessionInbox() = runBlocking {
        temporary.newFile("binary").writeBytes(byteArrayOf(0))
        assertEquals("6e340b9cffb37a989ca544e6bb780a2c78901d3fb33738768511a30617afa01d",
            router().contentHash("inbox/binary"))
    }

    @Test fun aMissingAttachmentDoesNotEraseItsEarlierUnfingerprintedCard() = runBlocking {
        val path = "inbox/gone.pdf"
        val first = call("first", path)
        val saved = AgentToolResult(first.id, first.name, """{"presented":1}""",
            presentedFiles = listOf(PresentedFile(path, "The attachment")))
        val again = call("again", path)
        val missing = AgentToolExecutor(router()).prepare(again).execute()
        assertTrue(missing.content, missing.content.contains("\"missing\""))
        assertTrue(missing.error)
        assertTrue(missing.presentedFiles.isEmpty())
        val rows = listOf(AgentMessage.user("Show it"), AgentMessage.assistant("", listOf(first)),
            AgentMessage.tools(listOf(saved)), AgentMessage.user("Again"), AgentMessage.assistant("", listOf(again)),
            AgentMessage.tools(listOf(missing)))
        val restored = AgentSessionCodec.decode(AgentSessionCodec.encode(rows).value)
        assertEquals(mapOf(0 to listOf(TurnDeliverable(path, "The attachment"))), presentedFilesForTurns(restored))
    }

    @Test fun presentationRejectsGrantPathsAndAliasesBeforeReading() = runBlocking {
        val grant = FolderGrant("Work", "content://test/tree/primary%3ADownload%2FWork", "Work", true, false)
        val executor = AgentToolExecutor(router(listOf(grant)))
        for (path in listOf("grants/Work/private.txt", "Download/Work/private.txt", "inbox", "inbox/a/b")) {
            val result = executor.prepare(call("grant", path)).execute()
            assertTrue(result.content, result.content.contains("\"invalid_arguments\""))
            assertTrue(result.error)
            assertTrue(result.presentedFiles.isEmpty())
        }
    }
}
