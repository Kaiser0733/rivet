package com.kaiser.rivet.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

// Scoped to the input card. The rest of the screen keeps Rivet's theme.
internal class ComposerPalette(
    val card: Color,
    val selector: Color,
    val ink: Color,
    val secondary: Color,
    val caption: Color,
    val accent: Color,
    val edge: Color,
)

private val light = ComposerPalette(
    card = Color.White,
    selector = Color(0xFFF5F6F7),
    ink = Color(0xFF0F1115),
    secondary = Color(0xFF61666B),
    caption = Color(0xFFADB2B8),
    accent = Color(0xFF4176E6),
    edge = Color.Black.copy(alpha = .10f),
)

private val dark = ComposerPalette(
    card = Color(0xFF2C2C2E),
    selector = Color(0xFF353638),
    ink = Color(0xFFF9FAFB),
    secondary = Color(0xFFCFD3D6),
    caption = Color(0xFF81858C),
    accent = Color(0xFF7AAAFF),
    edge = Color.White.copy(alpha = .12f),
)

@Composable
internal fun composerPalette() = if (MaterialTheme.colorScheme.background.luminance() < .5f) dark else light
