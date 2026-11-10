package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the pure refile logic ([OrgDocument.refileSection],
 *  [OrgDocument.refileTargets], [OrgDocument.parentOf]): subtree move,
 *  level adjustment up and down, last-child placement, top-level refile,
 *  self/descendant rejection, current-parent handling, and the metadata
 *  (tags / TODO / planning / property drawer) that travels on the headline.
 *  Run on the build machine with `./gradlew :app:test`. */
class RefileSectionTest {

    private fun doc(text: String): OrgDocument = OrgParser.parse(text.trimIndent())

    private fun section(d: OrgDocument, title: String): OrgSection {
        fun walk(list: List<OrgSection>): OrgSection? {
            for (s in list) {
                if (s.headline?.toPlainText() == title) return s
                walk(s.childrenSections)?.let { return it }
            }
            return null
        }
        return walk(d.sections) ?: error("no section titled $title")
    }

    private fun childTitles(s: OrgSection): List<String> =
        s.childrenSections.mapNotNull { it.headline?.toPlainText() }

    // --- subtree move + level adjust ---------------------------------------

    @Test
    fun movesSubtreeUnderTargetAsLastChildWithMetadata() {
        val d = doc("""
            #+title: test
            * channels
            ** subscribed
            sub body
            ** archived
            *** d dames
            :PROPERTIES:
            :ID: dames-id
            :END:
            SCHEDULED: <2026-01-05 Mon>
            see the [[https://example.com][dames link]]
        """.trimIndent())
        val dames = section(d, "d dames")
        val result = d.refileSection(dames, section(d, "subscribed"))!!
        val markup = OrgSerializer.serialize(result.doc)

        // Sits under subscribed, AFTER its body, level adjusted 3 -> 3.
        val subscribed = section(result.doc, "subscribed")
        assertEquals(listOf("d dames"), childTitles(subscribed))
        assertEquals(3, result.moved.headline?.level)
        assertTrue("archived must have lost the subtree", childTitles(section(result.doc, "archived")).isEmpty())
        assertTrue(markup.contains("see the [[https://example.com][dames link]]"))
        // Body, planning line and property drawer all traveled with the heading.
        assertTrue(markup.contains(":ID: dames-id"))
        assertTrue(markup.contains("SCHEDULED: <2026-01-05 Mon>"))
        // The moved heading is gone from under archived in the serialized text.
        val archivedBlock = markup.substringAfter("** archived").substringBefore("**")
        assertFalse(archivedBlock.contains("dames"))

        // result.moved is the instance present in the returned document
        // (identity-based scroll-to depends on it).
        assertTrue(result.doc.allSections().any { it === result.moved })
    }

    @Test
    fun tagsAndTodoKeywordTravelWithTheHeadline() {
        val d = doc("""
            * a
            ** moving :tag1:tag2:
            *** inner
            inner body
            * target
        """.trimIndent())
        val moved = section(d, "moving")
        val leveled = OrgSection(
            moved.headline!!.copy(keyword = "TODO"),
            moved.body,
        )
        val withTodo = d.replaceNode(moved, leveled) as OrgDocument
        val result = withTodo.refileSection(section(withTodo, "moving"), section(withTodo, "target"))!!
        val h = result.moved.headline!!
        assertEquals(2, h.level)
        assertEquals("TODO", h.keyword)
        assertEquals(listOf("tag1", "tag2"), h.tags)
        assertEquals(listOf("inner"), childTitles(result.moved))
        assertEquals(3, section(result.doc, "inner").headline?.level)
    }

    @Test
    fun levelsAdjustDownwardUnderShallowerTarget() {
        val d = doc("""
            * target
            * hold
            *** moving
            m body
        """.trimIndent())
        val result = d.refileSection(section(d, "moving"), section(d, "target"))!!
        assertEquals(2, result.moved.headline?.level)
        val markup = OrgSerializer.serialize(result.doc)
        assertTrue(markup.contains("** moving"))
    }

    @Test
    fun levelsAdjustUpwardUnderDeeperTarget() {
        val d = doc("""
            * hold
            ** moving
            m body
            *** inner
            * top
            *** deep target
            dt body
        """.trimIndent())
        val result = d.refileSection(section(d, "moving"), section(d, "deep target"))!!
        assertEquals(4, result.moved.headline?.level)
        // Its own children shifted by the same delta (+2): 3 -> 5.
        assertEquals(5, result.moved.childrenSections.single().headline?.level)
        // Landed as the last child of the deep target.
        assertEquals("moving", childTitles(section(result.doc, "deep target")).single())
    }

    // --- last child / top level --------------------------------------------

    @Test
    fun landsAfterExistingChildrenOfTarget() {
        val d = doc("""
            * target
            ** first
            ** second
            * moving
        """.trimIndent())
        val result = d.refileSection(section(d, "moving"), section(d, "target"))!!
        assertEquals(listOf("first", "second", "moving"), childTitles(section(result.doc, "target")))
    }

    @Test
    fun topLevelRefileLandsLastAtLevelOne() {
        val d = doc("""
            * first
            ** moving
            m body
            *** inner
            * last
        """.trimIndent())
        val result = d.refileSection(section(d, "moving"), null)!!
        val out = result.doc.sections.filter { it.headline != null }
        assertEquals(listOf("first", "last", "moving"), out.map { it.headline!!.toPlainText() })
        assertEquals(1, result.moved.headline?.level)
        // Descendants shifted by +1: ** moving / *** inner.
        assertEquals(2, result.moved.childrenSections.single().headline?.level)
        val markup = OrgSerializer.serialize(result.doc)
        assertTrue(markup.contains("* moving"))
        assertTrue(markup.contains("** inner"))
    }

    // --- rejection ----------------------------------------------------------

    @Test
    fun selfAndDescendantTargetsRejected() {
        val d = doc("""
            * parent
            ** child
            *** grandchild
            * other
        """.trimIndent())
        assertNull("refile to itself", d.refileSection(section(d, "parent"), section(d, "parent")))
        assertNull("refile under own child", d.refileSection(section(d, "parent"), section(d, "child")))
        assertNull("refile under own grandchild", d.refileSection(section(d, "parent"), section(d, "grandchild")))
        // Deeper movers reject their own subtree too.
        assertNull(d.refileSection(section(d, "child"), section(d, "grandchild")))
    }

    @Test
    fun destinationIndexShiftsAfterCuttingTheMover() {
        // The e2e-caught bug: mover at sections[0], destination at sections[1].
        // Cutting the mover pulls inbox up to index 0; a destinationPath
        // computed before the cut pointed at hold — the mover landed under
        // the WRONG heading.
        val d = doc("""
            * channels
            ** subscribed
            sub body
            ** archived
            * inbox
            inbox body
            * hold
            hold body
        """.trimIndent())
        val result = d.refileSection(section(d, "channels"), section(d, "inbox"))!!
        assertEquals(listOf("inbox", "hold"), result.doc.sections.map { it.headline!!.toPlainText() })
        val inbox = section(result.doc, "inbox")
        assertEquals(listOf("channels"), childTitles(inbox))
        assertEquals(2, result.moved.headline?.level)
        assertEquals(3, section(result.doc, "subscribed").headline?.level)
        assertTrue("hold must keep its body and stay empty of the subtree", childTitles(section(result.doc, "hold")).isEmpty())
        assertTrue(OrgSerializer.serialize(result.doc).contains("hold body"))
        // Identity in the result for scroll-to.
        assertTrue(result.doc.allSections().any { it === result.moved })
    }

    @Test
    fun destinationInSectionAfterTheMoversParent() {
        val d = doc("""
            * a
            ** mover
            m body
            * b
            ** dest
            d body
        """.trimIndent())
        val result = d.refileSection(section(d, "mover"), section(d, "dest"))!!
        // dest is level 2; mover moves to level 3 under it, as its last child.
        assertEquals(listOf("mover"), childTitles(section(result.doc, "dest")))
        assertEquals(3, result.moved.headline?.level)
        assertEquals("a", result.doc.sections.first().headline!!.toPlainText())
        assertTrue(section(result.doc, "a").childrenSections.isEmpty())
    }

    @Test
    fun currentParentReordersToBottom() {
        // Allowed by the pure function (picker grays it out in the UI).
        val d = doc("""
            * parent
            ** first
            ** moving
            ** last
            * other
        """.trimIndent())
        val result = d.refileSection(section(d, "moving"), section(d, "parent"))!!
        assertEquals(listOf("first", "last", "moving"), childTitles(section(result.doc, "parent")))
        assertEquals(2, result.moved.headline?.level)
    }

    @Test
    fun missingSectionsRefused() {
        val d = doc("* a\n* b\n")
        val orphan = OrgParser.parse("* orphan\n").sections.first()
        assertNull(d.refileSection(orphan, section(d, "b")))
        assertNull(d.refileSection(section(d, "a"), orphan))
    }

    // --- siblings, keywords, undo-friendly output ---------------------------

    @Test
    fun siblingsAndDocumentKeywordsUntouched() {
        val d = doc("""
            #+TODO: TODO NEXT | DONE
            * hold
            keep body
            * moving
            m body
        """.trimIndent())
        val result = d.refileSection(section(d, "moving"), section(d, "hold"))!!
        val custom = result.doc.todoSettings.sequences.first { it.keywords != TodoSettings.default.sequences.first().keywords }
        assertEquals(listOf("TODO", "NEXT"), custom.keywords)
        assertEquals(listOf("DONE"), custom.doneKeywords)
        val markup = OrgSerializer.serialize(result.doc)
        assertTrue(markup.contains("keep body"))
        assertTrue(markup.contains("#+TODO: TODO NEXT | DONE"))
        // Round-trips through the parser with the same structure: moving is
        // now a level-2 child of hold, so hold is the only top-level heading.
        val reparsed = OrgParser.parse(markup)
        assertEquals(listOf("hold"), reparsed.sections.map { it.headline!!.toPlainText() })
        assertEquals(listOf("moving"), childTitles(reparsed.sections.first()))
    }

    // --- picker data --------------------------------------------------------

    @Test
    fun refileTargetsListDocumentOrderWithAncestorPaths() {
        val d = doc("""
            * channels
            ** archived
            *** d dames
            * inbox
        """.trimIndent())
        val targets = d.refileTargets()
        assertEquals(
            listOf("channels", "archived", "d dames", "inbox"),
            targets.map { it.section.headline!!.toPlainText() },
        )
        assertEquals("", targets[0].pathLabel)
        assertEquals("channels", targets[1].pathLabel)
        assertEquals("channels > archived", targets[2].pathLabel)
        assertEquals("", targets[3].pathLabel)
    }

    @Test
    fun parentOfResolvesImmediateParentAndTopLevel() {
        val d = doc("""
            * channels
            ** archived
            *** d dames
            * inbox
        """.trimIndent())
        assertEquals("channels", section(d, "archived").let { d.parentOf(it)!!.headline!!.toPlainText() })
        assertEquals("archived", section(d, "d dames").let { d.parentOf(it)!!.headline!!.toPlainText() })
        assertNull("top-level heading has no parent", d.parentOf(section(d, "inbox")))
    }

    @Test
    fun subtreeContainsSelfAndDescendantsOnly() {
        val d = doc("""
            * a
            ** b
            *** c
            * x
        """.trimIndent())
        val a = section(d, "a")
        assertTrue(subtreeContains(a, a))
        assertTrue(subtreeContains(a, section(d, "b")))
        assertTrue(subtreeContains(a, section(d, "c")))
        assertFalse(subtreeContains(a, section(d, "x")))
    }
}
