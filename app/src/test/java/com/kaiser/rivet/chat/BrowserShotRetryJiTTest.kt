package com.kaiser.rivet.chat

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.RuntimeSnapshot
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserShotRetryJiTTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun oversizedEventLeavesOneManualTextContinuationInTheSameChat() =
        checkRecovery(aggregate = false)

    @Test fun totalLimitPreservesThePartialReplyWithoutReplayingTheScreenshot() =
        checkRecovery(aggregate = true)

    @Test fun missingFileDoesNotAdvertiseScreenshotRemovalOnRetry() =
        checkRecovery(aggregate = false, missing = true)

    @Test fun visionDisabledDoesNotAdvertiseScreenshotRemovalOnRetry() =
        checkRecovery(aggregate = false, vision = false)

    private fun checkRecovery(aggregate: Boolean, missing: Boolean = false, vision: Boolean = true) = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
        val image = files.newFile("shot.png")
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            image.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bmp.recycle() }
        if (missing) assertTrue(image.delete())
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/v1").newBuilder().host("127.0.0.1").build().toString()
            val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture", url, "fixture")
                .withManualVision(vision)
            val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") }
            val sessions = CodingSessions(app)
            val user = AgentMessage.user("Read the label").copy(composerRoute = source.composerRoutePin(config))
            val call = AgentToolCall("once", "browser_shot", "{}")
            val result = AgentToolResult(call.id, call.name, """{"vision_attached":true,"path":"${image.path}"}""",
                imagePath = image.path, imageMime = "image/jpeg")
            val initial = RuntimeSnapshot.updates(emptyList(), null,
                RuntimeSnapshot.Facts(null, emptyList(), AutonomyMode.Ask, false))
            sessions.save(initial + listOf(user, AgentMessage.assistant("", listOf(call)),
                AgentMessage.tools(listOf(result))), interrupted = true)
            val failure = okio.Buffer()
            if (aggregate) {
                failure.writeUtf8("data: {\"choices\":[{\"delta\":{\"content\":\"Seen a label\"}}]}\n\n")
                val comment = ": " + "x".repeat(64 * 1024) + "\n"
                repeat(256) { failure.writeUtf8(comment) }
            } else {
                failure.writeUtf8("data: ${"x".repeat(MAX_SSE_LINE_BYTES + 1)}\n\n")
            }
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(failure))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Done\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
            Dispatchers.setMain(Dispatchers.Unconfined)
            val vm = ChatViewModel(app, sessions, source, ::providerClient)
            try {
                val id = withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading } }.currentSessionId!!
                sessions.rename(id, "Fixture")
                assertTrue(vm.retryInterruptedTurn())
                val failed = withTimeout(10_000) { vm.uiState.first { !it.streaming && it.error != null } }
                assertEquals(ChatErrorAction.RetryTurn, failed.errorAction)
                assertEquals(1, server.requestCount)
                val first = server.takeRequest().body.readUtf8()
                assertEquals(!missing && vision, "data:image/jpeg;base64," in first)
                if (missing || !vision) assertTrue("No screenshot attached" in first)
                vm.retryVisibleFailure(failed)
                withTimeout(10_000) { vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Done" } }
                val after = server.takeRequest().body.readUtf8()
                assertFalse("The manual retry must not send the same image again", "base64," in after)
                assertTrue("Retry must explain the omission", "No screenshot attached" in after)
                val expectedLimit = if (aggregate) "16 MB" else "128 KiB"
                assertTrue(failed.error, expectedLimit in failed.error.orEmpty())
                assertEquals(1, Regex("\"tool_call_id\":\"once\"").findAll(after).count())
                assertEquals(2, server.requestCount)
                val stored = sessions.load(id).messages
                assertEquals(1, stored.count { it.text == user.text })
                if (aggregate) assertTrue(stored.any { it.interrupted && "Seen a label" in it.text })
                assertEquals(image.path, stored.flatMap { it.toolResults }.single().imagePath)
                val error = failed.error.orEmpty()
                if (missing || !vision) assertFalse(error, "screenshot" in error)
                else assertTrue(error, "screenshot" in error && "charged" in error)
            } finally {
                vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
                Dispatchers.resetMain()
            }
        }
    }
}
