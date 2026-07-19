package com.connor.notes.org

import com.connor.notes.sync.merge3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the Org Mode parser, serializer, and merge logic.
 *  Run on the build machine with `./gradlew :app:test`. */
class OrgParserTest {

    @Test
    fun parsesHeadlinesWithTodoTagsAndPriority() {
        val src = """
            * TODO [#A] A task    :work:urgent:
            * DONE Finished thing
            body line
        """.trimIndent()
        val doc = OrgParser.parse(src)
        assertEquals(2, doc.sections.size)
        val h0 = doc.sections[0].headline!!
        assertEquals(1, h0.level)
        assertEquals("TODO", h0.keyword)
        assertEquals("A", h0.priority)
        assertEquals(listOf("work", "urgent"), h0.tags)
        assertTrue(h0.title.any { it is OrgText })
        val h1 = doc.sections[1].headline!!
        assertEquals("DONE", h1.keyword)
        assertEquals(emptyList<String>(), h1.tags)
    }

    @Test
    fun parsesNestedHeadlinesAsTree() {
        val src = """
            * Top
            ** Child A
            *** Grandchild
            ** Child B
            * Sibling
        """.trimIndent()
        val doc = OrgParser.parse(src)
        assertEquals(2, doc.sections.size)
        val top = doc.sections[0]
        assertEquals("Top", (top.headline!!.title[0] as OrgText).text)
        val children = top.childrenSections
        assertEquals(2, children.size)
        assertEquals("Child A", (children[0].headline!!.title[0] as OrgText).text)
        assertEquals(1, children[0].childrenSections.size)
        assertEquals("Grandchild", (children[0].childrenSections[0].headline!!.title[0] as OrgText).text)
    }

    @Test
    fun parsesListWithCheckboxesAndBlock() {
        val src = """
            * Section
            - [ ] unchecked
            - [X] done
            - [-] started
            #+begin_src python
            print("hi")
            #+end_src
        """.trimIndent()
        val doc = OrgParser.parse(src)
        val body = doc.sections[0].body
        val list = body.filterIsInstance<OrgList>().single()
        assertEquals(3, list.items.size)
        assertEquals(CheckboxState.off, list.items[0].checkbox)
        assertEquals(CheckboxState.done, list.items[1].checkbox)
        assertEquals(CheckboxState.started, list.items[2].checkbox)
        val block = body.filterIsInstance<OrgBlock>().single()
        assertEquals("src", block.blockType)
        assertTrue(block.parameters.startsWith("python"))
        assertTrue(block.body.contains("print"))
    }

    @Test
    fun parsesTable() {
        val src = """
            | Name | Age |
            |------|-----|
            | Bob  | 30  |
        """.trimIndent()
        val doc = OrgParser.parse(src)
        val table = doc.sections[0].body.filterIsInstance<OrgTable>().single()
        assertEquals(3, table.rows.size)
        assertTrue(table.rows[1].isSeparator)
        assertEquals(2, table.rows[0].cells.size)
    }

    @Test
    fun parsesInlineMarkupAndLinks() {
        val nodes = OrgInline.parse("This is *bold* and /italic/ and [[https://x.org][a link]]")
        val bold = nodes.filterIsInstance<OrgMarkup>().first { it.marker == '*' }
        val italic = nodes.filterIsInstance<OrgMarkup>().first { it.marker == '/' }
        val link = nodes.filterIsInstance<OrgLink>().single()
        assertEquals("https://x.org", link.target)
        assertEquals("bold", (bold.content[0] as OrgText).text)
        assertEquals("italic", (italic.content[0] as OrgText).text)
    }

    @Test
    fun parsesTimestamps() {
        val ts = OrgInline.parseTimestamp("<2024-01-02 Tue 09:30 +1w>")
        assertNotNull(ts)
        assertEquals(2024, ts!!.year)
        assertEquals(1, ts.month)
        assertEquals(2, ts.day)
        assertEquals("Tue", ts.dayName)
        assertEquals(9, ts.hour)
        assertTrue(ts.isActive)
        assertEquals("+1w", ts.repeater)
    }

    @Test
    fun roundTripsSerialize() {
        val src = "* TODO Write port :kotlin:\nbody paragraph\n"
        val doc = OrgParser.parse(src)
        val out = OrgSerializer.serialize(doc)
        assertTrue(out.contains("* TODO Write port"))
        assertTrue(out.contains(":kotlin:"))
        assertTrue(out.contains("body paragraph"))
    }

    @Test
    fun startupOptionsParsed() {
        val doc = OrgParser.parse("#+STARTUP: showall hidestars\n* H\n")
        assertTrue(doc.startup.showAll)
        assertTrue(doc.startup.hideStars)
    }

    private fun assertNotNull(value: Any?) = org.junit.Assert.assertNotNull(value)
}

class MergeTest {
    @Test
    fun autoMergesDisjointEdits() {
        val base = "a\nb\nc\nd"
        val ours = "A\nb\nc\nd"      // edit line 1
        val theirs = "a\nb\nc\nD"    // edit line 4
        val r = merge3(base, ours, theirs)
        assertFalse(r.hadConflict)
        assertEquals("A\nb\nc\nD", r.content.trimEnd())
    }

    @Test
    fun flagsConflictingEditsWithMarkers() {
        val base = "line"
        val ours = "ours"
        val theirs = "theirs"
        val r = merge3(base, ours, theirs)
        assertTrue(r.hadConflict)
        assertTrue(r.content.contains("<<<<<<< (ours)"))
        assertTrue(r.content.contains("======="))
        assertTrue(r.content.contains(">>>>>>> (theirs)"))
        assertTrue(r.content.contains("ours"))
        assertTrue(r.content.contains("theirs"))
    }

    @Test
    fun identicalEditsAreNotConflicts() {
        val r = merge3("x", "y", "y")
        assertFalse(r.hadConflict)
        assertEquals("y", r.content.trimEnd())
    }
}
