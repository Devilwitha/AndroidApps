package com.bollshii.droidagent.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

/** One dark, terminal-like look for the whole app, matching the chat. */
private val TermColors = darkColorScheme(
    primary = Term.accent,
    onPrimary = Term.bg,
    primaryContainer = Term.accent.copy(alpha = 0.25f),
    onPrimaryContainer = Term.text,
    secondaryContainer = Term.accent.copy(alpha = 0.22f),
    onSecondaryContainer = Term.text,
    background = Term.bg,
    onBackground = Term.text,
    surface = Term.bg,
    onSurface = Term.text,
    surfaceVariant = Term.surface,
    onSurfaceVariant = Term.dim,
    surfaceContainer = Term.surface,
    surfaceContainerHigh = Term.surface,
    surfaceContainerHighest = Term.surface,
    surfaceContainerLow = Term.bg,
    outline = Term.border,
    outlineVariant = Term.border,
    error = Term.red,
    tertiary = Term.code,
)

@Composable
fun DroidAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = TermColors, content = content)
}
