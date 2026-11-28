package com.connor.notes.ui.agenda

import com.connor.notes.sync.NoteEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The Agenda scan against a temp vault: the list is the same as a full
 *  parse of every note gives, and the per-note cache only skips work for
 *  notes that did not change. */
class TodoScanTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun note(rel: String, text: String, mtime: Long = 1_000_000L): NoteEntry {
        val f = File(tmp.root, rel)
        f.parentFile?.mkdirs()
        f.writeText(text)
        f.setLastModified(mtime)
        return NoteEntry(rel, f, f.lastModified(), f.length())
    }

    private fun titles(r: TodoScan.Result) = r.entries.map { it.title }

    @Test
    fun listsActiveTodosAcrossTheVaultAndSkipsTheSkipFolders() {
        val scan = TodoScan()
        val r = scan.scan(listOf(
            note("t/a.org", "* TODO first\n"),
            note("t/b.org", "* DONE nope\n* TODO second\nDEADLINE: <2026-11-24 Tue>\n"),
            note("s/dump.org", "* TODO saved article, not actionable\n"),
            note("dn/261115.org", "no headlines here\n"),
        ))
        assertEquals(listOf("first", "second"), titles(r))
        assertEquals(3, r.files)          // the s/ note is skipped before it counts
        assertEquals(0, r.cached)
        assertEquals(1, r.gated)          // dn/261115.org
        assertEquals(2, r.parsed)
        assertEquals("second", r.entries[1].title)
        assertEquals("2026-11-24 Tue", r.entries[1].deadline?.raw?.let { it.trim('<', '>') })
    }

    @Test
    fun anUnchangedVaultIsAPureListing() {
        val scan = TodoScan()
        val notes = listOf(
            note("t/a.org", "* TODO first\n", mtime = 1_000_000L),
            note("t/b.org", "* TODO second\n", mtime = 1_000_000L),
            note("c.org", "nothing\n", mtime = 1_000_000L),
        )
        val first = scan.scan(notes)
        assertEquals(0, first.cached)
        assertEquals(3, first.parsed + first.gated)

        val again = scan.scan(notes)
        assertEquals(3, again.cached)
        assertEquals(0, again.parsed)
        assertEquals(0, again.gated)
        assertEquals(first.entries, again.entries)
    }

    @Test
    fun anEditedNoteIsRescannedAndTheOthersAreNot() {
        val scan = TodoScan()
        val a = note("t/a.org", "* TODO first\n", mtime = 1_000_000L)
        val b = note("t/b.org", "* TODO second\n", mtime = 1_000_000L)
        scan.scan(listOf(a, b))

        val b2 = note("t/b.org", "* DONE second\n* TODO third\n", mtime = 2_000_000L)
        val r = scan.scan(listOf(a, b2))
        assertEquals(1, r.cached)          // a
        assertEquals(1, r.parsed)          // b
        assertEquals(listOf("first", "third"), titles(r))
    }

    @Test
    fun deletedAndMovedNotesLeaveTheList() {
        val scan = TodoScan()
        val a = note("t/a.org", "* TODO first\n")
        val b = note("t/b.org", "* TODO second\n")
        assertEquals(2, scan.scan(listOf(a, b)).entries.size)
        // b deleted; a moved (new path, same content): both rescanned, list follows disk.
        val moved = note("t/moved.org", "* TODO first\n")
        val r = scan.scan(listOf(moved))
        assertEquals(listOf("first"), titles(r))
        assertEquals("a moved path is a new note", 1, r.parsed)
        assertEquals(0, r.cached)
        assertEquals(0, r.gated)
    }

    @Test
    fun aRewriteThatKeepsMtimeAndSizeIsTheKnownBlindSpot() {
        // (mtime, size) is the invalidation key. A rewrite that lands on the
        // same millisecond with the same length is served from the cache —
        // documented here so nobody expects otherwise. User edits, editor
        // saves and sync pulls all change one of the two.
        val scan = TodoScan()
        val a = note("t/a.org", "* TODO aaaa\n", mtime = 1_000_000L)
        scan.scan(listOf(a))
        val same = note("t/a.org", "* TODO bbbb\n", mtime = 1_000_000L)
        val r = scan.scan(listOf(same))
        assertEquals(1, r.cached)
        assertEquals(listOf("aaaa"), titles(r))
        assertTrue("the test itself must keep mtime stable", same.modified == a.modified && same.size == a.size)
    }
}
