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
    @Test fun fuzzySeparatorEquivalence() {
        // Space in query matches hyphen or underscore in text.
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17), NoteLink.fuzzyIndices("sample application", "sample-application.org"))
        assertTrue(NoteLink.fuzzyMatches("sample application", "sample_application.org"))
        assertTrue(NoteLink.noteMatches("sample application", "resources/sample-application.org"))
        // Hyphen or underscore in query matches a space in text (headings).
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17), NoteLink.fuzzyIndices("sample-application", "Sample Application"))
        assertTrue(NoteLink.fuzzyMatches("sample_application", "Sample Application"))
        // Mixed separators in one query.
        assertTrue(NoteLink.fuzzyMatches("my note-name_test", "my-note name_test.org"))
        assertTrue(NoteLink.fuzzyMatches("a-b c_d", "a_b-c d"))
        // A separator in the query does not match a letter, and a letter
        // in the query does not match a separator in the text.
        assertNull(NoteLink.fuzzyIndices("a b", "axb"))
        assertNull(NoteLink.fuzzyIndices("axb", "a b"))
        assertNull(NoteLink.fuzzyIndices("a-b", "ab"))
        assertFalse(NoteLink.fuzzyMatches("sample application", "sampleapplication.org"))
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
