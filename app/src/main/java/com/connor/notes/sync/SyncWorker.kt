package com.connor.notes.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.connor.notes.App
import com.connor.notes.data.NoteEntity
import com.connor.notes.data.sha256
import com.connor.notes.net.ApiConflict
import java.time.Instant
import java.util.Date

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
 * The worker is scheduled by [SyncScheduler] on a 15-min periodic + runs
 * on-demand from [App.onCreate].
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as App
        val api = app.api
        val repo = app.repository

        // Phase 1: drain dirty notes.
        repo.dirty().forEach { note ->
            try {
                when {
                    note.deleted && note.id.startsWith("local-") ->
                        // Never-pushed tombstone: just drop locally.
                        repo.delete(note.id)

                    note.deleted -> {
                        runCatching { api.delete(note.id, note.rev) }
                            .onSuccess { repo.delete(note.id) }
                            .onFailure { handleConflict(it, note, repo, api) }
                    }

                    note.id.startsWith("local-") -> pushNew(note, repo, api)
                    else -> putExisting(note, repo, api)
                }
            } catch (t: Throwable) {
                // Leave dirty; next round retries. Don't abort the whole batch.
            }
        }

        // Phase 2: pull remote.
        val remote = runCatching { api.list() }.getOrNull() ?: return Result.retry()
        val local = repo.all().associateBy { it.id }
        remote.forEach { r ->
            val local = local[r.id]
            when {
                local == null && !r.deleted -> pullRemote(r.id, repo, api)
                local == null && r.deleted -> Unit // already-unknown tombstone, noop
                local != null && r.deleted && !local.dirty -> repo.delete(local.id)
                local != null && !local.dirty && r.rev > local.rev ->
                    pullRemote(r.id, repo, api)
                else -> Unit // local dirty or in sync
            }
        }

        return Result.success()
    }

    private suspend fun pushNew(note: NoteEntity, repo: com.connor.notes.data.NotesRepository, api: com.connor.notes.net.NotesApi) {
        try {
            val created = api.post(note.path, note.content)
            // Server assigned a real id; swap the local row.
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
        } catch (c: ApiConflict.PathInUse) {
            // Same path exists on server. Pull it and replace the local row.
            val existing = api.get(c.existingId)
            repo.delete(note.id)
            repo.upsert(toEntity(existing))
        }
    }

    private suspend fun putExisting(note: NoteEntity, repo: com.connor.notes.data.NotesRepository, api: com.connor.notes.net.NotesApi) {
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
        } catch (c: ApiConflict.RevMismatch) {
            // Server moved under us. Last-writer-wins for MVP: take server's version.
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

    private suspend fun handleConflict(t: Throwable, note: NoteEntity, repo: com.connor.notes.data.NotesRepository, api: com.connor.notes.net.NotesApi) {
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

    private suspend fun pullRemote(id: String, repo: com.connor.notes.data.NotesRepository, api: com.connor.notes.net.NotesApi) {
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
