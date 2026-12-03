package com.connor.notes.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Shared, configured-once Json format — avoids rebuilding it on every load/save. */
private val SYNC_JSON = Json { ignoreUnknownKeys = true }

/**
 * On-disk sync state for [CouchSync], mirroring the original's `sync_state.dart`.
 *
 * One JSON file at `<notesDir>/.sync_state.json`:
 *
 *   {
 *     "last_seq": "<couch changes watermark>",
 *     "files": {
 *       "inbox.org": { "id","rev","hash","ancestor" },
 *       ...
 *     }
 *   }
 *
 * `ancestor` is the common ancestor (last-synced content) that [merge3]
 * diffs both sides against — the key to conflict-free merges.
 */
@Serializable
data class FileState(
    val id: String,
    val rev: String,
    val hash: String,
    val ancestor: String = "",
)

@Serializable
private data class SyncStateJson(
    val last_seq: String = "0",
    val files: Map<String, FileState> = emptyMap(),
    val reconcile_version: Int = 0,
)

class SyncState(private val file: File) {
    private val lock = Mutex()
    private var loaded = false
    private var lastSeq: String = "0"
    private var reconcileVersion: Int = 0
    private val files = mutableMapOf<String, FileState>()

    private suspend fun ensureLoaded() {
        if (loaded) return
        loaded = true
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext
            try {
                val json = SYNC_JSON.decodeFromString(
                    SyncStateJson.serializer(), file.readText()
                )
                lastSeq = json.last_seq
                reconcileVersion = json.reconcile_version
                files.putAll(json.files)
            } catch (e: Exception) {
                // Corrupt state — start clean; the server is canonical.
                lastSeq = "0"
                reconcileVersion = 0
                files.clear()
            }
        }
    }

    /** >0 while a [batch] block is running: flushes are deferred. */
    private var batchDepth = 0

    private suspend fun flush() {
        if (batchDepth > 0) return
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            val json = SyncStateJson(lastSeq, files.toMap(), reconcileVersion)
            val text = SYNC_JSON.encodeToString(SyncStateJson.serializer(), json)
            // Write to a sibling temp file and rename it over the state
            // file: a process kill mid-write must not leave a torn state
            // file behind (a torn file reads as corrupt on the next start
            // and forces a full re-bootstrap).
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) file.writeText(text)
        }
    }

    /**
     * Run [block] with state flushes deferred: mutations accumulate in
     * memory and the state file is written once, when the outermost
     * batch exits (also on failure). Bootstrap applies the whole vault
     * through this: flushing per note rewrites the entire state JSON
     * (every note's ancestor text) once per note, an O(n^2) write that
     * made a fresh install's first sync take minutes and blocked the
     * engine's catch-up and longpoll behind it the whole time.
     */
    suspend fun <T> batch(block: suspend () -> T): T {
        lock.withLock { batchDepth++ }
        try {
            return block()
        } finally {
            lock.withLock {
                batchDepth--
                if (batchDepth == 0) flush()
            }
        }
    }

    suspend fun lastSeq(): String { ensureLoaded(); return lastSeq }
    suspend fun reconcileVersion(): Int { ensureLoaded(); return reconcileVersion }
    suspend operator fun get(path: String): FileState? { ensureLoaded(); return files[path] }
    suspend fun containsPath(path: String): Boolean { ensureLoaded(); return files.containsKey(path) }
    suspend fun paths(): List<String> { ensureLoaded(); return files.keys.toList() }
    suspend fun pathForId(id: String): String? {
        ensureLoaded(); return files.entries.firstOrNull { it.value.id == id }?.key
    }

    suspend fun put(path: String, id: String, rev: String, hash: String, ancestor: String) =
        lock.withLock { ensureLoaded(); files[path] = FileState(id, rev, hash, ancestor); flush() }

    suspend fun updateById(id: String, path: String, rev: String, hash: String, ancestor: String) =
        lock.withLock { ensureLoaded(); files[path] = FileState(id, rev, hash, ancestor); flush() }

    suspend fun setLastSeq(seq: String) = lock.withLock {
        ensureLoaded(); lastSeq = seq; flush()
    }

    suspend fun setReconcileVersion(v: Int) = lock.withLock {
        ensureLoaded(); reconcileVersion = v; flush()
    }

    suspend fun forget(path: String) = lock.withLock {
        ensureLoaded(); files.remove(path); flush()
    }

    companion object {
        suspend fun open(dir: File): SyncState {
            dir.mkdirs()
            val state = SyncState(File(dir, ".sync_state.json"))
            state.ensureLoaded()
            return state
        }
    }
}
