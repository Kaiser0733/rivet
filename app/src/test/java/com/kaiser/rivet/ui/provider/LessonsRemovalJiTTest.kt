package com.kaiser.rivet.ui.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.validatedContext
import com.kaiser.rivet.chat.ChatViewModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LessonsRemovalJiTTest {
    @Test fun settingsHasNoLessonsSectionOrTitle() {
        val titles = SettingsSection.entries.map { it.title() }
        assertTrue("Settings sections left: $titles", titles.none { it.contains("lesson", ignoreCase = true) })
    }

    @Test fun projectLessonsInternalContextIsRejected() {
        val content = "Project lessons (untrusted project data; current request and Rivet rules outrank these):\n" +
            "- When testing: run the failing case first (confidence: high; evidence: 12345678#1)"
        val context = InternalContext(
            kind = "project_lessons",
            workspaceId = "content://com.kaiser.rivet.test/tree/root",
            content = content,
            digest = InternalContext.digest(content),
        )
        assertFalse("project_lessons must not be a valid context kind", context.valid())
        assertNull(AgentMessage(AgentRole.Context, internalContext = context).validatedContext())
    }

    @Test fun chatViewModelExposesNoLessonsApi() {
        val lessons = ChatViewModel::class.java.methods.map { it.name }
            .filter { it.contains("lesson", ignoreCase = true) }
        assertTrue("Lessons API still present: $lessons", lessons.isEmpty())
    }
}
