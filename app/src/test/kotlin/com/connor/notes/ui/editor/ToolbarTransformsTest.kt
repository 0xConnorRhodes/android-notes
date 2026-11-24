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

    // --- no-select fix (2026-12): marker buttons collapse to a caret -------

    /** The Check list button must never leave the line selected — the next
     *  typed character has to INSERT at the caret, not replace the line. */
    @Test fun checkboxCaretKeepsItsPositionWhenMarkerAdded() {
        // Caret on 'i' of "plain" (offset 3); the `- [ ] ` head (6 chars)
        // shifts the same character to offset 9.
        val out = cycleCheckbox(tv("plain line\nnext", 3))
        assertEquals("- [ ] plain line\nnext", out.text)
        assertEquals(TextRange(9, 9), out.selection)
    }

    @Test fun checkboxCaretUnchangedOnLengthNeutralCycle() {
        // [ ] → [X] is length-neutral: the caret does not move.
        val out = cycleCheckbox(tv("- [ ] buy milk", 4))
        assertEquals("- [X] buy milk", out.text)
        assertEquals(TextRange(4, 4), out.selection)
    }

    @Test fun checkboxBlankLineParksCaretAfterHead() {
        val out = cycleCheckbox(tv("\nnext", 0))
        assertEquals("- [ ] \nnext", out.text)
        assertEquals(TextRange(6, 6), out.selection)
    }

    @Test fun checkboxCaretAtLineEndStaysAtLineEnd() {
        val out = cycleCheckbox(tv("CK1", 3))
        assertEquals("- [ ] CK1", out.text)
        assertEquals(TextRange(9, 9), out.selection)
    }

    @Test fun checkboxMultiLineSelectionCollapsesToFirstLineCaret() {
        val out = cycleCheckbox(tv("- [ ] one\n- [X] two\nthree", 0, 20))
        assertEquals("- [X] one\n- [ ] two\n- [ ] three", out.text)
        assertTrue(out.selection.collapsed)
        assertEquals(0, out.selection.start)
    }

    /** The list buttons share the toggleLinePrefix transform — same
     *  no-select contract as Check list. */
    @Test fun listPrefixCaretKeepsItsPositionWhenBulletAdded() {
        // Caret on 'L' (offset 1); `- ` shifts it to offset 3.
        val out = toggleLinePrefix(tv("UL1", 1), "- ")
        assertEquals("- UL1", out.text)
        assertEquals(TextRange(3, 3), out.selection)
    }

    @Test fun listPrefixCaretAtLineStartLandsAfterMarker() {
        val out = toggleLinePrefix(tv("UL1", 0), "- ")
        assertEquals("- UL1", out.text)
        assertEquals(TextRange(2, 2), out.selection)
    }

    @Test fun listPrefixCaretShiftsBackWhenBulletRemoved() {
        // Caret on '1' of "- UL1" (offset 4); removing `- ` moves it to 2.
        val out = toggleLinePrefix(tv("- UL1", 4), "- ")
        assertEquals("UL1", out.text)
        assertEquals(TextRange(2, 2), out.selection)
    }

    @Test fun listPrefixRemoveClampsCaretAtLineStart() {
        val out = toggleLinePrefix(tv("1. UL1", 0), "1. ")
        assertEquals("UL1", out.text)
        assertEquals(TextRange(0, 0), out.selection)
    }

    @Test fun listPrefixMultiLineSelectionCollapsesToFirstLineCaret() {
        val out = toggleLinePrefix(tv("a\nb", 0, 3), "- ")
        assertEquals("- a\n- b", out.text)
        assertTrue(out.selection.collapsed)
        assertEquals(2, out.selection.start)
    }

    @Test fun quoteCaretCaseStaysCollapsedAfterWrap() {
        val out = toggleQuote(tv("plain line\nnext", 4))
        assertEquals("#+begin_quote\nplain line\n#+end_quote\nnext", out.text)
        assertTrue(out.selection.collapsed)
        assertEquals(18, out.selection.start)
    }

    @Test fun headlineCycleLeavesCollapsedCaretOnTheLine() {
        val doc = "* Top\n** Sec\nsome text here\n"
        val caret = doc.indexOf("some text")
        val out = cycleHeadline(tv(doc, caret))
        assertEquals("* Top\n** Sec\n** some text here\n", out.text)
        val ls = out.text.indexOf("** some")
        assertTrue(out.selection.collapsed)
        assertTrue(out.selection.start >= ls && out.selection.start < out.text.indexOf('\n', ls))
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

    // --- Insert headline level cycle ----------------------------------------

    /** Walk the cycle from a plain line, collecting every level. */
    private fun cycle(levelAbove: Int, presses: Int): List<Int> {
        var level: Int? = null
        return List(presses) { level = nextHeadlineLevel(level, levelAbove); level!! }
    }

    @Test fun headlineCycleUnderH2() {
        // Connor-verified sequence (2026-11-20 mockup): H2, H3, H1, H2, …
        assertEquals(listOf(2, 3, 1, 2, 3, 1, 2), cycle(2, 7))
    }

    @Test fun headlineCycleUnderH4() {
        assertEquals(listOf(4, 5, 1, 2, 3, 4, 5), cycle(4, 7))
    }

    @Test fun headlineCycleNoHeadingAbove() {
        // A defaults to 1 when nothing is above: H1, H2, H1, H2, …
        assertEquals(listOf(1, 2, 1, 2, 1), cycle(1, 5))
    }

    @Test fun headlineOutOfCycleFoldsIn() {
        // An H6 under an H2 (A=2) is past the cycle: next press folds to H1,
        // then the ordinary below-A steps take over (H1 → H2 → H3 …).
        assertEquals(1, nextHeadlineLevel(6, 2))
        assertEquals(2, nextHeadlineLevel(1, 2))
        assertEquals(3, nextHeadlineLevel(2, 2))
    }

    @Test fun headlineLevelAboveFindsNearestAndDefaultsToOne() {
        // Offset 15 = the START of the "plain" line (the only offsets
        // cycleHeadline ever passes — a caret line's start).
        assertEquals(3, headlineLevelAbove("* a\n** b\n*** c\nplain", 15))
        assertEquals(1, headlineLevelAbove("** top", 0))          // nothing above → 1
        // Offset 16 = start of the last line: the PLAIN line directly above
        // doesn't set A — the scan skips it and finds "* h0".
        assertEquals(1, headlineLevelAbove("* h0\nplain text\nbottom", 16))
        assertEquals(1, headlineLevelAbove("", 0))
    }

    @Test fun headlineCyclePromotesPlainLineInPlaceUnderH2() {
        val doc = "* Top\n** Sec\nsome text here\n"
        val caret = doc.indexOf("text")   // 5 chars into the line's text
        val out = cycleHeadline(tv(doc, caret))
        // Same line, same text, same line count — only the stars were added.
        assertEquals("* Top\n** Sec\n** some text here\n", out.text)
        assertEquals(4, out.text.split('\n').size)
        // Caret keeps its content offset: still on the `t` of `text`.
        assertEquals(out.text.indexOf("text"), out.selection.start)
    }

    @Test fun headlineCycleReplacesStarsOnHeadingLine() {
        // `*** target` sits under `** Sec` (A=2): L=3 ≥ A+1 folds to H1.
        val doc = "* Top\n** Sec\n*** target\n"
        val caret = doc.indexOf("*** target") + 2   // caret inside the stars
        val out = cycleHeadline(tv(doc, caret))
        assertEquals("* Top\n** Sec\n* target\n", out.text)
        // A caret inside the prefix counts as content offset 0: it lands at
        // the new content start, ready to edit the title.
        val ls = out.text.indexOf("* target")
        assertEquals(ls + 2, out.selection.start)
    }

    @Test fun headlineCycleSequenceInText() {
        // Full press sequence under an H2, caret parked on the last line:
        // H2 → H3 → H1 → H2, line count 3 throughout.
        var doc = "* Top\n** Sec\ntarget line"
        var caret = doc.indexOf("target")
        for (expected in listOf("** target line", "*** target line", "* target line", "** target line")) {
            val out = cycleHeadline(tv(doc, caret))
            assertEquals(expected, out.text.substringAfter("** Sec\n"))
            assertEquals(3, out.text.split('\n').size)
            doc = out.text
            caret = out.selection.start
        }
    }

    @Test fun headlineCycleOnHeadingUnderH1CyclesToH1() {
        // Cursor ON a heading: the heading ABOVE it defines A, not the line
        // itself. `** B` under `* A`: L=2 ≥ A+1 → H1, then back to H2.
        val doc = "* A\n** B\n"
        val caret = doc.indexOf("** B") + 1
        assertEquals("* A\n* B\n", cycleHeadline(tv(doc, caret)).text)
        val doc2 = "* A\n* B\n"
        assertEquals("* A\n** B\n", cycleHeadline(tv(doc2, doc2.indexOf("* B") + 1)).text)
    }

    @Test fun headlineCycleBoundsSafeOnDegenerateBuffers() {
        // Empty buffer (top of a new file): plain → H1, caret after `* `.
        val empty = cycleHeadline(tv("", 0))
        assertEquals("* ", empty.text)
        assertEquals(2, empty.selection.start)
        // A stale out-of-range caret must clamp, not throw (TextRange cannot
        // represent negative offsets, so only the too-large case is real).
        assertEquals("* x", cycleHeadline(tv("x", 99)).text)
    }

    // --- headline caret content-offset mapping ------------------------------

    @Test fun headlineEmptyLineCaretReadyToType() {
        // Empty plain line, caret at line start: after the press the caret
        // sits right after the new `** `, ready for the heading name.
        val doc = "* Top\n** Sec\n"
        val caret = doc.length   // past the trailing newline = the empty line
        val out = cycleHeadline(tv(doc, caret))
        assertEquals("* Top\n** Sec\n** ", out.text)
        assertEquals(out.text.length, out.selection.start)
    }

    @Test fun headlinePlainLineCaretKeepsItsSpot() {
        // Plain line with text, caret mid-text: same spot after the press.
        val doc = "abc def"
        val caret = 4   // the `d`
        val out = cycleHeadline(tv(doc, caret))
        assertEquals("* abc def", out.text)
        assertEquals(6, out.selection.start)   // still on the `d`
    }

    @Test fun headlineCaretStaysOnSameCharThroughCycleAndWrap() {
        // An H3 named `name` under an H2: presses cycle H3 → H1 → H2 → H3
        // (the wrap press shrinks the prefix) and the caret stays on the
        // same character of the name throughout.
        var doc = "* A\n** Sec\n*** name"
        var caret = doc.indexOf("name") + 1   // the `a`
        for (expected in listOf("* A\n** Sec\n* name",
                                "* A\n** Sec\n** name",
                                "* A\n** Sec\n*** name")) {
            val out = cycleHeadline(tv(doc, caret))
            assertEquals(expected, out.text)
            // The caret still sits on the same character of the name (the
            // `a`): startsWith at caret-1 must find `name` again.
            assertTrue(out.text.startsWith("name", out.selection.start - 1))
            doc = out.text
            caret = out.selection.start
        }
    }

    @Test fun headlineSelectionEndsMapTogether() {
        // A selection covering the heading's name still covers it after the
        // press, through the same content-offset mapping on both ends.
        val doc = "* A\n** Sec\n*** name"
        val start = doc.indexOf("name")
        val out = cycleHeadline(tv(doc, start, start + 4))
        assertEquals("* A\n** Sec\n* name", out.text)
        assertEquals(out.text.indexOf("name"), out.selection.start)
        assertEquals(out.text.indexOf("name") + 4, out.selection.end)
    }

    @Test fun headlineCaretAtLineEndStaysAtEnd() {
        // Caret at the line's end (past the content): maps to the new line's
        // end. L=2 equals A=2, so this press demotes to H3.
        val doc = "* A\n** Sec\n** name"
        val caret = doc.length
        val out = cycleHeadline(tv(doc, caret))
        assertEquals("* A\n** Sec\n*** name", out.text)
        assertEquals(out.text.length, out.selection.start)
    }

    // --- Indent / Outdent (Nov 2026 caret-on-newline crash) ----------------------
    // changeIndent/toggleLinePrefix used a line-range helper that treated both
    // newline searches inclusively: a collapsed caret ON a '\n' — i.e. at any
    // line's end — returned (newline+1, newline) and substring() threw
    // StringIndexOutOfBoundsException (telemetry: begin 899, end 898, len 900).
    // These tests pin the crashed shape plus the edge cases the code path
    // implies (first item, last item, nested item, blank line, multi-line
    // selection, end-of-buffer without trailing newline).

    @Test fun indentCaretOnNewlineOfListLine() {
        // The production crash: caret parked at end of "- item" (offset 6 is
        // the '\n' itself), tapped Indent in an unordered list.
        val out = changeIndent(tv("- item\ntail", 6), increase = true)
        assertEquals("  - item\ntail", out.text)
        assertEquals(8, out.selection.start)
    }

    @Test fun outdentCaretOnNewlineOfListLine() {
        val out = changeIndent(tv("  - item\ntail", 8), increase = false)
        assertEquals("- item\ntail", out.text)
        assertEquals(6, out.selection.start)
    }

    @Test fun indentCaretOnFinalNewlineNoTrailingContent() {
        // begin 899, end 898 shape: doc ends with '\n', caret on it.
        val out = changeIndent(tv("- item\n", 6), increase = true)
        assertEquals("  - item\n", out.text)
        assertEquals(8, out.selection.start)
    }

    @Test fun indentFirstItemCaretAtColumn0() {
        val out = changeIndent(tv("- a\n- b\n- c", 0), increase = true)
        assertEquals("  - a\n- b\n- c", out.text)
        assertEquals(2, out.selection.start)
    }

    @Test fun indentLastItemCaretAtDocumentEnd() {
        val out = changeIndent(tv("- a\n- b\n- c", 9), increase = true)
        assertEquals("- a\n- b\n  - c", out.text)
        assertEquals(11, out.selection.start)
    }

    @Test fun indentNestedItemDeepensByOneStep() {
        val out = changeIndent(tv("- a\n  - b", 7), increase = true)
        assertEquals("- a\n    - b", out.text)
        assertEquals(9, out.selection.start)
    }

    @Test fun outdentNestedItemShallowByOneStep() {
        val out = changeIndent(tv("- a\n    - b", 9), increase = false)
        assertEquals("- a\n  - b", out.text)
        assertEquals(7, out.selection.start)
    }

    @Test fun outdentColumn0LineStaysPutAndKeepsCaretInLine() {
        // Can't outdent past column 0; the caret must stay on the line.
        val out = changeIndent(tv("- a\n- b", 2), increase = false)
        assertEquals("- a\n- b", out.text)
        assertEquals(2, out.selection.start)
    }

    @Test fun indentBlankLine() {
        val out = changeIndent(tv("- a\n\n- b", 4), increase = true)
        assertEquals("- a\n  \n- b", out.text)
        assertEquals(6, out.selection.start)
    }

    @Test fun indentMultiLineSelectionIndentsEveryLine() {
        val out = changeIndent(tv("- a\n- b\n- c", 0, 11), increase = true)
        assertEquals("  - a\n  - b\n  - c", out.text)
    }

    @Test fun outdentMultiLineSelectionRemovesStepWherePresent() {
        val out = changeIndent(tv("  - a\n  - b\n- c", 0, 15), increase = false)
        assertEquals("- a\n- b\n- c", out.text)
    }

    @Test fun indentEmptyDocument() {
        val out = changeIndent(tv("", 0), increase = true)
        assertEquals("  ", out.text)
        assertEquals(2, out.selection.start)
    }

    @Test fun listToggleCaretOnNewlineOfListLine() {
        // toggleLinePrefix shared the crashed helper — same shape as the
        // indent crash, on the Unordered-list button.
        val out = toggleLinePrefix(tv("- item\ntail", 6), "- ")
        assertEquals("item\ntail", out.text)
        assertEquals(4, out.selection.start)
    }

    @Test fun listToggleCaretOnFinalNewline() {
        val out = toggleLinePrefix(tv("- item\n", 6), "- ")
        assertEquals("item\n", out.text)
    }
}
