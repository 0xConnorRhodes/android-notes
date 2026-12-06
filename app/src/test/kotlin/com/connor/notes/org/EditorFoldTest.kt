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
            if (d in (ellipsisStart + 1) until p.displayText.length) continue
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
    fun editOnVisibleLineLeavesHiddenTextIntact() {
        // Simulate what the editor does: the field edits source text; the
        // projection of the edited text must keep the folded block's lines
        // byte-identical in the source.
        val state = parseExpanded(src).editorFoldState()
        val edited = src.replace("mobility work", "mobility work!")
        val p = buildEditorFoldProjection(edited, state)
        assertEquals(edited, p.sourceText)
        assertTrue(p.sourceText.contains(":VISIBILITY: folded"))
        assertTrue(p.sourceText.contains("links"))
        assertFalse(p.displayText.contains("links"))
    }
}
