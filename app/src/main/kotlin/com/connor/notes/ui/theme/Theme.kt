package com.connor.notes.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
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

/**
 * Modus Operandi (light) — port of Protesilaos Stavrou's high-contrast,
 * WCAG-AAA Emacs theme (Emacs 30 built-in `modus-operandi`). Values are
 * lifted verbatim from its palette. Used when the phone's accessibility
 * grayscale mode is on: hue is invisible there, so what carries readability
 * is Modus's pure-white background, pure-black text, and #f2f2f2/#e0e0e0
 * surface ramp.
 */
private val ModusOperandiColors = lightColorScheme(
    // bg-main #ffffff, fg-main #000000, accents blue/cyan/magenta/red.
    primary = Color(0xFF0031A9),           // blue
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCCDFFF),  // bg-blue-subtle
    onPrimaryContainer = Color(0xFF0031A9),
    secondary = Color(0xFF005E8B),         // cyan
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFBFEFFF), // bg-cyan-subtle
    onSecondaryContainer = Color(0xFF005077), // cyan-faint
    tertiary = Color(0xFF721045),          // magenta
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDDFF), // bg-magenta-subtle
    onTertiaryContainer = Color(0xFF8F0075), // magenta-warmer
    background = Color(0xFFFFFFFF),        // bg-main
    onBackground = Color(0xFF000000),      // fg-main
    surface = Color(0xFFFFFFFF),           // bg-main
    onSurface = Color(0xFF000000),         // fg-main
    surfaceVariant = Color(0xFFF2F2F2),    // bg-dim
    onSurfaceVariant = Color(0xFF3F3F3F),  // near-black (grayscale-tuned)
    surfaceDim = Color(0xFFF2F2F2),        // bg-dim
    surfaceBright = Color(0xFFFFFFFF),     // bg-main
    surfaceContainerLowest = Color(0xFFFFFFFF), // bg-main
    surfaceContainerLow = Color(0xFFF2F2F2),    // bg-dim
    surfaceContainer = Color(0xFFF2F2F2),       // bg-dim
    surfaceContainerHigh = Color(0xFFE0E0E0),   // bg-inactive
    surfaceContainerHighest = Color(0xFFC4C4C4), // bg-active
    outline = Color(0xFF787878),           // border (darkened for grayscale)
    outlineVariant = Color(0xFFE0E0E0),    // bg-inactive
    error = Color(0xFFA60000),             // red
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFCFBF),    // bg-red-subtle
    onErrorContainer = Color(0xFF972500),  // red-warmer
    inverseSurface = Color(0xFF000000),    // fg-main
    inverseOnSurface = Color(0xFFFFFFFF),  // bg-main
    inversePrimary = Color(0xFF2FAFFF),    // modus-vivendi blue
    scrim = Color(0xFF000000),
)

/**
 * Modus Vivendi (dark) — the dark counterpart, ported verbatim from Emacs
 * 30's built-in `modus-vivendi`. Pure-black background, white text, and a
 * #1e1e1e/#303030/#535353 surface ramp.
 */
private val ModusVivendiColors = darkColorScheme(
    primary = Color(0xFF2FAFFF),           // blue
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF1640B0),  // bg-blue-intense
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFF00D3D0),         // cyan
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF004065), // bg-cyan-subtle
    onSecondaryContainer = Color(0xFF9AC8E0), // cyan-faint
    tertiary = Color(0xFFFEACD0),          // magenta
    onTertiary = Color(0xFF000000),
    tertiaryContainer = Color(0xFF7030AF), // bg-magenta-intense
    onTertiaryContainer = Color(0xFFFFFFFF),
    background = Color(0xFF000000),        // bg-main
    onBackground = Color(0xFFFFFFFF),      // fg-main
    surface = Color(0xFF000000),           // bg-main
    onSurface = Color(0xFFFFFFFF),         // fg-main
    surfaceVariant = Color(0xFF1E1E1E),    // bg-dim
    onSurfaceVariant = Color(0xFFC6C6C6),  // near-white (grayscale-tuned)
    surfaceDim = Color(0xFF1E1E1E),        // bg-dim
    surfaceBright = Color(0xFF535353),     // bg-active
    surfaceContainerLowest = Color(0xFF000000), // bg-main
    surfaceContainerLow = Color(0xFF1E1E1E),    // bg-dim
    surfaceContainer = Color(0xFF1E1E1E),       // bg-dim
    surfaceContainerHigh = Color(0xFF303030),   // bg-inactive
    surfaceContainerHighest = Color(0xFF535353), // bg-active
    outline = Color(0xFF7A7A7A),           // border (brightened for grayscale)
    outlineVariant = Color(0xFF303030),    // bg-inactive
    error = Color(0xFFFF5F59),             // red
    onError = Color(0xFF000000),
    errorContainer = Color(0xFF9D1F1F),    // bg-red-intense
    onErrorContainer = Color(0xFFFFFFFF),
    inverseSurface = Color(0xFFFFFFFF),    // fg-main
    inverseOnSurface = Color(0xFF000000),  // bg-main
    inversePrimary = Color(0xFF0031A9),    // modus-operandi blue
    scrim = Color(0xFF000000),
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

/** Whether the high-contrast (Modus) palette is active — provided by [NotesTheme]. */
val LocalHighContrast = staticCompositionLocalOf { false }

/** Whether the theme is dark, as resolved from the theme-mode pref — provided by [NotesTheme]. */
val LocalDarkTheme = staticCompositionLocalOf { false }

@Composable
fun NotesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    highContrast: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = when {
        highContrast && darkTheme -> ModusVivendiColors
        highContrast -> ModusOperandiColors
        darkTheme -> DarkColors
        else -> LightColors
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalHighContrast provides highContrast,
        LocalDarkTheme provides darkTheme,
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = NotesTypography,
            content = content,
        )
    }
}
