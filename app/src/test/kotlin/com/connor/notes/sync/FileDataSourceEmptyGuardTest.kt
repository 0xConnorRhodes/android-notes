package com.connor.notes.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** JVM tests for [FileDataSource]'s blank-over-content guard + self-heal.
 *
 * Reproduces the 2026-08-08 `parish bulletin.org` data-loss incident. The phone
 * editor loaded an empty buffer (a load race), and closing it flushed "" up
 * through `applyEditText` → `scheduleSave` → [FileDataSource.write], which had
 * no blank guard and overwrote the local file with empty. `CouchSync.pushOne`
 * refused the empty *push* (ancestor was non-blank), so the server kept the
 * 163-byte content — but the phone's local file stayed empty. Because the sync
 * state's `_rev` already matched the server leaf, no remote change ever
 * arrived to re-materialize the note, so the phone was permanently stuck
 * showing an empty note. Worse, any edit the user then made would have been
 * pushed over the server's good copy (true data loss).
 *
 * The fixes under test:
 *  - [FileDataSource.write] refuses a blank write that would clobber real
 *    content (kept on disk, or healed from the last-synced ancestor).
 *  - [FileDataSource.content] self-heals an emptied/missing file from the
 *    last-synced ancestor, so the note recovers on next open and edits build
 *    on the real content. */
class FileDataSourceEmptyGuardTest {

    @get:Rule val tmp = TemporaryFolder()

    private suspend fun newSync(notesDir: File, path: String, ancestor: String): CouchSync {
        val state = SyncState.open(notesDir)
        state.put(path, "doc-id", "1-abc", sha256Hex(ancestor), ancestor)
        // A CouchClient pointed at a dead port is fine — the heal/guard paths
        // never touch the network (Telemetry is uninitialised in tests too, so
        // its fire-and-forget events are no-ops).
        val client = CouchClient(
            url = "http://127.0.0.1:1", db = "notes",
            user = "x", password = "x", device = "test",
        )
        return CouchSync(client, notesDir, state, MergePolicy.markers)
    }

    @Test
    fun blankWriteOverNonBlankFileIsRefused() = runBlocking {
        val dir = tmp.newFolder("notes")
        val file = File(dir, "note.org")
        val real = "* tasks\n** TODO a\nbody\n"
        file.writeText(real)
        val sync = newSync(dir, "note.org", real)
        val src = FileDataSource("note.org", file, sync, dir)

        // The editor close hand-back flushes an empty buffer.
        src.write("")

        assertEquals("file not wiped", real, file.readText())
        sync.stop()
    }

    @Test
    fun blankWriteOverEmptyFileHealsFromAncestor() = runBlocking {
        val dir = tmp.newFolder("notes")
        val file = File(dir, "note.org")
        val real = "* tasks\n** TODO a\nbody\n"
        file.writeText("")            // local cache already emptied (corruption)
        val sync = newSync(dir, "note.org", real)
        val src = FileDataSource("note.org", file, sync, dir)

        src.write("")

        assertEquals("file healed from ancestor", real, file.readText())
        sync.stop()
    }

    @Test
    fun blankWriteOverGenuineEmptyNoteWritesEmpty() = runBlocking {
        // A brand-new, never-synced note: no ancestor, empty file → a blank
        // write must still land (this is normal for an untouched new note).
        val dir = tmp.newFolder("notes")
        val file = File(dir, "note.org")
        file.writeText("")
        val src = FileDataSource("note.org", file, sync = null, rootDir = dir)

        src.write("")

        assertEquals("", file.readText())
    }

    @Test
    fun contentSelfHealsEmptiedFileFromAncestor() = runBlocking {
        val dir = tmp.newFolder("notes")
        val file = File(dir, "note.org")
        val real = "* attendance\n21 adults\n2 kids\n"
        file.writeText("")            // local cache emptied; server still has `real`
        val sync = newSync(dir, "note.org", real)
        val src = FileDataSource("note.org", file, sync, dir)

        val read = src.content()

        assertEquals("healed content returned", real, read)
        assertEquals("file restored on disk", real, file.readText())
        sync.stop()
    }

    @Test
    fun contentSelfHealsMissingFileFromAncestor() = runBlocking {
        val dir = tmp.newFolder("notes")
        val file = File(dir, "note.org")
        val real = "* attendance\n21 adults\n2 kids\n"
        // File absent entirely (another corruption shape).
        val sync = newSync(dir, "note.org", real)
        val src = FileDataSource("note.org", file, sync, dir)

        val read = src.content()

        assertEquals("healed content returned", real, read)
        assertTrue("file recreated on disk", file.exists())
        assertEquals(real, file.readText())
        sync.stop()
    }

    @Test
    fun contentDoesNotHealGenuineEmptyNote() = runBlocking {
        // No ancestor → a truly empty note stays empty (no false recovery).
        val dir = tmp.newFolder("notes")
        val file = File(dir, "note.org")
        file.writeText("")
        val src = FileDataSource("note.org", file, sync = null, rootDir = dir)

        assertEquals("", src.content())
        assertEquals("", file.readText())
    }

    @Test
    fun nonBlankEditAfterHealBuildsOnRealContentNotClobberingIt() = runBlocking {
        // The end-to-end invariant: after the local file was emptied, opening
        // the note heals it, so a subsequent edit appends to the real content
        // instead of replacing the server's good copy with just the new line.
        val dir = tmp.newFolder("notes")
        val file = File(dir, "note.org")
        val real = "* tasks\n** TODO a\n"
        file.writeText("")
        val sync = newSync(dir, "note.org", real)
        val src = FileDataSource("note.org", file, sync, dir)

        // 1. Open → heal.
        val opened = src.content()
        assertEquals(real, opened)
        // 2. The user types a new section; the editor's buffer is heal + edit.
        src.write(real + "* attendance\n2 kids\n")

        val result = file.readText()
        assertTrue("original content preserved", result.contains("** TODO a"))
        assertTrue("new content appended", result.contains("* attendance"))
        assertFalse("no conflict markers on a clean append", result.contains("<<<<<<<"))
        sync.stop()
    }
}
