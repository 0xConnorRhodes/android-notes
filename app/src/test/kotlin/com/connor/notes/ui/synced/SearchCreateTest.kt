package com.connor.notes.ui.synced

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the create-from-search FAB: the query → filename
 *  translation and the exact-match suppression rule. */
class SearchCreateTest {

    // ---- candidateFilename: query → "lowercase-words-joined-with-hyphens.org"

    @Test
    fun specExample() {
        assertEquals("casey-curry.org", candidateFilename("Casey curry"))
    }

    @Test
    fun lowercasesEveryWord() {
        assertEquals("casey-curry.org", candidateFilename("CASEY Curry"))
    }

    @Test
    fun collapsesWhitespaceRuns() {
        assertEquals("casey-curry.org", candidateFilename("  Casey \t curry \n"))
        assertEquals("a-b-c.org", candidateFilename("a\tb\nc"))
    }

    @Test
    fun singleWordAppendsExtension() {
        assertEquals("groceries.org", candidateFilename("Groceries"))
    }

    @Test
    fun hyphensAlreadyInQueryAreKept() {
        assertEquals("sprint-retro.org", candidateFilename("Sprint retro"))
        assertEquals("sprint-retro.org", candidateFilename("sprint-retro"))
    }

    @Test
    fun blankQueryHasNoCandidate() {
        assertEquals("", candidateFilename(""))
        assertEquals("", candidateFilename("   "))
    }

    // ---- exactNoteExists: verbatim filename equality against existing notes

    @Test
    fun rootLevelExactMatchSuppresses() {
        assertTrue(exactNoteExists("casey.org", listOf("casey.org")))
    }

    @Test
    fun exactNameInAnyFolderSuppresses() {
        assertTrue(exactNoteExists("casey.org", listOf("dn/2026.org", "s/casey.org")))
    }

    @Test
    fun similarButDifferentNamesDoNotSuppress() {
        // Equality, not substring/prefix: "casey.org.bak" and
        // "casey-clarke.org" must not hide the FAB for "casey.org".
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
    }

    @Test
    fun hidesForEmptyQuery() {
        assertFalse(showCreateFromSearch("", listOf()))
        assertFalse(showCreateFromSearch("   ", listOf("casey.org")))
    }
}
