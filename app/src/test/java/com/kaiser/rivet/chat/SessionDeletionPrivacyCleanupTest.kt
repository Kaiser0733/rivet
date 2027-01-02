package com.kaiser.rivet.chat

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.MediaInput
import com.kaiser.rivet.agent.ProjectImageInput
import com.kaiser.rivet.browser.BrowserShotStore
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.InputModality
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.TestDocumentsProvider
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class SessionDeletionPrivacyCleanupTest {
    @get:Rule val externalTemp = TemporaryFolder()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val models = mutableListOf<ChatViewModel>()

    private val config = ProviderConfig(
        id = "test",
        type = ProviderType.OpenAi,
        name = "Test",
        baseUrl = "https://example.invalid/v1",
        model = "test-model",
    )

    @Before fun setup() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.deleteDatabase("coding-sessions.db")
        app.deleteDatabase("subagents.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
        clearPrivateTestDirs()
        DurableMediaPaths.configure(app)
    }

    @After fun cleanup() = runBlocking<Unit> {
        try {
            models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
            models.clear()
        } finally {
            clearPrivateTestDirs()
            Dispatchers.resetMain()
        }
    }

    private fun clearPrivateTestDirs() {
        for (root in listOf(app.filesDir, app.cacheDir)) {
            for (name in listOf("shared-in", "video-input", "project-vision", "browser-shots", "run-journal", "skills")) {
                File(root, name).deleteRecursively()
            }
        }
    }

    private fun newViewModel(store: CodingSessions, provider: ProviderClient = idleProvider()): ChatViewModel =
        ChatViewModel(
            app,
            store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
            { _, _ -> provider },
        ).also { models += it }

    private fun idleProvider(): ProviderClient = object : ProviderClient {
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection(): TestResult = TestResult(true, "ok")
        override suspend fun streamAgent(
            request: AgentRequest,
            onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit,
        ): AgentResponse = AgentResponse(text = "Unexpected call")
    }

    private fun writeBytes(file: File, bytes: ByteArray): File = file.apply {
        parentFile?.mkdirs()
        writeBytes(bytes)
    }

    private fun writeText(file: File, text: String): File = writeBytes(file, text.toByteArray())

    private suspend fun awaitState(vm: ChatViewModel, predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeout(5_000) { vm.uiState.first(predicate) }

    private suspend fun awaitCleanup(description: String, timeoutMs: Long = 2_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition()) {
            if (System.nanoTime() >= deadline) {
                throw AssertionError("Timed out waiting for privacy cleanup: $description")
            }
            delay(15)
        }
    }

    private fun toolExchange(callId: String, toolName: String, result: AgentToolResult): List<AgentMessage> = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall(callId, toolName, "{}"))),
        AgentMessage.tools(listOf(result)),
        AgentMessage.assistant("Done"),
    )

    @Test fun deletingSessionRemovesOwnedInboxAndUnreferencedPrivateMediaWhilePreservingUnrelatedAndOriginalFiles() = runBlocking {
        val store = CodingSessions(app)
        val sessionA = requireNotNull(store.create(null).id)
        store.rename(sessionA, "Session A")
        val sessionB = requireNotNull(store.create(null).id)
        store.rename(sessionB, "Session B")

        // Owned by session A only.
        val inboxA = SharedFileCopy.sessionInbox(app, sessionA)
        val aSecret = writeText(File(inboxA, "secret.txt"), "top-secret-a")
        val aPhoto = writeBytes(File(inboxA, "private-photo.png"), "photo-a".toByteArray())
        val aRefused = writeBytes(File(inboxA, "refused.pdf"), "%PDF-1.7\nrefused".toByteArray())
        val aLegacyInbox = File(app.cacheDir, "shared-in/inbox/session-$sessionA")
        // Same name with different bytes mimics a colliding legacy copy left in cacheDir by #9.
        val aLegacyCopy = writeText(File(aLegacyInbox, "secret.txt"), "legacy-colliding-secret-a")

        val aFrame = writeBytes(File(app.filesDir, "video-input/frame-only-a.jpg"), "frame-a".toByteArray())
        val aAudio = writeBytes(File(app.filesDir, "video-input/audio-only-a.m4a"), "audio-a".toByteArray())
        val aVision = writeBytes(File(app.filesDir, "project-vision/" + "a".repeat(64)), "vision-a".toByteArray())
        val aShot = writeBytes(BrowserShotStore(app.filesDir, "project-key").newShot(now = 1001L), "shot-a".toByteArray())

        // Original external file outside app-private media directories: must never be deleted even if referenced.
        val externalOriginal = writeBytes(externalTemp.newFile("project-original.png"), "ORIGINAL_PROJECT_IMAGE".toByteArray())

        // Unrelated files owned by session B, root/current inbox, other projects, untracked media, and non-media app files.
        val inboxB = SharedFileCopy.sessionInbox(app, sessionB)
        val bSecret = writeText(File(inboxB, "b-secret.txt"), "keep-b")
        val bPhoto = writeBytes(File(inboxB, "b-photo.png"), "photo-b".toByteArray())
        val currentDraft = writeText(File(SharedFileCopy.sessionInbox(app, null), "current-draft.txt"), "keep-current")
        val rootInboxZip = writeBytes(File(SharedFileCopy.inbox(app), "pending-import.zip"), "PK\u0003\u0004keep".toByteArray())
        val bFrame = writeBytes(File(app.filesDir, "video-input/frame-only-b.jpg"), "frame-b".toByteArray())
        val untrackedFrame = writeBytes(File(app.filesDir, "video-input/frame-untracked.jpg"), "in-flight-frame".toByteArray())
        val bVision = writeBytes(File(app.filesDir, "project-vision/" + "b".repeat(64)), "vision-b".toByteArray())
        val bShotSameProject = writeBytes(BrowserShotStore(app.filesDir, "project-key").newShot(now = 1002L), "shot-b".toByteArray())
        val otherProjectShot = writeBytes(BrowserShotStore(app.filesDir, "other-project").newShot(now = 1003L), "shot-other".toByteArray())
        val unrelatedSkill = writeText(File(app.filesDir, "skills/custom.md"), "# Keep skill")

        val messagesA = listOf(
            AgentMessage.user("Inspect my private files").copy(
                userImagePath = aPhoto.absolutePath,
                userImagePaths = listOf(aFrame.absolutePath, externalOriginal.absolutePath),
                mediaInputs = listOf(MediaInput(InputModality.Audio, aAudio.absolutePath, "audio/m4a", extractedTrack = true)),
                composerAttachmentPaths = listOf("inbox/secret.txt"),
            ),
        ) + toolExchange(
            "call-a-vision",
            "read_file",
            AgentToolResult(
                callId = "call-a-vision",
                name = "read_file",
                content = """{"image_input":"Attached for vision."}""",
                projectImages = listOf(ProjectImageInput("assets/a.png", aVision.absolutePath)),
            ),
        ) + toolExchange(
            "call-a-shot",
            "browser_shot",
            AgentToolResult(
                callId = "call-a-shot",
                name = "browser_shot",
                content = """{"vision_attached":true}""",
                imagePath = aShot.absolutePath,
                imageMime = "image/webp",
            ),
        )
        store.save(messagesA, interrupted = false, expectedSessionId = sessionA)

        val messagesB = listOf(
            AgentMessage.user("Session B files").copy(
                userImagePath = bPhoto.absolutePath,
                userImagePaths = listOf(bFrame.absolutePath),
                composerAttachmentPaths = listOf("inbox/b-secret.txt"),
            ),
        ) + toolExchange(
            "call-b-vision",
            "read_file",
            AgentToolResult(
                callId = "call-b-vision",
                name = "read_file",
                content = """{"image_input":"Attached for vision."}""",
                projectImages = listOf(ProjectImageInput("assets/b.png", bVision.absolutePath)),
            ),
        ) + toolExchange(
            "call-b-shot",
            "browser_shot",
            AgentToolResult(
                callId = "call-b-shot",
                name = "browser_shot",
                content = """{"vision_attached":true}""",
                imagePath = bShotSameProject.absolutePath,
                imageMime = "image/webp",
            ),
        )
        store.save(messagesB, interrupted = false, expectedSessionId = sessionB)
        store.select(sessionA)

        val vm = newViewModel(store)
        awaitState(vm) { it.ready && !it.projectLoading && it.currentSessionId == sessionA }

        vm.deleteSession(sessionA)
        awaitState(vm) { it.sessions.none { row -> row.id == sessionA } && it.currentSessionId == sessionB }
        assertTrue(store.list().none { it.id == sessionA })

        awaitCleanup("deleted session inbox and unreferenced private media removed") {
            !inboxA.exists() && !aLegacyInbox.exists() &&
                !aFrame.exists() && !aAudio.exists() && !aVision.exists() && !aShot.exists()
        }

        assertFalse(aSecret.exists())
        assertFalse(aPhoto.exists())
        assertFalse(aRefused.exists())
        assertFalse(aLegacyCopy.exists())

        // Unrelated, other-session, untracked, non-media, and original external files must survive untouched.
        assertEquals("ORIGINAL_PROJECT_IMAGE", externalOriginal.readText())
        assertEquals("keep-b", bSecret.readText())
        assertArrayEquals("photo-b".toByteArray(), bPhoto.readBytes())
        assertEquals("keep-current", currentDraft.readText())
        assertArrayEquals("PK\u0003\u0004keep".toByteArray(), rootInboxZip.readBytes())
        assertArrayEquals("frame-b".toByteArray(), bFrame.readBytes())
        assertArrayEquals("in-flight-frame".toByteArray(), untrackedFrame.readBytes())
        assertArrayEquals("vision-b".toByteArray(), bVision.readBytes())
        assertArrayEquals("shot-b".toByteArray(), bShotSameProject.readBytes())
        assertArrayEquals("shot-other".toByteArray(), otherProjectShot.readBytes())
        assertEquals("# Keep skill", unrelatedSkill.readText())
    }

    @Test fun deletingSessionPreservesSharedMediaReferencedBySurvivingHistoryCompactedEventsAndQueuedInbox() = runBlocking {
        val store = CodingSessions(app)
        val sessionA = requireNotNull(store.create(null).id)
        store.rename(sessionA, "Session A")
        val sessionB = requireNotNull(store.create(null).id)
        store.rename(sessionB, "Session B")
        val sessionC = requireNotNull(store.create(null).id)
        store.rename(sessionC, "Selected Session C")

        // Owned only by session A (used to prove cleanup actually ran).
        val inboxA = SharedFileCopy.sessionInbox(app, sessionA)
        val aOnlyFile = writeText(File(inboxA, "only-a.txt"), "delete-me")
        val aOnlyVision = writeBytes(File(app.filesDir, "project-vision/" + "1".repeat(64)), "only-a-vision".toByteArray())

        // Shared files referenced by BOTH session A and surviving session B across active_events, compacted events,
        // queued composer_inbox, cross-inbox reference, and legacy-vs-durable path alias.
        val crossReferencedInInboxA = writeBytes(File(inboxA, "cross-referenced.png"), "shared-from-inbox-a".toByteArray())
        val sharedVision = writeBytes(File(app.filesDir, "project-vision/" + "2".repeat(64)), "shared-vision".toByteArray())
        val legacyAliasedVision = writeBytes(File(app.filesDir, "project-vision/" + "3".repeat(64)), "legacy-alias-vision".toByteArray())
        val legacyAliasedPath = File(app.cacheDir, "project-vision/" + "3".repeat(64)).absolutePath
        val sharedActiveFrame = writeBytes(File(app.filesDir, "video-input/frame-shared-active.jpg"), "shared-active-frame".toByteArray())
        val sharedCompactedFrame = writeBytes(File(app.filesDir, "video-input/frame-shared-compacted.jpg"), "shared-compacted-frame".toByteArray())
        val sharedQueuedFrame = writeBytes(File(app.filesDir, "video-input/frame-shared-queued.jpg"), "shared-queued-frame".toByteArray())
        val sharedQueuedAudio = writeBytes(File(app.filesDir, "video-input/audio-shared-queued.m4a"), "shared-queued-audio".toByteArray())
        val sharedShot = writeBytes(BrowserShotStore(app.filesDir, "shared-proj").newShot(now = 2001L), "shared-shot".toByteArray())

        val messagesA = listOf(
            AgentMessage.user("Session A references shared and unique media").copy(
                userImagePath = crossReferencedInInboxA.absolutePath,
                userImagePaths = listOf(sharedActiveFrame.absolutePath, sharedCompactedFrame.absolutePath, sharedQueuedFrame.absolutePath),
                mediaInputs = listOf(MediaInput(InputModality.Audio, sharedQueuedAudio.absolutePath, "audio/m4a", extractedTrack = true)),
            ),
        ) + toolExchange(
            "call-a-shared",
            "read_file",
            AgentToolResult(
                callId = "call-a-shared",
                name = "read_file",
                content = """{"image_input":"Attached for vision."}""",
                projectImages = listOf(
                    ProjectImageInput("assets/only-a.png", aOnlyVision.absolutePath),
                    ProjectImageInput("assets/shared.png", sharedVision.absolutePath),
                    ProjectImageInput("assets/legacy-alias.png", legacyAliasedVision.absolutePath),
                ),
            ),
        ) + toolExchange(
            "call-a-shot",
            "browser_shot",
            AgentToolResult(
                callId = "call-a-shot",
                name = "browser_shot",
                content = """{"vision_attached":true}""",
                imagePath = sharedShot.absolutePath,
                imageMime = "image/webp",
            ),
        )
        store.save(messagesA, interrupted = false, expectedSessionId = sessionA)

        // Session B keeps an older compacted event in `events`, active references in `active_events`,
        // a legacy cacheDir path alias that resolves to the durable file, and a queued message in `composer_inbox`.
        val compactedAwayUserB = AgentMessage.user("Earlier compacted turn").copy(
            userImagePath = sharedCompactedFrame.absolutePath,
        )
        val retainedUserB = AgentMessage.user("Active turn in B").copy(
            userImagePath = crossReferencedInInboxA.absolutePath,
            userImagePaths = listOf(sharedActiveFrame.absolutePath),
        )
        val retainedToolsB = toolExchange(
            "call-b-shared",
            "read_file",
            AgentToolResult(
                callId = "call-b-shared",
                name = "read_file",
                content = """{"image_input":"Attached for vision."}""",
                projectImages = listOf(
                    ProjectImageInput("assets/shared.png", sharedVision.absolutePath),
                    ProjectImageInput("assets/legacy-alias.png", legacyAliasedPath),
                ),
            ),
        ) + toolExchange(
            "call-b-shot",
            "browser_shot",
            AgentToolResult(
                callId = "call-b-shot",
                name = "browser_shot",
                content = """{"vision_attached":true}""",
                imagePath = sharedShot.absolutePath,
                imageMime = "image/webp",
            ),
        )
        val historyB = listOf(compactedAwayUserB, AgentMessage.assistant("Noted"), retainedUserB) + retainedToolsB
        store.save(historyB, interrupted = false, expectedSessionId = sessionB)
        store.compact(historyB, listOf(retainedUserB) + retainedToolsB, "Compacted older turn.", null, sessionB)

        val queuedMsgB = AgentMessage.user("Queued turn in B").copy(
            userImagePath = sharedQueuedFrame.absolutePath,
            mediaInputs = listOf(MediaInput(InputModality.Audio, sharedQueuedAudio.absolutePath, "audio/m4a", extractedTrack = true)),
        )
        store.enqueueComposerMessage(sessionB, queuedMsgB)
        assertEquals(1, store.composerInboxCount(sessionB))

        // Keep session C selected so session B's composer_inbox stays queued in SQLite during deletion of A.
        store.select(sessionC)
        val vm = newViewModel(store)
        awaitState(vm) { it.ready && !it.projectLoading && it.currentSessionId == sessionC }

        vm.deleteSession(sessionA)
        awaitState(vm) { it.sessions.none { row -> row.id == sessionA } && it.currentSessionId == sessionC }
        assertEquals("Session B's queued message must remain in composer_inbox", 1, store.composerInboxCount(sessionB))

        awaitCleanup("session A unique files removed while shared files survive") {
            !aOnlyFile.exists() && !aOnlyVision.exists()
        }

        // Every file still referenced by session B (active, compacted, queued, legacy-aliased, or cross-inbox) must survive.
        assertArrayEquals("shared-from-inbox-a".toByteArray(), crossReferencedInInboxA.readBytes())
        assertArrayEquals("shared-vision".toByteArray(), sharedVision.readBytes())
        assertArrayEquals("legacy-alias-vision".toByteArray(), legacyAliasedVision.readBytes())
        assertArrayEquals("shared-active-frame".toByteArray(), sharedActiveFrame.readBytes())
        assertArrayEquals("shared-compacted-frame".toByteArray(), sharedCompactedFrame.readBytes())
        assertArrayEquals("shared-queued-frame".toByteArray(), sharedQueuedFrame.readBytes())
        assertArrayEquals("shared-queued-audio".toByteArray(), sharedQueuedAudio.readBytes())
        assertArrayEquals("shared-shot".toByteArray(), sharedShot.readBytes())
    }

    @Test fun deletingAnotherSessionPreservesStagedComposerAttachmentsInSelectedSession() = runBlocking {
        val store = CodingSessions(app)
        val sessionA = requireNotNull(store.create(null).id)
        store.rename(sessionA, "Session A")
        val sessionB = requireNotNull(store.create(null).id)
        store.rename(sessionB, "Session B")

        val inboxA = SharedFileCopy.sessionInbox(app, sessionA)
        val aSecret = writeText(File(inboxA, "a-only.txt"), "remove-a")

        val authority = "com.kaiser.rivet.staged-attachment-survives-delete"
        val info = ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        val documents = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        val pickedSource = writeText(externalTemp.newFile("draft-notes.txt"), "Unsent staged attachment in B")
        documents.nodes["draft-notes.txt"] = TestDocumentsProvider.Node("draft-notes.txt", "root", false, pickedSource)
        val uri = DocumentsContract.buildDocumentUri(authority, "draft-notes.txt")

        val sentRequests = mutableListOf<AgentRequest>()
        val provider = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection(): TestResult = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                sentRequests += request
                return AgentResponse(text = "Received draft")
            }
        }

        store.select(sessionB)
        val vm = newViewModel(store, provider)
        awaitState(vm) { it.ready && !it.projectLoading && it.currentSessionId == sessionB }

        vm.stageComposerAttachments(sessionB, listOf(uri), photo = false, temporary = null)
        val staged = withTimeout(5_000) {
            vm.composerAttachments.first { drafts ->
                drafts[sessionB]?.singleOrNull()?.let { !it.preparing && it.fileContext != null } == true
            }.getValue(sessionB).single()
        }
        val stagedInboxFile = File(SharedFileCopy.sessionInbox(app, sessionB), staged.name)
        assertTrue(stagedInboxFile.isFile)
        assertEquals("Unsent staged attachment in B", stagedInboxFile.readText())

        // Delete session A while session B holds the unsent staged attachment.
        vm.deleteSession(sessionA)
        awaitState(vm) { it.sessions.none { row -> row.id == sessionA } && it.currentSessionId == sessionB }

        awaitCleanup("deleted session A inbox removed") {
            !inboxA.exists() && !aSecret.exists()
        }

        assertEquals(listOf(staged.name), vm.composerAttachments.value[sessionB].orEmpty().map { it.name })
        assertTrue("Staged file in surviving session B must stay intact", stagedInboxFile.isFile)
        assertEquals("Unsent staged attachment in B", stagedInboxFile.readText())
        assertEquals("Unsent staged attachment in B", pickedSource.readText())

        // Sending in session B after deleting A must still succeed with the staged attachment.
        assertTrue(vm.send("Review my staged notes"))
        awaitState(vm) { !it.streaming && it.messages.lastOrNull()?.text == "Received draft" }
        assertTrue(sentRequests.any { request ->
            request.messages.any {
                it.role == AgentRole.User && it.composerAttachmentPaths.contains("inbox/${staged.name}")
            }
        })
    }

    @Test fun failedDatabaseDeleteLeavesPrivateFilesIntactAndRetryAfterSuccessCleansUp() = runBlocking {
        val store = CodingSessions(app)
        val sessionA = requireNotNull(store.create(null).id)
        store.rename(sessionA, "Session A")
        val sessionB = requireNotNull(store.create(null).id)
        store.rename(sessionB, "Session B")

        val inboxA = SharedFileCopy.sessionInbox(app, sessionA)
        val aSecret = writeText(File(inboxA, "secret.txt"), "must-survive-failed-delete")
        val aFrame = writeBytes(File(app.filesDir, "video-input/frame-fail-a.jpg"), "frame-fail-a".toByteArray())
        val aVision = writeBytes(File(app.filesDir, "project-vision/" + "f".repeat(64)), "vision-fail-a".toByteArray())
        val aShot = writeBytes(BrowserShotStore(app.filesDir, "fail-proj").newShot(now = 3001L), "shot-fail-a".toByteArray())
        val bSecret = writeText(File(SharedFileCopy.sessionInbox(app, sessionB), "b-keep.txt"), "keep-b")

        val messagesA = listOf(
            AgentMessage.user("Private A").copy(userImagePath = aFrame.absolutePath),
        ) + toolExchange(
            "call-fail-vision",
            "read_file",
            AgentToolResult(
                callId = "call-fail-vision",
                name = "read_file",
                content = """{"image_input":"Attached for vision."}""",
                projectImages = listOf(ProjectImageInput("assets/fail.png", aVision.absolutePath)),
            ),
        ) + toolExchange(
            "call-fail-shot",
            "browser_shot",
            AgentToolResult(
                callId = "call-fail-shot",
                name = "browser_shot",
                content = """{"vision_attached":true}""",
                imagePath = aShot.absolutePath,
                imageMime = "image/webp",
            ),
        )
        store.save(messagesA, interrupted = false, expectedSessionId = sessionA)
        store.select(sessionB)

        val vm = newViewModel(store)
        awaitState(vm) { it.ready && !it.projectLoading && it.currentSessionId == sessionB }

        // Force the SQLite delete transaction for session A to abort and roll back.
        val triggerName = "block_delete_session_a"
        store.withAlarmDatabase { db ->
            db.execSQL(
                "CREATE TRIGGER $triggerName BEFORE DELETE ON sessions " +
                    "WHEN OLD.id = '${sessionA.replace("'", "''")}' " +
                    "BEGIN SELECT RAISE(ABORT, 'simulated delete failure'); END",
            )
        }
        try {
            vm.deleteSession(sessionA)
            awaitState(vm) { it.error != null || it.notice != null }
            delay(150)

            assertTrue("Session A must still exist after rolled-back delete", store.list().any { it.id == sessionA })
            assertEquals("must-survive-failed-delete", aSecret.readText())
            assertArrayEquals("frame-fail-a".toByteArray(), aFrame.readBytes())
            assertArrayEquals("vision-fail-a".toByteArray(), aVision.readBytes())
            assertArrayEquals("shot-fail-a".toByteArray(), aShot.readBytes())
        } finally {
            store.withAlarmDatabase { db -> db.execSQL("DROP TRIGGER IF EXISTS $triggerName") }
        }

        // Once the database delete succeeds, session A's owned inbox and unreferenced private media must be removed.
        vm.deleteSession(sessionA)
        awaitState(vm) { it.sessions.none { row -> row.id == sessionA } }
        assertTrue(store.list().none { it.id == sessionA })

        awaitCleanup("session A files removed after successful retry delete") {
            !inboxA.exists() && !aSecret.exists() && !aFrame.exists() && !aVision.exists() && !aShot.exists()
        }
        assertEquals("keep-b", bSecret.readText())
    }

    @Test fun refusedDeleteOfActiveRunningSessionKeepsItsPrivateFilesUntilIdleDeleteSucceeds() = runBlocking {
        val store = CodingSessions(app)
        val activeId = requireNotNull(store.create(null).id)
        store.rename(activeId, "Active Session")
        val otherId = requireNotNull(store.create(null).id)
        store.rename(otherId, "Other Session")

        val activeInbox = SharedFileCopy.sessionInbox(app, activeId)
        val activeFile = writeText(File(activeInbox, "live-secret.txt"), "still-running")
        val activeFrame = writeBytes(File(app.filesDir, "video-input/frame-live.jpg"), "live-frame".toByteArray())
        store.save(
            listOf(AgentMessage.user("Earlier").copy(userImagePath = activeFrame.absolutePath), AgentMessage.assistant("Ok")),
            interrupted = false,
            expectedSessionId = activeId,
        )
        store.select(activeId)

        val turnStarted = CompletableDeferred<Unit>()
        val releaseTurn = CompletableDeferred<Unit>()
        val provider = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection(): TestResult = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                turnStarted.complete(Unit)
                releaseTurn.await()
                return AgentResponse(text = "Finished")
            }
        }

        val vm = newViewModel(store, provider)
        awaitState(vm) { it.ready && !it.projectLoading && it.currentSessionId == activeId }

        try {
            assertTrue(vm.send("Keep working"))
            withTimeout(5_000) { turnStarted.await() }
            assertTrue(vm.runRegistry.activeRuns.value.containsKey(activeId))

            vm.deleteSession(activeId)
            delay(150)

            assertTrue("Active session must not be deleted while running", store.list().any { it.id == activeId })
            assertEquals("still-running", activeFile.readText())
            assertArrayEquals("live-frame".toByteArray(), activeFrame.readBytes())
        } finally {
            releaseTurn.complete(Unit)
        }

        awaitState(vm) { !it.streaming && it.messages.lastOrNull()?.text == "Finished" }
        withTimeout(5_000) {
            while (vm.runRegistry.activeRuns.value.containsKey(activeId) || vm.runRegistry.isQueued(activeId)) {
                delay(10)
            }
        }

        // Now that the session is idle, deletion must succeed and clean up its private files.
        vm.deleteSession(activeId)
        awaitState(vm) { it.sessions.none { row -> row.id == activeId } }
        assertTrue(store.list().none { it.id == activeId })

        awaitCleanup("previously active session cleaned up after idle delete") {
            !activeInbox.exists() && !activeFile.exists() && !activeFrame.exists()
        }
    }
}
