package com.kaiser.rivet.ui.provider

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.chatChoices
import com.kaiser.rivet.provider.selectChatModel
import com.kaiser.rivet.provider.withChoice
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.UtilityFold
import com.kaiser.rivet.ui.chat.displaySafeText

@Composable
internal fun ChatModelChoices(state: ProviderEditorState, viewModel: ProvidersViewModel) {
    val config = state.config
    val picked = remember(config) { config.chatChoices().mapTo(mutableSetOf()) { it.id } }
    UtilityFold(R.drawable.ic_models, "Chat models", "${picked.size} selected", contentStartPadding = 8.dp) {
        // Keep rows still under the finger as boxes are ticked.
        val initialPicks = remember(config.id, config.baseUrl) { picked }
        val available = remember(state.models, config.rememberedModels, config.unavailableModels, initialPicks) {
            val listed = state.models.map { it.copy(selectedFromCatalog = true) }
            (listed + config.rememberedModels.values).distinctBy { it.id }
                .filterNot { it.id.isBlank() || it.id in config.unavailableModels }
                .sortedBy { it.id !in initialPicks }
        }
        var query by remember(config.id, config.baseUrl) { mutableStateOf("") }
        val filtered = remember(available, query) { filterModels(available, "", query) }
        Text("Tap a name to set the default. Tick others to show them in chat.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RivetOutlinedButton(onClick = viewModel::fetchModels,
            enabled = !state.busy && !state.fetching && !state.signingIn) {
            Text(stringResource(R.string.provider_fetch_models))
        }
        ProviderEditorField(query, { query = it }, "Search or add a model ID", singleLine = true)
        val typed = query.trim()
        if (typed.isNotEmpty() && typed != config.model && typed !in config.unavailableModels &&
            available.none { it.id == typed }) {
            RivetOutlinedButton(onClick = {
                viewModel.updateConfig { it.withChoice(ModelInfo(typed, typed), true) }
                query = ""
            }) { Text("Add ID to chat") }
        }
        if (filtered.matchCount > filtered.models.size) {
            Text(matchingModelCount(filtered.matchCount, filtered.models.size),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        filtered.models.forEach { info ->
            val isDefault = config.model == info.id
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = "Set as default") {
                        viewModel.updateConfig { it.selectChatModel(info) }
                    }.padding(vertical = 6.dp)) {
                    Text(displaySafeText(info.label.ifBlank { info.id }), style = MaterialTheme.typography.bodyMedium)
                    if (info.label != info.id) Text(displaySafeText(info.id), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (isDefault) {
                    Text("Default", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                } else {
                    Checkbox(checked = info.id in picked, modifier = Modifier.semantics {
                        contentDescription = "Show ${displaySafeText(info.id)} in chat"
                    }, onCheckedChange = { checked ->
                        viewModel.updateConfig { it.withChoice(info, checked) }
                    })
                }
            }
        }
    }
}
