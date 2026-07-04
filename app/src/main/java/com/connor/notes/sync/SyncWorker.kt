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

/**
 * One full sync round. Mirrors the traveller `sync_notes.py` algorithm:
 *
 *   Phase 1 (push):  POST new local notes; PUT dirty existing notes; DELETE
 *                    dirty tombstones. 409s are resolved by pulling the
 *                    server's current version (last-writer-wins for MVP —
 *                    we'll add `.conflict` preservation later if needed).
 *   Phase 2 (pull):  GET /notes; for each remote, fetch + upsert if we don't
 *                    have it or if rev advanced and we're not dirty ourselves.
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
                            .onFailure { handleConflict(it, note, repo, api) }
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

        val remote = runCatching { api.list() }.getOrElse {
            Log.w(TAG, "  list failed: $it — retrying")
            return Result.retry()
        }
        Log.i(TAG, "  remote has ${remote.size} notes")

        val local = repo.all().associateBy { it.id }
        var pulled = 0
        remote.forEach { r ->
            val l = local[r.id]
            when {
                l == null && !r.deleted -> {
                    pullRemote(r.id, repo, api); pulled++
                }
                l == null && r.deleted -> Unit
                l != null && r.deleted && !l.dirty -> {
                    repo.delete(l.id)
                }
                l != null && !l.dirty && r.rev > l.rev -> {
                    pullRemote(r.id, repo, api); pulled++
                }
                else -> Unit
            }
        }

        Log.i(TAG, "round done: pushed=$pushOk failed=$pushFail pulled=$pulled")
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
        api: com.connor.notes.net.NotesApi,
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

    private suspend fun pullRemote(
        id: String,
        repo: com.connor.notes.data.NotesRepository,
        api: com.connor.notes.net.NotesApi,
    ) {
        val full = runCatching { api.get(id) }.getOrNull() ?: return
        repo.upsert(toEntity(full))
    }

    private fun toEntity(dto: com.connor.notes.net.NoteDto): NoteEntity = NoteEntity(
        id = dto.id,
        path = dto.path,
        content = dto.content,
        contentHash = dto.contentHash,
        rev = dto.rev,
        deleted = dto.deleted,
        updatedAt = epochMillis(dto.updatedAt),
        dirty = false,
        lastSyncedHash = dto.contentHash,
    )

    private fun epochMillis(iso: String): Long =
        runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
}

