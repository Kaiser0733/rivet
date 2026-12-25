package com.kaiser.rivet.ui.provider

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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.browser.BrowserBackend
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.ui.RivetMotion
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.browser.findActivity
import com.kaiser.rivet.ui.rivetMotionSpec
import kotlinx.coroutines.launch

internal fun browserBackendSummary(backend: BrowserBackend): String = when (backend) {
    BrowserBackend.BUILT_IN -> "Using the built-in browser"
    BrowserBackend.COMPANION -> "Using Rivet Browser"
    BrowserBackend.DISABLED -> "Browsing is off"
}

@Composable
internal fun BrowserDetail(chat: ChatViewModel?) {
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
        val companion = choice.backend == BrowserBackend.COMPANION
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
                    title = if (companion) "Using Rivet Browser" else "Use Rivet Browser",
                    detail = "Agent tools drive Rivet Browser. You can take control in the app.",
                    selected = companion,
                    enabled = !checking,
                ) { action { chat.chooseBrowser(BrowserBackend.COMPANION) } }
            }
        }
        Text("Switching closes open pages. Tabs and logins stay separate.",
            Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (companion) {
            RivetOutlinedButton(onClick = { action { chat.openCompanion(activity) } },
                enabled = !checking, modifier = Modifier.fillMaxWidth()) { Text("Open Rivet Browser") }
        }
        TextButton(onClick = { action { chat.browserRouter.checkStatus() } }, enabled = !checking) {
            Text(if (checking) "Checking…" else "Check Rivet Browser")
        }
        message?.let { Text(it, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium) }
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
