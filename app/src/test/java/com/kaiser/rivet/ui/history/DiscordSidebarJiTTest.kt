package com.kaiser.rivet.ui.history

import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.ui.RivetTheme
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class DiscordSidebarJiTTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun sidebar(
        chat: ChatViewModel,
        launched: MutableList<Intent>? = null,
    ) {
        compose.setContent {
            RivetTheme {
                if (launched == null) {
                    RivetSidebar(chat, null, true, {}, {}, {}, {}, {}, {}, {})
                } else {
                    val base = LocalContext.current
                    val tapContext = remember(base) {
                        object : ContextWrapper(base) {
                            override fun startActivity(intent: Intent) {
                                launched += intent
                            }
                        }
                    }
                    CompositionLocalProvider(LocalContext provides tapContext) {
                        RivetSidebar(chat, null, true, {}, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
    }

    @Test fun discordButtonOpensInviteExternallyWithoutChangingRivetState() {
        val chat = ChatViewModel(RuntimeEnvironment.getApplication())
        val launched = mutableListOf<Intent>()
        try {
            sidebar(chat, launched)
            compose.runOnIdle { assertTrue("composing must not launch an intent", launched.isEmpty()) }
            val browserBefore = chat.browser.state.value
            val routerBefore = chat.browserRouter.current.value
            compose.onNodeWithContentDescription("Discord")
                .assertIsDisplayed()
                .assertHasClickAction()
                .performClick()
            compose.runOnIdle {
                val intent = launched.single()
                assertEquals(Intent.ACTION_VIEW, intent.action)
                assertEquals("https://discord.gg/ZKx6mtDHNn", intent.dataString)
                assertNull("Discord link must resolve to Discord or the system browser", intent.selector)
                assertNull("Discord link must not target a fixed package", intent.`package`)
                assertNull(intent.component)
                assertTrue(
                    "External link must stay independent of Rivet's browser task",
                    intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0,
                )
                assertEquals(browserBefore, chat.browser.state.value)
                assertEquals(routerBefore, chat.browserRouter.current.value)
            }
        } finally {
            chat.viewModelScope.cancel()
        }
    }

    @Test fun discordButtonFitsTheHeaderWithoutMovingSearchOrWordmark() {
        val chat = ChatViewModel(RuntimeEnvironment.getApplication())
        try {
            sidebar(chat)
            val root = compose.onRoot().getUnclippedBoundsInRoot()
            val discord = compose.onNodeWithContentDescription("Discord")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val search = compose.onNodeWithContentDescription("Search chats")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val wordmark = compose.onNodeWithText("RIVET")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val width = discord.right - discord.left
            val height = discord.bottom - discord.top
            assertTrue("Discord touch target too narrow: $width", width >= 48.dp)
            assertTrue("Discord touch target too short: $height", height >= 48.dp)
            assertEquals(48.dp.value, width.value, 0.5f)
            assertEquals(48.dp.value, height.value, 0.5f)
            assertEquals("Discord sits immediately before the search action footprint",
                244.dp.value, discord.left.value, 0.5f)
            assertEquals(292.dp.value, discord.right.value, 0.5f)
            assertEquals("Discord shares the header band", 10.dp.value, discord.top.value, 0.5f)
            assertEquals(58.dp.value, discord.bottom.value, 0.5f)
            assertEquals("Search icon keeps its parent bounds", 296.dp.value, search.left.value, 0.5f)
            assertEquals(336.dp.value, search.right.value, 0.5f)
            assertEquals(14.dp.value, search.top.value, 0.5f)
            assertEquals(54.dp.value, search.bottom.value, 0.5f)
            assertEquals("Search keeps its 40dp action size", 40.dp.value,
                (search.right - search.left).value, 0.5f)
            assertEquals("Search keeps its 40dp action height", 40.dp.value,
                (search.bottom - search.top).value, 0.5f)
            assertEquals("Search stays at the right gutter", (root.right - 24.dp).value, search.right.value, 0.5f)
            assertEquals("Wordmark start stays fixed after the mark and spacer", 62.dp.value,
                wordmark.left.value, 0.5f)
            assertEquals("Wordmark keeps its parent top", 17.dp.value, wordmark.top.value, 1f)
            assertEquals("Wordmark keeps its parent height", 35.dp.value,
                (wordmark.bottom - wordmark.top).value, 1f)
            assertEquals("Discord and search share the same header centre",
                ((search.top + search.bottom) / 2).value, ((discord.top + discord.bottom) / 2).value, 0.5f)
            assertEquals("Header keeps its parent 68dp height (10dp + 48dp + 10dp)",
                68.dp.value, (discord.bottom + 10.dp).value, 0.5f)
        } finally {
            chat.viewModelScope.cancel()
        }
    }

    @Test fun discordButtonStaysVisibleWhenSearchIsOpen() {
        val chat = ChatViewModel(RuntimeEnvironment.getApplication())
        try {
            sidebar(chat)
            compose.onNodeWithContentDescription("Search chats").performClick()
            compose.onNodeWithContentDescription("Close search").assertIsDisplayed()
            compose.onNodeWithContentDescription("Discord").assertIsDisplayed()
        } finally {
            chat.viewModelScope.cancel()
        }
    }
}
