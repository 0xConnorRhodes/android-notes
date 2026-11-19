package com.connor.notes.ui.editor

import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Splice-caret re-anchoring for IME/a11y whole-buffer transports
 *  (see OrgEditor.spliceCaretFix): dictated text inserted through
 *  ACTION_SET_TEXT reports the caret at end-of-buffer even though the edit
 *  spliced at the old caret; trusting it throws the viewport to the bottom of
 *  the note and back. */
class SpliceCaretFixTest {

    private fun fix(
        old: String,
        caret: Int = old.length,
        new: String,
        reportedEnd: Int = new.length,
    ): TextRange? = spliceCaretFix(old, caret, caret, new, TextRange(reportedEnd, reportedEnd))

    @Test
    fun `dictation splice mid-buffer with end-of-buffer caret is re-anchored`() {
        val old = "hello world\n- TODO buy milk\nmore text after the caret"
        val caret = "hello world\n- TODO ".length
        val new = old.substring(0, caret) + "the quick brown fox" + old.substring(caret)
        // The transport reports the caret at the end of the WHOLE new buffer.
        assertEquals(
            TextRange(caret + "the quick brown fox".length),
            fix(old, caret, new, reportedEnd = new.length),
        )
    }

    @Test
    fun `auto-spaced transcript is re-anchored after the space`() {
        val old = "line one\nline two"
        val caret = "line one\n".length
        val new = old.substring(0, caret) + " dictated words" + old.substring(caret)
        assertEquals(TextRange(caret + " dictated words".length), fix(old, caret, new))
    }

    @Test
    fun `typing at end of buffer keeps the real end caret`() {
        val old = "abc"
        val new = "abcdef"
        assertNull(fix(old, old.length, new, reportedEnd = new.length))
    }

    @Test
    fun `typing mid-buffer with honest caret is untouched`() {
        val old = "one two three"
        val caret = 4
        val new = old.substring(0, caret) + "XY" + old.substring(caret)
        // A real IME commit reports the caret after the insertion, not at
        // end-of-buffer — nothing to fix.
        assertNull(fix(old, caret, new, reportedEnd = caret + 2))
    }

    @Test
    fun `deletion is not treated as a splice`() {
        val old = "abcdefgh"
        val new = "abcdefh" // deleted 'g'
        assertNull(fix(old, 6, new, reportedEnd = new.length))
    }

    @Test
    fun `non-splice rewrite with end caret is untouched`() {
        val old = "aaa bbb"
        val new = "aaa ccc ddd" // replaced the tail — caret at end is honest
        assertNull(fix(old, 4, new, reportedEnd = new.length))
    }

    @Test
    fun `replacement of a selection is re-anchored at the selection start`() {
        val old = "keep ALOUD keep"
        val start = 5
        val end = 10 // "ALOUGH" — dictation replacing the selected word
        val new = old.substring(0, start) + "aloud again" + old.substring(end)
        val reported = TextRange(new.length, new.length)
        assertEquals(
            TextRange(start + "aloud again".length),
            spliceCaretFix(old, start, end, new, reported),
        )
    }

    @Test
    fun `transcript repeating surrounding text still anchors exactly`() {
        // The transcript ends with the same word that follows the caret —
        // naive common-suffix math would mis-split; the anchored check must
        // not.
        val old = "meet def"
        val caret = 5
        val new = old.substring(0, caret) + "x def" + old.substring(caret) // "meet x defdef"
        assertEquals(TextRange(caret + 5), fix(old, caret, new))
    }

    @Test
    fun `shrink is never re-anchored`() {
        val old = "abcdef"
        assertNull(fix(old, 2, "ab", reportedEnd = 2))
    }
}
