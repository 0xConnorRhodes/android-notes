package com.connor.notes.ui.narrow

import com.connor.notes.org.NarrowSlot
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.OrgSection
import com.connor.notes.org.pathTo
import com.connor.notes.org.spliceSectionEdit
import com.connor.notes.org.toPlainText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the pure slot splice behind the narrow editor's
 *  autosave (parse edited markup → re-level → replace the slot span).
 *  Core contract: NOTHING is refused — the buffer always lands in the doc,
 *  so the editor is never the only copy of typed text. Run on the build
 *  machine with `./gradlew :app:test`. */
class SpliceSectionEditTest {

    private fun section(doc: OrgDocument, title: String): OrgSection {
        fun walk(list: List<OrgSection>): OrgSection? {
            for (s in list) {
                if (s.headline?.toPlainText()?.contains(title) == true) return s
                walk(s.childrenSections)?.let { return it }
            }
            return null
        }
        return walk(doc.sections) ?: error("no section titled $title")
    }

    private fun slotFor(doc: OrgDocument, s: OrgSection): NarrowSlot {
        val path = doc.pathTo(s)!!
        return NarrowSlot(path.dropLast(1), path.last(), s.headline?.level ?: 1)
    }

    @Test
    fun splicesEditedBodyAndKeepsSiblings() {
        val doc = OrgParser.parse("* Before\nbefore body\n* Target\nold body\n* After\nafter body\n")
        val edited = spliceSectionEdit(doc, slotFor(doc, section(doc, "Target")), "* Target\nnew body\n")!!
        val markup = OrgSerializer.serialize(edited.doc)
        assertTrue(markup.contains("new body"))
        assertFalse(markup.contains("old body"))
        assertTrue(markup.contains("before body"))
        assertTrue(markup.contains("after body"))
        assertEquals("Target", edited.section!!.headline?.toPlainText())
    }

    @Test
    fun relevelsEditedSectionToOriginalDepth() {
        val doc = OrgParser.parse("* Parent\n** Child\nkid body\n* Sibling\n")
        // The editor seeds `** Child` — the edit comes back with level-1 stars
        // (e.g. toolbar insert-headline misuse), but the splice must restore
        // the original depth so the tree structure is unchanged.
        val edited = spliceSectionEdit(doc, slotFor(doc, section(doc, "Child")), "* Child\nkid body\n")!!
        val markup = OrgSerializer.serialize(edited.doc)
        assertTrue(markup.contains("** Child"))
        assertFalse(markup.contains("\n* Child"))
        assertTrue(markup.contains("* Sibling"))
    }

    @Test
    fun relevelsWholeSubtreeNotJustTopHeadline() {
        val doc = OrgParser.parse("* Parent\n** Child\n** Sub\nsub body\n")
        // Buffer re-typed at level 1: the child AND its `** Sub` must shift.
        val edited = spliceSectionEdit(doc, slotFor(doc, section(doc, "Child")), "* Child\n* Sub\nsub body\n")!!
        val markup = OrgSerializer.serialize(edited.doc)
        assertTrue(markup.contains("** Child"))
        assertTrue(markup.contains("** Sub"))
        assertFalse(markup.contains("\n* Sub\n"))
    }

    @Test
    fun preservesNestedSubtreeOfTheEditedSection() {
        val doc = OrgParser.parse("* Target\nbody\n** Sub\nsub body\n* After\n")
        val seed = OrgSerializer.serializeSection(section(doc, "Target"))
        val edited = spliceSectionEdit(doc, slotFor(doc, section(doc, "Target")), seed)!!
        val markup = OrgSerializer.serialize(edited.doc)
        assertTrue(markup.contains("sub body"))
        assertTrue(markup.contains("* After"))
    }

    // --- The 2026-09-12 data-loss bug: buffers that aren't exactly one
    //     headline-rooted section used to be REFUSED (silently). Now they
    //     must all splice. -------------------------------------------------

    @Test
    fun extraTopLevelHeadlineSplicesInAsSibling() {
        val doc = OrgParser.parse("* Before\nb\n* Target\nbody\n* After\na\n")
        // Typing an extra H1 in the narrowed buffer (the checklist-notes bug):
        // both sections land in the doc as siblings; nothing is dropped.
        val edited = spliceSectionEdit(
            doc, slotFor(doc, section(doc, "Target")),
            "* Target\nbody\n- example one\n- example two\n* Follow-up\n",
        )!!
        val markup = OrgSerializer.serialize(edited.doc)
        assertTrue(markup.contains("* Target"))
        assertTrue(markup.contains("- example one"))
        assertTrue(markup.contains("- example two"))
        assertTrue(markup.contains("* Before"))
        assertTrue(markup.contains("* After"))
        assertEquals("Target", edited.section!!.headline?.toPlainText())
        // And the sibling order is buffer order.
        assertTrue(markup.indexOf("- example one") > markup.indexOf("* Target"))
    }

    @Test
    fun headlinelessBufferKeepsTextAsSlotContent() {
        val doc = OrgParser.parse("* Before\nb\n* Target\nkeep me\n")
        // Deleting the headline line: the text stays in the doc (as slot
        // content), the view loses its anchor section.
        val edited = spliceSectionEdit(doc, slotFor(doc, section(doc, "Target")), "no headline here\n")!!
        assertNull(edited.section)
        val markup = OrgSerializer.serialize(edited.doc)
        assertTrue(markup.contains("no headline here"))
        assertTrue(markup.contains("* Before"))
        assertFalse(markup.contains("* Target"))
    }

    @Test
    fun headlinelessResaveDoesNotDuplicate() {
        // The anchor-drift trap: identity-based splicing re-merged the
        // prologue into the previous sibling on every save, duplicating it.
        // The slot rewrites the same span wholesale, so resaving is stable.
        val doc = OrgParser.parse("* Before\nb\n* Target\nkeep me\n")
        val slot = slotFor(doc, section(doc, "Target"))
        val s1 = spliceSectionEdit(doc, slot, "text no headline\n")!!
        val s2 = spliceSectionEdit(s1.doc, slot, "text no headline\nmore typed\n")!!
        val markup = OrgSerializer.serialize(s2.doc)
        assertEquals(1, Regex("text no headline").findAll(markup).count())
        assertTrue(markup.contains("more typed"))
    }

    @Test
    fun blankBufferDeletesSectionAndKeepsSiblings() {
        val doc = OrgParser.parse("* Before\nb\n* Target\nbody\n* After\na\n")
        val edited = spliceSectionEdit(doc, slotFor(doc, section(doc, "Target")), "")!!
        assertNull(edited.section)
        val markup = OrgSerializer.serialize(edited.doc)
        assertFalse(markup.contains("Target"))
        assertTrue(markup.contains("* Before"))
        assertTrue(markup.contains("* After"))
    }

    @Test
    fun staleSlotReturnsNull() {
        val doc = OrgParser.parse("* Target\nbody\n")
        val bogus = NarrowSlot(emptyList(), 7, 1)
        assertNull(spliceSectionEdit(doc, bogus, "* Target\nbody\n"))
    }

    @Test
    fun nestedSlotSplicesUnderParent() {
        val doc = OrgParser.parse("* Parent\np body\n** Target\nt body\n** Sib\ns body\n* Uncle\nu\n")
        val edited = spliceSectionEdit(doc, slotFor(doc, section(doc, "Target")), "** Target\nt body 2\n")!!
        val markup = OrgSerializer.serialize(edited.doc)
        assertTrue(markup.contains("t body 2"))
        assertTrue(markup.contains("** Sib"))
        assertTrue(markup.contains("* Uncle"))
        // A nested slot gaining an extra headline yields a nested sibling.
        val edited2 = spliceSectionEdit(doc, slotFor(doc, section(doc, "Target")), "** Target\nt body\n** New\nn\n")!!
        val markup2 = OrgSerializer.serialize(edited2.doc)
        assertTrue(markup2.contains("** New"))
        assertTrue(markup2.contains("* Uncle"))
        assertFalse(markup2.contains("\n* New\n"))
    }
}
