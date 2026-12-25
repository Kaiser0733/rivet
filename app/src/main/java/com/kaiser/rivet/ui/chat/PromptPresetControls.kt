package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kaiser.rivet.R
import com.kaiser.rivet.chat.ChatViewModel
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
    var managing by remember(sessionId) { mutableStateOf(false) }
    var editing by remember(sessionId) { mutableStateOf<PresetEdit?>(null) }

    // Read once with the chat so opening the picker cannot race the DataStore load.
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
    val label = selected?.takeIf { it.id.startsWith("custom-") }?.name ?: "Default"
    val palette = composerPalette()
    if (locked) {
        Text("$label · Locked", style = MaterialTheme.typography.labelSmall, color = palette.secondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else {
        Box(Modifier.heightIn(min = 48.dp)
            .clickable(enabled = !busy && state != null && !writing, role = Role.Button) { choosing = true },
            contentAlignment = Alignment.CenterStart) {
            Surface(shape = RoundedCornerShape(14.dp), color = palette.selector) {
                Row(Modifier.heightIn(min = 28.dp).padding(start = 10.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium,
                        color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(painterResource(R.drawable.ic_chevron_down), "System prompt preset",
                        Modifier.size(14.dp), tint = palette.caption)
                }
            }
        }
    }
    LaunchedEffect(busy, locked) {
        if (busy || locked) {
            choosing = false
            managing = false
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
    var saving by remember { mutableStateOf(false) }
    fun back() {
        if (!writing && !saving) when {
            editing != null -> editing = null
            managing -> managing = false
            else -> choosing = false
        }
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        ProvideRivetTextToolbar {
            val probeToolbar = LocalTextToolbar.current
            val probeClipboard = LocalClipboardManager.current
            val probeWindow = LocalWindowInfo.current
            Text("PRESET-CLASS:${probeToolbar::class.java.simpleName}")
            Text("PRESET-CLIP:${probeClipboard.hasText()}")
            Text("PRESET-FOCUS:${probeWindow.isWindowFocused}")
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize().clickable(onClickLabel = "Back", onClick = ::back))
                Surface(Modifier.safeDrawingPadding().imePadding().padding(16.dp).widthIn(max = 420.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    when {
                        editing != null -> PresetEditor(editing?.preset, library, saving, { saving = it }, onDone = { editing = null })
                        managing -> PresetManager(custom, onEdit = { editing = PresetEdit(it) }, onDone = { managing = false })
                        else -> PresetPicker(selected, custom, problem, writing, ::change, onManage = { managing = true })
                    }
                }
            }
        }
    }
}

private data class PresetEdit(val preset: PromptPreset?)

@Composable
private fun PresetPicker(chosen: PromptPreset?, custom: List<PromptPreset>, problem: String?, writing: Boolean,
                         onPick: (PromptPreset?) -> Unit, onManage: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Presets", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onManage, enabled = !writing) { Text("Manage presets") }
        }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            item {
                Text("Choose before the first message. Tools and approvals stay the same.",
                    Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                problem?.let {
                    Text(it, Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                val chosenCustom = chosen?.takeIf { it.id.startsWith("custom-") }
                PresetOption("Default", "Use this chat’s original instructions.", chosenCustom == null, writing) { onPick(null) }
            }
            if (custom.isNotEmpty() || chosen?.id?.startsWith("custom-") == true) {
                item { PresetGroupLabel("Your presets") }
            }
            if (chosen != null && chosen.id.startsWith("custom-") && chosen !in custom) {
                item { PresetOption(chosen.name, chosen.promptSummary(), true, true) {} }
            }
            items(custom, key = { it.id }) { preset ->
                val chosenCustom = chosen?.takeIf { it.id.startsWith("custom-") }
                PresetOption(preset.name, preset.promptSummary(), chosenCustom == preset, writing) { onPick(preset) }
            }
        }
    }
}

@Composable
private fun PresetManager(custom: List<PromptPreset>, onEdit: (PromptPreset?) -> Unit, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Your presets", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onDone) { Text("Done") }
        }
        TextButton(onClick = { onEdit(null) }) { Text("Add a preset") }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(custom, key = { it.id }) { preset ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(preset.name, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { onEdit(preset) }) { Text("Edit") }
                }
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
private fun PresetOption(name: String, subtitle: String, selected: Boolean, writing: Boolean, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, enabled = !writing, role = Role.RadioButton, onClick = onPick)
        .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun PresetEditor(original: PromptPreset?, library: PromptPresetStore, saving: Boolean,
                         setSaving: (Boolean) -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var prefix by remember { mutableStateOf(original?.prefix.orEmpty()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var delete by remember { mutableStateOf(false) }
    fun write(operation: suspend () -> Unit) {
        scope.launch {
            if (saving) return@launch
            setSaving(true)
            try { operation(); onDone() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) {
                problem = e.message?.takeIf { it.endsWith('.') } ?: "Check the name and prompt length."
            }
            catch (_: Exception) { problem = "Rivet couldn't update this preset." }
            finally { setSaving(false); delete = false }
        }
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(16.dp)) {
        Text(if (original == null) "New preset" else "Edit preset",
            Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.titleMedium)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val editorToolbar = LocalTextToolbar.current
            val editorWindow = LocalWindowInfo.current
            Text("EDITOR-CLASS:${editorToolbar::class.java.simpleName}")
            Text("EDITOR-FOCUS:${editorWindow.isWindowFocused}")
            Text("Only future picks change. Keep keys out: the model and its workers see these instructions.",
                style = MaterialTheme.typography.bodySmall)
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(name, { if (it.length <= 48) name = it },
                modifier = Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            OutlinedTextField(prefix, { if (it.length <= UserPromptChoice.MAX_BYTES) prefix = it },
                modifier = Modifier.fillMaxWidth(), label = { Text("Prompt") }, minLines = 3, maxLines = 6)
            if (original != null) {
                TextButton(onClick = { delete = true }, enabled = !saving) { Text("Delete preset") }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDone, enabled = !saving) { Text("Cancel") }
            TextButton(onClick = {
                write { library.save(PromptPreset.custom(original?.id, name, prefix), original?.revision()) }
            }, enabled = !saving && name.isNotBlank() && prefix.isNotBlank()) { Text("Save") }
        }
    }
    if (delete && original != null) AlertDialog(onDismissRequest = { if (!saving) delete = false },
        title = { Text("Delete this preset?") },
        text = { Text("Chats using this preset keep their saved version.") },
        confirmButton = {
            TextButton(onClick = { write { library.remove(original.id, original.revision()) } },
                enabled = !saving) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { delete = false }, enabled = !saving) { Text("Keep") } })
}
