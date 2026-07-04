package com.connor.notes.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val NotesScheme = darkColorScheme(
    primary = Color(0xFFB8C5D6),
    onPrimary = Color.Black,
    surface = Color(0xFF10151C),
    onSurface = Color(0xFFE0E6ED),
    surfaceVariant = Color(0xFF1B232D),
    onSurfaceVariant = Color(0xFF9BA6B2),
)

@Composable
fun NotesTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NotesScheme,
        content = content,
    )
}
