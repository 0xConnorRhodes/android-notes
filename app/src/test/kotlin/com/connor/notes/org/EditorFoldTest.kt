package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Editor folding: fold state extraction/application, the display
 *  projection (visible lines + ellipsis), and its offset mapping. */
class EditorFoldTest {

    private val src = """
        #+title: Gym
        * Warm-up
        mobility work
        * Today's session
        ** Back squat
        5x5
        ** Overhead press
        3x8
        * Reference
        :PROPERTIES:
        :VISIBILITY: folded
        :END:
        links
    """.trimIndent()

    private fun idOf(text: String, title: String): HeadlineId {
        val doc = OrgParser.parse(text)
        val ids = doc.headlineIds()
        val section = doc.allSections().single {
            it.headline?.toPlainText()?.trim() == title
        }
        return ids.getValue(section)
    }

    @Test
    fun foldStateFromVisibilityProperty() {
        val state = parseExpanded(src).editorFoldState()
        assertEquals(setOf(idOf(src, "Reference")), state.folded)
        assertTrue(state.bodyFolded.isEmpty())
    }

    @Test
    fun applyFoldStateWritesVisibilityBack() {
        val doc = OrgParser.parse(src)
        val state = EditorFoldState(
            folded = setOf(idOf(src, "Warm-up")),
            bodyFolded = setOf(idOf(src, "Today's session")),
        )
        doc.applyEditorFoldState(state)
        val byTitle = doc.allSections().associateBy { it.headline?.toPlainText()?.trim() }
        assertEquals(Visibility.folded, byTitle["Warm-up"]!!.headline!!.visibility)
        assertEquals(Visibility.contents, byTitle["Today's session"]!!.headline!!.visibility)
        assertEquals(Visibility.subtree, byTitle["Reference"]!!.headline!!.visibility)
        assertEquals(Visibility.subtree, byTitle["Back squat"]!!.headline!!.visibility)
    }

    @Test
    fun projectionHidesFoldedSubtreeWithEllipsisOnly() {
        val state = parseExpanded(src).editorFoldState()
        val p = buildEditorFoldProjection(src, state)
        val lines = p.displayText.split("\n")
        assertEquals(
            listOf(
                "#+title: Gym",
                "* Warm-up",
                "mobility work",
                "* Today's session",
                "** Back squat",
                "5x5",
                "** Overhead press",
                "3x8",
                "* Reference ···",
            ),
            lines,
        )
        // The source is never altered by projecting it.
        assertEquals(src, p.sourceText)
    }

    @Test
    fun projectionWithoutFoldsIsIdentity() {
        val p = buildEditorFoldProjection(src, EditorFoldState.NONE)
        assertEquals(src, p.displayText)
        for (o in 0..src.length) {
            assertEquals(o, p.displayOffset(o))
            assertEquals(o, p.sourceOffset(o))
        }
    }

    @Test
    fun foldedParentHidesChildHeadings() {
        val state = EditorFoldState(folded = setOf(idOf(src, "Today's session")))
        val p = buildEditorFoldProjection(src, state)
        val squat = p.headings.single { it.id == idOf(src, "Back squat") }
        assertEquals(-1, squat.displayLine)
        val session = p.headings.single { it.id == idOf(src, "Today's session") }
        assertTrue(session.folded)
        assertTrue(session.hasContent)
        assertFalse(p.displayText.contains("5x5"))
    }

    @Test
    fun bodyFoldHidesOwnBodyButShowsChildren() {
        val text = """
            * Parent
            parent body
            ** Child
            child body
            * Next
        """.trimIndent()
        val state = EditorFoldState(bodyFolded = setOf(idOf(text, "Parent")))
        val p = buildEditorFoldProjection(text, state)
        assertEquals(
            listOf("* Parent ···", "** Child", "child body", "* Next"),
            p.displayText.split("\n"),
        )
    }

    @Test
    fun offsetMappingRoundTripsVisibleText() {
        val state = parseExpanded(src).editorFoldState()
        val p = buildEditorFoldProjection(src, state)
        // Every display offset maps to a source offset and back — except
        // offsets strictly inside the ellipsis, which collapse to the end
        // of the heading line by design.
        val ellipsisStart = p.displayText.length - FOLD_ELLIPSIS.length
        for (d in 0..p.displayText.length) {
            if (d in ellipsisStart until p.displayText.length) continue
            assertEquals(d, p.displayOffset(p.sourceOffset(d)))
        }
        // Visible source offsets round-trip too.
        val hiddenStart = src.indexOf(":PROPERTIES:")
        val hiddenEnd = src.length
        for (o in 0..src.length) {
            if (o in hiddenStart..hiddenEnd) continue
            assertEquals(o, p.sourceOffset(p.displayOffset(o)))
        }
    }

    @Test
    fun hiddenOffsetsCollapseToFoldPoint() {
        val state = parseExpanded(src).editorFoldState()
        val p = buildEditorFoldProjection(src, state)
        val foldPoint = p.displayText.length // end of "* Reference ···"
        assertEquals(foldPoint, p.displayOffset(src.indexOf("links")))
        assertEquals(foldPoint, p.displayOffset(src.indexOf(":PROPERTIES:")))
        // Tapping the ellipsis lands at the end of the heading's source line.
        val headingEnd = src.indexOf("* Reference") + "* Reference".length
        assertEquals(headingEnd, p.sourceOffset(foldPoint))
        assertEquals(headingEnd, p.sourceOffset(foldPoint - 1))
    }

    @Test
    fun headingHidingFindsOutermostFolder() {
        val state = EditorFoldState(folded = setOf(idOf(src, "Today's session")))
        val p = buildEditorFoldProjection(src, state)
        val childBodyLine = src.split("\n").indexOf("5x5")
        val hider = p.headingHiding(childBodyLine)
        assertEquals(idOf(src, "Today's session"), hider?.id)
        assertNull(p.headingHiding(0))
        assertTrue(p.isHiddenLine(childBodyLine))
        assertFalse(p.isHiddenLine(1))
    }

    @Test
    fun toggleCyclesFoldUnfold() {
        val id = idOf(src, "Warm-up")
        val s0 = EditorFoldState.NONE
        val s1 = s0.toggle(id)
        assertTrue(id in s1.folded)
        val s2 = s1.toggle(id)
        assertTrue(id !in s2.folded && id !in s2.bodyFolded)
        // A body-only fold unfolds on toggle instead of folding harder.
        val b = EditorFoldState(bodyFolded = setOf(id))
        assertEquals(EditorFoldState.NONE, b.toggle(id))
        // Unfold reveals without touching other headings.
        val other = idOf(src, "Reference")
        val both = EditorFoldState(folded = setOf(id, other))
        assertEquals(setOf(other), both.unfold(id).folded)
    }

    @Test
    fun encodeDecodeRoundTrips() {
        val text = """
            * Alpha :work:gym:
            a
            * Beta
            b
        """.trimIndent()
        val state = EditorFoldState(
            folded = setOf(idOf(text, "Alpha")),
            bodyFolded = setOf(idOf(text, "Beta")),
        )
        assertEquals(state, decodeFoldState(state.encodeFoldState()))
        assertEquals(EditorFoldState.NONE, decodeFoldState(""))
        assertNull(decodeFoldState(null))
    }

    @Test
    fun longHeadingStaysOneDisplayLine() {
        val long = "* Accessory work and conditioning finisher for the end of the session"
        val text = "$long\nbody line\n* Next\nnext body"
        val state = EditorFoldState(folded = setOf(idOf(text, long.removePrefix("* "))))
        val p = buildEditorFoldProjection(text, state)
        assertEquals(listOf("$long ···", "* Next", "next body"), p.displayText.split("\n"))
        val heading = p.headings.first()
        assertEquals(0, heading.displayLine)
        assertTrue(heading.hasContent)
    }

    @Test
    fun childrenHiddenUnchangedGradesRoundTrip() {
        val doc = OrgParser.parse(src)
        val byTitle = doc.allSections().associateBy { it.headline?.toPlainText()?.trim() }
        byTitle["Warm-up"]!!.headline!!.visibility = Visibility.children
        byTitle["Today's session"]!!.headline!!.visibility = Visibility.hidden
        byTitle["Back squat"]!!.headline!!.visibility = Visibility.unchanged
        byTitle["Reference"]!!.headline!!.visibility = Visibility.contents
        val state = doc.editorFoldState()
        assertEquals(setOf(idOf(src, "Warm-up")), state.children)
        assertEquals(setOf(idOf(src, "Today's session")), state.hidden)
        assertTrue(state.unchanged.contains(idOf(src, "Back squat")))
        assertEquals(setOf(idOf(src, "Reference")), state.bodyFolded)
        // The encoding carries the fidelity grades too.
        assertEquals(state, decodeFoldState(state.encodeFoldState()))
        // Writing the state back onto a fresh parse restores every
        // heading's grade exactly: hidden stays hidden (never becomes a
        // fold), children stays children (never becomes contents or
        // subtree), and headings the test never touched keep the grade
        // the parser gave them.
        val expected = byTitle.mapValues { it.value.headline!!.visibility }
        val fresh = OrgParser.parse(src)
        fresh.applyEditorFoldState(state)
        val back = fresh.allSections().associateBy { it.headline?.toPlainText()?.trim() }
        for ((title, grade) in expected) {
            assertEquals("grade for $title", grade, back[title]!!.headline!!.visibility)
        }
    }

    @Test
    fun childrenGradeDisplaysLikeBodyFold() {
        val text = """
            * Parent
            parent body
            ** Child
            child body
            * Next
        """.trimIndent()
        val state = EditorFoldState(children = setOf(idOf(text, "Parent")))
        val p = buildEditorFoldProjection(text, state)
        assertEquals(
            listOf("* Parent ···", "** Child", "child body", "* Next"),
            p.displayText.split("\n"),
        )
    }

    @Test
    fun guardInterceptsDeleteForwardAtFoldedHeadingEnd() {
        // Defect simulation: caret at the end of the folded Reference
        // heading line, delete-forward. One shape the field reports is
        // the seam newline removed (heading line merged with the first
        // hidden line); the other is a source range spanning the whole
        // hidden section. Both must be intercepted, never applied.
        val state = parseExpanded(src).editorFoldState()
        val caret = src.indexOf("* Reference") + "* Reference".length
        val merged = src.replace("* Reference\n:PROPERTIES:", "* Reference:PROPERTIES:")
        val guard = guardFoldEdit(src, merged, caret, state)
        assertTrue(guard != null)
        assertEquals(caret, guard!!.caret)
        assertTrue(guard.unfoldedState.folded.isEmpty())
        val spanRemoved = src.substring(0, caret)
        val guard2 = guardFoldEdit(src, spanRemoved, caret, state)
        assertTrue(guard2 != null)
        assertTrue(guard2!!.unfoldedState.folded.isEmpty())
    }

    @Test
    fun guardInterceptsBackspaceAtStartOfLineAfterFold() {
        // Defect simulation: caret at the start of "* After" (the first
        // visible line after the folded section), backspace. The field
        // reports the newline at the end of the last hidden line removed,
        // merging it with the visible heading.
        val text = """
            * Folded
            body one
            body two
            * After
            after body
        """.trimIndent()
        val state = EditorFoldState(folded = setOf(idOf(text, "Folded")))
        val caret = text.indexOf("* After")
        val merged = text.replace("body two\n* After", "body two* After")
        val guard = guardFoldEdit(text, merged, caret, state)
        assertTrue(guard != null)
        assertEquals(caret, guard!!.caret)
        assertTrue(guard.unfoldedState.folded.isEmpty())
    }

    @Test
    fun guardInterceptsSelectionAcrossFoldReplacement() {
        // Select from a visible line across the folded Reference section
        // to the end of the document and type over it: the hidden text is
        // inside the replaced range, so the edit must be intercepted.
        val state = parseExpanded(src).editorFoldState()
        val selStart = src.indexOf("mobility work")
        val replaced = src.substring(0, selStart) + "X"
        val guard = guardFoldEdit(src, replaced, selStart, state)
        assertTrue(guard != null)
        assertEquals(selStart, guard!!.caret)
        assertTrue(guard.unfoldedState.folded.isEmpty())
    }

    @Test
    fun guardInterceptsSelectAllReplacement() {
        // No Select All special case: replacing the whole document
        // touches every fold, so it is intercepted and everything
        // unfolds; a second attempt edits fully visible text.
        val state = parseExpanded(src).editorFoldState()
        val guard = guardFoldEdit(src, "X", 0, state)
        assertTrue(guard != null)
        assertTrue(guard!!.unfoldedState.folded.isEmpty())
    }

    @Test
    fun guardLeavesVisibleEditsAlone() {
        val state = parseExpanded(src).editorFoldState()
        // Replacement confined to a visible line.
        assertNull(guardFoldEdit(src, src.replace("mobility work", "mobility work!"), 0, state))
        // Pure insertion at the end of the folded heading's own line.
        val caret = src.indexOf("* Reference") + "* Reference".length
        val inserted = src.substring(0, caret) + "x" + src.substring(caret)
        assertNull(guardFoldEdit(src, inserted, caret, state))
        // Deleting a character inside a visible line.
        val del = src.replace("mobility", "mobilit")
        assertNull(guardFoldEdit(src, del, 0, state))
        // No folds at all: nothing is ever intercepted.
        assertNull(guardFoldEdit(src, "X", 0, EditorFoldState.NONE))
    }

    @Test
    fun revealLoopUnfoldsNestedHiders() {
        // Parent and child both folded: the child's body is hidden by
        // two headings. headingHiding alone returns only the outermost;
        // the reveal loop must unfold both before the line is visible.
        val state = EditorFoldState(
            folded = setOf(idOf(src, "Today's session"), idOf(src, "Back squat")),
        )
        val p = buildEditorFoldProjection(src, state)
        val childBodyLine = src.split("\n").indexOf("5x5")
        assertEquals(idOf(src, "Today's session"), p.headingHiding(childBodyLine)?.id)
        assertEquals(
            listOf(idOf(src, "Today's session"), idOf(src, "Back squat")),
            p.hidersOf(childBodyLine).map { it.id },
        )
        val revealed = revealFoldState(state, p, childBodyLine)
        assertTrue(revealed.folded.isEmpty())
        assertFalse(buildEditorFoldProjection(src, revealed).isHiddenLine(childBodyLine))
    }

    @Test
    fun selectionInvariantUnfoldsWhatHidesTheSelection() {
        // The undo/redo invariant at the level it is implemented: a
        // restored selection inside hidden text unfolds its hiders, and
        // the boundary carets (end of the heading line, start of the
        // next visible line) count as visible and touch nothing.
        val state = parseExpanded(src).editorFoldState()
        val p = buildEditorFoldProjection(src, state)
        val inside = src.indexOf("links")
        assertTrue(p.rangeTouchesHidden(inside, inside))
        val unfolded = unfoldForRange(state, p, inside, inside)
        assertTrue(unfolded.folded.isEmpty())
        val headingEnd = src.indexOf("* Reference") + "* Reference".length
        assertFalse(p.rangeTouchesHidden(headingEnd, headingEnd))
        // A selection spanning the fold touches it even with both
        // endpoints visible.
        assertTrue(p.rangeTouchesHidden(src.indexOf("mobility work"), src.length))
    }

    @Test
    fun editOnVisibleLineLeavesHiddenTextIntact() {
        // Simulate what the editor does: the field edits source text; the
        // projection of the edited text must keep the folded block's lines
        // byte-identical in the source.
        val state = parseExpanded(src).editorFoldState()
        val edited = src.replace("mobility work", "mobility work!")
        val p = buildEditorFoldProjection(edited, state)
        assertEquals(edited, p.sourceText)
        assertTrue(p.sourceText.contains(":VISIBILITY: folded"))
        assertFalse(p.displayText.contains("links"))
    }

    // --- Fold range clamps at the section's last non-blank line ----------

    @Test
    fun foldLeavesTrailingBlankLinesVisible() {
        // Trailing blank separator lines between the subtree and the next
        // heading are not part of what the fold hides: Enter appends its
        // new line there and it must stay visible.
        val text = """
            * Folded
            body one
            body two

            * After
            after body
        """.trimIndent()
        val state = EditorFoldState(folded = setOf(idOf(text, "Folded")))
        val p = buildEditorFoldProjection(text, state)
        assertEquals(
            listOf("* Folded ···", "", "* After", "after body"),
            p.displayText.split("\n"),
        )
        val heading = p.headings.single { it.id == idOf(text, "Folded") }
        assertEquals(text.split("\n").indexOf("body two"), heading.hideEndLine)
        // The blank line is visible and belongs to no fold.
        val blankLine = text.split("\n").indexOf("")
        assertFalse(p.isHiddenLine(blankLine))
        assertNull(p.headingHiding(blankLine))
        // The hidden span stops at the blank line, so a caret on it (or a
        // newline inserted at its start) touches no hidden text.
        val blankStart = text.indexOf("\n* After") + 1
        assertFalse(p.rangeTouchesHidden(blankStart, blankStart))
    }

    @Test
    fun blankOnlySectionHidesNothing() {
        val text = """
            * Folded

            * After
        """.trimIndent()
        val state = EditorFoldState(folded = setOf(idOf(text, "Folded")))
        val p = buildEditorFoldProjection(text, state)
        // The fold hides no lines, so no ellipsis is warranted and the
        // blank line stays visible between the headings.
        assertEquals(
            listOf("* Folded", "", "* After"),
            p.displayText.split("\n"),
        )
        val heading = p.headings.single { it.id == idOf(text, "Folded") }
        assertEquals(heading.sourceLine, heading.hideEndLine)
        assertFalse(heading.hasContent)
        assertNull(p.hiddenSpan(heading))
    }

    @Test
    fun blankLinesAboveTheFoldStillHide() {
        // Only the trailing blanks are exempt: blank lines between the
        // heading and its content are part of the hidden section.
        val text = """
            * Folded

            body one
            * After
        """.trimIndent()
        val state = EditorFoldState(folded = setOf(idOf(text, "Folded")))
        val p = buildEditorFoldProjection(text, state)
        assertEquals(
            listOf("* Folded ···", "* After"),
            p.displayText.split("\n"),
        )
    }

    @Test
    fun bodyFoldAlsoStopsAtLastNonBlankLine() {
        val text = """
            * Parent
            parent body

            ** Child
            child body
        """.trimIndent()
        val state = EditorFoldState(bodyFolded = setOf(idOf(text, "Parent")))
        val p = buildEditorFoldProjection(text, state)
        assertEquals(
            listOf("* Parent ···", "", "** Child", "child body"),
            p.displayText.split("\n"),
        )
    }
}
