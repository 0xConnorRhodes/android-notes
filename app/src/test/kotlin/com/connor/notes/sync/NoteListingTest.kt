package com.connor.notes.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** JVM tests for [listOrgFiles] — the disk-first listing the home screen relies
 *  on to show notes instantly on launch (before the sync engine is ready) and
 *  across offline restarts. Guards the filtering/sorting rules. */
class NoteListingTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun listsOnlyOrgFilesSortedNewestFirst() {
        val dir = tmp.newFolder("notes")
        val old = File(dir, "old.org").apply { writeText("* Old"); setLastModified(1_000L) }
        val newest = File(dir, "new.org").apply { writeText("* New"); setLastModified(9_000L) }
        val mid = File(dir, "mid.org").apply { writeText("* Mid"); setLastModified(5_000L) }
        // Distractors that must be excluded.
        File(dir, "readme.txt").writeText("not a note")
        File(dir, ".hidden.org").writeText("dotfile")
        File(dir, "merge.conflict.2024.org").writeText("conflict snapshot")

        val entries = listOrgFiles(dir)

        assertEquals(3, entries.size)
        assertEquals(listOf("new.org", "mid.org", "old.org"), entries.map { it.path })
        assertEquals(newest, entries[0].file)
        assertTrue(entries.all { it.displayName.endsWith(".org").not() }) // displayName strips ".org"
        assertEquals("new", entries[0].displayName)
    }

    @Test
    fun recursesIntoSubdirectories() {
        val dir = tmp.newFolder("notes")
        File(dir, "top.org").writeText("* Top")
        val sub = File(dir, "projects").apply { mkdirs() }
        File(sub, "alpha.org").writeText("* Alpha")

        val paths = listOrgFiles(dir).map { it.path }.sorted()
        assertEquals(listOf("projects/alpha.org", "top.org"), paths)
    }

    @Test
    fun emptyDirectoryYieldsEmptyList() {
        val dir = tmp.newFolder("empty")
        assertTrue(listOrgFiles(dir).isEmpty())
    }

    @Test
    fun missingDirectoryDoesNotThrow() {
        // The home screen creates notesDir up front, but be defensive: a listing
        // must never crash the launch screen.
        val ghost = File(tmp.root, "does-not-exist")
        assertTrue(listOrgFiles(ghost).isEmpty())
    }
}
