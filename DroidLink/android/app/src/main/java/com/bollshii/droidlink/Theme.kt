package com.bollshii.droidlink

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val colors = darkColorScheme(
    primary = Color(0xFF8C7CFF),
    onPrimary = Color(0xFF14102E),
    secondary = Color(0xFF5ED3B4),
    background = Color(0xFF0F1016),
    onBackground = Color(0xFFE8E8F0),
    surface = Color(0xFF191B24),
    surfaceVariant = Color(0xFF232634),
    onSurface = Color(0xFFE8E8F0),
    onSurfaceVariant = Color(0xFFB3B5C6),
    error = Color(0xFFE5484D),
    onError = Color.White,
)

/** Dark theme; the Surface gives text outside cards its light colour (otherwise black on the dark background). */
@Composable
fun LinkTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors) {
    Surface(color = colors.background, contentColor = colors.onBackground, content = content)
}
