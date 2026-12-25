package com.kaiser.rivet.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo

/**
 * Modal Compose Dialog windows can report `isWindowFocused = false` while their content is
 * composed into a separate window with the IME active. CoreTextField gates its selection
 * toolbar and handles on `LocalWindowInfo.current.isWindowFocused`; a modal dialog owns input
 * while shown, so report window focus for its text fields.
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
