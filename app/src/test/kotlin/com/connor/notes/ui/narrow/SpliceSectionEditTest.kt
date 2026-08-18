package com.connor.notes.ui.narrow

import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.OrgSection
import com.connor.notes.org.toPlainText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the pure splice behind the narrow editor's autosave
 *  (parse edited markup → re-level → replace the original node). Run on the
 *  build machine with `./gradlew :app:test`. */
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

    @Test
    fun splicesEditedBodyAndKeepsSiblings() {
        val doc = OrgParser.parse("* Before\nbefore body\n* Target\nold body\n* After\nafter body\n")
        val edited = spliceSectionEdit(doc, section(doc, "Target"), "* Target\nnew body\n")
        val markup = OrgSerializer.serialize(edited!!.doc)
        assertTrue(markup.contains("new body"))
        assertFalse(markup.contains("old body"))
        assertTrue(markup.contains("before body"))
        assertTrue(markup.contains("after body"))
        // The spliced-in node is the edited section (paragraphs serialize
        // with a trailing blank line).
        assertEquals(1, edited.doc.sections.count { OrgSerializer.serializeSection(it) == "* Target\nnew body\n\n" })
    }

    @Test
    fun relevelsEditedSectionToOriginalDepth() {
        val doc = OrgParser.parse("* Parent\n** Child\nkid body\n* Sibling\n")
        // The editor seeds `** Child` — the edit comes back with level-1 stars
        // (e.g. toolbar insert-headline misuse), but the splice must restore
        // the original depth so the tree structure is unchanged.
        val edited = spliceSectionEdit(doc, section(doc, "Child"), "* Child\nkid body\n")
        val markup = OrgSerializer.serialize(edited!!.doc)
        assertTrue(markup.contains("** Child"))
        assertFalse(markup.contains("\n* Child"))
        assertTrue(markup.contains("* Sibling"))
    }

    @Test
    fun preservesNestedSubtreeOfTheEditedSection() {
        val doc = OrgParser.parse("* Target\nbody\n** Sub\nsub body\n* After\n")
        val seed = OrgSerializer.serializeSection(section(doc, "Target"))
        val edited = spliceSectionEdit(doc, section(doc, "Target"), seed)
        val markup = OrgSerializer.serialize(edited!!.doc)
        assertTrue(markup.contains("sub body"))
        assertTrue(markup.contains("* After"))
    }

    @Test
    fun blankEditIsRefused() {
        val doc = OrgParser.parse("* Target\nbody\n")
        assertNull(spliceSectionEdit(doc, section(doc, "Target"), ""))
        assertNull(spliceSectionEdit(doc, section(doc, "Target"), "\n  \n"))
    }

    @Test
    fun headlinelessEditIsRefusedWithoutClobberingOriginal() {
        val doc = OrgParser.parse("* Target\nkeep me\n")
        // Deleting the headline line leaves a section-less buffer — refuse.
        assertNull(spliceSectionEdit(doc, section(doc, "Target"), "no headline here\n"))
        // The original doc is untouched when refused.
        assertTrue(OrgSerializer.serialize(doc).contains("keep me"))
    }

    @Test
    fun multiTopLevelEditIsRefused() {
        val doc = OrgParser.parse("* Target\nbody\n")
        // A hand-crafted edit with two top-level sections: splicing only the
        // first would drop the rest (or replace the subtree with it) — refuse.
        assertNull(spliceSectionEdit(doc, section(doc, "Target"), "* One\n* Two\n"))
    }
}
