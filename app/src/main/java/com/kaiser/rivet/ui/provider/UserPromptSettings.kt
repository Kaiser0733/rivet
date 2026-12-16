package com.kaiser.rivet.ui.provider

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import com.kaiser.rivet.storage.UserPromptStore
import com.kaiser.rivet.ui.RivetOutlinedButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserPromptSettings(
    sessionId: String?,
    canApply: Boolean,
    loadForChat: suspend (String) -> UserPromptChoice?,
    applyToChat: suspend (String, UserPromptChoice) -> String?,
) {
    val context = LocalContext.current
    val store = remember(context) { UserPromptStore(context) }
    var saved by remember { mutableStateOf<UserPromptChoice?>(null) }
    var applied by remember(sessionId) { mutableStateOf<UserPromptChoice?>(null) }
    // A detached or interrupted editor never becomes an instruction.
    var mode by remember { mutableStateOf<UserPromptMode?>(null) }
    var draft by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.user_prompt_failed)
    val invalid = stringResource(R.string.user_prompt_invalid)
    val savedLabel = stringResource(R.string.user_prompt_saved)
    val appliedLabel = stringResource(R.string.user_prompt_applied)

    LaunchedEffect(store) {
        try {
            val choice = store.choice.first()
            saved = choice
            mode = choice.mode
            draft = choice.text
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = failed }
        finally { loading = false }
    }
    LaunchedEffect(sessionId) {
        applied = try { sessionId?.let { loadForChat(it) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    val dirty = mode != saved?.mode || (mode == UserPromptMode.Custom && draft != saved?.text)
    val valid = mode != null && (mode != UserPromptMode.Custom || draft.isNotEmpty())
    DetailScroll {
        Text(stringResource(R.string.user_prompt_description), modifier = Modifier.padding(bottom = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.selectableGroup().padding(8.dp)) {
                for (choice in UserPromptMode.entries) {
                    val selected = mode == choice
                    val fill = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        else MaterialTheme.colorScheme.surfaceContainer
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                            .background(fill).selectable(selected, enabled = !busy && !loading,
                                role = Role.RadioButton, onClick = {
                                    mode = choice
                                    status = null
                                    error = null
                                }).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(stringResource(choice.label()))
                    }
                }
            }
        }
        if (mode == UserPromptMode.Custom) {
            Text("The model and workers on the same provider see this text. Keep keys out.",
                modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = draft, onValueChange = { draft = it; error = null; status = null },
                modifier = Modifier.fillMaxWidth(), enabled = !busy, minLines = 3, maxLines = 7,
                label = { Text(stringResource(R.string.user_prompt_editor)) },
            )
        }
        error?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error) }
        status?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary) }
        FlowRow(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RivetOutlinedButton(enabled = dirty && valid && !busy && !loading, onClick = {
                val next = try { UserPromptChoice.edited(requireNotNull(mode), draft) }
                catch (_: IllegalArgumentException) { error = invalid; null }
                if (next != null) {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            store.save(next)
                            saved = next
                            mode = next.mode
                            draft = next.text
                            status = savedLabel
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = failed }
                        finally { busy = false }
                    }
                }
            }) { Text(stringResource(R.string.user_prompt_save)) }
            TextButton(enabled = dirty && saved != null && !busy, onClick = {
                mode = saved?.mode
                draft = saved?.text.orEmpty()
                error = null
                status = null
            }) { Text(stringResource(R.string.provider_cancel)) }
        }
        if (sessionId != null) {
            val usesPreset = applied?.presetRevision != null
            val currentLabel = if (usesPreset) "Session preset" else
                applied?.mode?.let { stringResource(it.label()) } ?: stringResource(R.string.user_prompt_unknown)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(stringResource(R.string.user_prompt_current, currentLabel), Modifier.padding(top = 16.dp, bottom = 4.dp),
                style = MaterialTheme.typography.titleSmall)
            if (usesPreset) {
                Text("This chat uses a preset. Changes to the default don’t replace it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@DetailScroll
            }
            if (saved == null || saved == applied) return@DetailScroll
            Text(if (dirty) "Save or cancel your edits first." else stringResource(R.string.user_prompt_apply_hint),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            RivetOutlinedButton(enabled = !dirty && canApply && !busy,
                onClick = {
                    val confirmed = saved
                    if (confirmed != null) {
                        busy = true
                        scope.launch {
                            try {
                                error = applyToChat(sessionId, confirmed)
                                if (error == null) { applied = confirmed; status = appliedLabel }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = failed }
                            finally { busy = false }
                        }
                    }
                }) { Text(stringResource(R.string.user_prompt_apply)) }
        }
    }
}

private fun UserPromptMode.label(): Int = when (this) {
    UserPromptMode.Defaults -> R.string.user_prompt_defaults
    UserPromptMode.Blank -> R.string.user_prompt_blank
    UserPromptMode.Custom -> R.string.user_prompt_custom
}
