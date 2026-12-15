package com.kaiser.rivet.ui.history

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SidebarSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun drawerShowsALabelledSettingsEntryWithoutScrolling() {
        val chat = ChatViewModel(RuntimeEnvironment.getApplication())
        var opened = 0
        try {
            compose.setContent {
                RivetSidebar(chat, null, true, {}, {}, {}, {}, {}, {}, { opened++ })
            }
            compose.onNodeWithText("Settings").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(1, opened) }
        } finally {
            chat.viewModelScope.cancel()
        }
    }
    @Test fun sidebarOffersAClickableCoffeeLink() {
        val chat = ChatViewModel(RuntimeEnvironment.getApplication())
        try {
            compose.setContent { RivetSidebar(chat, null, true, {}, {}, {}, {}, {}, {}, {}) }
            compose.onNodeWithText("Buy Me a Coffee").assertIsDisplayed().assertHasClickAction()
        } finally {
            chat.viewModelScope.cancel()
        }
    }

}
