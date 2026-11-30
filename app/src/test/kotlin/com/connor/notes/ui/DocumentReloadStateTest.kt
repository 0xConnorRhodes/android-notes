package com.connor.notes.ui

import com.connor.notes.org.OrgParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A sync that lands on an open note replaces its text and nothing else: the
 *  state the view is built from carries over (same title, search, filter and
 *  pending scroll), so the note is not closed, re-navigated or reset. */
class DocumentReloadStateTest {

    @Test
    fun remoteReloadKeepsEverythingThatIsNavigation() {
        val first = OrgParser.parse("* a\n")
        val before = DocumentUiState(
            loading = false,
            title = "alpha",
            doc = first,
            searchQuery = SearchQuery("remo"),
            searchMode = true,
            filter = FilterData(tags = listOf("t")),
            canUndo = true,
            canRedo = true,
            revision = 3,
            pendingScrollLine = 12,
            sourceText = "* a\n",
            savedMessage = "Saved",
        )
        val synced = OrgParser.parse("* a\n* remote\n")

        val after = before.reloadedWith(synced, "* a\n* remote\n")

        assertSame("the parsed note is swapped in as is", synced, after.doc)
        assertEquals("* a\n* remote\n", after.sourceText)
        assertEquals("alpha", after.title)
        assertEquals(before.searchQuery, after.searchQuery)
        assertTrue(after.searchMode)
        assertEquals(before.filter, after.filter)
        assertEquals(12, after.pendingScrollLine)
        assertEquals(before.savedMessage, after.savedMessage)
        assertEquals(4, after.revision)
        assertFalse("undo belongs to the replaced text", after.canUndo)
        assertFalse(after.canRedo)
    }

    @Test
    fun aClearedNoteComesBackWithoutTheNotOnDeviceMessage() {
        val before = DocumentUiState(
            loading = false, title = "alpha", doc = null,
            error = DocumentViewModel.NOTE_NOT_ON_DEVICE,
        )
        assertNull(before.reloadedWith(OrgParser.parse("* back\n"), "* back\n").error)
    }
}
