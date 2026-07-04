package com.connor.notes.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.connor.notes.App
import com.connor.notes.data.NoteEntity
import com.connor.notes.net.ApiConflict
import java.time.Instant

private const val TAG = "NotesSync"
private const val PREF_LAST_SEQ = "last_change_seq"
private const val PREF_INITIALIZED = "initialized"

/**
 * One full sync round against CouchDB:
 *
 *   Phase 1 (push):  POST new local notes; PUT dirty existing notes; DELETE
 *                    dirty tombstones. 409s are resolved by pulling the
 *                    server's current version (last-writer-wins for MVP).
 *
 *   Phase 2 (pull):  GET /notes/_changes?since=<last_seq>&include_docs=true
 *                    returns every change since the last successful round.
 *                    On first run (initialized=false), uses _all_docs for a
 *                    bulk initial pull, then stores last_seq for delta syncs.
 *
 * Every step logs to logcat under the `NotesSync` tag.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as App
        val api = app.api
        val repo = app.repository

        val dirty = repo.dirty()
        Log.i(TAG, "round start: ${dirty.size} dirty notes")

        var pushOk = 0
        var pushFail = 0
        dirty.forEach { note ->
            val ok = try {
                when {
                    note.deleted && note.id.startsWith("local-") -> {
                        repo.delete(note.id)
                        true
                    }
                    note.deleted -> {
                        runCatching { api.delete(note.id, note.rev) }
                            .onSuccess {
                                repo.delete(note.id)
                                Log.i(TAG, "  deleted ${note.id} (${note.path})")
                            }
                            .onFailure { handleConflict(it, note, repo) }
                        true
                    }
                    note.id.startsWith("local-") -> {
                        pushNew(note, repo, api)
                        true
                    }
                    else -> {
                        putExisting(note, repo, api)
                        true
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "  push FAILED for ${note.id} (${note.path}): $t")
                pushFail++
                false
            }
            if (ok) pushOk++
        }

        // Phase 2: pull via _changes feed.
        val initialized = app.syncPrefs.getBoolean(PREF_INITIALIZED, false)
        val lastSeq = app.syncPrefs.getString(PREF_LAST_SEQ, null)

        val result = if (!initialized || lastSeq == null) {
            Log.i(TAG, "  initial pull via _all_docs")
            runCatching { api.allDocs() }
                .getOrElse {
                    Log.w(TAG, "  all_docs failed: $it — retrying")
                    return Result.retry()
                }
        } else {
            Log.i(TAG, "  pulling since=$lastSeq")
            runCatching { api.changes(lastSeq) }
                .getOrElse {
                    Log.w(TAG, "  changes failed: $it — retrying")
                    return Result.retry()
                }
        }

        Log.i(TAG, "  remote returned ${result.results.size} changed notes")

        var pulled = 0
        var conflicts = 0
        result.results.forEach { entry ->
            val r = entry.doc ?: return@forEach
            val local = repo.getById(r.id)
            when {
                r.deleted && (local == null || !local.dirty) -> {
                    if (local != null) repo.delete(local.id)
                }
                r.deleted && local?.dirty == true -> {
                    // Local has unsynced edits but server says delete. Keep local.
                }
                local == null -> {
                    repo.upsert(toEntity(r))
                    pulled++
                }
                !local.dirty && r.rev != local.rev -> {
                    repo.upsert(toEntity(r))
                    pulled++
                }
                local.dirty && r.rev != local.rev -> {
                    conflicts++
                }
                else -> Unit
            }
        }

        // Stamp the new watermark only on a clean round.
        app.syncPrefs.edit()
            .putString(PREF_LAST_SEQ, result.lastSeq)
            .putBoolean(PREF_INITIALIZED, true)
            .apply()

        Log.i(TAG, "round done: pushed=$pushOk pushFailed=$pushFail pulled=$pulled conflicts=$conflicts lastSeq=${result.lastSeq}")
        return if (pushFail > 0) Result.retry() else Result.success()
    }

    private suspend fun pushNew(
        note: NoteEntity,
        repo: com.connor.notes.data.NotesRepository,
        api: com.connor.notes.net.NotesApi,
    ) {
        val created = api.create(note.path, note.content)
        repo.delete(note.id)
        repo.upsert(
            note.copy(
                id = created.id,
                rev = created.rev,
                contentHash = created.contentHash,
                updatedAt = epochMillis(created.updatedAt),
                dirty = false,
                lastSyncedHash = created.contentHash,
            )
        )
        Log.i(TAG, "  posted ${note.path} -> ${created.id} rev=${created.rev}")
    }

    private suspend fun putExisting(
        note: NoteEntity,
        repo: com.connor.notes.data.NotesRepository,
        api: com.connor.notes.net.NotesApi,
    ) {
        try {
            val updated = api.put(note.id, note.rev, note.content)
            repo.upsert(
                note.copy(
                    rev = updated.rev,
                    contentHash = updated.contentHash,
                    updatedAt = epochMillis(updated.updatedAt),
                    dirty = false,
                    lastSyncedHash = updated.contentHash,
                )
            )
            Log.i(TAG, "  pushed ${note.id} -> rev=${updated.rev}")
        } catch (c: ApiConflict.RevMismatch) {
            Log.w(TAG, "  409 on ${note.id}: pulling server version")
            val current = api.get(note.id)
            repo.upsert(
                note.copy(
                    content = current.content,
                    contentHash = current.contentHash,
                    rev = current.rev,
                    updatedAt = epochMillis(current.updatedAt),
                    dirty = false,
                    lastSyncedHash = current.contentHash,
                )
            )
        }
    }

    private suspend fun handleConflict(
        t: Throwable,
        note: NoteEntity,
        repo: com.connor.notes.data.NotesRepository,
    ) {
        if (t is ApiConflict.RevMismatch) {
            val current = api.let { runCatching { appApi(note.id) }.getOrNull() } ?: return
            repo.upsert(
                note.copy(
                    content = current.content,
                    contentHash = current.contentHash,
                    rev = current.rev,
                    updatedAt = epochMillis(current.updatedAt),
                    deleted = false,
                    dirty = false,
                    lastSyncedHash = current.contentHash,
                )
            )
        }
    }

    private suspend fun appApi(id: String): com.connor.notes.net.NoteDto =
        (applicationContext as App).api.get(id)

    private fun toEntity(r: com.connor.notes.net.NoteDto): NoteEntity = NoteEntity(
        id = r.id,
        path = r.path,
        content = r.content,
        contentHash = r.contentHash,
        rev = r.rev,
        deleted = r.deleted,
        updatedAt = epochMillis(r.updatedAt),
        dirty = false,
        lastSyncedHash = r.contentHash,
    )

    private fun epochMillis(iso: String): Long =
        runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
}
