package com.kaiser.rivet.ui.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import com.kaiser.rivet.chat.ContextMeterReading
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.kaiser.rivet.chat.ComposerEnter
import com.kaiser.rivet.chat.composerEnter
import com.kaiser.rivet.ui.dismissOnEscape
import com.kaiser.rivet.ui.utilityClick
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.kaiser.rivet.ui.panelEntry
import com.kaiser.rivet.ui.rivetMotionSpec
import androidx.compose.ui.draw.clipToBounds
import com.kaiser.rivet.ui.starter.HomeStarters
import android.content.ClipData
import android.content.Context
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.StrokeCap
import com.kaiser.rivet.ui.RivetMotion
import com.kaiser.rivet.ui.ProtectedControls
import com.kaiser.rivet.ui.entryProgress
import com.kaiser.rivet.ui.messageEntry
import com.kaiser.rivet.ui.motionDisabled
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.workspace.ExternalDeleteUndo
import com.kaiser.rivet.workspace.FilePreviewResult
import com.kaiser.rivet.subagent.SubagentScheduler
import com.kaiser.rivet.subagent.WorkerRecord
import com.kaiser.rivet.chat.UnsupportedReasoningNotice
import com.kaiser.rivet.chat.commandBusyReason
import com.kaiser.rivet.chat.compactRowEnabled
import com.kaiser.rivet.chat.compactionSuggestion
import com.kaiser.rivet.provider.providerTrafficLimit
import com.kaiser.rivet.chat.ComposerAttachment
import com.kaiser.rivet.chat.SharedDraft
import com.kaiser.rivet.chat.draftFor
import com.kaiser.rivet.chat.draftToSend
import com.kaiser.rivet.chat.liveStatusLabel
import com.kaiser.rivet.chat.activeToolOperations
import com.kaiser.rivet.chat.withDraft
import com.kaiser.rivet.chat.liveStatusLine
import com.kaiser.rivet.chat.selectSessionModel
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.agent.SpendAccounting
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.plugin.PackChoice
import com.kaiser.rivet.agent.PresentedFile
import com.kaiser.rivet.agent.SlashCommands
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.offeredReasoning
import com.kaiser.rivet.ui.provider.labelRes
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.userDisplay
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.CompactionNotice
import com.kaiser.rivet.agent.AgentConversationItem
import com.kaiser.rivet.agent.AgentActivityGroup
import com.kaiser.rivet.agent.AgentActivityOperation
import com.kaiser.rivet.agent.ActivityOutcome
import com.kaiser.rivet.agent.AgentActivityProjection
import com.kaiser.rivet.agent.AgentToolLifecycleStage
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.chat.transcriptKey
import com.kaiser.rivet.chat.ChatErrorAction
import com.kaiser.rivet.alarm.alarmBubble
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProjectBindingState
import com.kaiser.rivet.chat.PROJECT_ACCESS_LOST_MESSAGE
import com.kaiser.rivet.chat.projectBindingState
import com.kaiser.rivet.ui.FoldReveal
import com.kaiser.rivet.ui.foldOutcomeProgress
import com.kaiser.rivet.ui.foldChevronRotation
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(chatViewModel: ChatViewModel, providersViewModel: ProvidersViewModel,
               onOpenSettings: () -> Unit, onOpenSidebar: () -> Unit,
               onOpenProjects: () -> Unit,
               onSendFeedback: () -> Unit = {}, onAutonomyChange: (AutonomyMode) -> Unit = {},
               autonomyMode: AutonomyMode = AutonomyMode.Ask,
               onOpenWorker: ((String) -> Unit)? = null,
               onOpenChess: () -> Unit = {}) {
    val state by chatViewModel.uiState.collectAsState()
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    DisposableEffect(lifecycle, chatViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) chatViewModel.refreshAlarmExactPrompt()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(chatViewModel, state.currentSessionId) { chatViewModel.refreshAlarmExactPrompt() }
    // The preview pane can retain its content slot across mode changes.
    val liveAutonomy by rememberUpdatedState(autonomyMode)
    var currentStateOpen by remember(state.currentSessionId, state.currentSessionWorkspaceId, state.projectIdentity) {
        mutableStateOf(false)
    }
    var usageOpen by remember(state.currentSessionId) { mutableStateOf(false) }
    if (currentStateOpen) {
        val snapshot = state.currentSessionId?.let { chatViewModel.observedCurrentState(it, state.currentSessionWorkspaceId) }
        CurrentChatStateDialog(snapshot,
            openUsage = { currentStateOpen = false; usageOpen = true },
            close = { currentStateOpen = false })
    }
    val workers by chatViewModel.subagents.collectAsState()
    val storageAdvisory by chatViewModel.storageAdvisory.collectAsState()
    val pickerSkills by chatViewModel.pickerSkills.collectAsState()
    val packs by chatViewModel.packChoices.collectAsState()
    val armed by chatViewModel.armedPack.collectAsState()
    val providers by providersViewModel.listState.collectAsState()
    val chatModel = selectSessionModel(state.modelSelection, providers.activeId, providers.configs)
    val projectBinding = projectBindingState(state.currentSessionId, state.currentSessionWorkspaceId,
        state.projectIdentity, state.projectLoading)
    LaunchedEffect(state.ready, state.currentSessionId, state.projectIdentity, state.projectLoading, chatModel?.id) {
        if (chatModel != null) chatViewModel.openPendingStarter()
    }
    var modelPicker by remember { mutableStateOf<ChatModelPicker?>(null) }
    val context = LocalContext.current
    var confirmUndo by remember { mutableStateOf(false) }
    var confirmExternalUndo by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf<String?>(null) }
    if (confirmExternalUndo) {
        AlertDialog(onDismissRequest = { confirmExternalUndo = false },
            title = { Text("Undo the delete?", style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Default)) },
            text = { Text("Rivet will put the deleted file back where it was. If something newer is there now, Undo stops before overwriting it.",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default)) },
            confirmButton = { RivetOutlinedButton(onClick = {
                confirmExternalUndo = false; chatViewModel.undoExternalDelete()
            }) { Text("Undo delete") } },
            dismissButton = { TextButton(onClick = { confirmExternalUndo = false }) { Text("Cancel") } })
    }
    if (confirmUndo) {
        AlertDialog(onDismissRequest = { confirmUndo = false },
            title = { Text("Undo Rivet's last changes?", style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Default)) },
            text = { Text("Rivet will restore the files it changed. If the project changed afterward, Undo will stop before overwriting newer work.",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default)) },
            confirmButton = { RivetOutlinedButton(onClick = {
                confirmUndo = false; chatViewModel.undoLastTurn()
            }) { Text("Undo changes") } },
            dismissButton = { TextButton(onClick = { confirmUndo = false }) { Text("Cancel") } })
    }
    confirmDiscard?.let { identity ->
        AlertDialog(onDismissRequest = { confirmDiscard = null },
            title = { Text("Discard Rivet's pending changes?",
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Default)) },
            text = { Text("Rivet will permanently abandon the unsaved runtime copy and reload the current project. Files already in your project will not be changed.",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default)) },
            confirmButton = { RivetOutlinedButton(onClick = {
                confirmDiscard = null
                chatViewModel.discardProjectChanges(identity)
            }) { Text("Discard pending changes") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = null }) { Text("Cancel") } })
    }
    val activeProvider = chatModel
    val contextReading = activeProvider?.let { config -> state.contextMeter?.takeIf { it.matches(config) } }
    // The preview can retain its content slot after the route or meter changes.
    val liveChatModel by rememberUpdatedState(chatModel)
    val liveContextReading by rememberUpdatedState(contextReading)
    val cacheStream = remember(chatViewModel, state.currentSessionId) { chatViewModel.cacheDisplay(state.currentSessionId) }
    val cache by key(state.currentSessionId) {
        cacheStream.collectAsState(initial = com.kaiser.rivet.storage.ChatCacheDisplay(null))
    }
    if (usageOpen) {
        val usageStream = remember(chatViewModel, state.currentSessionId) { chatViewModel.chatUsage(state.currentSessionId) }
        val history by usageStream.collectAsState(initial = null)
        ChatUsageDialog(
            usageDetails(contextReading, history),
            onOpenState = { usageOpen = false; currentStateOpen = true },
            onClose = { usageOpen = false },
        )
    }
    LaunchedEffect(activeProvider, state.currentSessionId, state.ready, state.projectLoading, state.streaming) {
        if (activeProvider != null) chatViewModel.refreshContextMeter(activeProvider)
    }
    val isChatGptPlanActive = activeProvider?.type == ProviderType.ChatGptPlan
    val warning = state.error.orEmpty()
    var usageLimitDialogVisible by remember(state.currentSessionId, activeProvider?.id, warning) { mutableStateOf(true) }
    if (usageLimitDialogVisible && isChatGptPlanActive && warning.startsWith(ProviderError.UsageLimit.TITLE)) {
        AlertDialog(
            onDismissRequest = { usageLimitDialogVisible = false },
            title = { Text(stringResource(R.string.chatgpt_usage_limit_title),
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Default)) },
            text = { Text(warning,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Default)) },
            confirmButton = {
                RivetOutlinedButton(onClick = {
                    usageLimitDialogVisible = false
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/settings/usage"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    } catch (_: Exception) { }
                }) { Text(stringResource(R.string.manage_usage)) }
            },
            dismissButton = {
                TextButton(onClick = { usageLimitDialogVisible = false }) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }

    modelPicker?.let { picker ->
        LaunchedEffect(state.currentSessionId, picker) {
            if (state.currentSessionId != picker.sessionId) modelPicker = null
        }
        ProtectedControls {
            ModelSheet(
                providersViewModel = providersViewModel,
                activeId = chatModel?.id,
                activeModel = chatModel?.model,
                onModelSelected = { selection ->
                    if (chatViewModel.uiState.value.currentSessionId == picker.sessionId) {
                        chatViewModel.setSessionModel(picker.sessionId, selection)
                        providersViewModel.setActive(selection.providerId)
                    }
                },
                onDismiss = { modelPicker = null },
                onManageProviders = {
                    modelPicker = null
                    onOpenSettings()
                },
            )
        }
    }

    val canStartChat = state.ready && !state.projectLoading &&
        !state.undoing && !state.recoveringProjectChanges

    val preview = remember(state.currentSessionId, state.currentSessionWorkspaceId, state.projectIdentity) { PreviewTabs() }
    val linkDoor = if (projectBinding == ProjectBindingState.Matched) {
        remember(preview, state.streaming, state.undoing, state.lastTurnFiles, state.runCheckpoints) {
            val identity = state.currentSessionWorkspaceId
            val session = state.currentSessionId
            AssistantFileLinks(
                identity = identity,
                resolve = { paths -> chatViewModel.existingProjectFiles(paths, identity) },
                load = { path, displayEdge, bounds ->
                    chatViewModel.previewProjectFile(path, identity, bounds, displayEdge)
                },
                open = { path ->
                    val exists = path in chatViewModel.existingProjectFiles(setOf(path), identity)
                    if (exists && chatViewModel.uiState.value.currentSessionId == session) {
                        preview.open(path)
                        true
                    } else false
                },
            )
        }
    } else null
    val openChatImage = remember(preview) { preview::open }
    ChatWithPreview(preview, load = { path ->
        if (isAppChatImagePath(path)) loadAppChatImage(context, path)
        else chatViewModel.previewProjectFile(path, state.currentSessionWorkspaceId)
    }) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            val lane = conversationWidth(maxWidth.value).dp
            val starterRoom = (maxHeight * .48f).coerceAtMost(215.dp)
            Column(Modifier.width(lane).fillMaxHeight().align(Alignment.TopCenter)) {
                ChatHeader(
                    title = state.currentSessionTitle ?: state.projectName ?: "Rivet",
                    autonomyMode = liveAutonomy,
                    canStartChat = canStartChat,
                    onOpenSidebar = onOpenSidebar,
                    onNewChat = chatViewModel::newSession,
                )

                state.backgroundApproval?.let { approval ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(displaySafeText("${approval.sessionTitle ?: "Another conversation"} needs approval."),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium)
                        approval.sessionId?.let { id ->
                            TextButton(onClick = { chatViewModel.resumeSession(id) }) { Text("Open conversation") }
                        }
                    }
                }

                val setupNotice = when {
                    state.projectLoading -> "Opening your project…"
                    projectBinding == ProjectBindingState.AccessLost -> PROJECT_ACCESS_LOST_MESSAGE
                    state.projectError != null -> state.projectError
                    providers.configs.isEmpty() -> "Connect a model in Settings to start."
                    else -> null
                }
                val emptyConversation = state.messages.isEmpty() && !state.streaming && state.error == null &&
                    state.notice == null && !state.interruptedTurn && state.goalLine == null
                // Suggestions and the conversation take only space left by the editor and the IME.
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    if (emptyConversation) {
                        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                            Text(setupNotice ?: "What do you want to work on?",
                                modifier = Modifier.padding(horizontal = 24.dp),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center)
                        }
                    } else {
                        setupNotice?.let {
                            Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val visibleState = if (projectBinding == ProjectBindingState.AccessLost &&
                            state.error == PROJECT_ACCESS_LOST_MESSAGE) state.copy(error = null, errorAction = null) else state
                        CompositionLocalProvider(
                            LocalAssistantFileLinks provides linkDoor,
                            LocalOpenChatImage provides openChatImage,
                            LocalOpenTranscriptWorker provides onOpenWorker,
                        ) {
                            key(state.currentSessionId) {
                                MessageList(visibleState, chatViewModel::clearError, onOpenSettings, chatViewModel::retryProjectChanges,
                                    onReviewFolder = onOpenProjects,
                                    onDiscardProjectChanges = { confirmDiscard = state.projectIdentity },
                                    onRetryInterruptedTurn = chatViewModel::retryInterruptedTurn,
                                    onDismissInterruptedTurn = chatViewModel::dismissInterruptedTurn,
                                    onRetryTurn = { chatViewModel.retryVisibleFailure(visibleState) },
                                    onDiscardAlarm = { chatViewModel.discardAlarm(visibleState) },
                                    onChooseReasoning = chatViewModel::chooseReasoningLevel,
                                    onOpenPreview = preview::open,
                                    onLoadOlder = chatViewModel::loadOlderMessages,
                                    missingFiles = preview.missing,
                                    browser = chatViewModel.browser,
                                    workers = workers,
                                    modifier = Modifier.weight(1f).align(Alignment.CenterHorizontally))
                            }
                        }
                    }
                    if (emptyConversation) HomeStarters(chatViewModel, canStartChat, state.starterError,
                        modifier = Modifier.heightIn(max = starterRoom).verticalScroll(rememberScrollState()))
                }
                if (state.undoCheckpointId != null || state.undoing) {
                    ChangeSummary(state, onUndo = { confirmUndo = true },
                        onDismissUndo = chatViewModel::dismissUndoBar,
                        onOpenPreview = preview::open, missingFiles = preview.missing,
                        modifier = Modifier.fillMaxWidth())
                }
                state.pendingApproval?.let { approval ->
                    ApprovalCard(approval, chatViewModel::approve, chatViewModel::deny, chatViewModel::stopForApproval)
                }
                state.externalUndo?.let { undo ->
                    ExternalUndoSummary(undo, undoing = state.undoing,
                        onUndo = { confirmExternalUndo = true },
                        onDismiss = chatViewModel::dismissExternalUndo,
                        modifier = Modifier.fillMaxWidth())
                }
                val modelSelector: (@Composable () -> Unit)? =
                    if (providers.configs.isNotEmpty()) {
                        {
                            ProtectedControls {
                                ModelSelector(liveChatModel, enabled = state.ready) {
                                    modelPicker = ChatModelPicker(state.currentSessionId)
                                }
                            }
                        }
                    } else null
                val sharedContent by chatViewModel.sharedContent.collectAsState()
                val composerAttachments by chatViewModel.composerAttachments.collectAsState()
                key(chatViewModel, state.currentSessionId) {
                    val spend = SpendAccounting.footerText(state.spendLabel) ?: state.spendEstimate
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            if (spend != null) Text(spend,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        ChatCacheHitBar(cache.session?.percent, cache.session?.recordedOnly == true,
                            onClick = { usageOpen = true }, lastTurnPercent = cache.lastTurnPercent)
                    }
                }
                val runningWorkers = workers.count { it.state == RunPhase.Running }
                if (runningWorkers > SubagentScheduler.RECOMMENDED_RUNNING ||
                    (!state.streaming && runningWorkers > 0)) {
                    Text("$runningWorkers workers still running. Open a worker to see its progress or stop it.",
                        Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
                if (state.alarmExactPrompt) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Exact alarms aren't allowed. Android may run this alarm late.",
                            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            try {
                                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.fromParts("package", context.packageName, null)))
                            } catch (_: Exception) { }
                        }) { Text("Allow exact alarms") }
                    }
                }
                if (state.batteryAsk) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Android may pause background work.", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            try { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                            catch (_: Exception) { }
                            chatViewModel.dismissBatteryAsk()
                        }) { Text("Battery settings") }
                        TextButton(onClick = chatViewModel::dismissBatteryAsk) { Text("Dismiss") }
                    }
                }
                storageAdvisory?.let {
                    Text(it, Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
                if (state.queuedMessageCount > 0) {
                    Surface(Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text("Queued · ${state.queuedMessageCount}",
                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                val goal = goalForBar(state.goal, state.projectLoading, state.currentSessionWorkspaceId)
                if (goal != null) {
                    val goalKey = goal.editKey()
                    GoalBar(goal, ready = state.ready && !state.projectLoading,
                        attachOffer = state.goalAttachOffer,
                        onPause = { chatViewModel.pauseGoal(goalKey) },
                        onResume = { chatViewModel.resumeGoal(goalKey) },
                        onEdit = { chatViewModel.editGoal(goalKey, it) },
                        onClear = { chatViewModel.clearGoal(goalKey) },
                        onAttach = { chatViewModel.attachGoalToProject(goalKey, state.currentSessionWorkspaceId) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                }
                state.attachmentRefusal?.let { refusal ->
                    AttachmentRefusalRow(refusal, chatViewModel::dismissAttachmentRefusal,
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp))
                }
                val attachmentDraft = composerAttachments[state.currentSessionId].orEmpty()
                val shared = sharedContent[state.currentSessionId]
                // Chat only is an explicit choice; a bound project chat keeps its history and tools by default.
                var attachmentScope by remember(state.currentSessionId, state.currentSessionWorkspaceId) {
                    mutableStateOf<Boolean?>(null)
                }
                val useProjectForAttachments = attachmentScope ?: true
                if (state.currentSessionWorkspaceId != null &&
                    (attachmentDraft.isNotEmpty() || shared?.imageName != null || shared?.attachmentPath != null)) {
                    Row(Modifier.padding(horizontal = 16.dp).selectableGroup()) {
                        for (useProject in listOf(false, true)) {
                            Text(stringResource(if (useProject) R.string.attachment_scope_project else R.string.attachment_scope_chat),
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .selectable(useProjectForAttachments == useProject, role = Role.RadioButton,
                                        onClick = { attachmentScope = useProject })
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                color = if (useProjectForAttachments == useProject) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                armed?.takeIf { it.session == state.currentSessionId }?.let {
                    TextButton(onClick = chatViewModel::unarmPack) {
                        Text("Next task: ${it.choice.label} · Remove")
                    }
                }
                val compactionHint = if (!state.streaming && !state.compacting && state.error == null)
                    compactionSuggestion(liveContextReading, activeProvider?.let { providerTrafficLimit(it) }) else null
                if (compactionHint != null) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(compactionHint, Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = chatViewModel::compactHistory) { Text("Compact") }
                    }
                }
                InputBar(streaming = state.streaming, autonomyMode = liveAutonomy,
                    packs = packs, onPickPack = chatViewModel::armPack,
                    sharedDraft = shared,
                    attachments = attachmentDraft,
                    onStageAttachments = chatViewModel::stageComposerAttachments,
                    onDropAttachment = { key -> chatViewModel.removeComposerAttachment(state.currentSessionId, key) },
                    onPickerUnavailable = chatViewModel::attachmentPickerUnavailable,
                    ready = state.ready && !state.undoing && !state.recoveringProjectChanges,
                    composerAckCount = state.composerAckCount,
                    commandAckCount = state.commandAckCount,
                    error = state.error, notice = state.notice, sessionId = state.currentSessionId,
                    skills = pickerSkills, onPickSkill = chatViewModel::pickSkill,
                    onRequestSkills = chatViewModel::refreshSkillCatalog,
                    folderName = state.projectName,
                    folderPath = com.kaiser.rivet.ui.workspaceFolderPath(state.currentSessionWorkspaceId)
                        ?.takeIf { it.startsWith('/') },
                    onOpenProjects = onOpenProjects,
                    selector = modelSelector,
                    presetControl = {
                        PromptPresetControls(chatViewModel, state.currentSessionId,
                            state.streaming || state.compacting || state.queuedMessageCount > 0)
                    },
                    contextReading = liveContextReading,
                    onOpenCurrentState = { currentStateOpen = true },
                    onOpenUsage = { usageOpen = true },
                    onSend = { chatViewModel.send(it, onSendFeedback, onAutonomyChange, useProjectForAttachments, onOpenChess) },
                    onCancel = chatViewModel::cancel,
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ChatHeader(title: String, autonomyMode: AutonomyMode, canStartChat: Boolean, onOpenSidebar: () -> Unit,
                       onNewChat: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onOpenSidebar) {
            Icon(painterResource(R.drawable.ic_sidebar), "Open sidebar")
        }
        Column(Modifier.weight(1f).height(48.dp).padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.Center) {
            Text(title, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val mode = when (autonomyMode) {
                AutonomyMode.Ask -> null
                AutonomyMode.BasicYolo -> "Basic YOLO"
                AutonomyMode.Yolo -> "YOLO"
            }
            if (mode != null) {
                Text(mode, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onNewChat, enabled = canStartChat) {
            Icon(painterResource(R.drawable.ic_new_chat), stringResource(R.string.new_conversation))
        }
    }
}

@Composable
private fun WorkingFolder(name: String?, path: String?, onOpen: () -> Unit, compact: Boolean = false) {
    val description = path ?: name ?: "Projects"
    val label = com.kaiser.rivet.ui.workspaceChipLabel(name, path)
    if (compact && label == null) {
        IconButton(onClick = onOpen) {
            Icon(painterResource(R.drawable.ic_folder), description, Modifier.size(18.dp))
        }
        return
    }
    TextButton(onClick = onOpen,
        modifier = Modifier.widthIn(max = if (compact) 84.dp else 132.dp).semantics { contentDescription = description },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = if (compact) 4.dp else 8.dp)) {
        if (!compact) {
            Icon(painterResource(R.drawable.ic_folder), null, Modifier.size(17.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(label ?: "Projects", maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium)
    }
}

// The composer's one quiet control: current model, and its effort when the provider
// offers a choice. Both are changed in ModelSheet; this only shows and opens it.
private data class ChatModelPicker(val sessionId: String?)

@Composable
private fun ModelSelector(active: ProviderConfig?, enabled: Boolean, onOpen: () -> Unit) {
    val modelLabel = active?.let {
        if (it.type == ProviderType.Local) it.name.removePrefix("Local · ")
        else displayModelName(it.model)
    } ?: stringResource(R.string.model_switch)
    val effortLabel = active?.takeIf { offeredReasoning(it).size > 1 }
        ?.let { stringResource(it.reasoning.labelRes()) }
    val palette = composerPalette()
    Row(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp, max = 248.dp)
        .clickable(enabled = enabled, role = Role.Button, onClick = onOpen).padding(horizontal = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(modelLabel, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium, color = palette.secondary)
        if (effortLabel != null) {
            Text(" · $effortLabel", maxLines = 1, style = MaterialTheme.typography.labelMedium,
                color = palette.secondary)
        }
        Icon(painterResource(R.drawable.ic_chevron_down), stringResource(R.string.model_switch),
            tint = palette.caption, modifier = Modifier.size(16.dp))
    }
}

@Composable
internal fun MessageList(state: ChatUiState, onDismissError: () -> Unit,
                        onOpenSettings: () -> Unit, onRetryProjectChanges: () -> Unit,
                        onDiscardProjectChanges: () -> Unit,
                        onRetryInterruptedTurn: () -> Unit,
                        onDismissInterruptedTurn: () -> Unit,
                        onRetryTurn: () -> Unit,
                        onChooseReasoning: (ReasoningLevel) -> Unit,
                        onOpenPreview: (String) -> Unit,
                        missingFiles: Set<String>,
                        browser: com.kaiser.rivet.browser.BrowserSession,
                        modifier: Modifier = Modifier,
                        listState: LazyListState = rememberLazyListState(),
                        workers: List<WorkerRecord> = emptyList(),
                        onLoadOlder: () -> Unit = {},
                        onReviewFolder: () -> Unit = {},
                        onDiscardAlarm: (() -> Unit)? = null,
                        pageSize: Int = CHAT_PAGE_SIZE) {
    val hasOlder = state.hasOlderMessages
    val browserState by browser.state.collectAsState()
    val backend by browser.backend.current.collectAsState()
    val showBrowserCard = backend.builtIn && browserState.chatPreviewVisible(state.currentSessionId)
    val deliverables = remember(state.messages) { presentedFilesForTurns(state.messages) }
    val projection = remember(state.currentSessionId) { AgentActivityProjection() }
    val timeline = remember(projection, state.messages, state.transcriptStart, state.toolLifecycle, state.messageReasoning, workers) {
        val raw = buildList {
            projection.forEachItem(state.messages, state.toolLifecycle, workers) { index, item ->
                add(index to item)
            }
        }
        foldTimelineEntries(state.messages, raw, { state.transcriptKey(it) }) { index, message ->
            storedReasoning(message, state.messageReasoning[index])
        }
    }
    var pagingWindow by rememberSaveable(state.currentSessionId, pageSize, stateSaver = ChatPagingWindowSaver) {
        mutableStateOf(ChatPagingWindow(pageSize))
    }
    var pagingDbAnchor by remember(state.currentSessionId) { mutableStateOf<ChatPagingKey?>(null) }
    var pagingScrollAnchor by remember(state.currentSessionId) { mutableStateOf<ChatPagingAnchor?>(null) }
    var pagedUp by rememberSaveable(state.currentSessionId) { mutableStateOf(false) }
    val pagingPlan = remember(timeline, pagingWindow, hasOlder) {
        chatPagingPlan(timeline, TimelineDisplayEntry::chatPagingKey, pagingWindow, hasOlder)
    }
    val pagedTimeline = pagingPlan.visible
    val liveOperation = activeToolOperations(state.toolLifecycle).lastOrNull()
    var listWidth by remember { mutableStateOf(0) }
    val inset = with(LocalDensity.current) { 16.dp.roundToPx() }
    val answerPages = rememberAnswerPages(state, listWidth - 2 * inset)
    val streamingReasoning = state.streamingReasoning
    var displayedCount by remember(state.currentSessionId) { mutableStateOf(state.acceptedMessageCount) }
    val justSent = remember(state.acceptedMessageCount) { state.acceptedMessageCount > displayedCount }
    SideEffect { displayedCount = state.acceptedMessageCount }
    val messageProgress = entryProgress(state.acceptedMessageCount, justSent, RivetMotion.MESSAGE_MS)
    val textArrived = answerPages != null
    var hadText by remember(state.currentSessionId) { mutableStateOf(textArrived) }
    val startsWriting = remember(state.turnStartedAt, textArrived) { textArrived && !hadText }
    SideEffect { hadText = textArrived }
    val answerProgress = entryProgress(state.turnStartedAt to textArrived, startsWriting, RivetMotion.MESSAGE_MS)
    val streaming = state.streaming && state.turnStartedAt != null
    // While a turn runs the status line is always shown, so a long tool call and a
    // stalled stream never look the same. Outside a turn the plain activity text is
    // still used for recovery messages. The clock's start comes from the turn; without one
    // there is no clock to show, and both the item count and the item itself read this one
    // value so they cannot disagree about whether the row exists.
    val liveStatusStart = if (streaming && !state.compacting) state.turnStartedAt else null
    val toolRunning = liveOperation != null
    val waitingForApproval = state.pendingApproval != null || liveOperation?.stage ==
        AgentToolLifecycleStage.AwaitingApproval
    val statusLabel = liveStatusLabel(
        activity = state.activity,
        toolRunning = toolRunning,
        writing = textArrived,
        waitingForApproval = waitingForApproval,
    )
    val showActivity = !streaming && state.activity != null
    val showInterruptedTurn = state.interruptedTurn && !state.streaming
    val turnItems = remember(pagedTimeline) {
        pagedTimeline.map { entry ->
            val isUser = entry.item is AgentConversationItem.Message &&
                (entry.item.message.role == AgentRole.User || entry.item.message.alarmBubble() != null)
            val isAnswer = entry.item is AgentConversationItem.Message &&
                entry.item.message.role == AgentRole.Assistant && entry.item.message.text.isNotBlank()
            val isProcess = entry.item is AgentConversationItem.Activity
            TurnItem(
                data = entry,
                isUser = isUser,
                isAnswer = isAnswer,
                isProcess = isProcess,
                isNotice = entry.item is AgentConversationItem.SystemNotice,
            )
        }
    }
    val segmentedTurns = remember(turnItems, streaming, state.turnDurationsMs, state.interruptedTurn, state.error != null) {
        segmentTurnItems(
            items = turnItems,
            isStreaming = streaming,
            turnDurationsMs = buildMap {
                var human = 0
                var visual = 0
                for (row in turnItems) if (row.isUser) {
                    val item = row.data.item as AgentConversationItem.Message
                    if (item.message.role == AgentRole.User) state.turnDurationsMs[human++]?.let { put(visual, it) }
                    visual++
                }
            },
            isInterruptedTurn = state.interruptedTurn,
            hasError = state.error != null,
        )
    }
    var followBottom by rememberSaveable(state.currentSessionId) { mutableStateOf(true) }
    var openTurns by rememberSaveable(state.currentSessionId) { mutableStateOf(emptyList<Long>()) }
    var readingParts by rememberSaveable(state.currentSessionId) { mutableStateOf(emptyMap<Long, Int>()) }
    val liveTurn = segmentedTurns.lastOrNull()?.takeIf { it.spec.isLive }
    val liveTurnId = liveTurn?.eventId
    val lastLiveProcess = liveTurn?.parts?.indexOfLast { it is TurnPart.Process } ?: -1
    var expandedLivePart by rememberSaveable(liveTurnId, lastLiveProcess) { mutableStateOf(lastLiveProcess) }
    var streamingThoughtOpen by rememberSaveable(state.currentSessionId, liveTurnId) { mutableStateOf(true) }
    val showStreamingThinkingRow = streamingReasoning.isNotBlank() && lastLiveProcess < 0
    if (!followBottom && liveTurnId != null && liveTurnId !in readingParts) {
        SideEffect { readingParts = readingParts + (liveTurnId to expandedLivePart) }
    }
    val bodyRows = remember(segmentedTurns, openTurns, readingParts.keys, deliverables) {
        transcriptBodyRows(segmentedTurns, openTurns.toSet() + readingParts.keys, deliverables)
    }
    val headerContext = remember(state.turnStartedAt, state.acceptedMessageCount, state.turnStartedWallClock,
        state.run?.phase, state.run?.pause, state.runRecovery, state.notice, state.errorAction) {
        TurnHeaderContext(
            turnStartedAt = state.turnStartedAt,
            acceptedMessageCount = state.acceptedMessageCount,
            turnStartedWallClock = state.turnStartedWallClock,
            runPhase = state.run?.phase,
            runPlainState = state.run?.plainState().orEmpty(),
            runRecovery = state.runRecovery,
            notice = state.notice,
            errorAction = state.errorAction,
        )
    }
    val showLoadMore = pagingPlan.canLoadOlder
    val beforeBody = (if (showLoadMore) 1 else 0) + (if (showInterruptedTurn) 1 else 0)
    KeepReadingLine(listState, state.transcriptStart, bodyRows, beforeBody, followBottom)
    LaunchedEffect(timeline.size, state.transcriptStart, hasOlder) {
        val anchor = pagingDbAnchor ?: return@LaunchedEffect
        val keys = timeline.mapNotNull { entry ->
            entry.chatPagingKey()?.takeUnless { it.activity }
        }
        val anchorIndex = keys.indexOf(anchor)
        if (anchorIndex > 0) {
            val start = (anchorIndex - CHAT_PAGE_SIZE).coerceAtLeast(0)
            pagingWindow = ChatPagingWindow(CHAT_PAGE_SIZE, keys[start])
            pagingDbAnchor = null
        } else if (!hasOlder) {
            pagingDbAnchor = null
        }
    }
    fun capturePagingAnchor(): ChatPagingAnchor? {
        val items = listState.layoutInfo.visibleItemsInfo.sortedBy { it.index }
        val pairs = items.mapNotNull { item ->
            val rowIndex = item.index - beforeBody
            if (item.index >= beforeBody && rowIndex in bodyRows.indices) {
                bodyRows[rowIndex].key to item.offset
            } else null
        }
        if (pairs.isEmpty()) return null
        return ChatPagingAnchor(pairs.take(6).map { it.first }, pairs.first().second)
    }
    LaunchedEffect(pagingScrollAnchor, pagingDbAnchor, bodyRows, beforeBody) {
        if (pagingDbAnchor != null) return@LaunchedEffect
        val anchor = pagingScrollAnchor ?: return@LaunchedEffect
        val index = chatPagingAnchorIndex(anchor.keys, bodyRows.map { it.key })
        if (index != null) listState.requestScrollToItem(beforeBody + index, -anchor.offset)
        pagingScrollAnchor = null
    }
    val totalItems = bodyRows.size + beforeBody +
        (if (showBrowserCard) 1 else 0) +
        (if (showStreamingThinkingRow) 1 else 0) +
        (answerPages?.size ?: 0) +
        (if (liveStatusStart != null) 1 else 0) +
        (if (showActivity) 1 else 0) +
        (if (state.compacting) 1 else 0) +
        (if (state.notice != null) 1 else 0) +
        (if (state.error != null) 1 else 0) +
        (if (state.unsupportedReasoning != null) 1 else 0)
    var lastDragWasOlder by remember { mutableStateOf(false) }
    var lastAcceptedCount by rememberSaveable { mutableStateOf(state.acceptedMessageCount) }
    var lastCommandCount by rememberSaveable { mutableStateOf(state.commandAckCount) }
    var userScrolling by remember { mutableStateOf(false) }
    var programmaticScroll by remember { mutableStateOf(false) }
    var pausedTurnStart by rememberSaveable { mutableStateOf<Long?>(null) }
    val liveTurnStart by rememberUpdatedState(state.turnStartedAt.takeIf { streaming })
    val pausedForLiveTurn = liveTurnStart != null && pausedTurnStart == liveTurnStart
    val transcriptScrollConnection = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    lastDragWasOlder = available.y > 0f
                    if (available.y > 0f && listState.canScrollBackward) {
                        pausedTurnStart = liveTurnStart
                    }
                    userScrolling = true
                    followBottom = false
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { Triple(listState.isScrollInProgress, programmaticScroll, userScrolling) }
            .collect { (scrolling, programmatic, manual) ->
                if (scrolling && !programmatic && !manual) {
                    userScrolling = true
                    followBottom = false
                } else if (!scrolling && manual) {
                    followBottom = !lastDragWasOlder && !listState.canScrollForward &&
                        (liveTurnStart == null || pausedTurnStart != liveTurnStart)
                    if (followBottom) {
                        readingParts = emptyMap()
                        pagedUp = false
                    }
                    lastDragWasOlder = false
                    userScrolling = false
                }
            }
    }
    // Sending a message is an explicit request to see it: after reading back through the
    // conversation, the reply and the user's own message must not land off-screen.
    LaunchedEffect(state.acceptedMessageCount, state.commandAckCount, pagedUp) {
        val newReply = lastCommandCount != state.commandAckCount &&
            state.messages.lastOrNull()?.internalContext?.kind == CompactionNotice.COMMAND_KIND
        if (!pagedUp && (lastAcceptedCount != state.acceptedMessageCount || newReply)) {
            readingParts = emptyMap()
            pausedTurnStart = null
            followBottom = true
        }
        lastAcceptedCount = state.acceptedMessageCount
        lastCommandCount = state.commandAckCount
    }
    // Following the bottom while the reader is there. Two things move the list: a row appearing,
    // which this effect lands exactly, and a row growing — and growth is a layout event, not a
    // character count. A wrapped line adds a line height inside the same character bucket, so the
    // character-bucketed trigger this replaced missed it and left the live-status row half below
    // the list's edge until the next bucket, or for good if the stream stalled there (device
    // finding, kaiser, 2026-11-02). Growth is followed by the settle effect below; this one only
    // has to handle rows appearing or disappearing, which move everything at once.
    LaunchedEffect(segmentedTurns.size, streamingReasoning.isNotBlank(), textArrived,
        state.streaming, state.activity, state.toolLifecycle, state.interruptedTurn, state.error,
        state.notice, showBrowserCard, state.compacting, totalItems, state.acceptedMessageCount, state.commandAckCount) {
        if (followBottom && totalItems > 0 && !userScrolling && !listState.isScrollInProgress) {
            programmaticScroll = true
            try {
                scrollToConversationBottom(listState, totalItems - 1)
            } finally {
                programmaticScroll = false
            }
        }
    }
    // A row that grows is followed from the layout: whenever the content's end — the list's own
    // bottom padding included — sits below the viewport's end, scroll by that gap. This is what
    // keeps the last row fully visible through a wrap, and it settles exactly on the content's
    // end, so the live-status row keeps the padding under it.
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull() ?: return@snapshotFlow 0
            last.offset + last.size + layout.afterContentPadding - layout.viewportEndOffset
        }.collect { gap ->
            if (!followBottom || gap <= 0 || userScrolling || listState.isScrollInProgress) return@collect
            programmaticScroll = true
            try {
                listState.scrollBy(gap.toFloat())
            } finally {
                programmaticScroll = false
            }
        }
    }
    val jumpScope = rememberCoroutineScope()
    Box(modifier.fillMaxSize()) {
        PlatformSelectionToolbar {
            SelectionContainer {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()
                    .onSizeChanged { listWidth = it.width }.nestedScroll(transcriptScrollConnection),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp)) {
                    val rows = TranscriptRows(this)
                    if (showLoadMore) rows.item(key = "load-earlier-messages") {
                        TextButton(onClick = {
                            followBottom = false
                            pagedUp = true
                            pagingScrollAnchor = capturePagingAnchor()
                            if (pagingPlan.hiddenOlder > 0) {
                                pagingWindow = pagingPlan.windowAfterLoadEarlier
                            } else if (hasOlder) {
                                pagingDbAnchor = pagingPlan.oldestVisiblePageableKey
                                onLoadOlder()
                            }
                        }) { Text("Load earlier messages") }
                    }
                    if (showInterruptedTurn) rows.item(key = "interrupted-turn") {
                        InterruptedTurnRow(
                            recovery = state.runRecovery,
                            spendLabel = state.spendLabel,
                            onRetry = onRetryInterruptedTurn,
                            onDismiss = onDismissInterruptedTurn,
                        )
                    }
                    rows.items(bodyRows.size, key = { bodyRows[it].key }) { i ->
                        when (val row = bodyRows[i]) {
                            is TranscriptBodyRow.Header -> {
                                val turn = row.turn
                                val id = turn.eventId
                                val last = turn.turnIndex == segmentedTurns.lastIndex
                                val toggle = remember(id, row.open) {
                                    {
                                        readingParts = readingParts - id
                                        openTurns = if (row.open) openTurns - id else openTurns + id
                                    }
                                }
                                TurnHeader(turn, headerContext, last, if (last) messageProgress else 1f,
                                    isOpen = row.open, keepLiveHeader = id in readingParts, onToggle = toggle)
                            }
                            is TranscriptBodyRow.Part -> {
                                val turn = row.turn
                                val part = turn.parts[row.index]
                                if (part is TurnPart.Process) {
                                    val id = turn.eventId
                                    val reading = readingParts[id]
                                    val live = turn.spec.isLive
                                    val choice = reading ?: expandedLivePart
                                    val partLive = live && row.index == lastLiveProcess
                                    val toggle = remember(id, row.index, live, reading, choice) {
                                        if (!live && reading == null) null else {
                                            {
                                                val next = if (choice == row.index) -1 else row.index
                                                if (reading != null) readingParts = readingParts + (id to next)
                                                else expandedLivePart = next
                                            }
                                        }
                                    }
                                    TurnActivityPart(
                                        part = part,
                                        isLive = partLive,
                                        expanded = if (live || reading != null) choice == row.index else true,
                                        onToggle = toggle,
                                        streamingThinking = if (partLive) streamingReasoning.takeIf { it.isNotBlank() } else null,
                                    )
                                } else TurnTextPart(part)
                            }
                            is TranscriptBodyRow.File -> {
                                val file = row.file
                                if (file.inlineImage) {
                                    val links = LocalAssistantFileLinks.current
                                    val image = ChatMarkdownBlock.Image(file.description, file.path)
                                    if (isAppChatImagePath(file.path)) {
                                        BrowserImage(image, "Screenshot unavailable.", inline = true)
                                    } else if (links != null) {
                                        ProjectInlineImage(image, file.path, links, onOpenPreview)
                                    }
                                } else ProjectFileCard(PresentedFile(file.path, file.description),
                                    missing = file.path in missingFiles, onOpen = { onOpenPreview(file.path) })
                            }
                        }
                    }
                    if (showBrowserCard) rows.item(key = "live-browser") {
                        LiveBrowserCard(browser, browserState)
                    }
                    if (showStreamingThinkingRow) rows.item(key = "streaming-thinking") {
                        ProcessFold(
                            processId = liveTurnId ?: 0L,
                            baseRows = emptyList(),
                            streamingThinking = streamingReasoning,
                            isLive = true,
                            expanded = streamingThoughtOpen,
                            onToggle = { streamingThoughtOpen = !streamingThoughtOpen },
                        )
                    }
                    if (answerPages != null) rows.items(answerPages.size,
                        key = { "streaming-assistant-$it" }, oneMessage = true) { index ->
                        val answerPage = answerPages[index]
                        Box(Modifier.fillMaxWidth().messageEntry(answerProgress)) {
                            Text(answerPage.text, maxLines = answerPage.maxLines,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default))
                        }
                    }
                    liveStatusStart?.let { start ->
                        rows.item(key = "live-status") { LiveStatusRow(statusLabel, start) }
                    }
                    if (state.compacting) rows.item(key = "manual-compaction") { CompactingRow() }
                    if (showActivity) state.activity?.let { activity ->
                        rows.item { Text(activity, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    state.notice?.let { notice -> rows.item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(notice, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (state.error == null && state.errorAction == ChatErrorAction.ResumeStopped)
                                TextButton(onClick = onRetryTurn) { Text("Resume") }
                        }
                    } }
                    state.error?.let { error -> rows.item {
                        val alarm = state.alarmRecovery
                        ErrorRow(error, onDismissError.takeIf { alarm == null },
                            when (state.errorAction) {
                                ChatErrorAction.OpenSettings -> "Open Settings"
                                ChatErrorAction.ReviewFolder -> "Open Projects"
                                ChatErrorAction.RetryProjectChanges -> "Try again"
                                ChatErrorAction.ResumeAlarm, ChatErrorAction.ResumeStopped -> "Resume"
                                ChatErrorAction.RetryTurn -> "Retry"
                                ChatErrorAction.ShowDetails, null -> null
                            },
                            when (state.errorAction) {
                                ChatErrorAction.OpenSettings -> onOpenSettings
                                ChatErrorAction.ReviewFolder -> onReviewFolder
                                ChatErrorAction.RetryProjectChanges -> onRetryProjectChanges
                                ChatErrorAction.ResumeAlarm, ChatErrorAction.ResumeStopped,
                                ChatErrorAction.RetryTurn -> onRetryTurn
                                ChatErrorAction.ShowDetails, null -> null
                            }, details = state.errorDetails,
                            blockedReason = if (alarm != null && state.queuedMessageCount > 0)
                                "A message is queued. Discard the alarm to send it."
                            else commandBusyReason(state.commandRunning),
                            onOpenAlarmSettings = onOpenSettings.takeIf { alarm?.openSettings == true },
                            onDiscardAlarm = onDiscardAlarm.takeIf { alarm != null },
                            onDiscard = onDiscardProjectChanges.takeIf {
                                state.errorAction == ChatErrorAction.RetryProjectChanges && !state.streaming &&
                                    !state.projectLoading && !state.recoveringProjectChanges && !state.undoing &&
                                    state.projectIdentity != null &&
                                    state.currentSessionWorkspaceId?.let { it != state.projectIdentity } != true
                            })
                    } }
                    state.unsupportedReasoning?.let { notice -> rows.item(key = "reasoning-choice") {
                        ReasoningFallbackRow(notice, onChooseReasoning)
                    } }
                }
            }
        }
        if (listState.canScrollForward || pausedForLiveTurn || readingParts.isNotEmpty()) {
            Surface(
                onClick = {
                    jumpScope.launch {
                        readingParts = emptyMap()
                        userScrolling = false
                        pausedTurnStart = null
                        pagedUp = false
                        pagingScrollAnchor = null
                        followBottom = true
                        programmaticScroll = true
                        try {
                            scrollToConversationBottom(listState, totalItems - 1)
                        } finally {
                            programmaticScroll = false
                        }
                    }
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 8.dp)
                    .semantics { role = Role.Button },
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Text("Jump to latest", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

// The model refused an effort. The next step down is offered first, then the rest of
// the ladder; every choice sends the same message again.
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ReasoningFallbackRow(notice: UnsupportedReasoningNotice,
                                 onChoose: (ReasoningLevel) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text("Send the same message again with:", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RivetOutlinedButton(onClick = { onChoose(notice.recommendedLevel) }) {
                Text("Recommended: ${stringResource(notice.recommendedLevel.labelRes())}")
            }
            notice.alternativeLevels.forEach { level ->
                TextButton(onClick = { onChoose(level) }) {
                    Text(stringResource(level.labelRes()))
                }
            }
        }
    }
}

// Ticks once a second from the moment the turn started. The label is recomputed by the
// caller, so a new step ("Writing", a tool name) shows up without restarting the clock.
// The start comes from the turn (ChatUiState.turnStartedAt), not from this row's own state:
// the row is disposed and rebuilt whenever the list relaid out — a long thinking block folding
// does exactly that — and a start held here came back as 0s on device. Keeping it with the turn
// also means a new turn takes a new start instead of inheriting the row's last one.
@Composable
private fun LiveStatusRow(label: String, startedAt: Long) {
    var elapsed by remember(startedAt) {
        mutableStateOf(((SystemClock.elapsedRealtime() - startedAt) / 1000).coerceAtLeast(0))
    }
    LaunchedEffect(startedAt) {
        while (true) {
            elapsed = ((SystemClock.elapsedRealtime() - startedAt) / 1000).coerceAtLeast(0)
            delay(1000)
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(liveStatusLine(label, elapsed), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TurnProcessRow(
    spec: ChatTurnProcessSpec,
    label: String,
    labelColor: Color,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rotation = foldChevronRotation(open)
    val hairlineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 33.dp)
            .drawBehind {
                val strokeWidth = 0.5.dp.toPx()
                val y = size.height - strokeWidth / 2
                drawLine(
                    color = hairlineColor,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = strokeWidth
                )
            }
            .then(
                if (spec.canFold) Modifier.clickable(role = Role.Button, onClick = onToggle)
                else Modifier
            )
            .padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f, fill = false)
        ) {
            if (spec.durationMs != null && label.startsWith("Completed in ")) {
                Text(
                    text = "Completed in ",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = labelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatRunDuration(spec.durationMs),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    color = labelColor,
                    maxLines = 1,
                )
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = labelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (spec.canFold) {
            Icon(
                painter = painterResource(R.drawable.ic_chevron_down),
                contentDescription = if (open) "Collapse turn process" else "Expand turn process",
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer { rotationZ = rotation },
                tint = MaterialTheme.colorScheme.tertiary
            )
        }
    }
}

@Composable
private fun TurnHeader(
    turn: SegmentedTurn<TimelineDisplayEntry>,
    header: TurnHeaderContext,
    isLastTurn: Boolean,
    messageProgress: Float,
    isOpen: Boolean,
    keepLiveHeader: Boolean,
    onToggle: () -> Unit,
) {
    val lastAnswer = turn.answerItem?.item as? AgentConversationItem.Message
    val hasAnswer = lastAnswer?.message?.text?.isNotBlank() == true
    val commandIssue = remember(turn) {
        if (turn.spec.isLive) null else commandStatus(turn.processItems.flatMap { entry ->
            (entry.item as? AgentConversationItem.Activity)?.group?.operations.orEmpty()
        })
    }
    val outcome = FoldOutcomeObservation(
        turnStartedAt = header.turnStartedAt.takeIf { isLastTurn && turn.userItem != null },
        acceptedMessageCount = header.acceptedMessageCount,
        spec = turn.spec,
        cleanFinish = hasAnswer && commandIssue == null && header.turnStartedWallClock == null &&
            header.runPhase !in setOf(RunPhase.Paused, RunPhase.Stopped, RunPhase.Failed),
    )
    var observedOutcome by remember { mutableStateOf<FoldOutcomeObservation?>(null) }
    val revealOutcome = outcome.revealsAfter(observedOutcome)
    var completion by remember(outcome.turnStartedAt, outcome.acceptedMessageCount) { mutableStateOf(false) }
    SideEffect {
        observedOutcome = outcome
        if (revealOutcome) completion = true
    }
    val finishProgress = entryProgress(completion, completion, RivetMotion.COMPLETE_MS)
    val finishInk = MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier.fillMaxWidth().drawBehind {
            if (finishProgress > 0f && finishProgress < 1f) {
                val length = RivetMotion.completionLength.toPx().coerceAtMost(size.width)
                val reach = (finishProgress * 1.75f).coerceAtMost(1f)
                val strength = (1f - (finishProgress - 0.52f).coerceAtLeast(0f) / 0.48f)
                val y = size.height - RivetMotion.completionStroke.toPx() / 2f
                drawLine(finishInk.copy(alpha = strength), Offset(0f, y), Offset(length * reach, y),
                    RivetMotion.completionStroke.toPx(), StrokeCap.Round)
            }
        },
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        turn.userItem?.let { entry ->
            if (entry.item is AgentConversationItem.Message) {
                Box(Modifier.messageEntry(messageProgress)) {
                    MessageRow(
                        message = entry.item.message,
                        reasoning = null,
                        messageKey = entry.eventId.toInt(),
                    )
                }
            }
        }

        if (turn.processBodySize > 0 && !turn.spec.isLive && !keepLiveHeader) {
            val stoppedNotice = isLastTurn && (header.notice == "Stopped. Any saved project changes remain." ||
                header.notice == "Stopped. Any completed changes remain in the project.")
            val label = when {
                isLastTurn && turn.spec.isStopped && header.runRecovery != null &&
                    header.runPhase == RunPhase.Paused -> header.runPlainState.replaceFirstChar { it.titlecase() }
                isLastTurn && turn.spec.isError && header.errorAction == ChatErrorAction.ResumeAlarm -> "Interrupted"
                turn.spec.isError -> "Failed"
                turn.spec.isStopped || stoppedNotice -> "Stopped"
                commandIssue != null -> commandIssue
                hasAnswer && turn.spec.durationMs != null -> turn.spec.foldLabel()
                else -> stringResource(R.string.open_tools)
            }
            val progress = key(outcome.turnStartedAt, outcome.acceptedMessageCount) {
                foldOutcomeProgress(revealOutcome && label.startsWith("Completed in "))
            }
            TurnProcessRow(
                spec = turn.spec,
                label = label,
                labelColor = lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onSurface, progress),
                open = isOpen,
                onToggle = { if (turn.spec.canFold) onToggle() },
            )
        }
    }
}

private data class TurnHeaderContext(
    val turnStartedAt: Long?,
    val acceptedMessageCount: Long,
    val turnStartedWallClock: Long?,
    val runPhase: RunPhase?,
    val runPlainState: String,
    val runRecovery: String?,
    val notice: String?,
    val errorAction: ChatErrorAction?,
)

@Composable
private fun TurnActivityPart(
    part: TurnPart.Process<TimelineDisplayEntry>,
    isLive: Boolean,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
    streamingThinking: String? = null,
) {
    val baseRows = remember(part.items) { orderedProcessRows(part) }
    if (baseRows.isNotEmpty() || !streamingThinking.isNullOrBlank()) {
        ProcessFold(part.firstEventId, baseRows, streamingThinking, isLive, expanded, onToggle)
    }
}

@Composable
private fun TurnTextPart(part: TurnPart<TimelineDisplayEntry>) {
    when (part) {
        is TurnPart.Answer -> {
            val entry = part.item
            val item = entry.item as? AgentConversationItem.Message ?: return
            // Reasoning is rendered inside the turn fold; only answer text is visible here.
            MessageRow(message = item.message, reasoning = null, messageKey = entry.eventId.toInt())
        }
        is TurnPart.Notice -> (part.item.item as? AgentConversationItem.SystemNotice)?.let {
            it.goalCreated?.let { goal -> GoalCreatedCard(goal) } ?: SystemNoticeRow(it.text)
        }
        is TurnPart.Process -> Unit
    }
}

@Composable
private fun AttachmentRefusalRow(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onDismiss) { Text("Dismiss") }
    }
}

@Composable
private fun SystemNoticeRow(text: String) {
    Text(
        displaySafeText(text),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun ProcessGroupHeader(
    title: String,
    activityKind: ProcessActivityKind,
    open: Boolean,
    isLive: Boolean,
    onToggle: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val rotation = foldChevronRotation(open)
    val iconRes = when (activityKind) {
        ProcessActivityKind.Read -> R.drawable.ic_files
        ProcessActivityKind.ReadImage -> R.drawable.ic_visibility
        ProcessActivityKind.Search -> R.drawable.ic_files
        ProcessActivityKind.Write -> R.drawable.ic_edit
        ProcessActivityKind.Edit -> R.drawable.ic_edit
        ProcessActivityKind.Commands, ProcessActivityKind.Code -> R.drawable.ic_processes
        ProcessActivityKind.WebSearch, ProcessActivityKind.WebFetch -> R.drawable.ic_browser
        ProcessActivityKind.Subagents -> R.drawable.ic_processes
        ProcessActivityKind.Plan -> R.drawable.ic_history
        ProcessActivityKind.Questions -> R.drawable.ic_more
        ProcessActivityKind.Thinking -> R.drawable.ic_history
        ProcessActivityKind.Tools -> R.drawable.ic_processes
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onToggle != null) Modifier.clickable(role = Role.Button, onClick = onToggle) else Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier.size(16.dp),
            contentAlignment = Alignment.Center
        ) {
            if (onToggle != null && open) {
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_down),
                    contentDescription = "Collapse",
                    modifier = Modifier.size(14.dp).graphicsLayer { rotationZ = rotation },
                    tint = MaterialTheme.colorScheme.tertiary
                )
            } else {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = activityKind.key,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.tertiary
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            color = if (isLive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.tertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ProcessFold(
    processId: Long,
    baseRows: List<ProcessRowItem>,
    streamingThinking: String?,
    isLive: Boolean,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
) {
    val streamingText = streamingThinking?.takeIf { it.isNotBlank() }
    val operations = remember(baseRows) {
        baseRows.mapNotNull { (it as? ProcessRowItem.Operation)?.operation }
    }
    val baseThinking = remember(baseRows) {
        baseRows.mapNotNull { (it as? ProcessRowItem.Thinking)?.text }
    }
    val scan = remember(processId) { PreviewScan() }
    val streamingPreview = remember(streamingText) {
        streamingText?.let {
            displaySafeText(thinkingPreview(it, streaming = true, scan)).replace("**", "").trim()
        }
    }
    val allThinking = remember(baseThinking, streamingText) {
        if (streamingText == null) baseThinking else baseThinking + streamingText
    }
    val summary = remember(operations, allThinking, isLive, streamingPreview) {
        processGroupSummary(
            operations = operations,
            thinking = allThinking,
            closed = !isLive,
            liveThinkingDetail = streamingText?.let { streamingPreview?.let(::normalizeLiveDetail) },
        )
    }
    val counts = summary.counts
    val title = if (isLive) summary.liveLabel() else summary.title()
    val primaryKind = counts.firstOrNull()?.kind ?: ProcessActivityKind.Thinking
    val rows = remember(baseRows, streamingText) {
        if (streamingText == null) baseRows
        else baseRows + ProcessRowItem.Thinking(streamingText, streaming = true, id = "streaming")
    }
    val config = LocalConfiguration.current
    val maxBodyHeight = minOf(400.dp, (config.screenHeightDp * 0.5f).dp)

    Column(Modifier.fillMaxWidth()) {
        ProcessGroupHeader(
            title = title,
            activityKind = primaryKind,
            open = expanded,
            isLive = isLive,
            onToggle = onToggle,
        )
        FoldReveal(expanded = expanded) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 4.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                rows.forEach { row ->
                    when (row) {
                        is ProcessRowItem.Thinking -> key(row.id) {
                            ReasoningRow(
                                text = row.text,
                                streaming = row.streaming,
                                id = row.id,
                                showWaitFallback = row.streaming,
                            )
                        }
                        is ProcessRowItem.Operation -> key(row.operation.id) {
                            ActivityOperationRow(row.operation)
                        }
                    }
                }
            }
        }
    }
}

internal val LocalOpenTranscriptWorker = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun ActivityOperationRow(operation: AgentActivityOperation) {
    val open = LocalOpenTranscriptWorker.current
    val workerId = operation.workerId
    val openWorker = if (open != null && workerId != null) {
        Modifier.clickable(onClickLabel = "Open worker") { open(workerId) }
    } else Modifier
    val row = Modifier.fillMaxWidth().then(openWorker)
    val isWorker = operation.toolName == "spawn_subagent" || operation.toolName == "await_subagents"
    if (isWorker) {
        Column(row) {
            Row {
                Text(operation.title, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onBackground)
                ActivityOutcomeLabel(operation.outcome)
            }
            operation.detail.lineSequence().filter(String::isNotBlank).forEach { line ->
                Text(displaySafeText(line), style = MaterialTheme.typography.bodySmall)
            }
            operation.outcomeDetail?.let {
                Text(displaySafeText(it), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    Row(row, verticalAlignment = Alignment.Top) {
        Text(operation.title, Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground)
        Column(Modifier.weight(1f)) {
            if (operation.detail.isNotBlank()) Text(displaySafeText(operation.detail),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            operation.outcomeDetail?.let { Text(displaySafeText(it),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        ActivityOutcomeLabel(operation.outcome)
    }
}

@Composable
private fun ActivityOutcomeLabel(outcome: ActivityOutcome) {
    Text(activityOutcomeText(outcome), Modifier.padding(start = 8.dp),
        style = MaterialTheme.typography.labelSmall, color = when (outcome) {
            ActivityOutcome.Failed, ActivityOutcome.Denied, ActivityOutcome.Blocked -> MaterialTheme.colorScheme.error
            ActivityOutcome.Running, ActivityOutcome.WaitingApproval -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        })
}

private fun activityOutcomeText(outcome: ActivityOutcome): String = when (outcome) {
    ActivityOutcome.Queued -> "Queued"
    ActivityOutcome.WaitingApproval -> "Waiting for approval"
    ActivityOutcome.Running -> "Running"
    ActivityOutcome.Completed -> "Completed"
    ActivityOutcome.Failed -> "Failed"
    ActivityOutcome.Denied -> "Denied"
    ActivityOutcome.Blocked -> "Stopped"
    ActivityOutcome.Cancelled -> "Cancelled"
    ActivityOutcome.Unknown -> "Outcome unknown"
}

private suspend fun scrollToConversationBottom(state: androidx.compose.foundation.lazy.LazyListState, index: Int) {
    state.scrollToItem(index)
    val layout = state.layoutInfo
    val item = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    // Bottom-align the item to the content's end, not to the viewport's: the list's bottom
    // padding is part of the content, and leaving it visible is what gives the last row room
    // under it before growth pushes it out of the viewport.
    val viewport = layout.viewportEndOffset - layout.viewportStartOffset
    val offset = item.size + layout.afterContentPadding - viewport
    if (offset != 0) state.scrollToItem(index, offset)
}

@Composable
internal fun MessageRow(message: AgentMessage, reasoning: String? = null, messageKey: Int = 0) {
    val shownReasoning = reasoning?.takeIf { it.isNotBlank() }
        ?: message.reasoning?.text?.takeIf { it.isNotBlank() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (message.role == AgentRole.Assistant && !shownReasoning.isNullOrBlank()) {
            ReasoningRow(shownReasoning, streaming = false, id = "thinking-$messageKey",
                interrupted = message.interrupted)
        }
        val alarm = remember(message) { message.alarmBubble() }
        val goalRound = message.goalRound
        if (goalRound != null) {
            GoalRoundRow(goalRound, messageKey)
        } else if (message.role == AgentRole.User || alarm != null) {
            val display = remember(message) { message.userDisplay() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    modifier = Modifier.widthIn(max = 525.dp).fillMaxWidth(0.82f),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (alarm != null) {
                            Text(alarm.time?.let { if (alarm.retry) "Alarm retry · $it" else "Alarm · $it" }
                                ?: if (alarm.retry) "Alarm retry" else "Alarm",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            if (alarm.retry) {
                                Text("Retry of an earlier alarm.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(displaySafeText(alarm.text), style = MaterialTheme.typography.bodyMedium)
                        } else if (display.text.isNotBlank()) Text(display.text, style = MaterialTheme.typography.bodyMedium)
                        display.videos.forEach { VideoAttachmentContent(it, Modifier.fillMaxWidth()) }
                        display.images.forEach { path ->
                            BrowserImage(ChatMarkdownBlock.Image("Shared image", path),
                                unavailable = "Shared image no longer available.")
                        }
                    }
                }
            }
        } else {
            AssistantMessage(displaySafeText(message.text))
        }
    }
}

// Assistant reasoning row copied from dsh ReasoningRow: collapsed is exactly one 24dp line
// ("Think" + 2dp dot + 13sp preview without asterisks).
// Expanded body is indented 22dp with secondary typography, no Surface and no Show/Hide buttons.
@Composable
private fun ReasoningRow(
    text: String,
    streaming: Boolean,
    id: String,
    modifier: Modifier = Modifier,
    showWaitFallback: Boolean = false,
    interrupted: Boolean = false,
) {
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val rotation = foldChevronRotation(expanded)
    val scan = remember { PreviewScan() }
    val summaryText = remember(text, streaming) {
        val raw = displaySafeText(thinkingPreview(text, streaming, scan))
        raw.replace("**", "").trim()
    }

    val waitingWithoutPreview = showWaitFallback && summaryText.isEmpty()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .clickable(
                    role = Role.Button,
                    onClick = { expanded = !expanded }
                )
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(16.dp),
                contentAlignment = Alignment.Center
            ) {
                if (expanded) {
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_down),
                        contentDescription = "Collapse",
                        modifier = Modifier.size(14.dp).graphicsLayer { rotationZ = rotation },
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_history),
                        contentDescription = "Think",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = when {
                    waitingWithoutPreview -> "Waiting for a response"
                    interrupted -> "Think · stopped"
                    else -> "Think"
                },
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                color = MaterialTheme.colorScheme.tertiary
            )
            if (summaryText.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .size(2.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
                )
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = if (streaming) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
        FoldReveal(expanded = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 22.dp, top = 4.dp, bottom = 4.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Collapse thinking"
                    ) { expanded = false }
            ) {
                Text(
                    text = displaySafeText(text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun BrowserImage(
    image: ChatMarkdownBlock.Image,
    unavailable: String,
    inline: Boolean = false,
) {
    val context = LocalContext.current
    val openImage = LocalOpenChatImage.current
    val density = LocalDensity.current.density
    val preview by key(context, image.source, inline, density) {
        produceState<ChatImageState>(ChatImageState.Pending) {
            loadChatImage { bounds ->
                if (inline) {
                    loadInlineChatImage(context, image.source, density, onImageBounds = bounds)
                } else {
                    loadAppChatImage(context, image.source, maxEdge = 1536, onImageBounds = bounds)
                }
            }
        }
    }
    val description = displaySafeText(image.alt).ifBlank { "Browser screenshot" }
    ReservedChatImage(preview, description, open = if (inline) {
        openImage?.let { open -> { open(image.source) } }
    } else null, inline = inline) {
        Text(unavailable, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MarkdownTableCell(text: String, header: Boolean) {
    Text(displaySafeText(text),
        modifier = Modifier.widthIn(min = 88.dp, max = 160.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = if (header) FontWeight.SemiBold else null,
        ))
}

@Composable
private fun MarkdownTable(table: ChatMarkdownBlock.Table) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                table.header.forEach { MarkdownTableCell(it, header = true) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
            table.rows.forEach { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    row.forEach { MarkdownTableCell(it, header = false) }
                }
            }
        }
    }
}

@Composable
private fun AssistantMessage(text: String) {
    val decoded = remember(text) { com.kaiser.rivet.chat.decodeEntities(text) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AssistantMarkdown(decoded)
    }
}

@Composable
internal fun AssistantMarkdown(text: String, showInlineImages: Boolean = true) {
    // The answer grows a few characters at a time while it streams. A full parse per publication
    // re-splits and re-joins the whole reply; this keeps the blocks before the last one and
    // re-parses only that block, with the same result (see MarkdownBlocks).
    val parser = remember { MarkdownBlocks() }
    val parsed = parser.forText(text)
    val blocks = remember(parsed) { parsed.flatMap { block ->
        if (block is ChatMarkdownBlock.Paragraph) splitParagraphImages(block.text) else listOf(block)
    } }
    val links = LocalAssistantFileLinks.current
    val paths = remember(blocks, links != null) {
        if (links == null) emptySet() else fileReferencePaths(blocks)
    }
    var files by remember(links, paths) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(links, paths) {
        if (links != null && paths.isNotEmpty()) files = links.resolve(paths)
    }
    val linkScope = rememberCoroutineScope()
    val open: ((String) -> Unit)? = if (links == null) null else remember(links, paths) {
        { path ->
            linkScope.launch { if (!links.open(path)) files = files - path }
            Unit
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        blocks.forEach { block ->
            when (block) {
                is ChatMarkdownBlock.Paragraph -> InlineMarkdown(block.text, files = files, open = open)
                is ChatMarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    InlineMarkdown(block.text, style = style.copy(fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.SemiBold), files = files, open = open)
                }
                is ChatMarkdownBlock.Quote -> Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(4.dp),
                ) { InlineMarkdown(block.text, modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    files = files, open = open) }
                is ChatMarkdownBlock.ListItems -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    block.items.forEachIndexed { index, item ->
                        Row(verticalAlignment = Alignment.Top) {
                            Text(if (block.ordered) "${block.start + index}." else "•",
                                modifier = Modifier.widthIn(min = 24.dp),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default))
                            InlineMarkdown(item, modifier = Modifier.weight(1f), files = files, open = open)
                        }
                    }
                }
                is ChatMarkdownBlock.Image -> {
                    val path = projectImagePath(block.source)
                    when {
                        !showInlineImages -> if (block.alt.isNotBlank()) Text(displaySafeText(block.alt))
                        path != null && links != null && open != null ->
                            ProjectInlineImage(block, path, links, open)
                        isAppChatImagePath(block.source) ->
                            BrowserImage(block, unavailable = block.unavailableText(), inline = true)
                        else -> Text(block.unavailableText())
                    }
                }
                is ChatMarkdownBlock.Table -> MarkdownTable(block)
                is ChatMarkdownBlock.Code -> Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (block.language.isNotBlank()) Text(displaySafeText(block.language),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).padding(start = 2.dp))
                        else Spacer(Modifier.weight(1f))
                        CopyTextButton(block.text, "Copy code")
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
                    ) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 9.dp)) {
                            Text(displaySafeText(block.text), softWrap = false,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectInlineImage(image: ChatMarkdownBlock.Image, path: String, links: AssistantFileLinks,
                               onOpen: (String) -> Unit) {
    val density = LocalDensity.current.density
    val decodeEdge = remember(density) { inlineImageDecodeEdge(density) }
    val preview by key(links.identity, path, decodeEdge) {
        produceState<ChatImageState>(ChatImageState.Pending, links) {
            loadChatImage { bounds -> links.load(path, decodeEdge, bounds) }
        }
    }
    ReservedChatImage(preview, displaySafeText(image.alt).ifBlank { "Project image" },
        open = { onOpen(path) }) {
        Text(image.unavailableText(), style = MaterialTheme.typography.bodyMedium)
    }
}

private fun ChatMarkdownBlock.Image.unavailableText(): String =
    displaySafeText(alt).ifBlank { "Image unavailable." }

@Composable
private fun InlineMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle? = null,
    files: Set<String> = emptySet(),
    open: ((String) -> Unit)? = null,
) {
    val textStyle = style ?: MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default)
    val runs = remember(text) { parseInlineMarkdown(text) }
    val color = MaterialTheme.colorScheme.onBackground
    val codeBackground = MaterialTheme.colorScheme.surfaceContainer
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(runs, codeBackground, files, linkColor, open) {
        if (open == null) assistantInlineText(runs, codeBackground)
        else assistantInlineText(runs, codeBackground, files, linkColor, open)
    }
    if (annotated.spanStyles.isEmpty()) {
        Text(annotated.text, modifier = modifier, style = textStyle.copy(color = color))
    } else {
        Text(annotated, modifier = modifier, style = textStyle.copy(color = color))
    }
}

internal fun approvalTitle(request: AgentApprovalRequest): String = when {
    request.call.name == "run_command" -> "Run a project command?"
    request.dangerous -> request.title
    request.title.trimEnd().endsWith("?") -> request.title
    else -> "Allow Rivet to ${request.title.lowercase()}?"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApprovalCard(request: AgentApprovalRequest, onApprove: (Long) -> Unit,
                          onDeny: (Long) -> Unit, onStop: (Long) -> Unit = {}) {
    val command = request.call.name == "run_command"
    val delete = request.call.name == "delete_path"
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(displaySafeText(approvalTitle(request)), style = MaterialTheme.typography.titleSmall)
            val detailsScroll = rememberScrollState()
            val scope = rememberCoroutineScope()
            LaunchedEffect(request.approvalToken) { detailsScroll.scrollTo(0) }
            Column(Modifier.heightIn(max = 160.dp).verticalScroll(detailsScroll),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                request.sessionTitle?.let { Text(displaySafeText("In $it"), style = MaterialTheme.typography.labelMedium) }
                    ?: request.requester?.let { Text(displaySafeText(it), style = MaterialTheme.typography.labelMedium) }
                Text(displaySafeText(request.detail), style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = if (command) FontFamily.Monospace else FontFamily.Default))
                if (command) Text(COMMAND_APPROVAL_WARNING, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (detailsScroll.canScrollForward) {
                TextButton(onClick = { scope.launch { detailsScroll.animateScrollTo(detailsScroll.maxValue) } }) {
                    Text("Read remaining details")
                }
            }
            FlowRow(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { onStop(request.approvalToken) }) { Text("Stop turn") }
                TextButton(onClick = { onDeny(request.approvalToken) }) {
                    Text(if (delete) "Cancel" else "Don't allow")
                }
                RivetOutlinedButton(onClick = { onApprove(request.approvalToken) }) {
                    Text(if (delete) "Delete" else "Allow")
                }
            }
        }
    }
}

@Composable
private fun ExternalUndoSummary(undo: ExternalDeleteUndo, undoing: Boolean,
                                onUndo: () -> Unit, onDismiss: () -> Unit,
                                modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (undo.fileCount == 1) "1 file deleted outside the project"
                else "${undo.fileCount} files deleted outside the project",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onUndo, enabled = !undoing) {
                Text(if (undoing) "Undoing…" else "Undo")
            }
            TextButton(onClick = onDismiss, enabled = !undoing) { Text("×") }
        }
        undo.paths.firstOrNull()?.let { path ->
            Text(path, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ChangeSummary(state: ChatUiState, onUndo: () -> Unit,
                          onDismissUndo: () -> Unit, onOpenPreview: (String) -> Unit,
                          missingFiles: Set<String>, modifier: Modifier = Modifier) {
    var details by remember { mutableStateOf(false) }
    Column(modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { details = !details }, enabled = state.lastTurnFiles.isNotEmpty()) {
                Text(if (state.lastTurnFileCount == 0) "Project changed"
                    else "${state.lastTurnFileCount} file${if (state.lastTurnFileCount == 1) "" else "s"} changed")
            }
            TextButton(onClick = onUndo, enabled = !state.streaming && !state.undoing &&
                state.undoCheckpointId != null) { Text(if (state.undoing) "Undoing…" else "Undo") }
            TextButton(onClick = onDismissUndo,
                enabled = state.undoCheckpointId != null) { Text("×") }
        }
        commandBusyReason(state.commandRunning)?.let { reason ->
            Text(reason, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (details) state.lastTurnFiles.forEach { path ->
            ProjectFileCard(PresentedFile(path, path.substringBeforeLast('/', "")),
                missing = path in missingFiles, onOpen = { onOpenPreview(path) })
        }
        if (details && state.lastTurnFileCount > state.lastTurnFiles.size)
            Text("Showing the first ${state.lastTurnFiles.size} files", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun InterruptedTurnRow(recovery: String?, spendLabel: String?,
                              onRetry: () -> Unit, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(6.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    ChatViewModel.INTERRUPTED_TURN_PROMPT,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                )
                recovery?.let {
                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
                SpendAccounting.footerText(spendLabel)?.let {
                    Text(it,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            Row {
                TextButton(onClick = onRetry) { Text(if (recovery == null) "Retry" else "Resume") }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_error_dismiss)) }
            }
        }
    }
}

// Copies through the system clipboard. The label is also the accessibility name, so a
// screen reader says what the button does rather than repeating the code.
private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Rivet", text))
}

@Composable
private fun CopyTextButton(text: String, label: String) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(1500); copied = false }
    }
    TextButton(onClick = { copyToClipboard(context, text); copied = true }) {
        Text(if (copied) "Copied" else label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ErrorRow(error: String, onDismiss: (() -> Unit)?, actionLabel: String?, onAction: (() -> Unit)?,
                     onDiscard: (() -> Unit)? = null, blockedReason: String? = null, details: String? = null,
                     onOpenAlarmSettings: (() -> Unit)? = null, onDiscardAlarm: (() -> Unit)? = null) {
    var showDetails by remember(details) { mutableStateOf(false) }
    var confirmDiscard by remember(error, details) { mutableStateOf(false) }
    if (confirmDiscard && onDiscardAlarm != null) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard this alarm?") },
            text = { Text("You won't be able to resume it, and any staged next alarm will be canceled. The chat and completed work will stay.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDiscardAlarm() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep alarm") } },
        )
    }
    if (showDetails && details != null) {
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text("Request details") },
            text = { Text(displaySafeText(details), Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { copyToClipboard(context, details) }) { Text("Copy") } },
            dismissButton = { TextButton(onClick = { showDetails = false }) { Text("Close") } },
        )
    }
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(6.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            // Since F1 the banner can carry the provider's own words, which are untrusted text
            // like any other: a bidi control inside them reorders the line around Rivet's own
            // sentence. Every other foreign string on screen goes through displaySafeText.
            Text(displaySafeText(error),
                modifier = if (details == null) Modifier else Modifier.fillMaxWidth()
                    .clickable(onClickLabel = "Show request details") { showDetails = true },
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium)
            if (onDiscard != null) TextButton(onClick = onDiscard) { Text("Discard pending changes") }
            if (onOpenAlarmSettings != null) TextButton(onClick = onOpenAlarmSettings) { Text("Open Settings") }
            if (blockedReason != null) Text(blockedReason, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer)
            Row {
                if (details != null) TextButton(onClick = { showDetails = true }) { Text("Details") }
                if (onAction != null && actionLabel != null)
                    TextButton(onClick = onAction, enabled = blockedReason == null) { Text(actionLabel) }
                if (onDismiss != null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_error_dismiss)) }
                if (onDiscardAlarm != null) TextButton(onClick = { confirmDiscard = true }) { Text("Discard alarm") }
            }
        }
    }
}

// Drafts are a small String map, so a map saver keeps them across process death without
// a bespoke encoding: every key and value is a String, which is what a Bundle can hold.
private val DRAFT_SAVER: Saver<Map<String, String>, Any> = mapSaver(
    save = { drafts -> drafts },
    restore = { saved -> saved.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap() },
)

internal fun isGoalCommand(text: String): Boolean = SlashCommands.builtIn(text) == SlashAction.Goal

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InputBar(streaming: Boolean, ready: Boolean, composerAckCount: Long, autonomyMode: AutonomyMode,
                     commandAckCount: Long = 0,
                     error: String?, notice: String?, sessionId: String?,
                     sharedDraft: SharedDraft? = null,
                     attachments: List<ComposerAttachment>,
                     onStageAttachments: (String?, List<android.net.Uri>, Boolean, File?) -> Unit,
                     onDropAttachment: (String) -> Unit,
                     onPickerUnavailable: () -> Unit,
                     skills: List<Skill> = emptyList(),
                     packs: List<PackChoice> = emptyList(),
                     onPickPack: suspend (PackChoice) -> Boolean = { false },
                     onPickSkill: (Skill) -> Unit = {},
                     onRequestSkills: suspend () -> Unit = {},
                     folderName: String?, folderPath: String?,
                     onOpenProjects: () -> Unit,
                     selector: (@Composable () -> Unit)? = null,
                     presetControl: (@Composable () -> Unit)? = null,
                     contextReading: ContextMeterReading? = null,
                     onOpenCurrentState: () -> Unit,
                     onOpenUsage: () -> Unit,
                     onSend: (String) -> Boolean,
                     onCancel: () -> Unit, modifier: Modifier = Modifier) {
    // A draft belongs to the conversation it was typed in: switching away keeps it there and
    // never leaves text in the composer that would be sent to a different conversation. The
    // drafts live in one saveable map rather than in a rememberSaveable keyed by the session:
    // a keyed state reverts to its init value when the key changes, which would drop the text
    // on the way out and show an empty composer on the way back.
    var drafts by rememberSaveable(stateSaver = DRAFT_SAVER) {
        mutableStateOf(emptyMap<String, String>())
    }
    val draft = draftFor(drafts, sessionId)
    var attachmentsOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    val pickAttachment = rememberComposerPickers(sessionId, onStageAttachments, onPickerUnavailable)
    val importingAttachments = attachments.any { it.preparing }
    var appliedShares by rememberSaveable(stateSaver = DRAFT_SAVER) {
        mutableStateOf(emptyMap<String, String>())
    }
    LaunchedEffect(sharedDraft?.id) {
        if (sharedDraft != null && sharedDraft.id != draftFor(appliedShares, sessionId)) {
            val current = draftFor(drafts, sessionId)
            drafts = withDraft(drafts, sessionId,
                if (current.isBlank()) sharedDraft.text else "$current\n\n${sharedDraft.text}")
            appliedShares = withDraft(appliedShares, sessionId, sharedDraft.id)
        }
    }
    var pendingText by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    var submittedAt by rememberSaveable(sessionId) { mutableStateOf(0L) }
    val ackCount = composerAckCount + commandAckCount
    LaunchedEffect(ackCount, streaming, error, notice, sessionId) {
        if (pendingText != null && ackCount > submittedAt) {
            if (draft == pendingText) drafts = withDraft(drafts, sessionId, "")
            pendingText = null
        } else if (notice == "Rivet couldn't save the queued message. Send it again." ||
            notice == "No attachment finished importing." || !streaming && (error != null || notice != null)) {
            pendingText = null
        }
    }
    fun canSubmit(text: String): Boolean =
        (text.isNotBlank() || attachments.isNotEmpty()) && pendingText == null
    val canSend = canSubmit(draft)
    val submit = {
        val latest = draftFor(drafts, sessionId)
        val allowed = canSubmit(latest)
        val text = if (allowed && attachments.isNotEmpty() && latest.isBlank()) "" else draftToSend(latest, allowed)
        if (text != null) {
            pendingText = latest
            submittedAt = ackCount
            if (!onSend(text)) pendingText = null
        }
    }
    // The "/" picker only appears while the first token is still being typed; picking a
    // row just completes the text, and sending is what loads the skill.
    val pickerScope = rememberCoroutineScope()
    val commandQuery = skillCommandQuery(draft)
    val commandMatches = if (commandQuery == null) emptyList()
        else slashRows(skills, commandQuery, compactEnabled = compactRowEnabled(streaming), autonomyMode = autonomyMode, packs = packs)
    var dismissedCommand by rememberSaveable { mutableStateOf<String?>(null) }
    val showCommands = commandQuery != null && dismissedCommand != draft && commandMatches.isNotEmpty()
    LaunchedEffect(commandQuery != null) {
        if (commandQuery != null) onRequestSkills() else dismissedCommand = null
    }
    BackHandler(enabled = showCommands) { dismissedCommand = draft }
    var field by rememberSaveable(sessionId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(draft, TextRange(draft.length)))
    }
    val editing = if (field.text == draft) field else TextFieldValue(draft, TextRange(draft.length))
    val updateField: (TextFieldValue) -> Unit = {
        field = it
        drafts = withDraft(drafts, sessionId, it.text)
    }
    var focused by remember { mutableStateOf(false) }
    val palette = composerPalette()
    val composerEdge by animateColorAsState(
        if (focused) palette.accent.copy(alpha = .7f) else palette.edge,
        animationSpec = rivetMotionSpec(RivetMotion.FOCUS_MS),
        label = "Composer focus",
    )
    val sendInteraction = remember { MutableInteractionSource() }
    val pressingSend by sendInteraction.collectIsPressedAsState()
    val sendScale by animateFloatAsState(if (pressingSend) 0.91f else 1f,
        animationSpec = rivetMotionSpec(RivetMotion.FOCUS_MS), label = "Send press")
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp)
        .dismissOnEscape(showCommands) { dismissedCommand = draft }) {
        if (showCommands) {
            val progress = entryProgress(Unit, animate = true, duration = RivetMotion.PAGE_MS)
            Box(Modifier.weight(1f, fill = false).clipToBounds()) {
                Box(Modifier.panelEntry(progress)) {
                    SlashCommandPanel(commandMatches) { row ->
                        dismissedCommand = null
                        if (row.pack != null) {
                            pickerScope.launch {
                                if (onPickPack(row.pack) && draftFor(drafts, sessionId) == draft) {
                                    drafts = withDraft(drafts, sessionId, "")
                                }
                            }
                            return@SlashCommandPanel
                        }
                        val nextDraft = when (row.action) {
                            SlashAction.Goal -> "/goal "
                            null -> row.skill?.let {
                                onPickSkill(it)
                                "/${it.name} "
                            } ?: draft
                            else -> ""
                        }
                        drafts = withDraft(drafts, sessionId, nextDraft)
                        row.action?.takeUnless { it == SlashAction.Goal }?.let { onSend("/${it.token}") }
                    }
                }
            }
            Spacer(Modifier.padding(bottom = 6.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compactControls = maxWidth < 360.dp
            val showStop = streaming && draft.isBlank() && pendingText == null && attachments.isEmpty()
            val queueing = streaming && !showStop
            val presetWidth = (maxWidth * if (queueing) .23f else .30f).coerceAtMost(164.dp)
            // The 28 and 34 dp circles sit in 48 dp targets. Both share the card's 24 dp corner centre.
            Column {
                Surface(Modifier.fillMaxWidth().weight(1f, fill = false),
                    color = palette.card, contentColor = palette.ink,
                    shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, composerEdge)) {
                    Column {
                        if (attachments.isNotEmpty()) {
                            ComposerAttachmentStrip(attachments, sessionId, !streaming, onDropAttachment)
                        }
                        sharedDraft?.imageName?.let { name ->
                            Text("Attached image · $name", modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium)
                        }
                        BasicTextField(
                            value = editing,
                            onValueChange = updateField,
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).onFocusChanged { focused = it.isFocused }
                                .onPreviewKeyEvent { event ->
                                    if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                                    val native = event.nativeKeyEvent
                                    val action = composerEnter(
                                        hardware = native.flags and android.view.KeyEvent.FLAG_SOFT_KEYBOARD == 0,
                                        shift = event.isShiftPressed,
                                        shortcutModifier = event.isCtrlPressed || event.isMetaPressed || event.isAltPressed,
                                    )
                                    if (action == ComposerEnter.Edit) return@onPreviewKeyEvent false
                                    if (event.type == KeyEventType.KeyDown && native.repeatCount == 0) {
                                        when (action) {
                                            ComposerEnter.Send -> submit()
                                            ComposerEnter.Newline -> {
                                                val from = editing.selection.min
                                                val to = editing.selection.max
                                                updateField(TextFieldValue(editing.text.replaceRange(from, to, "\n"),
                                                    TextRange(from + 1)))
                                            }
                                            ComposerEnter.Edit -> Unit
                                        }
                                    }
                                    true
                                },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.ink),
                            cursorBrush = SolidColor(palette.accent),
                            decorationBox = { input ->
                                Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp,
                                    top = 12.dp, bottom = 16.dp)) {
                                    if (editing.text.isEmpty()) {
                                        Text("Ask Rivet…", style = MaterialTheme.typography.bodyLarge,
                                            color = palette.secondary)
                                    }
                                    input()
                                }
                            },
                            maxLines = 6,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                imeAction = ImeAction.Send,
                            ),
                            keyboardActions = KeyboardActions(onSend = { submit() }),
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                val canAttach = ready && !streaming && !importingAttachments
                                val plus = Modifier.size(28.dp).background(palette.selector, CircleShape).padding(4.dp)
                                val tint = palette.ink.copy(alpha = if (canAttach) 1f else .5f)
                                IconButton(onClick = { attachmentsOpen = true }, enabled = canAttach,
                                    modifier = Modifier.size(48.dp)) {
                                    Icon(painterResource(R.drawable.ic_add), "Attachments", plus, tint)
                                }
                                if (attachmentsOpen) {
                                    AttachmentSheet(0.dp, onDismiss = { attachmentsOpen = false },
                                        onPick = pickAttachment)
                                }
                            }
                            Box(Modifier.widthIn(max = presetWidth)) { presetControl?.invoke() }
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                selector?.invoke()
                            }
                            if (queueing) {
                                IconButton(onClick = onCancel) {
                                    Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.chat_stop))
                                }
                            }
                            val enabled = showStop || canSend
                            IconButton(onClick = { if (showStop) onCancel() else submit() },
                                enabled = enabled, interactionSource = sendInteraction,
                                modifier = Modifier.size(48.dp)) {
                                Icon(painterResource(if (showStop) R.drawable.ic_stop else R.drawable.ic_send),
                                    stringResource(if (showStop) R.string.chat_stop else R.string.chat_send),
                                    modifier = Modifier.size(34.dp).graphicsLayer {
                                        scaleX = sendScale
                                        scaleY = sendScale
                                        alpha = if (enabled) 1f else .4f
                                    }.background(palette.accent, CircleShape).padding(if (showStop) 2.dp else 6.dp),
                                    tint = Color.White)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                        ComposerContextActions(contextReading, onOpenCurrentState, onOpenUsage)
                    }
                    WorkingFolder(folderName, folderPath, onOpenProjects, compact = compactControls)
                }
            }
        }
    }
}
