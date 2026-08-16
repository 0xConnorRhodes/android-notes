package com.connor.notes.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** JVM tests for [FileDataSource.resolveRelative]. Guards org-mode's rule that
 *  `file:` links resolve against the *containing file's* directory, not the
 *  sync root — the daily-note prev/next links (`[[file:240102.org]]` inside
 *  `dn/240103.org`) depend on it. */
class FileDataSourceRelativeTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun resolvesSiblingFileAgainstContainingDirNotSyncRoot() = runBlocking {
        val root = tmp.newFolder("notes")
        val dn = File(root, "dn").apply { mkdirs() }
        // Today's note + the yesterday target the link points at.
        File(dn, "240103.org").writeText("* today")
        File(dn, "240102.org").writeText("* yesterday")
        val src = FileDataSource("dn/240103.org", File(dn, "240103.org"), sync = null, rootDir = root)

        val resolved = src.resolveRelative("240102.org")

        assertTrue("resolved source is a FileDataSource", resolved is FileDataSource)
        assertEquals("dn/240102.org", (resolved as FileDataSource).relativePath)
        assertEquals(File(dn, "240102.org"), resolved.file)
    }

    @Test
    fun resolvesDotSlashLinkAgainstContainingDir() = runBlocking {
        val root = tmp.newFolder("notes")
        val sub = File(root, "project").apply { mkdirs() }
        File(sub, "index.org").writeText("* idx")
        File(sub, "a.org").writeText("* a")
        val src = FileDataSource("project/index.org", File(sub, "index.org"), sync = null, rootDir = root)

        val resolved = src.resolveRelative("./a.org") as FileDataSource

        assertEquals("project/a.org", resolved.relativePath)
    }

    @Test
    fun atOpensExistingDailyNoteWithoutSyncEngine() = runBlocking {
        // Cold-start Daily Note shortcut: CouchSync is still null, but the
        // file is already on disk from a previous sync. FileDataSource.at
        // must still produce a readable source — gating on sync is what
        // showed "No data source".
        val root = tmp.newFolder("notes")
        val dn = File(root, "dn").apply { mkdirs() }
        File(dn, "260816.org").writeText("* today\n")

        val src = FileDataSource.at("dn/260816.org", root, sync = null)

        assertEquals("dn/260816.org", src.relativePath)
        assertEquals(File(dn, "260816.org"), src.file)
        assertEquals("* today\n", src.content())
        assertEquals(null, src.sync)
    }
}
