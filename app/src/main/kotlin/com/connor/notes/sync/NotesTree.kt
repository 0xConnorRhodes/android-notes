package com.connor.notes.sync

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The home list's note tree, painted cache first.
 *
 * Cold start used to list the notes directory from the composable. The list
 * sat empty, showing "No synced notes yet.", until a walk of ~1.8k files
 * returned; it re-sorted when the DataStore recency prefs landed after that,
 * and it re-walked on every sync status flap.
 *
 * Now [loadAsync] (from `NotesApp.onCreate`, before the first frame) reads
 * the last settled tree from a small snapshot file and publishes it, already
 * in the order the user last saw. The directory walk runs behind it and
 * replaces the snapshot when it lands.
 *
 * - [entries] changes only when a walk's result differs from what is on
 *   screen, so repeated walks cause no flicker and no scroll reset.
 * - [fresh] is false until a real listing has landed in this process. The
 *   empty state must wait for it: a first-ever launch has no snapshot and
 *   stays blank for one walk instead of flashing "No synced notes yet.".
 * - Every settled walk is written back as the next cold start's snapshot.
 *
 * Rows from the snapshot are the same [NoteEntry]s a walk produces, so
 * folders, search and open all work against them. They are only ever shown
 * before the first walk of the process; after it the tree is exactly the
 * directory.
 */
class NotesTree(
    private val dir: File,
    private val snapshotFile: File,
    private val scope: CoroutineScope,
    /** Preferences' `lastOpened` map (path to open time). Its first emission
     *  marks the prefs as loaded; until then a walk keeps each note's
     *  recency from the snapshot, which is the value the prefs held at the
     *  last settle. */
    private val lastOpened: Flow<Map<String, Long>>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val list: suspend (File) -> List<NoteEntry> = { listOrgFiles(it) },
) {
    private val _entries = MutableStateFlow<List<NoteEntry>>(emptyList())
    val entries: StateFlow<List<NoteEntry>> = _entries.asStateFlow()

    private val _fresh = MutableStateFlow(false)
    val fresh: StateFlow<Boolean> = _fresh.asStateFlow()

    /** Walk requests, one worker. Conflated, so a burst (resume + sync
     *  status + prefs) while a walk is running costs one more walk, and a
     *  request can never be lost the way a lock peek would lose it. */
    private val requests = Channel<Unit>(Channel.CONFLATED)

    /** The prefs' `lastOpened`, or null until DataStore's first emission. */
    @Volatile private var opened: Map<String, Long>? = null

    /** What the snapshot file holds, or null if unwritten this process. */
    private var persisted: List<NoteEntry>? = null

    private var started = false

    /** Publish the snapshot, then walk. Safe to call once, from any thread. */
    fun loadAsync() {
        if (started) return
        started = true
        scope.launch {
            readSnapshot()?.let { cached -> if (cached.isNotEmpty()) _entries.value = cached }
            requests.trySend(Unit)
            for (unit in requests) walkOnce()
        }
        scope.launch {
            // A note opened from the list re-sorts it on return, same as the
            // prefs flow always did; a walk applies the new order.
            runCatching {
                lastOpened.distinctUntilChanged().collect { opened = it; refresh() }
            }
        }
    }

    /** Walk the directory and publish the result if it differs from what is
     *  on screen. Returns at once; the walk runs on [scope]. */
    fun refresh() {
        requests.trySend(Unit)
    }

    private suspend fun walkOnce() {
        val before = _entries.value
        val openedNow = opened
        val listed = try {
            withContext(io) { list(dir) }
        } catch (e: Exception) {
            Log.w(TAG, "walk failed; keeping the current tree", e)
            return
        }
        val previous = before.associateBy { it.path }
        val fresh = listed.map { e ->
            val o = if (openedNow != null) openedNow[e.path] ?: 0L else previous[e.path]?.opened ?: 0L
            if (o == e.opened) e else e.copy(opened = o)
        }.sortedWith(ORDER)
        _fresh.value = true
        if (fresh == before) return
        _entries.value = fresh
        persist(fresh)
    }

    private suspend fun readSnapshot(): List<NoteEntry>? = withContext(io) {
        val text = runCatching { snapshotFile.takeIf { it.isFile }?.readText() }.getOrNull()
            ?: return@withContext null
        parseSnapshot(text, dir)
    }

    private suspend fun persist(entries: List<NoteEntry>) {
        if (persisted == entries) return
        withContext(io) {
            runCatching {
                val tmp = File(snapshotFile.path + ".tmp")
                tmp.writeText(snapshotText(entries))
                if (!tmp.renameTo(snapshotFile)) {
                    snapshotFile.delete()
                    tmp.renameTo(snapshotFile)
                }
            }.onFailure { Log.w(TAG, "snapshot write failed", it) }
        }
        persisted = entries
    }

    companion object {
        private const val TAG = "NotesTree"

        /** Newest first by recency (last opened from the list, else file
         *  mtime), then by path so equal keys keep a stable order. */
        val ORDER: Comparator<NoteEntry> =
            compareByDescending<NoteEntry> { it.sortKey }.thenBy { it.path }

        /** Decode a snapshot file. Malformed lines are skipped, never fatal:
         *  a bad snapshot can only cost a cold start its first paint. */
        fun parseSnapshot(text: String, dir: File): List<NoteEntry> {
            val out = ArrayList<NoteEntry>()
            for (line in text.lineSequence()) {
                if (line.isEmpty() || line == HEADER) continue
                val t1 = line.indexOf('\t')
                if (t1 <= 0) continue
                val t2 = line.indexOf('\t', t1 + 1)
                if (t2 < 0) continue
                val t3 = line.indexOf('\t', t2 + 1)
                if (t3 < 0) continue
                val path = line.substring(0, t1)
                if (path.startsWith("/") || path.split('/').any { it == ".." }) continue
                val modified = line.substring(t1 + 1, t2).toLongOrNull() ?: continue
                val size = line.substring(t2 + 1, t3).toLongOrNull() ?: continue
                val opened = line.substring(t3 + 1).toLongOrNull() ?: continue
                out += NoteEntry(path, File(dir, path), modified, size, opened)
            }
            return out.sortedWith(ORDER)
        }

        /** Encode a snapshot: one `path\tmodified\tsize\topened` line per
         *  note. A path that could break the line format is dropped (it
         *  only costs that row its cached first paint). */
        fun snapshotText(entries: List<NoteEntry>): String = buildString {
            append(HEADER).append('\n')
            for (e in entries) {
                if (e.path.indexOf('\t') >= 0 || e.path.indexOf('\n') >= 0 || e.path.indexOf('\r') >= 0) continue
                append(e.path).append('\t').append(e.modified).append('\t')
                    .append(e.size).append('\t').append(e.opened).append('\n')
            }
        }

        private const val HEADER = "notes-tree\t1"
    }
}
