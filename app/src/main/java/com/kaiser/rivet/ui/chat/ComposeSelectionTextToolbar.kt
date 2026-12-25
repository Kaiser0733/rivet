package com.kaiser.rivet.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo

/**
 * Modal Compose Dialog windows can report `isWindowFocused = false` when their content is
 * composed into a separate window while the IME is active. CoreTextField gates its selection
 * toolbar and handles on `LocalWindowInfo.current.isWindowFocused`, so long-press shows the
 * platform Paste menu but its callback never completes. A modal dialog owns input while shown;
 * report window focus for its text fields so the platform menu's Paste callback runs.
 */
@Composable
internal fun ProvideRivetTextToolbar(content: @Composable () -> Unit) {
    val windowInfo = remember {
        object : WindowInfo {
            override val isWindowFocused: Boolean = true
        }
    }
    CompositionLocalProvider(LocalWindowInfo provides windowInfo, content = content)
}
