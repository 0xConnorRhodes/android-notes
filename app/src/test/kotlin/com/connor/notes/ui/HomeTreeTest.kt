package com.connor.notes.ui

import com.connor.notes.sync.NoteEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The home list's folder/path helpers, on the two inputs they get: the
 *  cached snapshot (before the first listing) and the directory listing. A
 *  sync that changes the tree under the user is only a different input; where
 *  the user is ([currentFolder]) never moves by itself. */
class HomeTreeTest {

    private fun entries(vararg paths: String, opened: Long = 0L) =
        paths.mapIndexed { i, p -> NoteEntry(p, File(p), modified = 1_000L * (paths.size - i), size = 1L, opened = opened) }

    private fun names(notes: List<NoteEntry>) = notes.map { it.displayName }

    @Test
    fun folderEmptiedByASyncLeavesTheUserThereWithAnEmptyList() {
        val before = entries("zz/a.org", "zz/b.org", "zz/sub/c.org", "other.org")
        assertEquals(listOf("zz"), childFolders(before, ""))
        assertEquals(listOf("a", "b"), names(directNotes(before, "zz/")))
        assertEquals("nested folders are full paths; the row shows the last segment", listOf("zz/sub"), childFolders(before, "zz/"))

        // The pull deleted every note under zz/.
        val after = entries("other.org")
        assertEquals("no rows, so the list says the folder is empty", emptyList<String>(), childFolders(after, "zz/"))
        assertEquals(emptyList<NoteEntry>(), directNotes(after, "zz/"))
        // The user did not move: the folder path is theirs, and Up still resolves.
        assertEquals("", parentFolder("zz/"))
    }

    @Test
    fun folderAndNotesAddedByASyncAppearAroundTheUser() {
        val before = entries("zz/a.org", "other.org")
        val after = entries("zz/a.org", "zz/new/x.org", "zz/late.org", "other.org")
        assertEquals(listOf("zz/new"), childFolders(after, "zz/"))
        // Membership in input order; the list sorts by recency itself.
        assertEquals(setOf("a", "late"), names(directNotes(after, "zz/")).toSet())
        // Root gained nothing: the new notes are inside the folder the user is in.
        assertEquals(listOf("zz"), childFolders(after, ""))
    }

    @Test
    fun cachedAndListedTreesWithTheSamePathsResolveIdentically() {
        // The snapshot carries recency and the stats of its last settle; the
        // listing carries fresh stats. Folders and membership do not depend on either.
        val cached = entries("zz/a.org", "zz/sub/c.org", "top.org", opened = 777L)
        val listed = entries("top.org", "zz/sub/c.org", "zz/a.org").map { it.copy(modified = 42L, size = 9L) }
        for (folder in listOf("", "zz/", "zz/sub/", "nowhere/")) {
            assertEquals("folders in $folder", childFolders(cached, folder), childFolders(listed, folder))
            assertEquals(
                "notes in $folder",
                directNotes(cached, folder).map { it.path }.toSet(),
                directNotes(listed, folder).map { it.path }.toSet(),
            )
            assertEquals(
                "search scope in $folder",
                subtreeNotes(cached, folder).map { it.path }.toSet(),
                subtreeNotes(listed, folder).map { it.path }.toSet(),
            )
        }
    }

    @Test
    fun parentFolderWalksUpOneLevelAtATime() {
        assertEquals("", parentFolder("a/"))
        assertEquals("a/", parentFolder("a/b/"))
        assertEquals("a/b/", parentFolder("a/b/c/"))
        assertEquals("", parentFolder(""))
    }
}
