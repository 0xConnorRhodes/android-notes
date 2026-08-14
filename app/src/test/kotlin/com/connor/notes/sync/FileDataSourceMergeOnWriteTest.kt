package com.connor.notes.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** JVM tests for [FileDataSource.write]'s merge-on-concurrent-sync-pull guard.
 *
 * Reproduces the 2026-08-05 `mt/example-260805-team-check-in.org` data loss:
 * the editor seeds its buffer from a single load-time read and never re-reads,
 * so a sync pull that lands while the editor is open updates the file + sync
 * state's _rev but NOT the editor's buffer. Flushing the stale buffer on close
 * then overwrote the freshly-pulled note and pushed it cleanly (the _rev
 * already matched, so no 409 → no merge), silently discarding the other
 * device's edits. [FileDataSource.write] now 3-way merges when the file
 * changed on disk since the last read/write, so both sides survive. */
class FileDataSourceMergeOnWriteTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun staleBufferFlushedOverSyncPullMergesBothSides() = runBlocking {
        val file = tmp.newFile("note.org")
        // The version the editor originally loaded (old base, no report, no DONE).
        val base = """
            * troubleshooting
            ** item one
            * folks
        """.trimIndent() + "\n"
        file.writeText(base)

        val src = FileDataSource("note.org", file, sync = null)
        src.content()  // seed knownDisk = base (what the editor loaded)

        // Meanwhile another device pulls + pushes a richer version (report + DONE).
        val pulled = """
            * troubleshooting
            ** DONE item one
            * report
            ** finding
            * folks
        """.trimIndent() + "\n"
        file.writeText(pulled)  // sync pull updates the file under the editor

        // The editor's stale buffer + the user's local edit (a fup section).
        val staleBufferPlusEdit = """
            * troubleshooting
            ** item one
            * folks
            * fup
            ** TODO follow up
        """.trimIndent() + "\n"

        // Editor close flushes the stale buffer over the newer file.
        src.write(staleBufferPlusEdit)

        val result = file.readText()
        // Remote edit preserved (would have been lost before the fix)…
        assertTrue("remote DONE marker preserved", result.contains("** DONE item one"))
        assertTrue("remote report section preserved", result.contains("* report"))
        assertTrue("remote report body preserved", result.contains("** finding"))
        // …and the local edit preserved too.
        assertTrue("local fup section preserved", result.contains("* fup"))
        assertTrue("local fup body preserved", result.contains("** TODO follow up"))
    }

    @Test
    fun noConcurrentChangeWritesPlainContent() = runBlocking {
        val file = tmp.newFile("note.org")
        val base = "* a\n** b\n"
        file.writeText(base)
        val src = FileDataSource("note.org", file, sync = null)
        src.content()

        // No sync pull — a normal single-client edit.
        src.write("* a\n** b\n** c\n")

        val result = file.readText()
        assertTrue("plain edit written", result.contains("** c"))
        // No merge artifacts when there was no concurrent change.
        assertFalse("no conflict markers", result.contains("<<<<<<<"))
        assertFalse("no conflict snapshot written",
            tmp.root.listFiles()!!.any { it.name.contains(".conflict.") })
    }

    @Test
    fun writeWithoutPriorReadOverwritesWithoutMerge() = runBlocking {
        // A write with no prior content() read has no merge base and must
        // degrade to today's plain-overwrite behavior (never merge against an
        // unknown base — that could corrupt a normal edit).
        val file = tmp.newFile("note.org")
        file.writeText("old\n")
        val src = FileDataSource("note.org", file, sync = null)

        src.write("new\n")

        assertEquals("new\n", file.readText())
    }

    @Test
    fun whitespaceOnlyStaleMergeTakesDiskWithoutMarkers() = runBlocking {
        // Daily-note incident: knownDisk frozen at an old write; disk has the
        // Emacs rewrite (blank lines); incoming write is the serializer
        // round-trip of that rewrite (same tasks, no extra blanks).
        val file = tmp.newFile("dn.org")
        val old = "* Today\n** target tasks\n- [ ] \n"
        file.writeText(old)
        val src = FileDataSource("dn.org", file, sync = null)
        src.content()

        val emacs = """
            * Today
            ** target tasks
            *** hipri
            - [ ] do the thing

            *** later
            - [ ] another
        """.trimIndent() + "\n"
        file.writeText(emacs)

        val serialized = """
            * Today
            ** target tasks
            *** hipri
            - [ ] do the thing
            *** later
            - [ ] another
        """.trimIndent() + "\n"
        src.write(serialized)

        val result = file.readText()
        assertFalse("no conflict markers", result.contains("<<<<<<<"))
        assertFalse("no conflict snapshot",
            tmp.root.listFiles()!!.any { it.name.contains(".conflict.") })
        assertEquals("keep the disk/Emacs blank lines", emacs, result)
    }

    @Test
    fun adoptDiskAfterReloadMakesSubsequentWritePlain() = runBlocking {
        val file = tmp.newFile("note.org")
        file.writeText("old\n")
        val src = FileDataSource("note.org", file, sync = null)
        src.content()

        val pulled = "new from laptop\n\n"
        file.writeText(pulled)
        // View-mode auto-reload re-reads and adopts.
        val text = src.content()
        src.adoptDisk(text)

        // Serializer round-trip of the reloaded AST (lossy whitespace).
        src.write("new from laptop\n")

        val result = file.readText()
        assertFalse(result.contains("<<<<<<<"))
        assertEquals("new from laptop\n", result)
        assertFalse(tmp.root.listFiles()!!.any { it.name.contains(".conflict.") })
    }
}
