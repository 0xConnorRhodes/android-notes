package com.connor.notes.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** JVM tests for [NotesTree]: the home list is painted from the last settled
 *  snapshot before the directory walk (and so before any sync) completes, a
 *  walk only replaces it when the directory really differs, and the result of
 *  a walk is exactly the directory. */
class NotesTreeTest {

    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Prefs that never load. */
    private val quietPrefs = flow<Map<String, Long>> { awaitCancellation() }

    @After fun tearDown() {
        scope.cancel()
    }

    private fun note(dir: File, path: String, mtime: Long): File = File(dir, path).apply {
        parentFile?.mkdirs()
        writeText("* $path\n")
        setLastModified(mtime)
    }

    private fun cached(dir: File, path: String, mtime: Long, opened: Long = 0L) =
        NoteEntry(path, File(dir, path), mtime, 10L, opened)

    private fun await(cond: () -> Boolean) = runBlocking {
        withTimeout(10_000) { while (!cond()) delay(10) }
    }

    private fun paths(notes: List<NoteEntry>) = notes.map { it.path }

    @Test
    fun cachedTreeIsPublishedBeforeTheWalkCompletes() = runBlocking {
        val dir = tmp.newFolder("notes")
        note(dir, "a/one.org", 1_000)
        note(dir, "a/two.org", 2_000)
        note(dir, "b/three.org", 3_000)
        // The snapshot is the last settle: a/one.org was opened from the list,
        // so it led. Order inside the file is already the list's order.
        val snapshot = File(tmp.root, "snapshot")
        snapshot.writeText(
            NotesTree.snapshotText(
                listOf(cached(dir, "a/one.org", 1_000, opened = 9_000), cached(dir, "b/three.org", 3_000), cached(dir, "a/two.org", 2_000))
            )
        )
        // Arrived since (a sync, or the process died before it persisted). It
        // must not be invented into the cached tree; the walk finds it.
        note(dir, "late.org", 4_000)

        val walk = CompletableDeferred<Unit>()
        val tree = NotesTree(
            dir, snapshot, scope, quietPrefs, io = Dispatchers.Default,
            list = { walk.await(); listOrgFiles(it) },
        )
        tree.loadAsync()

        await { tree.state.value.entries.isNotEmpty() }
        assertFalse("no listing has landed", tree.state.value.fresh)
        assertEquals(
            "the snapshot's tree, in the snapshot's order",
            listOf("a/one.org", "b/three.org", "a/two.org"),
            paths(tree.state.value.entries),
        )

        // The walk lands: exactly the directory, recency kept, newcomer placed by mtime.
        walk.complete(Unit)
        withTimeout(10_000) { tree.state.first { it.fresh } }
        assertTrue(tree.state.value.fresh)
        assertEquals(listOf("a/one.org", "late.org", "b/three.org", "a/two.org"), paths(tree.state.value.entries))
    }

    @Test
    fun firstLaunchWithoutSnapshotOrNotesIsEmptyOnlyOnceListed() = runBlocking {
        val dir = tmp.newFolder("notes")
        val snapshot = File(tmp.root, "snapshot")
        val walk = CompletableDeferred<Unit>()
        val tree = NotesTree(
            dir, snapshot, scope, quietPrefs, io = Dispatchers.Default,
            list = { walk.await(); listOrgFiles(it) },
        )
        tree.loadAsync()

        assertFalse("not listed yet: blank, not an empty state", tree.state.value.fresh)
        walk.complete(Unit)
        withTimeout(10_000) { tree.state.first { it.fresh } }
        assertTrue(tree.state.value.entries.isEmpty())
        assertFalse("nothing to cache for an empty vault", snapshot.exists())
    }

    @Test
    fun anUnchangedWalkEmitsNothing() = runBlocking {
        val dir = tmp.newFolder("notes")
        note(dir, "a/one.org", 1_000)
        note(dir, "a/two.org", 2_000)
        val walks = AtomicInteger()
        val tree = NotesTree(
            dir, File(tmp.root, "snapshot"), scope, quietPrefs, io = Dispatchers.Default,
            list = { walks.incrementAndGet(); listOrgFiles(it) },
        )
        tree.loadAsync()
        withTimeout(10_000) { tree.state.first { it.fresh } }
        val seen = ArrayList<NotesTreeState>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            tree.state.collect { seen += it }
        }
        try {
            val listed = tree.state.value.entries
            // Resume, a sync status flap, another resume: three requests while no file changed.
            tree.refresh()
            tree.refresh()
            tree.refresh()
            // Conflation may merge requests; every one of them is a no-op.
            await { walks.get() >= 2 }
            delay(300)
            assertEquals("only the value the collector started with", 1, seen.size)
            assertTrue(seen[0].entries === listed)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun afterASyncTheTreeIsExactlyTheDirectoryAndBecomesTheNextSnapshot() = runBlocking {
        val dir = tmp.newFolder("notes")
        note(dir, "a/one.org", 1_000)
        note(dir, "a/gone.org", 2_000)
        note(dir, "b/two.org", 3_000)
        val snapshot = File(tmp.root, "snapshot")
        val tree = NotesTree(dir, snapshot, scope, quietPrefs, io = Dispatchers.Default)
        tree.loadAsync()
        withTimeout(10_000) { tree.state.first { it.fresh } }
        assertEquals(listOf("b/two.org", "a/gone.org", "a/one.org"), paths(tree.state.value.entries))

        // What a pull does to the directory: a note deleted, one added, one edited.
        assertTrue(File(dir, "a/gone.org").delete())
        note(dir, "c/three.org", 9_000)
        note(dir, "a/one.org", 9_500)

        tree.refresh()
        await { tree.state.value.entries.size == 3 && tree.state.value.entries.none { it.path == "a/gone.org" } }
        assertEquals("no stale row lingers", listOrgFiles(dir).sortedWith(NotesTree.ORDER), tree.state.value.entries)
        assertEquals(listOf("a/one.org", "c/three.org", "b/two.org"), paths(tree.state.value.entries))
        // …and the settled tree is what the next cold start paints (the file
        // is written just after the rows are published).
        await { NotesTree.parseSnapshot(snapshot.readText(), dir) == tree.state.value.entries }
    }

    @Test
    fun recencyPrefsReorderOnceTheyLoadAndArePersisted() = runBlocking {
        val dir = tmp.newFolder("notes")
        note(dir, "old.org", 1_000)
        note(dir, "new.org", 2_000)
        val snapshot = File(tmp.root, "snapshot")
        val prefs = Channel<Map<String, Long>>(Channel.CONFLATED)
        val tree = NotesTree(dir, snapshot, scope, prefs.receiveAsFlow(), io = Dispatchers.Default)
        tree.loadAsync()
        withTimeout(10_000) { tree.state.first { it.fresh } }
        assertEquals("mtime order until the prefs load", listOf("new.org", "old.org"), paths(tree.state.value.entries))

        // DataStore's first emission: old.org was opened from the list recently.
        prefs.send(mapOf("old.org" to 5_000L))
        await { paths(tree.state.value.entries) == listOf("old.org", "new.org") }
        // Read once: rows and "listed" come from the same value.
        val settled = tree.state.value
        assertEquals(5_000L, settled.entries.first { it.path == "old.org" }.opened)
        assertEquals(0L, settled.entries.first { it.path == "new.org" }.opened)
        await { NotesTree.parseSnapshot(snapshot.readText(), dir) == settled.entries }
    }

    @Test
    fun aFailedWalkKeepsTheCachedTreeOnScreen() = runBlocking {
        val dir = tmp.newFolder("notes")
        val snapshot = File(tmp.root, "snapshot")
        snapshot.writeText(
            NotesTree.snapshotText(listOf(cached(dir, "a/one.org", 1_000), cached(dir, "a/two.org", 2_000)))
        )
        val tree = NotesTree(
            dir, snapshot, scope, quietPrefs, io = Dispatchers.Default,
            list = { throw IOException("disk unavailable") },
        )
        tree.loadAsync()
        await { tree.state.value.entries.isNotEmpty() }
        delay(200)
        assertEquals(listOf("a/two.org", "a/one.org"), paths(tree.state.value.entries))
        assertFalse("never marked fresh: the empty state must not replace the cache", tree.state.value.fresh)
    }

    @Test
    fun malformedSnapshotLinesAreSkippedNotFatal() {
        val dir = tmp.newFolder("notes")
        val text = "" +
            "notes-tree\t1\n" +
            "a/one.org\t1000\t10\t0\n" +
            "truncated\t1000\n" +
            "notnumbers\tx\ty\tz\n" +
            "../escape.org\t1000\t10\t0\n" +
            "/abs/escape.org\t1000\t10\t0\n" +
            "b/two.org\t2000\t20\t7000\n" +
            "c/three.org\t3000\t30\t0" // no trailing newline on the last line is fine
        val parsed = NotesTree.parseSnapshot(text, dir)
        assertEquals(listOf("b/two.org", "c/three.org", "a/one.org"), paths(parsed))
        assertEquals(7_000L, parsed[0].opened)
        assertEquals("opened time sorts before a newer file's mtime", 7_000L, parsed[0].sortKey)
        assertEquals("mtime when never opened", 3_000L, parsed[1].sortKey)
        assertEquals(1_000L, parsed[2].sortKey)
        assertEquals("a path outside the notes dir is never resolved", emptyList<File>(), parsed.map { it.file }.filter { it.path.contains("escape") })
        // A line format that cannot round-trip is dropped on write.
        val written = NotesTree.snapshotText(
            listOf(NoteEntry("ok.org", File(dir, "ok.org"), 1, 1), NoteEntry("bad\tname.org", File(dir, "x"), 1, 1))
        )
        assertEquals("notes-tree\t1\nok.org\t1\t1\t0\n", written)
    }

    @Test
    fun sortKeyIsRecencyElseMtime() {
        val never = NoteEntry("a.org", File("a.org"), modified = 5_000, size = 1)
        val opened = never.copy(opened = 100)
        assertEquals(5_000L, never.sortKey)
        assertEquals("recency decides even when older than the file's mtime", 100L, opened.sortKey)
    }
}
