package com.connor.notes.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.connor.notes.org.EditorFoldState
import com.connor.notes.org.EditorFoldProjection
import com.connor.notes.org.FOLD_ELLIPSIS
import com.connor.notes.org.OrgParser
import com.connor.notes.org.allSections
import com.connor.notes.org.buildEditorFoldProjection
import com.connor.notes.org.headlineIds
import com.connor.notes.org.toPlainText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Enter on a folded heading's display line: the heading stands for its
 *  whole subtree, so the keystroke must land a new empty line after the
 *  subtree with the caret on it ([foldedHeadingEnter]) — never split the
 *  heading into a fold that re-hides the result. */
class FoldedHeadingEnterTest {

    private val text = """
        * Warm-up
        WARM-BODY
        * IDE Setup
        :PROPERTIES:
        :VISIBILITY: folded
        :END:
        SETUP-BODY
        ** Child one
        CHILD-ONE-BODY
        ** Child two
        CHILD-TWO-BODY
        * Tail heading
        TAIL-BODY
    """.trimIndent()

    private fun projection(state: EditorFoldState = EditorFoldState(folded = setOf(idOf(text, "IDE Setup")))):
        EditorFoldProjection = buildEditorFoldProjection(text, state)

    private fun idOf(t: String, title: String) = run {
        val doc = OrgParser.parse(t)
        val ids = doc.headlineIds()
        ids.getValue(doc.allSections().single { it.headline?.toPlainText()?.trim() == title })
    }

    private fun tv(s: String, caret: Int) = TextFieldValue(s, TextRange(caret, caret))

    /** prev caret at the end of the folded heading's source line; next is
     *  prev with one `\n` inserted there — the shape the IME reports when
     *  Enter lands after the ellipsis. */
    private fun reproPair(): Pair<TextFieldValue, TextFieldValue> {
        val caret = text.indexOf("* IDE Setup") + "* IDE Setup".length
        val prev = tv(text, caret)
        val next = tv(
            text.substring(0, caret) + "\n" + text.substring(caret),
            caret + 1,
        )
        return prev to next
    }

    @Test
    fun enterAtHeadingEndLandsAfterSubtree() {
        val (prev, next) = reproPair()
        val out = foldedHeadingEnter(prev, next, projection()) ?: error("redirect missing")
        assertEquals(
            text.replace("CHILD-TWO-BODY\n* Tail heading", "CHILD-TWO-BODY\n\n* Tail heading"),
            out.text,
        )
        // Caret on the new empty line: right after the inserted newline.
        val blankLineStart = out.text.indexOf("CHILD-TWO-BODY\n") + "CHILD-TWO-BODY\n".length + 1
        assertEquals(blankLineStart, out.selection.start)
        assertEquals(out.selection.start, out.selection.end)
        // The subtree's lines are byte-identical and the fold state that
        // applies to the edited text keeps every hidden line intact.
        assertTrue(out.text.contains("SETUP-BODY\n** Child one\nCHILD-ONE-BODY\n** Child two\nCHILD-TWO-BODY"))
    }

    @Test
    fun resultStaysVisibleUnderTheFold() {
        // Project the redirected text with the fold still on: the new
        // blank line is visible below the folded heading and the caret
        // offset maps onto it, not into hidden text.
        val (prev, next) = reproPair()
        val state = EditorFoldState(folded = setOf(idOf(text, "IDE Setup")))
        val out = foldedHeadingEnter(prev, next, buildEditorFoldProjection(text, state))
            ?: error("redirect missing")
        val p2 = buildEditorFoldProjection(out.text, state)
        assertEquals(
            listOf("* Warm-up", "WARM-BODY", "* IDE Setup ···", "", "* Tail heading", "TAIL-BODY"),
            p2.displayText.split("\n"),
        )
        val blankLine = out.text.split("\n").indexOf("")
        assertFalse(p2.isHiddenLine(blankLine))
        // The caret renders on the blank display line (right after the
        // folded heading's ellipsis line), not at the fold point itself.
        val blankDisplayStart = p2.displayText.indexOf("\n\n* Tail heading") + 2
        assertEquals(blankDisplayStart, p2.displayOffset(out.selection.start))
    }

    @Test
    fun enterMidTitleRedirectsTooInsteadOfSplittingTheHeading() {
        val caret = text.indexOf("* IDE Setup") + "* IDE".length
        val prev = tv(text, caret)
        val next = tv(
            text.substring(0, caret) + "\n" + text.substring(caret),
            caret + 1,
        )
        val out = foldedHeadingEnter(prev, next, projection()) ?: error("redirect missing")
        // The heading's title is intact; the newline landed after the
        // subtree, nowhere near the title.
        assertTrue(out.text.contains("* IDE Setup\n:PROPERTIES:"))
        assertFalse(out.text.contains("* IDE\n"))
        assertEquals(
            text.replace("CHILD-TWO-BODY\n* Tail heading", "CHILD-TWO-BODY\n\n* Tail heading"),
            out.text,
        )
    }

    @Test
    fun enterAtHeadingStartRedirectsToo() {
        val caret = text.indexOf("* IDE Setup")
        val prev = tv(text, caret)
        val next = tv(
            text.substring(0, caret) + "\n" + text.substring(caret),
            caret + 1,
        )
        val out = foldedHeadingEnter(prev, next, projection()) ?: error("redirect missing")
        assertEquals(
            text.replace("CHILD-TWO-BODY\n* Tail heading", "CHILD-TWO-BODY\n\n* Tail heading"),
            out.text,
        )
    }

    @Test
    fun unfoldedHeadingEnterIsNotRedirected() {
        // Caret at the end of the UNFOLDED Warm-up heading: plain split,
        // exactly what the field would do without any fold machinery.
        val caret = text.indexOf("* Warm-up") + "* Warm-up".length
        val prev = tv(text, caret)
        val next = tv(text.substring(0, caret) + "\n" + text.substring(caret), caret + 1)
        val p = buildEditorFoldProjection(text, EditorFoldState(folded = setOf(idOf(text, "IDE Setup"))))
        assertNull(foldedHeadingEnter(prev, next, p))
    }

    @Test
    fun bodyTextEnterIsNotRedirected() {
        // Caret at the end of the visible body line above the fold.
        val caret = text.indexOf("WARM-BODY") + "WARM-BODY".length
        val prev = tv(text, caret)
        val next = tv(text.substring(0, caret) + "\n" + text.substring(caret), caret + 1)
        assertNull(foldedHeadingEnter(prev, next, projection()))
    }

    @Test
    fun noFoldsAtAllFastPath() {
        val caret = text.indexOf("* IDE Setup") + "* IDE Setup".length
        val prev = tv(text, caret)
        val next = tv(text.substring(0, caret) + "\n" + text.substring(caret), caret + 1)
        val p = buildEditorFoldProjection(text, EditorFoldState.NONE)
        assertNull(foldedHeadingEnter(prev, next, p))
    }

    @Test
    fun nonEnterEditsAreNotRedirected() {
        val caret = text.indexOf("* IDE Setup") + "* IDE Setup".length
        val prev = tv(text, caret)
        // A plain character insertion, not a newline.
        val typed = tv(text.substring(0, caret) + "x" + text.substring(caret), caret + 1)
        assertNull(foldedHeadingEnter(prev, typed, projection()))
    }

    @Test
    fun newLineMappedToStartOfNextVisibleLineNeedsNoRedirect() {
        // One offset-mapping shape puts the IME's newline at the start of
        // the next visible line (after the subtree) instead of inside the
        // heading's line; the plain insertion already lands visibly there,
        // so the redirect declines.
        val caret = text.indexOf("* IDE Setup") + "* IDE Setup".length
        val prev = tv(text, caret)
        val tailAt = text.indexOf("* Tail heading")
        val next = tv(
            text.substring(0, tailAt) + "\n" + text.substring(tailAt),
            tailAt + 1,
        )
        assertNull(foldedHeadingEnter(prev, next, projection()))
    }

    @Test
    fun editReachingHiddenTextIsNotRedirected() {
        // A composing-span-shaped edit replacing from mid-title across the
        // seam into hidden text: the removed range leaves the heading's
        // line, so the fold guard owns this, never the redirect.
        val caret = text.indexOf("* IDE Setup") + "* IDE".length
        val spanEnd = text.indexOf(":END:") + 5
        val prev = TextFieldValue(text, TextRange(caret, spanEnd))
        val next = tv(text.substring(0, caret) + "\n" + text.substring(spanEnd), caret + 1)
        assertNull(foldedHeadingEnter(prev, next, projection()))
    }

    @Test
    fun selectionWithinHeadingLineIsReplacedByTheNewLine() {
        val lineStart = text.indexOf("* IDE Setup")
        val lineEnd = lineStart + "* IDE Setup".length
        val prev = TextFieldValue(text, TextRange(lineStart + 2, lineEnd))
        val next = tv(
            text.substring(0, lineStart + 2) + "\n" + text.substring(lineEnd),
            lineStart + 3,
        )
        val out = foldedHeadingEnter(prev, next, projection()) ?: error("redirect missing")
        // " IDE Setup" is gone from the title; the newline sits after the
        // subtree.
        assertEquals(
            text.replace("* IDE Setup", "* ").replace(
                "CHILD-TWO-BODY\n* Tail heading",
                "CHILD-TWO-BODY\n\n* Tail heading",
            ),
            out.text,
        )
        val blankLineStart = out.text.indexOf("CHILD-TWO-BODY\n") + "CHILD-TWO-BODY\n".length + 1
        assertEquals(blankLineStart, out.selection.start)
    }

    @Test
    fun bodyFoldedHeadingLandsAfterBodyBeforeChildren() {
        val t = """
            * Parent
            PARENT-BODY
            ** Child
            CHILD-BODY
            * Next
        """.trimIndent()
        val state = EditorFoldState(bodyFolded = setOf(idOf(t, "Parent")))
        val caret = t.indexOf("* Parent") + "* Parent".length
        val prev = tv(t, caret)
        val next = tv(t.substring(0, caret) + "\n" + t.substring(caret), caret + 1)
        val out = foldedHeadingEnter(prev, next, buildEditorFoldProjection(t, state))
            ?: error("redirect missing")
        assertEquals(
            t.replace("PARENT-BODY\n** Child", "PARENT-BODY\n\n** Child"),
            out.text,
        )
        val blankLineStart = out.text.indexOf("PARENT-BODY\n") + "PARENT-BODY\n".length + 1
        assertEquals(blankLineStart, out.selection.start)
    }

    @Test
    fun foldAtEndOfDocumentAppendsTheNewLine() {
        val t = """
            * Head
            HEAD-BODY
            ** Child
            CHILD-BODY
        """.trimIndent()
        val state = EditorFoldState(folded = setOf(idOf(t, "Head")))
        val caret = t.indexOf("* Head") + "* Head".length
        val prev = tv(t, caret)
        val next = tv(t.substring(0, caret) + "\n" + t.substring(caret), caret + 1)
        val out = foldedHeadingEnter(prev, next, buildEditorFoldProjection(t, state))
            ?: error("redirect missing")
        assertEquals("$t\n", out.text)
        assertEquals(out.text.length, out.selection.start)
    }

    @Test
    fun foldedHeadingDisplayCarriesTheEllipsisForTheRepro() {
        // The reported rendering: the folded heading shows `···` and the
        // caret maps after it, onto the heading's own source line.
        val p = projection()
        assertEquals(
            listOf(
                "* Warm-up",
                "WARM-BODY",
                "* IDE Setup$FOLD_ELLIPSIS",
                "* Tail heading",
                "TAIL-BODY",
            ),
            p.displayText.split("\n"),
        )
        val caret = text.indexOf("* IDE Setup") + "* IDE Setup".length
        assertEquals(caret, p.sourceOffset(p.displayOffset(caret)))
    }
}
