package com.bollshii.droidplay

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val colors = darkColorScheme(
    primary = Color(0xFF8C7CFF),
    onPrimary = Color(0xFF14102E),
    secondary = Color(0xFF5ED3B4),
    background = Color(0xFF0F1016),
    surface = Color(0xFF191B24),
    surfaceVariant = Color(0xFF232634),
    onSurface = Color(0xFFE8E8F0),
    onSurfaceVariant = Color(0xFFB3B5C6),
)

@Composable
fun PlayTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, content = content)
