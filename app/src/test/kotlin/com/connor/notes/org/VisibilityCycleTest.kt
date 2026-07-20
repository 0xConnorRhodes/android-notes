package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Content-aware headline fold taps (`cycleVisibilityOf`). */
class VisibilityCycleTest {

    private fun parseFolded(src: String): OrgDocument =
        OrgParser.parse(src.trimIndent()).also { applyDefaultVisibility(it) }

    @Test
    fun bodyOnlySection_skipsUselessMiddleTap() {
        val doc = parseFolded(
            """
            * Parent
            body text
            """,
        )
        val parent = doc.sections.single()
        assertEquals(Visibility.folded, parent.headline!!.visibility)

        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.children, parent.headline!!.visibility)
        assertTrue(parent.isFullyUnfolded())

        // Second tap folds — no children→subtree no-op in between.
        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.folded, parent.headline!!.visibility)
    }

    @Test
    fun oneLevelChildHeadlines_skipsUselessMiddleTap() {
        val doc = parseFolded(
            """
            * Parent
            ** Child A
            ** Child B
            """,
        )
        val parent = doc.sections.single()

        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.children, parent.headline!!.visibility)
        assertEquals(Visibility.folded, parent.childrenSections[0].headline!!.visibility)
        assertTrue(parent.isFullyUnfolded())

        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.folded, parent.headline!!.visibility)
    }

    @Test
    fun nestedSubtree_needsSecondTapToFullyExpand() {
        val doc = parseFolded(
            """
            * Parent
            ** Child
            child body
            *** Grandchild
            """,
        )
        val parent = doc.sections.single()
        val child = parent.childrenSections.single()

        // Tap 1: first level only (child headline, still folded).
        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.children, parent.headline!!.visibility)
        assertEquals(Visibility.folded, child.headline!!.visibility)
        assertFalse(parent.isFullyUnfolded())

        // Tap 2: fully expand.
        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.subtree, parent.headline!!.visibility)
        assertEquals(Visibility.subtree, child.headline!!.visibility)
        assertTrue(parent.isFullyUnfolded())

        // Tap 3: fold.
        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.folded, parent.headline!!.visibility)
    }

    @Test
    fun emptySection_togglesFoldedAndSubtree() {
        val doc = parseFolded("* Lonely\n")
        val section = doc.sections.single()
        assertTrue(section.isEmpty)

        doc.cycleVisibilityOf(section)
        assertEquals(Visibility.subtree, section.headline!!.visibility)

        doc.cycleVisibilityOf(section)
        assertEquals(Visibility.folded, section.headline!!.visibility)
    }

    @Test
    fun partialFoldInsideSubtree_tapFullyExpandsAgain() {
        val doc = parseFolded(
            """
            * Parent
            ** Child
            body
            """,
        )
        val parent = doc.sections.single()
        val child = parent.childrenSections.single()

        // Fully expand, then fold just the child.
        parent.headline!!.visibility = Visibility.subtree
        child.headline!!.visibility = Visibility.subtree
        child.headline!!.visibility = Visibility.folded
        assertFalse(parent.isFullyUnfolded())

        doc.cycleVisibilityOf(parent)
        assertEquals(Visibility.subtree, parent.headline!!.visibility)
        assertEquals(Visibility.subtree, child.headline!!.visibility)
    }
}
