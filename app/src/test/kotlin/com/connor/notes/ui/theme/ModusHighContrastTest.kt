package com.connor.notes.ui.theme

import com.connor.notes.ui.document.OrgColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * Grayscale-detection predicate + the Modus high-contrast palettes.
 *
 * Modus themes (Protesilaos Stavrou) target WCAG AAA (≥7:1). When the phone
 * is grayscale, hue carries no information, so the palettes must stay
 * readable on pure luminance contrast alone — these tests pin that down.
 */
class ModusHighContrastTest {

    // --- GrayscaleMode predicate ---

    @Test fun `grayscale on when enabled flag set and daltonizer is monochromacy`() {
        assertTrue(GrayscaleMode.active(1, 0))
    }

    @Test fun `not grayscale when disabled`() {
        assertEquals(false, GrayscaleMode.active(0, 0))
        assertEquals(false, GrayscaleMode.active(0, 1))
    }

    @Test fun `not grayscale for other color-correction modes`() {
        // 1/2/3 are protanomaly/deuteranomaly/tritanopia — still colored.
        assertEquals(false, GrayscaleMode.active(1, 1))
        assertEquals(false, GrayscaleMode.active(1, 2))
        assertEquals(false, GrayscaleMode.active(1, 3))
        assertEquals(false, GrayscaleMode.active(1, -1))
    }

    // --- Modus org palettes keep AAA contrast on their backgrounds ---

    private fun linear(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }

    private fun luminance(color: Color): Double {
        val argb = color.toArgb()
        val r = linear((argb shr 16) and 0xFF)
        val g = linear((argb shr 8) and 0xFF)
        val b = linear(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrast(fg: Color, bg: Color): Double {
        val l1 = luminance(fg) + 0.05
        val l2 = luminance(bg) + 0.05
        return maxOf(l1, l2) / minOf(l1, l2)
    }

    private fun assertAaa(palette: OrgColors, bg: Color, label: String) {
        val colors = mapOf(
            "todo" to palette.todoColor,
            "done" to palette.doneColor,
            "priority" to palette.priorityColor,
            "drawer" to palette.drawerColor,
            "date" to palette.dateColor,
            "code" to palette.codeColor,
            "link" to palette.linkColor,
            "meta" to palette.metaColor,
            "info" to palette.infoColor,
            "macro" to palette.macroColor,
            "keyword" to palette.keywordColor,
            "footnote" to palette.footnoteColor,
            "citation" to palette.citationColor,
        )
        for ((name, color) in colors) {
            // Grayscale-tuned palettes: everything is near-max luminance;
            // the dimmest role (done) is still well above 9:1.
            assertTrue(
                "$label $name contrast ${contrast(color, bg)} < 9",
                contrast(color, bg) >= 9.0,
            )
        }
        // Per-level headline colors are invisible in grayscale — they must
        // all be the same pure extreme, not eight different hues.
        assertEquals("$label level colors must be uniform", 1, palette.levelColors.toSet().size)
        val extreme = palette.levelColors[0].toArgb()
        val want = if (label == "vivendi") 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        assertEquals("$label level color must be pure", want, extreme)
        assertTrue(
            "$label headline contrast ${contrast(palette.levelColors[0], bg)} < 18",
            contrast(palette.levelColors[0], bg) >= 18.0,
        )
    }

    @Test fun `modus operandi org palette is AAA on white`() {
        assertAaa(OrgColors.modus(isDark = false), Color(0xFFFFFFFF), "operandi")
    }

    @Test fun `modus vivendi org palette is AAA on black`() {
        assertAaa(OrgColors.modus(isDark = true), Color(0xFF000000), "vivendi")
    }
}
