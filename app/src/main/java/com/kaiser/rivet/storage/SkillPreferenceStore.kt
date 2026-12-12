package com.kaiser.rivet.storage

import android.content.Context
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillRootKind
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class SkillUse(val label: String) {
    Available("Available"), Manual("Manual only"), Disabled("Disabled"),
}

internal class SkillPreferenceStore(context: Context) {
    private val prefs = context.getSharedPreferences("skill-use-v1", Context.MODE_PRIVATE)

    fun key(skill: Skill, workspaceId: String?): String {
        val kind = skill.source?.kind
        val project = workspaceId.takeIf { kind == SkillRootKind.ProjectAgents || kind == SkillRootKind.ProjectRivet }
        return InternalContext.digest("$kind:${skill.name}:${project.orEmpty()}")
    }

    fun mode(key: String): SkillUse = decode(prefs.getString(key, null))

    private fun decode(record: String?): SkillUse {
        if (record == null) return SkillUse.Available
        if (record.substringAfter(':', "").length != 36) return SkillUse.Disabled
        return SkillUse.entries.firstOrNull { it.name == record.substringBefore(':') } ?: SkillUse.Disabled
    }

    suspend fun save(key: String, mode: SkillUse) = withContext(Dispatchers.IO) {
        prefs.edit().putString(key, "${mode.name}:${UUID.randomUUID()}").commit()
    }

    fun apply(skill: Skill, workspaceId: String?): Skill? {
        val key = key(skill, workspaceId)
        val revision = prefs.getString(key, null)
        val mode = decode(revision)
        if (mode == SkillUse.Disabled) return null
        return skill.copy(disableModelInvocation = skill.disableModelInvocation || mode == SkillUse.Manual,
            preferenceRevision = revision)
    }
}
