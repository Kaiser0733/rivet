package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.provider.ReasoningLevel
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.kaiser.rivet.ui.dismissOnEscape
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import com.kaiser.rivet.ui.RivetMotion
import com.kaiser.rivet.ui.motionDisabled
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kaiser.rivet.R
import com.kaiser.rivet.provider.offeredReasoning
import com.kaiser.rivet.provider.chatChoices
import com.kaiser.rivet.provider.withChatModel
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import com.kaiser.rivet.ui.provider.labelRes

private enum class PickerPane { Root, Model, Effort }

@Composable
fun ModelSheet(
    providersViewModel: ProvidersViewModel,
    activeId: String?,
    activeModel: String? = null,
    onModelSelected: (SessionModelSelection) -> Unit,
    onDismiss: () -> Unit,
    onManageProviders: () -> Unit,
) {
    val listState by providersViewModel.listState.collectAsState()
    val provider = listState.configs.firstOrNull { it.id == activeId }
    val current = remember(provider, activeModel) {
        if (activeModel == null) provider else provider?.withChatModel(activeModel)
    }
    val reasoningOptions = current?.let { offeredReasoning(it) }.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    var expandedProviders by rememberSaveable(activeId) { mutableStateOf(listOfNotNull(activeId)) }
    var searchFolded by remember(query) { mutableStateOf(emptyList<String>()) }
    var pane by rememberSaveable { mutableStateOf(PickerPane.Root) }
    val groups = remember(listState.configs, query) {
        listState.configs.mapNotNull { config ->
            config.chatChoices(query).takeIf { it.isNotEmpty() }?.let { config to it }
        }
    }
    var selectionMotion by remember { mutableStateOf<ReasoningLevel?>(null) }
    val signalProgress = remember { Animatable(0f) }
    val instant = motionDisabled()
    LaunchedEffect(selectionMotion, instant) {
        selectionMotion?.let {
            if (!instant) {
                signalProgress.snapTo(0f)
                signalProgress.animateTo(1f, tween(RivetMotion.EFFORT_MS, easing = RivetMotion.easing))
            }
            onDismiss()
        }
    }

    val cardShape = RoundedCornerShape(16.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val back: () -> Unit = {
            if (pane == PickerPane.Root || selectionMotion != null) onDismiss() else pane = PickerPane.Root
        }
        BackHandler(onBack = back)
        val panelFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { panelFocus.requestFocus() }
        ProvideRivetTextToolbar {
            Box(Modifier.fillMaxSize().dismissOnEscape(dismiss = back)) {
                // Outside tap dismisses, like the retired sheet's scrim.
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onDismiss() } })
                Column(
                    Modifier.align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(start = 12.dp, end = 12.dp, bottom = 96.dp)
                        .widthIn(max = 320.dp)
                        .fillMaxWidth().focusRequester(panelFocus).focusable()
                        .shadow(10.dp, cardShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, cardShape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, cardShape)
                        // Taps on the card's own padding must not reach the dismiss layer.
                        .pointerInput(Unit) { detectTapGestures { } }
                        .padding(vertical = 6.dp),
                ) {
                    when (pane) {
                        PickerPane.Root -> {
                            PopoverRow(
                                label = stringResource(R.string.provider_model_label),
                                value = current?.let { displaySafeText(displayModelName(it.model)) } ?: "Choose a model",
                                onClick = { pane = PickerPane.Model },
                            )
                            // Same rule as the selector label: one offered level means the
                            // choice cannot change anything, so the row is not shown.
                            if (current != null && reasoningOptions.size > 1) {
                                PopoverRow(
                                    label = stringResource(R.string.provider_reasoning_label),
                                    value = stringResource(current.reasoning.labelRes()),
                                    onClick = { pane = PickerPane.Effort },
                                )
                            }
                        }

                        PickerPane.Model -> {
                            PaneHeader(stringResource(R.string.provider_model_label)) {
                                pane = PickerPane.Root
                            }
                            if (query.isNotEmpty() || groups.sumOf { it.second.size } > 5) {
                                OutlinedTextField(value = query, onValueChange = { query = it },
                                    placeholder = { Text(stringResource(R.string.provider_search_models)) },
                                    singleLine = true, shape = RoundedCornerShape(8.dp),
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                            }
                            if (groups.any { it.first.id != activeId }) {
                                Text("Sending or compacting shares chat history with the selected provider.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                            }
                            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 300.dp)) {
                                if (groups.isEmpty()) item {
                                    Text(if (query.isBlank()) "No chat models selected."
                                        else stringResource(R.string.provider_models_no_match),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(12.dp))
                                }
                                groups.forEach { (config, models) ->
                                    val searching = query.isNotBlank()
                                    val expanded = if (searching) config.id !in searchFolded else config.id in expandedProviders
                                    item(key = "group-${config.id}") {
                                        ProviderGroup(displaySafeText(config.name), models.size, expanded) {
                                            if (searching) searchFolded = searchFolded.toggle(config.id)
                                            else expandedProviders = expandedProviders.toggle(config.id)
                                        }
                                    }
                                    if (expanded) items(models, key = { "model-${config.id.length}:${config.id}${it.id}" }) { model ->
                                        ModelOptionRow(
                                            title = displaySafeText(model.label.ifBlank { model.id }),
                                            subtitle = displaySafeText(model.id),
                                            selected = current != null && config.id == current.id && current.model == model.id,
                                        ) {
                                            onModelSelected(SessionModelSelection(config.id, model.id))
                                            onDismiss()
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            ManageProvidersRow { onManageProviders() }
                        }

                        PickerPane.Effort -> {
                            PaneHeader(stringResource(R.string.provider_reasoning_label)) {
                                pane = PickerPane.Root
                            }
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                reasoningOptions.forEach { level ->
                                    SelectableRow(
                                        title = stringResource(level.labelRes()),
                                        selected = (selectionMotion ?: current?.reasoning) == level,
                                        signal = {
                                            if (selectionMotion == level && !instant) {
                                                ReasoningSignal(level, signalProgress.value, Modifier.matchParentSize())
                                            }
                                        },
                                    ) {
                                        if (selectionMotion == null && current != null) {
                                            providersViewModel.setChatReasoning(current, level)
                                            if (instant || effortGraduations(level) == 0) onDismiss()
                                            else selectionMotion = level
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PopoverRow(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .clickable(onClick = onClick)
        .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface)
        }
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp).size(18.dp))
    }
}

@Composable
private fun PaneHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 2.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp))
        }
        Text(title, style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun List<String>.toggle(id: String) = if (id in this) this - id else this + id

@Composable
private fun ProviderGroup(name: String, count: Int, expanded: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
        .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (count == 1) "1 model" else "$count models", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(painterResource(if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right), null,
            Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ModelOptionRow(title: String, subtitle: String, selected: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
        .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != title) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) {
            Icon(painterResource(R.drawable.ic_check), null, Modifier.padding(start = 8.dp).size(18.dp),
                tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun SelectableRow(
    title: String,
    selected: Boolean,
    signal: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
        .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        Box(Modifier.width(RivetMotion.effortSignalWidth).height(RivetMotion.effortSignalHeight)
            .clipToBounds(), content = signal)
        Box(Modifier.width(24.dp), contentAlignment = Alignment.CenterEnd) {
            if (selected) {
                Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun ManageProvidersRow(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text(stringResource(R.string.manage_providers))
    }
}
