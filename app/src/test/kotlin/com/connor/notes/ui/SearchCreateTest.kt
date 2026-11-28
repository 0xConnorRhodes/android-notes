package com.connor.notes.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for create-from-search (in-field "+" button + no-results
 *  row): the query -> filename rule and the exact-match suppression. */
class SearchCreateTest {

    // ---- candidateFilename: spaces become hyphens, rest verbatim, plus ".org"

    @Test
    fun verbatimQueryPlusExtension() {
        assertEquals("groceries.org", candidateFilename("groceries"))
        assertEquals("sprint-retro.org", candidateFilename("sprint-retro"))
    }

    @Test
    fun spacesBecomeHyphens() {
        assertEquals("my-new-note.org", candidateFilename("my new note"))
        assertEquals("Casey-curry.org", candidateFilename("Casey curry"))
        assertEquals("CASEY-Curry.org", candidateFilename("CASEY Curry"))
        assertEquals("my-new-note.org", candidateFilename("  my new note  "))
    }

    @Test
    fun hyphenatedExactMatchSuppresses() {
        // An existing my-new-note.org suppresses creating "my new note";
        // a spaced filename does not (it is not the candidate).
        assertFalse(showCreateFromSearch("my new note", listOf("my-new-note.org")))
        assertTrue(showCreateFromSearch("my new note", listOf("my new note.org")))
    }

    @Test
    fun blankQueryHasNoCandidate() {
        assertEquals("", candidateFilename(""))
        assertEquals("", candidateFilename("   "))
    }

    @Test
    fun pathSeparatorsHaveNoCandidate() {
        assertEquals("", candidateFilename("a/b"))
        assertEquals("", candidateFilename("a\\b"))
        assertEquals("", candidateFilename("/abs"))
    }

    // ---- exactNoteExists: filename equality, ignoring case (as search does)

    @Test
    fun rootLevelExactMatchSuppresses() {
        assertTrue(exactNoteExists("casey.org", listOf("casey.org")))
    }

    @Test
    fun exactNameInAnyFolderSuppresses() {
        assertTrue(exactNoteExists("casey.org", listOf("dn/2026.org", "s/casey.org")))
    }

    @Test
    fun caseInsensitiveMatchSuppresses() {
        assertTrue(exactNoteExists("Casey.org", listOf("casey.org")))
        assertTrue(exactNoteExists("casey.org", listOf("CASEY.org")))
    }

    @Test
    fun similarButDifferentNamesDoNotSuppress() {
        assertFalse(
            exactNoteExists("casey.org", listOf("casey-clarke.org", "casey.org.bak"))
        )
    }

    @Test
    fun emptyNoteListNeverMatches() {
        assertFalse(exactNoteExists("casey.org", listOf()))
    }

    // ---- showCreateFromSearch: the combined visibility rule

    @Test
    fun showsWithZeroResults() {
        assertTrue(showCreateFromSearch("zzquiz", listOf("casey.org")))
        assertTrue(showCreateFromSearch("zzquiz", listOf()))
    }

    @Test
    fun showsWithSomeResultsButNoExactMatch() {
        assertTrue(
            showCreateFromSearch("casey", listOf("casey-clarke.org", "casey-lee.org"))
        )
    }

    @Test
    fun hidesWhenExactMatchExistsEvenWithManyResults() {
        assertFalse(
            showCreateFromSearch(
                "casey",
                listOf("casey-clarke.org", "casey.org", "casey-lee.org"),
            )
        )
        assertFalse(showCreateFromSearch("Casey", listOf("casey.org")))
    }

    @Test
    fun hidesForEmptyOrSeparatorQueries() {
        assertFalse(showCreateFromSearch("", listOf()))
        assertFalse(showCreateFromSearch("   ", listOf("casey.org")))
        assertFalse(showCreateFromSearch("a/b", listOf()))
    }
}
