package com.connor.notes.ui.document

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/**
 * The Org Mode document color theme — a faithful Kotlin port of
 * `the upstream Flutter package`'s `OrgThemeData` (lib/src/theme.dart), which itself mirrors
 * the faces used by Emacs Org Mode. the original app renders with these exact colors, so
 * to make this viewer visually identical we use the same ARGB constants for
 * light and dark backgrounds.
 *
 * Source: github.com/amake/the upstream Flutter package `lib/src/theme.dart`.
 */
data class OrgColors(
    val levelColors: List<Color>,
    val todoColor: Color,
    val doneColor: Color,
    val priorityColor: Color,
    val drawerColor: Color,
    val dateColor: Color,
    val codeColor: Color,
    val linkColor: Color,
    val metaColor: Color,
    val infoColor: Color,
    val macroColor: Color,
    val tableColor: Color,
    val keywordColor: Color,
    val highlightColor: Color,
    val footnoteColor: Color,
    val citationColor: Color,
) {
    /** the upstream Flutter package: `levelColor(level) = levelColors[level % len]`, called with
     *  `headline.level - 1` → so headline level 1 → index 0 (blue, light). */
    fun levelColor(level: Int): Color {
        if (levelColors.isEmpty()) return Color.Unspecified
        return levelColors[((level - 1).coerceAtLeast(0)) % levelColors.size]
    }

    companion object {
        // --- Light ( Emacs "max colors" on a light background ) ---
        private val lightLevel = listOf(
            Color(0xff0000ff), // org-level-1  blue
            Color(0xffa0522d), // org-level-2  sienna
            Color(0xffa020f0), // org-level-3  purple
            Color(0xffb22222), // org-level-4  firebrick
            Color(0xff228b22), // org-level-5  forest green
            Color(0xff008b8b), // org-level-6  dark cyan
            Color(0xff483d8b), // org-level-7  dark slate blue
            Color(0xff8b2252), // org-level-8  maroon
        )
        private val light = OrgColors(
            levelColors = lightLevel,
            todoColor = Color(0xff2e7d32),  // green (was red ff0000)
            doneColor = Color(0xff6b7280),   // gray — done/dimmed (was green)
            priorityColor = Color(0xffa020f0),
            drawerColor = Color(0xff0000ff),
            dateColor = Color(0xffa020f0),
            codeColor = Color(0xff7f7f7f),
            linkColor = Color(0xff3a5fcd),
            metaColor = Color(0xffb22222),
            infoColor = Color(0xff191970),
            macroColor = Color(0xff8b4513),
            tableColor = Color(0xff0000ff),
            keywordColor = Color(0xffa020f0),
            highlightColor = Color(0xffffff00),
            footnoteColor = Color(0xffa020f0),
            citationColor = Color(0xff3a5fcd),
        )

        // --- Dark ( Emacs "max colors" on a dark background ) ---
        private val darkLevel = listOf(
            Color(0xff87cefa), // org-level-1  light sky blue
            Color(0xffeedd82), // org-level-2  light goldenrod
            Color(0xff00ffff), // org-level-3  cyan
            Color(0xffff7f24), // org-level-4  dark orange
            Color(0xff98fb98), // org-level-5  pale green
            Color(0xff7fffd4), // org-level-6  aquamarine
            Color(0xffb0c4de), // org-level-7  light steel blue
            Color(0xffffa07a), // org-level-8  light salmon
        )
        private val dark = OrgColors(
            levelColors = darkLevel,
            todoColor = Color(0xff81c784),  // light green (was pink ffc0cb)
            doneColor = Color(0xff9ca3af),   // light gray (was pale green 98fb98)
            priorityColor = Color(0xff00ffff),
            drawerColor = Color(0xff87cefa),
            dateColor = Color(0xff00ffff),
            codeColor = Color(0xffb3b3b3),
            linkColor = Color(0xff00ffff),
            metaColor = Color(0xffff7f24),
            infoColor = Color(0xffafeeee),
            macroColor = Color(0xffdeb887),
            tableColor = Color(0xff87cefa),
            keywordColor = Color(0xff00ffff),
            highlightColor = Color(0xff4a708b),
            footnoteColor = Color(0xff00ffff),
            citationColor = Color(0xff00ffff),
        )

        fun forDark(isDark: Boolean): OrgColors = if (isDark) dark else light
    }
}

/** Resolve the active org color palette from the current Material brightness,
 *  exactly as `OrgTheme.dataOf(context)` does in the upstream Flutter package. */
@Composable
@ReadOnlyComposable
fun orgColors(): OrgColors = OrgColors.forDark(isSystemInDarkTheme())
