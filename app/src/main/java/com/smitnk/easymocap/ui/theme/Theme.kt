package com.smitnk.easymocap.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val EasyMocapDarkScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF06202C),
    primaryContainer = Color(0xFF0F2C3F),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF052E1E),
    secondaryContainer = Color(0xFF133A2E),
    onSecondaryContainer = Color(0xFFD1FAE5),
    background = Color(0xFF0B1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF121A24),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF1B2635),
    onSurfaceVariant = Color(0xFFB8C7D9)
)

@Composable
fun EasyMocapTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EasyMocapDarkScheme,
        content = content
    )
}
