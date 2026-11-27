package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteLinkTest {
    @Test fun fuzzySubsequence() {
        assertEquals(listOf(0, 2, 3), NoteLink.fuzzyIndices("grd", "gardening"))
        assertTrue(NoteLink.fuzzyMatches("GRD", "gardening.org"))
        assertNull(NoteLink.fuzzyIndices("xyz", "gardening"))
        assertEquals(emptyList<Int>(), NoteLink.fuzzyIndices("", "anything"))
    }
    @Test fun noteMatchesNameOrPath() {
        assertTrue(NoteLink.noteMatches("grd", "gardening.org"))
        assertTrue(NoteLink.noteMatches("dn", "dn/2026.org"))
        assertFalse(NoteLink.noteMatches("zzz", "dn/2026.org"))
        assertTrue(NoteLink.noteMatches("", "dn/2026.org"))
    }
    @Test fun wholeNoteLinkRelative() {
        assertEquals("[[file:../gardening.org][gardening]]", NoteLink.wholeNoteLink("dn/today.org", "gardening.org"))
        assertEquals("[[file:gardening.org][gardening]]", NoteLink.wholeNoteLink("today.org", "gardening.org"))
        assertEquals("[[file:sub/note.org][note]]", NoteLink.wholeNoteLink("today.org", "sub/note.org"))
        assertEquals("[[file:other.org][other]]", NoteLink.wholeNoteLink("t/a.org", "t/other.org"))
    }
    @Test fun headingLinkForm() {
        assertEquals("[[file:../gardening.org::*Beds][Beds]]", NoteLink.headingLink("dn/today.org", "gardening.org", "Beds"))
    }
    @Test fun headingSanitize() {
        assertEquals("[[file:x.org::*A (b)][A (b)]]", NoteLink.headingLink("today.org", "x.org", "  A [b]  "))
    }
    @Test fun headingsDocumentOrderAndLevels() {
        val hs = NoteLink.headings("* TODO Top :tag:\nbody\n** Child [A]\n* Second\n")
        assertEquals(listOf(NoteLink.Heading(1, "Top"), NoteLink.Heading(2, "Child [A]"), NoteLink.Heading(1, "Second")), hs)
    }
}
