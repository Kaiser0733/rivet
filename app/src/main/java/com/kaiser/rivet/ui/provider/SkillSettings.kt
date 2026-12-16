package com.kaiser.rivet.ui.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.kaiser.rivet.storage.SkillPreferenceStore
import com.kaiser.rivet.storage.SkillUse
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.agent.BuiltInSkillIndex
import com.kaiser.rivet.agent.BuiltInSkillRef
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillCatalog
import com.kaiser.rivet.agent.SkillError
import com.kaiser.rivet.agent.SkillRootKind
import com.kaiser.rivet.ui.RivetLayout
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.UtilityFold
import com.kaiser.rivet.ui.UtilityLead
import com.kaiser.rivet.ui.UtilityRow
import com.kaiser.rivet.ui.chat.displaySafeText

/** The settings-family labels for each discovery root, in rank order. */
private val SKILL_GROUP_LABELS = listOf(
    SkillRootKind.ProjectRivet to "This project",
    SkillRootKind.ProjectAgents to "Shared (.agents)",
    SkillRootKind.Global to "All projects",
    SkillRootKind.Bundled to "Built in",
)

/** One page section: a source group, or the malformed entries at the end. */
internal sealed interface SkillPageSection {
    data class Skills(
        val kind: SkillRootKind,
        val label: String,
        val skills: List<Skill>,
        val previews: List<BuiltInSkillRef>,
    ) : SkillPageSection
    data class Errors(val errors: List<SkillError>) : SkillPageSection
}

internal fun skillPageSections(
    catalog: SkillCatalog,
    builtIns: List<BuiltInSkillRef> = emptyList(),
): List<SkillPageSection> {
    val groups = SKILL_GROUP_LABELS.mapNotNull { (kind, label) ->
        val skills = catalog.skills.filter { it.source?.kind == kind }
        val previews = if (kind == SkillRootKind.Bundled) {
            builtIns.filterNot { ref -> skills.any { it.name == ref.id } }
        } else emptyList()
        if (skills.isEmpty() && previews.isEmpty()) null
        else SkillPageSection.Skills(kind, label, skills, previews)
    }
    return if (catalog.errors.isEmpty()) groups else groups + SkillPageSection.Errors(catalog.errors)
}

private fun skillStatus(skill: Skill, catalog: SkillCatalog, builtIns: List<BuiltInSkillRef>,
                        mode: SkillUse): String {
    val ref = builtIns.firstOrNull { it.id == skill.name }
    if (ref != null && skill.source?.kind == SkillRootKind.Bundled) return "v${ref.version} · ${mode.label}"
    val shadowed = catalog.shadowedRoots[skill.name].orEmpty()
    val labels = SKILL_GROUP_LABELS.filter { (kind, _) ->
        kind in shadowed || (ref != null && kind == SkillRootKind.Bundled)
    }.map { it.second }
    return listOfNotNull(
        if (mode == SkillUse.Available) manualOnlyLabel(skill) else mode.label,
        if (labels.isNotEmpty()) "Takes priority over ${labels.joinToString()}" else null,
    ).joinToString(" · ")
}

/** Root-row subtitle: the installed count, with broken skills called out. */
internal fun skillCountSummary(catalog: SkillCatalog?): String = when {
    catalog == null -> "Loading…"
    catalog.skills.isEmpty() && catalog.errors.isEmpty() -> "No skills installed"
    catalog.skills.isEmpty() -> "${catalog.errors.size} need attention"
    catalog.errors.isNotEmpty() -> "${catalog.skills.size} installed · ${catalog.errors.size} need attention"
    else -> "${catalog.skills.size} installed"
}

internal fun skillsAreEmpty(catalog: SkillCatalog?): Boolean =
    catalog != null && catalog.skills.isEmpty() && catalog.errors.isEmpty()

/** The quiet marker shown next to a skill the assistant cannot load on its own. */
internal fun manualOnlyLabel(skill: Skill): String? =
    if (skill.disableModelInvocation) "manual only" else null

@Composable
internal fun SkillsSettings(
    catalog: SkillCatalog?,
    selectedName: String?,
    onSelect: (String) -> Unit,
    onLoadFiles: suspend (Skill) -> List<String>,
    onInstall: () -> Unit,
    workspaceId: String? = null,
    onPreferenceChanged: suspend () -> Unit = {},
) {
    val index by produceState<BuiltInSkillIndex?>(null) { value = BuiltInSkillIndex.load() }
    var preview by remember { mutableStateOf<BuiltInSkillRef?>(null) }
    val builtIns = index?.entries.orEmpty()
    var revision by remember { mutableStateOf(0) }
    val changed: suspend () -> Unit = {
        revision++
        onPreferenceChanged()
    }
    preview?.let { ref ->
        index?.let { SkillPreview(it, ref, changed) { preview = null } }
    }
    val selected = catalog?.skills?.firstOrNull { it.name == selectedName }
    if (selected != null) {
        val bundled = builtIns.firstOrNull { selected.source?.kind == SkillRootKind.Bundled && it.id == selected.name }
        SkillDetail(selected, onLoadFiles, bundled, workspaceId, changed) { preview = it }
    } else {
        val listing: @Composable (Modifier) -> Unit = { modifier ->
            when {
                catalog == null || index == null -> DetailScroll(modifier) {
                    Text("Loading skills…", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                skillsAreEmpty(catalog) && builtIns.isEmpty() -> DetailScroll(modifier) {
                    Text("Built-in previews unavailable.")
                    UtilityFold(R.drawable.ic_info, "How to add skills", "No skills installed") { EmptySkills() }
                }
                else -> SkillsList(catalog, requireNotNull(index), workspaceId, revision,
                    onSelect, { preview = it }, modifier)
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth >= RivetLayout.columnBreakpoint) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f)) { InstallRow(onInstall) }
                    listing(Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    InstallRow(onInstall)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    listing(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun InstallRow(onInstall: () -> Unit) {
    UtilityLead(R.drawable.ic_skills, "Your skills", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        RivetOutlinedButton(onClick = onInstall) { Text("Install from link") }
    }
}

@Composable
private fun SkillsList(
    catalog: SkillCatalog,
    index: BuiltInSkillIndex,
    workspaceId: String?,
    revision: Int,
    onSelect: (String) -> Unit,
    onPreview: (BuiltInSkillRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val builtIns = index.entries
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { SkillPreferenceStore(context) }
    val sections = remember(catalog, builtIns) { skillPageSections(catalog, builtIns) }
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        if (builtIns.isEmpty()) item { Text("Built-in previews unavailable.") }
        sections.forEach { section ->
            when (section) {
                is SkillPageSection.Skills -> {
                    item(key = "group-${section.kind.name}") {
                        SectionHeading(section.label,
                            Modifier.padding(top = 16.dp, bottom = 4.dp))
                    }
                    items(section.skills, key = { "skill:${section.kind.name}:${it.name}" }) { skill ->
                        val mode = remember(skill, workspaceId, revision) { prefs.mode(prefs.key(skill, workspaceId)) }
                        UtilityRow(R.drawable.ic_skills, skill.name, skillStatus(skill, catalog, builtIns, mode)) {
                            onSelect(skill.name)
                        }
                    }
                    items(section.previews, key = { "preview:${it.id}" }) { ref ->
                        val hidden = catalog.skills.any { it.name == ref.id }
                        val mode = remember(ref, revision) { prefs.mode(prefs.key(index.pickerEntry(ref), null)) }
                        val detail = when {
                            hidden -> "Preview only"
                            mode == SkillUse.Disabled -> "Disabled"
                            else -> "/${ref.id} · Manual only"
                        }
                        UtilityRow(R.drawable.ic_skills, ref.title, "v${ref.version} · $detail") {
                            onPreview(ref)
                        }
                    }
                }
                is SkillPageSection.Errors -> {
                    item(key = "errors") {
                        Text("Needs attention", style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
                    }
                    items(section.errors, key = { "error:${it.path}" }) { error ->
                        ErrorRow(error)
                    }
                }
            }
        }
    }
}

@Composable
private fun SkillPreview(index: BuiltInSkillIndex, ref: BuiltInSkillRef,
                         onChanged: suspend () -> Unit, onClose: () -> Unit) {
    val body = produceState<String?>(null, index, ref) {
        value = index.preview(ref)?.let(::displaySafeText) ?: "This preview is unavailable."
    }.value ?: return
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(ref.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Built in · v${ref.version}", style = MaterialTheme.typography.labelMedium)
                Text(ref.description, style = MaterialTheme.typography.titleSmall)
                Text(body)
                SkillUseControls(index.pickerEntry(ref), null, onChanged)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun ErrorRow(error: SkillError) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(displaySafeText(error.displayName), style = MaterialTheme.typography.bodyMedium)
        Text(displaySafeText(error.path), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(displaySafeText(error.reason), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@Composable
private fun EmptySkills() {
    Text(
        "No skills are installed. A skill is a folder with a SKILL.md file: put it in this " +
            "project's .rivet/skills folder, or in Rivet's own skills folder, and it works " +
            "here and in any other Agent Skills tool.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SkillDetail(
    skill: Skill,
    onLoadFiles: suspend (Skill) -> List<String>,
    bundled: BuiltInSkillRef?,
    workspaceId: String?,
    onChanged: suspend () -> Unit,
    onPreview: (BuiltInSkillRef) -> Unit,
) {
    var files by remember(skill) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(skill) {
        if (skill.source?.kind != SkillRootKind.Bundled) files = onLoadFiles(skill)
    }
    DetailScroll {
        UtilityLead(R.drawable.ic_skills, skill.name, manualOnlyLabel(skill)) {
            if (bundled != null) {
                RivetOutlinedButton(onClick = { onPreview(bundled) }) { Text("Preview") }
            }
        }
        SkillUseControls(skill, workspaceId, onChanged)
        UtilityFold(R.drawable.ic_info, "Description") {
            Text(displaySafeText(skill.description))
            Text(displaySafeText(skill.source?.baseDir.orEmpty()), style = MaterialTheme.typography.bodySmall)
        }
        UtilityFold(R.drawable.ic_processes, "Invocation") {
            Text(if (skill.disableModelInvocation) "Manual only: the assistant cannot load this skill."
                else "The assistant can load this skill when a task matches it.")
            Text(if (skill.userInvocable) "You can run it with /${skill.name}."
                else "The assistant is the only way to load it.")
        }
        if (skill.allowedTools.isNotEmpty()) {
            UtilityFold(R.drawable.ic_tools, "Allowed tools") { Text(skill.allowedTools.joinToString(", ")) }
        }
        if (files.isNotEmpty()) {
            UtilityFold(R.drawable.ic_folder, "Bundled files") {
                files.forEach { file -> Text(file) }
            }
        }
    }
}

@Composable
private fun SkillUseControls(skill: Skill, workspaceId: String?, onChanged: suspend () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { SkillPreferenceStore(context) }
    val key = prefs.key(skill, workspaceId)
    val scope = rememberCoroutineScope()
    var mode by remember(key) { mutableStateOf(prefs.mode(key)) }
    var failed by remember(key) { mutableStateOf(false) }
    val actual = if (skill.disableModelInvocation && mode == SkillUse.Available) SkillUse.Manual else mode
    Text("Use: ${actual.label}")
    if (failed) Text("Couldn't save the change.", color = MaterialTheme.colorScheme.error)
    fun change(next: SkillUse) {
        scope.launch {
            failed = !prefs.save(key, next)
            if (!failed) {
                mode = next
                onChanged()
            }
        }
    }
    Row {
        if (actual != SkillUse.Disabled) TextButton(onClick = { change(SkillUse.Disabled) }) { Text("Disable") }
        if (actual != SkillUse.Manual && skill.userInvocable) {
            TextButton(onClick = { change(SkillUse.Manual) }) { Text("Manual only") }
        }
        if (actual != SkillUse.Available && !skill.disableModelInvocation) {
            TextButton(onClick = { change(SkillUse.Available) }) { Text("Enable") }
        }
    }
}
