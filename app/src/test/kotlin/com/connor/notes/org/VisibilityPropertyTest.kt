package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `:VISIBILITY: folded` in a heading's PROPERTIES drawer sets only its
 *  initial fold state on open. */
class VisibilityPropertyTest {

    private val src = """
        #+title: Visibility fixture
        * Plain heading
        plain body
        * Folded heading
        :PROPERTIES:
        :VISIBILITY: folded
        :END:
        folded body
        ** Folded child
        child body
        * Other value heading
        :PROPERTIES:
        :VISIBILITY: children
        :END:
        other body
        * No drawer heading
        no drawer body
    """.trimIndent()

    private fun byTitle(doc: OrgDocument, title: String): OrgSection =
        doc.allSections().single { it.headline?.toPlainText()?.trim() == title }

    @Test
    fun parsesVisibilityPropertyFromDrawer() {
        val doc = OrgParser.parse(src)
        assertEquals("folded", byTitle(doc, "Folded heading").headline!!.visibilityProperty)
        assertTrue(byTitle(doc, "Folded heading").headline!!.hasFoldedVisibilityProperty())
        assertEquals("children", byTitle(doc, "Other value heading").headline!!.visibilityProperty)
        assertFalse(byTitle(doc, "Other value heading").headline!!.hasFoldedVisibilityProperty())
        assertNull(byTitle(doc, "Plain heading").headline!!.visibilityProperty)
        assertFalse(byTitle(doc, "Plain heading").headline!!.hasFoldedVisibilityProperty())
        assertNull(byTitle(doc, "No drawer heading").headline!!.visibilityProperty)
    }

    @Test
    fun propertyKeyAndValueAreCaseInsensitive() {
        val doc = OrgParser.parse("* H\n:PROPERTIES:\n:visibility: Folded\n:END:\nbody\n")
        val h = doc.sections.single().headline!!
        assertTrue(h.hasFoldedVisibilityProperty())
        assertEquals(Visibility.folded, parseExpanded("* H\n:PROPERTIES:\n:visibility: Folded\n:END:\nbody\n").sections.single().headline!!.visibility)
    }

    @Test
    fun initialFoldState_foldedOnlyForVisibilityFolded() {
        val doc = parseExpanded(src)
        assertEquals(Visibility.subtree, byTitle(doc, "Plain heading").headline!!.visibility)
        assertEquals(Visibility.folded, byTitle(doc, "Folded heading").headline!!.visibility)
        assertEquals(Visibility.subtree, byTitle(doc, "Other value heading").headline!!.visibility)
        assertEquals(Visibility.subtree, byTitle(doc, "No drawer heading").headline!!.visibility)
    }

    @Test
    fun carryFoldState_manualUnfoldSurvivesReparse() {
        val opened = parseExpanded(src)
        val folded = byTitle(opened, "Folded heading")
        // Manual unfold, as a heading tap produces.
        opened.cycleVisibilityOf(folded)
        assertFalse(folded.headline!!.visibility == Visibility.folded)

        val refreshed = parseExpanded(src)
        assertEquals(Visibility.folded, byTitle(refreshed, "Folded heading").headline!!.visibility)
        carryFoldState(opened, refreshed)
        assertEquals(
            folded.headline!!.visibility,
            byTitle(refreshed, "Folded heading").headline!!.visibility,
        )
        // A fresh open (no carry) applies the property again.
        assertEquals(Visibility.folded, byTitle(parseExpanded(src), "Folded heading").headline!!.visibility)
    }

    @Test
    fun carryFoldState_manualFoldOfPlainHeadingSurvivesToo() {
        val opened = parseExpanded(src)
        byTitle(opened, "Plain heading").headline!!.visibility = Visibility.folded
        val refreshed = parseExpanded(src)
        carryFoldState(opened, refreshed)
        assertEquals(Visibility.folded, byTitle(refreshed, "Plain heading").headline!!.visibility)
    }

    @Test
    fun serializerKeepsDrawerAndAddsNoFoldState() {
        val out = OrgSerializer.serialize(parseExpanded(src))
        assertTrue(out.contains(":VISIBILITY: folded"))
        assertTrue(out.contains(":VISIBILITY: children"))
        assertTrue(out.contains("folded body"))
    }
}
