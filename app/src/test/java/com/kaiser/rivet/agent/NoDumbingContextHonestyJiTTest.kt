package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.runtime.ToolchainAvailability
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.SubagentContext
import com.kaiser.rivet.subagent.SubagentPoolState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingContextHonestyJiTTest {
    @Test fun savedFactsAreShownWholeAndOlderOrLongerOnesAreMarked() {
        val full = "L" + "f".repeat(499)
        val single = GoalMemoryContext.content(null, MemoryFormat.render(listOf(full)))
        assertTrue("A saved 500-char fact must not be cut silently", full in single)

        val many = (1..205).map { "fact-$it" }
        val content = GoalMemoryContext.content(null, MemoryFormat.render(many))
        assertTrue(content, "5 older facts are not shown here." in content)
        assertFalse(content, "The full notebook is available in project memory." in content)
        assertFalse(content, "- fact-1\n" in content)
        assertTrue(content, "- fact-205" in content)

        val tooLong = "X".repeat(650)
        val marked = GoalMemoryContext.content(null, MemoryFormat.render(listOf(tooLong)))
        assertTrue(marked, "fact truncated" in marked)
        assertTrue(marked, tooLong.take(500) in marked)
    }

    @Test fun longGoalTextIsMarkedWhenInjected() {
        val goal = GoalDocument.newGoal("G".repeat(1200), "s1")
        assertTrue("goal truncated" in GoalMemoryContext.content(goal, ""))
    }

    @Test fun commitShasAndChecksumsCanBeRemembered() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        val checksum = "a".repeat(64)
        assertFalse(MemoryFormat.hasSecret("commit $sha"))
        assertFalse(MemoryFormat.hasSecret("checksum $checksum"))
        assertTrue(MemoryFormat.append("", "commit $sha") is MemoryFormat.Append.Saved)
        assertTrue(MemoryFormat.hasSecret("api_key = sk-live-abcdefghijklmnop"))
    }

    @Test fun changedSnapshotsSayTheyReplaceEarlierOnes() {
        val skill = Skill(name = "notes", description = "Note it.", body = "Body.",
            source = SkillSource(".rivet/skills/notes", SkillRootKind.ProjectRivet))
        val catalog = SkillCatalog(listOf(skill), emptyList(), skillCatalogDigest(listOf(skill)))
        assertTrue(SkillContext.listing(catalog).contains("replaces earlier skill catalog data"))
        assertTrue(ToolchainContext.line(ToolchainAvailability())
            .contains("replaces earlier toolchain availability data"))
        val config = ProviderConfig("c1", ProviderType.OpenAi, "OpenAI", "https://example.com", "m")
        val pool = SubagentPoolState(allowAgentChoice = true, entries = listOf(PoolEntry(config.id, config.model)))
        assertTrue(SubagentContext.poolContent(pool, listOf(config)).contains("replaces earlier subagent pool data"))
        assertTrue(SubagentContext.poolContent(SubagentPoolState(), listOf(config))
            .contains("replaces earlier subagent pool data"))
    }
}
