package com.connor.notes.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.connor.notes.data.ToolbarButton
import com.connor.notes.data.ToolbarConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic tests for the 2026-11 toolbar rework: the 7 new buttons'
 *  transforms (checkbox cycle, duplicate/delete lines, start new line,
 *  quote toggle, snippet insert), the bounds-safe helpers (a recorded
 *  production crash was a StringIndexOutOfBoundsException in the indent
 *  path from an uncoerced selection), and the toolbar config
 *  parse/serialize round trip. */
class ToolbarTransformsTest {

    private fun tv(text: String, start: Int, end: Int = start) =
        TextFieldValue(text, TextRange(start, end))

    // --- bounds-safe line geometry -----------------------------------------

    @Test fun lineStartEndBasics() {
        val t = "ab\ncd\n"
        assertEquals(0, lineStartOf(t, 1))
        assertEquals(3, lineStartOf(t, 4))
        assertEquals(2, lineEndOf(t, 0))
        assertEquals(5, lineEndOf(t, 3))
        assertEquals(6, lineEndOf(t, 6))
    }

    @Test fun lineHelpersCoerceOutOfRangeOffsets() {
        val t = "ab\ncd"
        assertEquals(0, lineStartOf(t, -5))
        assertEquals(3, lineStartOf(t, 99))
        assertEquals(2, lineEndOf(t, -5))
        assertEquals(5, lineEndOf(t, 99))
    }

    @Test fun offsetOfLineClamps() {
        val t = "a\nb\nc"
        assertEquals(0, offsetOfLine(t, 0))
        assertEquals(2, offsetOfLine(t, 1))
        assertEquals(4, offsetOfLine(t, 2))
        assertEquals(5, offsetOfLine(t, 9))
        assertEquals(0, offsetOfLine(t, -1))
    }

    // --- Check list ----------------------------------------------------------

    @Test fun checkboxCyclesUncheckedToChecked() {
        val out = cycleCheckbox(tv("- [ ] buy milk\nnext", 4))
        assertEquals("- [X] buy milk\nnext", out.text)
    }

    @Test fun checkboxCyclesCheckedToUnchecked() {
        assertEquals("- [ ] buy milk", cycleCheckbox(tv("- [X] buy milk", 2)).text)
        assertEquals("- [ ] buy milk", cycleCheckbox(tv("- [x] buy milk", 2)).text)
    }

    @Test fun checkboxCyclesPartiallyDoneToUnchecked() {
        assertEquals("- [ ] item", cycleCheckbox(tv("- [-] item", 2)).text)
    }

    @Test fun checkboxAddsToPlainBullet() {
        assertEquals("- [ ] item", cycleCheckbox(tv("- item", 4)).text)
        assertEquals("  - [ ] item", cycleCheckbox(tv("  - item", 6)).text)
        assertEquals("1. [ ] item", cycleCheckbox(tv("1. item", 4)).text)
    }

    @Test fun checkboxTurnsPlainLineIntoItem() {
        val out = cycleCheckbox(tv("plain line\nnext", 3))
        assertEquals("- [ ] plain line\nnext", out.text)
    }

    @Test fun checkboxOnBlankLineAddsEmptyItem() {
        assertEquals("- [ ] \nnext", cycleCheckbox(tv("\nnext", 0)).text)
    }

    @Test fun checkboxAppliesToEverySelectedLine() {
        val out = cycleCheckbox(tv("- [ ] one\n- [X] two\nthree", 0, 20))
        assertEquals("- [X] one\n- [ ] two\n- [ ] three", out.text)
    }

    @Test fun checkboxStaysSafeWithStaleSelection() {
        val out = cycleCheckbox(tv("abc", 0, 999))
        assertEquals("- [ ] abc", out.text)
    }

    @Test fun checklistItemsEnumeratesAllCheckboxes() {
        val t = "intro\n- [ ] one\nplain\n1. [X] two\n- no box here\n  - [ ] three"
        val items = checklistItems(t)
        assertEquals(3, items.size)
        assertEquals("- [ ] one", items[0].text)
        assertEquals(6, items[0].offset)
        assertEquals("1. [X] two", items[1].text)
        assertEquals("  - [ ] three", items[2].text)
    }

    // --- Duplicate / delete lines ---------------------------------------------

    @Test fun duplicateCaretLineBelowAndMovesSelectionOntoCopy() {
        val out = duplicateLines(tv("a\nb\nc", 2))
        assertEquals("a\nb\nb\nc", out.text)
        assertEquals(TextRange(4, 5), out.selection)
    }

    @Test fun duplicateLastLineWithoutTrailingNewline() {
        val out = duplicateLines(tv("abc", 1))
        assertEquals("abc\nabc", out.text)
        assertEquals(TextRange(4, 7), out.selection)
    }

    @Test fun duplicateEveryTouchedLine() {
        // Selection spanning from line 1 (two) through line 2 (three).
        val out = duplicateLines(tv("one\ntwo\nthree", 5, 9))
        assertEquals("one\ntwo\nthree\ntwo\nthree", out.text)
        assertEquals(TextRange(14, 23), out.selection)
    }

    @Test fun duplicateEmptyLine() {
        val out = duplicateLines(tv("a\n\nc", 2))
        assertEquals("a\n\n\nc", out.text)
        assertEquals(3, out.selection.start)
    }

    @Test fun deleteLinesRemovesBlockAndNewline() {
        val out = deleteLines(tv("one\ntwo\nthree", 4))
        assertEquals("one\nthree", out.text)
        assertEquals(4, out.selection.start)
    }

    @Test fun deleteLinesAtDocumentEnd() {
        // Deleting the last line keeps the previous line's terminator.
        val out = deleteLines(tv("one\ntwo", 4))
        assertEquals("one\n", out.text)
        assertEquals(4, out.selection.start)
    }

    @Test fun deleteEveryTouchedLine() {
        // Selection spanning lines 1-2 (two, three): they die with their
        // newline; the surrounding lines join.
        val out = deleteLines(tv("one\ntwo\nthree\nfour", 5, 9))
        assertEquals("one\nfour", out.text)
        assertEquals(4, out.selection.start)
    }

    @Test fun deleteLastLineLeavesNormalizedBuffer() {
        val out = deleteLines(tv("one\ntwo\n", 4))
        assertEquals("one\n", out.text)
    }

    // --- Start new line ---------------------------------------------------------

    @Test fun startNewLineBelowMovesToLineEndThenBreaks() {
        val out = startNewLine(tv("hello world\nnext", 3), above = false)
        assertEquals("hello world\n\nnext", out.text)
        assertEquals(12, out.selection.start)
    }

    @Test fun startNewLineAbovePutsCaretOnEmptyLine() {
        val out = startNewLine(tv("hello world\nnext", 3), above = true)
        assertEquals("\nhello world\nnext", out.text)
        assertEquals(1, out.selection.start)
    }

    @Test fun startNewLineOnEmptyBuffer() {
        val out = startNewLine(tv("", 0), above = false)
        assertEquals("\n", out.text)
        assertEquals(1, out.selection.start)
    }

    @Test fun startNewLineUsesCaretEndOfSelection() {
        val out = startNewLine(tv("hello world", 2, 7), above = false)
        assertEquals("hello world\n", out.text)
        assertEquals(12, out.selection.start)
    }

    // --- Quote -------------------------------------------------------------------

    @Test fun quoteWrapsCurrentLine() {
        val out = toggleQuote(tv("plain line\nnext", 4))
        assertEquals("#+begin_quote\nplain line\n#+end_quote\nnext", out.text)
    }

    @Test fun quoteWrapsSelectedLines() {
        val out = toggleQuote(tv("one\ntwo\nthree", 2, 7))
        assertEquals("#+begin_quote\none\ntwo\n#+end_quote\nthree", out.text)
    }

    @Test fun quoteSelectionShiftsOntoOriginalText() {
        // Only the TOUCHED line wraps; the rest of the buffer follows after
        // the end line, and the selection shifts onto the original text.
        val out = toggleQuote(tv("one\ntwo", 0, 3))
        assertEquals("#+begin_quote\none\n#+end_quote\ntwo", out.text)
        assertEquals(TextRange(14, 17), out.selection)
    }

    @Test fun quoteUnwrapsWhenCaretInsideBlock() {
        val t = "before\n#+begin_quote\ninside one\ninside two\n#+end_quote\nafter"
        val out = toggleQuote(tv(t, 30))
        assertEquals("before\ninside one\ninside two\nafter", out.text)
    }

    @Test fun quoteUnwrapsWhenCaretOnBeginLine() {
        val t = "#+begin_quote\nbody\n#+end_quote\nafter"
        val out = toggleQuote(tv(t, 2))
        assertEquals("body\nafter", out.text)
    }

    @Test fun quoteUnwrapsWhenCaretOnEndLine() {
        val t = "#+begin_quote\nbody\n#+end_quote"
        val out = toggleQuote(tv(t, t.length - 1))
        assertEquals("body\n", out.text)
    }

    @Test fun quoteDoesNotTouchUnrelatedBlockAbove() {
        val t = "#+begin_quote\nother\n#+end_quote\nmy line"
        val out = toggleQuote(tv(t, t.length - 3))
        assertEquals("#+begin_quote\nother\n#+end_quote\n#+begin_quote\nmy line\n#+end_quote", out.text)
    }

    @Test fun quoteOnEmptyBuffer() {
        val out = toggleQuote(tv("", 0))
        assertEquals("#+begin_quote\n\n#+end_quote", out.text)
        assertEquals(14, out.selection.start)
    }

    // --- Snippet insert --------------------------------------------------------

    @Test fun snippetInsertsAtCaretAndParksCaretAfter() {
        val out = insertSnippetAt(tv("hello world", 5), " inserted")
        assertEquals("hello inserted world", out.text)
        assertEquals(14, out.selection.start)
    }

    @Test fun snippetInsertCoercesStaleCaret() {
        val out = insertSnippetAt(tv("abc", 99), "X")
        assertEquals("abcX", out.text)
        assertEquals(4, out.selection.start)
    }

    @Test fun snippetEmptyContentIsNoop() {
        val tv = tv("abc", 1)
        assertEquals(tv.text, insertSnippetAt(tv, "").text)
    }

    // --- Toolbar config parse/serialize -----------------------------------------

    @Test fun orderRoundTrip() {
        val csv = ToolbarButton.serializeOrder(ToolbarButton.entries.toList().reversed())
        assertEquals(ToolbarButton.entries.toList().reversed(), ToolbarButton.parseOrder(csv))
    }

    @Test fun parseOrderAppendsUnknownButtons() {
        // A future app update adds a button; a saved order that predates it
        // must get the new button appended (visible, at the end).
        val saved = "quote,start_new_line,insert_snippet"
        val parsed = ToolbarButton.parseOrder(saved)
        assertEquals(ToolbarButton.Quote, parsed.first())
        assertEquals(ToolbarButton.InsertSnippet, parsed[2])
        assertEquals(ToolbarButton.entries.size, parsed.size)
        assertTrue(ToolbarButton.entries.all { it in parsed })
    }

    @Test fun parseOrderDropsUnknownIdsAndDeduplicates() {
        val parsed = ToolbarButton.parseOrder("bold,gone_button,bold,italic")
        assertEquals(listOf(ToolbarButton.Bold, ToolbarButton.Italic), parsed.take(2))
        assertEquals(ToolbarButton.entries.size, parsed.size)
    }

    @Test fun hiddenRoundTripAndShownFilter() {
        val hidden = setOf(ToolbarButton.Bold, ToolbarButton.Quote)
        val parsed = ToolbarButton.parseHidden(ToolbarButton.serializeHidden(hidden))
        assertEquals(hidden, parsed)
        val config = ToolbarConfig(visible = true, order = ToolbarButton.entries.toList(), hidden = hidden)
        assertTrue(ToolbarButton.Bold !in config.shown)
        assertEquals(ToolbarButton.entries.size - 2, config.shown.size)
    }
}
