package com.kaiser.rivet.ui.chat

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.kaiser.rivet.chat.contextReading
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CatalogContextMeterUiTest {
    @get:Rule val compose = createComposeRule()
    private val river = ProviderConfig("r", ProviderType.OpenAiCompatible, "River",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017")

    @Test fun publishedWindowIsAnnouncedWithItsExactDenominator() {
        compose.setContent { ConversationContextMeter(contextReading(river, 272_000)) }
        compose.onNodeWithContentDescription("26% of context window used. About 272000 of 1048576 tokens.").assertExists()
    }

    @Test fun unknownWindowAnnouncesOnlyTheTokenCount() {
        compose.setContent { ConversationContextMeter(contextReading(river.copy(model = "private-alias"), 272_000)) }
        compose.onNodeWithContentDescription("About 272000 tokens used.").assertExists()
    }
}
