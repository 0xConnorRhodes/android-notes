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

    @Test fun continuesItemWithTrailingSpace() {
        val c = listContinuationFor("- item ") as ListContinuation.Continue
        assertEquals("- ", c.prefix)
        assertEquals("- [ ] ", (listContinuationFor("- [ ] buy milk ") as ListContinuation.Continue).prefix)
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

    /** Gboard auto-space / voice dictation: trailing space is *replaced* by
     *  `\n` (length unchanged), not inserted after it. The old +1-at-caret
     *  detector rejected this, so Enter on `- item ` produced a bare blank
     *  line. */
    @Test fun continueListReplacesTrailingSpaceWithNewline() {
        val prev = tf("- item ", 7)
        val out = continueList(prev, replaceTrailingWsWithNl(prev))
        assertEquals("- item\n- ", out?.text)
        assertEquals(9, out?.selection?.start)
    }

    @Test fun continueListReplacesTrailingSpaceOnCheckbox() {
        val prev = tf("- [ ] buy milk ", 15)
        val out = continueList(prev, replaceTrailingWsWithNl(prev))
        assertEquals("- [ ] buy milk\n- [ ] ", out?.text)
        assertEquals(21, out?.selection?.start)
    }

    @Test fun continueListReplacesTrailingSpaceOnOrdered() {
        val prev = tf("1. first ", 9)
        val out = continueList(prev, replaceTrailingWsWithNl(prev))
        assertEquals("1. first\n2. ", out?.text)
    }

    @Test fun continueListReplacesTrailingSpaceBeforeFileNewline() {
        val prev = tf("- item \n", 7)
        val out = continueList(prev, replaceTrailingWsWithNl(prev))
        assertEquals("- item\n- \n", out?.text)
    }

    @Test fun continueListReplacesMultipleTrailingSpaces() {
        val prev = tf("- item  ", 8)
        val out = continueList(prev, replaceTrailingWsWithNl(prev))
        assertEquals("- item\n- ", out?.text)
    }

    @Test fun continueListReplacesNbspWithNewline() {
        val prev = tf("- item\u00A0", 7)
        val out = continueList(prev, replaceTrailingWsWithNl(prev))
        assertEquals("- item\n- ", out?.text)
    }

    /** Classic insert of `\n` *after* a trailing space (length +1) must
     *  still continue — the completed line is `- item `, which is not empty. */
    @Test fun continueListKeepsTrailingSpaceOnClassicInsert() {
        val prev = tf("- item ", 7)
        val out = continueList(prev, enter(prev))
        assertEquals("- item \n- ", out?.text)
    }

    /** `commitText` sometimes leaves the caret *on* the newline instead of
     *  after it. We must not require next.selection == p+1. */
    @Test fun continueListWhenImeLeavesCaretOnNewline() {
        val prev = tf("- item", 6)
        val next = tf("- item\n", 6) // caret not advanced
        val out = continueList(prev, next)
        assertEquals("- item\n- ", out?.text)
        assertEquals(9, out?.selection?.start)
    }

    @Test fun continueListWhenImeLeavesCaretOnNewlineAfterCheckbox() {
        val prev = tf("- [ ] buy milk", 14)
        val next = tf("- [ ] buy milk\n", 14)
        val out = continueList(prev, next)
        assertEquals("- [ ] buy milk\n- [ ] ", out?.text)
    }

    /** Voice dictation composing span: `"milk "` → `"milk\n"` (space replaced
     *  inside the composition, caret at end). */
    @Test fun continueListCompositionReplacesTrailingSpace() {
        val prev = TextFieldValue(
            "- [ ] milk ",
            TextRange(11),
            TextRange(6, 11), // composing "milk "
        )
        val next = TextFieldValue("- [ ] milk\n", TextRange(11))
        val out = continueList(prev, next)
        assertEquals("- [ ] milk\n- [ ] ", out?.text)
        assertEquals(17, out?.selection?.start)
    }

    /** IME inserts `\n` plus a following space (auto-space on the new line).
     *  Eat that space; our prefix already ends with one. */
    @Test fun continueListEatsImeSpaceAfterNewline() {
        val prev = tf("- item", 6)
        val next = tf("- item\n ", 8)
        val out = continueList(prev, next)
        assertEquals("- item\n- ", out?.text)
        assertEquals(9, out?.selection?.start)
    }

    /** Phone telemetry 2026-08-16T17:49:07 (v48, voice dictation on a
     *  checkbox): IME inserted SPACE+NEWLINE in one edit (`inserted_cp=
     *  [32,10]`, delta=2, trailing_hs=0, composing span on the last word).
     *  The previous detector only allowed extra ws *after* the newline. */
    @Test fun continueListImeInsertsSpaceThenNewline() {
        val prev = tf("- [ ] buy milk", 14)
        val next = tf("- [ ] buy milk \n", 16)
        val out = continueList(prev, next)
        assertEquals("- [ ] buy milk \n- [ ] ", out?.text)
        assertEquals(22, out?.selection?.start)
    }

    @Test fun continueListImeInsertsSpaceThenNewlineWithComposition() {
        val prev = TextFieldValue(
            "- [ ] buy milk",
            TextRange(14),
            TextRange(8, 14), // composing span on the last word
        )
        val next = TextFieldValue("- [ ] buy milk \n", TextRange(16))
        val out = continueList(prev, next)
        assertEquals("- [ ] buy milk \n- [ ] ", out?.text)
    }

    @Test fun continueListImeInsertsSpaceThenNewlineOnPlainBullet() {
        val prev = tf("- item", 6)
        val next = tf("- item \n", 8)
        val out = continueList(prev, next)
        assertEquals("- item \n- ", out?.text)
    }

    @Test fun continueListCrlfInsert() {
        val prev = tf("- item", 6)
        val next = tf("- item\r\n", 8)
        val out = continueList(prev, next)
        assertEquals("- item\r\n- ", out?.text)
    }

    @Test fun continueListExitReplacesTrailingSpaceOnEmptyCheckbox() {
        val prev = tf("- [ ] ", 6)
        val out = continueList(prev, replaceTrailingWsWithNl(prev))
        assertEquals("", out?.text)
        assertEquals(0, out?.selection?.start)
    }

    @Test fun continueListStillNoOpOnPlainLineWithTrailingSpace() {
        val prev = tf("just text ", 10)
        assertNull(continueList(prev, replaceTrailingWsWithNl(prev)))
        assertNull(continueList(prev, enter(prev)))
    }

    // ---- miss telemetry: fire only when a list-Enter slipped through ----

    @Test fun missPayloadNullWhenContinuationApplied() {
        val prev = tf("- item", 6)
        assertNull(listContinuationMissPayload(prev, enter(prev)))
        val spaced = tf("- item ", 7)
        assertNull(listContinuationMissPayload(spaced, replaceTrailingWsWithNl(spaced)))
        val box = tf("- [ ] buy milk ", 15)
        assertNull(listContinuationMissPayload(box, replaceTrailingWsWithNl(box)))
        val spaceNl = tf("- [ ] buy milk", 14)
        assertNull(listContinuationMissPayload(spaceNl, tf("- [ ] buy milk \n", 16)))
    }

    @Test fun missPayloadNullWhenNotAListLine() {
        val prev = tf("just text", 9)
        assertNull(listContinuationMissPayload(prev, enter(prev)))
    }

    // Autocorrect-on-Enter (telemetry list_cont_miss v61 2026-09-19):
    // IME recommits the last word capitalized *and* adds the newline in one
    // edit — "ipad" → "iPad\n". Must continue, not miss.
    @Test fun continueListAutocorrectCapitalizeAndNewline() {
        val prev = tf("- item", 6)
        val next = tf("- Item\n", 7)
        val out = continueList(prev, next)
        assertEquals("- Item\n- ", out?.text)
        assertEquals(9, out?.selection?.start)
        assertNull(listContinuationMissPayload(prev, next))
    }

    // Real telemetry miss: "ipad" → "iPad\n" on a checkbox item.
    @Test fun continueListAutocorrectIpadOnCheckbox() {
        val prev = tf("- [ ] ipad", 10)
        val out = continueList(prev, tf("- [ ] iPad\n", 11))
        assertEquals("- [ ] iPad\n- [ ] ", out?.text)
        // Cursor at the end: "- [ ] iPad\n- [ ] " is 17 chars (the original
        // 19 was a hand-count that pointed past the asserted text).
        assertEquals(17, out?.selection?.start)
    }

    // Real telemetry miss: spelling fix "folloowing" → "following\n".
    @Test fun continueListAutocorrectSpellingFix() {
        val prev = tf("- folloowing", 12)
        val out = continueList(prev, tf("- following\n", 13))
        assertEquals("- following\n- ", out?.text)
    }

    // Multi-line paste (two newlines in one edit) is not Enter.
    @Test fun continueListNoOpOnMultiLinePaste() {
        val prev = tf("- item", 6)
        assertNull(continueList(prev, tf("- item\nfoo\n", 11)))
        assertNull(listContinuationMissPayload(prev, tf("- item\nfoo\n", 11)))
    }

    /** Simulate the IME replacing trailing horizontal ws before the caret
     *  with a single `\n` (Gboard auto-space / voice-dictation Enter). */
    private fun replaceTrailingWsWithNl(prev: TextFieldValue): TextFieldValue {
        val p = prev.selection.end
        var ws = p
        while (ws > 0 && isHorizontalWs(prev.text[ws - 1])) ws--
        val next = prev.text.substring(0, ws) + "\n" + prev.text.substring(p)
        return TextFieldValue(next, TextRange(ws + 1, ws + 1))
    }
}
