package com.connor.notes.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-logic tests for list-continuation on Enter in the editor: the
 *  matcher/marker logic ([listContinuationFor]) AND the Compose
 *  [TextFieldValue] wiring ([continueList]) that decides *when* to apply it. */
class ListContinuationTest {
    @Test fun continuesUnorderedDash() {
        val c = listContinuationFor("- item 1") as ListContinuation.Continue
        assertEquals("- ", c.prefix)
    }

    @Test fun continuesIndentation() {
        val c = listContinuationFor("  - item 2") as ListContinuation.Continue
        assertEquals("  - ", c.prefix)
    }

    @Test fun continuesDeepIndentation() {
        val c = listContinuationFor("    - nested") as ListContinuation.Continue
        assertEquals("    - ", c.prefix)
    }

    @Test fun continuesPlusBullet() {
        val c = listContinuationFor("+ x") as ListContinuation.Continue
        assertEquals("+ ", c.prefix)
    }

    @Test fun incrementsOrderedDot() {
        assertEquals("2. ", (listContinuationFor("1. first") as ListContinuation.Continue).prefix)
        assertEquals("11. ", (listContinuationFor("10. tenth") as ListContinuation.Continue).prefix)
    }

    @Test fun incrementsOrderedParen() {
        assertEquals("4) ", (listContinuationFor("3) third") as ListContinuation.Continue).prefix)
    }

    @Test fun exitsEmptyBullet() {
        val c = listContinuationFor("- ") as ListContinuation.Exit
        assertEquals("", c.keepIndent)
    }

    @Test fun exitsEmptyBulletKeepsIndent() {
        val c = listContinuationFor("  - ") as ListContinuation.Exit
        assertEquals("  ", c.keepIndent)
    }

    @Test fun ignoresPlainNonList() {
        assertNull(listContinuationFor("just text"))
        assertNull(listContinuationFor(""))
        assertNull(listContinuationFor("   ")) // whitespace only
    }

    @Test fun headlineStarIsNotABullet() {
        // `*` is an org headline, not a list marker — must not continue.
        assertNull(listContinuationFor("* headline"))
        assertNull(listContinuationFor("** TODO something"))
    }

    @Test fun loneMarkerWithoutSpaceIsNotAList() {
        assertNull(listContinuationFor("-"))
        assertNull(listContinuationFor("-foo"))
    }

    @Test fun exitsEmptyCheckbox() {
        val c = listContinuationFor("- [ ]") as ListContinuation.Exit
        assertEquals("", c.keepIndent)
    }

    @Test fun exitsEmptyCheckboxWithTrailingSpace() {
        val c = listContinuationFor("- [ ] ") as ListContinuation.Exit
        assertEquals("", c.keepIndent)
    }

    @Test fun exitsEmptyCheckedBox() {
        assertEquals("", (listContinuationFor("- [x]") as ListContinuation.Exit).keepIndent)
        assertEquals("", (listContinuationFor("- [X] ") as ListContinuation.Exit).keepIndent)
        assertEquals("", (listContinuationFor("- [-]") as ListContinuation.Exit).keepIndent)
    }

    @Test fun exitsEmptyCheckboxKeepsIndent() {
        val c = listContinuationFor("  - [ ]") as ListContinuation.Exit
        assertEquals("  ", c.keepIndent)
    }

    @Test fun continuesCheckboxItem() {
        val c = listContinuationFor("- [ ] buy milk") as ListContinuation.Continue
        assertEquals("- [ ] ", c.prefix)
    }

    @Test fun continuesCheckedItemAsUnchecked() {
        assertEquals("- [ ] ", (listContinuationFor("- [x] done") as ListContinuation.Continue).prefix)
        assertEquals("- [ ] ", (listContinuationFor("- [X] done") as ListContinuation.Continue).prefix)
        assertEquals("- [ ] ", (listContinuationFor("- [-] started") as ListContinuation.Continue).prefix)
    }

    @Test fun continuesIndentedCheckbox() {
        val c = listContinuationFor("  - [ ] nested") as ListContinuation.Continue
        assertEquals("  - [ ] ", c.prefix)
    }

    @Test fun continuesOrderedCheckbox() {
        assertEquals("2. [ ] ", (listContinuationFor("1. [ ] first") as ListContinuation.Continue).prefix)
    }

    @Test fun cookieIsNotACheckbox() {
        // `[0/0]` / `[50%]` stats cookies must not be treated as checkboxes.
        val c = listContinuationFor("- [0/0] not a box") as ListContinuation.Continue
        assertEquals("- ", c.prefix)
    }

    // ---- continueList: the TextFieldValue wiring (Enter on a bullet) ----

    private fun tf(text: String, caret: Int) = TextFieldValue(text, TextRange(caret, caret))

    /** Simulate pressing Enter (IME inserts one '\n' at the caret). */
    private fun enter(prev: TextFieldValue): TextFieldValue {
        val c = prev.selection.end
        val next = prev.text.substring(0, c) + "\n" + prev.text.substring(c)
        return TextFieldValue(next, TextRange(c + 1, c + 1))
    }

    @Test fun continueListCarriesBulletOnFreshEnter() {
        val prev = tf("- item", 6)
        val out = continueList(prev, enter(prev))
        assertEquals("- item\n- ", out?.text)
        assertEquals(9, out?.selection?.start)
    }

    @Test fun continueListIncrementsOrdered() {
        val prev = tf("1. first", 8)
        val out = continueList(prev, enter(prev))
        assertEquals("1. first\n2. ", out?.text)
    }

    @Test fun continueListKeepsIndent() {
        val prev = tf("  - nested", 10)
        val out = continueList(prev, enter(prev))
        assertEquals("  - nested\n  - ", out?.text)
    }

    @Test fun continueListExitsEmptyBullet() {
        val prev = tf("- ", 2)
        val out = continueList(prev, enter(prev))
        // Removes the marker and the newline; lands at start of the line.
        assertEquals("", out?.text)
        assertEquals(0, out?.selection?.start)
    }

    @Test fun continueListNoOpOnPlainLine() {
        val prev = tf("just text", 9)
        assertNull(continueList(prev, enter(prev)))
    }

    /** Regression: a note saved with a trailing newline (every org note is)
     *  means an inserted '\n' lands right before an existing '\n'. The old
     *  first-diff detection picked the wrong '\n' and rejected the
     *  continuation, so pressing Enter at the end of a bullet produced a bare
     *  blank line instead of the next bullet. */
    @Test fun continueListBeforeTrailingNewline() {
        val prev = tf("- item\n", 6) // caret at end of bullet, before the trailing \n
        val out = continueList(prev, enter(prev))
        assertEquals("- item\n- \n", out?.text)
        assertEquals(9, out?.selection?.start)
    }

    /** Inserting an item mid-list (caret at end of an item that is NOT the
     *  last line) must also continue. */
    @Test fun continueListMidDocument() {
        val prev = tf("- first\n- second\n", 7) // caret at end of "- first"
        val out = continueList(prev, enter(prev))
        assertEquals("- first\n- \n- second\n", out?.text)
    }

    /** Pressing Enter on the blank trailing line of a saved note does NOT
     *  invent a bullet (there's no list item to continue). */
    @Test fun continueListNoOpOnBlankTrailingLine() {
        val prev = tf("- item\n", 7) // caret after the trailing \n
        assertNull(continueList(prev, enter(prev)))
    }

    @Test fun continueListCarriesCheckbox() {
        val prev = tf("- [ ] buy milk", 14)
        val out = continueList(prev, enter(prev))
        assertEquals("- [ ] buy milk\n- [ ] ", out?.text)
        assertEquals(21, out?.selection?.start)
    }

    @Test fun continueListExitsEmptyCheckbox() {
        val prev = tf("- [ ]", 5)
        val out = continueList(prev, enter(prev))
        // Removes the marker+checkbox and the newline; lands at start of the line.
        assertEquals("", out?.text)
        assertEquals(0, out?.selection?.start)
    }

    @Test fun continueListExitsEmptyCheckboxWithTrailingSpace() {
        val prev = tf("- [ ] ", 6)
        val out = continueList(prev, enter(prev))
        assertEquals("", out?.text)
        assertEquals(0, out?.selection?.start)
    }

    @Test fun continueListExitsEmptyCheckboxBeforeTrailingNewline() {
        val prev = tf("- [ ]\n", 5)
        val out = continueList(prev, enter(prev))
        assertEquals("\n", out?.text)
        assertEquals(0, out?.selection?.start)
    }
}
