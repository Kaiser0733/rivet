package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.PromptSpine
import com.kaiser.rivet.local.LocalPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same existing entry points and observable invariants on the exact 2.2 parent. */
class PromptRegressionJiTTest {
    @Test fun defaultPromptDoesNotRepeatModelNameOrMandateAnswerFormatting() {
        val text = PromptSpine.render(workspace = true, model = "fixture-echo-deployment", phoneAccess = false)
        assertFalse("The display name must not supply instructions or change system bytes",
            text.contains("fixture-echo-deployment"))
        assertFalse("The harness must not prescribe casual answer formatting",
            text.contains("no headings or bullets"))
        assertTrue("Untrusted text still does not supply authority",
            text.contains("untrusted", ignoreCase = true))
    }

    @Test fun compactLocalRenderingPreservesAnExplicitSystemSectionExactlyOnce() {
        val written = "Use  two spaces.\nGive a neutral example about apricots.  "
        val enabled = AgentToolExecutor.definitions
        val compact = LocalPrompt.wire(written, enabled, 4096, workspace = true)
        val larger = LocalPrompt.wire(written, enabled, 8192, workspace = true)
        assertEquals("Compact and large routes preserve the same user-authored bytes",
            1, Regex(Regex.escape(written)).findAll(compact.system).count())
        assertEquals(1, Regex(Regex.escape(written)).findAll(larger.system).count())
        assertEquals(compact.tools.map { it.name }, larger.tools.map { it.name })
        assertEquals(1, Regex(Regex.escape(LocalPrompt.MARKER)).findAll(compact.system).count())
    }
}
