package com.kaiser.rivet.ui.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CacheCounterFixedJiTTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cacheBarRemainsVisibleWithPlaceholderWhenUnreported() {
        compose.setContent { ChatCacheHitBar(percent = null, recordedOnly = false) }
        compose.onNodeWithText("Cache —").assertIsDisplayed()
    }

    @Test fun cacheBarShowsVerifiedAndRecordedLabels() {
        compose.setContent { ChatCacheHitBar(percent = 89, recordedOnly = true) }
        compose.onNodeWithText("Recorded cache 89%").assertIsDisplayed()
    }
}
