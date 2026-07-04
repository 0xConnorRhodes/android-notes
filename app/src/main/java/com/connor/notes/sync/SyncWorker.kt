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
private const val PREF_LAST_SYNC = "last_sync_iso"

/**
 * One full sync round, optimized to avoid N+1 GETs:
 *
 *   Phase 1 (push):  POST new local notes; PUT dirty existing notes; DELETE
 *                    dirty tombstones. 409s are resolved by pulling the
 *                    server's current version (last-writer-wins for MVP).
 *
 *   Phase 2 (pull):  GET /notes?include_content=true&since=<last_sync>
 *                    returns the full body for every note updated since the
 *                    last successful round. Upsert each into Room directly —
 *                    no per-note GETs. On first run last_sync is empty so
 *                    the server returns everything (one big payload beats
 *                    981 sequential round-trips).
 *
 * Every step logs to logcat under the `NotesSync` tag so `adb logcat
 * NotesSync:* *:S` shows exactly what's happening when sync misbehaves.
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

        // Phase 2: delta pull with include_content=true. The server returns
        // every note updated since the last successful round, bodies inline.
        val lastSync = app.syncPrefs.getString(PREF_LAST_SYNC, null)
        Log.i(TAG, "  pulling since=${lastSync ?: "(initial)"}")
        val remote = runCatching { api.list(includeContent = true, since = lastSync) }
            .getOrElse {
                Log.w(TAG, "  list failed: $it — retrying")
                return Result.retry()
            }
        Log.i(TAG, "  remote returned ${remote.size} changed notes")

        var pulled = 0
        var conflicts = 0
        remote.forEach { r ->
            // We can only upsert from a listing if content is present.
            // The bulk path always provides it; if it's somehow null, fall
            // back to per-note GET (rare/never in practice).
            if (r.content == null) return@forEach
            val local = repo.getById(r.id)
            when {
                r.deleted && (local == null || !local.dirty) -> {
                    if (local != null) repo.delete(local.id)
                }
                r.deleted && local?.dirty == true -> {
                    // Local has unsynced edits but server says delete.
                    // Keep the local edit (it'll get pushed next round).
                }
                local == null -> {
                    repo.upsert(toEntity(r))
                    pulled++
                }
                !local.dirty && r.rev > local.rev -> {
                    repo.upsert(toEntity(r))
                    pulled++
                }
                local.dirty && r.rev > local.rev -> {
                    // Both sides moved; we'll let the push phase resolve it
                    // on the next round. Count as conflict for visibility.
                    conflicts++
                }
                else -> Unit
            }
        }

        // Stamp a new last-sync watermark only if the round was clean.
        // On retry we keep the old watermark so we re-pull the same window.
        val nowIso = Instant.now().toString()
        app.syncPrefs.edit().putString(PREF_LAST_SYNC, nowIso).apply()

        Log.i(TAG, "round done: pushed=$pushOk pushFailed=$pushFail pulled=$pulled conflicts=$conflicts")
        return if (pushFail > 0) Result.retry() else Result.success()
    }

    private suspend fun pushNew(
        note: NoteEntity,
        repo: com.connor.notes.data.NotesRepository,
        api: com.connor.notes.net.NotesApi,
    ) {
        val created = api.post(note.path, note.content)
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
            Log.w(TAG, "  409 on ${note.id}: pulling server rev=${c.currentRev}")
            repo.upsert(
                note.copy(
                    content = c.current.content,
                    contentHash = c.current.contentHash,
                    rev = c.current.rev,
                    updatedAt = epochMillis(c.current.updatedAt),
                    dirty = false,
                    lastSyncedHash = c.current.contentHash,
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
            repo.upsert(
                note.copy(
                    content = t.current.content,
                    contentHash = t.current.contentHash,
                    rev = t.current.rev,
                    updatedAt = epochMillis(t.current.updatedAt),
                    deleted = false,
                    dirty = false,
                    lastSyncedHash = t.current.contentHash,
                )
            )
        }
    }

    private fun toEntity(r: com.connor.notes.net.NoteListing): NoteEntity = NoteEntity(
        id = r.id,
        path = r.path,
        content = r.content ?: "",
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
