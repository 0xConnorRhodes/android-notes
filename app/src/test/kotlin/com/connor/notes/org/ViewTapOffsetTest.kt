package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewTapOffsetTest {
    // Two paragraphs: line 0 is the first, line 2 the second (line 1 blank).
    private val text = "alpha bravo charlie\n\ndelta echo foxtrot\n"
    // Offsets: line0 starts 0 (len 19), line1 starts 20 (len 0), line2 starts 21.

    @Test fun midLineTapMapsToSameCharacter() {
        // Rendered caret 6 = start of "bravo" in the first paragraph.
        assertEquals(6, sourceOffsetForTap(text, 0, 2, "alpha bravo charlie", 6))
        // Rendered caret 12 = start of "charlie".
        assertEquals(12, sourceOffsetForTap(text, 0, 2, "alpha bravo charlie", 12))
        // Second paragraph, rendered caret 6 = start of "echo".
        assertEquals(21 + 6, sourceOffsetForTap(text, 2, null, "delta echo foxtrot", 6))
    }

    @Test fun pastEndOfLineTapLandsAtLineEnd() {
        // Layout resolves a tap past the line end to the rendered length.
        assertEquals(19, sourceOffsetForTap(text, 0, 2, "alpha bravo charlie", 19))
        // An out-of-range rendered offset is clamped the same way.
        assertEquals(19, sourceOffsetForTap(text, 0, 2, "alpha bravo charlie", 999))
    }

    @Test fun belowLastLineTapLandsAtEndOfText() {
        // Last row, rendered offset at its end -> end of its source segment.
        // The segment's trailing newline is not counted: caret sits after
        // "foxtrot", at the end of the last line's text.
        assertEquals(21 + 18, sourceOffsetForTap(text, 2, null, "delta echo foxtrot", 18))
    }

    @Test fun emptyNoteMapsToZero() {
        assertEquals(0, sourceOffsetForTap("", 0, null, "", 0))
        assertEquals(0, sourceOffsetForTap("", -1, null, "", 5))
    }

    @Test fun multiLineParagraphKeepsNewlineOffsets() {
        val t = "one two\nthree four\n"
        // Rendered paragraph text keeps the embedded newline, so a caret on
        // the second visual source line maps past it.
        assertEquals(8, sourceOffsetForTap(t, 0, null, "one two\nthree four", 8))
        assertEquals(13, sourceOffsetForTap(t, 0, null, "one two\nthree four", 13))
    }

    @Test fun linkDescriptionTapSkipsLinkSyntax() {
        val t = "see [[https://example.com][the site]] now\n"
        val rendered = "see the site now"
        // Caret at the start of "the" in the rendered text lands on the
        // description in the source (after "[[https://example.com][").
        assertEquals(t.indexOf("the site"), sourceOffsetForTap(t, 0, null, rendered, 4))
        // Caret at the start of "now" lands after the closing "]]".
        assertEquals(t.indexOf(" now") + 1, sourceOffsetForTap(t, 0, null, rendered, 13))
    }

    @Test fun foldedHeadlineEllipsisClampsToLineEnd() {
        val t = "* alpha bravo\nbody\n"
        val rendered = "* alpha bravo..."
        assertEquals(13, sourceOffsetForTap(t, 0, 1, rendered, 13))
        // A tap on the ellipsis itself lands at the source line's end.
        assertEquals(13, sourceOffsetForTap(t, 0, 1, rendered, 16))
    }

    @Test fun listItemTapSkipsBulletAndCheckbox() {
        val t = "- [ ] alpha bravo\n- charlie delta\n"
        val items = listOf("alpha bravo", "charlie delta")
        // First item: caret at content start -> after "- [ ] ".
        assertEquals(6, sourceOffsetForListItemTap(t, 0, null, items, 0, "alpha bravo", 0))
        // First item, caret at "bravo" -> 6 + 6.
        assertEquals(12, sourceOffsetForListItemTap(t, 0, null, items, 0, "alpha bravo", 6))
        // Second item: caret at "delta" -> line 1 start (18) + 2 + 8.
        assertEquals(28, sourceOffsetForListItemTap(t, 0, null, items, 1, "charlie delta", 8))
        // Second item, past its end -> its line end.
        assertEquals(18 + 15, sourceOffsetForListItemTap(t, 0, null, items, 1, "charlie delta", 13))
    }

    @Test fun alignmentIsIdentityForPlainText() {
        val map = alignRenderedToSource("hello world", "hello world")
        for (i in 0..11) assertEquals(i, map[i])
    }
}
