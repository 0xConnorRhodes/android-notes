package com.connor.notes.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * SyncState.batch: bootstrap applies the whole vault through one batch
 * so the state file is written once, not once per note (each flush
 * rewrites the entire state JSON, ancestor texts included). These
 * tests pin the deferral, the flush-on-failure, nesting, and that the
 * atomic temp-file write leaves no temp file behind.
 */
class SyncStateBatchTest {

    private fun tempDir(): File {
        val f = File.createTempFile("syncstate", "")
        f.delete()
        f.mkdirs()
        return f
    }

    private fun stateText(dir: File): String =
        File(dir, ".sync_state.json").let { if (it.exists()) it.readText() else "" }

    @Test
    fun batchDefersFlushUntilExit() = runBlocking {
        val dir = tempDir()
        val state = SyncState.open(dir)
        state.put("a.org", "a", "1-a", "ha", "A")
        assertTrue(stateText(dir).contains("a.org"))
        state.batch {
            state.put("b.org", "b", "1-b", "hb", "B")
            assertFalse(stateText(dir).contains("b.org"))
        }
        assertTrue(stateText(dir).contains("b.org"))
    }

    @Test
    fun batchFlushesOnException() = runBlocking {
        val dir = tempDir()
        val state = SyncState.open(dir)
        try {
            state.batch {
                state.put("x.org", "x", "1-x", "hx", "X")
                throw IllegalStateException("boom")
            }
            fail("expected the exception to propagate")
        } catch (e: IllegalStateException) {
            // expected
        }
        assertTrue(stateText(dir).contains("x.org"))
    }

    @Test
    fun nestedBatchFlushesAtOutermostExit() = runBlocking {
        val dir = tempDir()
        val state = SyncState.open(dir)
        state.batch {
            state.put("n1.org", "n1", "1-1", "h1", "1")
            state.batch {
                state.put("n2.org", "n2", "1-2", "h2", "2")
            }
            assertFalse(stateText(dir).contains("n2.org"))
        }
        val text = stateText(dir)
        assertTrue(text.contains("n1.org"))
        assertTrue(text.contains("n2.org"))
    }

    @Test
    fun flushLeavesNoTempFileAndStateRoundTrips() = runBlocking {
        val dir = tempDir()
        val state = SyncState.open(dir)
        state.put("t.org", "t", "1-t", "ht", "T")
        assertFalse(File(dir, ".sync_state.json.tmp").exists())
        assertEquals("t", state["t.org"]?.id)
        val reopened = SyncState.open(dir)
        assertEquals("t", reopened["t.org"]?.id)
    }
}
