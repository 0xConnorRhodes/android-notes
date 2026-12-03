package com.connor.notes.sync

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The SyncWorker cold-process race: a WorkManager wake can start the
 * process before NotesApp's asynchronous engine creation lands. The
 * worker used to read a null engine and return Result.retry() at once,
 * dropping the wake's catch-up to the next period. These tests pin the
 * replacement: [awaitEngine] waits for the ready flip, returns the
 * engine published behind it, and gives up to a bounded null (the
 * worker's retry) when the engine never lands.
 */
class AwaitEngineTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A real engine over a throwaway client, as in CouchSyncColdStartTest. */
    private suspend fun engine(dir: File): CouchSync = CouchSync(
        CouchClient("http://couch.test", "notes", "u", "p", "test", OkHttpClient()),
        dir, SyncState.open(dir), MergePolicy.markers,
    )

    @Test
    fun alreadyReadyReturnsTheEngineAtOnce() = runBlocking {
        val dir = tmp.newFolder("notes")
        val sync = engine(dir)
        try {
            val got = awaitEngine(MutableStateFlow(true), 1_000) { sync }
            assertSame(sync, got)
        } finally {
            sync.stop()
        }
    }

    @Test
    fun waitsForTheEngineToLand() = runBlocking {
        val dir = tmp.newFolder("notes")
        val sync = engine(dir)
        val ready = MutableStateFlow(false)
        var published: CouchSync? = null
        // NotesApp's publication order: assign the engine, then flip ready.
        val flip = launch {
            delay(150)
            published = sync
            ready.value = true
        }
        try {
            val got = awaitEngine(ready, 5_000) { published }
            assertSame("the wake waits, then syncs with the landed engine", sync, got)
        } finally {
            flip.cancel()
            sync.stop()
        }
    }

    @Test
    fun timesOutToNullWhenTheEngineNeverLands() = runBlocking {
        // Creation failed or hung: null, so the worker retries instead of
        // waiting out WorkManager's execution limit.
        val got = awaitEngine(MutableStateFlow(false), 200) { null }
        assertNull(got)
    }

    @Test
    fun readyWithoutAnEngineReturnsNull() = runBlocking {
        // Ready settled but nothing was published behind it: null, never a
        // hang or a crash.
        val got = awaitEngine(MutableStateFlow(true), 1_000) { null }
        assertNull(got)
    }
}
