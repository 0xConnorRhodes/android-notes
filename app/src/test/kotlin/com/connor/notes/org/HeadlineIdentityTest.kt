package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An agenda entry must find its headline again after the note changed:
 *  every Agenda edit re-serializes the whole note, which moves the other
 *  tasks' lines, and the list holds the pre-edit lines until its re-scan
 *  (2026-11-28: taps right after a state change were dropped or landed on a
 *  different heading). Entries are located by [HeadlineRef]: what the
 *  headline is, plus where it was. */
class HeadlineIdentityTest {

    /** A daily note as Emacs writes it: blank lines between sections and a
     *  lower-case #+title, neither of which the serializer preserves. */
    private val daily = """
        #+title: 2026-11-28 Saturday

        * Thoughts

        ** urgent

        *** TODO call the bank
        SCHEDULED: <2026-11-28 Sat>

        *** TODO buy more cutlery for the parish

        *** TODO Connect the printer to TCP and Verso
        body line

        ** errands

        *** DONE buy milk
        *** TODO buy milk
        *** TODO buy milk
        *** TODO buy milk
        *** TODO buy milk :store:
        ** TODO buy milk :store:
    """.trimIndent()

    /** What AgendaViewModel.editNote does to a note for one cycle. */
    private fun cycledText(text: String, ref: HeadlineRef): String? {
        val doc = OrgParser.parse(text)
        val section = doc.findSection(ref) ?: return null
        val headline = section.headline!!.withCycledTodo(doc.todoSettings)
        val edited = doc.replaceNode(section, OrgSection(headline, section.body)) as OrgDocument
        return OrgSerializer.serialize(recalculateHeadlineStats(edited, headline))
    }

    private fun OrgSection.title(): String = headline!!.toPlainText()

    private val milks = listOf("call the bank", "buy more cutlery for the parish", "Connect the printer to TCP and Verso",
        "buy milk", "buy milk", "buy milk", "buy milk", "buy milk")

    @Test
    fun anEditShiftsTheOtherTasksLinesAndTheOldLineLookupFails() {
        // The precondition of the bug, pinned so the fix cannot be tested
        // against a note where nothing moves.
        val before = OrgParser.parse(daily).todoEntries("dn/x.org", daily)
        assertEquals(milks, before.map { it.title })
        val after = cycledText(daily, before[2].ref)!!
        assertNotEquals(NativeLineReader.lines(daily).size, NativeLineReader.lines(after).size)
        val lineForAfter = headlineLineMap(after, OrgParser.parse(after))
        val stale = before[3] // the first active "buy milk", scanned before the edit
        val sectionAtStaleLine = lineForAfter.entries.firstOrNull { it.value == stale.line }?.key
        assertTrue(
            "the stale line must no longer be that task",
            sectionAtStaleLine == null || sectionAtStaleLine.title() != stale.title,
        )
    }

    @Test
    fun staleEntriesFindTheirHeadlineAfterAnEditMovedIt() {
        val entries = OrgParser.parse(daily).todoEntries("dn/x.org", daily)
        val first = cycledText(daily, entries[2].ref)!! // "Connect Christian" -> DONE
        val doc1 = OrgParser.parse(first)
        val fresh = doc1.todoEntries("dn/x.org", first)
        assertEquals(7, fresh.size)

        for (stale in entries.filter { it != entries[2] }) {
            val section = doc1.findSection(stale.ref)
            assertTrue("not found: ${stale.title}", section != null)
            assertEquals(stale.title, section!!.title())
            assertEquals(stale.id, doc1.headlineId(section))
            // Same headline the post-edit scan lists, at its new line.
            val rescanned = fresh.single { it.id == stale.id }
            assertEquals(rescanned.title, section.title())
            assertEquals(stale.tags, section.headline!!.tags)
            assertEquals(rescanned.line, section.sourceLine + 1)
            assertTrue("line did not move: ${stale.title}", rescanned.line != stale.line)
        }
    }

    @Test
    fun identicalHeadlinesHaveDistinctStableIds() {
        val entries = OrgParser.parse(daily).todoEntries("dn/x.org", daily)
        val milks = entries.filter { it.title == "buy milk" && it.tags.isEmpty() }
        assertEquals(listOf(1, 2, 3), milks.map { it.id.ordinal }) // ordinal 0 is the DONE one
        assertEquals(3, milks.map { it.id }.toSet().size)

        // Mark the first active "buy milk" DONE: the others keep their ids
        // (ordinals count every headline, whatever its keyword)...
        val text1 = cycledText(daily, milks[0].ref)!!
        val doc1 = OrgParser.parse(text1)
        val fresh = doc1.todoEntries("dn/x.org", text1).filter { it.title == "buy milk" && it.tags.isEmpty() }
        assertEquals(listOf(milks[1].id, milks[2].id), fresh.map { it.id })

        // ...and a stale entry for either is still that one, not a sibling.
        for (stale in milks.drop(1)) {
            val section = doc1.findSection(stale.ref)!!
            assertEquals(stale.id, doc1.headlineId(section))
            assertEquals(fresh.single { it.id == stale.id }.line, section.sourceLine + 1)
        }
    }

    @Test
    fun aDuplicateRemovedAboveFallsBackToTheNearestLineOnceTheOrdinalIsGone() {
        val entries = OrgParser.parse(daily).todoEntries("dn/x.org", daily)
        val milks = entries.filter { it.title == "buy milk" && it.tags.isEmpty() }
        // The DONE duplicate above is deleted: every later milk's ordinal
        // drops by one and its line by one. The last one's remembered ordinal
        // (3) no longer exists, so its old line (off by exactly the deleted
        // line) picks it, not the sibling above.
        val deleted = daily.replaceFirst("*** DONE buy milk\n", "")
        val doc = OrgParser.parse(deleted)
        val section = doc.findSection(milks[2].ref)!!
        assertEquals("buy milk", section.title())
        assertEquals(2, doc.headlineId(section)!!.ordinal)
        assertEquals(milks[2].line - 1, section.sourceLine + 1)
    }

    @Test
    fun levelAndTagsTellSameWordedTasksApart() {
        val entries = OrgParser.parse(daily).todoEntries("dn/x.org", daily)
        val storeTop = entries.last()
        assertEquals(listOf("store"), storeTop.tags)
        assertEquals(2, storeTop.id.level)
        val storeNested = entries[entries.size - 2]
        assertEquals(storeTop.title, storeNested.title)
        assertEquals(storeTop.tags, storeNested.tags)
        assertEquals(3, storeNested.id.level)
        assertNotEquals(storeTop.id, storeNested.id)
    }

    @Test
    fun aRetitledOrDeletedHeadlineIsNotFound() {
        val entry = OrgParser.parse(daily).todoEntries("dn/x.org", daily).first()
        val retitled = daily.replace("*** TODO call the bank", "*** TODO ring the bank")
        assertNull(OrgParser.parse(retitled).findSection(entry.ref))
        assertNull(OrgParser.parse(daily.replaceFirst("*** TODO call the bank\n", "")).findSection(entry.ref))
    }

    @Test
    fun idsDoNotDepOnNodeIdentity() {
        // The reader pane hands over sections of a rebuilt tree (replaceNode
        // copies ancestors): an id taken from the rebuilt tree is the id.
        val doc = OrgParser.parse(daily)
        val target = doc.todoEntries("dn/x.org", daily).first()
        val section = doc.findSection(target.ref)!!
        val edited = doc.replaceNode(
            section,
            OrgSection(section.headline!!.copy(commented = true), section.body),
        ) as OrgDocument
        val rebuilt = edited.allSections().single { it.headline?.commented == true }
        assertEquals(target.id, edited.headlineId(rebuilt))
    }
}
