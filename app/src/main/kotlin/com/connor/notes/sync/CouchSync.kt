package com.connor.notes.sync

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/**
 * CouchSync — bidirectional replication between the `notes` CouchDB database
 * and a local directory of `.org` files. A faithful port of the original's
 * `couch_sync.dart` (and the equivalent of the desktop sync daemon and
 * the Kotlin `notes` app's SyncWorker). All three speak the same
 * plaintext-`content` schema and treat CouchDB as canonical; each client
 * materializes notes to its own working surface (here, real files under
 * [notesDir] opened via [FileDataSource]).
 *
 * Loop
 * ----
 *   1. Bootstrap: on first run, `_all_docs` pulls every note and seeds the
 *      `last_seq` watermark.
 *   2. Pull: a `_changes?feed=longpoll` loop holds a connection open for
 *      instant remote→local delivery; on each batch it writes changed notes
 *      to [notesDir] and advances the watermark. Files the user is actively
 *      editing are deferred until the in-flight push lands.
 *   3. Push: [pushLocal] (called by [FileDataSource.write]) PUTs a note with
 *      its last-known `_rev`. A 409 triggers a line-based 3-way merge against
 *      the retained common ancestor; true conflicts land as `<<<<<<<` markers
 *      plus a `.<ts>.conflict.org` snapshot of the remote side.
 *
 * Local files are the persistent cache AND the outbound queue. A push that
 * fails leaves the file on disk; the next foreground event retries.
 */

enum class SyncStatus { idle, syncing, error, offline }

data class SyncSnapshot(
    val status: SyncStatus = SyncStatus.idle,
    val lastSeq: String = "0",
    val noteCount: Int = 0,
    val pendingPushes: Int = 0,
    val lastError: String? = null,
)

data class NoteEntry(
    val path: String,
    val file: File,
    val modified: Long,
    val size: Long,
    /** When the note was last opened from the home list (epoch millis), 0 if
     *  never. Set by [NotesTree] from the recency prefs; a plain [listOrgFiles]
     *  listing leaves it 0. */
    val opened: Long = 0L,
) {
    val displayName: String get() = path.substringAfterLast('/').removeSuffix(".org")

    /** The home list's default order: most recently opened, and by file mtime
     *  for notes never opened from the list. */
    val sortKey: Long get() = if (opened > 0L) opened else modified
}

class CouchSync internal constructor(
    val client: CouchClient,
    val notesDir: File,
    val state: SyncState,
    private val mergePolicy: MergePolicy,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _snapshot = MutableStateFlow(
        SyncSnapshot(status = SyncStatus.idle, lastSeq = "0")
    )
    val snapshot: StateFlow<SyncSnapshot> = _snapshot.asStateFlow()

    /** Fires the relative path whenever a *remote* change is written to disk
     *  (or a remote delete removes a tracked file). Open document / narrow
     *  views collect this and auto-reload in view mode. */
    private val _remoteFileChanges = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val remoteFileChanges: SharedFlow<String> = _remoteFileChanges.asSharedFlow()

    // Paths with un-pushed local edits. Pull skips these and defers the remote
    // doc so the user's edit is never silently reverted.
    private val localDirty = mutableSetOf<String>()
    private val deferredRemote = mutableMapOf<String, NoteDoc>()
    private val pushing = mutableSetOf<String>()

    /** Paths the user EXPLICITLY created (Create-note dialog, daily-note
     *  shortcut, rename/move target). An explicit create at a path the server
     *  has tombstoned is a genuine recreate and supersedes the tombstone;
     *  any other push into a tombstoned path is stale and must honor the
     *  delete instead (see [neutralizeStaleCopy]). Consumed by [pushOne];
     *  re-armed on push failure so an offline recreate survives retries. */
    private val explicitCreates = mutableSetOf<String>()
    private val dirtyLock = Mutex()
    private val pushTimers = mutableMapOf<String, Job>()

    @Volatile private var started = false

    companion object {
        private const val TAG = "CouchSync"

        /** Bump to force a one-pass reconciliation of local files against the
         *  server on next start. 1 = purge ghost files left by soft-delete
         *  tombstones that earlier versions wrote to disk instead of deleting
         *  (so deleted notes surfaced in the notes list). 2 = mop up any
         *  zombie copy that survived at a tombstoned path (the phone treated
         *  its local copy as authoritative and could push deleted back to
         *  false — the example-note.org resurrection). */
        private const val RECONCILE_VERSION = 2

        suspend fun create(
            notesDir: File,
            config: CouchSyncConfig,
            mergePolicy: MergePolicy = MergePolicy.markers,
        ): CouchSync {
            notesDir.mkdirs()
            val state = SyncState.open(notesDir)
            val client = CouchClient(
                url = config.url, db = config.db,
                user = config.user, password = config.password,
                device = config.device,
            )
            val sync = CouchSync(client, notesDir, state, mergePolicy)
            sync.refreshNoteCount()
            return sync
        }
    }

    // --- Lifecycle -------------------------------------------------------

    fun start() {
        if (started) return
        started = true
        emit(status = SyncStatus.syncing)
        scope.launch {
            try {
                SyncHold.awaitOpen()
                bootstrapIfNeeded()
                catchUp()
                reconcileIfNeeded()
                reconcileLocal()
            } catch (e: Exception) {
                warn("bootstrap/catch-up failed", e)
            }
            emit(status = SyncStatus.idle)
            loop()
        }
    }

    fun stop() {
        started = false
        client.close()
        scope.cancel()
    }

    /** One-shot foreground refresh. Returns true on success. */
    suspend fun pullOnce(): Boolean {
        return try {
            catchUp()
            flushPendingPushes()
            reconcileLocal()
            emit(status = SyncStatus.idle)
            true
        } catch (e: java.net.SocketException) {
            warn("pullOnce offline", e); emit(status = SyncStatus.offline, lastError = friendlyError(e)); false
        } catch (e: Exception) {
            warn("pullOnce failed", e); emit(status = SyncStatus.error, lastError = friendlyError(e)); false
        }
    }

    // --- Pull ------------------------------------------------------------

    private suspend fun bootstrapIfNeeded() {
        if (state.lastSeq() != "0") return
        val startSeq = client.currentSeq()
        Log.i(TAG, "bootstrap via _all_docs from seq=$startSeq")
        val result = client.allDocs()
        var applied = 0
        // Batched state writes: one flush for the whole vault instead of
        // a full state-file rewrite per note (see SyncState.batch).
        state.batch {
            for (entry in result.results) {
                val doc = entry.doc ?: continue
                applyRemote(doc, deferIfDirty = false)
                applied++
            }
            state.setLastSeq(startSeq)
        }
        refreshNoteCount()
        Log.i(TAG, "bootstrap applied $applied notes, seq=$startSeq")
        com.connor.notes.telemetry.Telemetry.event(
            "sync_bootstrap", mapOf("notes" to applied, "seq" to startSeq)
        )
    }

    private suspend fun catchUp() {
        val result = client.changes(state.lastSeq())
        applyChanges(result)
    }

    /** One-pass reconciliation gated by [SyncState.reconcileVersion]. Runs once
     *  per bump of [RECONCILE_VERSION], then never again. Closes the gap for
     *  phones that already ingested soft-delete tombstones with the old buggy
     *  `applyRemote` (which wrote the empty content to disk, leaving ghost
     *  notes): we fetch the server's current docs and purge any local file
     *  whose doc is `deleted`. Future tombstones are handled inline by
     *  [applyRemote], so this only mops up historical ghosts. */
    private suspend fun reconcileIfNeeded() {
        if (state.reconcileVersion() >= RECONCILE_VERSION) return
        Log.i(TAG, "reconcile: scanning server docs for soft-deleted notes to purge locally")
        val result = client.allDocs()
        var purged = 0
        for (entry in result.results) {
            val doc = entry.doc ?: continue
            if (doc.deleted && doc.path.isNotEmpty()) {
                handleRemoteDelete(doc.path)
                purged++
            }
        }
        state.setReconcileVersion(RECONCILE_VERSION)
        refreshNoteCount()
        Log.i(TAG, "reconcile: purged $purged soft-deleted ghost file(s)")
        com.connor.notes.telemetry.Telemetry.event(
            "sync_reconcile", mapOf("purged" to purged, "version" to RECONCILE_VERSION)
        )
    }

    /** Re-push local edits that were written to disk but never reached the
     *  server — the durable catch-up the push path was missing.
     *
     *  Push is event-driven: [pushLocal] fires on an editor write and
     *  debounces the actual PUT by ~1s, tracked in the **in-memory**
     *  [localDirty] set. The file write itself is durable (routed through
     *  `NotesApp.appScope`), but if the **process** dies inside that debounce
     *  window (Android reclaiming the app in the background, or the user
     *  swiping it away) the edit is already on disk — so the phone keeps
     *  showing it — yet `localDirty` dies with the process and nothing ever
     *  re-pushes it. `the desktop sync daemon` closes this gap with a filesystem
     *  watcher + `bootstrap_push`; the Android port had no equivalent, so
     *  such edits were stranded until the user happened to edit that note
     *  again (re-firing [pushLocal]). See
     *  `$home_repo/apps/android/learnings/local-edit-stranded-on-process-death.md`.
     *
     *  This pass walks every local `.org` file and re-enqueues any whose
     *  content hash no longer matches the last-synced hash in [state]
     *  (including never-tracked files) through [pushLocal], so the normal
     *  debounce → [pushOne] → 409-merge path delivers them with conflict
     *  detection intact. Runs on [start] (after bootstrap/catch-up seed the
     *  state) and on every [pullOnce] foreground refresh. Cheap: a few hundred
     *  small files hashed on a background thread. */
    private suspend fun reconcileLocal() {
        val entries = listOrgFiles(notesDir)
        var queued = 0
        for (entry in entries) {
            val content = runCatching { entry.file.readText() }.getOrNull() ?: continue
            if (content.isBlank()) continue // pushOne's blank guard would refuse it anyway
            val hash = sha256Hex(content)
            val st = state[entry.path]
            if (st == null || st.hash != hash) {
                pushLocal(entry.path, content)
                queued++
            }
        }
        if (queued > 0) {
            Log.i(TAG, "reconcileLocal: re-queued $queued local file(s) diverged from last-synced state")
            com.connor.notes.telemetry.Telemetry.event(
                "sync_reconcile_local", mapOf("queued" to queued)
            )
        }
        reconcilePendingDeletes()
    }

    /** Tombstone any tracked path whose local file is gone — the durable
     *  completion of a rename/move ([renameMoveNote] deletes the old file
     *  immediately but its server tombstone can fail while offline). Without
     *  this the old doc would stay live on the server forever and the note
     *  would fork into two live copies across devices. Mirrors the daemon's
     *  `push_one` deletion semantics (the desktop sync daemon: file missing → tombstone).
     *  Runs on [start] and every [pullOnce], so a tombstone that failed mid-op
     *  is retried until it lands. */
    private suspend fun reconcilePendingDeletes() {
        for (path in state.paths()) {
            if (localFile(path).exists()) continue
            val skip = dirtyLock.withLock { path in pushing || path in localDirty }
            if (skip) continue
            try {
                deletePush(path)
                Log.i(TAG, "reconcileLocal: tombstoned tracked path with no local file: $path")
            } catch (e: Exception) {
                warn("reconcileLocal: delete push failed for $path", e)
            }
        }
    }

    private suspend fun loop() {
        while (started) {
            try {
                emit(status = SyncStatus.syncing)
                val result = client.changesLongpoll(since = state.lastSeq())
                applyChanges(result)
                // Healthy cycle — clear any stale error from a prior dropped poll.
                emit(status = SyncStatus.idle, lastSeq = result.lastSeq, lastError = "")
            } catch (e: java.net.SocketException) {
                warn("longpoll dropped (offline)", e)
                emit(status = SyncStatus.offline, lastError = friendlyError(e))
                retryDelay()
            } catch (e: Exception) {
                warn("longpoll error", e)
                emit(status = SyncStatus.error, lastError = friendlyError(e))
                com.connor.notes.telemetry.Telemetry.event(
                    "sync_error", mapOf("phase" to "longpoll", "error" to (e.message ?: e.toString()))
                )
                retryDelay()
            }
        }
    }

    private suspend fun applyChanges(result: ChangesResult) {
        // Held here, after the fetch and before the write, so an e2e hold
        // taken while a longpoll is in the air still keeps the batch off disk.
        SyncHold.awaitOpen()
        for (entry in result.results) {
            val doc = entry.doc
            if (doc == null) {
                val path = state.pathForId(entry.id)
                if (path != null) handleRemoteDelete(path)
                continue
            }
            applyRemote(doc, deferIfDirty = true)
        }
        if (result.lastSeq.isNotEmpty() && result.lastSeq != state.lastSeq()) {
            state.setLastSeq(result.lastSeq)
            emit(lastSeq = result.lastSeq)
        }
        refreshNoteCount()
    }

    private suspend fun applyRemote(doc: NoteDoc, deferIfDirty: Boolean) {
        val path = doc.path
        if (path.isEmpty()) return
        // A change older than what this device already holds for the same
        // doc: its own push built on it (a 409 merge). It arrives when a pull
        // was fetched before that push and applied after, or was deferred for
        // the dirty path. Writing it would roll the file back to the
        // pre-merge server copy and drop the edit from disk and from the
        // open view until the push echoes back. Revisions on one branch
        // count up, so a lower generation is always behind us.
        val held = state[path]
        if (held != null && held.id == doc.id &&
            generation(doc.rev) >= 0 && generation(held.rev) >= 0 &&
            generation(doc.rev) < generation(held.rev)
        ) {
            Log.i(TAG, "skipping stale change for $path (${doc.rev} is behind ${held.rev})")
            return
        }
        // Soft-delete tombstone (the desktop sync daemon writes `deleted:true` instead of a
        // true CouchDB _delete). Honor it as a remote delete instead of writing
        // the empty content to disk — otherwise the note resurfaces as an empty
        // ghost file in the notes list. Same semantics as the hard-delete path
        // below (unpushed local edits are preserved as a .conflict snapshot).
        if (doc.deleted) {
            handleRemoteDelete(path)
            return
        }
        val shouldDefer = deferIfDirty && dirtyLock.withLock {
            path in localDirty || path in pushing
        }
        if (shouldDefer) {
            deferredRemote[path] = doc
            Log.i(TAG, "deferring remote update for dirty path $path")
            return
        }
        val wrote = writeLocal(path, doc.content)
        val hash = if (doc.contentHash.isEmpty()) sha256Hex(doc.content) else doc.contentHash
        state.updateById(doc.id, path, doc.rev, hash, doc.content)
        if (wrote) _remoteFileChanges.tryEmit(path)
    }

    private suspend fun handleRemoteDelete(path: String) {
        val local = localFile(path)
        if (local.exists()) {
            val st = state[path]
            val content = local.readText()
            if (st != null && sha256Hex(content) != st.hash) {
                // Delete wins over a racing un-pushed edit (settled policy),
                // but the losing edit is never silently lost: preserve it
                // INSIDE the tombstone doc (deleted stays true) and keep a
                // local conflict snapshot as well.
                preserveEditInTombstone(st.id, st.rev, path, content)
                writeConflictSnapshot(path, content, "remote-deleted")
            }
            // Forget the sync state before the file goes and before any open
            // view is told: FileDataSource.content() restores an emptied file
            // from the state's ancestor, and a reader landing between the
            // delete and the forget would write the deleted note back to disk.
            state.forget(path)
            local.delete()
            _remoteFileChanges.tryEmit(path)
        } else {
            state.forget(path)
        }
        refreshNoteCount()
    }

    /** Best-effort PUT of a losing edit INTO the tombstone doc — `deleted`
     *  stays true, so no peer materializes it, but the content survives in
     *  CouchDB (and its revision history) instead of vanishing. One 409
     *  retry after re-GET; failures only log (the on-disk conflict snapshot
     *  still holds the content). */
    private suspend fun preserveEditInTombstone(docId: String, rev: String, path: String, content: String) {
        val hash = sha256Hex(content)
        runCatching {
            try {
                client.put(docId, rev, path, content, hash, deleted = true)
            } catch (e: RevConflictException) {
                val current = client.get(docId)
                if (!current.deleted) return // resurrected meanwhile — let the feed settle it
                client.put(current.id, current.rev, path, content, hash, deleted = true)
            }
        }.onFailure { warn("tombstone edit preserve failed for $path", it) }
    }

    /** A push path ran into a tombstone: the server doc for [path] is
     *  deleted:true and this is NOT an explicit recreate. Policy: the delete
     *  wins; a stale sync push never flips deleted back to false. A local
     *  copy that differs from the tombstone content is the losing side of an
     *  edit-vs-delete race — preserve it inside the tombstone doc + a local
     *  conflict snapshot — then remove the local file either way and forget
     *  the state. This is the guard that would have stopped the example-note.org
     *  resurrection (editor buffer re-wrote a file the tombstone had just
     *  removed; the push then PUT deleted:false over the tombstone). */
    private suspend fun neutralizeStaleCopy(path: String, content: String, tombstone: NoteDoc) {
        val diverged = content != tombstone.content
        if (diverged) {
            preserveEditInTombstone(tombstone.id, tombstone.rev, path, content)
            writeConflictSnapshot(path, content, "remote-deleted")
        }
        localFile(path).delete()
        _remoteFileChanges.tryEmit(path)
        state.forget(path)
        refreshNoteCount()
        com.connor.notes.telemetry.Telemetry.event(
            "sync_neutralized_stale_copy",
            mapOf("path" to path, "diverged" to diverged, "id" to tombstone.id),
        )
        Log.i(TAG, "neutralized stale copy of tombstoned $path (diverged=$diverged)")
    }

    private suspend fun writeLocal(path: String, content: String): Boolean {
        val file = localFile(path)
        file.parentFile?.mkdirs()
        if (file.exists()) {
            try {
                if (sha256Hex(file.readText()) == sha256Hex(content)) return false
            } catch (_: Exception) {}
        }
        file.writeText(content)
        return true
    }

    // --- Push ------------------------------------------------------------

    /** Called by [FileDataSource] whenever the editor writes a note. Debounced
     *  by ~1s so a burst of edits coalesces into one PUT. */
    fun pushLocal(path: String, content: String) {
        scope.launch {
            dirtyLock.withLock { localDirty.add(path) }
            emit(pendingPushes = pendingPushCount())
            pushTimers[path]?.cancel()
            pushTimers[path] = scope.launch {
                delay(1000)
                dirtyLock.withLock { pushTimers.remove(path) }
                try { pushOne(path) }
                catch (e: Exception) { warn("push failed for $path", e) }
            }
        }
    }

    private fun pendingPushCount(): Int {
        return localDirty.size + pushing.size
    }

    /** Tombstone the server doc for [path] (soft delete, same schema as
     *  the desktop sync daemon's delete-on-missing) and forget its state. Used by
     *  [renameMoveNote]; offline failures leave the state in place so
     *  [reconcilePendingDeletes] retries later. */
    private suspend fun deletePush(path: String) {
        dirtyLock.withLock {
            pushTimers.remove(path)?.cancel()
            localDirty.remove(path)
        }
        val st = state[path] ?: return
        // Preserve the note's last synced content INSIDE the tombstone
        // (deleted stays true) — same schema as the desktop sync daemon's push_one — so
        // peers can tell a stale local copy (== tombstone content) from an
        // explicit recreate (!=).
        val keep = st.ancestor
        val keepHash = sha256Hex(keep)
        try {
            client.put(st.id, st.rev, path, keep, keepHash, deleted = true)
            state.forget(path)
            refreshNoteCount()
        } catch (e: RevConflictException) {
            // Server moved on since our last sync — re-GET and retry once.
            val current = runCatching { client.get(st.id) }.getOrNull()
            if (current == null) {
                // 404: the doc is already gone server-side; just drop the state.
                state.forget(path)
                refreshNoteCount()
                return
            }
            try {
                client.put(current.id, current.rev, path, keep, keepHash, deleted = true)
                state.forget(path)
                refreshNoteCount()
            } catch (e2: Exception) {
                warn("delete push retry failed for $path", e2)
            }
        }
        // Network/offline failures propagate: the caller (renameMoveNote or
        // reconcilePendingDeletes) logs and leaves the state in place so the
        // tombstone is retried by the next reconcile pass.
    }

    /** Rename/move a note FILE through the app's ordinary write path and
     *  update every other note's references to it. Conflict-checked before
     *  anything is written (see [NoteRenameMove.execute]); on success the old
     *  path is tombstoned on the server (immediately, or retried by
     *  [reconcilePendingDeletes] while offline) and the new path rides the
     *  normal debounced push. */
    suspend fun renameMoveNote(oldPath: String, newPath: String): NoteRenameMove.Outcome {
        // Mark BEFORE execute: execute() writes the new file through the
        // ordinary write path (→ debounced pushOne), and that push must be
        // armed as an explicit create in case the target path is tombstoned.
        markExplicitCreate(newPath)
        val outcome = NoteRenameMove.execute(
            notesDir = notesDir,
            oldPath = oldPath,
            newPathRaw = newPath,
            writeNote = notesWriter(notesDir, this),
            serverPathExists = { p ->
                runCatching { client.getByPath(p)?.takeUnless { it.deleted } }
                    .getOrNull() != null
            },
        )
        try {
            deletePush(oldPath)
        } catch (e: Exception) {
            warn("rename/move: tombstone push deferred for $oldPath", e)
        }
        com.connor.notes.telemetry.Telemetry.event(
            if (outcome.sameFolder) "note_rename" else "note_move",
            mapOf(
                "from" to oldPath,
                "to" to outcome.newPath,
                "notes_updated" to outcome.updatedNotes.size,
            ),
        )
        return outcome
    }

    private suspend fun flushPendingPushes() {
        val paths = dirtyLock.withLock { localDirty.toList() }
        for (path in paths) {
            try { pushOne(path) }
            catch (e: Exception) { warn("flush push failed for $path", e) }
        }
    }

    private suspend fun pushOne(path: String) {
        val explicitCreate = dirtyLock.withLock { explicitCreates.remove(path) }
        try {
            pushOneChecked(path, explicitCreate)
        } catch (e: Exception) {
            // Keep the recreate intent armed so the retry (flush/reconcile)
            // still supersedes the tombstone instead of being neutralized.
            if (explicitCreate) dirtyLock.withLock { explicitCreates.add(path) }
            throw e
        }
    }

    private suspend fun pushOneChecked(path: String, explicitCreate: Boolean) {
        val file = localFile(path)
        if (!file.exists()) {
            dirtyLock.withLock { localDirty.remove(path) }
            return
        }
        val content = file.readText()
        val hash = sha256Hex(content)
        val st = state[path]
        if (st != null && st.hash == hash) {
            dirtyLock.withLock { localDirty.remove(path) }
            applyDeferredIfAny(path)
            return
        }
        // Never push a blank revision over a note we know held real content.
        // The local file can be transiently emptied by a load/truncation race
        // (a sync pull mid-read, or content() throwing → the editor autosaving
        // ""), and an empty push here would wipe the note on the server and
        // every peer. `ancestor` is the last-synced content, so it still holds
        // the real note even when the local file is currently empty — this is
        // the authoritative backstop that covers every write path.
        val ancestor = st?.ancestor
        if (content.isBlank() && ancestor != null && ancestor.isNotBlank()) {
            com.connor.notes.telemetry.Telemetry.event(
                "note_push_refused_empty",
                mapOf("path" to path, "ancestor_bytes" to ancestor.length),
            )
            dirtyLock.withLock { localDirty.remove(path) }
            applyDeferredIfAny(path)
            emit(pendingPushes = pendingPushCount())
            return
        }
        dirtyLock.withLock { pushing.add(path) }
        emit(pendingPushes = pendingPushCount())
        try {
            if (st == null) {
                // We have no record of this path, but the server may already
                // hold a note for it that we never synced (e.g. a daily-note
                // placeholder we seeded locally before the cron's copy arrived).
                // Minting a fresh id here would fork a duplicate doc under the
                // same path; resolve the existing doc via the by_path view and
                // adopt it. Only mint when the server truly has nothing.
                // A tombstoned hit must not adopt blindly: deleted:false would
                // flip the tombstone (the resurrection bug) — adoptExisting
                // honors the delete unless this is an explicit recreate.
                val existing = runCatching { client.getByPath(path) }.getOrNull()
                if (existing != null) {
                    adoptExisting(path, content, hash, existing, explicitCreate)
                } else {
                    val id = generateCouchId()
                    val created = client.put(id, "", path, content, hash)
                    state.put(path, id, created.rev, hash, content)
                }
            } else {
                putWithMerge(path, content, hash, st, explicitCreate)
            }
            dirtyLock.withLock { localDirty.remove(path) }
            applyDeferredIfAny(path)
            emit(pendingPushes = pendingPushCount(), lastSeq = state.lastSeq())
        } finally {
            dirtyLock.withLock { pushing.remove(path) }
        }
    }

    private suspend fun putWithMerge(path: String, content: String, hash: String, st: FileState, explicitCreate: Boolean = false) {
        try {
            val updated = client.put(st.id, st.rev, path, content, hash)
            state.updateById(st.id, path, updated.rev, hash, content)
        } catch (e: RevConflictException) {
            // Server moved on since our last sync. Fetch its version…
            val remote = client.get(st.id)
            if (remote.deleted) {
                // …and find it is a TOMBSTONE. Never merge against it and
                // never PUT deleted:false over it (that is the resurrection
                // bug): an explicit recreate supersedes the tombstone, any
                // other local copy honors the delete.
                if (explicitCreate) {
                    val committed = client.put(st.id, remote.rev, path, content, hash)
                    state.updateById(st.id, path, committed.rev, hash, content)
                    com.connor.notes.telemetry.Telemetry.event(
                        "sync_recreated_over_tombstone", mapOf("path" to path, "id" to st.id)
                    )
                } else {
                    neutralizeStaleCopy(path, content, remote)
                }
                return
            }
            // …and 3-way merge.
            val base = st.ancestor
            val merged = merge3(base, content, remote.content, mergePolicy)
            writeLocal(path, merged.content)
            if (merged.hadConflict) {
                writeConflictSnapshot(path, remote.content, "theirs")
                Log.i(TAG, "merge conflict in $path — markers written, remote snapshot saved")
            }
            if (merged.content != content) {
                // The file now holds more than the local edit: the server's
                // side came in through the 409. An open view still shows only
                // its own edit, so send the same signal the pull path uses.
                _remoteFileChanges.tryEmit(path)
            }
            val mergedHash = sha256Hex(merged.content)
            val committed = client.put(st.id, remote.rev, path, merged.content, mergedHash)
            state.updateById(st.id, path, committed.rev, mergedHash, merged.content)
        }
    }

    /** Push local [content] onto a server doc we discovered via `by_path` but
     *  had never synced (so there is no recorded common ancestor). With no real
     *  ancestor a true 3-way merge is impossible; use the server's current
     *  content as the base — in the daily-note race it is the pristine template
     *  our local edit extends, so taking local is correct. If the server held
     *  anything different, preserve it as a `.conflict` snapshot so it is never
     *  silently lost. Retries once on a 409 (server moved between lookup/PUT). */
    private suspend fun adoptExisting(path: String, content: String, hash: String, existing: NoteDoc, explicitCreate: Boolean = false) {
        // Tombstone gate FIRST: adopting a tombstoned doc with deleted:false
        // would resurrect the deleted note (the example-note.org incident — the
        // phone's editor buffer re-wrote the file after the tombstone pull
        // and this path PUT'd it right back). An explicit recreate (Create
        // note / rename target) supersedes the tombstone; anything else is a
        // stale copy and honors the delete.
        if (existing.deleted) {
            if (!explicitCreate) {
                neutralizeStaleCopy(path, content, existing)
                return
            }
            com.connor.notes.telemetry.Telemetry.event(
                "sync_recreated_over_tombstone", mapOf("path" to path, "id" to existing.id)
            )
        }
        // Don't adopt a blank local onto a server doc that has real content —
        // the never-synced-but-server-has-it mirror of the pushOne blank guard.
        if (content.isBlank() && existing.content.isNotBlank()) {
            com.connor.notes.telemetry.Telemetry.event(
                "note_push_refused_empty",
                mapOf("path" to path, "id" to existing.id, "existing_bytes" to existing.content.length),
            )
            return
        }
        if (!existing.deleted && existing.content != content) writeConflictSnapshot(path, existing.content, "theirs")
        val committed = try {
            client.put(existing.id, existing.rev, path, content, hash)
        } catch (e: RevConflictException) {
            val fresh = client.get(existing.id)
            if (fresh.content != content) writeConflictSnapshot(path, fresh.content, "theirs")
            client.put(fresh.id, fresh.rev, path, content, hash)
        }
        state.put(path, existing.id, committed.rev, hash, content)
        com.connor.notes.telemetry.Telemetry.event(
            "sync_adopt_existing", mapOf("path" to path, "id" to existing.id)
        )
        Log.i(TAG, "adopted existing doc ${existing.id} for path $path on first push")
    }

    private suspend fun applyDeferredIfAny(path: String) {
        val deferred = deferredRemote.remove(path) ?: return
        val file = localFile(path)
        if (!file.exists()) return
        val current = sha256Hex(file.readText())
        val st = state[path]
        if (st != null && current == st.hash) {
            applyRemote(deferred, deferIfDirty = false)
        } else {
            deferredRemote[path] = deferred
        }
    }

    /** The generation part of a CouchDB revision ("7-abc" → 7), or -1. */
    private fun generation(rev: String): Long = rev.substringBefore('-').toLongOrNull() ?: -1L

    private suspend fun writeConflictSnapshot(path: String, content: String, suffix: String) {
        val ts = Instant.now().toString().replace(":", "-").replace(".", "-")
        val base = if (path.endsWith(".org")) path.removeSuffix(".org") else path
        val snap = localFile("$base.conflict.$suffix.$ts.org")
        snap.parentFile?.mkdirs()
        snap.writeText(content)
    }

    // --- Local surface ---------------------------------------------------

    suspend fun listNotes(): List<NoteEntry> = withContext(Dispatchers.IO) {
        listOrgFiles(notesDir)
    }

    fun localFile(relPath: String): File = File(notesDir, relPath)

    private suspend fun refreshNoteCount() {
        emit(noteCount = listNotes().size)
    }

    /** Create a brand-new synced note file and return its data source.
     *  [initialContent] is written only when the file did not already exist
     *  (so a second create of the same path is a no-op visit). Non-blank
     *  seeds (e.g. a new task) are enqueued for push so they sync even if
     *  the user never types. */
    suspend fun createNote(relPath: String, initialContent: String = ""): FileDataSource {
        val file = localFile(relPath)
        file.parentFile?.mkdirs()
        if (!file.exists()) {
            // Arm the explicit-create flag BEFORE writing: even a blank create
            // is a genuine recreate, and the user's first typed edit (the
            // usual blank-note flow) must be allowed to supersede a tombstone
            // at this path. The flag is consumed by the first pushOne.
            markExplicitCreate(relPath)
            file.writeText(initialContent)
            if (initialContent.isNotBlank()) pushLocal(relPath, initialContent)
            com.connor.notes.notifications.AgendaAlarms.refreshSoon()
        }
        return FileDataSource(relPath, file, this, notesDir)
    }

    /** Arm [path] as an explicit create so its next push may supersede a
     *  tombstone. Used by [createNote], [renameMoveNote]; internal for tests. */
    internal suspend fun markExplicitCreate(path: String) {
        dirtyLock.withLock { explicitCreates.add(path) }
    }

    private fun emit(
        status: SyncStatus? = null, lastSeq: String? = null,
        noteCount: Int? = null, pendingPushes: Int? = null, lastError: String? = null,
    ) {
        val cur = _snapshot.value
        val resolvedStatus = status ?: cur.status
        // A stale error from a prior dropped longpoll must not linger once the
        // engine is healthy again: drop it whenever we leave error/offline.
        // (Callers may also pass lastError = "" to force-clear.)
        val baseError = if (resolvedStatus == SyncStatus.error || resolvedStatus == SyncStatus.offline) {
            cur.lastError
        } else {
            null
        }
        val resolvedError = when {
            lastError != null -> lastError.ifEmpty { null }
            else -> baseError
        }
        _snapshot.value = cur.copy(
            status = resolvedStatus,
            lastSeq = lastSeq ?: cur.lastSeq,
            noteCount = noteCount ?: cur.noteCount,
            pendingPushes = pendingPushes ?: cur.pendingPushes,
            lastError = resolvedError,
        )
    }

    /** Short, human-readable summary of a sync failure — never the raw
     *  `java.net.SocketException: Software caused connection abort: recv
     *  failed` toString() (which is meaningless noise to a user and is what
     *  used to bleed through next to the "Up to date" label). */
    private fun friendlyError(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "Offline — cannot reach server"
        is java.net.SocketTimeoutException -> "Network timed out"
        is java.net.SocketException -> "Connection dropped"
        is CouchHttpException -> "Server error (${e.statusCode})"
        else -> e.message ?: e.javaClass.simpleName
    }

    private suspend fun retryDelay() { delay(5000) }

    private fun warn(msg: String, e: Throwable) {
        Log.w(TAG, "$msg: $e")
    }
}

/** List the synced `.org` notes under [dir], newest-first. Pure file IO — no
 *  network, no sync engine required — so the home screen can call it on launch
 *  before [CouchSync] is ready and survive offline restarts. Skips dotfiles,
 *  non-`.org` files, and `.conflict.` snapshots. */
fun listOrgFiles(dir: File): List<NoteEntry> {
    val entries = mutableListOf<NoteEntry>()
    val root = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
    runCatching {
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val rel = f.canonicalPath.removePrefix(root.removeSuffix("/") + "/")
            if (rel.startsWith(".")) return@forEach
            if (!rel.endsWith(".org")) return@forEach
            if (rel.contains(".conflict.")) return@forEach
            entries += NoteEntry(rel, f, f.lastModified(), f.length())
        }
    }
    return entries.sortedByDescending { it.modified }
}
