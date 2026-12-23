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
    @Test fun longGoalTextIsMarkedWhenInjected() {
        val goal = GoalDocument.newGoal("G".repeat(1200), "s1")
        assertTrue("goal truncated" in GoalContext.content(goal))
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
