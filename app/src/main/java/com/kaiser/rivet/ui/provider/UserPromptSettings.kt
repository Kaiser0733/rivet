package com.kaiser.rivet.ui.provider

import androidx.compose.foundation.layout.Arrangement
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

    DetailScroll {
        Text(stringResource(R.string.user_prompt_description))
        Column(Modifier.selectableGroup()) {
            for (choice in UserPromptMode.entries) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(mode == choice, enabled = !busy && !loading,
                            role = Role.RadioButton, onClick = {
                            mode = choice
                            status = null
                            error = null
                        }),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RadioButton(selected = mode == choice, onClick = null)
                    Text(stringResource(choice.label()))
                }
            }
        }
        if (mode == UserPromptMode.Custom) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it; error = null; status = null },
                modifier = Modifier.fillMaxWidth(), enabled = !busy, minLines = 3, maxLines = 7,
                label = { Text(stringResource(R.string.user_prompt_editor)) },
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        status?.let { Text(it) }
        RivetOutlinedButton(enabled = mode != null && !busy && !loading, onClick = {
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
        TextButton(enabled = saved != null && !busy, onClick = {
            mode = saved?.mode
            draft = saved?.text.orEmpty()
            error = null
            status = null
        }) { Text(stringResource(R.string.provider_cancel)) }
        if (sessionId != null) {
            val currentLabel = applied?.mode?.let { stringResource(it.label()) }
                ?: stringResource(R.string.user_prompt_unknown)
            Text(stringResource(R.string.user_prompt_current, currentLabel))
            Text(stringResource(R.string.user_prompt_apply_hint), style = MaterialTheme.typography.bodySmall)
            RivetOutlinedButton(enabled = canApply && !busy && saved != null && saved != applied,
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
