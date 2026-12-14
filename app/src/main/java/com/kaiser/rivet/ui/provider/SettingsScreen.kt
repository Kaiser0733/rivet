package com.kaiser.rivet.ui.provider

import com.kaiser.rivet.ui.UtilityColumns
import com.kaiser.rivet.ui.RivetMotion
import com.kaiser.rivet.ui.entryProgress
import com.kaiser.rivet.ui.pageEntry
import com.kaiser.rivet.ui.UtilityFold
import com.kaiser.rivet.ui.UtilityGlyph
import com.kaiser.rivet.ui.UtilityLead
import com.kaiser.rivet.ui.UtilityRow
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.storage.SessionUsage
import com.kaiser.rivet.storage.diagnostics
import com.kaiser.rivet.R
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillCatalog
import com.kaiser.rivet.browser.BrowserBackend
import com.kaiser.rivet.browser.BrowserMemoryLimit
import com.kaiser.rivet.ui.browser.findActivity
import com.kaiser.rivet.browser.BrowserMemorySettings
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.RivetThemeMode
import com.kaiser.rivet.ui.RivetLayout
import com.kaiser.rivet.ui.chat.displaySafeText
import com.kaiser.rivet.runtime.TermuxBridge
import com.kaiser.rivet.runtime.TermuxCommand
import com.kaiser.rivet.workspace.AndroidGrantedFolders
import com.kaiser.rivet.workspace.FolderGrant
import com.kaiser.rivet.workspace.grantDisplayPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class SettingsSection {
    Providers, Appearance, Agent, Phone, PhoneAddOn, Subagents, Memory, GitHub, GitHubConnect, Skills, Plugins,
    Updates, About, Usage, EditMemory, Browser, BrowserMemory, UserPrompt,
    Credentials,
}

@Composable
fun SettingsScreen(
    viewModel: ProvidersViewModel,
    versionName: String,
    onClose: () -> Unit,
    onEditProvider: (String) -> Unit,
    onNewProvider: (ProviderType) -> Unit,
    themeMode: RivetThemeMode,
    themeSaving: Boolean,
    onThemeChange: (RivetThemeMode) -> Unit,
    appearanceError: String?,
    autonomyMode: AutonomyMode,
    autonomySaving: Boolean,
    autonomyError: String?,
    onAutonomyChange: (AutonomyMode) -> Unit,
    conversationUsage: SessionUsage? = null,
    skillCatalog: SkillCatalog? = null,
    onRefreshSkills: suspend () -> Unit = {},
    onLoadSkillFiles: suspend (Skill) -> List<String> = { emptyList() },
    onInstallSkill: () -> Unit = {},
    memoryLines: List<String> = emptyList(),
    memoryMarkdown: String = "",
    hasProject: Boolean = false,
    onUpdateMemory: (String) -> Unit = {},
    onForgetMemoryLine: (Int) -> Unit = {},
    userPricePerMillionUsd: Double? = null,
    onSaveSpendPrice: (Double?) -> Unit = {},
    onOpenModels: () -> Unit = {},
    onSendFeedback: () -> Unit = {},
    userPromptChat: com.kaiser.rivet.chat.ChatViewModel? = null,
) {
    val state by viewModel.listState.collectAsState()
    val subagentState by viewModel.subagentPoolState.collectAsState()
    val subagentError by viewModel.subagentPoolError.collectAsState()
    val gitHubState by viewModel.gitHubState.collectAsState()
    val context = LocalContext.current
    val browserMemory = remember(context) { BrowserMemorySettings(context) }
    var browserLimit by remember(browserMemory) { mutableStateOf(browserMemory.limit()) }
    var section by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    var agentFromMemory by rememberSaveable { mutableStateOf(false) }
    var selectedSkill by rememberSaveable { mutableStateOf<String?>(null) }
    val shownSkill = skillCatalog?.skills?.firstOrNull { it.name == selectedSkill }
    val back: () -> Unit = {
        when {
            shownSkill != null -> selectedSkill = null
            section == SettingsSection.PhoneAddOn -> section = SettingsSection.Phone
            section == SettingsSection.GitHubConnect -> if (!gitHubState.busy) section = SettingsSection.GitHub
            section == SettingsSection.GitHub -> section = SettingsSection.Providers
            section == SettingsSection.Updates || section == SettingsSection.Usage -> section = SettingsSection.About
            section == SettingsSection.Agent && agentFromMemory -> section = SettingsSection.Memory
            section == SettingsSection.EditMemory -> section = SettingsSection.Memory
            section != null -> section = null
            else -> onClose()
        }
    }
    BackHandler(enabled = section != null, onBack = back)
    LaunchedEffect(Unit) { onRefreshSkills() }
    LaunchedEffect(section) {
        if (section == SettingsSection.Skills) onRefreshSkills()
    }
    var deleteTarget by remember { mutableStateOf<ProviderConfig?>(null) }

    deleteTarget?.let { provider ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Remove ${provider.name}?",
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Default)) },
            text = { Text(stringResource(R.string.provider_delete_confirm),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default)) },
            confirmButton = { RivetOutlinedButton(onClick = {
                deleteTarget = null
                viewModel.delete(provider.id)
            }) { Text(stringResource(R.string.provider_delete)) } },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) {
                Text(stringResource(R.string.provider_cancel))
            } },
        )
    }
    val active = state.configs.firstOrNull { it.id == state.activeId }
    val saved = state.configs.filterNot { it.id == active?.id }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = RivetLayout.utilityMaxWidth).fillMaxSize()) {
            SettingsTopBar(
                section = section,
                title = if (section == SettingsSection.Skills) shownSkill?.name else null,
                onBack = back,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val pageProgress = entryProgress(section to shownSkill?.name, animate = true, duration = RivetMotion.PAGE_MS)
            Box(Modifier.weight(1f).fillMaxWidth().pageEntry(pageProgress,
                if (section == null) RivetMotion.pageBackShift else RivetMotion.pageShift)) {
                when (section) {
                    null -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        SectionList(
                            providerSummary = when {
                                state.loadError != null -> "Problem loading providers"
                                active == null -> "Not set"
                                else -> active.name
                            },
                            themeSummary = themeMode.name,
                            autonomySummary = autonomyDisplayName(autonomyMode),
                            subagentSummary = subagentSummary(subagentState, state.configs),
                            skillSummary = skillCountSummary(skillCatalog),
                            memorySummary = if (hasProject) "${memoryLines.size} saved" else "No project",
                            browserMemorySummary = browserLimit.label,
                            versionSummary = versionName,
                            onSelect = {
                                agentFromMemory = false
                                section = it
                            },
                            onSendFeedback = onSendFeedback,
                        )
                    }
                    SettingsSection.Providers -> ProviderDetail(
                        loadError = state.loadError,
                        headerNotice = state.headerNotice,
                        active = active,
                        saved = saved,
                        onSelect = { viewModel.setActive(it.id) },
                        onEdit = { id -> onEditProvider(id) },
                        onDelete = { provider -> deleteTarget = provider },
                        onNewProvider = onNewProvider,
                        setup = {
                            ProviderSetup(viewModel, onOpenModels, showActions = active == null,
                                onOpenUserPrompt = { section = SettingsSection.UserPrompt })
                        },
                        onOpenGitHub = { section = SettingsSection.GitHub },
                    )
                    SettingsSection.Appearance -> AppearanceDetail(
                        themeMode = themeMode,
                        themeSaving = themeSaving,
                        onThemeChange = onThemeChange,
                        appearanceError = appearanceError,
                    )
                    SettingsSection.Browser -> BrowserDetail(userPromptChat)
                    SettingsSection.BrowserMemory -> BrowserMemoryDetail(browserLimit) { limit ->
                        browserMemory.setLimit(limit)
                        browserLimit = limit
                    }
                    SettingsSection.Memory -> MemoryDetail(
                        lines = memoryLines,
                        hasProject = hasProject,
                        onEditMemory = { section = SettingsSection.EditMemory },
                        onForget = onForgetMemoryLine,
                        onOpenAgent = {
                            agentFromMemory = true
                            section = SettingsSection.Agent
                        },
                    )
                    SettingsSection.EditMemory -> MemoryEditor(memoryMarkdown) { text ->
                        onUpdateMemory(text)
                        section = SettingsSection.Memory
                    }
                    SettingsSection.Agent -> AgentDetail(
                        autonomyMode = autonomyMode,
                        autonomySaving = autonomySaving,
                        autonomyError = autonomyError,
                        onAutonomyChange = onAutonomyChange,
                        userPricePerMillionUsd = userPricePerMillionUsd,
                        onSaveSpendPrice = onSaveSpendPrice,
                        subagentSummary = subagentSummary(subagentState, state.configs),
                        onOpenSubagents = { section = SettingsSection.Subagents },
                    )
                    SettingsSection.UserPrompt -> {
                        val chat = userPromptChat
                        val state = chat?.uiState?.collectAsState()?.value
                        UserPromptSettings(
                            sessionId = state?.currentSessionId,
                            canApply = state?.currentSessionId?.let { chat?.canApplyUserPrompt(it) } == true,
                            loadForChat = { chat?.loadUserPrompt(it) },
                            applyToChat = { id, choice -> if (chat == null) "No open chat." else chat.applyUserPrompt(id, choice) },
                        )
                    }
                    SettingsSection.Phone -> PhoneAccessDetail(onOpenAddOn = { section = SettingsSection.PhoneAddOn })
                    SettingsSection.PhoneAddOn -> PhoneAddOnDetail()
                    SettingsSection.Credentials -> CredentialSettings()
                    SettingsSection.Subagents -> {
                        val catalogs by viewModel.workerModelCatalogs.collectAsState()
                        LaunchedEffect(state.configs) { viewModel.loadWorkerModelCatalogs(state.configs) }
                        SubagentsSettings(
                            state = subagentState,
                            configs = state.configs,
                            error = subagentError,
                            catalogs = catalogs,
                            onAllowAgentChoice = viewModel::setSubagentAllowAgentChoice,
                            onToggleModel = { viewModel.toggleSubagentModel(it, fromCatalog = true) },
                            onFixedModel = { viewModel.setFixedSubagentModel(it, fromCatalog = true) },
                        )
                    }
                    SettingsSection.GitHub -> GitHubDetail(
                        connected = gitHubState.connected,
                        gitAvailable = gitHubState.gitAvailable,
                        busy = gitHubState.busy,
                        error = gitHubState.error,
                        onConnect = { section = SettingsSection.GitHubConnect },
                        onDisconnect = viewModel::disconnectGitHub,
                    )
                    SettingsSection.GitHubConnect -> GitHubConnect(
                        state = gitHubState,
                        onConnect = viewModel::connectGitHub,
                        onConnected = { section = SettingsSection.GitHub },
                    )
                    SettingsSection.Plugins -> PluginSettings(
                        projectForChat = { userPromptChat?.pluginProject() },
                        onRevoked = { id, scope -> userPromptChat?.onPackRevoked(id, scope) },
                    )
                    SettingsSection.Skills -> SkillsSettings(
                        catalog = skillCatalog,
                        selectedName = selectedSkill,
                        onSelect = { selectedSkill = it },
                        onLoadFiles = onLoadSkillFiles,
                        onInstall = onInstallSkill,
                        workspaceId = userPromptChat?.uiState?.collectAsState()?.value?.projectIdentity,
                        onPreferenceChanged = onRefreshSkills,
                    )
                    SettingsSection.Usage -> DetailScroll {
                        Text(conversationUsage?.diagnostics() ?: "No usage has been reported for this conversation.")
                    }
                    SettingsSection.Updates -> DetailScroll { UpdatesSection(versionName) }
                    SettingsSection.About -> AboutDetail(
                        versionName = versionName,
                        onShowUsage = { section = SettingsSection.Usage },
                        onOpenUpdates = { section = SettingsSection.Updates },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsTopBar(section: SettingsSection?, title: String?, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_back), "Back")
        }
        Text(title ?: section?.title() ?: stringResource(R.string.settings),
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun SettingsSection.title(): String = when (this) {
    SettingsSection.Providers -> "Account & providers"
    SettingsSection.Appearance -> "Appearance"
    SettingsSection.Browser -> "Browser"
    SettingsSection.BrowserMemory -> "Browser memory"
    SettingsSection.Agent -> "Permissions & spending"
    SettingsSection.Phone -> "Phone access"
    SettingsSection.PhoneAddOn -> "Phone access add-on"
    SettingsSection.Subagents -> "Subagents"
    SettingsSection.Memory -> "Memory & compaction"
    SettingsSection.Credentials -> "Credentials"
    SettingsSection.GitHub -> "GitHub"
    SettingsSection.GitHubConnect -> "Connect GitHub"
    SettingsSection.EditMemory -> "Edit project memory"
    SettingsSection.Skills -> "Skills"
    SettingsSection.Plugins -> "Plugins"
    SettingsSection.Updates -> "Updates"
    SettingsSection.About -> "About"
    SettingsSection.Usage -> "Conversation usage"
    SettingsSection.UserPrompt -> "System prompt"
}

@Composable
private fun SectionList(
    providerSummary: String,
    themeSummary: String,
    autonomySummary: String,
    subagentSummary: String,
    skillSummary: String,
    memorySummary: String,
    browserMemorySummary: String,
    versionSummary: String,
    onSelect: (SettingsSection) -> Unit,
    onSendFeedback: () -> Unit,
) {
    UtilityColumns(
        modifier = Modifier.padding(RivetLayout.pageGutter),
        leading = {
            SettingsGroup {
                SectionListItem(R.drawable.ic_profile, SettingsSection.Providers.title(), providerSummary,
                    { onSelect(SettingsSection.Providers) }, true)
                SectionListItem(R.drawable.ic_tools, "Autonomy", autonomySummary,
                    { onSelect(SettingsSection.Agent) }, true)
                SectionListItem(R.drawable.ic_phone_access, SettingsSection.Phone.title(), "",
                    { onSelect(SettingsSection.Phone) }, true)
                SectionListItem(R.drawable.ic_tools, stringResource(R.string.user_prompt_title), "",
                    { onSelect(SettingsSection.UserPrompt) }, true)
                SectionListItem(R.drawable.ic_skills, SettingsSection.Skills.title(), skillSummary,
                    { onSelect(SettingsSection.Skills) }, true)
                SectionListItem(R.drawable.ic_tools, SettingsSection.Plugins.title(), "Local packs",
                    { onSelect(SettingsSection.Plugins) }, true)
                SectionListItem(R.drawable.ic_memory, SettingsSection.Memory.title(), memorySummary,
                    { onSelect(SettingsSection.Memory) }, false)
            }
        },
        trailing = {
            SettingsGroup {
                SectionListItem(R.drawable.ic_subagents, SettingsSection.Subagents.title(), subagentSummary,
                    { onSelect(SettingsSection.Subagents) }, true)
                SectionListItem(R.drawable.ic_profile, SettingsSection.Credentials.title(), "Offline demo",
                    { onSelect(SettingsSection.Credentials) }, true)
                SectionListItem(R.drawable.ic_appearance, SettingsSection.Appearance.title(), themeSummary,
                    { onSelect(SettingsSection.Appearance) }, true)
                SectionListItem(R.drawable.ic_browser, SettingsSection.Browser.title(), "Choose app",
                    { onSelect(SettingsSection.Browser) }, true)
                SectionListItem(R.drawable.ic_browser, SettingsSection.BrowserMemory.title(), browserMemorySummary,
                    { onSelect(SettingsSection.BrowserMemory) }, true)
                SectionListItem(R.drawable.ic_feedback, "Send feedback", "", onSendFeedback, true)
                SectionListItem(R.drawable.ic_info, SettingsSection.About.title(), versionSummary,
                    { onSelect(SettingsSection.About) }, false)
            }
        },
    )
}

@Composable
internal fun BrowserDetail(chat: com.kaiser.rivet.chat.ChatViewModel?) {
    if (chat == null) {
        Text("Open Settings from a chat to choose your browser.")
        return
    }
    val choice by chat.browserRouter.current.collectAsState()
    val activity = LocalContext.current.findActivity()
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun action(block: suspend () -> String?) {
        if (checking) return
        checking = true
        message = null
        scope.launch {
            try { message = block() }
            finally { checking = false }
        }
    }
    DetailScroll {
        Text(when (choice.backend) {
            BrowserBackend.BUILT_IN -> "Using the built-in browser"
            BrowserBackend.COMPANION -> "Using Rivet Browser"
            BrowserBackend.DISABLED -> "Browsing is off"
        }, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        Text("The built-in browser supports agent tools. Switching closes its live pages. Tabs and logins aren’t copied between apps.")
        Spacer(Modifier.height(12.dp))
        Text("Rivet Browser is a separate app for you to browse and sign in. The agent can’t see or control its pages. Rivet can only check app status.")
        Spacer(Modifier.height(16.dp))
        if (!choice.builtIn) {
            RivetOutlinedButton(onClick = { action { chat.chooseBrowser(BrowserBackend.BUILT_IN) } },
                enabled = !checking, modifier = Modifier.fillMaxWidth()) { Text("Use built-in browser") }
        }
        if (choice.backend != BrowserBackend.COMPANION) {
            RivetOutlinedButton(onClick = { action { chat.chooseBrowser(BrowserBackend.COMPANION) } },
                enabled = !checking, modifier = Modifier.fillMaxWidth()) { Text("Use Rivet Browser") }
        } else {
            RivetOutlinedButton(onClick = { action { chat.openCompanion(activity) } },
                enabled = !checking, modifier = Modifier.fillMaxWidth()) { Text("Open Rivet Browser") }
        }
        TextButton(onClick = { action { chat.browserRouter.checkStatus() } }, enabled = !checking) {
            Text("Check Rivet Browser")
        }
        if (checking) Text("Checking…") else message?.let { Text(it) }
    }
}

@Composable
internal fun BrowserMemoryDetail(selected: BrowserMemoryLimit, onSelect: (BrowserMemoryLimit) -> Unit) {
    DetailScroll {
        Text("Choose how much memory new browser sessions can use.", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        BrowserMemoryLimit.entries.forEach { limit ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(selected == limit, role = Role.RadioButton, onClick = { onSelect(limit) })
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(limit.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                RadioButton(selected = selected == limit, onClick = null)
            }
        }
    }
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), content = content)
}

@Composable
private fun SectionListItem(
    iconRes: Int,
    title: String,
    summary: String,
    onClick: () -> Unit,
    showDivider: Boolean,
) {
    UtilityRow(iconRes, title, summary, divider = showDivider, onClick = onClick)
}

@Composable
private fun MemoryDetail(
    lines: List<String>,
    hasProject: Boolean,
    onEditMemory: () -> Unit,
    onForget: (Int) -> Unit,
    onOpenAgent: () -> Unit,
) {
    DetailScroll {
        UtilityColumns(
            leading = {
                val status = when {
                    !hasProject -> "Open a project to view its memory."
                    lines.isEmpty() -> "No facts saved"
                    else -> "${lines.size} saved"
                }
                UtilityLead(R.drawable.ic_memory, "Project memory", status)
            },
            trailing = {
                Spacer(Modifier.height(16.dp))
                SectionListItem(R.drawable.ic_processes, "Permissions & spending", "", onOpenAgent, true)
                UtilityFold(R.drawable.ic_memory, "How memory works") {
                    Text("Stored in .rivet/memory.md and covered by project checkpoints. AGENTS.md takes priority when they disagree.")
                    Text("Rivet saves durable facts here when it learns something worth keeping.")
                }
                UtilityFold(R.drawable.ic_models, "How compaction works") {
                    Text("Rivet compacts older conversation history to make room in the model's context.")
                }
                Spacer(Modifier.height(12.dp))
                if (hasProject) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RivetOutlinedButton(onClick = onEditMemory) {
                            Text(if (lines.isEmpty()) "Write memory" else "Edit")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    lines.forEachIndexed { index, line ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(displaySafeText(line), modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { onForget(index) }) { Text("Forget") }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun MemoryEditor(markdown: String, onSave: (String) -> Unit) {
    var draft by remember(markdown) { mutableStateOf(markdown) }
    DetailScroll {
        Text("One durable fact per line. No secrets, transcripts, or task progress.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
        RivetOutlinedButton(onClick = { onSave(draft) }) { Text("Save") }
    }
}

@Composable
private fun GitHubConnect(state: GitHubUiState, onConnect: (String) -> Unit, onConnected: () -> Unit) {
    var token by remember { mutableStateOf("") }
    LaunchedEffect(state.connected) {
        if (state.connected) onConnected()
    }
    DetailScroll {
        Text("Paste a personal access token. Prefer a fine-grained token limited to the repositories you push to. Rivet stores it encrypted on this device and never puts it in chat, a command, or the command environment.",
            style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            singleLine = true,
            enabled = !state.busy,
            visualTransformation = PasswordVisualTransformation(),
            label = { Text("Token") },
            modifier = Modifier.fillMaxWidth(),
        )
        state.error?.let {
            Text(displaySafeText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { onConnect(token) }, enabled = token.isNotBlank() && !state.busy) {
            Text(if (state.busy) "Connecting…" else "Connect")
        }
    }
}

@Composable
private fun GitHubDetail(
    connected: Boolean,
    gitAvailable: Boolean,
    busy: Boolean,
    error: String?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    DetailScroll {
        Text("GitHub", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            when {
                !gitAvailable ->
                    "Git is not available in this build, so GitHub pushes cannot run here."
                connected ->
                    "Connected. Agent-run git pushes use the token kept in Android Keystore."
                else ->
                    "Not connected. Public clones and local Git work normally. Connect a token to push to GitHub."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        if (connected) {
            RivetOutlinedButton(onClick = onDisconnect, enabled = !busy) {
                Text(if (busy) "Disconnecting…" else "Disconnect")
            }
        } else if (gitAvailable) {
            RivetOutlinedButton(onClick = onConnect, enabled = !busy) { Text("Connect") }
        }
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(displaySafeText(it), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(16.dp))
        if (gitAvailable) {
            Text("Use a fine-grained token scoped to the repositories you push to. Rivet keeps it encrypted on this device and never sends it to the model, a command, or the command environment.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text("This build has no Git binary, so there is nothing to connect until an update ships it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Level 2 chrome: a scrolling column sized to the sheet's remaining height. */
@Composable
internal fun DetailScroll(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneAccessDetail(onOpenAddOn: () -> Unit) {
    val advanced: @Composable ColumnScope.() -> Unit = {
        UtilityFold(R.drawable.ic_settings, "Advanced", "Phone access add-on") {
            SectionListItem(R.drawable.ic_phone_access, "Phone access add-on", "Not installed", onOpenAddOn, false)
        }
    }
    DetailScroll {
        UtilityColumns(
            leading = {
                SectionHeading("Share to Rivet", icon = R.drawable.ic_phone_access)
                Text("Choose Rivet in the Android share sheet to bring in text, photos, or files.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                UtilityFold(R.drawable.ic_expand, "Screen capture", "Asks before each capture") {
                    Text("Rivet asks before each capture. After you allow it, tap Capture now in the notification.")
                }
            },
            trailing = {
                GrantedFoldersSettings()
                TermuxSettings()
            },
            belowLeadingOnWide = advanced,
        )
    }
}

@Composable
private fun PhoneAddOnDetail() {
    DetailScroll {
        UtilityLead(R.drawable.ic_phone_access, "Phone access add-on", "Not installed")
        UtilityFold(R.drawable.ic_info, "What the add-on can do") {
            Text("The separate add-on would let Rivet read notifications and read or tap in other apps with your permission.")
        }
        UtilityFold(R.drawable.ic_settings, "Allow restricted settings") {
            Text("On Android 13 and later, if Android blocks a setting, open Settings, Apps, the add-on, then More and Allow restricted settings. Grant access only if you trust the add-on.")
        }
        UtilityFold(R.drawable.ic_info, "Google Play Protect") {
            Text("Google Play Protect may scan, warn about, or block apps installed outside Google Play. Keep Play Protect on and review any warning.")
        }
    }
}

@Composable
private fun GrantedFoldersSettings() {
    val context = LocalContext.current
    val owner = LocalView.current.findViewTreeLifecycleOwner()
    val registry = remember(context) { AndroidGrantedFolders(context) }
    val scope = rememberCoroutineScope()
    var folders by remember { mutableStateOf<List<FolderGrant>>(emptyList()) }
    var feedback by remember { mutableStateOf<String?>(null) }
    suspend fun update(error: String, action: suspend () -> Unit = {}) {
        try {
            action()
            folders = registry.list()
            feedback = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            feedback = error
        }
    }

    LaunchedEffect(registry) { update("Couldn't read folder access.") }
    DisposableEffect(owner, registry) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { update("Couldn't read folder access.") }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data
        if (result.resultCode == Activity.RESULT_OK && data != null && uri != null) {
            scope.launch { update("Couldn't keep access to that folder. Choose it again.") { registry.add(uri, data.flags) } }
        }
    }
    UtilityFold(R.drawable.ic_folder, "Granted folders",
        if (folders.isEmpty()) "No folders added" else "${folders.size} added") {
        if (folders.isEmpty()) Text("No folders added.", style = MaterialTheme.typography.bodyMedium)
        folders.forEach { grant ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(grantDisplayPath(grant.treeUri, grant.label),
                        style = MaterialTheme.typography.bodyMedium)
                    Text(grant.toolPath, style = MaterialTheme.typography.bodySmall)
                    Text(when {
                        grant.revoked -> "Revoked — add the folder again to restore access"
                        grant.write -> "Read and write"
                        else -> "Read-only"
                    }, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = {
                    scope.launch { update("Couldn't remove that folder.") { registry.remove(grant.id) } }
                }) { Text("Remove") }
            }
        }
        TextButton(onClick = {
            try { picker.launch(AndroidGrantedFolders.pickerIntent()) }
            catch (_: Exception) { feedback = "Couldn't open the folder picker." }
        }) { Text("Add folder") }
        Text("Some system folders can't be shared directly — pick or create a subfolder instead.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    feedback?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun TermuxSettings() {
    val context = LocalContext.current
    val owner = LocalView.current.findViewTreeLifecycleOwner()
    val bridge = remember(context) { TermuxBridge(context) }
    val scope = rememberCoroutineScope()
    var installed by remember(bridge) { mutableStateOf(bridge.installed()) }
    var testing by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf<String?>(null) }
    DisposableEffect(owner, bridge) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) installed = bridge.installed()
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    UtilityFold(R.drawable.ic_processes, "Termux bridge", if (installed) "Installed" else "Not installed") {
        Text(TermuxCommand.SETUP, style = MaterialTheme.typography.bodyMedium)
        Text("To share an existing folder with this conversation, use Projects → Move this chat. Choose the project subfolder on device storage or in the Termux picker. " +
            "This changes the chat’s folder, not its files. Test bridge checks the service, not shared files.",
            style = MaterialTheme.typography.bodyMedium)
        TextButton(enabled = installed && !testing, onClick = {
            testing = true
            output = null
            scope.launch {
                try { output = bridge.test() } catch (e: CancellationException) { throw e }
                catch (_: Exception) { output = "Couldn't start the Termux bridge. Try again while Rivet is open." }
                finally { testing = false }
            }
        }) { Text(if (testing) "Testing…" else "Test bridge") }
    }
    output?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun ProviderDetail(
    loadError: String?,
    headerNotice: String?,
    active: ProviderConfig?,
    saved: List<ProviderConfig>,
    onSelect: (ProviderConfig) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (ProviderConfig) -> Unit,
    onNewProvider: (ProviderType) -> Unit,
    setup: @Composable () -> Unit,
    onOpenGitHub: () -> Unit,
) {
    val headingColor = MaterialTheme.colorScheme.onSurfaceVariant
    val presets = listOf(
        ProviderType.OpenAiCompatible,
        ProviderType.OpenAi,
        ProviderType.Anthropic,
        ProviderType.Gemini,
        ProviderType.OpenRouter,
        ProviderType.ChatGptPlan,
    )
    LazyColumn(Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        
        loadError?.let { message ->
            item { Text(displaySafeText(message), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 8.dp)) }
        }
        headerNotice?.let { message ->
            // App copy today (a count of dropped custom headers), escaped for the same
            // reason as the error rows above: it is a stored string this screen prints.
            item { Text(displaySafeText(message), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 8.dp)) }
        }
        item {
            UtilityLead(R.drawable.ic_profile, active?.name ?: "Connect a provider",
                active?.model?.takeIf { it.isNotBlank() }) {
                if (active?.type == ProviderType.Local) {
                    Text("Managed in Models", style = MaterialTheme.typography.bodySmall)
                } else if (active != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onEdit(active.id) }) { Text("Edit connection") }
                        TextButton(onClick = { onDelete(active) }) { Text("Remove provider") }
                    }
                }
            }
        }
        item(key = "provider-setup") { setup() }
        item { SectionListItem(R.drawable.ic_files, "GitHub", "", onOpenGitHub, true) }
        if (saved.isNotEmpty()) {
            item { SectionHeading("Other saved providers", Modifier.padding(top = 16.dp, bottom = 4.dp), color = headingColor) }
            items(saved, key = { it.id }) { provider ->
                ProviderRow(provider, isActive = false,
                    onSelect = { onSelect(provider) },
                    onEdit = { onEdit(provider.id) },
                    onDelete = { onDelete(provider) })
            }
        }
        item {
            SectionHeading("Add a provider", Modifier.padding(top = 24.dp, bottom = 8.dp), color = headingColor)
        }
        items(presets, key = { it.name }) { type ->
            UtilityRow(R.drawable.ic_profile, typeDisplayName(type), onClick = { onNewProvider(type) })
        }
    }
}

@Composable
private fun AppearanceDetail(
    themeMode: RivetThemeMode,
    themeSaving: Boolean,
    onThemeChange: (RivetThemeMode) -> Unit,
    appearanceError: String?,
) {
    DetailScroll {
        
        UtilityColumns(
            leading = { UtilityLead(R.drawable.ic_appearance, "Theme", themeMode.name) },
            trailing = {
                RivetThemeMode.entries.forEach { mode ->
                    ThemeRow(mode, themeMode == mode, enabled = !themeSaving) { onThemeChange(mode) }
                }
            },
        )
        appearanceError?.let { error ->
            Text(displaySafeText(error), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 16.dp))
        }
    }
}

@Composable
private fun ThemeRow(mode: RivetThemeMode, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UtilityGlyph(themeIcon(mode))
        Text(mode.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
    HorizontalDivider(Modifier.padding(start = 52.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

// The app ships its own icon drawables (no material-icons dependency); ic_visibility is
// the sun stand-in and ic_visibility_off the moon, both simple line glyphs.
@DrawableRes
private fun themeIcon(mode: RivetThemeMode): Int = when (mode) {
    RivetThemeMode.Light -> R.drawable.ic_visibility
    RivetThemeMode.Dark -> R.drawable.ic_visibility_off
    RivetThemeMode.System -> R.drawable.ic_settings
}

@Composable
private fun AgentDetail(
    autonomyMode: AutonomyMode,
    autonomySaving: Boolean,
    autonomyError: String?,
    onAutonomyChange: (AutonomyMode) -> Unit,
    userPricePerMillionUsd: Double?,
    onSaveSpendPrice: (Double?) -> Unit,
    subagentSummary: String,
    onOpenSubagents: () -> Unit,
) {
    var price by remember(userPricePerMillionUsd) {
        mutableStateOf(userPricePerMillionUsd?.toString().orEmpty())
    }
    DetailScroll {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onOpenSubagents),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Subagents · $subagentSummary", Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge)
            Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))

        listOf(
            AutonomyMode.Ask to "Ask before changes and commands.",
            AutonomyMode.BasicYolo to "Routine changes can run automatically. Rivet still asks for higher-risk actions.",
            AutonomyMode.Yolo to "Rivet can use its allowed tools without approval prompts.",
        ).forEachIndexed { index, (mode, detail) ->
            val isLast = index == 2
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .selectable(
                        selected = mode == autonomyMode,
                        enabled = !autonomySaving,
                        role = Role.RadioButton,
                        onClick = {
                            onAutonomyChange(mode)
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = mode == autonomyMode, onClick = null, enabled = !autonomySaving)
                Column(Modifier.weight(1f).padding(vertical = 6.dp, horizontal = 12.dp)) {
                    Text(autonomyDisplayName(mode), style = MaterialTheme.typography.bodyLarge)
                    Text(detail, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!isLast) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    modifier = Modifier.padding(horizontal = 68.dp)
                )
            }
        }
        
        autonomyError?.let { Text(displaySafeText(it), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }

        Spacer(Modifier.height(22.dp))
        UtilityFold(R.drawable.ic_memory, "Pricing estimate") {
            OutlinedTextField(value = price, onValueChange = { price = it },
                label = { Text("Fallback input price per million tokens (USD)") }, singleLine = true,
                supportingText = { Text("Without a listed price, output is estimated at twice this rate.") },
                modifier = Modifier.fillMaxWidth())
            val validPrice = price.isBlank() || price.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true
            TextButton(enabled = validPrice, onClick = { onSaveSpendPrice(price.toDoubleOrNull()) }) {
                Text("Save price")
            }
        }
    }
}

private fun autonomyDisplayName(mode: AutonomyMode): String = when (mode) {
    AutonomyMode.Ask -> "Ask"
    AutonomyMode.BasicYolo -> "Basic YOLO"
    AutonomyMode.Yolo -> "YOLO"
}

@Composable
private fun AboutDetail(versionName: String, onShowUsage: () -> Unit, onOpenUpdates: () -> Unit) {
    DetailScroll {
        UtilityColumns(
            leading = {
                UtilityLead(R.drawable.ic_info, "Rivet", stringResource(R.string.provider_hint_version, versionName))
                Spacer(Modifier.height(16.dp))
                SectionHeading(stringResource(R.string.support_heading), icon = R.drawable.ic_feedback)
                SupportSection()
            },
            trailing = {
                SectionListItem(R.drawable.ic_history, "Updates", "", onOpenUpdates, true)
                SectionListItem(R.drawable.ic_models, "Conversation usage", "", onShowUsage, false)
            },
        )
    }
}

@Composable
internal fun SectionHeading(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    icon: Int? = null,
) {
    Row(modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        icon?.let { UtilityGlyph(it) }
        Text(text, style = MaterialTheme.typography.titleMedium, color = color)
    }
}

@Composable
private fun ProviderRow(
    provider: ProviderConfig,
    isActive: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column {
        Row(
            Modifier.fillMaxWidth()
                .then(if (isActive) Modifier else Modifier.clickable(onClick = onSelect))
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = isActive, onClick = if (isActive) null else onSelect)
            Column(Modifier.weight(1f).padding(start = 4.dp, end = 4.dp)) {
                Text(provider.name, style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface)
                val providerDetail = if (provider.type == ProviderType.Local) {
                    "${typeDisplayName(provider.type)} · installed model"
                } else {
                    "${typeDisplayName(provider.type)} · ${provider.model}"
                }
                Text(providerDetail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (provider.type == ProviderType.Local) {
                    Text("Managed in Models", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (provider.type != ProviderType.Local) {
                IconButton(onClick = onEdit) {
                    Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.provider_edit_action),
                        tint = MaterialTheme.colorScheme.onBackground)
                }
                IconButton(onClick = onDelete) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.provider_delete_action),
                        tint = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    }
}

@Composable
fun typeDisplayName(type: ProviderType): String = when (type) {
    ProviderType.OpenAiCompatible -> stringResource(R.string.type_openai_compatible)
    ProviderType.OpenAi -> stringResource(R.string.type_openai)
    ProviderType.Anthropic -> stringResource(R.string.type_anthropic)
    ProviderType.Gemini -> stringResource(R.string.type_gemini)
    ProviderType.OpenRouter -> stringResource(R.string.type_openrouter)
    ProviderType.ChatGptPlan -> stringResource(R.string.type_chatgpt_plan)
    ProviderType.Local -> stringResource(R.string.type_local)
}
