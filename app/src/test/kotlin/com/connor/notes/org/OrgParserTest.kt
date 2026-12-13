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

    @Test
    fun listDoesNotSwallowFollowingHeadline() {
        // A level-1 headline ("* Foo") uses a single star, which is also a
        // valid org list bullet. A `-` list item followed by a blank line
        // and a `*` headline must terminate the list and parse the headline
        // as a sibling section — not eat it as a second bullet.
        val src = """
            * Thoughts
            ** I'm grateful for
            - 

            * Today I *get* to
            ** meetings
            - 

            * Daily Log
            ** Today I accomplished
            - 
        """.trimIndent()
        val doc = OrgParser.parse(src)
        // Three top-level (level-1) sections: Thoughts, Today I get to, Daily Log.
        assertEquals(3, doc.sections.size)
        assertEquals("Daily Log", doc.sections[2].headline!!.toPlainText().trim())
        assertEquals(1, doc.sections[2].headline!!.level)
        // The first section's grandchild body is just the empty list item —
        // the "* Today I *get* to" headline must NOT be a list bullet in it.
        val thoughts = doc.sections[0]
        val grateful = thoughts.childrenSections.single()
        val list = grateful.body.filterIsInstance<OrgList>().single()
        assertEquals(1, list.items.size)
    }

    @Test
    fun bodyAfterHeadlineIsNotPartOfTitle() {
        val src = "* A heading\nthis is body on the next line\n"
        val doc = OrgParser.parse(src)
        val section = doc.sections[0]
        assertEquals("A heading", section.headline!!.toPlainText().trim())
        val body = section.body.filterIsInstance<OrgParagraph>().joinToString("\n") { it.toPlainText() }
        assertTrue(body.contains("this is body on the next line"))
        assertFalse(section.headline!!.toPlainText().contains("this is body"))
    }

    @Test
    fun headlineTitleStopsAtNewline() {
        // The heading is exactly the `* ` line. Anything after that newline
        // — planning cookies, a description, ordinary prose — belongs to the
        // body and must not be folded into the title.
        val src = """
            *** TODO check with Alex on last-minute trip to Denver
            SCHEDULED: <2026-08-13 Thu>
            I'll probably need to rebook the flight to Denver from Austin
        """.trimIndent()
        val doc = OrgParser.parse(src)
        val section = doc.sections[0]
        val h = section.headline!!
        assertEquals("TODO", h.keyword)
        assertEquals("check with Alex on last-minute trip to Denver", h.toPlainText().trim())
        assertFalse(h.toPlainText().contains("SCHEDULED"))
        assertFalse(h.toPlainText().contains("rebook"))
        val body = section.body.filterIsInstance<OrgParagraph>().joinToString("\n") { it.toPlainText() }
        assertTrue(body.contains("SCHEDULED:"))
        assertTrue(body.contains("rebook the flight to Denver from Austin"))
        // Agenda still reads the timestamp off the headline.
        val sched = h.planning?.scheduled
        assertNotNull(sched)
        assertEquals(2026, sched!!.year)
        assertEquals(8, sched.month)
        assertEquals(13, sched.day)
    }

    @Test
    fun consecutivePlanningLinesStayInBodyAndAreCopiedForAgenda() {
        val src = "* Meeting\nSCHEDULED: <2024-01-02 Tue 10:00>\nDEADLINE: <2024-01-03 Wed>\nbody after\n"
        val doc = OrgParser.parse(src)
        val h = doc.sections[0].headline!!
        assertEquals("Meeting", h.toPlainText().trim())
        assertNotNull(h.planning?.scheduled)
        assertNotNull(h.planning?.deadline)
        assertEquals(2024, h.planning!!.scheduled!!.year)
        assertEquals(1, h.planning!!.scheduled!!.month)
        assertEquals(2, h.planning!!.scheduled!!.day)
        assertEquals(1, h.planning!!.deadline!!.month)
        assertEquals(3, h.planning!!.deadline!!.day)
        val body = doc.sections[0].body.filterIsInstance<OrgParagraph>().joinToString("\n") { it.toPlainText() }
        assertTrue(body.contains("body after"))
        assertTrue(body.contains("SCHEDULED"))
        assertTrue(body.contains("DEADLINE"))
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

    @Test
    fun whitespaceOnlyOverlapTakesTheirsWithoutMarkers() {
        // Both sides added the same tasks; ours dropped the blank line between
        // headings (serializer), theirs kept it (Emacs). Not a real conflict.
        val base = "* Today\n** target tasks\n- [ ] \n"
        val ours = """
            * Today
            ** target tasks
            *** hipri
            - [ ] do the thing
            *** later
            - [ ] another
        """.trimIndent() + "\n"
        val theirs = """
            * Today
            ** target tasks
            *** hipri
            - [ ] do the thing

            *** later
            - [ ] another
        """.trimIndent() + "\n"
        val r = merge3(base, ours, theirs)
        assertFalse("whitespace-only overlap is not a conflict", r.hadConflict)
        assertFalse(r.content.contains("<<<<<<<"))
        assertEquals(theirs, r.content)
    }

    @Test
    fun trailingWhitespaceOnlyTakesTheirs() {
        val r = merge3("a\n", "b  \n", "b\n")
        assertFalse(r.hadConflict)
        assertEquals("b\n", r.content)
    }

    @Test
    fun indentDifferenceIsStillAConflict() {
        // Leading whitespace is semantic in org lists (`- item` vs `  - item`).
        val r = merge3("a\n", "- item\n", "  - item\n")
        assertTrue(r.hadConflict)
        assertTrue(r.content.contains("<<<<<<<"))
    }

    @Test
    fun mixedWhitespaceAndRealConflictKeepsMarkersOnlyOnRealHunk() {
        val base = "alpha\nbravo\ncharlie\n"
        val ours = """
            alpha
            *** hipri
            - [ ] task
            bravo
            LOCAL
            charlie
        """.trimIndent() + "\n"
        val theirs = """
            alpha
            *** hipri
            - [ ] task

            bravo
            REMOTE
            charlie
        """.trimIndent() + "\n"
        val r = merge3(base, ours, theirs)
        assertTrue(r.hadConflict)
        assertTrue(r.content.contains("LOCAL"))
        assertTrue(r.content.contains("REMOTE"))
        // The hipri block differed only by a blank line — no markers around it.
        val hipri = r.content.substringBefore("bravo")
        assertFalse("whitespace hunk must not get markers", hipri.contains("<<<<<<<"))
        assertTrue(hipri.contains("*** hipri"))
    }

    @Test
    fun whitespaceOnlyUnderOursPolicyStillTakesOurs() {
        val r = merge3("a\n", "b\n", "b\n\n", com.connor.notes.sync.MergePolicy.ours)
        assertFalse(r.hadConflict)
        assertEquals("b\n", r.content)
    }

    @Test
    fun truncatedInsertionTakesSupersetOursLonger() {
        // The q/example-261122-shaped incident (a real sync conflict; the
        // timestamped path is the app's own convention): both sides inserted the same line into
        // a region the base did not have; ours finished the word, theirs was
        // cut off mid-word by streaming dictation. Superset wins, no markers.
        val base = "list for the team\n\n* intro choir and readings\n* confirm if the hall booking is good\n"
        val ours = base.replace("* intro choir and readings\n", "* intro choir and readings\ncan Dana run their rotation \n")
        val theirs = base.replace("* intro choir and readings\n", "* intro choir and readings\ncan Dana run their forma\n")
        val r = merge3(base, ours, theirs)
        assertFalse("truncated-superset insertion is not a conflict", r.hadConflict)
        assertFalse(r.content.contains("<<<<<<<"))
        assertTrue(r.content.contains("can Dana run their rotation "))
        assertFalse(r.content.contains("forma\n"))
    }

    @Test
    fun truncatedInsertionTakesSupersetTheirsLonger() {
        val base = "* task one\n"
        val ours = "* task one\ncan Dana run their forma\n"
        val theirs = "* task one\ncan Dana run their rotation \n"
        val r = merge3(base, ours, theirs)
        assertFalse("truncated-superset insertion is not a conflict", r.hadConflict)
        assertFalse(r.content.contains("<<<<<<<"))
        assertEquals("* task one\ncan Dana run their rotation \n", r.content)
    }

    @Test
    fun containedLineThatIsNotAPrefixTakesSuperset() {
        // "run the formation" sits inside ours, but not as a prefix
        // (ours starts with "can Sam "). Still a superset — no conflict.
        val base = "* topic\n"
        val ours = "* topic\ncan Dana run the rotation\n"
        val theirs = "* topic\nrun the formation\n"
        val r = merge3(base, ours, theirs)
        assertFalse(r.hadConflict)
        assertEquals("* topic\ncan Dana run the rotation\n", r.content)
    }

    @Test
    fun mixedSupersetPerLineTakesEachLinesSuperset() {
        // Line 1: ours is the superset. Line 2: theirs is. Both supersets win.
        val base = "* topic\n"
        val ours = "* topic\ncan Dana run their rotation\nsame tail\n"
        val theirs = "* topic\ncan Dana run their forma\nsame tail with more words\n"
        val r = merge3(base, ours, theirs)
        assertFalse(r.hadConflict)
        assertEquals("* topic\ncan Dana run their rotation\nsame tail with more words\n", r.content)
    }

    @Test
    fun divergentSameLineEditStillConflicts() {
        // Neither line contains the other — a real divergence, markers stay.
        val base = "* topic\n"
        val ours = "* topic\ncan Dana run their rotation\n"
        val theirs = "* topic\ncan Sam skip their formation\n"
        val r = merge3(base, ours, theirs)
        assertTrue("genuinely divergent edits must still conflict", r.hadConflict)
        assertTrue(r.content.contains("<<<<<<< (ours)"))
        assertTrue(r.content.contains("can Dana run their rotation"))
        assertTrue(r.content.contains("can Sam skip their formation"))
    }

    @Test
    fun emptiedLineVsExtendedLineTakesSuperset() {
        // One side's line is empty (a prefix of everything); the superset
        // (non-empty) side wins silently.
        val base = "* topic\n"
        val ours = "* topic\n\n"
        val theirs = "* topic\ncan Dana run their rotation\n"
        val r = merge3(base, ours, theirs)
        assertFalse(r.hadConflict)
        assertEquals("* topic\ncan Dana run their rotation\n", r.content)
    }

    @Test
    fun supersetWinsUnderOursPolicyToo() {
        // The superset holds both sides' full text, so it wins under both
        // policies — ours-policy must not resurrect the truncated line.
        val r = merge3("* topic\n", "* topic\ncan Dana run their forma\n", "* topic\ncan Dana run their rotation \n", com.connor.notes.sync.MergePolicy.ours)
        assertFalse(r.hadConflict)
        assertEquals("* topic\ncan Dana run their rotation \n", r.content)
    }

    @Test
    fun shortenedButNotContainedLineStillConflicts() {
        // Truncation that changes words (not just cuts length) diverges.
        val r = merge3("a\n", "can Dana run their rotation\n", "can Dana run formacion\n")
        assertTrue(r.hadConflict)
    }
}
