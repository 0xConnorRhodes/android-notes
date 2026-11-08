package com.connor.notes.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** JVM tests for [SyncOptOut] — the e2e sync opt-out marker.
 *
 *  Regression guard for the 2026-11-07 incident: android-e2e scenarios seeded
 *  test notes (including a fake `dn/<today>.org` daily note) while relying on
 *  airplane mode alone to keep them off the production CouchDB database.
 *  Airplane mode failed open, the queued sync pushed the seed, and the real
 *  daily note was overwritten on every device. The fix is a fail-closed
 *  marker file: NotesApp never creates CouchSync and BackgroundScheduler
 *  never enqueues the sync worker while it exists. */
class SyncOptOutTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `no marker means sync stays enabled`() {
        assertFalse(SyncOptOut.optedOut(tmp.root))
    }

    @Test
    fun `marker file opts out of sync`() {
        File(tmp.root, SyncOptOut.MARKER_NAME).createNewFile()
        assertTrue(SyncOptOut.optedOut(tmp.root))
    }

    @Test
    fun `empty files dir is a miss not a crash`() {
        val dir = File(tmp.root, "files").apply { mkdirs() }
        assertFalse(SyncOptOut.optedOut(dir))
    }
}
