package com.kaiser.rivet.ui.provider

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.kaiser.rivet.R
import com.kaiser.rivet.browser.BrowserBackend
import com.kaiser.rivet.browser.FirefoxRelayManager
import com.kaiser.rivet.browser.FirefoxRelayState
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.ui.RivetMotion
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.browser.findActivity
import com.kaiser.rivet.ui.rivetMotionSpec
import kotlinx.coroutines.launch

internal const val FIREFOX_EXTENSION_URL = "https://github.com/Kaiser0733/rivet/tree/main/firefox-extension"

internal fun browserBackendSummary(backend: BrowserBackend): String = when (backend) {
    BrowserBackend.BUILT_IN -> "Using the built-in browser"
    BrowserBackend.FIREFOX -> "Using Firefox"
    BrowserBackend.DISABLED -> "Browsing is off"
}

@Composable
internal fun BrowserDetail(chat: ChatViewModel?) {
    if (chat == null) {
        Text("Open Settings from a chat to choose your browser.")
        return
    }
    val choice by chat.browserRouter.current.collectAsState()
    val relay by FirefoxRelayManager.state.collectAsState()
    val activity = LocalContext.current.findActivity()
    val context = LocalContext.current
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
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    DisposableEffect(choice.backend, lifecycle, context) {
        if (choice.backend != BrowserBackend.FIREFOX) {
            onDispose {}
        } else {
            var held = lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
            fun hold() {
                if (!held) {
                    held = true
                    FirefoxRelayManager.beginUse(context)
                }
            }
            if (held) FirefoxRelayManager.beginUse(context)
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> hold()
                    Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> if (held) {
                        held = false
                        FirefoxRelayManager.endUse()
                    }
                    else -> Unit
                }
            }
            lifecycle?.addObserver(observer)
            onDispose {
                if (held) FirefoxRelayManager.endUse()
                lifecycle?.removeObserver(observer)
            }
        }
    }
    DetailScroll {
        val firefox = choice.backend == BrowserBackend.FIREFOX
        if (choice.backend == BrowserBackend.DISABLED) {
            Text("Browsing is off", Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.titleSmall)
        }
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.selectableGroup().padding(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BrowserOption(
                    title = if (choice.builtIn) "Using the built-in browser" else "Use built-in browser",
                    detail = "Agent tools work here.",
                    selected = choice.builtIn,
                    enabled = !checking,
                ) { action { chat.chooseBrowser(BrowserBackend.BUILT_IN) } }
                BrowserOption(
                    title = if (firefox) "Using Firefox" else "Use Firefox",
                    detail = "Agent tools drive Firefox through the extension relay.",
                    selected = firefox,
                    enabled = !checking,
                ) { action { chat.chooseBrowser(BrowserBackend.FIREFOX) } }
            }
        }
        Text("Switching closes open pages. Tabs and logins stay separate.",
            Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (firefox) {
            FirefoxRelayCard(
                relay = relay,
                busy = checking,
                onNewCode = { action { chat.newFirefoxPairingCode()?.let { "New pairing code ready." } } },
                onRetryRelay = { chat.ensureFirefoxRelay() },
                onRevoke = { action { chat.revokeFirefoxPairing(); "Firefox pairing revoked. Enter the new code in Firefox." } },
                onGetExtension = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FIREFOX_EXTENSION_URL)))
                    }.onFailure { message = "Open $FIREFOX_EXTENSION_URL in a browser for the extension." }
                },
            )
        }
        TextButton(onClick = { action { chat.browserRouter.checkStatus() } }, enabled = !checking) {
            Text(if (checking) "Checking…" else "Check Firefox")
        }
        message?.let { Text(it, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium) }
        if (firefox && activity == null) {
            Text("Firefox pairing stays active while Rivet is open.",
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FirefoxRelayCard(
    relay: FirefoxRelayState,
    busy: Boolean,
    onNewCode: () -> Unit,
    onRetryRelay: () -> Unit,
    onRevoke: () -> Unit,
    onGetExtension: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                relay.connected -> {
                    Text("Firefox connected", style = MaterialTheme.typography.titleSmall)
                    Text("Agent tools open tabs in Firefox. Your own tabs stay separate.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    relay.profile?.takeIf { it.isNotBlank() }?.let {
                        Text("Profile: $it", style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    RivetOutlinedButton(onClick = onRevoke, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Revoke pairing")
                    }
                }
                relay.paired -> {
                    Text("Firefox paired, waiting for connection", style = MaterialTheme.typography.titleSmall)
                    Text("Open Firefox with the Rivet Relay extension. It reconnects automatically.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    RivetOutlinedButton(onClick = onRevoke, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Revoke pairing")
                    }
                }
                relay.port == 0 -> {
                    Text("Starting local relay…", style = MaterialTheme.typography.titleSmall)
                    Text("Rivet listens on 127.0.0.1 only while Firefox is selected.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    RivetOutlinedButton(onClick = onRetryRelay, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Retry relay")
                    }
                }
                else -> {
                    Text("Pair Firefox", style = MaterialTheme.typography.titleSmall)
                    relay.code?.let { code ->
                        Text("Pairing code", style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                        SelectionContainer {
                            Text(code, style = MaterialTheme.typography.headlineSmall,
                                color = colors.onSurface)
                        }
                        Text("1. Install the Rivet Relay extension in Firefox.\n" +
                            "2. Open Firefox → Extensions → Rivet Relay → Options and enter this code.",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        RivetOutlinedButton(onClick = onGetExtension, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("Get extension")
                        }
                        TextButton(onClick = onNewCode, enabled = !busy) { Text("New pairing code") }
                    } ?: Text("Creating pairing code…", style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
            if (relay.port > 0) {
                Text("Local relay: 127.0.0.1:${relay.port}", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun BrowserOption(title: String, detail: String, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (selected) colors.secondaryContainer else Color.Transparent,
        animationSpec = rivetMotionSpec(RivetMotion.FOCUS_MS), label = "Selected browser",
    )
    val ink = if (selected) colors.onSecondaryContainer else colors.onSurface
    Surface(shape = MaterialTheme.shapes.medium, color = background, contentColor = ink) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) {
                    if (!selected) choose()
                }.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = if (selected) ink else colors.onSurfaceVariant)
            }
            if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp))
        }
    }
}
