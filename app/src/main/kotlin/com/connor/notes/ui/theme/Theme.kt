package com.connor.notes.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// From the original's theme.dart: material.io scheme for primary #006058.
val NotesPrimary = Color(0xFF006058)
val NotesPrimaryContainer = Color(0xFF00352F)
// Secondary accent — green (was the original's orange #FF6E40).
val NotesSecondary = Color(0xFF2E7D32)
val NotesSecondaryContainer = Color(0xFF1B5E20)

private val LightColors = lightColorScheme(
    primary = NotesPrimary,
    onPrimary = Color.White,
    primaryContainer = NotesPrimaryContainer,
    onPrimaryContainer = Color.White,
    secondary = NotesSecondary,
    onSecondary = Color.White,
    secondaryContainer = NotesSecondaryContainer,
    onSecondaryContainer = Color.White,
)
private val DarkColors = darkColorScheme(
    primary = NotesPrimary,
    onPrimary = Color.White,
    primaryContainer = NotesPrimaryContainer,
    onPrimaryContainer = Color.White,
    secondary = NotesSecondary,
    onSecondary = Color.White,
    secondaryContainer = NotesSecondaryContainer,
    onSecondaryContainer = Color.White,
)

val NotesTypography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp),
)

@Composable
fun NotesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = NotesTypography,
        content = content,
    )
}
