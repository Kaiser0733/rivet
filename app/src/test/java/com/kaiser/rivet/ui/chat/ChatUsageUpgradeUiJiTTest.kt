package com.kaiser.rivet.ui.chat

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.CacheObservation
import com.kaiser.rivet.provider.CacheOutcome
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h780dp")
@LooperMode(LooperMode.Mode.PAUSED)
class ChatUsageUpgradeUiJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()

    @Test fun oldRecordedChatShowsHistoryAndRecordedRatioWithoutUnknownRows() = inspect(recorded = true)
    @Test fun oldUnrecordedChatExplainsTheGapInsteadOfDisplayingZeros() = inspect(recorded = false)

    @Test fun recordedCacheStaysVisibleAfterUnverifiableAttempts() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val config = ProviderConfig("meter-fixture", ProviderType.OpenAiCompatible,
            "Meter fixture", "https://example.invalid/v1", "fixture-model")
        val providers = ComposerProviderFixture(app, files.newFolder(), config)
        val chat = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Failure("No connected provider")
        }, clientFactory = { _, _ -> error("Usage details must not call a provider.") })
        try {
            runBlocking {
                withTimeout(10_000) { chat.uiState.first { it.ready && !it.projectLoading } }
                val id = checkNotNull(store.create(null).id)
                store.save(listOf(AgentMessage.user("Earlier turn"), AgentMessage.assistant("Answer")), false, id)
                store.recordUsage(id, "t1", "meter-fixture", "fixture-model",
                    AgentUsage(inputTokens = 1200, outputTokens = 37, cacheReadTokens = 900, totalTokens = 1237),
                    emptyList(), "", providerType = ProviderType.OpenAiCompatible)
                val lost = checkNotNull(store.beginCacheAttempt(id))
                store.finishCacheAttempt(lost, posts = 1, status = null, observation = null)
                val unsupported = checkNotNull(store.beginCacheAttempt(id))
                store.finishCacheAttempt(unsupported, posts = 1, status = 200,
                    observation = CacheObservation(CacheOutcome.Unsupported))
                chat.resumeSession(id)
                withTimeout(10_000) { chat.uiState.first { it.currentSessionId == id && !it.projectLoading && it.ready } }
            }
            compose.setContent { ChatScreen(chat, providers.model, {}, {}, {}) }
            val bar = compose.onNodeWithText("Recorded cache 75%")
            compose.waitForDisplayed(bar)
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.model.viewModelScope.cancel()
            providers.close()
            Dispatchers.resetMain()
        }
    }

    private fun inspect(recorded: Boolean) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val config = ProviderConfig("meter-fixture", ProviderType.OpenAiCompatible,
            "Meter fixture", "https://example.invalid/v1", "fixture-model")
        val providers = ComposerProviderFixture(app, files.newFolder(), config)
        val chat = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Failure("No connected provider")
        }, clientFactory = { _, _ -> error("Usage details must not call a provider.") })
        try {
            runBlocking {
                withTimeout(10_000) { chat.uiState.first { it.ready && !it.projectLoading } }
                val id = checkNotNull(store.create(null).id)
                store.save(listOf(AgentMessage.user("From an earlier build")), false, id)
                SQLiteDatabase.openDatabase(app.getDatabasePath("coding-sessions.db").path, null,
                    SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.execSQL("DELETE FROM metadata WHERE key=?", arrayOf("cache-posts-$id"))
                    if (recorded) {
                        db.execSQL("INSERT INTO usage(session_id,turn_id,provider_id,model,source,input_tokens,output_tokens," +
                            "cache_read_tokens,total_tokens,context_input_tokens,created_at) " +
                            "VALUES(?, 't1','meter-fixture','fixture-model','reported',1200,37,900,1237,1200,100)", arrayOf(id))
                    }
                }
                chat.resumeSession(id)
                withTimeout(10_000) { chat.uiState.first { it.currentSessionId == id && !it.projectLoading && it.ready } }
            }
            compose.setContent { ChatScreen(chat, providers.model, {}, {}, {}) }
            val meter = SemanticsMatcher("context meter action") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label in
                    listOf("Show current state", "Show context and usage") &&
                    !it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Text)
            }
            if (recorded) {
                val bar = compose.onNodeWithText("Recorded cache 75%")
                compose.waitForDisplayed(bar)
                bar.performClick()
            } else {
                val action = compose.onNode(meter)
                compose.waitForDisplayed(action)
                action.performClick()
            }
            compose.onNodeWithText("Context & usage").assertExists()
            compose.onNodeWithText("This chat’s context").assertExists()
            val note = compose.onNodeWithText("Earlier cache usage wasn’t recorded.", substring = true)
            compose.waitForDisplayed(note)
            compose.onNode(hasText("unknown", substring = true, ignoreCase = true)).assertDoesNotExist()
            if (recorded) {
                compose.onNodeWithText("Last turn").assertExists()
                compose.onNodeWithText("Session totals").assertExists()
                compose.onNodeWithText("Written to cache").assertDoesNotExist()
            } else {
                compose.onNodeWithText("Reported input").assertDoesNotExist()
                compose.onNodeWithText("Recorded cache", substring = true).assertDoesNotExist()
            }
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.model.viewModelScope.cancel()
            providers.close()
            Dispatchers.resetMain()
        }
    }
}
