package com.kaiser.rivet.ui.history

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.focusable
import com.kaiser.rivet.ui.utilityClick
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ConversationActivity
import com.kaiser.rivet.ui.workspaceFolderPath
import com.kaiser.rivet.ui.RivetLayout

private const val DISCORD_INVITE = "https://discord.gg/ZKx6mtDHNn"

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RivetSidebar(
    viewModel: ChatViewModel,
    profileInitial: String?,
    drawerOpen: Boolean,
    onNavigate: () -> Unit,
    onOpenProjects: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenChess: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenSettings: () -> Unit,
    onBuyMeCoffee: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val shortcuts = listOf(Triple("Tools", R.drawable.ic_tools, onOpenTools),
        Triple("Browser", R.drawable.ic_web, onOpenBrowser),
        Triple("Chess", R.drawable.ic_chess, onOpenChess),
        Triple("Models", R.drawable.ic_models, onOpenModels))
    val openEnabled = state.ready && !state.projectLoading && !state.undoing && !state.recoveringProjectChanges
    val actionsEnabled = openEnabled && !state.streaming
    var searching by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var managingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    val resetActions = {
        managingId = null
        editTitle = null
        confirmingDelete = false
    }
    val searchFocus = remember { FocusRequester() }
    val sidebarFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(searching, drawerOpen) {
        if (searching && drawerOpen) {
            searchFocus.requestFocus()
            keyboard?.show()
        } else if (drawerOpen) {
            sidebarFocus.requestFocus()
        } else if (searching) {
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    val rows = state.sessions.filter { session ->
        session.hasMessages && session.title.contains(search.trim(), ignoreCase = true)
    }

    Column(Modifier.fillMaxSize().focusRequester(sidebarFocus).focusable()
        .imePadding().padding(horizontal = RivetLayout.pageGutter)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(32.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.sidebar_rivet_mark), contentDescription = null,
                    modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.size(10.dp))
            Text("RIVET", Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.1.sp))
            IconButton(onClick = { openDiscordInvite(context) }, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_discord), "Discord")
            }
            IconButton(onClick = {
                searching = !searching
                if (!searching) {
                    search = ""
                    focus.clearFocus()
                    keyboard?.hide()
                }
            }) {
                Icon(painterResource(if (searching) R.drawable.ic_close else R.drawable.ic_search),
                    if (searching) "Close search" else "Search chats")
            }
        }
        if (searching) {
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp)
                .focusRequester(searchFocus),
                placeholder = { Text("Search chats") }, singleLine = true)
        }
        SidebarLink("Settings", R.drawable.ic_settings, onOpenSettings)
        LazyColumn(Modifier.weight(1f)) {
            item(key = "sidebar-links") {
                Surface(onClick = onOpenProjects, modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.small) {
                    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_folder), null)
                        Column(Modifier.weight(1f)) {
                            Text(state.projectName ?: "Choose a working folder",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            workspaceFolderPath(state.projectIdentity)?.let {
                                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Icon(painterResource(R.drawable.ic_chevron_right), "Change working folder")
                    }
                }
                Spacer(Modifier.size(8.dp))
                if (landscape) {
                    shortcuts.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth()) {
                            pair.forEach { (label, icon, open) ->
                                SidebarLink(label, icon, open, Modifier.weight(1f), compact = true)
                            }
                        }
                    }
                } else shortcuts.forEach { (label, icon, open) -> SidebarLink(label, icon, open) }
                SidebarLink("Buy Me a Coffee", rememberVectorPainter(CoffeeCup), onBuyMeCoffee)
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (landscape && rows.isNotEmpty()) item(key = "recents-heading") {
                Text("Recents", modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (rows.isEmpty()) item {
                Text(if (search.isBlank()) "Your chats will appear here." else "No matching chats.",
                    Modifier.padding(vertical = 14.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
            items(rows, key = { it.id }) { session ->
                val current = session.id == state.currentSessionId
                Row(Modifier.fillMaxWidth()
                    .background(if (current) MaterialTheme.colorScheme.surfaceContainer else
                        MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.small)
                    .combinedClickable(
                        enabled = openEnabled,
                        onClick = {
                            resetActions()
                            viewModel.resumeSession(session.id)
                            onNavigate()
                        },
                        onLongClickLabel = "Manage chat",
                        onLongClick = if (actionsEnabled) ({ resetActions(); managingId = session.id }) else null,
                    ).heightIn(min = 50.dp).padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (session.pinned) Icon(painterResource(R.drawable.ic_pin_filled), "Pinned", Modifier.size(16.dp))
                    Text(session.title.replace("New session", "New conversation"), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val activity = when (state.conversationActivity[session.id]) {
                        ConversationActivity.Running -> "Running"
                        ConversationActivity.NeedsApproval -> "Needs approval"
                        ConversationActivity.FinishedUnseen -> "Finished"
                        null -> null
                    }
                    if (activity != null) Text(activity, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                    Text(relativeRecency(session.updatedAt), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (managingId == session.id) {
                    when {
                        confirmingDelete -> Column(Modifier.padding(8.dp)) {
                            Text("Delete this chat? Project files stay where they are.")
                            Row {
                                TextButton(onClick = resetActions) { Text("Cancel") }
                                TextButton(enabled = actionsEnabled, onClick = {
                                    viewModel.deleteSession(session.id)
                                    resetActions()
                                }) { Text("Delete chat") }
                            }
                        }
                        editTitle != null -> Column(Modifier.padding(8.dp)) {
                            OutlinedTextField(editTitle.orEmpty(), { editTitle = it },
                                label = { Text("Chat name") }, singleLine = true)
                            Row {
                                TextButton(onClick = resetActions) { Text("Cancel") }
                                TextButton(enabled = actionsEnabled && !editTitle.isNullOrBlank(), onClick = {
                                    viewModel.renameSession(session.id, editTitle.orEmpty())
                                    resetActions()
                                }) { Text("Save") }
                            }
                        }
                        else -> Row {
                            TextButton(onClick = {
                                viewModel.setSessionPinned(session.id, !session.pinned)
                                resetActions()
                            }, enabled = actionsEnabled) { Text(if (session.pinned) "Unpin" else "Pin") }
                            TextButton(onClick = { editTitle = session.title }, enabled = actionsEnabled) { Text("Rename") }
                            TextButton(onClick = { confirmingDelete = true }, enabled = actionsEnabled) { Text("Delete") }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { viewModel.newSession(); onNavigate() }, enabled = openEnabled,
                shape = MaterialTheme.shapes.small) {
                Text("New chat")
            }
            Surface(onClick = onOpenSettings,
                modifier = Modifier.size(RivetLayout.controlSize).semantics { contentDescription = "Settings" },
                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Box(contentAlignment = Alignment.Center) {
                    if (profileInitial != null) Text(profileInitial, style = MaterialTheme.typography.titleMedium)
                    else Icon(painterResource(R.drawable.ic_profile), null, Modifier.size(22.dp))
                }
            }
        }
    }
}

private fun openDiscordInvite(context: Context) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(DISCORD_INVITE))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.support_no_browser, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.support_no_browser, Toast.LENGTH_SHORT).show()
    }
}

private val CoffeeCup = ImageVector.Builder("Coffee cup", 24.dp, 24.dp, 24f, 24f)
    .addPath(PathParser().parsePathString(
        "M4,8h13v4a6.5,6.5 0,0 1,-13 0z M17,9h2a2.5,2.5 0,0 1,0 5h-2 M3,21h15 M8,3v2 M13,3v2",
    ).toNodes(), stroke = SolidColor(Color.White), strokeLineWidth = 1.65f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    .build()

@Composable
private fun SidebarLink(label: String, icon: Int, onClick: () -> Unit,
                        modifier: Modifier = Modifier, compact: Boolean = false) =
    SidebarLink(label, painterResource(icon), onClick, modifier, compact)

@Composable
private fun SidebarLink(label: String, icon: Painter, onClick: () -> Unit,
                        modifier: Modifier = Modifier, compact: Boolean = false) {
    Row(modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = if (compact) 4.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 14.dp)) {
        Icon(icon, null, Modifier.size(if (compact) 16.dp else 22.dp))
        Text(label, style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun relativeRecency(updatedAt: Long): String {
    val recency = chatRecency(updatedAt, System.currentTimeMillis())
    return when (recency.unit) {
        RecencyUnit.Now -> stringResource(R.string.sidebar_just_now)
        RecencyUnit.Minute -> pluralStringResource(R.plurals.sidebar_minutes_ago, recency.count, recency.count)
        RecencyUnit.Hour -> pluralStringResource(R.plurals.sidebar_hours_ago, recency.count, recency.count)
        RecencyUnit.Day -> pluralStringResource(R.plurals.sidebar_days_ago, recency.count, recency.count)
    }
}
