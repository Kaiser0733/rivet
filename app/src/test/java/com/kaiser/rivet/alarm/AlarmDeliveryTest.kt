package com.kaiser.rivet.alarm

import android.app.AlarmManager
import android.app.Application
import android.app.job.JobScheduler
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.DirectoryRunStorage
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.RunJournal
import com.kaiser.rivet.agent.RunMachine
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.GoalState
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.agent.isHumanUserTurn
import com.kaiser.rivet.chat.ChatErrorAction
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.SessionRun
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AutonomyStore
import com.kaiser.rivet.storage.SessionGoalStore
import com.kaiser.rivet.storage.SessionModelSelection
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmDeliveryTest {
    private class Fixture(val app: Application) : ProviderClient {
        var config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Notebook",
            "https://cloud.invalid/v1", "small-model")
        var beforeSnapshot: suspend () -> Unit = {}
        var alarmLoadFailure: String? = null
        val source = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(config, "test-key")
            override suspend fun loadForAlarm(selection: SessionModelSelection): ProviderRuntimeResult {
                beforeSnapshot()
                alarmLoadFailure?.let { return ProviderRuntimeResult.Failure(it) }
                return load()
            }
        }
        val registry = SessionRunRegistry(app)
        val db = registry.sessions
        val alarms = AlarmStore(app, db)
        val calls = CopyOnWriteArrayList<AgentRequest>()
        lateinit var vm: ChatViewModel
        lateinit var ticket: AlarmTicket
        var reply: suspend (AgentRequest) -> AgentResponse = { AgentResponse("Notebook checked.") }
        override suspend fun listModels() = emptyList<ModelInfo>()
        override suspend fun testConnection() = TestResult(true, "Fixture")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            calls += request
            return when (calls.size) {
                1 -> AgentResponse(toolCalls = listOf(AgentToolCall("wake", AlarmTool.NAME,
                    """{"time":"10hr","message":"Check the notebook"}""")))
                2 -> AgentResponse("Waiting for my alarm.")
                else -> reply(request)
            }
        }

        suspend fun arm(withGoal: Boolean, newGoalRounds: Int?) {
            val id = checkNotNull(db.create(null).id)
            db.rename(id, "Training")
            db.setModelSelection(id, SessionModelSelection(config.id, config.model))
            if (withGoal) {
                SessionGoalStore(app).save(id, GoalDocument("Wait for notebook", GoalState.Active,
                    "2026-12-12", id, roundsStarted = 1, maxRounds = 2, id = "goal-fixture"))
            }
            vm = ChatViewModel(app, db, source, { _, _ -> this }, runRegistry = registry)
            vm.uiState.first { it.ready && it.currentSessionId == id && !it.projectLoading }
            val task = "Check the notebook in ten hours."
            check(vm.send(if (newGoalRounds == null) task else "/goal --rounds $newGoalRounds $task"))
            val review = vm.uiState.first {
                it.pendingApproval != null || it.error != null ||
                    !it.streaming && it.messages.any { row -> row.text == "Waiting for my alarm." }
            }
            if (newGoalRounds == 1) {
                assertNull(review.pendingApproval)
                assertNull(review.error)
                registry.activeRuns.first { it.isEmpty() }
                return
            }
            assertNull(review.pendingApproval)
            assertNull(review.error)
            vm.uiState.first { !it.streaming && it.messages.any { row -> row.text == "Waiting for my alarm." } }
            registry.activeRuns.first { it.isEmpty() }
            ticket = checkNotNull(alarms.read(id)?.pending) { db.load(id).messages.flatMap { it.toolResults }.toString() }
            assertEquals(2, calls.size)
        }

        suspend fun run(online: Boolean = true, runs: SessionRunRegistry = registry,
                        checkNetwork: () -> Boolean = { online }) =
            runAlarm(app, ticket.id, ticket.jobId, runs, network = checkNetwork) {
                ChatViewModel(app, runs.sessions, source, { _, _ -> this }, runRegistry = runs, alarmRunner = true)
            }

        suspend fun dispose() {
            if (::vm.isInitialized) vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            registry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    private fun fixture(withGoal: Boolean = false, newGoalRounds: Int? = null,
                        autonomy: AutonomyMode? = null,
                        block: suspend Fixture.() -> Unit) = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val settings = AutonomyStore(app)
        val previous = if (autonomy != null) settings.mode.first() else null
        if (autonomy != null) settings.setMode(autonomy)
        val holder = Fixture(app)
        try {
            withTimeout(30_000) { holder.arm(withGoal, newGoalRounds); holder.block() }
        } finally {
            if (previous != null) settings.setMode(previous)
            holder.dispose()
            Dispatchers.resetMain()
        }
    }

    @Test fun coldJobAfterLongDelayResumesOwnerNotSelectedChatOnce() = fixture {
        assertTrue(run())
        ticket = ticket.makeDue(db, late = 3 * DAY)
        assertTrue(run(online = false))
        assertEquals(2, calls.size)
        val selected = checkNotNull(db.create(null).id)
        val previous = db.load(ticket.session).messages
        val cold = SessionRunRegistry(app)
        try {
            assertFalse(run(runs = cold))
            assertFalse(run(runs = cold))
            assertEquals(alarms.read(ticket.session).toString(), 3, calls.size)
            val outcome = checkNotNull(alarms.read(ticket.session))
            assertEquals(AlarmPhase.Completed, outcome.phase)
            val receipt = outcome.receipt.describe(ticket.due)
            for (stage in listOf("job+", "claim+", "provider+", "response+", "reply+")) {
                assertTrue(receipt, stage in receipt)
            }
            assertFalse("Notebook" in receipt || "test-key" in receipt)
            val saved = db.load(ticket.session).messages
            assertEquals(previous, saved.take(previous.size))
            assertEquals(1, saved.count { it.isHumanUserTurn })
            assertEquals(1, saved.count { it.internalContext?.kind == ALARM_CONTEXT })
            assertEquals("Notebook checked.", saved.last().text)
            assertEquals(selected, db.load().id)
            assertTrue(db.load().messages.isEmpty())
            val wake = calls.last()
            val before = calls[1].messages
            val codec = kotlinx.serialization.builtins.ListSerializer(AgentMessage.serializer())
            val json = kotlinx.serialization.json.Json
            assertArrayEquals(json.encodeToString(codec, before).toByteArray(),
                json.encodeToString(codec, wake.messages.take(before.size)).toByteArray())
            assertEquals("small-model", wake.model)
            assertEquals(1, wake.messages.count { it.isHumanUserTurn })
            assertEquals(1, wake.messages.count { it.provenance == MessageProvenance.Observation &&
                it.text.contains("AI alarm") && it.text.contains("Check the notebook") })
            assertTrue(wake.tools.any { it.name == AlarmTool.NAME })
            assertEquals(calls[0].tools, wake.tools)
        } finally { cold.scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    @Test fun coldWakeUsesFullNormalBrowserToolsAndNormalStatus() = fixture {
        ticket = ticket.makeDue(db, late = 4_000)
        val cold = SessionRunRegistry(app)
        try {
            reply = {
                if (calls.size == 3) AgentResponse(toolCalls = listOf(
                    AgentToolCall("status", "browser_status", "{}"),
                    AgentToolCall("reset", "browser_reset", """{"reopen":false}"""),
                )) else AgentResponse("Browser checked.")
            }
            assertFalse(run(runs = cold))
            val wake = calls[2]
            assertEquals(calls[0].tools, wake.tools)
            assertEquals(com.kaiser.rivet.browser.BrowserTools.definitions.map { it.name }.toSet(),
                wake.tools.map { it.name }.filter { it.startsWith("browser_") }.toSet())
            val results = calls.last().messages.flatMap { it.toolResults }.associateBy { it.callId }
            val status = results.getValue("status")
            assertTrue(status.content, !status.error && "\"alive\":" in status.content &&
                "\"tier\":" in status.content)
            val reset = results.getValue("reset")
            assertTrue(reset.content, !reset.error && "browser_foreground_required" !in reset.content)
            assertEquals(4, calls.size)
        } finally { cold.scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    @Test fun wakeToolsMatchNormalTurnToolsByteForByte() = fixture {
        ticket = ticket.makeDue(db)
        assertFalse(run())
        fun wireTools(request: AgentRequest): ByteArray = kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.json.JsonArray.serializer(),
            kotlinx.serialization.json.JsonArray(request.tools.map { tool ->
                kotlinx.serialization.json.buildJsonObject {
                    put("name", kotlinx.serialization.json.JsonPrimitive(tool.name))
                    put("description", kotlinx.serialization.json.JsonPrimitive(tool.description))
                    put("parameters", tool.parameters)
                    put("guidance", kotlinx.serialization.json.JsonPrimitive(tool.guidance))
                }
            })).toByteArray()
        val normal = wireTools(calls[0])
        val wake = wireTools(calls[2])
        assertArrayEquals("wake tools must equal normal-turn tools byte for byte", normal, wake)
        assertEquals(calls[0].tools, calls[2].tools)
        println("HB_WAKE_TOOLS_BYTES=${wake.size}")
    }

    @Test fun wakeFramingIsPlainAndItsAdvertisedArchiveToolWorks() = fixture {
        ticket = ticket.makeDue(db)
        reply = { request ->
            when (calls.size) {
                3 -> AgentResponse(toolCalls = listOf(
                    AgentToolCall("archive", "search_archive", """{"queries":["notebook"]}""")))
                else -> {
                    val result = request.messages.flatMap { it.toolResults }.single { it.callId == "archive" }
                    assertTrue(result.content, !result.error && "notebook" in result.content)
                    assertFalse("workspace_unavailable" in result.content)
                    AgentResponse("Archive searched.")
                }
            }
        }
        assertFalse(run())
        val wake = calls[2]
        assertEquals(calls[0].tools, wake.tools)
        assertTrue(wake.tools.any { it.name == "search_archive" })
        val event = wake.messages.first { it.provenance == MessageProvenance.Observation && "AI alarm" in it.text }
        assertFalse(event.text,
            "only public HTTPS" in event.text || "No existing tabs" in event.text ||
                "foreground review" in event.text || "Not a new user request" in event.text)
        assertTrue(event.text, "Scheduled turn; not a new human message." in event.text)
        assertTrue(event.text, "Tools and approval modes are the same as a normal turn." in event.text)
        assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
        assertEquals(4, calls.size)
    }

    @Test fun wakeCanListAndCancelItsStagedSuccessor() = fixture {
        ticket = ticket.makeDue(db)
        val args = """{"time":"1hr","message":"follow up"}"""
        lateinit var next: AlarmTicket
        reply = { request ->
            when (calls.size) {
                3 -> AgentResponse(toolCalls = listOf(AgentToolCall("next", AlarmTool.NAME, args)))
                4 -> {
                    next = checkNotNull(alarms.read(ticket.session)?.successor)
                    assertTrue(request.tools.any { it.name == AlarmTool.NAME })
                    AgentResponse(toolCalls = listOf(
                        AgentToolCall("list", "list_alarms", "{}"),
                        AgentToolCall("cancel", "cancel_alarm", """{"id":"${next.id}"}"""),
                    ))
                }
                5 -> {
                    val results = request.messages.flatMap { it.toolResults }.associateBy { it.callId }
                    assertTrue(results.getValue("list").content,
                        "Pending:" in results.getValue("list").content && next.id in results.getValue("list").content)
                    assertFalse(results.getValue("cancel").error)
                    assertTrue("canceled" in results.getValue("cancel").content)
                    AgentResponse("Successor canceled.")
                }
                else -> error("unexpected call")
            }
        }
        assertFalse(run())
        assertNull(alarms.read(ticket.session)?.successor)
        assertTrue(alarms.pending().isEmpty())
        assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
        assertEquals(5, calls.size)
    }

    @Test fun wakeOffersAndAttemptsTermuxCommandLikeANormalTurn() = fixture(autonomy = AutonomyMode.Yolo) {
        ticket = ticket.makeDue(db)
        reply = {
            if (calls.size == 3) AgentResponse(toolCalls = listOf(
                AgentToolCall("terminal", "termux_command", """{"command":"pwd"}"""),
            )) else AgentResponse("The terminal is unavailable.")
        }
        assertFalse(run())
        assertNull(registry.approvals.pending.value)
        assertEquals(calls[0].tools, calls[2].tools)
        assertTrue(calls[2].tools.any { it.name == "termux_command" })
        val result = db.load(ticket.session).messages.flatMap { it.toolResults }.single { it.callId == "terminal" }
        assertTrue(result.content, "alarm_review_required" !in result.content &&
            "AlarmApprovalDeferred" !in result.content)
        assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
        assertEquals(4, calls.size)
    }

    @Test fun modelKnowsWhenAndroidAcceptedTheExactTimer() = fixture {
        val saved = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmSignal.Exact, saved.receipt.signal)
        val result = db.load(ticket.session).messages.flatMap { it.toolResults }.single { it.callId == "wake" }
        assertTrue(result.content, "Exact timer requested. Android can still delay it while idle." in result.content)
    }

    @Test fun interruptedFollowUpDistinguishesAToolResponseFromASavedAnswer() = fixture {
        ticket = ticket.makeDue(db)
        val entered = CompletableDeferred<Unit>()
        reply = {
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("file", "list_directory", "{}")))
            else { entered.complete(Unit); awaitCancellation() }
        }
        coroutineScope {
            val work = async { run() }
            entered.await()
            work.cancelAndJoin()
        }
        val fresh = SessionRunRegistry(app)
        try {
            val reopened = checkNotNull(AlarmStore(app, fresh.sessions).read(ticket.session))
            assertEquals(AlarmPhase.Unknown, reopened.phase)
            val line = reopened.receipt.describe(ticket.due)
            assertTrue(line, "calls=2" in line && "returned=1" in line && "stop=" in line)
            assertFalse("reply+" in line)
            assertFalse(run(runs = fresh))
            assertEquals(4, calls.size)
        } finally { fresh.scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    @Test fun visibleOwnerGetsTheReplyAndASecondJobCannotRaceTheSameRequest() = fixture {
        ticket = ticket.makeDue(db)
        val sending = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        reply = { sending.complete(Unit); release.await(); AgentResponse("I woke once.") }
        coroutineScope {
            val request = async { run() }
            sending.await()
            assertEquals(AlarmPhase.Claimed, alarms.read(ticket.session)?.phase)
            assertFalse(run())
            release.complete(Unit)
            assertFalse(request.await())
        }
        assertEquals(3, calls.size)
        assertEquals("I woke once.", vm.uiState.value.messages.last().text)
        assertEquals(1, vm.uiState.value.messages.count { it.internalContext?.kind == ALARM_CONTEXT })
    }

    @Test fun savedAlarmReplyIsSettledBeforeAWaitingForegroundTurnCanTakeTheChat() = fixture {
        ticket = ticket.makeDue(db)
        val sending = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        reply = {
            if (calls.size == 3) {
                sending.complete(Unit)
                release.await()
                AgentResponse("Alarm reply.")
            } else AgentResponse("Foreground reply.")
        }
        coroutineScope {
            val request = async { run() }
            sending.await()
            val released = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                registry.activeRuns.first { it.isEmpty() }
                AlarmStore.revision.value to registry.lastRun?.alarmId
            }
            release.complete(Unit)
            val (receiptRevision, alarmOwner) = released.await()
            assertTrue(vm.send("A different foreground question"))
            assertFalse(request.await())
            vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Foreground reply." }
            assertEquals(AlarmStore.revision.value, receiptRevision)
            assertNull(alarmOwner)
        }
        assertEquals(4, calls.size)
        val record = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Completed, record.phase)
        val claim = checkNotNull(record.receipt.claimEventId)
        val reply = checkNotNull(record.receipt.replyEventId)
        assertTrue(reply > claim)
        val saved = db.load(ticket.session).messages
        assertEquals(listOf("Alarm reply.", "A different foreground question", "Foreground reply."),
            saved.takeLast(3).map { it.text })
    }

    @Test fun stopDuringAHeavyReplyBlocksAutomaticReplayButAllowsExplicitResume() = fixture {
        ticket = ticket.makeDue(db)
        val sending = CompletableDeferred<Unit>()
        reply = { sending.complete(Unit); awaitCancellation() }
        coroutineScope {
            val request = async { run() }
            sending.await()
            vm.stop()
            request.await()
        }
        assertFalse(run())
        assertEquals(3, calls.size)
        assertFalse(vm.uiState.value.streaming)
        assertFalse(vm.retryInterruptedTurn())
        val row = vm.uiState.value
        assertEquals("ResumeAlarm", row.errorAction?.name)
        assertEquals("You stopped the alarm turn.", row.error)
        assertEquals("user-stop", alarms.read(ticket.session)?.receipt?.stop)
        reply = { AgentResponse("Explicitly resumed.") }
        vm.retryVisibleFailure(row)
        vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Explicitly resumed." }
        assertEquals(4, calls.size)
    }

    @Test fun serverErrorWithRetryAfterDoesNotSendAnotherRequestOrReplayHumanPrompt() = fixture {
        ticket = ticket.makeDue(db)
        reply = { throw ProviderError.Server(503, retryAfterMs = 0) }
        assertFalse(run())
        val outcome = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Unknown, outcome.phase)
        assertNotNull(outcome.receipt.providerAt)
        assertNull(outcome.receipt.responseAt)
        assertNull(outcome.receipt.replyAt)
        assertEquals(3, calls.size)
        vm.retryFailedTurn()
        assertFalse(run())
        assertEquals(3, calls.size)
        assertFalse(vm.uiState.value.streaming)
    }

    @Test fun wakeRetriesPreDispatchNetworkFailureBeforeAnyProviderRequest() = fixture {
        ticket = ticket.makeDue(db)
        markNetworkValidated(app)
        var wakeCalls = 0
        reply = {
            wakeCalls++
            if (wakeCalls == 1) throw ProviderError.Network("dns")
            AgentResponse("Woke after retry.")
        }
        assertFalse(run())
        assertEquals(4, calls.size)
        assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
        assertEquals("Woke after retry.", db.load(ticket.session).messages.last().text)
    }

    @Test fun possiblyChargedWakeLossStaysNamedStopAndResumeWithoutResend() = fixture {
        ticket = ticket.makeDue(db)
        reply = { throw ProviderError.Network("reset") }
        assertFalse(run())
        assertEquals(3, calls.size)
        assertEquals(AlarmPhase.Unknown, alarms.read(ticket.session)?.phase)
        val shown = vm.uiState.value
        assertEquals("ResumeAlarm", shown.errorAction?.name)
        assertTrue(shown.error.orEmpty(), "may have received this request" in shown.error.orEmpty())
        assertTrue(shown.error.orEmpty(), "Rivet didn't resend it" in shown.error.orEmpty())
    }

    private fun markNetworkValidated(app: Application) {
        val manager = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        val network = checkNotNull(manager.activeNetwork)
        val capabilities = ShadowNetworkCapabilities.newInstance().also {
            val shadowCaps = shadowOf(it)
            shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
    }

    @Test fun changedAccountRouteRefusesWithoutFallingBack() = fixture {
        ticket = ticket.makeDue(db)
        config = config.copy(baseUrl = "https://other.invalid/v1")
        assertFalse(run())
        assertEquals(AlarmPhase.Blocked, alarms.read(ticket.session)?.phase)
        assertEquals(2, calls.size)
    }

    @Test fun raisingAutonomyWhileAsleepIsNotAnUnattendedGrant() = fixture {
        ticket = ticket.makeDue(db)
        val settings = AutonomyStore(app)
        val previous = settings.mode.first()
        try {
            settings.setMode(AutonomyMode.Yolo)
            assertFalse(run())
            assertEquals(2, calls.size)
            assertEquals(AlarmPhase.Blocked, alarms.read(ticket.session)?.phase)
        } finally {
            settings.setMode(previous)
        }
    }

    @Test fun stopBeforeTheWakeDisarmsAndCannotBeReplayed() = fixture {
        ticket = ticket.makeDue(db)
        vm.stop()
        assertFalse(run())
        assertEquals(2, calls.size)
    }

    @Test fun coldWakeTimeoutReopensWithReceiptAndResumesOnlyOnTap() = fixture {
        ticket = ticket.makeDue(db)
        val cold = SessionRunRegistry(app)
        vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        registry.scope.coroutineContext[Job]?.cancelAndJoin()
        reply = { throw ProviderError.Timeout() }
        try {
            assertFalse(run(runs = cold))
            assertFalse(run(runs = cold))
        } finally { cold.scope.coroutineContext[Job]?.cancelAndJoin() }
        val reopened = SessionRunRegistry(app)
        try {
            val chat = ChatViewModel(app, reopened.sessions, source, { _, _ -> this }, runRegistry = reopened)
            try {
                suspend fun awaitPhase(phase: String, ready: (com.kaiser.rivet.chat.ChatUiState) -> Boolean) =
                    kotlinx.coroutines.withTimeoutOrNull(10_000) { chat.uiState.first { ready(it) } }
                        ?: error("$phase: calls=" + calls.size + " phase=" + alarms.read(ticket.session)?.phase +
                            " ready=" + chat.uiState.value.ready + " error=" + chat.uiState.value.error +
                            " action=" + chat.uiState.value.errorAction + " streaming=" + chat.uiState.value.streaming)
                val row = awaitPhase("open") { it.ready && !it.projectLoading && it.error != null }
                assertEquals("ResumeAlarm", row.errorAction?.name)
                assertTrue("calls=1 returned=0" in row.errorDetails.orEmpty())
                assertEquals(3, calls.size)
                reply = { AgentResponse("Saved after reopening.") }
                chat.retryVisibleFailure(row)
                awaitPhase("resume") { !it.streaming && it.messages.lastOrNull()?.text == "Saved after reopening." }
                assertEquals(4, calls.size)
                assertEquals(1, db.load(ticket.session).messages.count { it.internalContext?.kind == ALARM_CONTEXT })
            } finally { chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        } finally {
            reopened.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun coldProcessLossRetainsSavedToolWorkAndResumeStagesOnlyOneSuccessor() = fixture {
        ticket = ticket.makeDue(db)
        dispose()
        val landed = System.currentTimeMillis()
        val wake = ticket.event(landed)
        val previous = db.load(ticket.session).messages
        val review = AgentToolCall("read-notebook", "browser_status", "{}")
        val completedTool = AgentToolResult(review.id, review.name,
            """{"browser":"open"}""", summary = "Checked notebook")
        db.save(previous + wake, interrupted = true, ticket.session, alarm = ticket)
        db.save(previous + wake + AgentMessage.assistant("", listOf(review)) +
            AgentMessage.tools(listOf(completedTool)), interrupted = true, ticket.session)
        alarms.trace(ticket) { receipt -> receipt.provider(false, landed).provider(true, landed)
            .provider(false, landed) }
        // The old owner cannot run its cancellation/final-reply callbacks after process death.
        db.withAlarmDatabase { sql ->
            val row = checkNotNull(alarmsRunningRowForTest(sql, ticket.session))
            val value = kotlinx.serialization.json.Json.encodeToString(
                AlarmSlot.serializer(), row.copy(process = "fixture-old-process"))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${ticket.session}"))
        }
        // The real first wake wrote its action-journal boundary before inference. Seed the
        // same boundary for this manually assembled transcript so effect dispatch is admitted.
        val anchor = InternalContext.digest("alarm:" + ticket.id)
        RunJournal(DirectoryRunStorage(File(app.filesDir,
            "run-journal/session-${InternalContext.digest(ticket.session)}")))
            .save(RunMachine.begin("coordinator", null, "Local action receipts", sessionId = ticket.session)
                .copy(turnAnchor = anchor, ownsActionJournal = true))
        val reopened = SessionRunRegistry(app)
        val chat = ChatViewModel(app, reopened.sessions, source, { _, _ -> this }, runRegistry = reopened)
        try {
            val row = chat.uiState.first { it.ready && !it.projectLoading && it.errorAction?.name == "ResumeAlarm" }
            assertEquals("Completed tool steps were saved, but no final reply was saved.", row.error)
            assertTrue(row.errorDetails.orEmpty(),
                "Rivet closed before saving the alarm reply." in row.errorDetails.orEmpty())
            assertEquals(2, calls.size)
            val originalAlarm = previous.flatMap { it.toolCalls }.single { it.name == AlarmTool.NAME }
            val retry = originalAlarm.copy(id = "fresh-call-id-same-alarm")
            lateinit var staged: AlarmTicket
            reply = { request ->
                assertTrue("A resumed wake may stage one successor",
                    request.tools.any { it.name == AlarmTool.NAME })
                when (calls.size) {
                    3 -> {
                        assertTrue(request.messages.flatMap { it.toolResults }.any { it == completedTool })
                        AgentResponse(toolCalls = listOf(retry))
                    }
                    4 -> {
                        val prior = request.messages.flatMap { it.toolResults }.single { it.callId == retry.id }
                        assertFalse(prior.content, prior.error)
                        staged = checkNotNull(alarms.read(ticket.session)?.successor)
                        AgentResponse(toolCalls = listOf(AgentToolCall("second-fresh-id", AlarmTool.NAME,
                            """{"time":"2hr","message":"second attempt"}""")))
                    }
                    else -> {
                        val second = request.messages.flatMap { it.toolResults }
                            .single { it.callId == "second-fresh-id" }
                        assertTrue(second.content, second.error && "already saved" in second.content)
                        AgentResponse("The saved notebook check is complete.")
                    }
                }
            }
            chat.retryVisibleFailure(row)
            chat.retryVisibleFailure(row)
            chat.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "The saved notebook check is complete." }
            reopened.activeRuns.first { it.isEmpty() }
            kotlinx.coroutines.withTimeout(5_000) {
                while (alarms.read(ticket.session)?.pending != staged) kotlinx.coroutines.delay(10)
            }
            assertEquals(5, calls.size)
            assertEquals(staged, alarms.read(ticket.session)?.pending)
            assertNull(alarms.read(ticket.session)?.successor)
            assertEquals(listOf(staged), alarms.pending())
            val jobs = app.getSystemService(JobScheduler::class.java)
            assertEquals(1, jobs.allPendingJobs.count { it.id == staged.jobId })
            val after = db.load(ticket.session).messages
            assertEquals(1, after.flatMap { it.toolResults }.count { it == completedTool })
            assertEquals(2, after.flatMap { it.toolResults }.count { it.name == AlarmTool.NAME && !it.error })
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            reopened.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun deadProcessWakeReArmsARetryAlarmWithPlainWordingThenCompletes() = fixture {
        dispose()
        val original = ticket.makeDue(db)
        val wake = original.event(System.currentTimeMillis())
        val previous = db.load(original.session).messages
        db.save(previous + wake, interrupted = true, original.session, alarm = original)
        db.withAlarmDatabase { sql ->
            val row = checkNotNull(alarmsRunningRowForTest(sql, original.session))
            val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                row.copy(phase = AlarmPhase.Claimed, process = "dead-process"))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${original.session}"))
        }
        AndroidAlarmScheduler(app).cancel(original)
        val jobs = app.getSystemService(JobScheduler::class.java)
        val manager = app.getSystemService(AlarmManager::class.java)
        alarms.reconcile()
        val job = checkNotNull(jobs.allPendingJobs.singleOrNull()) { "a dead wake must re-arm a retry alarm" }
        val token = checkNotNull(job.extras.getString(AndroidAlarmScheduler.ID))
        val retry = checkNotNull(alarms.pendingWake(token, job.id, fromTimer = false))
        assertNotEquals(original.id, retry.id)
        val now = System.currentTimeMillis()
        assertTrue("retry is a short delay", retry.due in (now + 45_000)..(now + 90_000))
        assertTrue(shadowOf(manager).scheduledAlarms.any { it.triggerAtMs == retry.due })
        AndroidAlarmScheduler(app).cancel(retry, includeJob = true)
        makeRetryDue(original.session, System.currentTimeMillis() - 1_000)
        ticket = checkNotNull(alarms.pendingWake(token, job.id, fromTimer = false))
        val sawRetryWording = java.util.concurrent.atomic.AtomicBoolean(false)
        reply = { request ->
            val wakeText = request.messages.last {
                it.provenance == MessageProvenance.Observation && "AI alarm" in it.text
            }.text
            if ("automatic retry" in wakeText && "earlier alarm" in wakeText) sawRetryWording.set(true)
            AgentResponse("Retry finished.")
        }
        val cold = SessionRunRegistry(app)
        try {
            assertFalse(run(runs = cold))
        } finally { cold.scope.coroutineContext[Job]?.cancelAndJoin() }
        assertTrue("retry wake must carry plain retry wording", sawRetryWording.get())
        assertEquals(AlarmPhase.Completed, alarms.read(original.session)?.phase)
        assertEquals("Retry finished.", db.load(original.session).messages.last().text)
    }

    @Test fun deadWakeRetryAlarmsAreBoundedAtTwo() = fixture {
        dispose()
        val original = ticket.makeDue(db)
        val wake = original.event(System.currentTimeMillis())
        val previous = db.load(original.session).messages
        db.save(previous + wake, interrupted = true, original.session, alarm = original)
        db.withAlarmDatabase { sql ->
            val row = checkNotNull(alarmsRunningRowForTest(sql, original.session))
            val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                row.copy(phase = AlarmPhase.Claimed, process = "dead-process"))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${original.session}"))
        }
        AndroidAlarmScheduler(app).cancel(original)
        alarms.reconcile()
        val jobs = app.getSystemService(JobScheduler::class.java)
        suspend fun pendingRetry() = jobs.allPendingJobs.singleOrNull()
            ?.let { job -> job.extras.getString(AndroidAlarmScheduler.ID)?.let { token ->
                alarms.pendingWake(token, job.id, fromTimer = false)?.let { token to it }
            } }
        val (firstToken, first) = checkNotNull(pendingRetry()) { "first retry required" }
        AndroidAlarmScheduler(app).cancel(first, includeJob = true)
        makeRetryDue(original.session, System.currentTimeMillis() - 1_000)
        ticket = checkNotNull(alarms.pendingWake(firstToken, first.jobId, fromTimer = false))
        reply = { throw ProviderError.Timeout() }
        val firstRun = SessionRunRegistry(app)
        try { assertFalse(run(runs = firstRun)) } finally { firstRun.scope.coroutineContext[Job]?.cancelAndJoin() }
        assertEquals(AlarmPhase.Unknown, alarms.read(original.session)?.phase)

        val (secondToken, second) = checkNotNull(pendingRetry()) { "second retry required" }
        assertNotEquals(first.id, second.id)
        AndroidAlarmScheduler(app).cancel(second, includeJob = true)
        makeRetryDue(original.session, System.currentTimeMillis() - 1_000)
        ticket = checkNotNull(alarms.pendingWake(secondToken, second.jobId, fromTimer = false))
        val secondRun = SessionRunRegistry(app)
        try { assertFalse(run(runs = secondRun)) } finally { secondRun.scope.coroutineContext[Job]?.cancelAndJoin() }
        assertEquals(AlarmPhase.Unknown, alarms.read(original.session)?.phase)
        assertNull("a third automatic retry must not be armed", jobs.allPendingJobs.singleOrNull())
        assertNull(pendingRetry())
    }

    private suspend fun Fixture.makeRetryDue(session: String, due: Long) {
        db.withAlarmDatabase { sql ->
            val key = "model-alarm/$session"
            val text = sql.rawQuery("SELECT value FROM metadata WHERE key=?", arrayOf(key)).use {
                check(it.moveToFirst()); it.getString(0)
            }
            val root = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject.toMutableMap()
            val retry = root["retry"]?.jsonObject?.toMutableMap() ?: error("missing retry ticket")
            retry["due"] = kotlinx.serialization.json.JsonPrimitive(due)
            root["retry"] = kotlinx.serialization.json.JsonObject(retry)
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?",
                arrayOf(kotlinx.serialization.json.JsonObject(root).toString(), key))
        }
    }

    private fun alarmsRunningRowForTest(sql: android.database.sqlite.SQLiteDatabase, session: String): AlarmSlot? =
        sql.rawQuery("SELECT value FROM metadata WHERE key=?", arrayOf("model-alarm/$session")).use {
            if (it.moveToFirst()) kotlinx.serialization.json.Json.decodeFromString(AlarmSlot.serializer(), it.getString(0))
            else null
        }

    @Test fun oldBuildUnknownSlotWithSavedToolWorkShowsSavedWorkOnReopen() = fixture {
        ticket = ticket.makeDue(db)
        dispose()
        val landed = System.currentTimeMillis()
        val wake = ticket.event(landed)
        val previous = db.load(ticket.session).messages
        val review = AgentToolCall("read-notebook-old", "browser_status", "{}")
        val completedTool = AgentToolResult(review.id, review.name,
            """{"browser":"open"}""", summary = "Checked notebook")
        db.save(previous + wake, interrupted = true, ticket.session, alarm = ticket)
        db.save(previous + wake + AgentMessage.assistant("", listOf(review)) +
            AgentMessage.tools(listOf(completedTool)), interrupted = true, ticket.session)
        alarms.trace(ticket) { receipt -> receipt.provider(false, landed).provider(true, landed) }
        val oldResult = "Rivet closed after starting. The request may have been billed. No retry."
        db.withAlarmDatabase { sql ->
            val row = checkNotNull(alarmsRunningRowForTest(sql, ticket.session))
            val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                row.copy(phase = AlarmPhase.Unknown, result = oldResult,
                    receipt = row.receipt.copy(stop = null, stopSdk = null)))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${ticket.session}"))
        }
        val reopened = SessionRunRegistry(app)
        val chat = ChatViewModel(app, reopened.sessions, source, { _, _ -> this }, runRegistry = reopened)
        try {
            val row = chat.uiState.first { it.ready && !it.projectLoading && it.errorAction?.name == "ResumeAlarm" }
            assertEquals("Completed tool steps were saved, but no final reply was saved.", row.error)
            assertTrue("old stop reason must stay in details",
                oldResult in row.errorDetails.orEmpty())
            val stored = checkNotNull(alarms.read(ticket.session))
            assertEquals("read-time migration must not rewrite the slot", AlarmPhase.Unknown, stored.phase)
            assertEquals(oldResult, stored.result)
            assertNull(stored.receipt.stop)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            reopened.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun wakeStopsAfterSixToolRoundsAndBlankReplyThenResumesOnceAfterReopen() = fixture {
        ticket = ticket.makeDue(db)
        dispose()
        val ids = (1..6).map { "check-$it" }
        reply = {
            val step = calls.size - 3
            if (step in ids.indices) AgentResponse("Checking...", toolCalls =
                listOf(AgentToolCall(ids[step], "browser_status", "{}")))
            else AgentResponse(" \t\n")
        }
        val cold = SessionRunRegistry(app)
        try {
            assertFalse(run(runs = cold))
            assertFalse(run(runs = cold))
        } finally { cold.scope.coroutineContext[Job]?.cancelAndJoin() }
        val stopped = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Unknown, stopped.phase)
        assertNull(stopped.receipt.replyEventId)
        assertEquals(stopped.receipt.toString(), 7, stopped.receipt.returned)
        assertEquals(9, calls.size)
        val reopened = SessionRunRegistry(app)
        val chat = ChatViewModel(app, reopened.sessions, source, { _, _ -> this }, runRegistry = reopened)
        try {
            val row = chat.uiState.first { it.ready && !it.projectLoading && it.error != null }
            assertEquals("ResumeAlarm", row.errorAction?.name)
            assertEquals(ids, row.messages.dropWhile { it.internalContext?.kind != ALARM_CONTEXT }
                .flatMap { it.toolResults }.map { it.callId })
            assertEquals("Completed tool steps were saved, but no final reply was saved.", row.error)
            assertTrue(row.errorDetails.orEmpty(),
                "The model stopped after using tools without a final reply." in row.errorDetails.orEmpty())
            assertEquals(9, calls.size)
            reply = { AgentResponse("The checks are complete.") }
            chat.retryVisibleFailure(row)
            chat.retryVisibleFailure(row)
            chat.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "The checks are complete." }
            reopened.activeRuns.first { it.isEmpty() }
            assertEquals(10, calls.size)
            assertEquals(ids, calls.last().messages.flatMap { it.toolResults }.map { it.callId }.filter { it in ids })
            val saved = db.load(ticket.session).messages
            assertEquals(1, saved.count { it.internalContext?.kind == ALARM_CONTEXT })
            assertEquals(ids, saved.dropWhile { it.internalContext?.kind != ALARM_CONTEXT }
                .flatMap { it.toolResults }.map { it.callId })
            assertEquals("The checks are complete.", saved.last().text)
            assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            reopened.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun emptyWakeDoesNotReportThePreviousAnswerAsNewGoalProgress() = fixture(withGoal = true) {
        ticket = ticket.makeDue(db)
        reply = {
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("seen", "browser_status", "{}")))
            else AgentResponse()
        }
        assertFalse(run())
        val stopped = vm.uiState.value
        assertEquals("ResumeAlarm", stopped.errorAction?.name)
        val note = checkNotNull(SessionGoalStore(app).load(ticket.session)).progress.last().text
        assertEquals(stopped.error, note)
        config = config.copy(baseUrl = "https://changed.invalid/v1")
        vm.retryVisibleFailure(stopped)
        vm.uiState.first { !it.streaming && it.error != stopped.error }
        assertEquals(4, calls.size)
        assertEquals(AlarmPhase.Unknown, alarms.read(ticket.session)?.phase)
    }

    @Test fun wakeWithOnlyInvisibleFormattingAfterAToolIsNotACompletedReply() = fixture {
        ticket = ticket.makeDue(db)
        reply = {
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("seen", "browser_status", "{}")))
            else AgentResponse("\u200B\uFEFF \u200D")
        }
        assertFalse(run())
        assertEquals(AlarmPhase.Unknown, alarms.read(ticket.session)?.phase)
        assertEquals("ResumeAlarm", vm.uiState.value.errorAction?.name)
        assertEquals("seen", db.load(ticket.session).messages.last().toolResults.single().callId)
        assertEquals(4, calls.size)
    }

    @Test fun progressingWakePassesSixRequestsAndTwelveActions() = fixture {
        ticket = ticket.makeDue(db)
        reply = {
            if (calls.size > 10) AgentResponse("All checks complete.") else AgentResponse(toolCalls =
                listOf("a", "b").map { key -> AgentToolCall("$key-${calls.size}", "browser_status", "{}") })
        }
        assertFalse(run())
        assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
        assertEquals(11, calls.size)
        assertEquals(16, calls.last().messages.flatMap { it.toolResults }.count { it.callId.contains("-") })
        assertEquals("All checks complete.", db.load(ticket.session).messages.last().text)
    }

    @Test fun wakeFailureCanBeResumedTwiceWithoutDuplicatingAnEventOrToolResult() = fixture {
        ticket = ticket.makeDue(db)
        reply = { when (calls.size) {
            3 -> AgentResponse(toolCalls = listOf(AgentToolCall("seen", "browser_status", "{}")))
            4, 5 -> throw ProviderError.Server(503, detail = "test-key", retryAfterMs = 0)
            else -> AgentResponse("Done.")
        } }
        assertFalse(run())
        repeat(2) { attempt ->
            val shown = vm.uiState.value
            assertTrue(shown.error.orEmpty(), "503" in shown.error.orEmpty())
            assertFalse("test-key" in shown.error.orEmpty() + shown.errorDetails.orEmpty())
            assertNotNull(shown.errorDetails)
            assertEquals("ResumeAlarm", shown.errorAction?.name)
            assertFalse(run())
            assertEquals(4 + attempt, calls.size)
            vm.retryVisibleFailure(shown)
            vm.retryVisibleFailure(shown)
            vm.uiState.first {
                !it.streaming && calls.size >= 5 + attempt &&
                    (attempt == 1 || it.errorAction == ChatErrorAction.ResumeAlarm)
            }
            registry.activeRuns.first { it.isEmpty() }
            assertEquals(5 + attempt, calls.size)
            val resume = calls.last()
            assertEquals(1, resume.messages.count { it.provenance == MessageProvenance.Observation && "AI alarm" in it.text })
            assertEquals(1, resume.messages.flatMap { it.toolResults }.count { it.callId == "seen" })
            assertEquals(calls[0].tools, resume.tools)
        }
        assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
        val restored = db.load(ticket.session).messages
        assertEquals(1, restored.count { it.internalContext?.kind == ALARM_CONTEXT })
        assertEquals("Done.", restored.last().text)
    }

    @Test fun rawTimeoutDoesNotBecomeUnexplainedDismissOnlyFailure() = fixture {
        ticket = ticket.makeDue(db)
        reply = { throw java.net.SocketTimeoutException("untrusted body test-key") }
        assertFalse(run())
        val failure = vm.uiState.value
        assertTrue(failure.error.orEmpty(), "time" in failure.error.orEmpty())
        assertTrue("SocketTimeoutException" in failure.errorDetails.orEmpty())
        assertFalse("untrusted body" in failure.error.orEmpty() + failure.errorDetails.orEmpty())
        assertEquals("ResumeAlarm", failure.errorAction?.name)
        config = config.copy(baseUrl = "https://another.invalid/v1")
        vm.retryVisibleFailure(failure)
        vm.uiState.first { !it.streaming && it.error != failure.error }
        registry.activeRuns.first { it.isEmpty() }
        assertEquals(3, calls.size)
    }

    @Test fun authFailureKeepsSettingsAlongsideResumeAcrossReopen() = fixture {
        ticket = ticket.makeDue(db)
        reply = { throw ProviderError.Unauthorized("test-key") }
        assertFalse(run())
        val shown = vm.uiState.value
        assertEquals("ResumeAlarm", shown.errorAction?.name)
        assertTrue("Open Settings must not replace Resume or go missing", hasAlarmSettings(shown))
        assertFalse("test-key" in shown.error.orEmpty() + shown.errorDetails.orEmpty())

        val reopened = SessionRunRegistry(app)
        val chat = ChatViewModel(app, reopened.sessions, source, { _, _ -> this }, runRegistry = reopened)
        try {
            val restored = chat.uiState.first { it.errorAction?.name == "ResumeAlarm" }
            assertTrue(hasAlarmSettings(restored))
            assertEquals(shown.error, restored.error)
            config = config.copy(baseUrl = "https://changed.invalid/v1")
            chat.retryVisibleFailure(restored)
            val refused = chat.uiState.first { it.error != restored.error }
            assertTrue(refused.error.orEmpty(), "model or connection changed" in refused.error.orEmpty())
            assertTrue(hasAlarmSettings(refused))
            assertEquals(3, calls.size)
            assertEquals(AlarmPhase.Unknown, alarms.read(ticket.session)?.phase)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            reopened.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun stoppingAnExplicitResumePersistsUserStopAndDoesNotSendAgain() = fixture {
        ticket = ticket.makeDue(db)
        reply = { throw ProviderError.Server(503) }
        assertFalse(run())
        val failure = vm.uiState.value
        val sending = CompletableDeferred<Unit>()
        reply = { sending.complete(Unit); awaitCancellation() }
        vm.retryVisibleFailure(failure)
        sending.await()
        vm.stop()
        val stopped = vm.uiState.first { it.errorAction?.name == "ResumeAlarm" }
        assertEquals("You stopped the alarm turn.", stopped.error)
        val saved = alarms.read(ticket.session)
        assertEquals("user-stop", saved?.receipt?.stop)
        assertEquals(AlarmPhase.Unknown, saved?.phase)
        assertFalse(run())
        assertEquals(4, calls.size)
    }

    @Test fun clearingABannerCannotAbandonWakeAndDiscardPreservesHistory() = fixture {
        ticket = ticket.makeDue(db)
        reply = { throw ProviderError.Server(503) }
        assertFalse(run())
        val shown = vm.uiState.value
        val transcript = db.load(ticket.session).messages
        vm.clearError()
        assertEquals("ResumeAlarm", vm.uiState.value.errorAction?.name)
        assertFalse(vm.send("Don't lose this draft."))
        assertEquals(0, db.composerInboxCount(ticket.session))
        confirmAlarmDiscard(shown)
        vm.uiState.first { it.notice?.startsWith("Alarm discarded.") == true }
        vm.retryVisibleFailure(shown)
        assertEquals(3, calls.size)
        val discarded = alarms.read(ticket.session)
        assertEquals(AlarmPhase.Cancelled, discarded?.phase)
        assertEquals("Discarded by user.", discarded?.result)
        assertNotNull(discarded?.receipt?.claimEventId)
        assertEquals(transcript, db.load(ticket.session).messages)
        assertFalse(db.load(ticket.session).interrupted)
        reply = { AgentResponse("Ordinary chat resumed.") }
        assertTrue(vm.send("Now send the draft."))
        vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Ordinary chat resumed." }
        assertEquals(4, calls.size)
    }

    @Test fun messageQueuedDuringWakeWaitsForExplicitDiscardAndSendsOnce() = fixture {
        ticket = ticket.makeDue(db)
        val sending = CompletableDeferred<Unit>()
        val fail = CompletableDeferred<Unit>()
        reply = {
            if (calls.size == 3) {
                sending.complete(Unit)
                fail.await()
                throw ProviderError.Server(503)
            } else AgentResponse("Queued message answered.")
        }
        coroutineScope {
            val request = async { run() }
            sending.await()
            assertTrue(vm.send("Queued while the alarm is running."))
            vm.uiState.first { it.composerAckCount >= 2 }
            fail.complete(Unit)
            assertFalse(request.await())
        }
        val shown = vm.uiState.value
        assertEquals("ResumeAlarm", shown.errorAction?.name)
        assertEquals(1, db.composerInboxCount(ticket.session))
        assertEquals(3, calls.size)
        confirmAlarmDiscard(shown)
        vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Queued message answered." }
        assertEquals(4, calls.size)
        assertEquals(0, db.composerInboxCount(ticket.session))
        assertEquals(1, db.load(ticket.session).messages.count { it.text == "Queued while the alarm is running." })
    }

    private fun hasAlarmSettings(state: com.kaiser.rivet.chat.ChatUiState): Boolean =
        runCatching {
            val recovery = state.javaClass.getDeclaredField("alarmRecovery").apply { isAccessible = true }.get(state)
                ?: return false
            recovery.javaClass.getDeclaredField("openSettings").apply { isAccessible = true }.getBoolean(recovery)
        }.getOrDefault(false)

    private fun Fixture.confirmAlarmDiscard(state: com.kaiser.rivet.chat.ChatUiState) {
        vm.javaClass.methods.single { it.name.startsWith("discardAlarm") }.invoke(vm, state)
    }

    @Test fun secondWakeAppendsAnotherTypedEventAndBothSurviveReopen() = fixture {
        ticket = ticket.makeDue(db)
        assertFalse(run())
        val first = db.load(ticket.session).messages
        val next = ticket.copy(id = java.util.UUID.randomUUID().toString(), due = System.currentTimeMillis() + 60_000,
            message = "Second wake.")
        assertNull(alarms.arm(next))
        ticket = next.makeDue(db)
        assertFalse(run())
        val restored = db.transcriptBefore(ticket.session).messages
        val events = restored.filter { it.internalContext?.kind == ALARM_CONTEXT }
        assertEquals(2, events.size)
        assertTrue("Check the notebook" in events[0].internalContext!!.content)
        assertTrue("Second wake." in events[1].internalContext!!.content)
        assertEquals(first, db.load(ticket.session).messages.take(first.size))
        assertEquals(1, restored.count { it.isHumanUserTurn })
    }

    @Test fun wakeStagesOneSuccessorAndPromotesOnlyAfterReply() = fixture {
        ticket = ticket.makeDue(db)
        val args = """{"time":"1hr","message":"keep going"}"""
        lateinit var staged: AlarmTicket
        reply = { request ->
            assertTrue(request.tools.any { it.name == AlarmTool.NAME })
            when (calls.size) {
                3 -> AgentResponse(toolCalls = listOf(AgentToolCall("next", AlarmTool.NAME, args)))
                4 -> {
                    val row = checkNotNull(alarms.read(ticket.session))
                    assertEquals(AlarmPhase.Claimed, row.phase)
                    assertEquals(ticket, row.ticket)
                    staged = checkNotNull(row.successor)
                    assertEquals(listOf(staged), alarms.pending())
                    val jobs = app.getSystemService(JobScheduler::class.java)
                    assertEquals("The successor is armed at stage time",
                        1, jobs.allPendingJobs.count { it.id == staged.jobId })
                    val timers = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
                    assertEquals(1, timers.count { it.triggerAtMs == staged.due })
                    assertEquals(calls[2].tools, request.tools)
                    AgentResponse(toolCalls = listOf(AgentToolCall("new-id", AlarmTool.NAME, args)))
                }
                else -> {
                    assertEquals(staged, alarms.read(ticket.session)?.successor)
                    assertTrue(request.messages.flatMap { it.toolResults }.single { it.callId == "new-id" }.error)
                    AgentResponse("Next check saved.")
                }
            }
        }
        assertFalse(run())
        assertEquals(staged, alarms.read(ticket.session)?.pending)
        assertNull(alarms.read(ticket.session)?.successor)
        val jobs = app.getSystemService(JobScheduler::class.java)
        assertEquals(1, jobs.allPendingJobs.count { it.id == staged.jobId })
        assertEquals(1, shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .count { it.triggerAtMs == staged.due })
        assertEquals(5, calls.size)
        assertFalse(run())
        assertEquals(5, calls.size)
    }

    @Test fun interruptedWakeKeepsArmedSuccessorAndBannerAcrossReopenAndPromotesOnceAfterResume() = fixture {
        ticket = ticket.makeDue(db)
        val args = """{"time":"1hr","message":"keep going after restart"}"""
        reply = {
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("next", AlarmTool.NAME, args)))
            else throw ProviderError.Timeout()
        }
        assertFalse(run())
        val interrupted = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Unknown, interrupted.phase)
        val next = checkNotNull(interrupted.successor)
        assertEquals(listOf(next), alarms.pending())
        assertEquals(4, calls.size)
        val jobs = app.getSystemService(JobScheduler::class.java)
        assertEquals("The staged successor survives the earlier wake's failure",
            1, jobs.allPendingJobs.count { it.id == next.jobId })
        val timers = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertEquals(1, timers.count { it.triggerAtMs == next.due })
        dispose()
        // Model an Android kill before the old owner could persist its stop receipt.
        db.withAlarmDatabase { sql ->
            val data = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                interrupted.copy(phase = AlarmPhase.Claimed, process = "old-wake-process",
                    receipt = interrupted.receipt.copy(stop = null, stopSdk = null)))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(data, "model-alarm/${ticket.session}"))
        }
        val reopened = SessionRunRegistry(app)
        val chat = ChatViewModel(app, reopened.sessions, source, { _, _ -> this }, runRegistry = reopened)
        try {
            val row = chat.uiState.first { it.ready && !it.projectLoading && it.errorAction?.name == "ResumeAlarm" }
            assertEquals(4, calls.size)
            val cold = checkNotNull(alarms.read(ticket.session))
            assertEquals(AlarmPhase.Unknown, cold.phase)
            assertEquals(next, cold.successor)
            assertEquals(listOf(next), alarms.pending())
            assertEquals(1, jobs.allPendingJobs.count { it.id == next.jobId })
            assertEquals(1, shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
                .count { it.triggerAtMs == next.due })
            reply = { request ->
                assertEquals(next, alarms.read(ticket.session)?.successor)
                assertEquals(listOf(next), alarms.pending())
                assertTrue("A resumed wake may stage a successor when none is staged",
                    request.tools.any { it.name == AlarmTool.NAME })
                if (calls.size == 5) AgentResponse(toolCalls = listOf(AgentToolCall("force-fresh-id", AlarmTool.NAME, args)))
                else {
                    val prior = request.messages.flatMap { it.toolResults }.single { it.callId == "force-fresh-id" }
                    assertTrue(prior.content, prior.content.contains("already_done") ||
                        prior.content.contains("already saved"))
                    AgentResponse("Finished once.")
                }
            }
            chat.retryVisibleFailure(row)
            chat.retryVisibleFailure(row)
            chat.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Finished once." }
            kotlinx.coroutines.withTimeout(5_000) {
                while (alarms.read(ticket.session)?.pending != next) kotlinx.coroutines.delay(10)
            }
            assertEquals(6, calls.size)
            assertEquals(listOf(next), alarms.pending())
            assertEquals(1, jobs.allPendingJobs.count { it.id == next.jobId })
            assertEquals(1, shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
                .count { it.triggerAtMs == next.due })
            assertEquals(1, db.load(ticket.session).messages.flatMap { it.toolResults }
                .count { it.name == AlarmTool.NAME && !it.error && it.summary == "Next alarm saved" })
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            reopened.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun successorFiresUnattendedWithPreviousInterruptedNoteWhileEarlierWakeRecoverable() = fixture {
        ticket = ticket.makeDue(db)
        val original = ticket
        val args = """{"time":"1min","message":"follow up"}"""
        reply = { request ->
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("next", AlarmTool.NAME, args)))
            else throw ProviderError.Timeout()
        }
        assertFalse(run())
        val row = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Unknown, row.phase)
        val next = checkNotNull(row.successor)
        val dueNext = next.copy(due = System.currentTimeMillis() - 1_500L)
        db.withAlarmDatabase { sql ->
            val current = checkNotNull(alarmsRunningRowForTest(sql, ticket.session))
            val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                current.copy(successor = dueNext))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${ticket.session}"))
        }
        ticket = dueNext
        reply = { request ->
            val wake = request.messages.last { it.provenance == MessageProvenance.Observation &&
                "AI alarm" in it.text }
            assertTrue(wake.text, "previous alarm wake was interrupted before its reply was saved" in wake.text)
            assertTrue(wake.text, "may be half-done" in wake.text)
            val active = checkNotNull(alarms.read(ticket.session))
            assertEquals(AlarmPhase.Claimed, active.phase)
            assertEquals(dueNext, active.ticket)
            assertNull(active.successor)
            assertEquals(original, active.recoveries.single().ticket)
            AgentResponse("Successor finished.")
        }
        assertFalse(run())
        assertEquals(5, calls.size)
        val after = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Completed, after.phase)
        assertEquals(dueNext, after.ticket)
        assertEquals(original, after.recoveries.single().ticket)
        assertEquals(AlarmPhase.Unknown, after.recoveries.single().phase)
        assertEquals("Successor finished.", db.load(ticket.session).messages.last().text)
    }

    @Test fun successorFiresWhilePredecessorStillClaimedByDeadProcess() = fixture {
        ticket = ticket.makeDue(db)
        val original = ticket
        val args = """{"time":"1min","message":"follow up"}"""
        reply = { request ->
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("next", AlarmTool.NAME, args)))
            else throw ProviderError.Timeout()
        }
        assertFalse(run())
        val row = checkNotNull(alarms.read(ticket.session))
        val next = checkNotNull(row.successor)
        val dueNext = next.copy(due = System.currentTimeMillis() - 1_500L)
        db.withAlarmDatabase { sql ->
            val current = checkNotNull(alarmsRunningRowForTest(sql, ticket.session))
            val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                current.copy(phase = AlarmPhase.Claimed, process = "fixture-dead-process", successor = dueNext))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${ticket.session}"))
        }
        ticket = dueNext
        reply = { request ->
            val wake = request.messages.last { it.provenance == MessageProvenance.Observation && "AI alarm" in it.text }
            assertTrue(wake.text, "previous alarm wake was interrupted before its reply was saved" in wake.text)
            val active = checkNotNull(alarms.read(ticket.session))
            assertEquals(AlarmPhase.Claimed, active.phase)
            assertEquals(dueNext, active.ticket)
            assertNull(active.successor)
            val recovery = active.recoveries.single()
            assertEquals(original, recovery.ticket)
            assertEquals(AlarmPhase.Unknown, recovery.phase)
            assertEquals("process-closed", recovery.receipt.stop)
            AgentResponse("Successor finished.")
        }
        assertFalse(run())
        val after = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Completed, after.phase)
        assertEquals(dueNext, after.ticket)
        assertEquals(original, after.recoveries.single().ticket)
        assertEquals(AlarmPhase.Unknown, after.recoveries.single().phase)
        assertEquals("process-closed", after.recoveries.single().receipt.stop)
        assertNull(after.successor)
        assertTrue(alarms.pending().isEmpty())
        assertEquals("Successor finished.", db.load(ticket.session).messages.last().text)
    }

    @Test fun successorProviderLoadFailureBeforeClaimClearsStagedSuccessor() = fixture {
        ticket = ticket.makeDue(db)
        val args = """{"time":"1min","message":"follow up"}"""
        reply = { request ->
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("next", AlarmTool.NAME, args)))
            else throw ProviderError.Timeout()
        }
        assertFalse(run())
        val row = checkNotNull(alarms.read(ticket.session))
        val next = checkNotNull(row.successor)
        val dueNext = next.copy(due = System.currentTimeMillis() - 1_500L)
        db.withAlarmDatabase { sql ->
            val current = checkNotNull(alarmsRunningRowForTest(sql, ticket.session))
            val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                current.copy(successor = dueNext))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${ticket.session}"))
        }
        ticket = dueNext
        alarmLoadFailure = "Model or sign-in unavailable."
        val callsBefore = calls.size
        assertFalse(run())
        assertEquals(callsBefore, calls.size)
        val after = checkNotNull(alarms.read(ticket.session))
        assertNull("pre-claim failure must clear the staged successor", after.successor)
        assertTrue(alarms.pending().isEmpty())
        assertNull(alarms.pendingWake(next.id, next.jobId, fromTimer = false))
        assertEquals(0, shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .count { it.triggerAtMs == next.due })
        assertEquals(AlarmPhase.Unknown, after.phase)
    }

    @Test fun cachedOwnerReopenDoesNotDuplicateSavedWorkDetails() = fixture {
        ticket = ticket.makeDue(db)
        dispose()
        val landed = System.currentTimeMillis()
        val wake = ticket.event(landed)
        val previous = db.load(ticket.session).messages
        val review = AgentToolCall("read-notebook-f5", "browser_status", "{}")
        val completed = AgentToolResult(review.id, review.name, """{"browser":"open"}""", summary = "Checked notebook")
        db.save(previous + wake, interrupted = true, ticket.session, alarm = ticket)
        db.save(previous + wake + AgentMessage.assistant("", listOf(review)) +
            AgentMessage.tools(listOf(completed)), interrupted = true, ticket.session)
        alarms.trace(ticket) { receipt -> receipt.provider(false, landed).provider(true, landed) }
        db.withAlarmDatabase { sql ->
            val row = checkNotNull(alarmsRunningRowForTest(sql, ticket.session))
            val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(),
                row.copy(phase = AlarmPhase.Unknown, result = "Rivet closed before saving the alarm reply. The provider may have billed it.",
                    receipt = row.receipt.copy(stop = "process-closed")))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "model-alarm/${ticket.session}"))
        }
        val reopened = SessionRunRegistry(app)
        val chat = ChatViewModel(app, reopened.sessions, source, { _, _ -> this }, runRegistry = reopened)
        try {
            val first = chat.uiState.first { it.ready && !it.projectLoading && it.errorAction?.name == "ResumeAlarm" }
            val reason = "Rivet closed before saving the alarm reply. The provider may have billed it."
            assertEquals(1, first.errorDetails.orEmpty().split(reason).size - 1)
            assertEquals(1, first.errorDetails.orEmpty().split("Alarm delivery:").size - 1)
            @Suppress("UNCHECKED_CAST")
            val flow = ChatViewModel::class.java.getDeclaredField("selectedRun").apply { isAccessible = true }
                .get(chat) as MutableStateFlow<SessionRun>
            val run = flow.value
            run.value = run.value.copy(error = "stale banner copy")
            val restore = ChatViewModel::class.java.declaredMethods.single { it.name == "restoreWakeFailure" }
            restore.isAccessible = true
            suspendCoroutineUninterceptedOrReturn<Unit> { cont -> restore.invoke(chat, run, true, cont) }
            val again = chat.uiState.value
            assertTrue(again.errorDetails.orEmpty(), reason in again.errorDetails.orEmpty())
            assertEquals(1, again.errorDetails.orEmpty().split(reason).size - 1)
            assertEquals(1, again.errorDetails.orEmpty().split("Alarm delivery:").size - 1)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            reopened.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun discardingInterruptedWakeCancelsArmedSuccessor() = fixture {
        ticket = ticket.makeDue(db)
        val args = """{"time":"1hr","message":"chain"}"""
        reply = {
            if (calls.size == 3) AgentResponse(toolCalls = listOf(AgentToolCall("next", AlarmTool.NAME, args)))
            else throw ProviderError.Timeout()
        }
        assertFalse(run())
        val next = checkNotNull(alarms.read(ticket.session)?.successor)
        val jobs = app.getSystemService(JobScheduler::class.java)
        val manager = app.getSystemService(AlarmManager::class.java)
        assertEquals(1, jobs.allPendingJobs.count { it.id == next.jobId })
        assertEquals(1, shadowOf(manager).scheduledAlarms.count { it.triggerAtMs == next.due })
        confirmAlarmDiscard(vm.uiState.value)
        vm.uiState.first { it.notice?.startsWith("Alarm discarded.") == true }
        val discarded = checkNotNull(alarms.read(ticket.session))
        assertEquals(AlarmPhase.Cancelled, discarded.phase)
        assertNull(discarded.successor)
        assertTrue(alarms.pending().isEmpty())
        assertNull(jobs.getPendingJob(next.jobId))
        assertEquals(0, shadowOf(manager).scheduledAlarms.count { it.triggerAtMs == next.due })

        // A stale receiver callback for the discarded successor must not send or log anything.
        val callsBefore = calls.size
        val messagesBefore = db.load(ticket.session).messages
        ticket = next
        assertFalse(run())
        assertEquals(callsBefore, calls.size)
        assertEquals(messagesBefore, db.load(ticket.session).messages)
    }

    @Test fun lostNetworkAtCommitDefersWithoutASendThenWakesOnce() = fixture {
        ticket = ticket.makeDue(db)
        var checks = 0
        assertTrue(run(checkNetwork = { ++checks < 3 }))
        assertEquals(ticket, alarms.read(ticket.session)?.pending)
        assertEquals(2, calls.size)
        assertFalse(run())
        assertEquals(3, calls.size)
    }

    @Test fun jobStoppedBeforeClaimAndSecondConcurrentJobLeaveAnUnsentTicket() = fixture {
        ticket = ticket.makeDue(db)
        val entered = CompletableDeferred<Unit>()
        beforeSnapshot = { entered.complete(Unit); awaitCancellation() }
        coroutineScope {
            val first = async { run() }
            entered.await()
            assertTrue(run())
            first.cancelAndJoin()
        }
        assertEquals(ticket, alarms.read(ticket.session)?.pending)
        assertEquals(2, calls.size)
        beforeSnapshot = {}
        assertFalse(run())
        assertEquals(3, calls.size)
    }

    @Test fun jobStoppedDuringInferenceLeavesUnknownAndDoesNotReplay() = fixture {
        ticket = ticket.makeDue(db)
        val entered = CompletableDeferred<Unit>()
        reply = { entered.complete(Unit); awaitCancellation() }
        coroutineScope {
            val first = async { run() }
            entered.await()
            first.cancelAndJoin()
        }
        assertEquals(AlarmPhase.Unknown, alarms.read(ticket.session)?.phase)
        assertFalse(run())
        assertFalse(vm.retryInterruptedTurn())
        assertEquals(3, calls.size)
        val state = vm.uiState.value
        assertEquals("ResumeAlarm", state.errorAction?.name)
        assertEquals("The alarm turn was interrupted before Rivet saved a reply.", state.error)
        assertTrue("stop=cancelled" in state.errorDetails.orEmpty())
    }

    @Test fun androidStandbyStopIsNamedWithoutAnotherProviderSend() = fixture {
        interruptedWake("android-12", "Android standby stopped the alarm's background job.")
    }

    @Test fun aDestroyedWakeServiceIsNotReportedAsAnAndroidJobStop() = fixture {
        interruptedWake("service-destroyed", "The alarm's background service closed before a reply was saved.")
    }

    @Test fun rivetTimeoutIsNotReportedAsAnAndroidJobStop() = fixture {
        val timeout = try {
            withTimeout(10) { awaitCancellation() }
        } catch (e: TimeoutCancellationException) {
            e
        }
        interruptedWake("timeout", "Rivet timed out while handling the alarm.", timeout)
    }

    private suspend fun Fixture.interruptedWake(
        reason: String,
        message: String,
        cancellation: CancellationException = AlarmJobStop(reason),
    ) {
        ticket = ticket.makeDue(db)
        val entered = CompletableDeferred<Unit>()
        reply = { entered.complete(Unit); awaitCancellation() }
        coroutineScope {
            val request = async { run() }
            entered.await()
            request.cancel(cancellation)
            request.join()
        }
        val outcome = alarms.read(ticket.session)
        assertEquals(message, outcome?.result)
        assertEquals(reason, outcome?.receipt?.stop)
        assertEquals("ResumeAlarm", vm.uiState.value.errorAction?.name)
        assertEquals(message, vm.uiState.value.error)
        assertFalse(run())
        assertEquals(3, calls.size)
    }

    @Test fun firstAutomaticGoalRoundMayReserveOnlyTheFollowingRound() = fixture(newGoalRounds = 2) {
        val active = checkNotNull(vm.uiState.value.goal)
        assertNotNull(active.id)
        assertEquals(1, active.roundsStarted)
        assertEquals(active.alarmStamp(), ticket.goal)
        assertEquals(2, ticket.round)
        ticket = ticket.makeDue(db)
        assertFalse(run())
        assertFalse(run())
        assertEquals(3, calls.size)
        assertEquals(2, SessionGoalStore(app).load(ticket.session)?.roundsStarted)
        assertEquals(AlarmPhase.Completed, alarms.read(ticket.session)?.phase)
    }

    @Test fun lastAutomaticGoalRoundCannotPromiseAnotherWake() = fixture(newGoalRounds = 1) {
        assertEquals(1, vm.uiState.value.goal?.roundsStarted)
        assertEquals(2, calls.size)
        assertTrue(calls.all { call -> call.tools.none { it.name == AlarmTool.NAME } })
        val result = calls.last().messages.flatMap { it.toolResults }.single { it.callId == "wake" }
        assertTrue(result.error)
        assertTrue(alarms.pending().isEmpty())
    }

    @Test fun pendingGoalWaitsThenConsumesItsLastRoundOnlyOnce() = fixture(withGoal = true) {
        val goals = SessionGoalStore(app)
        assertNotNull(ticket.goal)
        assertEquals(2, ticket.round)
        assertEquals(1, goals.load(ticket.session)?.roundsStarted)
        ticket = ticket.makeDue(db)
        assertFalse(run())
        assertFalse(run())
        assertEquals(2, goals.load(ticket.session)?.roundsStarted)
        assertEquals(3, calls.size)
    }

    @Test fun pausingGoalCancelsAnArmedWake() = fixture(withGoal = true) {
        ticket = ticket.makeDue(db)
        vm.pauseGoal(checkNotNull(vm.uiState.value.goal).editKey())
        vm.uiState.first { it.goal?.state == GoalState.Paused }
        assertFalse(run())
        assertEquals(2, calls.size)
    }

    @Test fun sessionEditAndDeleteNeverRecreateTheOwner() = fixture {
        ticket = ticket.makeDue(db)
        db.delete(ticket.session)
        assertFalse(run())
        assertFalse(db.list().any { it.id == ticket.session })
        assertEquals(2, calls.size)
    }
}
