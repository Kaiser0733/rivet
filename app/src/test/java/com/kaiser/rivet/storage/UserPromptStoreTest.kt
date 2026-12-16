package com.kaiser.rivet.storage

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UserPromptStoreTest {
    @Test fun appliedRevisionIsIndependentOfLaterDefaultsAndReopensWithoutHistorySurgery() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val settings = UserPromptStore(app)
        val sessions = CodingSessions(app)
        val legacy = requireNotNull(sessions.load().id)
        assertEquals(UserPromptChoice.Defaults, sessions.userPrompt(legacy))
        settings.save(UserPromptChoice.Blank)
        val blank = requireNotNull(sessions.create(null).id)
        val text = "Use  two spaces.\nUse apricots. "
        val custom = UserPromptChoice.edited(UserPromptMode.Custom, text)
        settings.save(custom)
        val written = requireNotNull(sessions.create(null).id)
        sessions.save(listOf(com.kaiser.rivet.agent.AgentMessage.user("A fixture message")), false, written)
        assertNotEquals(custom.revision(), UserPromptChoice.Blank.revision())
        assertEquals(UserPromptChoice.Blank, UserPromptStore(app).let { CodingSessions(app).userPrompt(blank) })
        assertEquals(custom, CodingSessions(app).userPrompt(written))
        assertEquals(custom, UserPromptStore(app).choice.first())
        sessions.setUserPrompt(blank, custom)
        sessions.delete(written)
        assertEquals("The shared revision remains while the other chat uses it", custom, CodingSessions(app).userPrompt(blank))
        assertEquals(UserPromptChoice.Defaults, sessions.userPrompt(legacy))
    }

    @Test fun editorKeepsExactTextAndRejectsUnsupportedOrOversizedInput() {
        assertEquals(UserPromptChoice.Blank, UserPromptChoice.edited(UserPromptMode.Custom, ""))
        val text = " use \nspaces 🙂  "
        assertEquals(text, UserPromptChoice.decode(
            UserPromptChoice.edited(UserPromptMode.Custom, text).encoded()).text)
        for (bad in listOf("🙂".repeat(1025), "Bad \u0000", "\uD800")) {
            assertTrue(runCatching { UserPromptChoice.edited(UserPromptMode.Custom, bad) }.isFailure)
        }
        assertEquals(4096, UserPromptChoice.edited(UserPromptMode.Custom, "🙂".repeat(1024))
            .text.toByteArray(Charsets.UTF_8).size)
    }
}
