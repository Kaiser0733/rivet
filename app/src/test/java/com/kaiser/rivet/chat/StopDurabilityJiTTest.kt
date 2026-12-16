package com.kaiser.rivet.chat

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StopDurabilityJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store by lazy { CodingSessions(app) }
    private val calls = AtomicInteger()
    private val reached = CompletableDeferred<Unit>()
    private val leaving = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val models = mutableListOf<ChatViewModel>()
    private val note = "Check the parser."
    private lateinit var id: String

    @Before fun prepare() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app.deleteDatabase("coding-sessions.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
        id = requireNotNull(store.create(null).id)
        store.rename(id, "Manual")
    }

    @After fun finish() = runBlocking {
        release.complete(Unit)
        models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
        Dispatchers.resetMain()
    }

    private suspend fun open(text: String, resume: Boolean = false): ChatViewModel {
        val config = ProviderConfig("test", ProviderType.Anthropic, "Test", "https://example.invalid", "claude-x")
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "Fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (calls.incrementAndGet() == 2 && resume) return AgentResponse("Continued.")
                check(calls.get() == 1)
                try {
                    onReasoning(note)
                    if (text.isNotEmpty()) onDelta(text)
                    reached.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        leaving.complete(Unit)
                        release.await()
                    }
                }
            }
        }
        val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") },
            { _, _ -> provider })
        models += vm
        withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
        return vm
    }

    private suspend fun exercise(text: String, switch: Boolean, checkMarker: Boolean = false) {
        val vm = open(text)
        assertTrue(vm.send("Continue"))
        withTimeout(5_000) {
            reached.await()
            vm.uiState.first { it.streamingReasoning == note && it.streamingText == text }
        }
        val run = requireNotNull(vm.runRegistry.activeRuns.value[id])
        if (checkMarker) database { db ->
            db.execSQL("CREATE TABLE stopped_marker(flag INTEGER)")
            db.execSQL("CREATE TRIGGER observe_marker AFTER UPDATE OF interrupted ON sessions " +
                "WHEN EXISTS (SELECT 1 FROM active_events WHERE session_id = NEW.id AND instr(payload, '$note') > 0) " +
                "BEGIN INSERT INTO stopped_marker VALUES (NEW.interrupted); END")
        }
        lateinit var atStop: ChatUiState
        var alreadySaved = false
        try {
            vm.stop()
            withTimeout(5_000) { leaving.await() }
            atStop = vm.uiState.value
            alreadySaved = store.load(id).messages.lastOrNull()?.role == AgentRole.Assistant
            vm.stop()
            if (switch) {
                vm.newSession()
                val other = withTimeout(10_000) {
                    vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId != id }
                }
                assertTrue(other.messages.isEmpty())
                assertTrue(store.load(requireNotNull(other.currentSessionId)).messages.isEmpty())
                vm.resumeSession(id)
                withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
            }
            assertFalse(run.job!!.isCompleted)
        } finally {
            release.complete(Unit)
        }
        withTimeout(10_000) {
            vm.uiState.first { !it.streaming && it.currentSessionId == id && it.acceptedMessageCount > 0 }
        }
        val idle = store.load(id)
        withTimeout(10_000) { run.job!!.join() }
        val saved = CodingSessions(app).load(id)
        assertFalse(saved.interrupted)
        assertEquals(1, saved.messages.count { it.role == AgentRole.User })
        val tail = saved.messages.single { it.role == AgentRole.Assistant }
        assertTrue(tail.interrupted)
        assertEquals(note, tail.reasoning?.text)
        assertEquals(text, tail.text)
        if (switch) {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            val restored = open(text).uiState.value
            assertEquals("Manual", restored.currentSessionTitle)
            val row = restored.messages.last()
            assertTrue(row.interrupted)
            assertEquals(note, row.reasoning?.text)
            assertEquals(text, row.text)
        }
        assertEquals(1, calls.get())
        if (checkMarker) {
            val flags = database { db ->
                db.rawQuery("SELECT flag FROM stopped_marker", null).use { result ->
                    buildList { while (result.moveToNext()) add(result.getInt(0)) }
                }
            }
            assertTrue("No provider retry should be offered after a manual Stop: $flags",
                flags.isNotEmpty() && flags.all { it == 0 })
        }
        assertTrue("Stop showed idle before saving the partial reply; the row only appeared later",
            alreadySaved || (atStop.streaming && atStop.notice?.startsWith("Stopped") != true))
        if (!alreadySaved) {
            assertEquals("Stopping", liveStatusLabel(atStop.activity, false, false, false))
            assertTrue(atStop.streamingReasoning.isEmpty() && atStop.streamingText.isEmpty())
        }
        assertEquals("Idle must follow the committed partial", tail, idle.messages.last())
        assertFalse(idle.interrupted)
    }

    private fun <T> database(block: (android.database.sqlite.SQLiteDatabase) -> T) =
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use(block)

    @Test fun deliberateResumeAfterStopKeepsOnePromptAndMakesOneMoreRequest() = runBlocking<Unit> {
        val vm = open("Working", resume = true)
        assertTrue(vm.send("Continue"))
        withTimeout(15_000) {
            reached.await()
            vm.stop()
            release.complete(Unit)
            vm.runRegistry.activeRuns.first { it.isEmpty() }
            val shown = vm.uiState.value
            assertEquals("ResumeStopped", shown.errorAction?.name)
            assertFalse(shown.interruptedTurn)
            assertEquals(1, calls.get())
            vm.retryVisibleFailure(shown)
            vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Continued." }
            vm.retryVisibleFailure(shown)
            assertEquals(2, calls.get())
            assertEquals(1, store.load(id).messages.count { it.text == "Continue" })
        }
    }

    @Test fun pendingSaveDoesNotReadAsThinkingOrLoseAnApproval() {
        assertEquals("Waiting for approval", liveStatusLabel("Stopping…", false, false, true))
        assertEquals("Stopping", liveStatusLabel("Stopping…", false, false, false))
    }

    @Test fun insertingAStoppedRowDoesNotTemporarilyArmARetry() = runBlocking {
        exercise("", switch = false, checkMarker = true)
    }

    @Test fun aFailedPartialWriteIsNotReportedAsAStoppedAndSavedTurn() = runBlocking<Unit> {
        val vm = open("")
        assertTrue(vm.send("Continue"))
        withTimeout(5_000) { vm.uiState.first { it.streamingReasoning == note } }
        val run = requireNotNull(vm.runRegistry.activeRuns.value[id])
        database { db ->
            db.execSQL("CREATE TRIGGER fail_partial BEFORE INSERT ON active_events " +
                "WHEN instr(NEW.payload, '$note') > 0 BEGIN SELECT RAISE(ABORT, 'fixture refused'); END")
        }
        try {
            vm.stop()
            withTimeout(5_000) { leaving.await() }
        } finally {
            release.complete(Unit)
        }
        withTimeout(10_000) { run.job!!.join() }
        val state = vm.uiState.value
        assertFalse(state.streaming)
        assertFalse(state.notice?.startsWith("Stopped") == true)
        assertTrue("A missing partial must be described as a save failure", state.error?.contains("save") == true)
        assertTrue(state.errorAction != ChatErrorAction.RetryTurn)
        assertEquals(1, calls.get())
        assertFalse(store.load(id).messages.any { it.role == AgentRole.Assistant })
    }

    @Test fun stopDuringReasoningDoesNotAnnounceADurableReplyTooSoon() = runBlocking {
        exercise("", switch = false)
    }

    @Test fun stopWithPartialTextThenSwitchAndReopenKeepsOneInterruptedRow() = runBlocking {
        exercise("Partial answer", switch = true)
    }
}
