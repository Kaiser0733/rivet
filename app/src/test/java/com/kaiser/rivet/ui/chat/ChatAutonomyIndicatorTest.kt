package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w800dp-h650dp")
class ChatAutonomyIndicatorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun activeAutonomyIsVisibleWithoutMovingTheComposer() {
        val app = RuntimeEnvironment.getApplication()
        val chat = ChatViewModel(app)
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val mode = mutableStateOf(AutonomyMode.Ask)
        val width = mutableStateOf(320.dp)
        try {
            compose.setContent {
                Box(Modifier.size(width.value, 540.dp)) {
                    ChatScreen(chat, providers, {}, {}, {}, autonomyMode = mode.value)
                }
            }
            for (laneWidth in listOf(320.dp, 720.dp)) {
                compose.runOnIdle { width.value = laneWidth; mode.value = AutonomyMode.Ask }
                compose.onNodeWithText("YOLO").assertDoesNotExist()
                compose.onNodeWithText("Basic YOLO").assertDoesNotExist()
                val composer = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot

                compose.runOnIdle { mode.value = AutonomyMode.Yolo }
                compose.onNodeWithText("YOLO").assertIsDisplayed()
                assertEquals(composer, compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot)

                compose.runOnIdle { mode.value = AutonomyMode.BasicYolo }
                compose.onNodeWithText("Basic YOLO").assertIsDisplayed()
                assertEquals(composer, compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot)
            }
        } finally {
            chat.viewModelScope.cancel()
            providers.viewModelScope.cancel()
        }
    }
}
