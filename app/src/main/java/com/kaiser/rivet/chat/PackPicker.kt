package com.kaiser.rivet.chat

import android.content.UriPermission
import com.kaiser.rivet.agent.ActionDataBinding
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.SafAgentWorkspace
import com.kaiser.rivet.plugin.PackChoice
import com.kaiser.rivet.plugin.PluginProject
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.workspace.SafWorkspace

internal data class ArmedPack(
    val choice: PackChoice,
    val session: String,
    val project: String,
    val selection: SessionModelSelection?,
    val route: ComposerRoutePin,
)

internal fun boundPluginProject(
    workspace: SafWorkspace,
    grant: UriPermission,
    name: String?,
    current: suspend () -> Boolean,
): PluginProject {
    val binding = ActionDataBinding(grant.uri.toString(), grant.persistedTime.toString(), true, grant.isWritePermission)
    val files = SafAgentWorkspace(workspace)
    return PluginProject(binding.stamp, name ?: "Selected project", current) { limit ->
        files.listPage("", 0, limit)
    }
}
