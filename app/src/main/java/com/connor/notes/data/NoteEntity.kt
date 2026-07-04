package com.connor.notes.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One row per note. The local cache is the source of truth for UI reads;
 * the SyncWorker drains dirty rows to the server and pulls remote changes.
 *
 * Identity model:
 *   - `id` is the server's ObjectId once known.
 *   - For notes created locally offline, `id` is the sentinel "local-<uuid>"
 *     until the first POST succeeds. The sync worker then deletes the local
 *     row and re-inserts it under the server's id (single-table swap, no FK
 *     dependents to worry about).
 *
 * Dirty tracking:
 *   - `dirty = true` means local has changes the server hasn't acknowledged.
 *   - `rev = 0` means the note has never been pushed (always paired with
 *     `dirty = true` and an `id` starting with "local-").
 *   - `lastSyncedHash` is the content hash at the moment of the last
 *     successful push/pull. Used by the worker to detect "remote changed
 *     while we weren't looking" vs "we changed it locally."
 */
@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val id: String,
    val path: String,
    val content: String,
    val contentHash: String,
    val rev: Int = 0,
    val deleted: Boolean = false,
    val updatedAt: Long = 0L,
    val dirty: Boolean = true,
    val lastSyncedHash: String? = null,
)
