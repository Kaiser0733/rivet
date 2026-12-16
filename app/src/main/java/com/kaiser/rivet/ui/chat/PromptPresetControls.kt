package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.kaiser.rivet.R
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.storage.BuiltInPrompts
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.storage.PromptPresetSession
import com.kaiser.rivet.storage.PromptPresetStore
import com.kaiser.rivet.storage.UserPromptChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PromptPresetControls(chat: ChatViewModel, sessionId: String?, busy: Boolean) {
    if (sessionId == null) return
    val context = LocalContext.current.applicationContext
    val library = remember(context) { PromptPresetStore(context) }
    val scope = rememberCoroutineScope()
    var state by remember(sessionId) { mutableStateOf<PromptPresetSession?>(null) }
    var choosing by remember(sessionId) { mutableStateOf(false) }
    var custom by remember { mutableStateOf(emptyList<PromptPreset>()) }
    var problem by remember(sessionId) { mutableStateOf<String?>(null) }
    var writing by remember(sessionId) { mutableStateOf(false) }
    var editing by remember(sessionId) { mutableStateOf<PresetEdit?>(null) }

    LaunchedEffect(library, sessionId) {
        try { library.custom.collect { custom = it } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { problem = "Rivet couldn't open the preset library." }
    }

    LaunchedEffect(chat, sessionId, busy) {
        try { state = chat.promptPresetSession(sessionId) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { problem = "Rivet couldn't read this chat's preset." }
    }

    val selected = state?.preset
    val locked = state?.locked == true
    val label = selected?.name ?: "Default"
    if (locked) {
        Text("$label · Locked", Modifier.padding(start = 12.dp, top = 3.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else {
        Box(Modifier.padding(start = 6.dp).heightIn(min = 48.dp)
            .clickable(enabled = !busy && state != null && !writing, role = Role.Button) { choosing = true }
            .padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(painterResource(R.drawable.ic_chevron_down), "System prompt preset",
                        Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    LaunchedEffect(busy, locked) {
        if (busy || locked) {
            choosing = false
            editing = null
        }
    }
    if (!choosing || busy || locked) return

    fun change(preset: PromptPreset?) {
        scope.launch {
            if (writing) return@launch
            writing = true
            try {
                problem = chat.selectPromptPreset(sessionId, preset)
                state = chat.promptPresetSession(sessionId)
                if (problem == null) choosing = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { problem = "Rivet couldn't read this chat's preset." }
            finally { writing = false }
        }
    }
    if (editing == null) {
        PresetPicker(selected, custom, problem, writing, ::change,
            onEdit = { editing = PresetEdit(it); problem = null }, onDismiss = { if (!writing) choosing = false })
    } else {
        PresetEditor(editing?.preset, library, onDone = { editing = null })
    }
}

private data class PresetEdit(val preset: PromptPreset?)

@Composable
private fun PresetPicker(chosen: PromptPreset?, custom: List<PromptPreset>, problem: String?, writing: Boolean,
                         onPick: (PromptPreset?) -> Unit, onEdit: (PromptPreset?) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(12.dp)) {
                item {
                    Text("System prompt preset", Modifier.padding(8.dp), style = MaterialTheme.typography.titleMedium)
                    Text("A preset replaces the optional default prompt for this chat only. Tools and approvals stay the same.",
                        Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    problem?.let {
                        Text(it, Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                item {
                    PresetOption("Default", "Keep this chat’s saved system prompt.", chosen == null, writing) { onPick(null) }
                    PresetGroupLabel("Built-in")
                }
                items(BuiltInPrompts.entries, key = { it.id }) { preset ->
                    PresetOption(preset.name, preset.description, chosen?.id == preset.id, writing) { onPick(preset) }
                }
                item { PresetGroupLabel("Your presets") }
                items(custom, key = { it.id }) { preset ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            PresetOption(preset.name, preset.description, chosen?.id == preset.id, writing) { onPick(preset) }
                        }
                        TextButton(onClick = { onEdit(preset) }, enabled = !writing) { Text("Edit", maxLines = 1) }
                    }
                }
                item { TextButton(onClick = { onEdit(null) }, enabled = !writing) { Text("Add a preset") } }
            }
        }
    }
}

@Composable
private fun PresetGroupLabel(text: String) {
    Text(text, Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun PresetOption(name: String, description: String, selected: Boolean, writing: Boolean, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, enabled = !writing, role = Role.RadioButton, onClick = onPick)
        .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodySmall,
                maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun PresetEditor(original: PromptPreset?, library: PromptPresetStore, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var description by remember { mutableStateOf(original?.description.orEmpty()) }
    var prefix by remember { mutableStateOf(original?.prefix.orEmpty()) }
    var suffix by remember { mutableStateOf(original?.suffix.orEmpty()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    fun write(operation: suspend () -> Unit) {
        scope.launch {
            if (saving) return@launch
            saving = true
            try { operation(); onDone() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) {
                problem = e.message?.takeIf { it.endsWith('.') } ?: "Check the name and prompt length."
            }
            catch (_: Exception) { problem = "Rivet couldn't update this preset." }
            finally { saving = false; delete = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!saving) onDone() },
        title = { Text(if (original == null) "New preset" else "Edit preset") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("Changes apply to future picks, not chats already using this preset.",
                        style = MaterialTheme.typography.bodySmall)
                    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                item {
                    OutlinedTextField(name, { if (it.length <= 48) name = it },
                        label = { Text("Name") }, singleLine = true)
                }
                item {
                    OutlinedTextField(description, { if (it.length <= 150) description = it },
                        label = { Text("Description (optional)") }, singleLine = true)
                }
                item {
                    OutlinedTextField(prefix, { if (it.length + suffix.length <= UserPromptChoice.MAX_BYTES) prefix = it },
                        label = { Text("Prompt") }, minLines = 3, maxLines = 6)
                }
                item {
                    OutlinedTextField(suffix, { if (it.length + prefix.length <= UserPromptChoice.MAX_BYTES) suffix = it },
                        label = { Text("Closing instructions (optional)") }, maxLines = 3)
                }
                if (original != null) item {
                    TextButton(onClick = { delete = true }, enabled = !saving) { Text("Delete preset") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                write { library.save(PromptPreset.custom(original?.id, name, description, prefix, suffix), original?.revision()) }
            }, enabled = !saving && name.isNotBlank() && (prefix.isNotBlank() || suffix.isNotBlank())) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone, enabled = !saving) { Text("Cancel") } })
    if (delete && original != null) AlertDialog(onDismissRequest = { if (!saving) delete = false },
        title = { Text("Delete this preset?") },
        text = { Text("Chats using this preset keep their saved version.") },
        confirmButton = {
            TextButton(onClick = { write { library.remove(original.id, original.revision()) } },
                enabled = !saving) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { delete = false }, enabled = !saving) { Text("Keep") } })
}
